package com.dangeun.fople

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract

/** SAF(폴더 선택기)로 받은 트리 URI 아래의 오디오 파일을 스캔한다. */
object FolderScanner {

    private val audioExt = setOf(
        "mp3", "m4a", "flac", "wav", "ogg", "oga", "opus", "aac", "wma", "amr", "mka",
        // 동영상 파일: 화면 없이 소리만 재생
        "mp4", "m4v", "mkv", "webm", "3gp", "mov", "ts"
    )
    private val coverNames = listOf("cover", "folder", "front", "albumart", "album")
    private val imageExt = setOf("jpg", "jpeg", "png", "webp")

    fun folderName(context: Context, treeUri: Uri): String {
        val docId = DocumentsContract.getTreeDocumentId(treeUri)
        val path = docId.substringAfter(':', docId)
        return path.trimEnd('/').substringAfterLast('/')
            .ifEmpty { context.getString(R.string.internal_storage) }
    }

    private class RawFile(val docId: String, val name: String, val modified: Long)

    fun scan(context: Context, treeUri: Uri): List<Track> {
        val resolver = context.contentResolver
        val root = treeUri.toString()
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootName = folderName(context, treeUri)
        val result = ArrayList<Track>()

        // (문서 ID, 표시용 폴더 경로)
        val stack = ArrayDeque<Pair<String, String>>()
        stack.addLast(rootId to rootName)

        while (stack.isNotEmpty()) {
            val (dirId, dirLabel) = stack.removeLast()
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId)
            val subDirs = ArrayList<Pair<String, String>>()
            val files = ArrayList<RawFile>()
            var coverId: String? = null
            var coverRank = Int.MAX_VALUE

            try {
                resolver.query(
                    childrenUri,
                    arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE,
                        DocumentsContract.Document.COLUMN_LAST_MODIFIED
                    ),
                    null, null, null
                )?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0)
                        val name = c.getString(1) ?: continue
                        val mime = c.getString(2) ?: ""
                        val modified = if (c.isNull(3)) 0L else c.getLong(3)
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (!name.startsWith(".")) {
                                subDirs.add(id to "$dirLabel/$name")
                            }
                            continue
                        }
                        val ext = name.substringAfterLast('.', "").lowercase()
                        if (mime.startsWith("audio/") || ext in audioExt) {
                            files.add(RawFile(id, name, modified))
                        } else if (ext in imageExt) {
                            val rank = coverNames.indexOf(name.substringBeforeLast('.').lowercase())
                            if (rank in 0 until coverRank) {
                                coverRank = rank
                                coverId = id
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                // 폴더 접근 실패(삭제됨/권한 상실) 시 해당 폴더만 건너뜀
            }

            val coverUri = coverId?.let { DocumentsContract.buildDocumentUriUsingTree(treeUri, it) }
            files.sortWith { a, b -> naturalCompare(a.name, b.name) }
            for (f in files) {
                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, f.docId)
                result.add(
                    Track(
                        id = docUri.toString(),
                        uri = docUri,
                        title = f.name.substringBeforeLast('.', f.name),
                        folder = dirLabel,
                        modified = f.modified,
                        cover = coverUri,
                        root = root
                    )
                )
            }
            // 스택은 LIFO이므로 역순으로 넣어 이름순으로 처리
            subDirs.sortedWith { a, b -> naturalCompare(b.second, a.second) }
                .forEach { stack.addLast(it) }
        }
        return result
    }

    /** "2.mp3" < "10.mp3" 처럼 숫자를 값으로 비교하는 이름순 정렬. */
    fun naturalCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ei = i
                while (ei < a.length && a[ei].isDigit()) ei++
                var ej = j
                while (ej < b.length && b[ej].isDigit()) ej++
                val na = a.substring(i, ei).trimStart('0')
                val nb = b.substring(j, ej).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val cmp = na.compareTo(nb)
                if (cmp != 0) return cmp
                i = ei
                j = ej
            } else {
                val cmp = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (cmp != 0) return cmp
                i++
                j++
            }
        }
        return (a.length - i) - (b.length - j)
    }
}
