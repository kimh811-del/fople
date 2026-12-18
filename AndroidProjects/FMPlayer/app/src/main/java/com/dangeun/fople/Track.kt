package com.dangeun.fople

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata

data class Track(
    val id: String,        // 문서 URI 문자열 (고유값)
    val uri: Uri,
    val title: String,
    val folder: String,
    val modified: Long,    // 수정 시각 (ms)
    val cover: Uri?,       // 같은 폴더의 cover.jpg 등 (없으면 null)
    val root: String,      // 사용자가 추가한 최상위 폴더의 트리 URI
    val artist: String = "" // 파일 태그의 아티스트 (없으면 빈 문자열)
) {
    /** 폴더 선택 상태를 구분하는 키. */
    val folderKey: String get() = folderKey(root, folder)
}

fun folderKey(root: String, folderPath: String): String = "$root\n$folderPath"

/** 재생 화면·알림·위젯에 쓰는 "제목 - 아티스트" 문구. 아티스트가 없으면 제목만. */
fun displayTitle(title: String, artist: String?): String =
    if (artist.isNullOrBlank()) title else "$title - $artist"

fun Track.toMediaItem(): MediaItem =
    MediaItem.Builder()
        .setMediaId(id)
        .setUri(uri)
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .apply { if (artist.isNotEmpty()) setArtist(artist) }
                .apply { cover?.let { setArtworkUri(it) } }
                .setExtras(Bundle().apply { putLong("modified", modified) })
                .build()
        )
        .build()
