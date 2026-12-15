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
    private const val YT_API_KEY = "AIzaSyCvDdCqIRVDxoLl93xB14caYMf5EHOLzt0"

    private var initialized = false
    private val httpClient = OkHttpClient.Builder()
        .readTimeout(25, TimeUnit.SECONDS)
        .connectTimeout(25, TimeUnit.SECONDS)
        .build()

    private val nonMusicKeywords = listOf(
        "trailer", "teaser", "reaction", "full movie", "episode",
        "gameplay", "review", "vlog", "podcast", "unboxing",
        "tutorial", "interview", "jukebox", "nonstop", "mashup"
    )

    fun init() {
        if (!initialized) {
            NewPipe.init(OkHttpDownloader(), Localization("en", "IN"))
            initialized = true
        }
    }

    private fun isMusicTrack(title: String): Boolean {
        val lower = title.lowercase()
        return nonMusicKeywords.none { lower.contains(it) }
    }

    private fun cleanHtml(text: String): String {
        return text.replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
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
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun searchViaDataApi(query: String, singleTracksOnly: Boolean): List<SongItem> {
        if (!YT_API_KEY.startsWith("AIza")) return emptyList()
        return try {
            val q = URLEncoder.encode(query, "UTF-8")
            val durationParam = if (singleTracksOnly) "&videoDuration=medium" else ""
            val apiUrl = "https://www.googleapis.com/youtube/v3/search?videoEmbeddable=true&part=snippet&type=video&videoCategoryId=10&maxResults=25&regionCode=IN$durationParam&q=$q&key=$YT_API_KEY"
            val req = Request.Builder().url(apiUrl).build()
            val body = httpClient.newCall(req).execute().body?.string() ?: return emptyList()
            val items = JSONObject(body).optJSONArray("items") ?: return emptyList()
            val list = mutableListOf<SongItem>()
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                val vid = item.optJSONObject("id")?.optString("videoId") ?: continue
                val snippet = item.optJSONObject("snippet") ?: continue
                val rawTitle = cleanHtml(snippet.optString("title", "Unknown"))
                if (!isMusicTrack(rawTitle)) continue

                val thumbs = snippet.optJSONObject("thumbnails")
                val thumbUrl = thumbs?.optJSONObject("high")?.optString("url")
                    ?: thumbs?.optJSONObject("medium")?.optString("url")
                    ?: ""
                list.add(
                    SongItem(
                        title = rawTitle,
                        artist = cleanHtml(snippet.optString("channelTitle", "YouTube Music")),
                        url = "https://www.youtube.com/watch?v=$vid",
                        thumb = thumbUrl
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun searchSongs(query: String, singleTracksOnly: Boolean = false): List<SongItem> {
        val apiResults = searchViaDataApi(query, singleTracksOnly)
        if (apiResults.isNotEmpty()) return apiResults

        init()
        val yt = ServiceList.YouTube
        val extractor = yt.getSearchExtractor(query)
        extractor.fetchPage()
        val list = mutableListOf<SongItem>()
        for (item in extractor.initialPage.items) {
            if (item is StreamInfoItem) {
                val name = item.name ?: continue
                if (!isMusicTrack(name)) continue
                if (singleTracksOnly && (item.duration < 60 || item.duration > 480)) continue
                if (!singleTracksOnly && item.duration < 30) continue

                val thumbUrl = item.thumbnails.lastOrNull()?.url ?: ""
                list.add(
                    SongItem(
                        title = name,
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

    // Extracts unencrypted direct audio URLs using ANDROID_VR & TVHTML5_EMBED InnerTube clients
    private fun fetchInnerTubeAudio(videoId: String): Pair<String, String>? {
        data class ClientSpec(
            val name: String,
            val version: String,
            val ua: String,
            val extraClientFields: Map<String, Any>,
            val isEmbed: Boolean = false
        )

        val clients = listOf(
            ClientSpec(
                name = "ANDROID_VR",
                version = "1.60.19",
                ua = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                extraClientFields = mapOf(
                    "deviceMake" to "Oculus",
                    "deviceModel" to "Quest 3",
                    "androidSdkVersion" to 32,
                    "osName" to "Android",
                    "osVersion" to "12L"
                )
            ),
            ClientSpec(
                name = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
                version = "2.0",
                ua = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
                extraClientFields = emptyMap(),
                isEmbed = true
            ),
            ClientSpec(
                name = "IOS",
                version = "20.10.4",
                ua = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                extraClientFields = mapOf(
                    "deviceMake" to "Apple",
                    "deviceModel" to "iPhone16,2"
                )
            )
        )

        for (spec in clients) {
            try {
                val clientObj = JSONObject().apply {
                    put("clientName", spec.name)
                    put("clientVersion", spec.version)
                    put("hl", "en")
                    put("gl", "IN")
                    spec.extraClientFields.forEach { (k, v) -> put(k, v) }
                }

                val contextObj = JSONObject().apply {
                    put("client", clientObj)
                    if (spec.isEmbed) {
                        put("thirdParty", JSONObject().apply {
                            put("embedUrl", "https://www.youtube.com/")
                        })
                    }
                }

                val payload = JSONObject().apply {
                    put("videoId", videoId)
                    put("context", contextObj)
                    put("contentCheckOk", true)
                    put("racyCheckOk", true)
                }

                val req = Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                    .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .header("User-Agent", spec.ua)
                    .header("Content-Type", "application/json")
                    .build()

                val respBody = httpClient.newCall(req).execute().body?.string() ?: continue
                val json = JSONObject(respBody)
                val streamingData = json.optJSONObject("streamingData") ?: continue

                var bestM4aUrl: String? = null
                var bestM4aBitrate = -1
                var fallbackAudioUrl: String? = null
                var fallbackBitrate = -1

                val adaptive = streamingData.optJSONArray("adaptiveFormats")
                if (adaptive != null) {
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
                }

                // Also check combined formats if adaptive audio had no direct url
                if (bestM4aUrl == null && fallbackAudioUrl == null) {
                    val formats = streamingData.optJSONArray("formats")
                    if (formats != null && formats.length() > 0) {
                        val directUrl = formats.getJSONObject(0).optString("url", "")
                        if (directUrl.isNotEmpty()) fallbackAudioUrl = directUrl
                    }
                }

                val chosen = bestM4aUrl ?: fallbackAudioUrl
                if (chosen != null) return Pair(chosen, spec.ua)
            } catch (_: Exception) {}
        }
        return null
    }

    private fun postInnerTube(endpoint: String, payload: String): String {
        return try {
            val conn = java.net.URL("https://www.youtube.com/youtubei/v1/$endpoint?prettyPrint=false").openConnection() as java.net.HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 7000
            conn.readTimeout = 7000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0.0.0 Safari/537.36")
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode in 200..299) conn.inputStream.bufferedReader().use { it.readText() } else ""
        } catch (_: Exception) { "" }
    }

    fun getRelatedSongs(videoUrl: String, title: String, artist: String): List<SongItem> {
        init()
        val results = ArrayList<SongItem>()
        val seenKeys = HashSet<String>()
        val banned = listOf("jukebox", "nonstop", "non-stop", "mashup", "full album", "all songs", "compilation", "1 hour", "best of", "top 10", "top 20", "slowed", "reverb", "status", "ringtone", "cover", "karaoke", "instrumental")
        fun normKey(t: String): String = t.lowercase().replace(Regex("""\(.*?\)|\[.*?\]|8k|4k|hd|official|lyrical|full video|video song|audio|song""", RegexOption.IGNORE_CASE), "").replace(Regex("""[^a-z0-9]"""), "").take(18)
        val baseKey = normKey(title)
        if (baseKey.isNotEmpty()) seenKeys.add(baseKey)
        val artistKey = artist.lowercase().trim()
        var sameArtist = 0

        val vid = Regex("""(?:v=|youtu\.be/|embed/)([a-zA-Z0-9_-]{11})""").find(videoUrl)?.groupValues?.getOrNull(1) ?: ""
        if (vid.isNotEmpty()) {
            val payload = org.json.JSONObject().apply {
                put("context", org.json.JSONObject().put("client", org.json.JSONObject().apply {
                    put("clientName", "WEB_REMIX")
                    put("clientVersion", "1.20240501.01.00")
                    put("hl", "en")
                    put("gl", "IN")
                }))
                put("videoId", vid)
                put("playlistId", "RDAMVM$vid")
            }.toString()
            val raw = postInnerTube("next", payload)
            if (raw.isNotEmpty()) {
                try {
                    val rendererRegex = Regex(""""playlistPanelVideoRenderer":\{"title":\{"runs":\[\{"text":"([^"]+)"\}\][\s\S]{0,1200}?"videoId":"([a-zA-Z0-9_-]{11})"""")
                    val bylineRegex = Regex(""""longBylineText":\{"runs":\[\{"text":"([^"]+)"""")
                    for (m in rendererRegex.findAll(raw)) {
                        val rTitle = m.groupValues[1]
                        val rVid = m.groupValues[2]
                        if (rVid == vid) continue
                        val tLow = rTitle.lowercase()
                        if (banned.any { tLow.contains(it) }) continue
                        val k = normKey(rTitle)
                        if (k.isEmpty() || seenKeys.contains(k)) continue
                        val rArtist = bylineRegex.find(m.value)?.groupValues?.getOrNull(1) ?: "YouTube Music"
                        val aLow = rArtist.lowercase()
                        if (artistKey.isNotEmpty() && (aLow.contains(artistKey) || tLow.contains(artistKey))) {
                            if (sameArtist >= 1) continue
                            sameArtist++
                        }
                        seenKeys.add(k)
                        results.add(SongItem("https://www.youtube.com/watch?v=$rVid", rTitle, rArtist, "https://i.ytimg.com/vi/$rVid/hqdefault.jpg"))
                        if (results.size >= 6) break
                    }
                } catch (_: Exception) {}
            }
        }

        if (results.size < 6) {
            val cleanTitle = title.replace(Regex("""\(.*?\)|\[.*?\]|8k|4k|official|lyrical|full video|video song|audio""", RegexOption.IGNORE_CASE), "").trim()
            val fallbackQ = if (cleanTitle.isNotEmpty()) "$cleanTitle bollywood hit songs" else "bollywood romantic hit songs"
            for (s in searchSongs(fallbackQ, true)) {
                val tLow = s.title.lowercase()
                if (banned.any { tLow.contains(it) }) continue
                val k = normKey(s.title)
                if (k.isEmpty() || seenKeys.contains(k)) continue
                val aLow = s.artist.lowercase()
                if (artistKey.isNotEmpty() && (aLow.contains(artistKey) || tLow.contains(artistKey))) {
                    if (sameArtist >= 1) continue
                    sameArtist++
                }
                seenKeys.add(k)
                results.add(s)
                if (results.size >= 6) break
            }
        }
        return results.take(6)
    }



    fun searchByCategory(qText: String, catName: String): org.json.JSONArray {
        init()
        val arr = org.json.JSONArray()
        val param = when (catName) {
            "Playlists" -> "EgIQAw%3D%3D"
            "Albums" -> "EgIQAw%3D%3D"
            "Artists" -> "EgIQAg%3D%3D"
            else -> "EgIQAQ%3D%3D"
        }
        val searchQ = if (catName == "Albums") "$qText full album" else qText
        val payload = org.json.JSONObject().apply {
            put("context", org.json.JSONObject().put("client", org.json.JSONObject().apply {
                put("clientName", "WEB")
                put("clientVersion", "2.20240501.00.00")
                put("hl", "en")
                put("gl", "IN")
            }))
            put("query", searchQ)
            put("params", param)
        }.toString()
        val raw = postInnerTube("search", payload)
        if (raw.isNotEmpty()) {
            try {
                when (catName) {
                    "Playlists", "Albums" -> {
                        val plRegex = Regex(""""playlistRenderer":\{"playlistId":"([^"]+)","title":\{"simpleText":"([^"]+)"""")
                        for (m in plRegex.findAll(raw)) {
                            val pid = m.groupValues[1]
                            val pTitle = m.groupValues[2]
                            val slice = raw.substring(m.range.first, minOf(raw.length, m.range.first + 1800))
                            val vMatch = Regex(""""videoId":"([a-zA-Z0-9_-]{11})"""").find(slice)
                            val thumb = if (vMatch != null) "https://i.ytimg.com/vi/${vMatch.groupValues[1]}/hqdefault.jpg" else ""
                            arr.put(org.json.JSONObject().apply {
                                put("type", if (catName == "Albums") "album" else "playlist")
                                put("url", "https://www.youtube.com/playlist?list=$pid")
                                put("title", pTitle)
                                put("artist", if (catName == "Albums") "Album" else "Playlist")
                                put("img", thumb)
                            })
                            if (arr.length() >= 15) break
                        }
                    }
                    "Artists" -> {
                        val chRegex = Regex(""""channelRenderer":\{"channelId":"([^"]+)","title":\{"simpleText":"([^"]+)"""")
                        for (m in chRegex.findAll(raw)) {
                            val cid = m.groupValues[1]
                            val cTitle = m.groupValues[2]
                            val slice = raw.substring(m.range.first, minOf(raw.length, m.range.first + 1500))
                            val tMatch = Regex(""""url":"(https://yt3\.[^"]+)"""").find(slice)
                            val thumb = tMatch?.groupValues?.getOrNull(1) ?: ""
                            arr.put(org.json.JSONObject().apply {
                                put("type", "artist")
                                put("url", "https://www.youtube.com/channel/$cid")
                                put("title", cTitle)
                                put("artist", "Artist")
                                put("img", thumb)
                            })
                            if (arr.length() >= 15) break
                        }
                    }
                    else -> {}
                }
            } catch (_: Exception) {}
        }
        if (arr.length() == 0) {
            val qMod = when (catName) {
                "Playlists" -> "$qText best playlist jukebox"
                "Albums" -> "$qText full album songs"
                "Artists" -> "$qText official artist songs"
                else -> qText
            }
            val single = (catName == "Songs")
            for (s in searchSongs(qMod, single)) {
                arr.put(org.json.JSONObject().apply {
                    put("type", if (single) "song" else "playlist")
                    put("url", s.url)
                    put("title", s.title)
                    put("artist", s.artist)
                    put("img", s.thumb)
                })
            }
        }
        return arr
    }

    fun getPlaylistTracksJson(pUrl: String): org.json.JSONArray {
        init()
        val arr = org.json.JSONArray()
        val pid = Regex("""[?&]list=([a-zA-Z0-9_-]+)""").find(pUrl)?.groupValues?.getOrNull(1) ?: ""
        if (pid.isNotEmpty()) {
            val payload = org.json.JSONObject().apply {
                put("context", org.json.JSONObject().put("client", org.json.JSONObject().apply {
                    put("clientName", "WEB")
                    put("clientVersion", "2.20240501.00.00")
                    put("hl", "en")
                    put("gl", "IN")
                }))
                put("browseId", "VL$pid")
            }.toString()
            val raw = postInnerTube("browse", payload)
            if (raw.isNotEmpty()) {
                try {
                    val vRegex = Regex(""""playlistVideoRenderer":\{"videoId":"([a-zA-Z0-9_-]{11})"[\s\S]{0,1200}?"title":\{"runs":\[\{"text":"([^"]+)"""")
                    val seen = java.util.HashSet<String>()
                    for (m in vRegex.findAll(raw)) {
                        val vid = m.groupValues[1]
                        if (!seen.add(vid)) continue
                        val vTitle = m.groupValues[2]
                        val ownerMatch = Regex(""""shortBylineText":\{"runs":\[\{"text":"([^"]+)"""").find(m.value)
                        val artist = ownerMatch?.groupValues?.getOrNull(1) ?: "YouTube Music"
                        arr.put(org.json.JSONObject().apply {
                            put("url", "https://www.youtube.com/watch?v=$vid")
                            put("title", vTitle)
                            put("artist", artist)
                            put("img", "https://i.ytimg.com/vi/$vid/hqdefault.jpg")
                        })
                        if (arr.length() >= 25) break
                    }
                } catch (_: Exception) {}
            }
        }
        return arr
    }

    fun getPlayBundle(    fun getPlayBundle(    fun getPlayBundle(videoUrl: String): PlayBundle {
        init()
        val videoId = extractVideoId(videoUrl)
        var streamUrl: String? = null
        var streamUa = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
        val related = mutableListOf<SongItem>()
        var songArtist = ""

        if (videoId != null) {
            val ytAudio = fetchInnerTubeAudio(videoId)
            if (ytAudio != null) {
                streamUrl = ytAudio.first
                streamUa = ytAudio.second
            }
        }

        try {
            val yt = ServiceList.YouTube
            val info = StreamInfo.getInfo(yt, videoUrl)
            songArtist = info.uploaderName ?: ""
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
                    val name = item.name ?: continue
                    if (!isMusicTrack(name)) continue
                    val thumbUrl = item.thumbnails.lastOrNull()?.url ?: ""
                    related.add(
                        SongItem(
                            title = name,
                            artist = item.uploaderName ?: "YouTube Music",
                            url = item.url,
                            thumb = thumbUrl
                        )
                    )
                }
            }
        } catch (_: Exception) {}

        if (related.isEmpty() && streamUrl != null) {
            val radioQuery = if (songArtist.isNotEmpty()) "$songArtist hit songs audio" else "Bollywood Romantic Hit Songs"
            related.addAll(searchSongs(radioQuery, singleTracksOnly = true))
        }

        return PlayBundle(streamUrl, related.take(20), streamUa)
    }
}
