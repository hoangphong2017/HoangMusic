package vn.hoang.music

import android.content.ContentUris
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import java.text.Normalizer

data class Song(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val duration: Long,
    val path: String,
    val uri: Uri,
    val key: String
) {
    val folder: String get() = path.substringBeforeLast('/', "")
    /** Khóa dùng để lưu trong danh sách phát. */
    val pkey: String get() = if (path.isNotEmpty()) path else uri.toString()
}

fun fmt(ms: Long): String {
    if (ms < 0) return "0:00"
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) String.format("%d:%02d:%02d", h, m, sec) else String.format("%d:%02d", m, sec)
}

/** Bỏ dấu tiếng Việt + chữ thường, để tìm kiếm không cần gõ dấu. */
fun fold(s: String): String {
    val n = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
    return n.replace(Regex("\\p{M}+"), "").replace('đ', 'd')
}

fun Song.toMediaItem(): MediaItem {
    val art = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), albumId)
    return MediaItem.Builder()
        .setMediaId(id.toString())
        .setUri(uri)
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .setArtworkUri(art)
                .build()
        )
        .build()
}
