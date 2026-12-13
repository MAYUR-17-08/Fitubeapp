package com.mayur.fitubenative

import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.*

class MainActivity : AppCompatActivity() {

    private var controller: MediaController? = null
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var currentQueue: List<SongItem> = emptyList()
    private var currentIndex = -1

    private lateinit var rvSongs: RecyclerView
    private lateinit var progressBar: ProgressBar
    private lateinit var miniPlayer: LinearLayout
    private lateinit var miniTitle: TextView
    private lateinit var miniArtist: TextView
    private lateinit var miniThumb: ImageView
    private lateinit var btnPlayPause: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        rvSongs = findViewById(R.id.rvSongs)
        progressBar = findViewById(R.id.progressBar)
        miniPlayer = findViewById(R.id.miniPlayer)
        miniTitle = findViewById(R.id.miniTitle)
        miniArtist = findViewById(R.id.miniArtist)
        miniThumb = findViewById(R.id.miniThumb)
        btnPlayPause = findViewById(R.id.btnPlayPause)

        val etSearch = findViewById<EditText>(R.id.etSearch)
        val btnSearch = findViewById<Button>(R.id.btnSearch)
        val btnNext = findViewById<Button>(R.id.btnNext)

        rvSongs.layoutManager = LinearLayoutManager(this)

        // Connect to Native Background MediaSessionService
        val sessionToken = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val controllerFuture = MediaController.Builder(this, sessionToken).buildAsync()
        controllerFuture.addListener({
            controller = controllerFuture.get()
            controller?.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    btnPlayPause.text = if (isPlaying) "Pause" else "Play"
                }
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED) playNext()
                }
            })
        }, MoreExecutors.directExecutor())

        btnSearch.setOnClickListener {
            val q = etSearch.text.toString().trim()
            if (q.isNotEmpty()) performSearch(q)
        }

        etSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                val q = etSearch.text.toString().trim()
                if (q.isNotEmpty()) performSearch(q)
                true
            } else false
        }

        btnPlayPause.setOnClickListener {
            controller?.let {
                if (it.isPlaying) it.pause() else it.play()
            }
        }

        btnNext.setOnClickListener { playNext() }

        // Default Trending Songs Load
        performSearch("Top Bollywood Songs")
    }

    private fun performSearch(query: String) {
        progressBar.visibility = View.VISIBLE
        scope.launch {
            try {
                val results = withContext(Dispatchers.IO) { YouTubeHelper.searchSongs(query) }
                currentQueue = results
                rvSongs.adapter = SongAdapter(results) { index -> playSongAt(index) }
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "Error: ${e.message}", Toast.LENGTH_SHORT).show()
            } finally {
                progressBar.visibility = View.GONE
            }
        }
    }

    private fun playSongAt(index: Int) {
        if (index < 0 || index >= currentQueue.size) return
        currentIndex = index
        val song = currentQueue[index]

        miniPlayer.visibility = View.VISIBLE
        miniTitle.text = song.title
        miniArtist.text = "Loading audio..."
        Glide.with(this).load(song.thumb).into(miniThumb)

        scope.launch {
            try {
                val streamUrl = withContext(Dispatchers.IO) { YouTubeHelper.getAudioStreamUrl(song.url) }
                if (streamUrl != null) {
                    miniArtist.text = song.artist
                    val metadata = MediaMetadata.Builder()
                        .setTitle(song.title)
                        .setArtist(song.artist)
                        .setArtworkUri(Uri.parse(song.thumb))
                        .build()
                    val mediaItem = MediaItem.Builder()
                        .setUri(streamUrl)
                        .setMediaMetadata(metadata)
                        .build()
                    controller?.setMediaItem(mediaItem)
                    controller?.prepare()
                    controller?.play()
                } else {
                    miniArtist.text = "Stream unavailable"
                }
            } catch (e: Exception) {
                miniArtist.text = "Playback error"
            }
        }
    }

    private fun playNext() {
        if (currentQueue.isEmpty()) return
        val next = (currentIndex + 1) % currentQueue.size
        playSongAt(next)
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }
}

class SongAdapter(
    private val items: List<SongItem>,
    private val onClick: (Int) -> Unit
) : RecyclerView.Adapter<SongAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val img: ImageView = v.findViewById(R.id.imgThumb)
        val title: TextView = v.findViewById(R.id.tvTitle)
        val artist: TextView = v.findViewById(R.id.tvArtist)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_song, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.title.text = item.title
        holder.artist.text = item.artist
        Glide.with(holder.itemView.context).load(item.thumb).into(holder.img)
        holder.itemView.setOnClickListener { onClick(position) }
    }

    override fun getItemCount() = items.size
}
