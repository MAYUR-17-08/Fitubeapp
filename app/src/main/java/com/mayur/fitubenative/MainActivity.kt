package com.mayur.fitubenative

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private lateinit var webView: BackgroundWebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }

        webView = findViewById(R.id.webView)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            userAgentString = "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url?.toString() ?: return null
                if (url.contains("youtube.com/embed") || url.contains("youtube.com/iframe_api")) {
                    try {
                        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                        request.requestHeaders?.forEach { (k, v) -> conn.setRequestProperty(k, v) }
                        conn.setRequestProperty("Referer", "https://www.youtube.com/")
                        conn.setRequestProperty("Origin", "https://www.youtube.com")
                        val ct = conn.contentType ?: "text/html"
                        val mime = ct.substringBefore(";").trim()
                        val enc = if (ct.contains("charset=")) ct.substringAfter("charset=").trim() else "UTF-8"
                        return WebResourceResponse(mime, enc, conn.inputStream)
                    } catch (_: Exception) {}
                }
                return super.shouldInterceptRequest(view, request)
            }
        }
        webView.webChromeClient = WebChromeClient()
        webView.addJavascriptInterface(NativeYouTubeBridge(), "AndroidBridge")

        PlaybackService.onMediaCommand = { cmd ->
            runOnUiThread {
                when (cmd) {
                    "toggle" -> webView.evaluateJavascript("togglePlay()", null)
                    "next" -> webView.evaluateJavascript("playNext()", null)
                }
            }
        }

        // Load via https://www.youtube.com baseUrl so YouTube IFrame Embed never throws Error 150/153
        val html = assets.open("index.html").bufferedReader().use { it.readText() }
        webView.loadDataWithBaseURL("https://www.youtube.com", html, "text/html", "UTF-8", null)
    }

    override fun onPause() {
        super.onPause()
        // Prevent WebView from pausing timers/audio when app goes to background
        webView.onResume()
        webView.resumeTimers()
    }

    private fun evalJs(script: String) {
        runOnUiThread {
            webView.evaluateJavascript(script, null)
        }
    }

    inner class NativeYouTubeBridge {

        @JavascriptInterface
        fun suggest(query: String, callbackId: String) {
            scope.launch {
                val list = withContext(Dispatchers.IO) { YouTubeHelper.getSuggestions(query) }
                val json = JSONArray(list).toString()
                evalJs("resolveBridge('$callbackId', $json)")
            }
        }

        @JavascriptInterface
        fun search(query: String, singleOnly: Boolean, callbackId: String) {
            scope.launch {
                try {
                    val songs = withContext(Dispatchers.IO) { YouTubeHelper.searchSongs(query, singleOnly) }
                    val arr = JSONArray()
                    for (s in songs) {
                        val obj = JSONObject()
                        obj.put("url", s.url)
                        obj.put("title", s.title)
                        obj.put("artist", s.artist)
                        obj.put("img", s.thumb)
                        arr.put(obj)
                    }
                    evalJs("resolveBridge('$callbackId', $arr)")
                } catch (e: Exception) {
                    val err = JSONObject().put("error", e.message ?: "Search failed")
                    evalJs("resolveBridge('$callbackId', $err)")
                }
            }
        }

        @JavascriptInterface
        fun getRadioTracks(title: String, artist: String, callbackId: String) {
            scope.launch {
                val query = if (artist.isNotEmpty() && artist != "YouTube Music") {
                    "$artist best songs audio"
                } else {
                    "$title similar songs audio"
                }
                val songs = withContext(Dispatchers.IO) { YouTubeHelper.searchSongs(query, true) }
                val arr = JSONArray()
                for (s in songs) {
                    val obj = JSONObject()
                    obj.put("url", s.url)
                    obj.put("title", s.title)
                    obj.put("artist", s.artist)
                    obj.put("img", s.thumb)
                    arr.put(obj)
                }
                evalJs("resolveBridge('$callbackId', $arr)")
            }
        }

        @JavascriptInterface
        fun updateNotification(title: String, artist: String, isPlaying: Boolean) {
            val intent = Intent(this@MainActivity, PlaybackService::class.java).apply {
                action = PlaybackService.ACTION_UPDATE
                putExtra("title", title)
                putExtra("artist", artist)
                putExtra("isPlaying", isPlaying)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }
}
