package com.nascomic.app

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.LocalOffer
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Size
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun ComicReaderScreen(
    initialQueue: List<ComicItem>,
    initialIndex: Int,
    state: ComicAppState,
    onExit: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    val queue = remember(initialQueue) {
        mutableStateListOf<ComicItem>().apply { addAll(initialQueue) }
    }
    var currentIndex by remember(initialQueue, initialIndex) {
        mutableIntStateOf(initialIndex.coerceIn(0, (initialQueue.size - 1).coerceAtLeast(0)))
    }

    val currentComic = queue.getOrNull(currentIndex)
    if (currentComic == null) {
        LaunchedEffect(Unit) { onExit() }
        return
    }

    val isReadOnly = state.isReadOnly(currentComic)
    val isSeriesMode = state.isSeriesMode(currentComic.source)
    val deletedRels = remember { mutableSetOf<String>() }
    val pageWidth = state.readerPageWidth() // null = full original resolution

    var readerMode by remember { mutableStateOf(state.defaultReaderMode) }
    var hudVisible by remember { mutableStateOf(true) }
    var pages by remember(currentComic.rel) { mutableStateOf<List<ComicPage>>(emptyList()) }
    var isLoadingPages by remember(currentComic.rel) { mutableStateOf(true) }
    var pagesError by remember(currentComic.rel) { mutableStateOf<String?>(null) }
    var reloadNonce by remember(currentComic.rel) { mutableIntStateOf(0) }
    var currentPage by remember(currentComic.rel) {
        mutableIntStateOf(currentComic.lastPage.coerceAtLeast(0))
    }

    var showTagSheet by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var isDeleting by remember { mutableStateOf(false) }

    val latestComic by rememberUpdatedState(currentComic)
    val latestPage by rememberUpdatedState(currentPage)

    DisposableEffect(view) {
        val activity = context.findActivity()
        val window = activity?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        controller?.apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            controller?.show(WindowInsetsCompat.Type.systemBars())
            if (latestComic.rel !in deletedRels) {
                state.markRead(latestComic, latestPage)
            }
        }
    }

    BackHandler {
        if (showTagSheet) {
            showTagSheet = false
        } else if (showDeleteDialog) {
            showDeleteDialog = false
        } else {
            onExit()
        }
    }

    LaunchedEffect(currentComic.rel, reloadNonce) {
        isLoadingPages = true
        pagesError = null
        val liveItem = state.comics.firstOrNull { it.rel == currentComic.rel } ?: currentComic
        val resumePage = liveItem.lastPage.coerceAtLeast(0)
        if (currentComic.rel !in deletedRels) {
            state.markRead(currentComic, resumePage)
        }
        val res = state.getPages(currentComic.rel, forceRefresh = reloadNonce > 0)
        res.onSuccess { loaded ->
            pages = loaded
            val clamped = resumePage.coerceIn(0, (loaded.size - 1).coerceAtLeast(0))
            currentPage = clamped
            isLoadingPages = false
        }.onFailure { err ->
            pagesError = err.message ?: "加载漫画页面失败"
            isLoadingPages = false
        }

        queue.getOrNull(currentIndex + 1)?.let { next ->
            state.prefetchPagesMetadata(next.rel)
        }
    }

    LaunchedEffect(currentComic.rel, currentPage, pages.size) {
        if (pages.isNotEmpty() && currentComic.rel !in deletedRels) {
            delay(1200)
            if (currentComic.rel !in deletedRels) {
                state.markRead(currentComic, currentPage)
            }
        }
    }

    LaunchedEffect(currentComic.rel, currentPage, pages, pageWidth) {
        if (pages.isEmpty()) return@LaunchedEffect
        val loader = context.imageLoader
        val start = (currentPage + 1).coerceAtLeast(0)
        val end = (currentPage + 5).coerceAtMost(pages.lastIndex)
        for (idx in start..end) {
            val url = pages[idx].resolvedUrl(state.serverUrl, currentComic.rel, width = pageWidth)
            val req = ImageRequest.Builder(context)
                .data(url)
                .size(Size.ORIGINAL)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .diskCachePolicy(CachePolicy.ENABLED)
                .build()
            loader.enqueue(req)
        }

        if (currentPage >= (pages.size - 4).coerceAtLeast(0)) {
            val nextComic = queue.getOrNull(currentIndex + 1)
            if (nextComic != null) {
                state.getPages(nextComic.rel).onSuccess { nextPages ->
                    nextPages.take(2).forEach { np ->
                        val nextUrl = np.resolvedUrl(state.serverUrl, nextComic.rel, width = pageWidth)
                        loader.enqueue(
                            ImageRequest.Builder(context)
                                .data(nextUrl)
                                .size(Size.ORIGINAL)
                                .memoryCachePolicy(CachePolicy.ENABLED)
                                .diskCachePolicy(CachePolicy.ENABLED)
                                .build()
                        )
                    }
                }
            }
        }
    }

    fun goToComic(targetIndex: Int) {
        if (targetIndex !in queue.indices) return
        if (currentComic.rel !in deletedRels) {
            state.markRead(currentComic, currentPage)
        }
        currentIndex = targetIndex
    }

    fun goNextComic() {
        if (currentIndex + 1 < queue.size) {
            goToComic(currentIndex + 1)
        } else {
            state.showToast(if (isSeriesMode) "已经是最后一卷了" else "已经是当前列表的最后一本了")
        }
    }

    fun goPrevComic() {
        if (currentIndex > 0) {
            goToComic(currentIndex - 1)
        } else {
            state.showToast(if (isSeriesMode) "已经是第一卷了" else "已经是第一本了")
        }
    }

    fun performDeleteAndNext() {
        if (isDeleting || isReadOnly) return
        val victim = currentComic
        val victimIdx = currentIndex
        isDeleting = true
        scope.launch {
            val res = state.deleteComic(victim)
            isDeleting = false
            res.onSuccess {
                deletedRels.add(victim.rel)
                if (victimIdx in queue.indices && queue[victimIdx].rel == victim.rel) {
                    queue.removeAt(victimIdx)
                } else {
                    queue.removeAll { it.rel == victim.rel }
                }
                if (queue.isEmpty()) {
                    state.showToast("已删除，当前筛选列表已全部刷完")
                    onExit()
                } else {
                    currentIndex = victimIdx.coerceAtMost(queue.lastIndex)
                }
            }
        }
    }

    fun triggerDelete() {
        if (isReadOnly) {
            state.showToast("该书库已设为只读保护，不支持删除")
            return
        }
        if (state.instantDeleteNoConfirm) {
            performDeleteAndNext()
        } else {
            showDeleteDialog = true
        }
    }

    val isLiked = state.isLiked(currentComic.rel)
    val isFavorited = state.isFavorited(currentComic.rel)
    val customTags = state.customTagsFor(currentComic.rel)
    val unitLabel = if (isSeriesMode) "卷" else "本"

    var scrubTargetPage by remember(currentComic.rel) { mutableStateOf<Int?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        when {
            isLoadingPages -> {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(color = BiliPink)
                    Text(
                        text = "正在打开《${currentComic.title.take(22)}》...",
                        color = TextSecondary,
                        fontSize = 13.sp
                    )
                }
            }

            pagesError != null -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = pagesError ?: "加载失败",
                        color = DangerRed,
                        fontSize = 14.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { reloadNonce++ },
                            colors = ButtonDefaults.buttonColors(containerColor = BiliPink)
                        ) {
                            Text("重试")
                        }
                        if (currentIndex + 1 < queue.size) {
                            OutlinedButton(
                                onClick = { goNextComic() },
                                border = BorderStroke(1.dp, DividerColor)
                            ) {
                                Text("下一$unitLabel", color = TextPrimary)
                            }
                        }
                    }
                }
            }

            pages.isEmpty() -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("该漫画内未找到可显示图片", color = TextSecondary, fontSize = 14.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (!isReadOnly) {
                            Button(
                                onClick = { triggerDelete() },
                                colors = ButtonDefaults.buttonColors(containerColor = DangerRed)
                            ) {
                                Text("删除并下一本")
                            }
                        }
                        OutlinedButton(
                            onClick = { goNextComic() },
                            border = BorderStroke(1.dp, DividerColor)
                        ) {
                            Text("跳过", color = TextPrimary)
                        }
                    }
                }
            }

            else -> {
                key(currentComic.rel, readerMode) {
                    if (readerMode == ReaderMode.VERTICAL) {
                        VerticalStripReader(
                            comic = currentComic,
                            isReadOnly = isReadOnly,
                            isSeriesMode = isSeriesMode,
                            pages = pages,
                            serverUrl = state.serverUrl,
                            pageWidth = pageWidth,
                            initialPage = currentPage,
                            scrubTargetPage = scrubTargetPage,
                            onScrubConsumed = { scrubTargetPage = null },
                            onPageChanged = { currentPage = it },
                            onToggleHud = { hudVisible = !hudVisible },
                            isLiked = isLiked,
                            isFavorited = isFavorited,
                            customTagCount = customTags.size,
                            queuePositionText = "第 ${currentIndex + 1} / ${queue.size} $unitLabel",
                            hasNext = currentIndex + 1 < queue.size,
                            isDeleting = isDeleting,
                            onToggleLike = { state.toggleLike(currentComic.rel) },
                            onToggleFavorite = { state.toggleFavorite(currentComic.rel) },
                            onOpenTags = { showTagSheet = true },
                            onDeleteAndNext = { triggerDelete() },
                            onNextComic = { goNextComic() }
                        )
                    } else {
                        HorizontalPagedReader(
                            comic = currentComic,
                            pages = pages,
                            serverUrl = state.serverUrl,
                            pageWidth = pageWidth,
                            initialPage = currentPage,
                            scrubTargetPage = scrubTargetPage,
                            onScrubConsumed = { scrubTargetPage = null },
                            onPageChanged = { currentPage = it },
                            onToggleHud = { hudVisible = !hudVisible }
                        )
                    }
                }
            }
        }

        if (!hudVisible && pages.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 12.dp, bottom = 14.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = "${currentPage + 1}/${pages.size} · ${currentIndex + 1}/${queue.size}$unitLabel",
                    fontSize = 11.sp,
                    color = TextPrimary.copy(alpha = 0.85f)
                )
            }
        }

        // Top HUD
        AnimatedVisibility(
            visible = hudVisible,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Black.copy(alpha = 0.90f),
                                Color.Black.copy(alpha = 0.65f),
                                Color.Transparent
                            )
                        )
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(
                        onClick = onExit,
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.1f))
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = currentComic.title,
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = buildString {
                                append("${currentIndex + 1}/${queue.size}$unitLabel")
                                if (pages.isNotEmpty()) append(" · P${currentPage + 1}/${pages.size}")
                                append(if (pageWidth == null) " · 原画" else " · 省流")
                                val sub = if (isSeriesMode) currentComic.displaySeries else currentComic.author
                                if (sub.isNotBlank()) append(" · $sub")
                            },
                            color = TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (currentIndex > 0) {
                        IconButton(
                            onClick = { goPrevComic() },
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.1f))
                        ) {
                            Icon(
                                imageVector = Icons.Default.SkipPrevious,
                                contentDescription = "上一$unitLabel",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = BiliPink.copy(alpha = 0.25f),
                        border = BorderStroke(1.dp, BiliPink),
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .clickable {
                                val nextMode = if (readerMode == ReaderMode.VERTICAL) {
                                    ReaderMode.HORIZONTAL
                                } else {
                                    ReaderMode.VERTICAL
                                }
                                readerMode = nextMode
                                state.updateDefaultReaderMode(nextMode)
                                state.showToast("已切换为：${nextMode.label}")
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = if (readerMode == ReaderMode.VERTICAL) {
                                    Icons.Default.SwapVert
                                } else {
                                    Icons.Default.SwapHoriz
                                },
                                contentDescription = "切换阅读模式",
                                tint = BiliPink,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = if (readerMode == ReaderMode.VERTICAL) "竖滑" else "横滑",
                                color = Color.White,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                if (!isReadOnly && state.instantDeleteNoConfirm) {
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = DangerRed.copy(alpha = 0.22f),
                            border = BorderStroke(0.5.dp, DangerRed.copy(alpha = 0.7f)),
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    state.updateInstantDeleteNoConfirm(false)
                                    state.showToast("已关闭「极速免确认删」，删除前将弹窗确认")
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Bolt,
                                    contentDescription = null,
                                    tint = DangerRed,
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    text = "免确认删已开（点此关闭）",
                                    fontSize = 10.5.sp,
                                    color = DangerRed,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }

        // Bottom Floating Triage Bar + Page Scrubber
        AnimatedVisibility(
            visible = hudVisible,
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.78f),
                                Color.Black.copy(alpha = 0.94f)
                            )
                        )
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (pages.size > 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "${currentPage + 1}",
                            color = TextPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Slider(
                            value = currentPage.toFloat().coerceIn(0f, (pages.size - 1).toFloat()),
                            onValueChange = { v ->
                                val target = v.toInt().coerceIn(0, pages.lastIndex)
                                currentPage = target
                                scrubTargetPage = target
                            },
                            valueRange = 0f..(pages.size - 1).toFloat(),
                            colors = SliderDefaults.colors(
                                thumbColor = BiliPink,
                                activeTrackColor = BiliPink,
                                inactiveTrackColor = Color.White.copy(alpha = 0.25f)
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(28.dp)
                        )
                        Text(
                            text = "${pages.size}",
                            color = TextSecondary,
                            fontSize = 11.5.sp
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = CardBg.copy(alpha = 0.96f),
                    border = BorderStroke(1.dp, DividerColor),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TriageBarButton(
                            icon = if (isLiked) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp,
                            label = if (isLiked) "已喜欢" else "喜欢",
                            tint = if (isLiked) BiliPink else TextPrimary,
                            bg = if (isLiked) BiliPink.copy(alpha = 0.18f) else Color.Transparent,
                            modifier = Modifier.weight(1f),
                            onClick = { state.toggleLike(currentComic.rel) }
                        )
                        TriageBarButton(
                            icon = if (isFavorited) Icons.Filled.Star else Icons.Outlined.StarBorder,
                            label = if (isFavorited) "已收藏" else "收藏",
                            tint = if (isFavorited) FavGold else TextPrimary,
                            bg = if (isFavorited) FavGold.copy(alpha = 0.18f) else Color.Transparent,
                            modifier = Modifier.weight(1f),
                            onClick = { state.toggleFavorite(currentComic.rel) }
                        )
                        TriageBarButton(
                            icon = Icons.Default.LocalOffer,
                            label = if (customTags.isNotEmpty()) "标签(${customTags.size})" else "标签",
                            tint = if (customTags.isNotEmpty()) TagCyan else TextPrimary,
                            bg = if (customTags.isNotEmpty()) TagCyan.copy(alpha = 0.15f) else Color.Transparent,
                            modifier = Modifier.weight(1f),
                            onClick = { showTagSheet = true }
                        )
                        if (!isReadOnly) {
                            TriageBarButton(
                                icon = Icons.Default.DeleteForever,
                                label = if (isDeleting) "删除中" else "删并下一本",
                                tint = Color.White,
                                bg = DangerRed.copy(alpha = 0.88f),
                                enabled = !isDeleting,
                                modifier = Modifier.weight(1.25f),
                                onClick = { triggerDelete() }
                            )
                        }
                        TriageBarButton(
                            icon = Icons.Default.SkipNext,
                            label = "下一$unitLabel",
                            tint = if (currentIndex + 1 < queue.size) BiliPink else TextMuted,
                            bg = if (currentIndex + 1 < queue.size) BiliPink.copy(alpha = 0.15f) else Color.Transparent,
                            modifier = Modifier.weight(1f),
                            onClick = { goNextComic() }
                        )
                    }
                }
            }
        }
    }

    if (showTagSheet) {
        ComicTagPickerSheet(
            comic = currentComic,
            state = state,
            onDismiss = { showTagSheet = false }
        )
    }

    if (showDeleteDialog && !isReadOnly) {
        DeleteConfirmDialog(
            comic = currentComic,
            isReaderMode = true,
            instantDeleteEnabled = state.instantDeleteNoConfirm,
            onToggleInstantDelete = { state.updateInstantDeleteNoConfirm(it) },
            onConfirm = {
                showDeleteDialog = false
                performDeleteAndNext()
            },
            onDismiss = { showDeleteDialog = false }
        )
    }
}

