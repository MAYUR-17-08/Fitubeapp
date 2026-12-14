package com.mayur.fitubenative

import android.Manifest
import android.content.ComponentName
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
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

        // Catch any unexpected crash and show message instead of closing silently
        Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
            runOnUiThread {
                Toast.makeText(this, "Crash: ${throwable.message}", Toast.LENGTH_LONG).show()
            }
        }

        setContentView(R.layout.activity_main)

        // Request Notification permission on Android 13+ for background media controls
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }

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

        try {
            val sessionToken = SessionToken(this, ComponentName(this, PlaybackService::class.java))
            val controllerFuture = MediaController.Builder(this, sessionToken).buildAsync()
            controllerFuture.addListener({
                try {
                    controller = controllerFuture.get()
                    controller?.addListener(object : Player.Listener {
                        override fun onIsPlayingChanged(isPlaying: Boolean) {
                            btnPlayPause.text = if (isPlaying) "Pause" else "Play"
                        }
                        override fun onPlaybackStateChanged(state: Int) {
                            if (state == Player.STATE_ENDED) playNext()
                        }
                    })
                } catch (e: Exception) {
                    Toast.makeText(this, "Player init error: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }, MoreExecutors.directExecutor())
        } catch (e: Exception) {
            Toast.makeText(this, "Service error: ${e.message}", Toast.LENGTH_SHORT).show()
        }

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
                Toast.makeText(this@MainActivity, "Search error: ${e.message}", Toast.LENGTH_LONG).show()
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
        if (song.thumb.isNotEmpty()) {
            Glide.with(this).load(song.thumb).into(miniThumb)
        }

        scope.launch {
            try {
                val streamUrl = withContext(Dispatchers.IO) { YouTubeHelper.getAudioStreamUrl(song.url) }
                if (streamUrl != null) {
                    miniArtist.text = song.artist
                    val metadataBuilder = MediaMetadata.Builder()
                        .setTitle(song.title)
                        .setArtist(song.artist)
                    if (song.thumb.isNotEmpty()) {
                        metadataBuilder.setArtworkUri(Uri.parse(song.thumb))
                    }
                    val mediaItem = MediaItem.Builder()
                        .setUri(streamUrl)
                        .setMediaMetadata(metadataBuilder.build())
                        .build()
                    controller?.setMediaItem(mediaItem)
                    controller?.prepare()
                    controller?.play()
                } else {
                    miniArtist.text = "Stream unavailable"
                }
            } catch (e: Exception) {
                miniArtist.text = "Error: ${e.message}"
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
        if (item.thumb.isNotEmpty()) {
            Glide.with(holder.itemView.context).load(item.thumb).into(holder.img)
        }
        holder.itemView.setOnClickListener { onClick(position) }
    }

    override fun getItemCount() = items.size
}
