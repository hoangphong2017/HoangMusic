package vn.hoang.music

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ActionMode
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
import java.io.File
import java.text.Collator
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    companion object {
        const val TAB_PLAYLIST = 0
        const val TAB_SONGS = 1
        const val TAB_ALBUM = 2
        const val TAB_ARTIST = 3
        const val TAB_FOLDER = 4
        private val AUDIO_MIMES = arrayOf("audio/*", "application/ogg")
    }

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

    private var fullSongs: List<Song> = emptyList()   // mọi bài trong máy (kể cả bài ngắn)
    private var pathMap: Map<String, Song> = emptyMap()
    private var all: List<Song> = emptyList()         // bài hiển thị ở thư viện (đã lọc bài ngắn)
    private var shown: List<Song> = emptyList()
    private var playlistPaths: MutableList<String> = ArrayList()

    private var tab = TAB_SONGS
    private var group: String? = null
    private var groupLabel = ""
    private var query = ""
    private var permBlocked = false
    private var firstLoad = true

    private val selected = LinkedHashSet<Long>()
    private var actionMode: ActionMode? = null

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

    // Chọn tệp / thư mục thủ công
    private val pickOne =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) addUris(listOf(uri))
        }
    private val pickMulti =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) addUris(uris)
        }
    private val pickDir =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) addTree(uri)
        }

    private fun audioPerm() =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun hasAudioPermission() =
        ContextCompat.checkSelfPermission(this, audioPerm()) == PackageManager.PERMISSION_GRANTED

    private fun requestPerms() {
        val p = mutableListOf(audioPerm())
        if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.POST_NOTIFICATIONS)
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
        loadPlaylistPaths()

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

        listOf("Danh sách phát", "Bài hát", "Album", "Nghệ sĩ", "Thư mục")
            .forEach { tabs.addTab(tabs.newTab().setText(it)) }
        tabs.getTabAt(TAB_SONGS)?.select()
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(t: TabLayout.Tab) {
                actionMode?.finish()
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
            } else if (all.isEmpty() && tab != TAB_PLAYLIST) loadLibrary(true)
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

    // ---------- Danh sách phát (lưu trong máy) ----------
    private fun loadPlaylistPaths() {
        val raw = prefs.getString("playlist", "") ?: ""
        playlistPaths = raw.split('\n').filter { it.isNotEmpty() }.toMutableList()
    }

    private fun savePlaylist() {
        prefs.edit().putString("playlist", playlistPaths.joinToString("\n")).apply()
    }

    private fun playlistSongs(): List<Song> = playlistPaths.mapNotNull { pathMap[it] }

    /** Trả về (số bài mới thêm, số bài đã có sẵn). Không đụng gì tới tệp trong máy. */
    private fun addToPlaylist(songs: List<Song>): Pair<Int, Int> {
        val have = playlistPaths.toHashSet()
        var added = 0
        for (s in songs) {
            if (have.add(s.pkey)) {
                playlistPaths.add(s.pkey)
                added++
            }
        }
        savePlaylist()
        return Pair(added, songs.size - added)
    }

    private fun removeFromPlaylist(songs: List<Song>) {
        val keys = songs.map { it.pkey }.toHashSet()
        playlistPaths.removeAll { it in keys }
        savePlaylist()
    }

    private fun toastAdded(r: Pair<Int, Int>, failed: Int = 0) {
        val sb = StringBuilder("Đã thêm ${r.first} bài vào danh sách phát")
        if (r.second > 0) sb.append(" (${r.second} bài đã có sẵn)")
        if (failed > 0) sb.append(". $failed tệp không thêm được")
        Toast.makeText(this, sb.toString(), Toast.LENGTH_LONG).show()
    }

    // ---------- Thư viện ----------
    private fun minDuration(): Long = if (prefs.getBoolean("short", false)) 0L else 15_000L

    private fun applyFull(full: List<Song>) {
        fullSongs = full
        pathMap = full.associateBy { it.pkey }
        val minDur = minDuration()
        all = full.filter { it.duration >= minDur }
    }

    private fun loadLibrary(toast: Boolean) {
        empty.visibility = View.VISIBLE
        empty.text = "Đang quét nhạc trong máy…"
        io.execute {
            val full = try {
                Library.load(this, 0L)
            } catch (e: Exception) {
                emptyList()
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                applyFull(full)
                group = null
                if (firstLoad) {
                    firstLoad = false
                    if (playlistPaths.isNotEmpty()) tabs.getTabAt(TAB_PLAYLIST)?.select()
                }
                refresh()
                if (toast) Toast.makeText(this, "Tìm thấy ${all.size} bài hát", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun groupKeyOf(s: Song): String = when (tab) {
        TAB_ALBUM -> "${s.albumId}|${s.album}"
        TAB_ARTIST -> s.artist
        else -> s.folder
    }

    private fun groupLabelOf(s: Song): String = when (tab) {
        TAB_ALBUM -> s.album
        TAB_ARTIST -> s.artist
        else -> s.folder.substringAfterLast('/').ifEmpty { "/" }
    }

    private fun refresh() {
        val q = fold(query.trim())
        val rows = ArrayList<Row>()
        if (tab == TAB_PLAYLIST || tab == TAB_SONGS || group != null) {
            val base: List<Song> = when {
                tab == TAB_PLAYLIST -> playlistSongs()
                tab == TAB_SONGS -> all
                else -> all.filter { groupKeyOf(it) == group }
            }
            val songs = if (q.isEmpty()) base else base.filter { it.key.contains(q) }
            shown = songs
            songs.forEachIndexed { i, s ->
                rows.add(Row(s.title, "${s.artist} • ${s.album}", fmt(s.duration), R.drawable.ic_music, i, s, null))
            }
            info.text = if (tab == TAB_PLAYLIST) "${songs.size} bài trong danh sách phát" else "${songs.size} bài hát"
        } else {
            shown = emptyList()
            val filtered = if (q.isEmpty()) all else all.filter { it.key.contains(q) }
            val map = LinkedHashMap<String, MutableList<Song>>()
            for (s in filtered) map.getOrPut(groupKeyOf(s)) { ArrayList() }.add(s)
            val coll = Collator.getInstance(Locale.forLanguageTag("vi"))
            val entries = map.entries
                .map { Triple(it.key, groupLabelOf(it.value[0]), it.value) }
                .sortedWith(Comparator { a, b -> coll.compare(a.second, b.second) })
            for ((key, label, songs) in entries) {
                val sub = when (tab) {
                    TAB_ALBUM -> "${songs[0].artist} • ${songs.size} bài hát"
                    TAB_FOLDER -> "${songs.size} bài hát • ${songs[0].folder}"
                    else -> "${songs.size} bài hát"
                }
                rows.add(
                    Row(label, sub, "", if (tab == TAB_FOLDER) R.drawable.ic_folder else R.drawable.ic_music, -1, null, key)
                )
            }
            info.text = "${rows.size} mục"
        }
        adapter.submit(rows)
        if (rows.isEmpty()) {
            empty.visibility = View.VISIBLE
            empty.text = when {
                q.isNotEmpty() -> "Không có kết quả phù hợp."
                tab == TAB_PLAYLIST ->
                    "Danh sách phát đang trống.\n\nBấm dấu + ở thanh trên để thêm tệp hoặc thư mục, " +
                        "hoặc sang tab “Bài hát”, nhấn giữ để chọn nhiều bài rồi thêm vào đây."
                all.isEmpty() ->
                    "Không tìm thấy bài hát nào.\nHãy mở menu ⋮ và chọn “Quét sâu toàn bộ bộ nhớ”."
                else -> "Không có mục nào."
            }
        } else empty.visibility = View.GONE
        supportActionBar?.title = if (group != null) groupLabel else getString(R.string.app_name)
        supportActionBar?.setDisplayHomeAsUpEnabled(group != null)
        backCb.isEnabled = group != null
        updateMini()
    }

    // ---------- Chọn nhiều bài ----------
    private val modeCb = object : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            mode.menuInflater.inflate(R.menu.selection, menu)
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            val inPlaylist = tab == TAB_PLAYLIST
            menu.findItem(R.id.action_add_pl)?.isVisible = !inPlaylist
            menu.findItem(R.id.action_remove_pl)?.isVisible = inPlaylist
            return true
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            val sel = shown.filter { it.id in selected }
            when (item.itemId) {
                R.id.action_select_all -> {
                    selected.addAll(shown.map { it.id })
                    syncSelection()
                }
                R.id.action_add_pl -> {
                    if (sel.isNotEmpty()) toastAdded(addToPlaylist(sel))
                    mode.finish()
                }
                R.id.action_remove_pl -> {
                    if (sel.isEmpty()) return true
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Xóa khỏi danh sách phát?")
                        .setMessage("Xóa ${sel.size} bài khỏi danh sách phát.\nCác tệp nhạc vẫn được giữ nguyên trong điện thoại.")
                        .setPositiveButton("Xóa khỏi danh sách") { _, _ ->
                            removeFromPlaylist(sel)
                            mode.finish()
                            refresh()
                            Toast.makeText(this@MainActivity, "Đã xóa ${sel.size} bài khỏi danh sách phát", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("Hủy", null)
                        .show()
                }
                else -> return false
            }
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            actionMode = null
            selected.clear()
            adapter.setSelection(selected, false)
        }
    }

    private fun syncSelection() {
        if (selected.isEmpty()) {
            actionMode?.finish()
            return
        }
        actionMode?.title = "Đã chọn ${selected.size}"
        adapter.setSelection(selected, true)
    }

    private fun toggleSelect(s: Song) {
        if (!selected.add(s.id)) selected.remove(s.id)
        syncSelection()
    }

    private fun onRowLong(r: Row) {
        val s = r.song ?: return
        if (actionMode == null) actionMode = startSupportActionMode(modeCb)
        selected.add(s.id)
        syncSelection()
    }

    private fun onRowClick(r: Row) {
        val s = r.song
        if (actionMode != null) {
            if (s != null) toggleSelect(s)
            return
        }
        if (s != null) {
            playShown(r.pos, null)
        } else {
            group = r.groupKey
            groupLabel = r.title
            refresh()
            list.scrollToPosition(0)
        }
    }

    private fun playShown(index: Int, shuffle: Boolean?) {
        val c = controller
        if (c == null) {
            Toast.makeText(this, "Đang kết nối trình phát, thử lại sau giây lát", Toast.LENGTH_SHORT).show()
            return
        }
        if (shown.isEmpty()) return
        if (shuffle != null) c.shuffleModeEnabled = shuffle
        c.setMediaItems(shown.map { it.toMediaItem() }, index, 0L)
        c.prepare()
        c.play()
    }

    // ---------- Thêm tệp / thư mục thủ công ----------
    private fun busy(msg: String): AlertDialog =
        AlertDialog.Builder(this).setMessage(msg).setCancelable(false).show()

    private fun docIdToPath(docId: String): String? {
        val vol = docId.substringBefore(':')
        val rel = docId.substringAfter(':', "")
        if (vol.isEmpty()) return null
        val root = if (vol.equals("primary", true)) Environment.getExternalStorageDirectory().absolutePath
        else "/storage/$vol"
        return if (rel.isEmpty()) root else "$root/$rel"
    }

    private fun uriToPath(uri: Uri): String? = try {
        if (!DocumentsContract.isDocumentUri(this, uri)) null
        else {
            val docId = DocumentsContract.getDocumentId(uri)
            when (uri.authority) {
                "com.android.externalstorage.documents" -> docIdToPath(docId)
                "com.android.providers.downloads.documents" ->
                    if (docId.startsWith("raw:")) docId.removePrefix("raw:") else null
                else -> null
            }
        }
    } catch (e: Exception) {
        null
    }

    private fun uriToMediaId(uri: Uri): Long? = try {
        when {
            uri.authority == "com.android.providers.media.documents" -> {
                val d = DocumentsContract.getDocumentId(uri)
                if (d.startsWith("audio:")) d.substringAfter(':').toLongOrNull() else null
            }
            uri.authority == "media" -> uri.lastPathSegment?.toLongOrNull()
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    private fun addUris(uris: List<Uri>) {
        val dlg = busy("Đang thêm vào danh sách phát…")
        io.execute {
            var full = try { Library.load(this, 0L) } catch (e: Exception) { emptyList() }
            val byId = full.associateBy { it.id }
            var byPath = full.associateBy { it.path }
            val found = ArrayList<Song>()
            val missing = ArrayList<String>()
            var failed = 0
            for (u in uris) {
                val bySongId = uriToMediaId(u)?.let { byId[it] }
                if (bySongId != null) { found.add(bySongId); continue }
                val path = uriToPath(u)
                val bySongPath = path?.let { byPath[it] }
                if (bySongPath != null) { found.add(bySongPath); continue }
                if (path != null) missing.add(path) else failed++
            }
            if (missing.isNotEmpty()) {
                // Tệp chưa được hệ thống ghi nhận: nhờ hệ thống quét rồi tra lại
                val latch = CountDownLatch(missing.size)
                MediaScannerConnection.scanFile(this, missing.toTypedArray(), null) { _, _ -> latch.countDown() }
                latch.await(60, TimeUnit.SECONDS)
                full = try { Library.load(this, 0L) } catch (e: Exception) { full }
                byPath = full.associateBy { it.path }
                for (p in missing) {
                    val s = byPath[p]
                    if (s != null) found.add(s) else failed++
                }
            }
            val result = full
            runOnUiThread {
                dlg.dismiss()
                if (isFinishing || isDestroyed) return@runOnUiThread
                applyFull(result)
                val r = addToPlaylist(found)
                tabs.getTabAt(TAB_PLAYLIST)?.select()
                refresh()
                toastAdded(r, failed)
            }
        }
    }

    private fun addTree(uri: Uri) {
        val path = try {
            if (uri.authority == "com.android.externalstorage.documents")
                docIdToPath(DocumentsContract.getTreeDocumentId(uri)) else null
        } catch (e: Exception) {
            null
        }
        if (path == null) {
            Toast.makeText(this, "Không đọc được thư mục này. Hãy chọn thư mục trong Bộ nhớ trong hoặc Thẻ nhớ.", Toast.LENGTH_LONG).show()
            return
        }
        val dlg = busy("Đang tìm nhạc trong thư mục…")
        io.execute {
            var full = try { Library.load(this, 0L) } catch (e: Exception) { emptyList() }
            try {
                Library.scanRoots(this, listOf(File(path)), full.map { it.path }.toHashSet())
                full = Library.load(this, 0L)
            } catch (e: Exception) {
            }
            val prefix = path.trimEnd('/') + "/"
            val songs = full.filter { it.path.startsWith(prefix) }
            val result = full
            runOnUiThread {
                dlg.dismiss()
                if (isFinishing || isDestroyed) return@runOnUiThread
                applyFull(result)
                if (songs.isEmpty()) {
                    Toast.makeText(this, "Không tìm thấy tệp nhạc nào trong thư mục này", Toast.LENGTH_LONG).show()
                } else {
                    val r = addToPlaylist(songs)
                    tabs.getTabAt(TAB_PLAYLIST)?.select()
                    refresh()
                    toastAdded(r)
                }
            }
        }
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
        val dlg = busy("Đang tìm tệp nhạc trong toàn bộ bộ nhớ. Vui lòng chờ, việc này có thể mất vài phút.")
        io.execute {
            var added = 0
            var full: List<Song> = fullSongs
            try {
                val known = Library.load(this, 0L).map { it.path }.toHashSet()
                added = Library.deepScan(this, known)
                full = Library.load(this, 0L)
            } catch (e: Exception) {
            }
            val result = full
            runOnUiThread {
                dlg.dismiss()
                if (isFinishing || isDestroyed) return@runOnUiThread
                applyFull(result)
                group = null
                refresh()
                Toast.makeText(
                    this,
                    if (added > 0) "Đã thêm $added tệp nhạc mới vào thư viện" else "Không có tệp nhạc mới",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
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
            R.id.action_add_one -> pickOne.launch(AUDIO_MIMES)
            R.id.action_add_multi -> pickMulti.launch(AUDIO_MIMES)
            R.id.action_add_folder -> pickDir.launch(null)
            R.id.action_add_all -> {
                if (all.isEmpty()) {
                    Toast.makeText(this, "Thư viện chưa có bài nào", Toast.LENGTH_SHORT).show()
                } else {
                    AlertDialog.Builder(this)
                        .setTitle("Thêm tất cả?")
                        .setMessage("Thêm toàn bộ ${all.size} bài đã quét vào danh sách phát?")
                        .setPositiveButton("Thêm") { _, _ ->
                            toastAdded(addToPlaylist(all))
                            refresh()
                        }
                        .setNegativeButton("Hủy", null)
                        .show()
                }
            }
            R.id.action_clear_pl -> {
                if (playlistPaths.isEmpty()) {
                    Toast.makeText(this, "Danh sách phát đang trống", Toast.LENGTH_SHORT).show()
                } else {
                    AlertDialog.Builder(this)
                        .setTitle("Xóa toàn bộ danh sách phát?")
                        .setMessage("Chỉ xóa danh sách, các tệp nhạc vẫn được giữ nguyên trong điện thoại.")
                        .setPositiveButton("Xóa danh sách") { _, _ ->
                            playlistPaths.clear()
                            savePlaylist()
                            refresh()
                        }
                        .setNegativeButton("Hủy", null)
                        .show()
                }
            }
            R.id.action_shuffle -> {
                if (tab >= TAB_ALBUM && group == null) {
                    Toast.makeText(this, "Hãy mở một mục (hoặc chọn tab Bài hát) rồi phát ngẫu nhiên", Toast.LENGTH_SHORT).show()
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
                applyFull(fullSongs)
                group = null
                refresh()
            }
            R.id.action_about -> AlertDialog.Builder(this)
                .setTitle("Hoang Music 1.1")
                .setMessage(
                    "Trình phát nhạc cho Android.\n\n" +
                        "• Danh sách phát riêng: thêm 1 tệp, nhiều tệp hoặc cả thư mục; nhấn giữ để chọn nhiều bài rồi thêm/xóa. " +
                        "Xóa khỏi danh sách không xóa tệp trong điện thoại.\n" +
                        "• Tự quét nhạc trong máy, có “Quét sâu” để tìm tệp ở mọi thư mục và thẻ nhớ.\n" +
                        "• Phát nền, điều khiển trên thông báo và màn hình khóa.\n" +
                        "• Định dạng: MP3, AAC/M4A, FLAC, WAV, OGG, OPUS, AMR, MKA…\n" +
                        "• Tìm kiếm không cần gõ dấu, hẹn giờ tắt nhạc, đổi tốc độ phát."
                )
                .setPositiveButton("Đóng", null)
                .show()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }
}
