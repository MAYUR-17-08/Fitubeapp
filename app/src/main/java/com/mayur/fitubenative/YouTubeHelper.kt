package com.mayur.fitubenative

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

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
    private val suggestClient = OkHttpClient()

    fun init() {
        if (!initialized) {
            NewPipe.init(OkHttpDownloader(), Localization("en", "IN"))
            initialized = true
        }
    }

    fun getSuggestions(query: String): List<String> {
        return try {
            val q = URLEncoder.encode(query, "UTF-8")
            val req = Request.Builder()
                .url("https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&q=$q")
                .build()
            val body = suggestClient.newCall(req).execute().body?.string() ?: return emptyList()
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

    fun searchSongs(query: String): List<SongItem> {
        init()
        val yt = ServiceList.YouTube
        val extractor = yt.getSearchExtractor(query)
        extractor.fetchPage()
        val list = mutableListOf<SongItem>()
        for (item in extractor.initialPage.items) {
            if (item is StreamInfoItem && item.duration > 30) {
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
        val relatedSongs: List<SongItem>
    )

    fun getPlayBundle(videoUrl: String): PlayBundle {
        init()
        val yt = ServiceList.YouTube
        val info = StreamInfo.getInfo(yt, videoUrl)

        // Prefer m4a/mp4 audio first for maximum Android ExoPlayer compatibility, then webm/opus
        val audioStreams = info.audioStreams
        val m4aStream = audioStreams
            .filter { it.format?.suffix?.equals("m4a", ignoreCase = true) == true }
            .maxByOrNull { it.averageBitrate }
        val bestStream = m4aStream ?: audioStreams.maxByOrNull { it.averageBitrate }

        // Extract YT Music style Up Next / Related Radio Recommendations
        val related = mutableListOf<SongItem>()
        for (item in info.relatedItems) {
            if (item is StreamInfoItem && item.duration in 45..900) {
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

        return PlayBundle(bestStream?.content, related.take(20))
    }
}
