package com.dangeun.fople

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.random.Random

/**
 * Windows fople의 PlayOrder.cs를 그대로 이식한 재생 순서·들은 곡 관리기.
 * 섞기 모드에서는 order = (들은 곡 played) + (아직 안 들은 곡, 섞인 순서)를 유지하고,
 * 곡을 고르거나 폴더가 바뀌거나 섞기를 껐다 켜도 played는 지우지 않는다. 바퀴가 끝나야 새로 시작한다.
 */
class PlayOrder(private val rng: Random = Random.Default) {

    var shuffle: Boolean = false
        private set
    var order: MutableList<String> = ArrayList()
        private set
    var played: MutableList<String> = ArrayList()
        private set
    var pos: Int = -1
        private set

    val current: String?
        get() = if (pos in order.indices) order[pos] else null

    val hasNext: Boolean
        get() = pos + 1 < order.size

    fun restore(
        all: List<String>,
        shuffle: Boolean,
        savedPlayed: List<String>?,
        savedOrder: List<String>?,
        current: String?
    ) {
        this.shuffle = shuffle
        val set = all.toHashSet()
        played = distinctIn(savedPlayed, set)
        val prev = distinctIn(savedOrder, set)
        if (current != null && current in set) {
            // 앱 복원 시 현재 곡을 들은 곡의 맨 끝으로 맞춰 다음 곡이 항상 안 들은 곡에서 나오게 한다
            played.remove(current)
            played.add(current)
        }
        if (shuffle) {
            val head = played.toHashSet()
            val rest = prev.filter { it !in head }.toMutableList()
            val known = prev.toHashSet()
            val fresh = all.filter { it !in head && it !in known }
            if (prev.isEmpty()) {
                rest.clear()
                rest.addAll(shuffled(fresh))
            } else {
                for (p in fresh) {
                    rest.add(rng.nextInt(rest.size + 1), p)
                }
            }
            order = ArrayList<String>(played.size + rest.size).apply {
                addAll(played)
                addAll(rest)
            }
        } else {
            order = ArrayList(all)
        }
        pos = if (current == null) -1 else order.indexOf(current)
    }

    /** 순서의 newPos 번째 곡으로 이동(다음/이전/자동 넘김). 안 들은 곡이면 들은 곡에 넣는다. */
    fun navigate(newPos: Int) {
        if (newPos !in order.indices) return
        touch(order[newPos], moveToEndIfPlayed = !shuffle)
    }

    /** 목록에서 곡을 직접 골랐을 때. 그 곡을 지금 곡(들은 곡 맨 끝)으로 하고 나머지는 유지한다. */
    fun select(id: String) {
        if (id !in order) return
        touch(id, moveToEndIfPlayed = true)
    }

    private fun touch(id: String, moveToEndIfPlayed: Boolean) {
        val i = played.indexOf(id)
        if (i < 0) {
            played.add(id)
        } else if (moveToEndIfPlayed) {
            played.removeAt(i)
            played.add(id)
        }
        normalize()
        pos = order.indexOf(id)
    }

    private fun normalize() {
        if (!shuffle) return
        val head = played.toHashSet()
        val rest = order.filter { it !in head }
        order = ArrayList<String>(played.size + rest.size).apply {
            addAll(played)
            addAll(rest)
        }
    }

    /** 섞기 토글. 들은 곡은 그대로 두고 안 들은 곡만 새로 섞는다(끄면 목록 순서). */
    fun setShuffle(all: List<String>, on: Boolean) {
        val cur = current
        shuffle = on
        if (on) {
            val set = all.toHashSet()
            played = played.filter { it in set }.toMutableList()
            if (cur != null && cur in set) {
                played.remove(cur)
                played.add(cur)
            }
            val head = played.toHashSet()
            val rest = shuffled(all.filter { it !in head })
            order = ArrayList<String>(played.size + rest.size).apply {
                addAll(played)
                addAll(rest)
            }
        } else {
            order = ArrayList(all)
        }
        pos = if (cur == null) -1 else order.indexOf(cur)
    }

