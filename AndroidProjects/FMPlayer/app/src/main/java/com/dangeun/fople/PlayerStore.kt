package com.dangeun.fople

import android.content.Context
import androidx.core.net.toUri
import org.json.JSONArray
import java.io.File

/** 앱을 껐다 켜도 유지할 것들: 마지막 재생 상태와 곡 목록 캐시. */
object PlayerStore {

    const val PREFS = "fmplayer"
    private const val TRACKS_FILE = "tracks.json"

    data class State(val id: String?, val positionMs: Long, val shuffle: Boolean, val repeat: Int)

    fun loadState(ctx: Context): State {
        val p = ctx.getSharedPreferences(PREFS, 0)
        return State(
            id = p.getString("cur_id", null),
            positionMs = p.getLong("cur_pos", 0L),
            shuffle = p.getBoolean("shuffle", false),
            repeat = p.getInt("repeat", 0)
        )
    }

    fun saveState(ctx: Context, s: State) {
        ctx.getSharedPreferences(PREFS, 0).edit()
            .putString("cur_id", s.id)
            .putLong("cur_pos", s.positionMs)
            .putBoolean("shuffle", s.shuffle)
            .putInt("repeat", s.repeat)
            .apply()
    }

    data class WidgetState(val title: String, val playing: Boolean, val shuffle: Boolean, val repeat: Int)

    fun saveWidget(ctx: Context, title: String, playing: Boolean, shuffle: Boolean, repeat: Int) {
        ctx.getSharedPreferences(PREFS, 0).edit()
            .putString("widget_title", title)
            .putBoolean("widget_playing", playing)
            .putBoolean("widget_shuffle", shuffle)
            .putInt("widget_repeat", repeat)
            .apply()
    }

    fun loadWidget(ctx: Context): WidgetState {
        val p = ctx.getSharedPreferences(PREFS, 0)
        return WidgetState(
            title = p.getString("widget_title", "") ?: "",
            playing = p.getBoolean("widget_playing", false),
            shuffle = p.getBoolean("widget_shuffle", false),
            repeat = p.getInt("widget_repeat", 0)
        )
    }

    @Synchronized
    fun saveTracks(ctx: Context, tracks: List<Track>) {
        val arr = JSONArray()
        for (t in tracks) {
            arr.put(
                JSONArray()
                    .put(t.id)
                    .put(t.title)
                    .put(t.folder)
                    .put(t.modified)
                    .put(t.cover?.toString() ?: "")
                    .put(t.root)
                    .put(t.artist)
            )
        }
        val tmp = File(ctx.filesDir, "$TRACKS_FILE.tmp")
        tmp.writeText(arr.toString())
        val dst = File(ctx.filesDir, TRACKS_FILE)
        if (!tmp.renameTo(dst)) {
            dst.delete()
            tmp.renameTo(dst)
        }
    }

    private const val TAGS_FILE = "tags.json"

    /** 곡마다 읽어 둔 태그를 저장해서, 다음 실행부터는 다시 읽지 않는다. */
    @Synchronized
    fun saveTags(ctx: Context, tags: Map<String, Tag>) {
        val arr = JSONArray()
        for ((id, t) in tags) {
            arr.put(JSONArray().put(id).put(t.title).put(t.artist).put(t.modified))
        }
        val tmp = File(ctx.filesDir, "$TAGS_FILE.tmp")
        tmp.writeText(arr.toString())
        val dst = File(ctx.filesDir, TAGS_FILE)
        if (!tmp.renameTo(dst)) {
            dst.delete()
            tmp.renameTo(dst)
        }
    }

    @Synchronized
    fun loadTags(ctx: Context): Map<String, Tag> {
        val f = File(ctx.filesDir, TAGS_FILE)
        if (!f.exists()) return emptyMap()
        return try {
            val arr = JSONArray(f.readText())
            val out = HashMap<String, Tag>(arr.length() * 2)
            for (i in 0 until arr.length()) {
                val a = arr.getJSONArray(i)
                out[a.getString(0)] = Tag(a.getString(1), a.getString(2), a.getLong(3))
            }
            out
        } catch (_: Exception) {
            emptyMap()
        }
    }

    @Synchronized
    fun loadTracks(ctx: Context): List<Track> {
        val f = File(ctx.filesDir, TRACKS_FILE)
        if (!f.exists()) return emptyList()
        return try {
            val arr = JSONArray(f.readText())
            List(arr.length()) { i ->
                val a = arr.getJSONArray(i)
                val id = a.getString(0)
                val cover = a.getString(4)
                Track(
                    id = id,
                    uri = id.toUri(),
                    title = a.getString(1),
                    folder = a.getString(2),
                    modified = a.getLong(3),
                    cover = if (cover.isEmpty()) null else cover.toUri(),
                    root = a.optString(5, ""),
                    artist = a.optString(6, "")
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
