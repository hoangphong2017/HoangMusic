package vn.hoang.music

import android.content.ContentUris
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.text.Collator
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object Library {
    /** Các đuôi tệp nhạc mà trình phát có thể phát được. */
    private val AUDIO_EXT = setOf(
        "mp3", "m4a", "aac", "flac", "wav", "ogg", "oga", "opus", "amr", "awb",
        "mka", "m4b", "ac3", "wv", "aiff", "aif", "3gp"
    )

    fun collection(): Uri =
        if (Build.VERSION.SDK_INT >= 29) MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI

    @Suppress("DEPRECATION")
    fun load(ctx: Context, minDurMs: Long): List<Song> {
        val out = ArrayList<Song>()
        val proj = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.DISPLAY_NAME
        )
        val sel = "${MediaStore.Audio.Media.DURATION} >= ?"
        ctx.contentResolver.query(collection(), proj, sel, arrayOf(minDurMs.toString()), null)?.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val iTitle = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val iArtist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val iAlbum = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val iAlbumId = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val iDur = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val iData = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
            val iName = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            while (c.moveToNext()) {
                val id = c.getLong(iId)
                val path = c.getString(iData) ?: ""
                val lp = path.lowercase()
                if (lp.contains("/ringtones/") || lp.contains("/notifications/") || lp.contains("/alarms/")) continue
                var title = c.getString(iTitle)
                if (title.isNullOrBlank()) title = c.getString(iName)?.substringBeforeLast('.') ?: "Không tên"
                var artist = c.getString(iArtist)
                if (artist.isNullOrBlank() || artist == "<unknown>") artist = "Không rõ nghệ sĩ"
                var album = c.getString(iAlbum)
                if (album.isNullOrBlank() || album == "<unknown>") album = "Không rõ album"
                out.add(
                    Song(
                        id = id,
                        title = title,
                        artist = artist,
                        album = album,
                        albumId = c.getLong(iAlbumId),
                        duration = c.getLong(iDur),
                        path = path,
                        uri = ContentUris.withAppendedId(collection(), id),
                        key = fold("$title $artist $album")
                    )
                )
            }
        }
        val coll = Collator.getInstance(Locale.forLanguageTag("vi"))
        out.sortWith(Comparator { a, b -> coll.compare(a.title, b.title) })
        return out
    }

    /** Quét sâu toàn bộ bộ nhớ trong và thẻ nhớ. Trả về số tệp mới tìm thấy. */
    fun deepScan(ctx: Context, known: Set<String>): Int {
        val roots = LinkedHashSet<File>()
        roots.add(Environment.getExternalStorageDirectory())
        ctx.getExternalFilesDirs(null).forEach { d ->
            val p = d?.absolutePath ?: return@forEach
            if (p.contains("/Android/")) roots.add(File(p.substringBefore("/Android/")))
        }
        return scanRoots(ctx, roots, known)
    }

    /** Tìm tệp nhạc chưa có trong thư viện bên dưới các thư mục gốc rồi nhờ hệ thống lập chỉ mục. */
    fun scanRoots(ctx: Context, roots: Collection<File>, known: Set<String>): Int {
        val found = ArrayList<String>()

        fun walk(dir: File, depth: Int) {
            if (depth > 14) return
            val files = dir.listFiles() ?: return
            for (f in files) {
                if (f.isDirectory) {
                    val n = f.name
                    if (n.startsWith(".") || n == "Android") continue
                    if (File(f, ".nomedia").exists()) continue
                    walk(f, depth + 1)
                } else {
                    val ext = f.extension.lowercase()
                    if (ext in AUDIO_EXT && f.length() > 0 && f.absolutePath !in known) found.add(f.absolutePath)
                }
            }
        }
        roots.forEach { if (it.exists()) walk(it, 0) }

        if (found.isNotEmpty()) {
            val latch = CountDownLatch(found.size)
            MediaScannerConnection.scanFile(ctx, found.toTypedArray(), null) { _, _ -> latch.countDown() }
            latch.await(180, TimeUnit.SECONDS)
        }
        return found.size
    }
}
