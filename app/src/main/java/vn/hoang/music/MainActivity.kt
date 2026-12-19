package vn.hoang.music

import android.Manifest
import android.app.RecoverableSecurityException
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.tabs.TabLayout
import com.google.common.util.concurrent.ListenableFuture
import java.text.Collator
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var toolbar: MaterialToolbar
    private lateinit var tabs: TabLayout
    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var info: TextView
    private lateinit var mini: View
    private lateinit var miniTitle: TextView
    private lateinit var miniSub: TextView
    private lateinit var miniPlay: ImageButton
    private lateinit var miniProgress: ProgressBar
    private lateinit var prefs: SharedPreferences

    private val adapter = RowAdapter({ onRowClick(it) }, { onRowLong(it) })
    private val io = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private var all: List<Song> = emptyList()
    private var shown: List<Song> = emptyList()
    private var tab = 0
    private var group: String? = null
    private var groupLabel = ""
    private var query = ""
    private var permBlocked = false

    private var controller: MediaController? = null
    private var future: ListenableFuture<MediaController>? = null

    private val backCb = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            group = null
            refresh()
        }
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            updateMini()
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            updateMini()
            handler.postDelayed(this, 500)
        }
    }

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (hasAudioPermission()) {
                permBlocked = false
                loadLibrary(false)
            } else {
                permBlocked = !shouldShowRequestPermissionRationale(audioPerm())
                showNoPermission()
            }
        }

    private fun audioPerm() =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun hasAudioPermission() =
        ContextCompat.checkSelfPermission(this, audioPerm()) == PackageManager.PERMISSION_GRANTED

    private fun requestPerms() {
        val p = mutableListOf(audioPerm())
        if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT <= 28) p.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        permLauncher.launch(p.toTypedArray())
    }

    private fun showNoPermission() {
        empty.visibility = View.VISIBLE
        empty.text = if (permBlocked)
            "Ứng dụng chưa được cấp quyền đọc nhạc.\nChạm vào đây để mở Cài đặt và cấp quyền “Nhạc và âm thanh”."
        else
            "Cần quyền truy cập nhạc để quét bài hát.\nChạm vào đây để cấp quyền."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = getSharedPreferences("hoang_music", MODE_PRIVATE)

        toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        tabs = findViewById(R.id.tabs)
        list = findViewById(R.id.list)
        empty = findViewById(R.id.empty)
        info = findViewById(R.id.info)
        mini = findViewById(R.id.mini)
        miniTitle = findViewById(R.id.miniTitle)
        miniSub = findViewById(R.id.miniSub)
        miniPlay = findViewById(R.id.miniPlay)
        miniProgress = findViewById(R.id.miniProgress)

        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        onBackPressedDispatcher.addCallback(this, backCb)

        listOf("Bài hát", "Album", "Nghệ sĩ", "Thư mục").forEach { tabs.addTab(tabs.newTab().setText(it)) }
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(t: TabLayout.Tab) {
                tab = t.position
                group = null
                refresh()
                list.scrollToPosition(0)
            }
            override fun onTabUnselected(t: TabLayout.Tab) {}
            override fun onTabReselected(t: TabLayout.Tab) {
                group = null
                refresh()
            }
        })

        empty.setOnClickListener {
            if (!hasAudioPermission()) {
                if (permBlocked) {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                    )
                } else requestPerms()
            } else if (all.isEmpty()) loadLibrary(true)
        }

        mini.setOnClickListener { startActivity(Intent(this, NowPlayingActivity::class.java)) }
        miniPlay.setOnClickListener {
            controller?.let { if (it.isPlaying) it.pause() else it.play() }
        }

        if (hasAudioPermission()) loadLibrary(false) else {
            showNoPermission()
            requestPerms()
        }
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val f = MediaController.Builder(this, token).buildAsync()
        future = f
        f.addListener({
            try {
                val c = f.get()
                controller = c
                c.addListener(listener)
                updateMini()
            } catch (e: Exception) {
            }
        }, ContextCompat.getMainExecutor(this))
        handler.post(ticker)
    }

    override fun onStop() {
        handler.removeCallbacks(ticker)
        controller?.removeListener(listener)
        future?.let { MediaController.releaseFuture(it) }
        controller = null
        future = null
        super.onStop()
    }

    // ---------- Thư viện ----------
    private fun minDuration(): Long = if (prefs.getBoolean("short", false)) 0L else 15_000L

    private fun loadLibrary(toast: Boolean) {
        empty.visibility = View.VISIBLE
        empty.text = "Đang quét nhạc trong máy…"
        val minDur = minDuration()
        io.execute {
            val songs = try {
                Library.load(this, minDur)
            } catch (e: Exception) {
                emptyList()
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                all = songs
                group = null
                refresh()
                if (toast) Toast.makeText(this, "Tìm thấy ${songs.size} bài hát", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun groupKeyOf(s: Song): String = when (tab) {
        1 -> "${s.albumId}|${s.album}"
        2 -> s.artist
        else -> s.folder
    }

    private fun groupLabelOf(s: Song): String = when (tab) {
        1 -> s.album
        2 -> s.artist
        else -> s.folder.substringAfterLast('/').ifEmpty { "/" }
    }

    private fun refresh() {
        val q = fold(query.trim())
        val filtered = if (q.isEmpty()) all else all.filter { it.key.contains(q) }
        val rows = ArrayList<Row>()
        if (tab == 0 || group != null) {
            val songs = if (tab == 0) filtered else filtered.filter { groupKeyOf(it) == group }
            shown = songs
            songs.forEachIndexed { i, s ->
                rows.add(Row(s.title, "${s.artist} • ${s.album}", fmt(s.duration), R.drawable.ic_music, i, s, null))
            }
            info.text = "${songs.size} bài hát"
        } else {
            shown = emptyList()
            val map = LinkedHashMap<String, MutableList<Song>>()
            for (s in filtered) map.getOrPut(groupKeyOf(s)) { ArrayList() }.add(s)
            val coll = Collator.getInstance(Locale.forLanguageTag("vi"))
            val entries = map.entries
                .map { Triple(it.key, groupLabelOf(it.value[0]), it.value) }
                .sortedWith(Comparator { a, b -> coll.compare(a.second, b.second) })
            for ((key, label, songs) in entries) {
                val sub = when (tab) {
                    1 -> "${songs[0].artist} • ${songs.size} bài hát"
                    3 -> "${songs.size} bài hát • ${songs[0].folder}"
                    else -> "${songs.size} bài hát"
                }
                rows.add(
                    Row(label, sub, "", if (tab == 3) R.drawable.ic_folder else R.drawable.ic_music, -1, null, key)
                )
            }
            info.text = "${rows.size} mục"
        }
        adapter.submit(rows)
        if (rows.isEmpty()) {
            empty.visibility = View.VISIBLE
            empty.text = if (all.isEmpty())
                "Không tìm thấy bài hát nào.\nHãy mở menu ⋮ và chọn “Quét sâu toàn bộ bộ nhớ”."
            else "Không có kết quả phù hợp."
        } else empty.visibility = View.GONE
        supportActionBar?.title = if (group != null) groupLabel else getString(R.string.app_name)
        supportActionBar?.setDisplayHomeAsUpEnabled(group != null)
        backCb.isEnabled = group != null
        updateMini()
    }

    private fun onRowClick(r: Row) {
        if (r.song != null) {
            playShown(r.pos, false)
        } else {
            group = r.groupKey
            groupLabel = r.title
            refresh()
            list.scrollToPosition(0)
        }
    }

    private fun playShown(index: Int, shuffle: Boolean) {
        val c = controller
        if (c == null) {
            Toast.makeText(this, "Đang kết nối trình phát, thử lại sau giây lát", Toast.LENGTH_SHORT).show()
            return
        }
        if (shown.isEmpty()) return
        c.shuffleModeEnabled = shuffle
        c.setMediaItems(shown.map { it.toMediaItem() }, index, 0L)
        c.prepare()
        c.play()
    }

    // ---------- Mini player ----------
    private fun updateMini() {
        val c = controller
        val item = c?.currentMediaItem
        if (c == null || item == null) {
            mini.visibility = View.GONE
            adapter.setPlaying(-1L)
            return
        }
        mini.visibility = View.VISIBLE
        miniTitle.text = item.mediaMetadata.title ?: "—"
        miniSub.text = item.mediaMetadata.artist ?: ""
        miniPlay.setImageResource(if (c.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        val d = c.duration
        miniProgress.max = 1000
        miniProgress.progress = if (d > 0) (c.currentPosition * 1000 / d).toInt() else 0
        adapter.setPlaying(item.mediaId.toLongOrNull() ?: -1L)
    }

    // ---------- Quét sâu ----------
    private fun deepScan() {
        if (!hasAudioPermission()) {
            requestPerms()
            return
        }
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            AlertDialog.Builder(this)
                .setTitle("Quét sâu toàn bộ bộ nhớ")
                .setMessage(
                    "Để tìm cả những tệp nhạc nằm trong thư mục lạ, ứng dụng cần quyền “Quản lý tất cả tệp”. " +
                        "Hãy bật quyền ở màn hình sắp mở, rồi quay lại và chọn “Quét sâu” lần nữa.\n\n" +
                        "Hoặc chọn “Quét luôn” để quét với quyền hiện có."
                )
                .setPositiveButton("Cấp quyền") { _, _ ->
                    try {
                        startActivity(
                            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
                        )
                    } catch (e: Exception) {
                        startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                    }
                }
                .setNeutralButton("Quét luôn") { _, _ -> runDeepScan() }
                .setNegativeButton("Hủy", null)
                .show()
            return
        }
        runDeepScan()
    }

    private fun runDeepScan() {
        val dlg = AlertDialog.Builder(this)
            .setTitle("Đang quét…")
            .setMessage("Đang tìm tệp nhạc trong toàn bộ bộ nhớ. Vui lòng chờ, việc này có thể mất vài phút.")
            .setCancelable(false)
            .show()
        val minDur = minDuration()
        io.execute {
            var added = 0
            var songs: List<Song> = all
            try {
                val known = Library.load(this, 0L).map { it.path }.toHashSet()
                added = Library.deepScan(this, known)
                songs = Library.load(this, minDur)
            } catch (e: Exception) {
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                dlg.dismiss()
                all = songs
                group = null
                refresh()
                Toast.makeText(
                    this,
                    if (added > 0) "Đã thêm $added tệp nhạc mới" else "Không có tệp nhạc mới",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    // ---------- Xóa bài hát ----------
    private var pendingDelete: Song? = null

    private val deleteLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
            val s = pendingDelete
            pendingDelete = null
            if (s != null && res.resultCode == RESULT_OK) {
                if (Build.VERSION.SDK_INT == 29) {
                    // Android 10: người dùng vừa cho phép, giờ mới xóa thật
                    try {
                        if (contentResolver.delete(s.uri, null, null) > 0) onDeleted(s)
                    } catch (e: Exception) {
                        Toast.makeText(this, "Không xóa được bài hát", Toast.LENGTH_SHORT).show()
                    }
                } else onDeleted(s)
            }
        }

    private fun onRowLong(r: Row) {
        val s = r.song ?: return
        AlertDialog.Builder(this)
            .setTitle(s.title)
            .setItems(arrayOf("Phát bài này", "Xóa khỏi điện thoại")) { _, i ->
                if (i == 0) playShown(r.pos, false) else confirmDelete(s)
            }
            .show()
    }

    private fun confirmDelete(s: Song) {
        AlertDialog.Builder(this)
            .setTitle("Xóa bài hát?")
            .setMessage("“${s.title}” sẽ bị xóa vĩnh viễn khỏi điện thoại và không thể khôi phục.")
            .setPositiveButton("Xóa") { _, _ -> deleteSong(s) }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun deleteSong(s: Song) {
        pendingDelete = s
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                val pi = MediaStore.createDeleteRequest(contentResolver, listOf(s.uri))
                deleteLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            } else {
                val n = contentResolver.delete(s.uri, null, null)
                pendingDelete = null
                if (n > 0) onDeleted(s)
                else Toast.makeText(this, "Không xóa được bài hát", Toast.LENGTH_SHORT).show()
            }
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= 29 && e is RecoverableSecurityException) {
                deleteLauncher.launch(IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build())
            } else {
                pendingDelete = null
                Toast.makeText(this, "Chưa có quyền xóa tệp này", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            pendingDelete = null
            Toast.makeText(this, "Không xóa được bài hát", Toast.LENGTH_SHORT).show()
        }
    }

    private fun onDeleted(s: Song) {
        all = all.filter { it.id != s.id }
        controller?.let { c ->
            for (i in 0 until c.mediaItemCount) {
                if (c.getMediaItemAt(i).mediaId == s.id.toString()) {
                    c.removeMediaItem(i)
                    break
                }
            }
        }
        refresh()
        Toast.makeText(this, "Đã xóa “${s.title}”", Toast.LENGTH_SHORT).show()
    }

    // ---------- Menu ----------
    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        val searchItem = menu.findItem(R.id.action_search)
        val sv = searchItem.actionView as SearchView
        sv.queryHint = "Tìm bài hát, nghệ sĩ…"
        sv.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(q: String?): Boolean = false
            override fun onQueryTextChange(q: String?): Boolean {
                query = q ?: ""
                refresh()
                return true
            }
        })
        searchItem.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem): Boolean = true
            override fun onMenuItemActionCollapse(item: MenuItem): Boolean {
                query = ""
                refresh()
                return true
            }
        })
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_short)?.isChecked = prefs.getBoolean("short", false)
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.home -> {
                group = null
                refresh()
            }
            R.id.action_shuffle -> {
                if (tab != 0 && group == null) {
                    Toast.makeText(this, "Hãy mở một mục (hoặc tab Bài hát) rồi chọn phát ngẫu nhiên", Toast.LENGTH_SHORT).show()
                } else if (shown.isNotEmpty()) {
                    playShown((0 until shown.size).random(), true)
                }
            }
            R.id.action_refresh -> {
                if (hasAudioPermission()) loadLibrary(true) else requestPerms()
            }
            R.id.action_deep -> deepScan()
            R.id.action_short -> {
                prefs.edit().putBoolean("short", !prefs.getBoolean("short", false)).apply()
                loadLibrary(false)
            }
            R.id.action_about -> AlertDialog.Builder(this)
                .setTitle("Hoang Music 1.0")
                .setMessage(
                    "Trình phát nhạc cho Android.\n\n" +
                        "• Tự quét nhạc trong máy, có “Quét sâu” để tìm tệp ở mọi thư mục và thẻ nhớ.\n" +
                        "• Phát nền, điều khiển trên thông báo và màn hình khóa.\n" +
                        "• Định dạng: MP3, AAC/M4A, FLAC, WAV, OGG, OPUS, AMR, MKA…\n" +
                        "• Tìm kiếm không cần gõ dấu, hẹn giờ tắt nhạc, đổi tốc độ phát.\n• Nhấn giữ một bài hát để xóa khỏi điện thoại."
                )
                .setPositiveButton("Đóng", null)
                .show()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }
}
