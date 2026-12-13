package com.mayur.fitubenative

import okhttp3.OkHttpClient
import okhttp3.Request
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.stream.StreamInfoItem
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
        .build()

    override fun execute(request: org.schabi.newpipe.extractor.downloader.Request): Response {
        val reqBuilder = Request.Builder().url(request.url())
        request.headers().forEach { (k, list) ->
            list.forEach { v -> reqBuilder.addHeader(k, v) }
        }
        val resp = client.newCall(reqBuilder.build()).execute()
        val body = resp.body?.string() ?: ""
        return Response(resp.code, resp.message, resp.headers.toMultimap(), body, resp.request.url.toString())
    }
}

object YouTubeHelper {
    private var initialized = false

    fun init() {
        if (!initialized) {
            NewPipe.init(OkHttpDownloader())
            initialized = true
        }
    }

    fun searchSongs(query: String): List<SongItem> {
        init()
        val yt = ServiceList.YouTube
        val extractor = yt.getSearchExtractor(query)
        extractor.fetchPage()
        val list = mutableListOf<SongItem>()
        for (item in extractor.initialPage.items) {
            if (item is StreamInfoItem) {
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

    fun getAudioStreamUrl(videoUrl: String): String? {
        init()
        val yt = ServiceList.YouTube
        val streamExtractor = yt.getStreamExtractor(videoUrl)
        streamExtractor.fetchPage()
        val audioStreams = streamExtractor.audioStreams
        return audioStreams.maxByOrNull { it.averageBitrate }?.content
    }
}
