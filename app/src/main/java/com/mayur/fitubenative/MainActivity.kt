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
        webView.webViewClient = WebViewClient()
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

        startLocalServerAndLoad()
    }

    private var localServer: java.net.ServerSocket? = null

    private fun startLocalServerAndLoad() {
        val htmlBytes = assets.open("index.html").use { it.readBytes() }
        Thread {
            try {
                val server = java.net.ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"))
                localServer = server
                val port = server.localPort
                runOnUiThread {
                    webView.loadUrl("http://localhost:$port/")
                }
                while (!server.isClosed) {
                    val sock = server.accept()
                    Thread {
                        try {
                            val reader = java.io.BufferedReader(java.io.InputStreamReader(sock.getInputStream()))
                            while (true) {
                                val line = reader.readLine()
                                if (line.isNullOrEmpty()) break
                            }
                            val out = sock.getOutputStream()
                            val header = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=UTF-8\r\nContent-Length: ${htmlBytes.size}\r\nConnection: close\r\n\r\n"
                            out.write(header.toByteArray(Charsets.UTF_8))
                            out.write(htmlBytes)
                            out.flush()
                        } catch (_: Exception) {
                        } finally {
                            try { sock.close() } catch (_: Exception) {}
                        }
                    }.start()
                }
            } catch (_: Exception) {
                runOnUiThread {
                    val html = String(htmlBytes, Charsets.UTF_8)
                    webView.loadDataWithBaseURL("http://localhost/", html, "text/html", "UTF-8", null)
                }
            }
        }.start()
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
    fun saveAppStorage(key: String, jsonValue: String) {
        getSharedPreferences("fitube_permanent_store", MODE_PRIVATE).edit().putString(key, jsonValue).apply()
    }

    @JavascriptInterface
    fun loadAppStorage(key: String): String {
        return getSharedPreferences("fitube_permanent_store", MODE_PRIVATE).getString(key, "") ?: ""
    }

    @JavascriptInterface
    fun searchCategory(query: String, category: String, callbackId: String) {
        scope.launch {
            try {
                val items = withContext(Dispatchers.IO) { YouTubeHelper.searchByCategory(query, category) }
                val arr = JSONArray()
                for (m in items) {
                    val obj = JSONObject()
                    obj.put("type", m["type"] ?: "song")
                    obj.put("url", m["url"] ?: "")
                    obj.put("title", m["title"] ?: "")
                    obj.put("artist", m["artist"] ?: "")
                    obj.put("img", m["img"] ?: "")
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
    fun loadRemotePlaylist(url: String, callbackId: String) {
        scope.launch {
            try {
                val items = withContext(Dispatchers.IO) { YouTubeHelper.getPlaylistTracks(url) }
                val arr = JSONArray()
                for (s in items) {
                    val obj = JSONObject()
                    obj.put("url", s.url)
                    obj.put("title", s.title)
                    obj.put("artist", s.artist)
                    obj.put("img", s.thumb)
                    arr.put(obj)
                }
                evalJs("resolveBridge('$callbackId', $arr)")
            } catch (_: Exception) {
                evalJs("resolveBridge('$callbackId', [])")
            }
        }
    }

    @JavascriptInterface
    fun getRadioTracks(title: String, artist: String, videoUrl: String, callbackId: String) {
        scope.launch {
            val songs = withContext(Dispatchers.IO) { YouTubeHelper.getRelatedSongs(videoUrl, title, artist) }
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
