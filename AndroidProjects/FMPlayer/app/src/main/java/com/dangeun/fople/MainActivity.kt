package com.dangeun.fople

import android.Manifest
import android.app.SearchManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.layout.Arrangement
import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.produceState
import androidx.compose.ui.draw.alpha
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import com.dangeun.fople.ui.theme.AppBg
import com.dangeun.fople.ui.theme.FMPlayerTheme
import com.dangeun.fople.ui.theme.LcdGreen
import com.dangeun.fople.ui.theme.TextMain
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// 커버 배경 조절값 (숫자만 바꾸면 느낌이 달라진다)
private val BG_BLUR = 70.dp          // 뒷배경 흐림 정도 (클수록 더 흐려짐)
private const val BG_ALPHA = 0.32f   // 뒷배경 진하기 (작을수록 여리여리해짐)
private const val BG_SATURATION = 0.85f // 뒷배경 색 선명도 (1 = 원래 색)
private const val FRONT_ALPHA = 0.42f   // 가운데 선명한 커버의 진하기 (클수록 또렷)
private const val FRONT_SIZE = 0.92f    // 가운데 커버가 화면에서 차지하는 비율
private const val SCRIM = 0.22f      // 글자가 잘 읽히도록 전체에 깔아주는 어두운 막
private const val PANEL_ALPHA = 0.10f   // 조작부 검은 바탕의 진하기 (클수록 진해짐)
private const val CLEAR_FRONT_ALPHA = 0.95f // 접힘/숨김일 때 가운데 커버의 진하기
private const val CLEAR_SCRIM = 0.05f       // 접힘/숨김일 때 어두운 막

class MainActivity : ComponentActivity() {

    private val vm: PlayerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )

        // 화면이 보이는 동안 30초마다 폴더를 다시 확인해서 추가/삭제된 파일을 반영한다.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    vm.refresh()
                    delay(30_000)
                }
            }
        }

        setContent {
            FMPlayerTheme {
                PlayerScreen(vm)
            }
        }
        handleVoiceIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleVoiceIntent(intent)
    }

    private fun handleVoiceIntent(intent: Intent?) {
        if (intent?.action != MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) return
        val q = intent.getStringExtra(SearchManager.QUERY)
            ?: intent.getStringExtra(MediaStore.EXTRA_MEDIA_TITLE)
            ?: intent.getStringExtra(MediaStore.EXTRA_MEDIA_ARTIST)
            ?: intent.getStringExtra(MediaStore.EXTRA_MEDIA_ALBUM)
        vm.playFromSearch(q)
    }
}

/** 흐린 배경용: 긴 변 32px 정도까지 여러 번 절반씩 줄인다 (한 번에 줄이면 거칠어진다). */
private fun tinyBlur(src: Bitmap): Bitmap {
    var cur = src
    val target = 32
    while (maxOf(cur.width, cur.height) / 2 >= target) {
        val next = Bitmap.createScaledBitmap(cur, cur.width / 2, cur.height / 2, true)
        if (cur !== src) cur.recycle()
        cur = next
    }
    return if (cur === src) Bitmap.createScaledBitmap(src, src.width, src.height, true) else cur
}

private sealed interface ListRow {
    val key: String
}

private data class HeaderRow(
    val folder: String,
    override val key: String,
    val folderKey: String,
    val count: Int,
    val folded: Boolean
) : ListRow

private data class TrackRow(val index: Int, val track: Track) : ListRow {
    override val key: String get() = track.id
}

