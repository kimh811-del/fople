package com.dangeun.fople

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri

/** 파일에 들어 있는 태그(제목/아티스트). 읽을 수 없거나 비어 있으면 빈 문자열. */
data class Tag(val title: String, val artist: String, val modified: Long)

object TagReader {

    /** 파일 안에 내장된 태그를 읽는다. 인터넷에서 가져오는 게 아니라 파일에 적힌 값이다. */
    fun read(ctx: Context, uri: Uri, modified: Long): Tag {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, uri)
            val title = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty().trim()
            val artist = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?: r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)).orEmpty().trim()
            Tag(title, artist, modified)
        } catch (_: Throwable) {
            // 읽기 실패 시에도 빈 태그로 기록해서 같은 파일을 계속 재시도하지 않는다
            Tag("", "", modified)
        } finally {
            try {
                r.release()
            } catch (_: Throwable) {
            }
        }
    }
}