@Composable
private fun TriageBarButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    bg: Color,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .padding(horizontal = 2.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 7.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(19.dp)
        )
        Text(
            text = label,
            fontSize = 10.sp,
            color = tint,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun VerticalStripReader(
    comic: ComicItem,
    isReadOnly: Boolean,
    isSeriesMode: Boolean,
    pages: List<ComicPage>,
    serverUrl: String,
    pageWidth: Int?,
    initialPage: Int,
    scrubTargetPage: Int?,
    onScrubConsumed: () -> Unit,
    onPageChanged: (Int) -> Unit,
    onToggleHud: () -> Unit,
    isLiked: Boolean,
    isFavorited: Boolean,
    customTagCount: Int,
    queuePositionText: String,
    hasNext: Boolean,
    isDeleting: Boolean,
    onToggleLike: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenTags: () -> Unit,
    onDeleteAndNext: () -> Unit,
    onNextComic: () -> Unit
) {
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = initialPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
    )

    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex }
            .collect { idx ->
                val clamped = idx.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
                onPageChanged(clamped)
            }
    }

    LaunchedEffect(scrubTargetPage) {
        if (scrubTargetPage != null) {
            listState.scrollToItem(scrubTargetPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0)))
            onScrubConsumed()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { containerSize = it }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onToggleHud() },
                    onDoubleTap = { tapOffset ->
                        if (zoomScale > 1.05f) {
                            zoomScale = 1f
                            panOffset = Offset.Zero
                        } else {
                            zoomScale = 2.2f
                            val cx = containerSize.width / 2f
                            val maxX = (containerSize.width * (zoomScale - 1f)) / 2f
                            val dx = ((cx - tapOffset.x) * (zoomScale - 1f)).coerceIn(-maxX, maxX)
                            panOffset = Offset(dx, 0f)
                        }
                    }
                )
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }
                        if (pressedCount >= 2) {
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            val newScale = (zoomScale * zoomChange).coerceIn(1f, 3.5f)
                            val maxX = (containerSize.width * (newScale - 1f)) / 2f
                            val maxY = (containerSize.height * (newScale - 1f)) / 2f
                            zoomScale = newScale
                            panOffset = if (newScale <= 1.02f) {
                                Offset.Zero
                            } else {
                                Offset(
                                    (panOffset.x + panChange.x).coerceIn(-maxX, maxX),
                                    (panOffset.y + panChange.y).coerceIn(-maxY, maxY)
                                )
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        } else if (pressedCount == 1 && zoomScale > 1.02f) {
                            val panChange = event.calculatePan()
                            if (abs(panChange.x) > abs(panChange.y) * 0.7f) {
                                val maxX = (containerSize.width * (zoomScale - 1f)) / 2f
                                panOffset = Offset(
                                    (panOffset.x + panChange.x).coerceIn(-maxX, maxX),
                                    panOffset.y
                                )
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .graphicsLayer {
                scaleX = zoomScale
                scaleY = zoomScale
                translationX = panOffset.x
                translationY = panOffset.y
            }
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            itemsIndexed(
                items = pages,
                key = { _, page -> "${comic.rel}_${page.index}" },
                contentType = { _, _ -> "comic_page" }
            ) { idx, page ->
                val url = remember(serverUrl, comic.rel, page.index, page.url, pageWidth) {
                    page.resolvedUrl(serverUrl, comic.rel, width = pageWidth)
                }
                VerticalComicPageItem(
                    pageUrl = url,
                    pageNumber = idx + 1,
                    totalPages = pages.size
                )
            }

            item(key = "__end_triage_card__") {
                EndOfComicTriageCard(
                    title = comic.title,
                    isReadOnly = isReadOnly,
                    isSeriesMode = isSeriesMode,
                    queuePositionText = queuePositionText,
                    isLiked = isLiked,
                    isFavorited = isFavorited,
                    customTagCount = customTagCount,
                    hasNext = hasNext,
                    isDeleting = isDeleting,
                    onToggleLike = onToggleLike,
                    onToggleFavorite = onToggleFavorite,
                    onOpenTags = onOpenTags,
                    onDeleteAndNext = onDeleteAndNext,
                    onNextComic = onNextComic
                )
            }
        }
    }
}