    /** 폴더 추가/삭제 등으로 곡 목록이 바뀌었을 때. 순서와 기록은 유지하고 새 곡만 안 들은 구간에 랜덤 삽입한다. */
    fun updateLibrary(all: List<String>, currentOverride: String? = null) {
        val cur = currentOverride ?: current
        val set = all.toHashSet()
        val old = order.toHashSet()
        played = played.filter { it in set }.toMutableList()
        if (shuffle) {
            val head = played.toHashSet()
            val rest = order.filter { it in set && it !in head }.toMutableList()
            for (p in all) {
                if (p !in old && p !in head) {
                    rest.add(rng.nextInt(rest.size + 1), p)
                }
            }
            order = ArrayList<String>(played.size + rest.size).apply {
                addAll(played)
                addAll(rest)
            }
        } else {
            order = ArrayList(all)
        }
        pos = if (cur == null) -1 else order.indexOf(cur)
    }

    /** 한 바퀴가 끝나 전체 반복으로 새 바퀴를 시작한다. */
    fun newRound(all: List<String>) {
        val cur = current
        played = ArrayList()
        val list = if (shuffle) shuffled(all) else ArrayList(all)
        if (shuffle && cur != null && list.size > 1 && list[0] == cur) {
            val k = 1 + rng.nextInt(list.size - 1)
            val tmp = list[0]; list[0] = list[k]; list[k] = tmp
        }
        order = list
        pos = -1
    }

    /**
     * ExoPlayer가 전체 반복으로 이미 startId로 넘어온 직후 새 바퀴를 시작할 때 사용.
     * startId를 새 바퀴 첫 곡으로 두고 나머지를 섞되, 직전 곡(avoidNext)이 바로 두 번째로 오지 않게 피한다.
     */
    fun newRoundStartingAt(all: List<String>, startId: String, avoidNext: String? = null) {
        played = ArrayList<String>().apply { add(startId) }
        if (shuffle) {
            val rest = shuffled(all.filter { it != startId })
            if (avoidNext != null && rest.size > 1 && rest[0] == avoidNext) {
                val k = 1 + rng.nextInt(rest.size - 1)
                val tmp = rest[0]; rest[0] = rest[k]; rest[k] = tmp
            }
            order = ArrayList<String>(all.size).apply {
                add(startId)
                addAll(rest)
            }
        } else {
            order = ArrayList(all)
        }
        pos = order.indexOf(startId)
    }

    private fun shuffled(src: List<String>): MutableList<String> {
        val list = ArrayList(src)
        for (i in list.size - 1 downTo 1) {
            val j = rng.nextInt(i + 1)
            val tmp = list[i]; list[i] = list[j]; list[j] = tmp
        }
        return list
    }

    private fun distinctIn(src: List<String>?, allowed: Set<String>): MutableList<String> {
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        if (src != null) {
            for (p in src) {
                if (p in allowed && seen.add(p)) out.add(p)
            }
        }
        return out
    }
}

/** 셔플 순서와 이번 바퀴에서 들은 곡을 order.json에 원자적으로 저장/복원한다. */
object OrderStore {
    private const val FILE = "order.json"
    private const val LEGACY_PLAYED = "played.txt"

    data class Saved(val shuffle: Boolean, val played: List<String>, val order: List<String>?)

    @Synchronized
    fun load(ctx: Context): Saved? {
        val f = File(ctx.filesDir, FILE)
        if (f.exists()) {
            return try {
                val o = JSONObject(f.readText())
                val pArr = o.optJSONArray("played")
                val played = if (pArr != null) List(pArr.length()) { pArr.getString(it) } else emptyList()
                val oArr = o.optJSONArray("order")
                val order = if (oArr != null) List(oArr.length()) { oArr.getString(it) } else null
                Saved(o.optBoolean("shuffle", false), played, order)
            } catch (_: Exception) {
                null
            }
        }
        // 이전 버전(played.txt)이 있으면 한 번 이어받는다
        val legacy = File(ctx.filesDir, LEGACY_PLAYED)
        if (legacy.exists()) {
            return try {
                val lines = legacy.readLines().filter { it.isNotEmpty() }.distinct()
                Saved(shuffle = true, played = lines, order = null)
            } catch (_: Exception) {
                null
            }
        }
        return null
    }

    @Synchronized
    fun save(ctx: Context, shuffle: Boolean, played: List<String>, order: List<String>?) {
        try {
            val o = JSONObject()
                .put("shuffle", shuffle)
                .put("played", JSONArray(played))
            if (order != null) o.put("order", JSONArray(order))
            val tmp = File(ctx.filesDir, "$FILE.tmp")
            tmp.writeText(o.toString())
            val dst = File(ctx.filesDir, FILE)
            if (!tmp.renameTo(dst)) {
                dst.delete()
                tmp.renameTo(dst)
            }
        } catch (_: Exception) {
        }
    }
}
