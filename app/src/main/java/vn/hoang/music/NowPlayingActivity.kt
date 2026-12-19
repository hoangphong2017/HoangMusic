package vn.hoang.music

import android.content.ComponentName
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture

class NowPlayingActivity : AppCompatActivity() {

    private var future: ListenableFuture<MediaController>? = null
    private var c: MediaController? = null

    private lateinit var art: ImageView
    private lateinit var titleTv: TextView
    private lateinit var artistTv: TextView
    private lateinit var seek: SeekBar
    private lateinit var tCur: TextView
    private lateinit var tDur: TextView
    private lateinit var bPlay: ImageButton
    private lateinit var bShuffle: ImageButton
    private lateinit var bRepeat: ImageButton
    private lateinit var bSpeed: TextView

    private var dragging = false
    private var lastId: String? = null
    private var artJob = 0
    private val handler = Handler(Looper.getMainLooper())
    private val speeds = floatArrayOf(1f, 1.25f, 1.5f, 2f, 0.75f)

    private val ticker = object : Runnable {
        override fun run() {
            tick()
            handler.postDelayed(this, 500)
        }
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            refreshAll()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_now_playing)
        art = findViewById(R.id.art)
        titleTv = findViewById(R.id.npTitle)
        artistTv = findViewById(R.id.npArtist)
        seek = findViewById(R.id.seek)
        tCur = findViewById(R.id.tCur)
        tDur = findViewById(R.id.tDur)
        bPlay = findViewById(R.id.bPlay)
        bShuffle = findViewById(R.id.bShuffle)
        bRepeat = findViewById(R.id.bRepeat)
        bSpeed = findViewById(R.id.bSpeed)

        findViewById<ImageButton>(R.id.bBack).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.bPrev).setOnClickListener { c?.seekToPrevious() }
        findViewById<ImageButton>(R.id.bNext).setOnClickListener { c?.seekToNext() }
        bPlay.setOnClickListener { c?.let { if (it.isPlaying) it.pause() else it.play() } }
        bShuffle.setOnClickListener { c?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }
        bRepeat.setOnClickListener {
            c?.let {
                it.repeatMode = when (it.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
            }
        }
        bSpeed.setOnClickListener {
            c?.let {
                val cur = it.playbackParameters.speed
                val idx = speeds.indexOfFirst { s -> Math.abs(s - cur) < 0.01f }
                it.setPlaybackSpeed(speeds[(idx + 1) % speeds.size])
            }
        }
        findViewById<ImageButton>(R.id.bTimer).setOnClickListener { showTimerDialog() }

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) tCur.text = fmt(progress.toLong())
            }
            override fun onStartTrackingTouch(sb: SeekBar) {
                dragging = true
            }
            override fun onStopTrackingTouch(sb: SeekBar) {
                c?.seekTo(sb.progress.toLong())
                dragging = false
            }
        })
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val f = MediaController.Builder(this, token).buildAsync()
        future = f
        f.addListener({
            try {
                val ctl = f.get()
                c = ctl
                ctl.addListener(listener)
                refreshAll()
            } catch (e: Exception) {
            }
        }, ContextCompat.getMainExecutor(this))
        handler.post(ticker)
    }

    override fun onStop() {
        handler.removeCallbacks(ticker)
        c?.removeListener(listener)
        future?.let { MediaController.releaseFuture(it) }
        c = null
        future = null
        super.onStop()
    }

    private fun tick() {
        val p = c ?: return
        if (dragging) return
        val d = p.duration
        if (d > 0) {
            seek.max = d.toInt()
            seek.progress = p.currentPosition.toInt()
            tDur.text = fmt(d)
        }
        tCur.text = fmt(p.currentPosition)
    }

    private fun refreshAll() {
        val p = c ?: return
        val item = p.currentMediaItem
        if (item == null) {
            titleTv.text = "Chưa phát bài nào"
            artistTv.text = ""
            return
        }
        titleTv.text = item.mediaMetadata.title ?: "—"
        artistTv.text = item.mediaMetadata.artist ?: ""
        if (item.mediaId != lastId) {
            lastId = item.mediaId
            loadArt(item)
        }
        bPlay.setImageResource(if (p.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        val on = ContextCompat.getColor(this, R.color.accent)
        val off = ContextCompat.getColor(this, R.color.muted)
        bShuffle.setColorFilter(if (p.shuffleModeEnabled) on else off)
        bRepeat.setImageResource(if (p.repeatMode == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat)
        bRepeat.setColorFilter(if (p.repeatMode == Player.REPEAT_MODE_OFF) off else on)
        bSpeed.text = "${p.playbackParameters.speed}x"
        tick()
    }

    private fun showPlaceholder() {
        art.setImageResource(R.drawable.ic_music)
        art.setPadding(120, 120, 120, 120)
        art.imageTintList = ContextCompat.getColorStateList(this, R.color.accent)
    }

    private fun loadArt(item: MediaItem) {
        val my = ++artJob
        showPlaceholder()
        val id = item.mediaId.toLongOrNull() ?: return
        val songUri = ContentUris.withAppendedId(Library.collection(), id)
        val artUri = item.mediaMetadata.artworkUri
        Thread {
            val bmp: Bitmap? = try {
                if (Build.VERSION.SDK_INT >= 29) {
                    contentResolver.loadThumbnail(songUri, Size(700, 700), null)
                } else if (artUri != null) {
                    contentResolver.openInputStream(artUri)?.use { BitmapFactory.decodeStream(it) }
                } else null
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                if (my == artJob && !isDestroyed && bmp != null) {
                    art.setPadding(0, 0, 0, 0)
                    art.imageTintList = null
                    art.setImageBitmap(bmp)
                }
            }
        }.start()
    }

    private fun showTimerDialog() {
        val labels = arrayOf("Tắt hẹn giờ", "15 phút", "30 phút", "45 phút", "60 phút", "90 phút")
        val mins = intArrayOf(0, 15, 30, 45, 60, 90)
        AlertDialog.Builder(this)
            .setTitle("Hẹn giờ tắt nhạc")
            .setItems(labels) { _, i ->
                val args = Bundle().apply { putInt("min", mins[i]) }
                c?.sendCustomCommand(SessionCommand(PlaybackService.CMD_SLEEP, Bundle.EMPTY), args)
                Toast.makeText(
                    this,
                    if (mins[i] == 0) "Đã tắt hẹn giờ" else "Nhạc sẽ dừng sau ${mins[i]} phút",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .show()
    }
}