@Composable
private fun VerticalComicPageItem(
    pageUrl: String,
    pageNumber: Int,
    totalPages: Int
) {
    val context = LocalContext.current
    var retryNonce by remember(pageUrl) { mutableIntStateOf(0) }

    val request = remember(pageUrl, retryNonce) {
        ImageRequest.Builder(context)
            .data(pageUrl)
            .size(Size.ORIGINAL)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .crossfade(false)
            .setParameter("retry", retryNonce, memoryCacheKey = null)
            .build()
    }
    val painter = rememberAsyncImagePainter(model = request)
    val painterState = painter.state

    when (painterState) {
        is AsyncImagePainter.State.Success -> {
            val intrinsic = painter.intrinsicSize
            val ratio = if (intrinsic.width > 0f && intrinsic.height > 0f) {
                (intrinsic.width / intrinsic.height).coerceIn(0.2f, 3.5f)
            } else {
                0.71f
            }
            Image(
                painter = painter,
                contentDescription = "第 $pageNumber 页",
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(ratio)
            )
        }

        is AsyncImagePainter.State.Error -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .background(Color(0xFF10111A))
                    .clickable { retryNonce++ },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "重试",
                        tint = BiliPink,
                        modifier = Modifier.size(28.dp)
                    )
                    Text(
                        text = "第 $pageNumber / $totalPages 页加载失败 · 点击重试",
                        color = TextSecondary,
                        fontSize = 12.5.sp
                    )
                }
            }
        }

        else -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(440.dp)
                    .background(Color(0xFF0E0F16)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(
                        color = BiliPink.copy(alpha = 0.7f),
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(24.dp)
                    )
                    Text(
                        text = "P$pageNumber / $totalPages",
                        color = TextMuted,
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun EndOfComicTriageCard(
    title: String,
    isReadOnly: Boolean,
    isSeriesMode: Boolean,
    queuePositionText: String,
    isLiked: Boolean,
    isFavorited: Boolean,
    customTagCount: Int,
    hasNext: Boolean,
    isDeleting: Boolean,
    onToggleLike: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenTags: () -> Unit,
    onDeleteAndNext: () -> Unit,
    onNextComic: () -> Unit
) {
    val unitLabel = if (isSeriesMode) "卷" else "本"
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(DarkBg)
            .padding(horizontal = 16.dp, vertical = 28.dp)
            .padding(bottom = 84.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "— 已滑至末页 · $queuePositionText —",
            color = TextMuted,
            fontSize = 12.sp
        )
        Text(
            text = title,
            color = TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onToggleLike,
                border = BorderStroke(1.dp, if (isLiked) BiliPink else DividerColor),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (isLiked) BiliPink.copy(alpha = 0.16f) else CardBg
                ),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
            ) {
                Icon(
                    imageVector = if (isLiked) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp,
                    contentDescription = null,
                    tint = if (isLiked) BiliPink else TextPrimary,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(3.dp))
                Text(
                    text = if (isLiked) "已喜欢" else "喜欢",
                    color = if (isLiked) BiliPink else TextPrimary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OutlinedButton(
                onClick = onToggleFavorite,
                border = BorderStroke(1.dp, if (isFavorited) FavGold else DividerColor),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (isFavorited) FavGold.copy(alpha = 0.16f) else CardBg
                ),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
            ) {
                Icon(
                    imageVector = if (isFavorited) Icons.Filled.Star else Icons.Outlined.StarBorder,
                    contentDescription = null,
                    tint = if (isFavorited) FavGold else TextPrimary,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(3.dp))
                Text(
                    text = if (isFavorited) "已收藏" else "收藏",
                    color = if (isFavorited) FavGold else TextPrimary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OutlinedButton(
                onClick = onOpenTags,
                border = BorderStroke(1.dp, if (customTagCount > 0) TagCyan else DividerColor),
                colors = ButtonDefaults.outlinedButtonColors(containerColor = CardBg),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.LocalOffer,
                    contentDescription = null,
                    tint = TagCyan,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(3.dp))
                Text(
                    text = if (customTagCount > 0) "标签($customTagCount)" else "贴标签",
                    color = TextPrimary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (!isReadOnly) {
                Button(
                    onClick = onDeleteAndNext,
                    enabled = !isDeleting,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = DangerRed,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 46.dp)
                ) {
                    Icon(Icons.Default.DeleteForever, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (isDeleting) "删除中..." else "删并下一本",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.5.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Button(
                onClick = onNextComic,
                enabled = hasNext,
                colors = ButtonDefaults.buttonColors(
                    containerColor = BiliPink,
                    contentColor = Color.White,
                    disabledContainerColor = ElevatedBg,
                    disabledContentColor = TextMuted
                ),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 46.dp)
            ) {
                Icon(Icons.Default.SkipNext, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    text = if (hasNext) {
                        if (isReadOnly) "继续阅读下一$unitLabel" else "保留并下一$unitLabel"
                    } else {
                        "已是最后一$unitLabel"
                    },
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.5.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun HorizontalPagedReader(
    comic: ComicItem,
    pages: List<ComicPage>,
    serverUrl: String,
    pageWidth: Int?,
    initialPage: Int,
    scrubTargetPage: Int?,
    onScrubConsumed: () -> Unit,
    onPageChanged: (Int) -> Unit,
    onToggleHud: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(
        initialPage = initialPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0)),
        pageCount = { pages.size }
    )
    var currentPageZoom by remember { mutableFloatStateOf(1f) }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }
            .collect { p ->
                currentPageZoom = 1f
                onPageChanged(p)
            }
    }

    LaunchedEffect(scrubTargetPage) {
        if (scrubTargetPage != null) {
            pagerState.scrollToPage(scrubTargetPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0)))
            onScrubConsumed()
        }
    }

    HorizontalPager(
        state = pagerState,
        beyondViewportPageCount = 2,
        userScrollEnabled = currentPageZoom <= 1.02f,
        modifier = Modifier.fillMaxSize()
    ) { pageIdx ->
        val page = pages[pageIdx]
        val url = remember(serverUrl, comic.rel, page.index, page.url, pageWidth) {
            page.resolvedUrl(serverUrl, comic.rel, width = pageWidth)
        }
        ZoomableSinglePage(
            pageUrl = url,
            pageNumber = pageIdx + 1,
            totalPages = pages.size,
            onZoomChanged = { z ->
                if (pagerState.currentPage == pageIdx) {
                    currentPageZoom = z
                }
            },
            onTapLeft = {
                if (pageIdx > 0) {
                    scope.launch { pagerState.animateScrollToPage(pageIdx - 1) }
                }
            },
            onTapRight = {
                if (pageIdx + 1 < pages.size) {
                    scope.launch { pagerState.animateScrollToPage(pageIdx + 1) }
                }
            },
            onTapCenter = onToggleHud
        )
    }
}

@Composable
private fun ZoomableSinglePage(
    pageUrl: String,
    pageNumber: Int,
    totalPages: Int,
    onZoomChanged: (Float) -> Unit,
    onTapLeft: () -> Unit,
    onTapRight: () -> Unit,
    onTapCenter: () -> Unit
) {
    val context = LocalContext.current
    var retryNonce by remember(pageUrl) { mutableIntStateOf(0) }
    var scale by remember(pageUrl) { mutableFloatStateOf(1f) }
    var offset by remember(pageUrl) { mutableStateOf(Offset.Zero) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(scale) { onZoomChanged(scale) }

    val request = remember(pageUrl, retryNonce) {
        ImageRequest.Builder(context)
            .data(pageUrl)
            .size(Size.ORIGINAL)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .crossfade(false)
            .setParameter("retry", retryNonce, memoryCacheKey = null)
            .build()
    }
    val painter = rememberAsyncImagePainter(model = request)
    val painterState = painter.state

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { boxSize = it }
            .pointerInput(pageUrl) {
                detectTapGestures(
                    onTap = { pos ->
                        if (scale > 1.05f) {
                            onTapCenter()
                        } else {
                            val w = boxSize.width.coerceAtLeast(1).toFloat()
                            when {
                                pos.x < w * 0.24f -> onTapLeft()
                                pos.x > w * 0.76f -> onTapRight()
                                else -> onTapCenter()
                            }
                        }
                    },
                    onDoubleTap = { tapOffset ->
                        if (scale > 1.05f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.4f
                            val cx = boxSize.width / 2f
                            val cy = boxSize.height / 2f
                            val maxX = (boxSize.width * (scale - 1f)) / 2f
                            val maxY = (boxSize.height * (scale - 1f)) / 2f
                            offset = Offset(
                                ((cx - tapOffset.x) * (scale - 1f)).coerceIn(-maxX, maxX),
                                ((cy - tapOffset.y) * (scale - 1f)).coerceIn(-maxY, maxY)
                            )
                        }
                    }
                )
            }
            .pointerInput(pageUrl) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }
                        val centroidSize = event.calculateCentroidSize(useCurrent = false)
                        if (pressedCount >= 2 && centroidSize >= 0f) {
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            val nextScale = (scale * zoomChange).coerceIn(1f, 3.8f)
                            val maxX = (boxSize.width * (nextScale - 1f)) / 2f
                            val maxY = (boxSize.height * (nextScale - 1f)) / 2f
                            scale = nextScale
                            offset = if (nextScale <= 1.02f) {
                                Offset.Zero
                            } else {
                                Offset(
                                    (offset.x + panChange.x).coerceIn(-maxX, maxX),
                                    (offset.y + panChange.y).coerceIn(-maxY, maxY)
                                )
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        } else if (pressedCount == 1 && scale > 1.02f) {
                            val panChange = event.calculatePan()
                            val maxX = (boxSize.width * (scale - 1f)) / 2f
                            val maxY = (boxSize.height * (scale - 1f)) / 2f
                            offset = Offset(
                                (offset.x + panChange.x).coerceIn(-maxX, maxX),
                                (offset.y + panChange.y).coerceIn(-maxY, maxY)
                            )
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center
    ) {
        when (painterState) {
            is AsyncImagePainter.State.Success -> {
                Image(
                    painter = painter,
                    contentDescription = "第 $pageNumber 页",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        }
                )
            }

            is AsyncImagePainter.State.Error -> {
                Column(
                    modifier = Modifier.clickable { retryNonce++ },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "重试",
                        tint = BiliPink,
                        modifier = Modifier.size(32.dp)
                    )
                    Text(
                        text = "第 $pageNumber / $totalPages 页加载失败 · 点击重试",
                        color = TextSecondary,
                        fontSize = 13.sp
                    )
                }
            }

            else -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(color = BiliPink)
                    Text(
                        text = "P$pageNumber / $totalPages",
                        color = TextMuted,
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
}
