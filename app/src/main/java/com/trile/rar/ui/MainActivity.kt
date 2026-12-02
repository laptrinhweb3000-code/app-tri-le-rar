package com.trile.rar.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.trile.rar.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private val pickArchiveLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val extractIntent = Intent(this, QuickExtractActivity::class.java).apply {
                data = uri
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(extractIntent)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnGrantStorage.setOnClickListener { requestStoragePermission() }

        binding.btnPickArchive.setOnClickListener {
            pickArchiveLauncher.launch(
                arrayOf(
                    "application/zip",
                    "application/x-zip-compressed",
                    "application/x-rar-compressed",
                    "application/vnd.rar",
                    "application/x-7z-compressed",
                    "application/octet-stream",
                    "*/*"
                )
            )
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionUi()
    }

    private fun hasFullStorageAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun refreshPermissionUi() {
        if (hasFullStorageAccess()) {
            binding.tvPermissionStatus.text = "Đã sẵn sàng! Chạm vào file .zip, .rar hoặc .7z để giải nén ngay tại chỗ."
            binding.tvPermissionStatus.setBackgroundColor(Color.parseColor("#DCFCE7"))
            binding.tvPermissionStatus.setTextColor(Color.parseColor("#166534"))
            binding.btnGrantStorage.visibility = View.GONE
        } else {
            binding.tvPermissionStatus.text = "Chưa cấp quyền truy cập tất cả tệp (cần bật 1 lần để giải nén ngay vào thư mục hiện tại)."
            binding.tvPermissionStatus.setBackgroundColor(Color.parseColor("#FEF3C7"))
            binding.tvPermissionStatus.setTextColor(Color.parseColor("#92400E"))
            binding.btnGrantStorage.visibility = View.VISIBLE
        }
    }

    private fun requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val intent = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName")
            )
            runCatching { startActivity(intent) }.onFailure {
                Toast.makeText(this, "Vui lòng mở Cài đặt → Ứng dụng → Tri.Le.RAR → Quyền truy cập tất cả tệp.", Toast.LENGTH_LONG).show()
            }
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE),
                1001
            )
        }
    }
}
