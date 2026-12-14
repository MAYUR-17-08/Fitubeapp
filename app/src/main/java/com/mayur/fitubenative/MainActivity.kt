package com.mayur.fitubenative

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private var controller: MediaController? = null
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private lateinit var webView: WebView
    private var progressJob: Job? = null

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
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = WebChromeClient()
        webView.addJavascriptInterface(NativeAudioBridge(), "AndroidBridge")

        val sessionToken = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val controllerFuture = MediaController.Builder(this, sessionToken).buildAsync()
        controllerFuture.addListener({
            controller = controllerFuture.get()
            controller?.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    evalJs("onNativePlayState($isPlaying)")
                }
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED) {
                        evalJs("onNativeTrackEnded()")
                    }
                }
                override fun onPlayerError(error: PlaybackException) {
                    evalJs("onNativeStreamError(${JSONObject.quote("Playback error: " + (error.errorCodeName))})")
                }
            })
            startProgressSync()
        }, MoreExecutors.directExecutor())

        webView.loadUrl("file:///android_asset/index.html")
    }

    private fun startProgressSync() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive) {
                delay(700)
                controller?.let { c ->
                    if (c.isPlaying && c.duration > 0) {
                        val curSec = c.currentPosition / 1000.0
                        val durSec = c.duration / 1000.0
                        evalJs("onNativeProgress($curSec, $durSec)")
                    }
                }
            }
        }
    }

    private fun evalJs(script: String) {
        runOnUiThread {
            webView.evaluateJavascript(script, null)
        }
    }

    inner class NativeAudioBridge {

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

        @OptIn(UnstableApi::class)
        @JavascriptInterface
        fun playSong(url: String, title: String, artist: String, thumb: String, buildRadio: Boolean) {
            scope.launch {
                try {
                    val bundle = withContext(Dispatchers.IO) { YouTubeHelper.getPlayBundle(url) }
                    if (bundle.streamUrl != null) {
                        PlaybackService.httpDataSourceFactory.setUserAgent(bundle.userAgent)

                        val metaBuilder = MediaMetadata.Builder()
                            .setTitle(title)
                            .setArtist(artist)
                        if (thumb.isNotEmpty()) {
                            metaBuilder.setArtworkUri(Uri.parse(thumb))
                        }
                        val item = MediaItem.Builder()
                            .setUri(bundle.streamUrl)
                            .setMediaMetadata(metaBuilder.build())
                            .build()
                        controller?.setMediaItem(item)
                        controller?.prepare()
                        controller?.play()

                        val relArr = JSONArray()
                        if (buildRadio) {
                            for (s in bundle.relatedSongs) {
                                val obj = JSONObject()
                                obj.put("url", s.url)
                                obj.put("title", s.title)
                                obj.put("artist", s.artist)
                                obj.put("img", s.thumb)
                                relArr.put(obj)
                            }
                        }
                        evalJs("onNativeStreamReady(${JSONObject.quote(artist)}, $buildRadio, $relArr)")
                    } else {
                        evalJs("onNativeStreamError('Audio stream unavailable')")
                    }
                } catch (e: Exception) {
                    evalJs("onNativeStreamError(${JSONObject.quote(e.message ?: "Playback error")})")
                }
            }
        }

        @JavascriptInterface
        fun togglePlay() {
            runOnUiThread {
                controller?.let { if (it.isPlaying) it.pause() else it.play() }
            }
        }

        @JavascriptInterface
        fun seekToPercent(pct: Double) {
            runOnUiThread {
                controller?.let { c ->
                    if (c.duration > 0) {
                        c.seekTo(((pct / 100.0) * c.duration).toLong())
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        progressJob?.cancel()
        scope.cancel()
    }
}