@Composable
fun PlayerScreen(vm: PlayerViewModel) {
    val context = LocalContext.current
    var showFolders by remember { mutableStateOf(false) }
    var showSleep by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }

    // 알림 권한 (Android 13+)
    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    // 폴더 선택기
    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            vm.addFolder(uri)
        }
    }

    // 재생 위치 갱신
    LaunchedEffect(Unit) {
        while (true) {
            vm.pollPosition()
            delay(500)
        }
    }

    BackHandler(enabled = vm.listOpen) { vm.listOpen = false }

    // 곡 줄이 안 보일 때(목록 숨김 / 폴더 전부 접힘)는 커버를 또렷하게 보여준다
    val clearCover = vm.tracks.isNotEmpty() && (!vm.listOpen || vm.allFolded)
    val frontAlpha by animateFloatAsState(if (clearCover) CLEAR_FRONT_ALPHA else FRONT_ALPHA, label = "front")
    val scrimAlpha by animateFloatAsState(if (clearCover) CLEAR_SCRIM else SCRIM, label = "scrim")

    Box(
        Modifier
            .fillMaxSize()
            .background(AppBg)
    ) {
        // ── 커버 이미지 배경 ──
        Crossfade(targetState = vm.cover, animationSpec = tween(700), label = "cover") { bmp ->
            if (bmp != null) {
                val image = remember(bmp) { bmp.asImageBitmap() }
                val soften = remember {
                    ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(BG_SATURATION) })
                }
                Box(Modifier.fillMaxSize()) {
                    // 1겹: 화면 전체에 깔리는 아주 흐리고 옅은 배경.
                    // 실시간 흐림 효과 대신, 아주 작게 줄인 그림을 늘려 쓴다 (모든 폰에서 같은 모양, 메모리·그래픽 부담 적음)
                    val blurred = remember(bmp) { tinyBlur(bmp).asImageBitmap() }
                    Image(
                        bitmap = blurred,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        alpha = BG_ALPHA,
                        colorFilter = soften,
                        filterQuality = FilterQuality.High,
                        modifier = Modifier.fillMaxSize()
                    )
                    // 2겹: 화면 중앙에 원래 비율 그대로 놓이는 선명한 커버
                    Image(
                        bitmap = image,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        alpha = frontAlpha,
                        modifier = Modifier
                            .fillMaxSize(FRONT_SIZE)
                            .align(Alignment.Center)
                    )
                }
            } else {
                Box(Modifier.fillMaxSize())
            }
        }
        if (vm.cover != null) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = scrimAlpha))
            )
        }

        Column(
            Modifier
                .fillMaxSize()
                .systemBarsPadding()
        ) {
            TopBar(
                vm,
                onSleep = { showSleep = true },
                onFolders = { showFolders = true },
                onSettings = { showSettings = true }
            )
            HorizontalDivider(color = LcdGreen.copy(alpha = 0.25f))

            if (vm.tracks.isEmpty()) {
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        stringResource(if (vm.folders.isEmpty()) R.string.add_folder_prompt else R.string.no_music),
                        color = TextMain.copy(alpha = 0.7f)
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(onClick = { showFolders = true }) { Text(stringResource(R.string.folder_list)) }
                }
            } else if (!vm.listOpen) {
                // 목록 숨김: 커버만. 탭하거나 위로 밀면 노래 목록이 나온다.
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .pointerInput(Unit) { detectTapGestures { vm.listOpen = true } }
                        .pointerInput(Unit) {
                            detectVerticalDragGestures { _, dy -> if (dy < -6f) vm.listOpen = true }
                        }
                ) {
                    Text(
                        stringResource(R.string.hidden_hint),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = TextMain.copy(alpha = 0.35f),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 8.dp)
                    )
                }
            } else {
                // 폴더가 전부 접혀서 곡 줄이 없을 때는 빈 바탕을 누르면 목록이 숨겨진다
                // (폴더 줄과 버튼은 자기 클릭을 먼저 처리하므로 영향 없음)
                Column(
                    Modifier
                        .weight(1f)
                        .then(
                            if (vm.allFolded) {
                                Modifier.clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) { vm.listOpen = false }
                            } else Modifier
                        )
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(Color.Black.copy(alpha = 0.45f))
                    ) {
                        if (vm.showHeaders && !vm.sortByDate) {
                            val folded = vm.allFolded
                            Text(
                                stringResource(if (folded) R.string.unfold_all else R.string.fold_all),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                color = LcdGreen.copy(alpha = 0.85f),
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { vm.setAllCollapsed(!folded) }
                                    .padding(vertical = 10.dp)
                            )
                        }
                        Text(
                            stringResource(R.string.hide_list),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = LcdGreen.copy(alpha = 0.85f),
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .weight(1f)
                                .clickable { vm.listOpen = false }
                                .padding(vertical = 10.dp)
                        )
                    }
                    TrackList(vm, Modifier.weight(1f), onPick = { vm.listOpen = false })
                }
            }

            ControlPanel(vm)
        }
    }

    if (showFolders) {
        FolderDialog(
            vm = vm,
            onAdd = { folderPicker.launch(null) },
            onClose = {
                vm.flushSelection()
                showFolders = false
            }
        )
    }

    if (showSleep) {
        SleepTimerDialog(vm = vm, onClose = { showSleep = false })
    }

    if (showSettings) {
        SettingsDialog(vm = vm, onClose = { showSettings = false })
    }
}

