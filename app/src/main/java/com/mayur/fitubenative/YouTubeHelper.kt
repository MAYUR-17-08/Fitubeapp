package com.mayur.fitubenative

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

data class SongItem(
    val title: String,
    val artist: String,
    val url: String,
    val thumb: String
)

class OkHttpDownloader : Downloader() {
    private val client = OkHttpClient.Builder()
        .readTimeout(30, TimeUnit.SECONDS)
        .connectTimeout(30, TimeUnit.SECONDS)
        .build()

    override fun execute(request: org.schabi.newpipe.extractor.downloader.Request): Response {
        val httpMethod = request.httpMethod()
        val dataToSend = request.dataToSend()

        val reqBody = when {
            dataToSend != null -> dataToSend.toRequestBody(null)
            httpMethod == "POST" -> ByteArray(0).toRequestBody(null)
            else -> null
        }

        val reqBuilder = Request.Builder()
            .url(request.url())
            .method(httpMethod, reqBody)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0")
            .header("Accept-Language", "en-US,en;q=0.9")

        request.headers().forEach { (k, list) ->
            reqBuilder.removeHeader(k)
            list.forEach { v -> reqBuilder.addHeader(k, v) }
        }

        val resp = client.newCall(reqBuilder.build()).execute()
        val body = resp.body?.string() ?: ""
        return Response(resp.code, resp.message, resp.headers.toMultimap(), body, resp.request.url.toString())
    }
}

object YouTubeHelper {
    private var initialized = false
    private val httpClient = OkHttpClient.Builder()
        .readTimeout(25, TimeUnit.SECONDS)
        .connectTimeout(25, TimeUnit.SECONDS)
        .build()

    fun init() {
        if (!initialized) {
            NewPipe.init(OkHttpDownloader(), Localization("en", "IN"))
            initialized = true
        }
    }

    private fun extractVideoId(url: String): String? {
        val p = Pattern.compile("(?:v=|youtu\\.be/|shorts/)([A-Za-z0-9_-]{11})")
        val m = p.matcher(url)
        return if (m.find()) m.group(1) else null
    }

