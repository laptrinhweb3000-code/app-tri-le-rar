package com.trile.rar.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.trile.rar.R
import com.trile.rar.core.ArchiveExtractor
import com.trile.rar.core.ArchivePasswordRequiredException
import com.trile.rar.core.PathResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Translucent 1-tap instant extraction activity:
 * Tapping any .zip, .rar, or .7z file extracts immediately into <currentFolder>/<archiveName>/
 * and closes smoothly upon completion.
 */
class QuickExtractActivity : AppCompatActivity() {

    private var progressDialog: AlertDialog? = null
    private var tvTitle: TextView? = null
    private var tvDest: TextView? = null
    private var pbExtract: ProgressBar? = null
    private var tvDetail: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val uri = intent?.data
        if (uri == null) {
            Toast.makeText(this, "Không tìm thấy tệp nén.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            AlertDialog.Builder(this)
                .setTitle("Cấp quyền lưu vào thư mục hiện tại")
                .setMessage("Để giải nén thẳng vào đúng thư mục chứa tệp nén, bạn hãy bật quyền \"Cho phép truy cập tất cả tệp\" cho Tri.Le.RAR.")
                .setCancelable(false)
                .setPositiveButton("Mở Cài đặt") { _, _ ->
                    val settingsIntent = Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    runCatching { startActivity(settingsIntent) }
                    finish()
                }
                .setNegativeButton("Hủy") { _, _ -> finish() }
                .show()
            return
        }

        startExtraction(uri, password = null)
    }

    override fun onDestroy() {
        super.onDestroy()
        progressDialog?.dismiss()
    }

    private fun showProgressUi(archiveName: String, destPath: String) {
        if (progressDialog == null) {
            val view = layoutInflater.inflate(R.layout.dialog_extract_progress, null)
            tvTitle = view.findViewById(R.id.tvExtractTitle)
            tvDest = view.findViewById(R.id.tvExtractDest)
            pbExtract = view.findViewById(R.id.pbExtract)
            tvDetail = view.findViewById(R.id.tvExtractDetail)
            progressDialog = AlertDialog.Builder(this)
                .setView(view)
                .setCancelable(false)
                .create()
            progressDialog?.show()
        }
        tvTitle?.text = "Đang giải nén: $archiveName"
        tvDest?.text = "Vào thư mục: $destPath"
        pbExtract?.isIndeterminate = true
        tvDetail?.text = "Đang xử lý…"
    }

    private fun startExtraction(uri: Uri, password: String?) {
        val resolved = PathResolver.resolve(this, uri)
        val destPreview = "${resolved.targetParentDir.absolutePath}/${resolved.baseName}"
        showProgressUi(resolved.displayName, destPreview)

        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    ArchiveExtractor.extract(this@QuickExtractActivity, uri, resolved, password) { prog ->
                        runOnUiThread {
                            if (prog.totalFiles > 0) {
                                pbExtract?.isIndeterminate = false
                                pbExtract?.max = prog.totalFiles
                                pbExtract?.progress = prog.extractedFiles
                                tvDetail?.text = "(${prog.extractedFiles}/${prog.totalFiles}) ${prog.currentEntryName}"
                            } else {
                                pbExtract?.isIndeterminate = true
                                tvDetail?.text = "Đã giải nén ${prog.extractedFiles} tệp: ${prog.currentEntryName}"
                            }
                        }
                    }
                }

                progressDialog?.dismiss()
                val sec = String.format("%.1f", result.elapsedMs / 1000.0)
                Toast.makeText(
                    this@QuickExtractActivity,
                    "Đã giải nén ${result.fileCount} tệp (${sec}s) vào: ${result.destFolder.name}/",
                    Toast.LENGTH_LONG
                ).show()
                finish()
            } catch (pw: ArchivePasswordRequiredException) {
                progressDialog?.dismiss()
                progressDialog = null
                promptPasswordDialog(uri, resolved.displayName, pw.wrongPassword)
            } catch (e: Exception) {
                progressDialog?.dismiss()
                AlertDialog.Builder(this@QuickExtractActivity)
                    .setTitle("Không thể giải nén")
                    .setMessage(e.message ?: "Đã xảy ra lỗi không xác định.")
                    .setPositiveButton("Đóng") { _, _ -> finish() }
                    .setOnDismissListener { finish() }
                    .show()
            }
        }
    }

    private fun promptPasswordDialog(uri: Uri, fileName: String, wrongPassword: Boolean) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
        }
        val input = EditText(this).apply {
            hint = "Nhập mật khẩu tệp nén"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        container.addView(input)

        val msg = if (wrongPassword) {
            "Mật khẩu không đúng. Vui lòng nhập lại cho $fileName:"
        } else {
            "Tệp $fileName có đặt mật khẩu:"
        }

        AlertDialog.Builder(this)
            .setTitle("Yêu cầu mật khẩu")
            .setMessage(msg)
            .setView(container)
            .setCancelable(false)
            .setPositiveButton("Giải nén") { _, _ ->
                startExtraction(uri, input.text.toString())
            }
            .setNegativeButton("Hủy") { _, _ -> finish() }
            .show()
    }
}