@Composable
private fun TopBar(
    vm: PlayerViewModel,
    onSleep: () -> Unit,
    onFolders: () -> Unit,
    onSettings: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "FOPLE",
                color = LcdGreen,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp,
                letterSpacing = 3.sp
            )
            Text(
                when {
                    vm.folders.isEmpty() -> stringResource(R.string.status_no_folder)
                    vm.activePreset != null ->
                        stringResource(R.string.status_preset, vm.activePreset!!, vm.playableTracks.size)
                    else -> {
                        val (selF, totF) = vm.folderCounts
                        val totT = maxOf(vm.totalTracks, vm.tracks.size)
                        val activeT = vm.playableTracks.size
                        if (selF == totF && activeT == totT)
                            stringResource(R.string.status_folders, totF, totT)
                        else
                            stringResource(R.string.status_folders_part, selF, totF, activeT, totT)
                    }
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = TextMain.copy(alpha = 0.6f)
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (vm.sleepRemainingSec > 0) {
                Text(
                    fmtTimer(vm.sleepRemainingSec),
                    color = LcdGreen,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    modifier = Modifier
                        .clickable { onSleep() }
                        .padding(horizontal = 4.dp, vertical = 6.dp)
                )
            }
            IconButton(onClick = onSleep) {
                Icon(
                    painterResource(R.drawable.ic_timer),
                    contentDescription = stringResource(R.string.cd_sleep_timer),
                    tint = if (vm.sleepRemainingSec > 0) LcdGreen else TextMain.copy(alpha = 0.65f)
                )
            }
            IconButton(onClick = onFolders) {
                Icon(painterResource(R.drawable.ic_folder), contentDescription = stringResource(R.string.folder_list), tint = LcdGreen)
            }
            IconButton(onClick = onSettings) {
                Icon(
                    painterResource(R.drawable.ic_settings),
                    contentDescription = stringResource(R.string.cd_settings),
                    tint = TextMain.copy(alpha = 0.75f)
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrackList(vm: PlayerViewModel, modifier: Modifier, onPick: () -> Unit = {}) {
    val tracks = vm.tracks
    val headers = vm.showHeaders && !vm.sortByDate
    val collapsed = vm.collapsed
    var menuTrack by remember { mutableStateOf<Track?>(null) }
    val rows = remember(tracks, headers, collapsed) {
        val out = ArrayList<ListRow>(tracks.size + 16)
        var i = 0
        while (i < tracks.size) {
            // 같은 폴더가 이어지는 구간을 한 묶음으로 본다
            val fk = tracks[i].folderKey
            var end = i
            while (end < tracks.size && tracks[end].folderKey == fk) end++
            val folded = headers && fk in collapsed
            if (headers) {
                out.add(HeaderRow(tracks[i].folder, "h:$fk", fk, end - i, folded))
            }
            if (!folded) {
                for (j in i until end) out.add(TrackRow(j, tracks[j]))
            }
            i = end
        }
        out
    }

    val listState = rememberLazyListState()
    val latestRows by rememberUpdatedState(rows)
    // 곡이 바뀌었을 때만, 현재 곡이 화면 밖이면 그 위치로 이동한다
    LaunchedEffect(vm.currentId) {
        val i = latestRows.indexOfFirst { it is TrackRow && it.track.id == vm.currentId }
        if (i >= 0) {
            val shown = listState.layoutInfo.visibleItemsInfo.any { it.index == i }
            if (!shown) listState.scrollToItem(maxOf(0, i - 2))
        }
    }

    Box(modifier) {
    LazyColumn(Modifier.fillMaxSize(), state = listState) {
        items(rows, key = { it.key }, contentType = { it is HeaderRow }) { row ->
            when (row) {
                is HeaderRow -> Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.35f))
                        .clickable { vm.toggleCollapsed(row.folderKey) }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "${if (row.folded) "▸" else "▾"} ${row.folder}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = LcdGreen.copy(alpha = 0.85f),
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        "${row.count}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = TextMain.copy(alpha = 0.5f)
                    )
                }

                is TrackRow -> {
                    val playing = row.track.id == vm.currentId
                    val excluded = row.track.id in vm.excludedTrackIds
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(if (playing) LcdGreen.copy(alpha = 0.14f) else Color.Transparent)
                            .combinedClickable(
                                onClick = {
                                    if (excluded) menuTrack = row.track
                                    else {
                                        vm.playTrack(row.track)
                                        onPick()
                                    }
                                },
                                onLongClick = { menuTrack = row.track }
                            )
                            .alpha(if (excluded) 0.32f else 1f)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            if (playing) "▶" else "${row.index + 1}",
                            modifier = Modifier.width(34.dp),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = if (playing) LcdGreen else TextMain.copy(alpha = 0.45f)
                        )
                        CoverThumb(
                            row.track,
                            Modifier
                                .padding(end = 12.dp)
                                .size(46.dp)
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                row.track.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontSize = 15.sp,
                                fontWeight = if (playing) FontWeight.Bold else FontWeight.Normal,
                                color = if (playing) LcdGreen else TextMain
                            )
                            val sub = row.track.artist.ifEmpty { if (!headers) row.track.folder else "" }
                            if (sub.isNotEmpty()) {
                                Text(
                                    sub,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontSize = 12.sp,
                                    color = if (playing) LcdGreen.copy(alpha = 0.8f) else TextMain.copy(alpha = 0.55f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    FastScrollbar(listState) { i ->
        when (val r = rows.getOrNull(i)) {
            is TrackRow -> "${r.index + 1} / ${tracks.size}"
            is HeaderRow -> r.folder.substringAfterLast('/')
            else -> ""
        }
    }
    }

    menuTrack?.let { t ->
        val isExcluded = t.id in vm.excludedTrackIds
        AlertDialog(
            onDismissRequest = { menuTrack = null },
            title = {
                Text(
                    displayTitle(t.title, t.artist),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 16.sp
                )
            },
            text = {
                OutlinedButton(
                    onClick = {
                        vm.setTrackExcluded(t, !isExcluded)
                        menuTrack = null
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(if (isExcluded) R.string.include_track else R.string.exclude_track))
                }
            },
            confirmButton = {
                TextButton(onClick = { menuTrack = null }) { Text(stringResource(R.string.close)) }
            }
        )
    }
}

private object ThumbCache {
    val cache = object : LruCache<String, Any>(16 * 1024) {
        override fun sizeOf(key: String, value: Any): Int =
            if (value is Bitmap) (value.allocationByteCount / 1024).coerceAtLeast(1) else 1
    }
    val none = Any()   // "커버 없음"도 기억해서 다시 찾지 않는다
    val pool = Executors.newFixedThreadPool(2).asCoroutineDispatcher()
}

/** 목록의 곡 한 줄 왼쪽에 보이는 작은 앨범 커버. 화면에 보일 때만 읽는다. */
@Composable
private fun CoverThumb(track: Track, modifier: Modifier) {
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val px = with(density) { 46.dp.roundToPx() * 2 }
    val bmp by produceState<Bitmap?>(
        initialValue = ThumbCache.cache.get(track.id) as? Bitmap,
        key1 = track.id
    ) {
        val hit = ThumbCache.cache.get(track.id)
        if (hit != null) {
            value = hit as? Bitmap
            return@produceState
        }
        val loaded = withContext(ThumbCache.pool) {
            CoverLoader.loadThumb(ctx, track.uri, track.cover, px)
        }
        ThumbCache.cache.put(track.id, loaded ?: ThumbCache.none)
        value = loaded
    }
    Box(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF1C231C)),
        contentAlignment = Alignment.Center
    ) {
        val b = bmp
        if (b != null) {
            Image(
                bitmap = remember(b) { b.asImageBitmap() },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Image(
                painterResource(R.drawable.ic_note),
                contentDescription = null,
                modifier = Modifier
                    .size(22.dp)
                    .alpha(0.5f)
            )
        }
    }
}

/** 오른쪽 끝을 잡고 끌면 목록이 그 위치로 바로 이동하는 빠른 스크롤바. */
@Composable
private fun BoxScope.FastScrollbar(state: LazyListState, label: (Int) -> String) {
    val density = LocalDensity.current
    val thumbH = 56.dp
    val thumbPx = with(density) { thumbH.toPx() }

    var trackPx by remember { mutableStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    val total by remember { derivedStateOf { state.layoutInfo.totalItemsCount } }
    val visible by remember { derivedStateOf { state.layoutInfo.visibleItemsInfo.size } }
    val maxFirst = maxOf(1, total - visible)

    // 화면에 다 들어가는 짧은 목록에는 보이지 않는다
    if (total <= visible) return

    val latestMax by rememberUpdatedState(maxFirst)
    val latestTrack by rememberUpdatedState(trackPx)

    var recent by remember { mutableStateOf(false) }
    LaunchedEffect(state.isScrollInProgress, dragging) {
        if (state.isScrollInProgress || dragging) {
            recent = true
        } else {
            delay(1200)
            recent = false
        }
    }
    val alpha by animateFloatAsState(
        targetValue = if (dragging) 1f else if (recent) 0.8f else 0.3f,
        label = "thumbAlpha"
    )

    val fraction = (state.firstVisibleItemIndex.toFloat() / maxFirst).coerceIn(0f, 1f)
    val travel = (trackPx - thumbPx).coerceAtLeast(0f)
    val thumbTop = (fraction * travel).roundToInt()

    Box(
        Modifier
            .align(Alignment.CenterEnd)
            .fillMaxHeight()
            .width(32.dp)
            .onSizeChanged { trackPx = it.height }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    dragging = true
                    try {
                        fun jump(y: Float) {
                            val room = (latestTrack - thumbPx).coerceAtLeast(1f)
                            val f = ((y - thumbPx / 2f) / room).coerceIn(0f, 1f)
                            state.requestScrollToItem((f * latestMax).roundToInt())
                        }
                        jump(down.position.y)
                        down.consume()
                        do {
                            val event = awaitPointerEvent()
                            val c = event.changes.firstOrNull() ?: break
                            if (c.pressed) {
                                jump(c.position.y)
                                c.consume()
                            }
                        } while (event.changes.any { it.pressed })
                    } finally {
                        dragging = false
                    }
                }
            }
    ) {
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(0, thumbTop) }
                .padding(end = 4.dp)
                .width(6.dp)
                .height(thumbH)
                .clip(RoundedCornerShape(3.dp))
                .background(LcdGreen.copy(alpha = alpha))
        )
    }

    if (dragging) {
        val bubbleShape = RoundedCornerShape(10.dp)
        Text(
            label(state.firstVisibleItemIndex),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = LcdGreen,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(-with(density) { 44.dp.roundToPx() }, thumbTop + (thumbPx / 2f).roundToInt() - with(density) { 16.dp.roundToPx() }) }
                .widthIn(max = 220.dp)
                .clip(bubbleShape)
                .background(Color(0xF00A0D0A))
                .border(1.dp, LcdGreen.copy(alpha = 0.5f), bubbleShape)
                .padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ControlPanel(vm: PlayerViewModel) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .clip(shape)
            .background(Color(0xFF0A0D0A).copy(alpha = PANEL_ALPHA))
            .border(1.dp, LcdGreen.copy(alpha = 0.3f), shape)
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        // LCD 창: 곡 제목이 길면 흘러간다
        Text(
            vm.currentTitle.ifEmpty { "- - -" },
            maxLines = 1,
            color = LcdGreen,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 16.sp,
            modifier = Modifier
                .fillMaxWidth()
                .basicMarquee()
        )

        val dur = vm.durationMs.coerceAtLeast(1L)
        var dragging by remember { mutableStateOf(false) }
        var dragValue by remember { mutableStateOf(0f) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                fmt(if (dragging) dragValue.toLong() else vm.positionMs),
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color = LcdGreen,
                modifier = Modifier.width(46.dp)
            )
            // 윈도우판과 같은 모양: 가는 줄 + 동그란 점
            Slider(
                value = if (dragging) dragValue else vm.positionMs.toFloat().coerceIn(0f, dur.toFloat()),
                onValueChange = { dragging = true; dragValue = it },
                onValueChangeFinished = { vm.seekTo(dragValue.toLong()); dragging = false },
                valueRange = 0f..dur.toFloat(),
                modifier = Modifier.weight(1f),
                thumb = {
                    Box(
                        Modifier
                            .size(14.dp)
                            .background(LcdGreen, CircleShape)
                    )
                },
                track = { state ->
                    val span = (state.valueRange.endInclusive - state.valueRange.start).coerceAtLeast(1f)
                    val frac = ((state.value - state.valueRange.start) / span).coerceIn(0f, 1f)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color(0x33FFFFFF))
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth(frac)
                                .fillMaxHeight()
                                .background(LcdGreen)
                        )
                    }
                }
            )
            Text(
                fmt(vm.durationMs),
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color = TextMain.copy(alpha = 0.7f),
                textAlign = TextAlign.End,
                modifier = Modifier.width(46.dp)
            )
        }

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val off = TextMain.copy(alpha = 0.4f)
            IconButton(onClick = { vm.toggleShuffle() }) {
                Icon(
                    painterResource(R.drawable.ic_shuffle), stringResource(R.string.cd_shuffle),
                    tint = if (vm.shuffle) LcdGreen else off
                )
            }
            IconButton(onClick = { vm.previous() }, modifier = Modifier.size(52.dp)) {
                Icon(painterResource(R.drawable.ic_prev), stringResource(R.string.cd_prev), Modifier.size(32.dp), tint = TextMain)
            }
            IconButton(
                onClick = { vm.togglePlay() },
                modifier = Modifier
                    .size(60.dp)
                    .clip(RoundedCornerShape(30.dp))
                    .background(LcdGreen)
            ) {
                Icon(
                    painterResource(if (vm.isPlaying) R.drawable.ic_pause else R.drawable.ic_play),
                    stringResource(if (vm.isPlaying) R.string.cd_pause else R.string.cd_play),
                    Modifier.size(34.dp),
                    tint = Color(0xFF06210F)
                )
            }
            IconButton(onClick = { vm.next() }, modifier = Modifier.size(52.dp)) {
                Icon(painterResource(R.drawable.ic_next), stringResource(R.string.cd_next), Modifier.size(32.dp), tint = TextMain)
            }
            IconButton(onClick = { vm.cycleRepeat() }) {
                Icon(
                    painterResource(
                        if (vm.repeatMode == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one
                        else R.drawable.ic_repeat
                    ),
                    stringResource(R.string.cd_repeat),
                    tint = if (vm.repeatMode != Player.REPEAT_MODE_OFF) LcdGreen else off
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderDialog(vm: PlayerViewModel, onAdd: () -> Unit, onClose: () -> Unit) {
    var askName by remember { mutableStateOf(false) }
    var presetName by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<String?>(null) }

    if (askName) {
        AlertDialog(
            onDismissRequest = { askName = false },
            title = { Text(stringResource(R.string.preset_name_title)) },
            text = {
                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.preset_name_hint)) }
                )
            },
            confirmButton = {
                TextButton(
                    enabled = presetName.isNotBlank(),
                    onClick = { vm.savePreset(presetName); askName = false }
                ) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { askName = false }) { Text(stringResource(R.string.cancel)) }
            }
        )
        return
    }

    deleteTarget?.let { name ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.preset_delete_title)) },
            text = { Text(stringResource(R.string.preset_delete_msg, name)) },
            confirmButton = {
                TextButton(onClick = { vm.deletePreset(name); deleteTarget = null }) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text(stringResource(R.string.cancel)) }
            }
        )
        return
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.folder_list)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                // ── 저장한 조합 ──
                if (vm.presets.isNotEmpty()) {
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        vm.presets.forEach { p ->
                            val active = p.name == vm.activePreset
                            val chipShape = RoundedCornerShape(50)
                            Row(
                                Modifier
                                    .clip(chipShape)
                                    .background(if (active) LcdGreen.copy(alpha = 0.2f) else Color.Transparent)
                                    .border(
                                        1.dp,
                                        if (active) LcdGreen else TextMain.copy(alpha = 0.35f),
                                        chipShape
                                    )
                                    .clickable { vm.applyPreset(p.name) }
                                    .padding(start = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    p.name,
                                    fontSize = 14.sp,
                                    color = if (active) LcdGreen else TextMain
                                )
                                Text(
                                    "×",
                                    fontSize = 16.sp,
                                    color = TextMain.copy(alpha = 0.6f),
                                    modifier = Modifier
                                        .clickable { deleteTarget = p.name }
                                        .padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }

                when {
                    vm.folders.isEmpty() -> Text(stringResource(R.string.no_folders))
                    vm.folderTree.isEmpty() -> Text(stringResource(R.string.reading_folders))
                    else -> Text(
                        stringResource(R.string.long_press_hint),
                        fontSize = 12.sp,
                        color = TextMain.copy(alpha = 0.5f)
                    )
                }
                vm.folderTree.forEach { node ->
                    key(node.key) {
                        // 오른쪽으로 밀면 "이 폴더만 듣기": 선택을 바꾸고 창을 닫고 바로 재생한다
                        var dx by remember { mutableFloatStateOf(0f) }
                        val threshold = with(LocalDensity.current) { 96.dp.toPx() }
                        Box(Modifier.fillMaxWidth()) {
                            if (dx > 8f) {
                                Box(
                                    Modifier
                                        .matchParentSize()
                                        .background(LcdGreen.copy(alpha = if (dx > threshold) 0.30f else 0.15f))
                                        .padding(start = 12.dp),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    Text(
                                        "▶ " + stringResource(R.string.solo_play),
                                        color = LcdGreen,
                                        fontSize = 13.sp
                                    )
                                }
                            }
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .offset { IntOffset(dx.roundToInt().coerceAtLeast(0), 0) }
                                    .pointerInput(node.key) {
                                        detectHorizontalDragGestures(
                                            onDragStart = { dx = 0f },
                                            onDragEnd = {
                                                val fire = dx > threshold
                                                dx = 0f
                                                if (fire) {
                                                    vm.soloFolder(node.key, thenPlay = true)
                                                    onClose()
                                                }
                                            },
                                            onDragCancel = { dx = 0f }
                                        ) { _, delta -> dx = (dx + delta).coerceAtLeast(0f) }
                                    }
                                    .combinedClickable(
                                        onClick = { vm.toggleFolder(node.key) },
                                        onLongClick = { vm.toggleOwn(node.key) }
                                    )
                                    .padding(start = (node.depth * 18).dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TriStateCheckbox(
                                    state = node.state,
                                    onClick = { vm.toggleFolder(node.key) }
                                )
                                Text(
                                    node.name,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    // 이 폴더 안의 곡이 포함되면 앱 색(민트)
                                    color = if (node.own > 0 && node.ownOn) LcdGreen else Color.Unspecified,
                                    fontWeight = if (node.depth == 0) FontWeight.Bold else FontWeight.Normal
                                )
                                Text(
                                    stringResource(R.string.songs_count, node.total),
                                    fontSize = 12.sp,
                                    color = TextMain.copy(alpha = 0.55f)
                                )
                                val rootUri = node.rootUri
                                if (rootUri != null) {
                                    TextButton(onClick = { vm.removeFolder(rootUri) }) { Text(stringResource(R.string.remove)) }
                                }
                            }
                        }
                    }
                }
                Row(
                    Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(onClick = onAdd) { Text(stringResource(R.string.add_folder)) }
                    if (vm.folderTree.isNotEmpty()) {
                        OutlinedButton(onClick = { presetName = vm.activePreset ?: ""; askName = true }) {
                            Text(stringResource(R.string.save_combo))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } }
    )
}

@Composable
private fun SettingsDialog(vm: PlayerViewModel, onClose: () -> Unit) {
    val context = LocalContext.current
    var showExcluded by remember { mutableStateOf(false) }
    val versionName = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        }.getOrDefault("")
    }

    if (showExcluded) {
        AlertDialog(
            onDismissRequest = { showExcluded = false },
            title = { Text(stringResource(R.string.excluded_tracks_title)) },
            text = {
                val items = vm.excludedTracks
                if (items.isEmpty()) {
                    Text(stringResource(R.string.no_excluded_tracks), color = TextMain.copy(alpha = 0.6f))
                } else {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        items.forEach { e ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    e.display,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontSize = 14.sp
                                )
                                TextButton(onClick = { vm.restoreExcludedTrack(e.id) }) {
                                    Text(stringResource(R.string.restore))
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (vm.excludedTracks.isNotEmpty()) {
                    TextButton(onClick = { vm.restoreAllExcludedTracks() }) {
                        Text(stringResource(R.string.restore_all))
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showExcluded = false }) { Text(stringResource(R.string.close)) }
            }
        )
        return
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.settings)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.sort), fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !vm.sortByDate,
                        onClick = { vm.updateSortByDate(false) },
                        label = { Text(stringResource(R.string.sort_name)) }
                    )
                    FilterChip(
                        selected = vm.sortByDate,
                        onClick = { vm.updateSortByDate(true) },
                        label = { Text(stringResource(R.string.sort_newest)) }
                    )
                }
                OptionSwitch(stringResource(R.string.group_by_folder), vm.showHeaders, enabled = !vm.sortByDate) {
                    vm.updateShowHeaders(it)
                }
                OptionSwitch(stringResource(R.string.normalize_volume), vm.normalize) {
                    vm.updateNormalize(it)
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { showExcluded = true },
                    enabled = vm.excludedTracks.isNotEmpty()
                ) {
                    Text(stringResource(R.string.excluded_tracks_btn, vm.excludedTracks.size))
                }
                if (versionName.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Text(
                        "FOPLE v$versionName",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = TextMain.copy(alpha = 0.5f)
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } }
    )
}

