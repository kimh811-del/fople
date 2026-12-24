package com.dangeun.fople

import android.app.Application
import android.content.ComponentName
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.state.ToggleableState
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** 이름 붙여 저장한 폴더 선택 조합. */
data class Preset(val name: String, val on: Set<String>, val off: Set<String>)

/** 재생에서 제외된 곡. */
data class ExcludedTrack(val id: String, val display: String)

/** 폴더 선택 화면의 한 줄. */
data class FolderNode(
    val key: String,
    val name: String,
    val depth: Int,
    val total: Int,                // 하위 폴더까지 합친 곡 수
    val state: ToggleableState,    // 전체 선택 / 일부 선택 / 선택 안 함
    val rootUri: Uri?,             // 사용자가 직접 추가한 폴더면 그 URI
    val own: Int = 0,              // 이 폴더 안에 바로 있는 곡 수
    val ownOn: Boolean = true,     // 이 폴더 안의 곡이 포함되어 있는지
    val hasKids: Boolean = false   // 하위 폴더가 있는지
) {
    /** 하위 폴더가 있고 자기 곡도 있을 때만, 이 폴더의 곡만 따로 켜고 끌 수 있다. */
    val canToggleOwn: Boolean get() = hasKids && own > 0
}

class PlayerViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences(PlayerStore.PREFS, 0)

    var folders by mutableStateOf(loadFolders())
        private set
    var tracks by mutableStateOf(PlayerStore.loadTracks(app))
        private set
    var excludedTracks by mutableStateOf(loadExcludedTracks())
        private set
    var excludedTrackIds by mutableStateOf(excludedTracks.mapTo(HashSet()) { it.id })
        private set
    val playableTracks: List<Track>
        get() = tracks.filter { it.id !in excludedTrackIds }
    var currentId by mutableStateOf<String?>(null)
        private set
    var currentTitle by mutableStateOf("")
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var shuffle by mutableStateOf(false)
        private set
    var repeatMode by mutableStateOf(Player.REPEAT_MODE_OFF)
        private set
    var positionMs by mutableStateOf(0L)
        private set
    var durationMs by mutableStateOf(0L)
        private set
    var cover by mutableStateOf<Bitmap?>(null)
        private set

    // 보기 옵션
    var sortByDate by mutableStateOf(prefs.getBoolean("sort_date", false))
        private set
    var showHeaders by mutableStateOf(prefs.getBoolean("headers", true))
        private set
    var totalTracks by mutableIntStateOf(0)   // 선택 여부와 상관없는 전체 곡 수
        private set
    var normalize by mutableStateOf(prefs.getBoolean("normalize", false))
        private set
    // 취침 타이머: 마지막 설정 시간은 기억하고, 동작은 1회성(기본 꺼짐)
    var savedSleepMinutes by mutableIntStateOf(prefs.getInt("sleep_minutes", 30).coerceIn(1, 23 * 60 + 59))
        private set
    var sleepRemainingSec by mutableIntStateOf(0)
        private set
    // 노래 목록을 펼쳐 보는 중인지. 앱을 켤 때는 항상 숨김(저장하지 않음).
    var listOpen by mutableStateOf(false)

    // 폴더 트리 (선택 화면용). 첫 스캔이 끝나야 채워진다.
    var folderTree by mutableStateOf<List<FolderNode>>(emptyList())
        private set

    // 저장한 선택 조합
    var presets by mutableStateOf(loadPresets())
        private set
    var activePreset by mutableStateOf(prefs.getString("active_preset", null))
        private set

    // 메인 목록에서 접어 둔 폴더
    var collapsed by mutableStateOf<Set<String>>(
        (prefs.getStringSet("collapsed", emptySet()) ?: emptySet()).toSet()
    )
        private set

    // 파일 태그 (제목/아티스트). 백그라운드에서 조금씩 읽어서 채운다.
    @Volatile
    private var tags: Map<String, Tag> = PlayerStore.loadTags(app)
    private var tagJob: Job? = null

    private var allTracks: List<Track> = emptyList()   // 선택 여부와 무관한 전체 스캔 결과
    private var excluded: Set<String> =                 // 체크 해제된 폴더 키
        (prefs.getStringSet("excluded", emptySet()) ?: emptySet()).toSet()
    private var known: Set<String> =                    // 한 번이라도 본 폴더 키
        (prefs.getStringSet("known", emptySet()) ?: emptySet()).toSet()

    private var controller: MediaController? = null
    private var pendingSearchQuery: String? = null
    private var hasPendingSearch = false
    private val scanLock = Mutex()
    private var selectionDebounceJob: Job? = null
    private var coverJob: Job? = null
    private var coverFor: String? = null

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            syncStateFromPlayer(player)
        }
    }

    init {
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val future = MediaController.Builder(app, token).buildAsync()
        future.addListener({
            controller = runCatching { future.get() }.getOrNull()
            controller?.let { c ->
                c.addListener(playerListener)
                syncStateFromPlayer(c)
                syncQueue()
                if (hasPendingSearch) {
                    val q = pendingSearchQuery
                    hasPendingSearch = false
                    pendingSearchQuery = null
                    playFromSearch(q)
                }
            }
        }, ContextCompat.getMainExecutor(app))
    }

    private fun syncStateFromPlayer(p: Player) {
        val id = p.currentMediaItem?.mediaId
        currentId = id
        currentTitle = computeTitle(id, p.currentMediaItem?.mediaMetadata)
        isPlaying = p.isPlaying
        shuffle = p.shuffleModeEnabled
        repeatMode = p.repeatMode
        positionMs = p.currentPosition.coerceAtLeast(0)
        durationMs = p.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0L
        if (id != coverFor) {
            coverFor = id
            loadCover(id)
        }
    }

    /** 재생 중인 곡의 "제목 - 아티스트". 목록의 최신 태그를 우선 쓰고, 없으면 재생 큐의 정보를 쓴다. */
    private fun computeTitle(id: String?, meta: MediaMetadata?): String {
        if (id == null) return ""
        val t = tracks.firstOrNull { it.id == id }
        if (t != null) return displayTitle(t.title, t.artist)
        return displayTitle(meta?.title?.toString().orEmpty(), meta?.artist?.toString())
    }

    private fun loadCover(id: String?) {
        coverJob?.cancel()
        if (id == null) {
            cover = null
            return
        }
        val folderCover = tracks.firstOrNull { it.id == id }?.cover
        val ctx = getApplication<Application>()
        coverJob = viewModelScope.launch {
            cover = withContext(Dispatchers.IO) { CoverLoader.load(ctx, id.toUri(), folderCover, 1080) }
        }
    }

    // ---------- 폴더 & 옵션 ----------

    private fun loadFolders(): List<Uri> =
        (prefs.getString("folders", "") ?: "")
            .split('\n').filter { it.isNotBlank() }.map { it.toUri() }

    private fun saveFolders(list: List<Uri>) {
        prefs.edit().putString("folders", list.joinToString("\n")).apply()
        folders = list
    }

    fun addFolder(uri: Uri) {
        if (uri in folders) return
        saveFolders(folders + uri)
        // 새로 추가한 폴더는 펼친 채로 목록을 보여준다
        val prefix = "$uri\n"
        collapsed = collapsed.filterNot { it.startsWith(prefix) }.toSet()
        prefs.edit().putStringSet("collapsed", collapsed).apply()
        listOpen = true
        viewModelScope.launch { refresh() }
    }

    fun removeFolder(uri: Uri) {
        saveFolders(folders - uri)
        val prefix = "$uri\n"
        excluded = excluded.filterNot { it.startsWith(prefix) }.toSet()
        known = known.filterNot { it.startsWith(prefix) }.toSet()
        collapsed = collapsed.filterNot { it.startsWith(prefix) }.toSet()
        prefs.edit().putStringSet("collapsed", collapsed).apply()
        saveSelection()
        viewModelScope.launch { refresh() }
    }

    private fun saveSelection() {
        prefs.edit()
            .putStringSet("excluded", excluded)
            .putStringSet("known", known)
            .apply()
    }

    /** 폴더 체크 상태만 즉시 화면에 반영하고, 무거운 목록·큐 동기화는 350ms 뒤에 일괄 적용한다. */
    private fun scheduleSelectionApply() {
        updateFolderTreeStatesOnly()
        selectionDebounceJob?.cancel()
        selectionDebounceJob = viewModelScope.launch {
            delay(350)
            scanLock.withLock { applySelection() }
        }
    }

    /** 폴더 창을 닫을 때 대기 중인 선택 변경을 즉시 반영한다. */
    fun flushSelection() {
        val job = selectionDebounceJob ?: return
        if (!job.isActive) return
        job.cancel()
        selectionDebounceJob = null
        viewModelScope.launch {
            scanLock.withLock { applySelection() }
        }
    }

    /** 기존 folderTree의 체크 상태(state, ownOn)만 O(F)로 빠르게 갱신한다. */
    private fun updateFolderTreeStatesOnly() {
        val nodes = folderTree
        if (nodes.isEmpty()) return
        val kids = HashMap<String, MutableList<Int>>()
        val indexByKey = HashMap<String, Int>(nodes.size * 2)
        nodes.forEachIndexed { idx, n -> indexByKey[n.key] = idx }
        nodes.forEachIndexed { idx, n ->
            val pk = parentKey(n.key)
            if (pk != null && pk in indexByKey) kids.getOrPut(pk) { ArrayList() }.add(idx)
        }
        val states = arrayOfNulls<ToggleableState>(nodes.size)
        for (i in nodes.indices.reversed()) {
            val k = nodes[i].key
            var allOn = k !in excluded
            var allOff = k in excluded
            for (ci in kids[k].orEmpty()) {
                val cs = states[ci]
                if (cs != ToggleableState.On) allOn = false
                if (cs != ToggleableState.Off) allOff = false
            }
            states[i] = when {
                allOn -> ToggleableState.On
                allOff -> ToggleableState.Off
                else -> ToggleableState.Indeterminate
            }
        }
        folderTree = nodes.mapIndexed { i, n ->
            n.copy(state = states[i]!!, ownOn = n.key !in excluded)
        }
    }

    /** 폴더 체크를 뒤집는다. 하위 폴더도 함께 따라간다. */
    fun toggleFolder(key: String) {
        val node = folderTree.firstOrNull { it.key == key } ?: return
        val check = node.state != ToggleableState.On
        val affected = folderTree.map { it.key }
            .filter { it == key || it.startsWith("$key/") }
        excluded = if (check) excluded - affected.toSet() else excluded + affected
        if (check) {
            // 새로 켠 폴더는 펼친 채로 보여준다
            collapsed = collapsed - affected.toSet()
            prefs.edit().putStringSet("collapsed", collapsed).apply()
            listOpen = true
        }
        markActivePreset(null)
        saveSelection()
        scheduleSelectionApply()
    }

    /** 이 폴더(와 하위 폴더)만 남기고 나머지는 전부 끈다. play가 true면 그 폴더의 곡을 바로 재생한다. */
    fun soloFolder(key: String, thenPlay: Boolean = false) {
        selectionDebounceJob?.cancel()
        viewModelScope.launch {
            scanLock.withLock {
                val keys = folderTree.map { it.key }
                if (key !in keys) return@withLock
                val family = keys.filter { it == key || it.startsWith("$key/") }.toSet()
                val others = keys.filterNot { it in family }.toSet()
                excluded = (excluded - keys.toSet()) + others
                collapsed = collapsed - family
                prefs.edit().putStringSet("collapsed", collapsed).apply()
                markActivePreset(null)
                saveSelection()
                applySelection()
                if (thenPlay && playableTracks.isNotEmpty()) {
                    val shuffle = controller?.shuffleModeEnabled == true
                    play(if (shuffle) (0 until playableTracks.size).random() else 0)
                }
            }
        }
    }

    /** 이 폴더 안의 곡만 켜고 끈다 (하위 폴더는 그대로). 하위 폴더가 있는 폴더에서만 동작한다. */
    fun toggleOwn(key: String) {
        val node = folderTree.firstOrNull { it.key == key } ?: return
        if (!node.canToggleOwn) return
        excluded = if (key in excluded) excluded - key else excluded + key
        markActivePreset(null)
        saveSelection()
        scheduleSelectionApply()
    }

    /** 위쪽 요약용: 곡이 들어 있는 폴더 수 (선택됨, 전체). */
    val folderCounts: Pair<Int, Int>
        get() = folderTree.count { it.own > 0 && it.ownOn } to folderTree.count { it.own > 0 }

    // ---------- 곡 제외 / 복원 ----------

    private fun loadExcludedTracks(): List<ExcludedTrack> = try {
        val arr = JSONArray(prefs.getString("excluded_tracks", "[]"))
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            ExcludedTrack(o.getString("id"), o.getString("d"))
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun storeExcludedTracks(list: List<ExcludedTrack>) {
        val arr = JSONArray()
        for (e in list) {
            arr.put(JSONObject().put("id", e.id).put("d", e.display))
        }
        prefs.edit().putString("excluded_tracks", arr.toString()).apply()
        excludedTracks = list
        excludedTrackIds = list.mapTo(HashSet()) { it.id }
    }

    fun setTrackExcluded(track: Track, exclude: Boolean) {
        viewModelScope.launch {
            scanLock.withLock {
                val c = controller
                if (exclude && c != null && c.currentMediaItem?.mediaId == track.id && c.isPlaying && c.hasNextMediaItem()) {
                    c.seekToNext()
                }
                val next = if (exclude) {
                    if (track.id in excludedTrackIds) excludedTracks
                    else excludedTracks + ExcludedTrack(track.id, displayTitle(track.title, track.artist))
                } else {
                    excludedTracks.filterNot { it.id == track.id }
                }
                storeExcludedTracks(next)
                withContext(Dispatchers.IO) { PlayerStore.saveTracks(getApplication(), playableTracks) }
                syncQueue()
            }
        }
    }

    fun restoreExcludedTrack(id: String) {
        viewModelScope.launch {
            scanLock.withLock {
                storeExcludedTracks(excludedTracks.filterNot { it.id == id })
                withContext(Dispatchers.IO) { PlayerStore.saveTracks(getApplication(), playableTracks) }
                syncQueue()
            }
        }
    }

    fun restoreAllExcludedTracks() {
        viewModelScope.launch {
            scanLock.withLock {
                storeExcludedTracks(emptyList())
                withContext(Dispatchers.IO) { PlayerStore.saveTracks(getApplication(), playableTracks) }
                syncQueue()
            }
        }
    }

    // ---------- 선택 조합 (프리셋) ----------

    private fun parentKey(k: String): String? =
        if (k.substringAfter('\n').contains('/')) k.substringBeforeLast('/') else null

    private fun markActivePreset(name: String?) {
        activePreset = name
        prefs.edit().putString("active_preset", name).apply()
    }

    private fun loadPresets(): List<Preset> = try {
        val arr = JSONArray(prefs.getString("presets", "[]"))
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            val on = o.getJSONArray("on")
            val off = o.getJSONArray("off")
            Preset(
                name = o.getString("n"),
                on = List(on.length()) { on.getString(it) }.toSet(),
                off = List(off.length()) { off.getString(it) }.toSet()
            )
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun storePresets(list: List<Preset>) {
        val arr = JSONArray()
        for (p in list) {
            arr.put(
                JSONObject()
                    .put("n", p.name)
                    .put("on", JSONArray(p.on.toList()))
                    .put("off", JSONArray(p.off.toList()))
            )
        }
        prefs.edit().putString("presets", arr.toString()).apply()
        presets = list
    }

    /** 지금의 체크 상태를 이름 붙여 저장한다. 같은 이름이 있으면 덮어쓴다. */
    fun savePreset(rawName: String) {
        val name = rawName.trim()
        if (name.isEmpty()) return
        val keys = folderTree.map { it.key }
        if (keys.isEmpty()) return
        val p = Preset(name, keys.filter { it !in excluded }.toSet(), keys.filter { it in excluded }.toSet())
        storePresets(presets.filterNot { it.name == name } + p)
        markActivePreset(name)
    }

    fun deletePreset(name: String) {
        storePresets(presets.filterNot { it.name == name })
        if (activePreset == name) markActivePreset(null)
    }

    fun applyPreset(name: String) {
        val p = presets.firstOrNull { it.name == name } ?: return
        val keys = folderTree.map { it.key }   // 상위 폴더가 먼저 오는 순서
        val off = HashSet<String>()
        for (k in keys) {
            val on = when (k) {
                in p.on -> true
                in p.off -> false
                // 조합을 저장한 뒤에 생긴 폴더는 상위 폴더를 따른다
                else -> parentKey(k)?.let { it !in off } ?: false
            }
            if (!on) off.add(k)
        }
        excluded = (excluded - keys.toSet()) + off
        markActivePreset(name)
        saveSelection()
        scheduleSelectionApply()
    }

    // ---------- 메인 목록 폴더 접기 ----------

    fun toggleCollapsed(folderKey: String) {
        collapsed = if (folderKey in collapsed) collapsed - folderKey else collapsed + folderKey
        prefs.edit().putStringSet("collapsed", collapsed).apply()
    }

    /** 현재 목록의 폴더를 전부 접거나(true) 전부 편다(false). */
    fun setAllCollapsed(fold: Boolean) {
        collapsed = if (fold) collapsed + tracks.map { it.folderKey } else collapsed - tracks.map { it.folderKey }.toSet()
        prefs.edit().putStringSet("collapsed", collapsed).apply()
    }

    /** 폴더 구분이 보이는 상태에서 모든 폴더가 접혀 있어 곡 줄이 하나도 없는가. */
    val allFolded: Boolean
        get() = showHeaders && !sortByDate && tracks.isNotEmpty() &&
            tracks.all { it.folderKey in collapsed }

    fun updateSortByDate(v: Boolean) {
        sortByDate = v
        prefs.edit().putBoolean("sort_date", v).apply()
        viewModelScope.launch { refresh() }
    }

    fun updateNormalize(v: Boolean) {
        normalize = v
        prefs.edit().putBoolean("normalize", v).apply()   // 재생 서비스가 이 값을 지켜보고 있다
    }

    fun updateShowHeaders(v: Boolean) {
        showHeaders = v
        prefs.edit().putBoolean("headers", v).apply()
    }

    // ---------- 스캔 & 재생목록 동기화 ----------

    /** 선택된 폴더를 다시 스캔한다. 변화가 있으면 목록과 재생 중인 큐에 반영. */
    suspend fun refresh() {
        scanLock.withLock {
            val ctx = getApplication<Application>()
            val current = folders
            allTracks = withContext(Dispatchers.IO) {
                current.flatMap { FolderScanner.scan(ctx, it) }.distinctBy { it.id }
            }
            applySelection()
        }
        startTagLoad()
    }

    /** 아직 태그를 읽지 않은 곡만 골라 백그라운드에서 읽는다. */
    private fun startTagLoad() {
        if (tagJob?.isActive == true) return
        val pending = allTracks.filter { tags[it.id]?.modified != it.modified }
        if (pending.isEmpty()) return
        val ctx = getApplication<Application>()
        tagJob = viewModelScope.launch(Dispatchers.IO) {
            val acc = HashMap(tags)
            var n = 0
            try {
                for (t in pending) {
                    ensureActive()
                    acc[t.id] = TagReader.read(ctx, t.uri, t.modified)
                    n++
                    if (n % 40 == 0) {
                        publishTags(acc)
                        if (n % 200 == 0) PlayerStore.saveTags(ctx, acc)
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    publishTags(acc)
                    PlayerStore.saveTags(ctx, acc)
                }
            }
        }
    }

    private suspend fun publishTags(acc: Map<String, Tag>) {
        tags = HashMap(acc)
        withContext(Dispatchers.Main) {
            scanLock.withLock { applySelection() }
        }
    }

    private fun withTag(t: Track): Track {
        val tag = tags[t.id]?.takeIf { it.modified == t.modified } ?: return t
        return t.copy(title = tag.title.ifEmpty { t.title }, artist = tag.artist)
    }

    /** 전체 스캔 결과에 폴더 선택 상태를 적용해 재생목록과 폴더 트리를 만든다. */
    private suspend fun applySelection() {
        val ctx = getApplication<Application>()
        val snapFolders = folders
        val snapAll = allTracks
        val snapExcluded = excluded
        val snapKnown = known
        val snapSortByDate = sortByDate

        data class SelectionResult(
            val newExcluded: Set<String>,
            val newKnown: Set<String>,
            val changed: Boolean,
            val tree: List<FolderNode>,
            val list: List<Track>
        )

        val res = withContext(Dispatchers.Default) {
            // 폴더 키 → 그 폴더에 직접 들어 있는 곡 수 (트리 순서 유지)
            val counts = LinkedHashMap<String, Int>()
            val rootOf = HashMap<String, Uri>()
            val byRoot = snapAll.groupBy { it.root }
            for (rootUri in snapFolders) {
                val root = rootUri.toString()
                val rootKey = folderKey(root, FolderScanner.folderName(ctx, rootUri))
                counts.getOrPut(rootKey) { 0 }
                rootOf[rootKey] = rootUri
                for (t in byRoot[root].orEmpty()) {
                    var path = ""
                    for (seg in t.folder.split('/')) {
                        path = if (path.isEmpty()) seg else "$path/$seg"
                        counts.getOrPut(folderKey(root, path)) { 0 }
                    }
                    val k = t.folderKey
                    counts[k] = (counts[k] ?: 0) + 1
                }
            }

            // 새로 생긴 폴더는 상위 폴더의 선택 상태를 물려받는다
            val nextExcluded = HashSet(snapExcluded)
            val nextKnown = HashSet(snapKnown)
            var changed = false
            for (k in counts.keys) {
                if (k in nextKnown) continue
                val parent = parentKey(k)
                if (parent != null && parent in nextExcluded) nextExcluded.add(k)
                nextKnown.add(k)
                changed = true
            }

            // O(F) 하위 트리 집계 (기존 O(F^2) startsWith 반복 제거)
            val keys = counts.keys.toList()
            val indexByKey = HashMap<String, Int>(keys.size * 2)
            keys.forEachIndexed { i, k -> indexByKey[k] = i }
            val kids = HashMap<String, MutableList<Int>>()
            keys.forEachIndexed { i, k ->
                val pk = parentKey(k)
                if (pk != null && pk in indexByKey) kids.getOrPut(pk) { ArrayList() }.add(i)
            }
            val totals = IntArray(keys.size)
            val states = arrayOfNulls<ToggleableState>(keys.size)
            for (i in keys.indices.reversed()) {
                val k = keys[i]
                var tot = counts[k] ?: 0
                var allOn = k !in nextExcluded
                var allOff = k in nextExcluded
                for (ci in kids[k].orEmpty()) {
                    tot += totals[ci]
                    val cs = states[ci]
                    if (cs != ToggleableState.On) allOn = false
                    if (cs != ToggleableState.Off) allOff = false
                }
                totals[i] = tot
                states[i] = when {
                    allOn -> ToggleableState.On
                    allOff -> ToggleableState.Off
                    else -> ToggleableState.Indeterminate
                }
            }
            val tree = keys.mapIndexed { i, k ->
                val label = k.substringAfter('\n')
                FolderNode(
                    key = k,
                    name = label.substringAfterLast('/'),
                    depth = label.count { it == '/' },
                    total = totals[i],
                    state = states[i]!!,
                    rootUri = rootOf[k],
                    own = counts[k] ?: 0,
                    ownOn = k !in nextExcluded,
                    hasKids = !kids[k].isNullOrEmpty()
                )
            }

            var list = snapAll.filter { it.folderKey !in nextExcluded }.map(::withTag)
            if (snapSortByDate) list = list.sortedByDescending { it.modified }
            SelectionResult(nextExcluded, nextKnown, changed, tree, list)
        }

        if (res.changed) {
            excluded = res.newExcluded
            known = res.newKnown
            saveSelection()
        }
        folderTree = res.tree
        totalTracks = snapAll.size

        if (res.list != tracks) {
            tracks = res.list
            // 태그가 늦게 읽혀도 재생 화면의 제목이 바로 따라오게 한다
            controller?.let { c ->
                currentTitle = computeTitle(c.currentMediaItem?.mediaId, c.currentMediaItem?.mediaMetadata)
            }
            val saveList = playableTracks
            withContext(Dispatchers.IO) { PlayerStore.saveTracks(ctx, saveList) }
        }
        syncQueue()
    }

    /** 재생 큐가 목록과 다르면, 재생 중인 곡은 끊지 않고 배치 단위로 새 목록을 반영한다. */
    private fun syncQueue() {
        val c = controller ?: return
        val n = c.mediaItemCount
        if (n == 0) return
        val list = playableTracks
        if (n == list.size && (0 until n).all { c.getMediaItemAt(it).mediaId == list[it].id }) return

        val curId = c.currentMediaItem?.mediaId
        val idx = list.indexOfFirst { it.id == curId }
        if (idx < 0) {
            c.stop()
            c.clearMediaItems()
            return
        }
        // 1) 목록에서 사라진 곡들을 연속 구간으로 묶어 한 번에 제거한다 (IPC 횟수 최소화)
        val wanted = list.mapTo(HashSet(list.size * 2)) { it.id }
        var i = c.mediaItemCount - 1
        while (i >= 0) {
            if (c.getMediaItemAt(i).mediaId !in wanted) {
                val end = i + 1
                while (i > 0 && c.getMediaItemAt(i - 1).mediaId !in wanted) i--
                c.removeMediaItems(i, end)
            }
            i--
        }

        // 2) 남은 곡들의 순서가 목록 순서와 같으면, 새 곡들을 연속 구간으로 묶어 한 번에 끼워 넣는다.
        val have = HashSet<String>(c.mediaItemCount * 2)
        val remaining = ArrayList<String>(c.mediaItemCount)
        for (k in 0 until c.mediaItemCount) {
            val id = c.getMediaItemAt(k).mediaId
            have.add(id)
            remaining.add(id)
        }
        val expected = list.filter { it.id in have }.map { it.id }
        if (remaining == expected) {
            var pos = 0
            while (pos < list.size) {
                if (pos < c.mediaItemCount && c.getMediaItemAt(pos).mediaId == list[pos].id) {
                    pos++
                    continue
                }
                val start = pos
                val batch = ArrayList<androidx.media3.common.MediaItem>()
                while (pos < list.size && (start >= c.mediaItemCount || c.getMediaItemAt(start).mediaId != list[pos].id)) {
                    batch.add(list[pos].toMediaItem())
                    pos++
                }
                c.addMediaItems(start, batch)
            }
            return
        }

        // 3) 정렬 방식이 바뀌어 순서 자체가 달라졌으면, 재생 중인 곡은 끊지 않고 앞뒤를 새 목록으로 교체한다
        val curIdx = c.currentMediaItemIndex
        val newIdx = list.indexOfFirst { it.id == curId }
        c.removeMediaItems(curIdx + 1, c.mediaItemCount)
        c.removeMediaItems(0, curIdx)
        c.addMediaItems(0, list.subList(0, newIdx).map { it.toMediaItem() })
        c.addMediaItems(list.subList(newIdx + 1, list.size).map { it.toMediaItem() })
    }

    // ---------- 재생 컨트롤 ----------

    fun playTrack(track: Track) {
        val idx = playableTracks.indexOfFirst { it.id == track.id }
        if (idx >= 0) play(idx)
    }

    fun play(index: Int) {
        val c = controller ?: return
        val list = playableTracks
        if (index !in list.indices) return
        // 큐가 이미 이 목록과 같으면 큐를 새로 만들지 않고 그 곡으로 이동만 한다
        // (큐를 새로 만들면 섞기 순서와 들은 곡 기록이 사라진다)
        val sameQueue = c.mediaItemCount == list.size &&
            (0 until list.size).all { c.getMediaItemAt(it).mediaId == list[it].id }
        if (sameQueue) {
            c.seekTo(index, C.TIME_UNSET)
        } else {
            c.setMediaItems(list.map { it.toMediaItem() }, index, C.TIME_UNSET)
        }
        c.prepare()
        c.play()
        // 섞기 중이면, 누른 곡을 지금 곡으로 삼는다 (들은 곡 기록과 나머지 순서는 그대로)
        if (c.shuffleModeEnabled) {
            c.sendCustomCommand(SessionCommand(PlaybackService.CMD_FRESH_ORDER, Bundle.EMPTY), Bundle.EMPTY)
        }
    }

    fun togglePlay() {
        val c = controller ?: return
        if (c.mediaItemCount == 0) {
            val list = playableTracks
            if (list.isNotEmpty()) {
                val idx = if (c.shuffleModeEnabled) (0 until list.size).random() else 0
                play(idx)
            }
            return
        }
        if (c.isPlaying) {
            c.pause()
        } else {
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            c.play()
        }
    }

    /** AI/음성 비서(MEDIA_PLAY_FROM_SEARCH) 요청 처리: 프리셋 → 곡 제목/아티스트 → 폴더명 순으로 찾아 재생. */
    fun playFromSearch(rawQuery: String?) {
        val c = controller
        if (c == null) {
            hasPendingSearch = true
            pendingSearchQuery = rawQuery
            return
        }
        val q = rawQuery?.trim().orEmpty()
        if (q.isEmpty()) {
            if (!c.isPlaying) togglePlay()
            return
        }
        // 1) 저장한 조합(프리셋) 이름이 일치하면 그 조합을 적용하고 바로 재생
        val preset = presets.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: presets.firstOrNull { it.name.contains(q, ignoreCase = true) }
        if (preset != null) {
            viewModelScope.launch {
                selectionDebounceJob?.cancel()
                scanLock.withLock {
                    val keys = folderTree.map { it.key }
                    if (keys.isNotEmpty()) {
                        val off = HashSet<String>()
                        for (k in keys) {
                            val on = when (k) {
                                in preset.on -> true
                                in preset.off -> false
                                else -> parentKey(k)?.let { it !in off } ?: false
                            }
                            if (!on) off.add(k)
                        }
                        excluded = (excluded - keys.toSet()) + off
                        markActivePreset(preset.name)
                        saveSelection()
                        applySelection()
                    }
                    val list = playableTracks
                    if (list.isNotEmpty()) {
                        val idx = if (c.shuffleModeEnabled) (0 until list.size).random() else 0
                        play(idx)
                    }
                }
            }
            return
        }

        val list = playableTracks
        if (list.isEmpty()) return

        // 2) 곡 제목 또는 아티스트 일치
        val byTrack = list.indexOfFirst {
            it.title.contains(q, ignoreCase = true) || it.artist.contains(q, ignoreCase = true)
        }
        if (byTrack >= 0) {
            play(byTrack)
            return
        }

        // 3) 폴더 이름 일치
        val folderMatches = list.indices.filter { list[it].folder.contains(q, ignoreCase = true) }
        if (folderMatches.isNotEmpty()) {
            val pick = if (c.shuffleModeEnabled) folderMatches.random() else folderMatches.first()
            play(pick)
            return
        }

        // 4) 일치 항목이 없으면 기본 재생
        if (!c.isPlaying) togglePlay()
    }

    fun next() { controller?.seekToNext() }

    // 3초 이상 재생했으면 곡 처음으로, 아니면 이전 곡 (Media3 기본 동작)
    fun previous() { controller?.seekToPrevious() }

    fun seekTo(ms: Long) { controller?.seekTo(ms) }

    fun toggleShuffle() { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }

    fun cycleRepeat() {
        val c = controller ?: return
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun startSleepTimer(minutes: Int) {
        val m = minutes.coerceIn(1, 23 * 60 + 59)
        savedSleepMinutes = m
        prefs.edit().putInt("sleep_minutes", m).apply()
        val args = Bundle().apply { putInt("minutes", m) }
        controller?.sendCustomCommand(SessionCommand(PlaybackService.CMD_SLEEP_START, Bundle.EMPTY), args)
        sleepRemainingSec = m * 60
    }

    fun cancelSleepTimer() {
        controller?.sendCustomCommand(SessionCommand(PlaybackService.CMD_SLEEP_CANCEL, Bundle.EMPTY), Bundle.EMPTY)
        sleepRemainingSec = 0
    }

    fun extendSleepTimer(addMinutes: Int = 10) {
        val args = Bundle().apply { putInt("minutes", addMinutes) }
        controller?.sendCustomCommand(SessionCommand(PlaybackService.CMD_SLEEP_EXTEND, Bundle.EMPTY), args)
        if (sleepRemainingSec > 0) sleepRemainingSec += addMinutes * 60
    }

    fun pollPosition() {
        val c = controller
        if (c != null) {
            positionMs = c.currentPosition.coerceAtLeast(0)
            durationMs = c.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0L
        }
        val endWall = prefs.getLong("sleep_end_wall_ms", 0L)
        sleepRemainingSec = if (endWall > 0L) {
            ((endWall - System.currentTimeMillis() + 999L) / 1000L).toInt().coerceAtLeast(0)
        } else 0
    }

    override fun onCleared() {
        controller?.removeListener(playerListener)
        controller?.release()
        controller = null
    }
}