    fun getSuggestions(query: String): List<String> {
        return try {
            val q = URLEncoder.encode(query, "UTF-8")
            val req = Request.Builder()
                .url("https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&q=$q")
                .build()
            val body = httpClient.newCall(req).execute().body?.string() ?: return emptyList()
            val arr = JSONArray(body).getJSONArray(1)
            val list = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                list.add(arr.getString(i))
            }
            list
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun searchSongs(query: String, singleTracksOnly: Boolean = false): List<SongItem> {
        init()
        val yt = ServiceList.YouTube
        val extractor = yt.getSearchExtractor(query)
        extractor.fetchPage()
        val list = mutableListOf<SongItem>()
        for (item in extractor.initialPage.items) {
            if (item is StreamInfoItem) {
                // Filter out long 1-hour jukeboxes on Home feed so only individual songs appear
                if (singleTracksOnly && (item.duration < 60 || item.duration > 480)) continue
                if (!singleTracksOnly && item.duration < 30) continue

                val thumbUrl = item.thumbnails.lastOrNull()?.url ?: ""
                list.add(
                    SongItem(
                        title = item.name ?: "Unknown",
                        artist = item.uploaderName ?: "YouTube Music",
                        url = item.url,
                        thumb = thumbUrl
                    )
                )
            }
        }
        return list
    }

    data class PlayBundle(
        val streamUrl: String?,
        val relatedSongs: List<SongItem>,
        val userAgent: String
    )

    // Direct InnerTube Android/iOS Client Extractor (Bypasses "The page needs to be reloaded" poToken error)
    private fun fetchInnerTubeAudio(videoId: String): Pair<String, String>? {
        val clients = listOf(
            Triple(
                "ANDROID",
                "19.29.37",
                "com.google.android.youtube/19.29.37 (Linux; U; Android 14; en_US) gzip"
            ),
            Triple(
                "IOS",
                "19.29.1",
                "com.google.ios.youtube/19.29.1 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X;)"
            )
        )

        for ((clientName, clientVersion, ua) in clients) {
            try {
                val payload = JSONObject().apply {
                    put("videoId", videoId)
                    put("context", JSONObject().apply {
                        put("client", JSONObject().apply {
                            put("clientName", clientName)
                            put("clientVersion", clientVersion)
                            put("hl", "en")
                            put("gl", "IN")
                        })
                    })
                    put("playbackContext", JSONObject().apply {
                        put("contentPlaybackContext", JSONObject().apply {
                            put("html5Preference", "HTML5_PREF_WANTS")
                        })
                    })
                }

                val req = Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                    .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .header("User-Agent", ua)
                    .header("Content-Type", "application/json")
                    .build()

                val respBody = httpClient.newCall(req).execute().body?.string() ?: continue
                val json = JSONObject(respBody)
                val streamingData = json.optJSONObject("streamingData") ?: continue
                val adaptive = streamingData.optJSONArray("adaptiveFormats") ?: continue

                var bestM4aUrl: String? = null
                var bestM4aBitrate = -1
                var fallbackAudioUrl: String? = null
                var fallbackBitrate = -1

                for (i in 0 until adaptive.length()) {
                    val fmt = adaptive.getJSONObject(i)
                    val mime = fmt.optString("mimeType", "")
                    val directUrl = fmt.optString("url", "")
                    if (mime.startsWith("audio/") && directUrl.isNotEmpty()) {
                        val bitrate = fmt.optInt("bitrate", 0)
                        if (mime.contains("mp4") && bitrate > bestM4aBitrate) {
                            bestM4aBitrate = bitrate
                            bestM4aUrl = directUrl
                        }
                        if (bitrate > fallbackBitrate) {
                            fallbackBitrate = bitrate
                            fallbackAudioUrl = directUrl
                        }
                    }
                }

                val chosen = bestM4aUrl ?: fallbackAudioUrl
                if (chosen != null) {
                    return Pair(chosen, ua)
                }
            } catch (_: Exception) {
                // Try next client
            }
        }
        return null
    }

    fun getPlayBundle(videoUrl: String): PlayBundle {
        init()
        val videoId = extractVideoId(videoUrl)
        var streamUrl: String? = null
        var streamUa = "com.google.android.youtube/19.29.37 (Linux; U; Android 14; en_US) gzip"
        val related = mutableListOf<SongItem>()

        // 1. Primary: InnerTube Mobile API (fast & avoids WEB reload error)
        if (videoId != null) {
            val ytAudio = fetchInnerTubeAudio(videoId)
            if (ytAudio != null) {
                streamUrl = ytAudio.first
                streamUa = ytAudio.second
            }
        }

        // 2. Fetch related radio tracks (and fallback stream if needed) via NewPipe
        try {
            val yt = ServiceList.YouTube
            val info = StreamInfo.getInfo(yt, videoUrl)
            if (streamUrl == null) {
                val audioStreams = info.audioStreams
                val m4aStream = audioStreams
                    .filter { it.format?.suffix?.equals("m4a", ignoreCase = true) == true }
                    .maxByOrNull { it.averageBitrate }
                streamUrl = (m4aStream ?: audioStreams.maxByOrNull { it.averageBitrate })?.content
                streamUa = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"
            }
            for (item in info.relatedItems) {
                if (item is StreamInfoItem && item.duration in 60..480) {
                    val thumbUrl = item.thumbnails.lastOrNull()?.url ?: ""
                    related.add(
                        SongItem(
                            title = item.name ?: "Unknown",
                            artist = item.uploaderName ?: "YouTube Music",
                            url = item.url,
                            thumb = thumbUrl
                        )
                    )
                }
            }
        } catch (_: Exception) {
            // Even if NewPipe page throws reload error, InnerTube streamUrl will still play!
        }

        // If related items came back empty, search artist/title mix so Radio queue always populates
        if (related.isEmpty() && streamUrl != null) {
            try {
                related.addAll(searchSongs("Bollywood Trending Hit Songs", singleTracksOnly = true))
            } catch (_: Exception) {}
        }

        return PlayBundle(streamUrl, related.take(20), streamUa)
    }
}