@Composable
private fun OptionSwitch(
    label: String,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            modifier = Modifier.weight(1f),
            color = if (enabled) Color.Unspecified else TextMain.copy(alpha = 0.4f)
        )
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun SleepTimerDialog(vm: PlayerViewModel, onClose: () -> Unit) {
    var hoursText by remember { mutableStateOf((vm.savedSleepMinutes / 60).toString()) }
    var minsText by remember { mutableStateOf((vm.savedSleepMinutes % 60).toString()) }

    fun setTotal(totalMin: Int) {
        val m = totalMin.coerceIn(1, 23 * 60 + 59)
        hoursText = (m / 60).toString()
        minsText = (m % 60).toString()
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.sleep_timer)) },
        text = {
            Column {
                Text(
                    stringResource(R.string.sleep_hint),
                    fontSize = 12.sp,
                    color = TextMain.copy(alpha = 0.6f)
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        stringResource(R.string.sleep_preset_min, 15) to 15,
                        stringResource(R.string.sleep_preset_min, 30) to 30,
                        stringResource(R.string.sleep_preset_hr, 1) to 60,
                        stringResource(R.string.sleep_preset_hr, 2) to 120
                    ).forEach { (label, m) ->
                        OutlinedButton(onClick = { setTotal(m) }) { Text(label) }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = hoursText,
                        onValueChange = { s -> hoursText = s.filter { it.isDigit() }.take(2) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(72.dp)
                    )
                    Text(stringResource(R.string.sleep_hours))
                    OutlinedTextField(
                        value = minsText,
                        onValueChange = { s -> minsText = s.filter { it.isDigit() }.take(2) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(72.dp)
                    )
                    Text(stringResource(R.string.sleep_minutes))
                }
                if (vm.sleepRemainingSec > 0) {
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { vm.extendSleepTimer(10); onClose() }) {
                            Text(stringResource(R.string.sleep_extend))
                        }
                        OutlinedButton(onClick = { vm.cancelSleepTimer(); onClose() }) {
                            Text(stringResource(R.string.sleep_cancel))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val h = hoursText.toIntOrNull()?.coerceIn(0, 23) ?: 0
                val m = minsText.toIntOrNull()?.coerceIn(0, 59) ?: 0
                val total = (h * 60 + m).coerceAtLeast(1)
                vm.startSleepTimer(total)
                onClose()
            }) {
                Text(stringResource(R.string.sleep_start))
            }
        },
        dismissButton = {
            TextButton(onClick = onClose) { Text(stringResource(R.string.close)) }
        }
    )
}

private fun fmt(ms: Long): String {
    val s = (ms / 1000).toInt()
    return "%d:%02d".format(s / 60, s % 60)
}

private fun fmtTimer(sec: Int): String {
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
