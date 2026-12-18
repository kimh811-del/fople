package com.dangeun.fople

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri

/** 곡에 들어 있는 앨범아트를 읽고, 없으면 폴더의 cover.jpg 등을 쓴다. */
object CoverLoader {

    /** maxDim: 읽어 올 그림의 긴 변 최대 크기. 화면/위젯에 필요한 만큼만 읽어 메모리를 아낀다. */
    fun load(ctx: Context, trackUri: Uri, folderCover: Uri?, maxDim: Int = 1080): Bitmap? {
        val embedded = try {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(ctx, trackUri)
                r.embeddedPicture
            } finally {
                r.release()
            }
        } catch (_: Exception) {
            null
        }
        if (embedded != null) decode(embedded, maxDim)?.let { return it }

        if (folderCover != null) {
            val bytes = try {
                ctx.contentResolver.openInputStream(folderCover)?.use { it.readBytes() }
            } catch (_: Exception) {
                null
            }
            if (bytes != null) return decode(bytes, maxDim)
        }
        return null
    }

    /** 목록용 작은 썸네일. 곡 안의 앨범아트 → 폴더의 cover.jpg 순서로 찾는다. */
    fun loadThumb(ctx: Context, trackUri: Uri, folderCover: Uri?, maxDim: Int): Bitmap? {
        val embedded = try {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(ctx, trackUri)
                r.embeddedPicture
            } finally {
                r.release()
            }
        } catch (_: Exception) {
            null
        }
        if (embedded != null) decode(embedded, maxDim)?.let { return it }

        if (folderCover != null) {
            val bytes = try {
                ctx.contentResolver.openInputStream(folderCover)?.use { it.readBytes() }
            } catch (_: Exception) {
                null
            }
            if (bytes != null) return decode(bytes, maxDim)
        }
        return null
    }

    private fun decode(bytes: ByteArray, maxDim: Int = 1400): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxDim) sample *= 2
        BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample }
        )
    } catch (_: Throwable) {
        null
    }
}
