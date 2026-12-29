package com.dangeun.fople

import android.app.PendingIntent
import android.content.Intent
import android.media.audiofx.LoudnessEnhancer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** 백그라운드 재생 + 알림/잠금화면/블루투스 컨트롤을 담당하는 서비스. */
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private lateinit var player: ExoPlayer
    private val handler = Handler(Looper.getMainLooper())

    // 재생 중에는 5초마다 위치를 저장해 둔다 (강제 종료 대비)
    private val ticker = object : Runnable {
        override fun run() {
            if (player.isPlaying) saveState()
            handler.postDelayed(this, 5000)
        }
    }

    // ---- 섞기: Windows PlayOrder와 동일한 재생 순서·들은 곡 관리 ----
    private val po = PlayOrder()
    private var savedOrder: OrderStore.Saved? = null
    private var syncingOrder = false
    private var prevIndex = -1   // 직전에 재생하던 곡의 번호 (한 바퀴 끝 판단용)
    private var prevId: String? = null
    private val saver = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val artLoader = java.util.concurrent.Executors.newSingleThreadExecutor()

    private fun saveOrder() {
        val shuf = po.shuffle
        val playedSnap = ArrayList(po.played)
        val orderSnap = if (shuf) ArrayList(po.order) else null
        val app = applicationContext
        saver.execute {
            OrderStore.save(app, shuf, playedSnap, orderSnap)
        }
    }

    /** 지금 섞기 순서(창 번호 목록). */
    private fun currentOrder(): List<Int> {
        val tl = player.currentTimeline
        if (tl.isEmpty) return emptyList()
        val out = ArrayList<Int>(tl.windowCount)
        var i = tl.getFirstWindowIndex(true)
        while (i != C.INDEX_UNSET && out.size < tl.windowCount) {
            out.add(i)
            i = tl.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true)
        }
        return out
    }

    private fun queueIdList(): List<String> {
        val n = player.mediaItemCount
        return List(n) { player.getMediaItemAt(it).mediaId }
    }

    private fun ensureOrderInitialized(allIds: List<String>, shuffle: Boolean, curId: String?) {
        if (allIds.isEmpty()) return
        if (po.order.isEmpty()) {
            val saved = savedOrder
            val useSaved = saved != null && saved.shuffle == shuffle
            po.restore(
                all = allIds,
                shuffle = shuffle,
                savedPlayed = if (useSaved) saved!!.played else null,
                savedOrder = if (useSaved) saved!!.order else null,
                current = curId
            )
            savedOrder = null
        } else {
            po.updateLibrary(allIds, currentOverride = curId)
        }
    }

    /** PlayOrder의 순서를 ExoPlayer의 ShuffleOrder에 동기적으로 반영하고 order.json에 저장한다. */
    private fun syncShuffleToPlayer() {
        val n = player.mediaItemCount
        if (n == 0) return
        if (player.shuffleModeEnabled) {
            val idx = HashMap<String, Int>(n * 2)
            for (i in 0 until n) idx[player.getMediaItemAt(i).mediaId] = i
            val indices = ArrayList<Int>(n)
            val seen = BooleanArray(n)
            for (id in po.order) {
                val i = idx[id] ?: continue
                if (!seen[i]) {
                    seen[i] = true
                    indices.add(i)
                }
            }
            for (i in 0 until n) if (!seen[i]) indices.add(i)
            if (indices != currentOrder()) {
                syncingOrder = true
                try {
                    player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(indices.toIntArray(), System.nanoTime()))
                } finally {
                    syncingOrder = false
                }
            }
        }
        saveOrder()
    }

    // ---- 음량 맞춤: 큰 곡은 볼륨을 줄이고 작은 곡은 LoudnessEnhancer로 안전하게 키운다 ----
    private var gainNow = 1f
    private var gainWant = 1f
    private var boostNow = 0
    private var boostWant = 0
    private var enhancer: LoudnessEnhancer? = null
    private var enhancerSessionId = 0

    // ---- 취침 타이머 (1회성, 화면이 꺼져도 서비스에서 정확히 동작) ----
    private var sleepEndElapsedMs = 0L
    private var sleepFade = 1f

    private data class LoudJob(val id: String, val uri: android.net.Uri, val modified: Long)
    private val loudQueue = ArrayList<LoudJob>()
    private val loudQueued = HashSet<String>()
    private val loudLock = Object()
    private var loudThread: Thread? = null

    private fun normalizeOn() = getSharedPreferences(PlayerStore.PREFS, 0).getBoolean("normalize", false)
    private fun modifiedOf(item: MediaItem): Long = item.mediaMetadata.extras?.getLong("modified") ?: 0L

    private fun applyAudioLevel() {
        player.volume = (gainNow * sleepFade).coerceIn(0f, 1f)
        val effectiveBoost = if (sleepFade < 1f) (boostNow * sleepFade).toInt().coerceAtLeast(0) else boostNow
        val sid = player.audioSessionId
        if (effectiveBoost > 0 && sid != C.AUDIO_SESSION_ID_UNSET && sid != 0) {
            try {
                if (enhancer == null || enhancerSessionId != sid) {
                    try { enhancer?.release() } catch (_: Throwable) {}
                    enhancer = LoudnessEnhancer(sid)
                    enhancerSessionId = sid
                }
                enhancer?.setTargetGain(effectiveBoost)
                enhancer?.enabled = true
            } catch (_: Throwable) {
            }
        } else {
            try {
                enhancer?.setTargetGain(0)
                enhancer?.enabled = false
            } catch (_: Throwable) {
            }
        }
    }

    private fun saveSleepWall(wallMs: Long) {
        getSharedPreferences(PlayerStore.PREFS, 0).edit().putLong("sleep_end_wall_ms", wallMs).apply()
    }

    private val sleepTicker = object : Runnable {
        override fun run() {
            if (sleepEndElapsedMs == 0L) return
            val rem = sleepEndElapsedMs - SystemClock.elapsedRealtime()
            if (rem <= 0L) {
                sleepEndElapsedMs = 0L
                sleepFade = 1f
                saveSleepWall(0L)
                if (player.isPlaying) player.pause()
                applyAudioLevel()
                return
            }
            sleepFade = if (rem <= 8000L) (rem / 8000f).coerceIn(0f, 1f) else 1f
            applyAudioLevel()
            handler.postDelayed(this, 250)
        }
    }

    private fun startSleepTimer(minutes: Int) {
        val durMs = minutes.coerceIn(1, 23 * 60 + 59) * 60_000L
        sleepEndElapsedMs = SystemClock.elapsedRealtime() + durMs
        sleepFade = 1f
        saveSleepWall(System.currentTimeMillis() + durMs)
        applyAudioLevel()
        handler.removeCallbacks(sleepTicker)
        handler.post(sleepTicker)
    }

    private fun cancelSleepTimer() {
        sleepEndElapsedMs = 0L
        sleepFade = 1f
        saveSleepWall(0L)
        handler.removeCallbacks(sleepTicker)
        applyAudioLevel()
    }

    private fun extendSleepTimer(addMinutes: Int) {
        if (sleepEndElapsedMs == 0L) return
        val addMs = addMinutes * 60_000L
        sleepEndElapsedMs += addMs
        val rem = (sleepEndElapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        sleepFade = 1f
        saveSleepWall(System.currentTimeMillis() + rem)
        applyAudioLevel()
    }

    private val ramp = object : Runnable {
        override fun run() {
            val dg = gainWant - gainNow
            val db = boostWant - boostNow
            val gDone = kotlin.math.abs(dg) < 0.01f
            val bDone = kotlin.math.abs(db) < 15
            gainNow = if (gDone) gainWant else gainNow + dg * 0.2f
            boostNow = if (bDone) boostWant else boostNow + (db * 0.2f).toInt()
            applyAudioLevel()
            if (!gDone || !bDone) handler.postDelayed(this, 30)
        }
    }

    private fun rampTo(adj: Loudness.Adjustment) {
        gainWant = adj.volume
        boostWant = adj.boostMb
        handler.removeCallbacks(ramp)
        handler.post(ramp)
    }

    /** 새 곡이 시작될 때: 분석된 값이 있으면 바로, 없으면 부드러운 임시값으로 시작하고 분석이 끝나면 맞춘다. */
    private fun applyGainForCurrent() {
        if (!normalizeOn()) { rampTo(Loudness.Adjustment.UNITY); return }
        val item = player.currentMediaItem ?: return
        val adj = Loudness.adjustmentFor(this, item.mediaId, modifiedOf(item))
        handler.removeCallbacks(ramp)
        if (adj != null) {
            gainNow = adj.volume; gainWant = gainNow
            boostNow = adj.boostMb; boostWant = boostNow
            applyAudioLevel()
        } else {
            gainNow = 0.78f; gainWant = gainNow
            boostNow = 0; boostWant = 0
            applyAudioLevel()
            enqueueLoud(listOf(item), urgent = true)
        }
    }

    /** 다음 재생 예정 1~2곡을 미리 분석해 곡 전환 시 볼륨 튐을 방지한다. */
    private fun enqueueLookahead() {
        if (!normalizeOn()) return
        val tl = player.currentTimeline
        if (tl.isEmpty) return
        val nexts = ArrayList<MediaItem>(2)
        var idx = player.currentMediaItemIndex
        repeat(2) {
            idx = tl.getNextWindowIndex(idx, player.repeatMode, player.shuffleModeEnabled)
            if (idx == C.INDEX_UNSET || idx !in 0 until player.mediaItemCount) return@repeat
            val it = player.getMediaItemAt(idx)
            if (!Loudness.has(this, it.mediaId, modifiedOf(it))) nexts.add(it)
        }
        if (nexts.isNotEmpty()) enqueueLoud(nexts, urgent = true)
    }

    private fun enqueueLoud(items: List<MediaItem>, urgent: Boolean = false) {
        if (!normalizeOn()) return
        synchronized(loudLock) {
            for (it in items) {
                val uri = it.localConfiguration?.uri ?: continue
                val id = it.mediaId
                val mod = modifiedOf(it)
                if (Loudness.has(this, id, mod)) continue
                if (urgent) {
                    loudQueue.removeAll { p -> p.id == id }
                    loudQueue.add(0, LoudJob(id, uri, mod))
                } else if (loudQueued.add(id)) {
                    loudQueue.add(LoudJob(id, uri, mod))
                }
            }
            if (loudThread == null) {
                loudThread = Thread { loudWorker() }.apply {
                    isDaemon = true
                    priority = Thread.MIN_PRIORITY
                    name = "loudness"
                    start()
                }
            }
            loudLock.notifyAll()
        }
    }

    private fun loudWorker() {
        var done = 0
        while (true) {
            var job: LoudJob? = null
            synchronized(loudLock) {
                while (loudQueue.isEmpty() || !normalizeOn()) {
                    if (done > 0) { Loudness.save(this); done = 0 }
                    try { loudLock.wait() } catch (_: InterruptedException) { return }
                }
                job = loudQueue.removeAt(0)
                loudQueued.remove(job!!.id)
            }
            val (id, uri, mod) = job ?: continue
            if (Loudness.has(this, id, mod)) continue
            val adj = Loudness.analyzeAdjustment(this, id, uri, mod)
            if (++done % 25 == 0) Loudness.save(this)
            handler.post {
                if (normalizeOn() && player.currentMediaItem?.mediaId == id) rampTo(adj)
            }
        }
    }

    private val enqueueAll = Runnable {
        val n = player.mediaItemCount
        enqueueLoud(List(n) { player.getMediaItemAt(it) })
    }

    private val prefListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "normalize") handler.post {
            applyGainForCurrent()
            if (normalizeOn()) enqueueAll.run() else synchronized(loudLock) { loudLock.notifyAll() }
        }
    }

    private val listener = object : Player.Listener {
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            // 들은 곡은 그대로 두고, 지금 곡을 들은 곡 끝으로 맞춘 뒤 안 들은 곡만 새로 섞는다
            val allIds = queueIdList()
            if (allIds.isEmpty()) return
            if (po.order.isEmpty()) {
                ensureOrderInitialized(allIds, shuffleModeEnabled, player.currentMediaItem?.mediaId)
            } else {
                po.setShuffle(allIds, shuffleModeEnabled)
            }
            syncShuffleToPlayer()
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            handler.removeCallbacks(enqueueAll)
            handler.postDelayed(enqueueAll, 2000)
            if (syncingOrder) return
            val allIds = queueIdList()
            if (allIds.isEmpty()) return
            // 폴더 추가/삭제로 목록이 바뀌면 순서·기록은 유지하고 새 곡만 안 들은 구간에 랜덤 삽입
            ensureOrderInitialized(allIds, player.shuffleModeEnabled, player.currentMediaItem?.mediaId)
            syncShuffleToPlayer()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying && sleepEndElapsedMs == 0L && sleepFade < 1f) {
                sleepFade = 1f
                applyAudioLevel()
            }
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            applyAudioLevel()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            applyGainForCurrent()
            enqueueLookahead()
            val id = mediaItem?.mediaId ?: return
            // 전체 반복으로 마지막 곡에서 처음 곡으로 돌아왔다(자동 넘김이든 다음 곡 버튼이든): 새 바퀴
            val tl = player.currentTimeline
            val shuf = player.shuffleModeEnabled
            val wrapped = !tl.isEmpty && player.repeatMode == Player.REPEAT_MODE_ALL &&
                tl.windowCount > 1 &&
                prevIndex == tl.getLastWindowIndex(shuf) &&
                player.currentMediaItemIndex == tl.getFirstWindowIndex(shuf) &&
                reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED
            val lastId = prevId
            prevIndex = player.currentMediaItemIndex
            prevId = id
            val allIds = queueIdList()
            if (allIds.isEmpty()) return
            if (wrapped) {
                po.newRoundStartingAt(allIds, id, avoidNext = lastId)
                syncShuffleToPlayer()
            } else if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
                if (po.order.isEmpty()) {
                    ensureOrderInitialized(allIds, shuf, id)
                } else {
                    val p = po.order.indexOf(id)
                    if (p >= 0) po.navigate(p) else po.select(id)
                }
                syncShuffleToPlayer()
            }
        }

        override fun onEvents(p: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                    Player.EVENT_REPEAT_MODE_CHANGED,
                    Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_TIMELINE_CHANGED
                )
            ) {
                saveState()
            }
            if (events.containsAny(
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                    Player.EVENT_REPEAT_MODE_CHANGED,
                    Player.EVENT_TIMELINE_CHANGED
                )
            ) {
                updateWidget()
            }
        }
    }

    private var artFor: String? = null
    private var artLoaded = false

    /** 위젯을 현재 상태로 다시 그린다. 곡이 바뀌었으면 커버도 새로 읽는다. */
    private fun updateWidget(playing: Boolean = player.isPlaying) {
        PlayerWidget.push(this, currentTitle(), playing, player.shuffleModeEnabled, player.repeatMode)

        val item = player.currentMediaItem
        val id = item?.mediaId
        if (artLoaded && id == artFor) return
        artLoaded = true
        artFor = id
        val folderCover = item?.mediaMetadata?.artworkUri
        val app = applicationContext
        artLoader.execute {
            // 위젯의 둥근 커버는 작게 쓰므로 큰 그림을 읽지 않는다
            val bmp = id?.let { CoverLoader.load(app, it.toUri(), folderCover, 320) }
            PlayerWidget.saveArt(app, bmp)
            handler.post {
                if (artFor == id) {
                    val w = PlayerStore.loadWidget(app)
                    PlayerWidget.push(app, w.title, w.playing, w.shuffle, w.repeat)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()

        savedOrder = OrderStore.load(this)
        saveSleepWall(0L)
        restore()
        player.addListener(listener)
        applyGainForCurrent()
        enqueueLookahead()
        getSharedPreferences(PlayerStore.PREFS, 0).registerOnSharedPreferenceChangeListener(prefListener)
        updateWidget()

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo
                ): MediaSession.ConnectionResult {
                    val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                        .add(SessionCommand(CMD_FRESH_ORDER, Bundle.EMPTY))
                        .add(SessionCommand(CMD_SLEEP_START, Bundle.EMPTY))
                        .add(SessionCommand(CMD_SLEEP_CANCEL, Bundle.EMPTY))
                        .add(SessionCommand(CMD_SLEEP_EXTEND, Bundle.EMPTY))
                        .build()
                    return MediaSession.ConnectionResult.accept(
                        commands,
                        MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
                    )
                }

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle
                ): ListenableFuture<SessionResult> {
                    when (customCommand.customAction) {
                        CMD_FRESH_ORDER -> {
                            // 목록에서 곡을 눌렀을 때: 그 곡을 지금 곡(들은 곡 맨 끝)으로 삼고 나머지는 유지
                            val allIds = queueIdList()
                            val curId = player.currentMediaItem?.mediaId
                            if (allIds.isNotEmpty() && curId != null) {
                                if (po.order.isEmpty()) ensureOrderInitialized(allIds, player.shuffleModeEnabled, curId)
                                else po.select(curId)
                                syncShuffleToPlayer()
                            }
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        CMD_SLEEP_START -> {
                            startSleepTimer(args.getInt("minutes", 30))
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        CMD_SLEEP_CANCEL -> {
                            cancelSleepTimer()
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        CMD_SLEEP_EXTEND -> {
                            extendSleepTimer(args.getInt("minutes", 10))
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                    }
                    return super.onCustomCommand(session, controller, customCommand, args)
                }

                @androidx.annotation.OptIn(UnstableApi::class)
                override fun onPlaybackResumption(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo
                ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    val tracks = PlayerStore.loadTracks(this@PlaybackService)
                    if (tracks.isEmpty()) {
                        return Futures.immediateFailedFuture(UnsupportedOperationException("No tracks"))
                    }
                    val st = PlayerStore.loadState(this@PlaybackService)
                    player.shuffleModeEnabled = st.shuffle
                    player.repeatMode = st.repeat
                    val found = st.id?.let { id -> tracks.indexOfFirst { it.id == id } } ?: -1
                    val startIndex = if (found >= 0) found else if (st.shuffle) (0 until tracks.size).random() else 0
                    val startPos = if (found >= 0) st.positionMs.coerceAtLeast(0L) else C.TIME_UNSET
                    prevIndex = startIndex
                    val startId = tracks[startIndex].id
                    prevId = startId
                    val allIds = tracks.map { it.id }
                    ensureOrderInitialized(allIds, st.shuffle, startId)
                    val items = tracks.map { it.toMediaItem() }
                    if (st.shuffle) {
                        handler.post { syncShuffleToPlayer() }
                    }
                    return Futures.immediateFuture(
                        MediaSession.MediaItemsWithStartPosition(items, startIndex, startPos)
                    )
                }
            })
            .build()

        handler.postDelayed(ticker, 5000)
    }

    /** 마지막으로 듣던 곡과 위치를 재생 대기 상태로 되살린다 (자동 재생은 하지 않음). */
    private fun restore() {
        val st = PlayerStore.loadState(this)
        player.shuffleModeEnabled = st.shuffle
        player.repeatMode = st.repeat
        val id = st.id ?: return
        val tracks = PlayerStore.loadTracks(this)
        val idx = tracks.indexOfFirst { it.id == id }
        if (idx < 0) return
        player.setMediaItems(tracks.map { it.toMediaItem() }, idx, st.positionMs)
        // 저장된 order.json을 이어서 복원 (현재 곡은 들은 곡 맨 끝으로 맞춰 다음 곡이 안 들은 곡에서 나오게 함)
        prevIndex = idx
        prevId = id
        ensureOrderInitialized(tracks.map { it.id }, st.shuffle, id)
        syncShuffleToPlayer()
        player.prepare()
    }

    companion object {
        /** 화면 앱이 서비스에 보내는 "지금 곡부터 새로 섞기" 명령 */
        const val CMD_FRESH_ORDER = "fmplayer.fresh_order"
        const val CMD_SLEEP_START = "fmplayer.sleep_start"
        const val CMD_SLEEP_CANCEL = "fmplayer.sleep_cancel"
        const val CMD_SLEEP_EXTEND = "fmplayer.sleep_extend"
    }

    private fun currentTitle(): String {
        val m = player.currentMediaItem?.mediaMetadata ?: return ""
        return displayTitle(m.title?.toString().orEmpty(), m.artist?.toString())
    }

    private fun saveState() {
        val id = if (player.mediaItemCount == 0) null else player.currentMediaItem?.mediaId
        PlayerStore.saveState(
            this,
            PlayerStore.State(
                id = id,
                positionMs = if (id == null) 0L else player.currentPosition.coerceAtLeast(0),
                shuffle = player.shuffleModeEnabled,
                repeat = player.repeatMode
            )
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        saveState()
        if (!player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(ramp)
        handler.removeCallbacks(sleepTicker)
        handler.removeCallbacks(enqueueAll)
        saveSleepWall(0L)
        try { enhancer?.release() } catch (_: Throwable) {}
        enhancer = null
        getSharedPreferences(PlayerStore.PREFS, 0).unregisterOnSharedPreferenceChangeListener(prefListener)
        loudThread?.interrupt()
        Loudness.save(this)
        saver.shutdown()
        artLoader.shutdownNow()
        saveState()
        PlayerWidget.push(this, currentTitle(), false, player.shuffleModeEnabled, player.repeatMode)
        player.removeListener(listener)
        session?.release()
        session = null
        player.release()
        super.onDestroy()
    }
}
