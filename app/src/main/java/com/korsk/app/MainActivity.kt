package com.korsk.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {

    companion object {
        private const val APP_ASSET_VERSION = 2
        private const val OTA_VERSION_URL =
            "https://raw.githubusercontent.com/ms529437618-gif/Korsk/main/version.json"
        private const val OTA_HTML_URL =
            "https://raw.githubusercontent.com/ms529437618-gif/Korsk/main/index.html"
    }

    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback ?: return@registerForActivityResult
        filePathCallback = null
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val dataUri = result.data?.data
            val clipData = result.data?.clipData
            val uris = when {
                clipData != null && clipData.itemCount > 0 -> {
                    Array(clipData.itemCount) { i -> clipData.getItemAt(i).uri }
                }
                dataUri != null -> arrayOf(dataUri)
                else -> null
            }
            callback.onReceiveValue(uris)
        } else {
            callback.onReceiveValue(null)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // منع أخذ سكرين شوت أو تسجيل الشاشة
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )

        webView = WebView(this)
        setContentView(webView)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = false
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    startActivity(intent)
                    return true
                }
                return false
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback

                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                }
                val chooser = Intent.createChooser(intent, "اختر صورة")
                return try {
                    fileChooserLauncher.launch(chooser)
                    true
                } catch (e: Exception) {
                    this@MainActivity.filePathCallback = null
                    false
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript(
                    "(function(){ return (window.handleAndroidBack && window.handleAndroidBack()) ? 'HANDLED' : 'EXIT'; })()"
                ) { result ->
                    if (result == null || !result.contains("HANDLED")) {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })

        val uiFile = ensureLocalUiFile()
        webView.loadUrl("file://${uiFile.absolutePath}")

        checkOtaUpdateInBackground(uiFile)
    }

    private fun ensureLocalUiFile(): File {
        val prefs = getSharedPreferences("korsk_ota", MODE_PRIVATE)
        val uiFile = File(filesDir, "app_ui.html")
        val savedAssetVersion = prefs.getInt("asset_version", 0)
        val savedOtaVersion = prefs.getInt("ota_version", 0)

        if (!uiFile.exists() || savedAssetVersion < APP_ASSET_VERSION) {
            assets.open("index.html").use { input ->
                uiFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            prefs.edit()
                .putInt("asset_version", APP_ASSET_VERSION)
                .putInt("ota_version", maxOf(savedOtaVersion, APP_ASSET_VERSION))
                .apply()
        }
        return uiFile
    }

    private fun checkOtaUpdateInBackground(uiFile: File) {
        Thread {
            try {
                val prefs = getSharedPreferences("korsk_ota", MODE_PRIVATE)
                val currentVersion = prefs.getInt("ota_version", APP_ASSET_VERSION)

                val verJson = httpGet("$OTA_VERSION_URL?t=${System.currentTimeMillis()}") ?: return@Thread
                val remoteVersion = JSONObject(verJson).optInt("version", 0)
                if (remoteVersion <= currentVersion) return@Thread

                val remoteHtml = httpGet("$OTA_HTML_URL?t=${System.currentTimeMillis()}") ?: return@Thread
                if (!remoteHtml.contains("</html>") || !remoteHtml.contains("renderStudentView") || remoteHtml.length < 50000) {
                    return@Thread
                }

                val tmpFile = File(filesDir, "app_ui.html.tmp")
                tmpFile.writeText(remoteHtml, Charsets.UTF_8)
                if (tmpFile.renameTo(uiFile)) {
                    prefs.edit().putInt("ota_version", remoteVersion).apply()
                    runOnUiThread {
                        Toast.makeText(
                            this,
                            "تم تحميل تحديث جديد للتطبيق — أعد فتح التطبيق لتفعيله",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            } catch (_: Exception) {
                // تجاهل أخطاء الشبكة في الخلفية والاعتماد على النسخة المحلية
            }
        }.start()
    }

    private fun httpGet(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 8000
                requestMethod = "GET"
            }
            if (conn.responseCode == 200) {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else {
                null
            }
        } finally {
            conn?.disconnect()
        }
    }

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }
}
