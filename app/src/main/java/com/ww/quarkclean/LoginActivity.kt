package com.ww.quarkclean

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class LoginActivity : AppCompatActivity() {

    private lateinit var store: SecureStore
    private var done = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login)
        findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar).apply {
            setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
            setNavigationOnClickListener { finish() }
        }
        store = SecureStore(this)

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)

        val web = findViewById<WebView>(R.id.web)
        cm.setAcceptThirdPartyCookies(web, true)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            // 夸克手机网页会引导下载 App，用电脑版页面登录（选“手机号登录”）
            userAgentString = PanApi.PC_UA.replace(Regex(" quark-cloud-drive/\\S+| Electron/\\S+| Channel/\\S+"), "")
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
        }
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) { tryCapture() }
        }
        web.loadUrl("https://pan.quark.cn/")

        findViewById<Button>(R.id.manualBtn).setOnClickListener {
            val v = findViewById<EditText>(R.id.cookieInput).text.toString().trim().removePrefix("Cookie:").trim()
            if (!v.contains("__pus=")) {
                Toast.makeText(this, "Cookie 里至少要有 __pus", Toast.LENGTH_SHORT).show()
            } else finishLogin(v)
        }
    }

    private fun tryCapture() {
        if (done) return
        val cm = CookieManager.getInstance()
        val merged = LinkedHashMap<String, String>()
        for (u in listOf("https://quark.cn", "https://pan.quark.cn", "https://drive-pc.quark.cn")) {
            cm.getCookie(u)?.split(";")?.map { it.trim() }?.filter { it.contains("=") }?.forEach {
                merged[it.substringBefore("=")] = it.substringAfter("=")
            }
        }
        if (merged["__pus"].isNullOrEmpty()) return
        finishLogin(merged.entries.joinToString("; ") { "${it.key}=${it.value}" })
    }

    private fun finishLogin(cookie: String) {
        done = true
        store.cookie = cookie
        // 已加密保存，清掉 WebView 里的明文副本
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        setResult(RESULT_OK)
        finish()
    }
}
