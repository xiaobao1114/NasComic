package com.nascomic.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LocalOffer
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.annotation.ExperimentalCoilApi
import coil.compose.AsyncImage
import coil.imageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

@Composable
fun HistorySettingsScreen(
    state: ComicAppState,
    activeSubTab: Int, // 0 = 阅读历史, 1 = 服务器与设置
    onSelectSubTab: (Int) -> Unit,
    onOpenComicFromHistory: (ComicItem) -> Unit
) {
    LaunchedEffect(Unit) {
        state.refreshStateOnly()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBg)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SubTabPill(
                icon = Icons.Default.History,
                label = "阅读历史 (${state.history.size})",
                selected = activeSubTab == 0,
                modifier = Modifier.weight(1f),
                onClick = { onSelectSubTab(0) }
            )
            SubTabPill(
                icon = Icons.Default.Settings,
                label = "服务器与设置",
                selected = activeSubTab == 1,
                modifier = Modifier.weight(1f),
                onClick = { onSelectSubTab(1) }
            )
        }

        if (activeSubTab == 0) {
            ReadHistoryPanel(
                state = state,
                onOpenComicFromHistory = onOpenComicFromHistory
            )
        } else {
            SettingsPanel(state = state)
        }
    }
}

@Composable
private fun SubTabPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) BiliPink.copy(alpha = 0.20f) else CardBg,
        border = BorderStroke(1.dp, if (selected) BiliPink else DividerColor),
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (selected) BiliPink else TextSecondary,
                modifier = Modifier.size(17.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                fontSize = 13.5.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) BiliPink else TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ReadHistoryPanel(
    state: ComicAppState,
    onOpenComicFromHistory: (ComicItem) -> Unit
) {
    var filter by remember { mutableStateOf(HistoryFilter.ALL) }
    var showClearDeletedDialog by remember { mutableStateOf(false) }

    val activeCount = remember(state.history) { state.history.count { !it.isDeleted } }
    val deletedCount = remember(state.history) { state.history.count { it.isDeleted } }

    val filteredHistory = remember(state.history, filter) {
        when (filter) {
            HistoryFilter.ALL -> state.history
            HistoryFilter.ACTIVE -> state.history.filter { !it.isDeleted }
            HistoryFilter.DELETED -> state.history.filter { it.isDeleted }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                HistoryFilter.entries.forEach { f ->
                    val cnt = when (f) {
                        HistoryFilter.ALL -> state.history.size
                        HistoryFilter.ACTIVE -> activeCount
                        HistoryFilter.DELETED -> deletedCount
                    }
                    val selected = filter == f
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) BiliPink.copy(alpha = 0.2f) else CardBg,
                        border = BorderStroke(1.dp, if (selected) BiliPink else DividerColor),
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { filter = f }
                    ) {
                        Text(
                            text = "${f.label} $cnt",
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            color = if (selected) BiliPink else TextSecondary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            if (deletedCount > 0) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = DangerRed.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, DangerRed.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { showClearDeletedDialog = true }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteSweep,
                            contentDescription = "清空已删除",
                            tint = DangerRed,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "清空已删",
                            fontSize = 11.5.sp,
                            color = DangerRed,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        if (filteredHistory.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.History,
                        contentDescription = null,
                        tint = TextMuted,
                        modifier = Modifier.size(44.dp)
                    )
                    Text(
                        text = when (filter) {
                            HistoryFilter.ALL -> "还没有阅读历史，去书库页看几本吧"
                            HistoryFilter.ACTIVE -> "暂无在库的阅读记录"
                            HistoryFilter.DELETED -> "暂无已删除的漫画记录"
                        },
                        color = TextSecondary,
                        fontSize = 13.5.sp
                    )
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(
                    items = filteredHistory,
                    key = { it.rel }
                ) { item ->
                    val liked = item.rel in state.likes || item.isLiked
                    val favorited = item.rel in state.favorites || item.isFavorited
                    val libLabel = state.libraryLabel(item.source)
                    HistoryCard(
                        item = item,
                        sourceLabel = libLabel,
                        serverUrl = state.serverUrl,
                        isLiked = liked,
                        isFavorited = favorited,
                        onClick = {
                            if (item.isDeleted) {
                                state.showToast("该漫画原文件已删除，仅保留历史记录与封面")
                            } else {
                                val existing = state.comics.firstOrNull { it.rel == item.rel }
                                val target = existing?.copy(lastPage = item.lastPage) ?: ComicItem(
                                    rel = item.rel,
                                    id = item.id,
                                    source = item.source,
                                    sourceName = libLabel,
                                    readonly = state.libraryFor(item.source)?.readonly ?: false,
                                    title = item.title,
                                    author = item.author,
                                    tags = item.tags,
                                    customTags = state.customTagsFor(item.rel),
                                    pages = item.pages,
                                    sizeMb = item.sizeMb,
                                    mtime = item.lastReadAt,
                                    date = "",
                                    thumbKey = item.thumbKey,
                                    isLiked = liked,
                                    isFavorited = favorited,
                                    lastPage = item.lastPage
                                )
                                onOpenComicFromHistory(target)
                            }
                        },
                        onDeleteRecord = { state.deleteHistoryItem(item.rel) }
                    )
                }
            }
        }
    }

    if (showClearDeletedDialog) {
        AlertDialog(
            onDismissRequest = { showClearDeletedDialog = false },
            containerColor = CardBg,
            titleContentColor = TextPrimary,
            textContentColor = TextSecondary,
            title = { Text("清空已删除历史记录？", fontWeight = FontWeight.Bold) },
            text = { Text("将移除 $deletedCount 条已删除漫画的历史记录，不影响仍在库中的漫画。") },
            confirmButton = {
                Button(
                    onClick = {
                        showClearDeletedDialog = false
                        state.clearDeletedHistory()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed)
                ) {
                    Text("确认清空", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDeletedDialog = false }) {
                    Text("取消", color = TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun HistoryCard(
    item: ReadHistoryItem,
    sourceLabel: String,
    serverUrl: String,
    isLiked: Boolean,
    isFavorited: Boolean,
    onClick: () -> Unit,
    onDeleteRecord: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = CardBg,
        border = BorderStroke(
            0.7.dp,
            if (item.isDeleted) DangerRed.copy(alpha = 0.35f) else DividerColor
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Box(
                modifier = Modifier
                    .width(68.dp)
                    .height(94.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(ElevatedBg)
            ) {
                AsyncImage(
                    model = item.coverUrl(serverUrl),
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .alpha(if (item.isDeleted) 0.55f else 1f)
                )
                if (item.isDeleted) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .clip(RoundedCornerShape(6.dp))
                            .background(DangerRed.copy(alpha = 0.88f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text("已删除", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = "${item.pages}P",
                        color = TextPrimary,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = item.title,
                        color = if (item.isDeleted) TextSecondary else TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "删除记录",
                        tint = TextMuted,
                        modifier = Modifier
                            .padding(start = 6.dp)
                            .size(18.dp)
                            .clickable(onClick = onDeleteRecord)
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(ElevatedBg)
                            .padding(horizontal = 5.dp, vertical = 1.5.dp)
                    ) {
                        Text(
                            text = sourceLabel.take(6),
                            fontSize = 10.sp,
                            color = TextSecondary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    if (item.author.isNotBlank()) {
                        Text(
                            text = item.author,
                            fontSize = 11.5.sp,
                            color = TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                    if (isLiked) {
                        Icon(
                            imageVector = Icons.Filled.ThumbUp,
                            contentDescription = "已喜欢",
                            tint = BiliPink,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                    if (isFavorited) {
                        Icon(
                            imageVector = Icons.Filled.Star,
                            contentDescription = "已收藏",
                            tint = FavGold,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }

                if (item.tags.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        item.tags.take(3).forEach { t ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(ElevatedBg)
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text(text = t, fontSize = 10.sp, color = TextSecondary, maxLines = 1)
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "读至 P${(item.lastPage + 1).coerceAtLeast(1)} / ${item.pages.coerceAtLeast(1)}",
                        fontSize = 11.5.sp,
                        color = if (item.isDeleted) TextMuted else SuccessGreen,
                        fontWeight = FontWeight.Medium
                    )

                    if (item.isDeleted) {
                        val dateSuffix = item.deletedDateLabel.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(DangerRed.copy(alpha = 0.16f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "已删除$dateSuffix",
                                fontSize = 10.5.sp,
                                color = DangerRed,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    } else if (item.lastReadLabel.isNotBlank()) {
                        Text(
                            text = item.lastReadLabel,
                            fontSize = 11.sp,
                            color = TextMuted
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalCoilApi::class)
@Composable
private fun SettingsPanel(state: ComicAppState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var lanInput by remember(state.lanUrl) { mutableStateOf(state.lanUrl) }
    var remoteInput by remember(state.remoteUrl) { mutableStateOf(state.remoteUrl) }
    var tokenInput by remember(state.remoteToken) { mutableStateOf(state.remoteToken) }
    var tokenVisible by remember { mutableStateOf(false) }
    var selectedMode by remember(state.serverMode) { mutableStateOf(state.serverMode) }

    var isTesting by remember { mutableStateOf(false) }
    var dualPing by remember { mutableStateOf<DualPingResult?>(null) }

    var newTagInput by remember { mutableStateOf("") }
    var pendingDeleteTag by remember { mutableStateOf<String?>(null) }
    var cacheSizeMb by remember { mutableStateOf<Double?>(null) }

    LaunchedEffect(Unit) {
        cacheSizeMb = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "coil_comic_cache")
            if (!dir.exists()) 0.0
            else dir.walkTopDown().filter { it.isFile }.sumOf { it.length() } / (1024.0 * 1024.0)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Dual-Path Server & Remote Config
        SettingsSectionCard(
            icon = Icons.Default.Dns,
            title = "服务器连接与远程访问",
            iconTint = BiliPink
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (state.activeIsRemote) TagCyan.copy(alpha = 0.14f) else SuccessGreen.copy(alpha = 0.14f),
                border = BorderStroke(
                    1.dp,
                    if (state.activeIsRemote) TagCyan.copy(alpha = 0.45f) else SuccessGreen.copy(alpha = 0.45f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when {
                                state.isProbingNetwork -> "⏳ 正在探测线路..."
                                state.activeIsRemote -> "🌐 当前：远程地址${if (state.comics.isNotEmpty()) " · ${state.comics.size}本" else ""}"
                                else -> "🟢 当前：内网直连${if (state.comics.isNotEmpty()) " · ${state.comics.size}本" else ""}"
                            },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (state.activeIsRemote) TagCyan else SuccessGreen,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = state.serverUrl,
                            fontSize = 11.sp,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    TextButton(
                        onClick = { state.resolveActiveServer(reloadAfter = true, notifyIfSwitched = true) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "重测",
                            color = BiliPink,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            Text("线路切换模式", fontSize = 12.5.sp, color = TextSecondary)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ServerMode.entries.forEach { mode ->
                    val selected = selectedMode == mode
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) BiliPink.copy(alpha = 0.2f) else ElevatedBg,
                        border = BorderStroke(1.dp, if (selected) BiliPink else DividerColor),
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                selectedMode = mode
                                state.updateServerMode(mode)
                            }
                    ) {
                        Text(
                            text = mode.label,
                            fontSize = 12.5.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) BiliPink else TextPrimary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .padding(horizontal = 6.dp, vertical = 8.dp)
                                .wrapContentWidth(Alignment.CenterHorizontally)
                        )
                    }
                }
            }

            OutlinedTextField(
                value = lanInput,
                onValueChange = { lanInput = it },
                label = { Text("内网地址 (Wi-Fi 优先)", color = TextSecondary) },
                placeholder = { Text(ComicAppState.DEFAULT_LAN_URL, color = TextMuted) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = BiliPink,
                    unfocusedBorderColor = DividerColor,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    cursorColor = BiliPink
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = remoteInput,
                onValueChange = { remoteInput = it },
                label = { Text("远程 HTTPS 地址 (可选，外出自动切换)", color = TextSecondary) },
                placeholder = { Text("https://comic.example.com", color = TextMuted) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = TagCyan,
                    unfocusedBorderColor = DividerColor,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    cursorColor = TagCyan
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = tokenInput,
                onValueChange = { tokenInput = it },
                label = { Text("API Token (可选，需与服务端 api_token 一致)", color = TextSecondary) },
                placeholder = { Text("留空表示无需认证", color = TextMuted) },
                singleLine = true,
                visualTransformation = if (tokenVisible) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { tokenVisible = !tokenVisible }) {
                        Icon(
                            imageVector = if (tokenVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = "显示/隐藏令牌",
                            tint = TextSecondary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = TagCyan,
                    unfocusedBorderColor = DividerColor,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    cursorColor = TagCyan
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        val lan = state.normalizeServerUrl(lanInput, ComicAppState.DEFAULT_LAN_URL)
                        val remote = state.normalizeOptionalUrl(remoteInput)
                        val tok = tokenInput.trim()
                        isTesting = true
                        dualPing = null
                        scope.launch {
                            val lanJob = async { ComicApi.pingServer(lan, token = tok.ifEmpty { null }) }
                            val remJob = if (remote.isNotBlank()) {
                                async { ComicApi.pingServer(remote, token = tok.ifEmpty { null }) }
                            } else null
                            dualPing = DualPingResult(lan = lanJob.await(), remote = remJob?.await())
                            isTesting = false
                        }
                    },
                    enabled = !isTesting,
                    border = BorderStroke(1.dp, DividerColor),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 42.dp)
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(
                            color = BiliPink,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp)
                        )
                    } else {
                        Text(
                            text = "连接测速",
                            color = TextPrimary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Button(
                    onClick = {
                        state.updateServerConfig(
                            newLanUrl = lanInput,
                            newRemoteUrl = remoteInput,
                            newRemoteToken = tokenInput,
                            newMode = selectedMode
                        )
                        state.showToast("已保存服务器配置并重连")
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BiliPink,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 42.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "保存并重连",
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            dualPing?.let { res ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(ElevatedBg)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "🟢 内网：${res.lan.message}",
                        fontSize = 12.sp,
                        color = if (res.lan.ok) SuccessGreen else DangerRed
                    )
                    if (res.remote != null) {
                        Text(
                            text = "🌐 远程：${res.remote.message}",
                            fontSize = 12.sp,
                            color = if (res.remote.ok) TagCyan else DangerRed
                        )
                    } else {
                        Text(
                            text = "🌐 远程：未配置远程地址（仅内网模式）",
                            fontSize = 12.sp,
                            color = TextMuted
                        )
                    }
                }
            }
        }

        // 2. Reader & Triage Preferences
        SettingsSectionCard(
            icon = Icons.Default.Bolt,
            title = "画质与阅读偏好",
            iconTint = FavGold
        ) {
            Text("默认阅读模式", fontSize = 13.sp, color = TextSecondary)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ReaderMode.entries.forEach { mode ->
                    val selected = state.defaultReaderMode == mode
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) BiliPink.copy(alpha = 0.2f) else ElevatedBg,
                        border = BorderStroke(1.dp, if (selected) BiliPink else DividerColor),
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { state.updateDefaultReaderMode(mode) }
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 10.dp, horizontal = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = mode.label,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) BiliPink else TextPrimary
                            )
                            Text(
                                text = if (mode == ReaderMode.VERTICAL) "无缝竖滑，极速扫图" else "左右翻页，精读单页",
                                fontSize = 10.5.sp,
                                color = TextMuted
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = DividerColor)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { state.updateRemoteDataSaver(!state.remoteDataSaver) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "远程省流量压缩 (1600px)",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TextPrimary
                    )
                    Text(
                        text = "关闭时始终加载原图 ARGB_8888 无损画质；开启后仅在远程访问下压缩至 1600px 宽",
                        fontSize = 11.5.sp,
                        color = TextMuted,
                        lineHeight = 16.sp
                    )
                }
                Switch(
                    checked = state.remoteDataSaver,
                    onCheckedChange = { state.updateRemoteDataSaver(it) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = TagCyan,
                        uncheckedThumbColor = TextSecondary,
                        uncheckedTrackColor = ElevatedBg
                    )
                )
            }

            HorizontalDivider(color = DividerColor)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { state.updateInstantDeleteNoConfirm(!state.instantDeleteNoConfirm) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "极速免确认删",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TextPrimary
                    )
                    Text(
                        text = "开启后点击 🗑 直接删除服务器文件并立即跳下一本（只读书库受保护不受影响）",
                        fontSize = 11.5.sp,
                        color = TextMuted,
                        lineHeight = 16.sp
                    )
                }
                Switch(
                    checked = state.instantDeleteNoConfirm,
                    onCheckedChange = { state.updateInstantDeleteNoConfirm(it) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = DangerRed,
                        uncheckedThumbColor = TextSecondary,
                        uncheckedTrackColor = ElevatedBg
                    )
                )
            }

            HorizontalDivider(color = DividerColor)

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("首页封面列数", fontSize = 13.5.sp, color = TextPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(2 to "2列大图", 3 to "3列紧凑").forEach { (cols, label) ->
                        val selected = state.gridColumns == cols
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) BiliPink.copy(alpha = 0.2f) else ElevatedBg,
                            border = BorderStroke(1.dp, if (selected) BiliPink else DividerColor),
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { state.updateGridColumns(cols) }
                        ) {
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                color = if (selected) BiliPink else TextSecondary,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }
        }

        // 3. Custom Tag Management
        SettingsSectionCard(
            icon = Icons.Default.LocalOffer,
            title = "自定义标签库",
            iconTint = TagCyan
        ) {
            if (state.allCustomTags.isEmpty()) {
                Text("暂无自定义标签", fontSize = 12.5.sp, color = TextMuted)
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    state.allCustomTags.forEach { tag ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = TagCyan.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, TagCyan.copy(alpha = 0.4f))
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "#$tag",
                                    fontSize = 12.5.sp,
                                    color = TagCyan,
                                    fontWeight = FontWeight.Medium
                                )
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "删除标签",
                                    tint = TagCyan.copy(alpha = 0.75f),
                                    modifier = Modifier
                                        .size(15.dp)
                                        .clickable { pendingDeleteTag = tag }
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = newTagInput,
                    onValueChange = { newTagInput = it },
                    placeholder = { Text("新增标签（如：神作、必留）", fontSize = 13.sp, color = TextMuted) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        val t = newTagInput.trim()
                        if (t.isNotEmpty()) {
                            state.addCustomTag(t)
                            newTagInput = ""
                        }
                    }),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = TagCyan,
                        unfocusedBorderColor = DividerColor,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        cursorColor = TagCyan
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        val t = newTagInput.trim()
                        if (t.isNotEmpty()) {
                            state.addCustomTag(t)
                            newTagInput = ""
                        }
                    },
                    enabled = newTagInput.trim().isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = TagCyan, contentColor = DarkBg),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("添加", fontWeight = FontWeight.Bold)
                }
            }
        }

        // 4. App Update Section
        SettingsSectionCard(
            icon = Icons.Default.SystemUpdate,
            title = "应用更新",
            iconTint = BiliPink
        ) {
            val latest = state.latestUpdateInfo
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "当前版本：v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TextPrimary
                    )
                    if (state.hasAvailableUpdate && latest != null) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = BiliPink.copy(alpha = 0.18f),
                            border = BorderStroke(0.8.dp, BiliPink.copy(alpha = 0.6f))
                        ) {
                            Text(
                                text = "发现新版本 v${latest.versionName} · ${latest.formattedSize}",
                                fontSize = 11.5.sp,
                                color = BiliPink,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    } else {
                        Text(
                            text = if (latest != null) "已是最新版本" else "支持从自托管服务端检测与校验 OTA 更新",
                            fontSize = 11.5.sp,
                            color = if (latest != null) SuccessGreen else TextMuted
                        )
                    }
                }

                Button(
                    onClick = {
                        if (state.hasAvailableUpdate) {
                            state.openUpdateDialogIfAvailable()
                        } else {
                            state.checkForAppUpdate(manual = true)
                        }
                    },
                    enabled = !state.isCheckingUpdate,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (state.hasAvailableUpdate) BiliPink else ElevatedBg,
                        contentColor = if (state.hasAvailableUpdate) Color.White else TextPrimary
                    ),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier.heightIn(min = 42.dp)
                ) {
                    if (state.isCheckingUpdate) {
                        CircularProgressIndicator(
                            color = BiliPink,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(15.dp)
                        )
                    } else {
                        Text(
                            text = if (state.hasAvailableUpdate) "立即更新" else "检查更新",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // 5. Image Cache & About
        SettingsSectionCard(
            icon = Icons.Default.CleaningServices,
            title = "缓存与关于",
            iconTint = SuccessGreen
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text("本地图片磁盘缓存（上限 400MB）", fontSize = 13.sp, color = TextPrimary)
                    Text(
                        text = cacheSizeMb?.let { String.format(Locale.US, "当前占用 %.1f MB", it) } ?: "计算中...",
                        fontSize = 11.5.sp,
                        color = TextMuted
                    )
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                context.imageLoader.memoryCache?.clear()
                                context.imageLoader.diskCache?.clear()
                            }
                            cacheSizeMb = 0.0
                            state.showToast("已清理本地图片缓存")
                        }
                    },
                    border = BorderStroke(1.dp, DividerColor),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.heightIn(min = 40.dp)
                ) {
                    Text(
                        text = "清理缓存",
                        color = TextPrimary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            HorizontalDivider(color = DividerColor)

            Text(
                text = "NasComic v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE}) · ${BuildConfig.APPLICATION_ID}",
                fontSize = 12.sp,
                color = TextMuted
            )
        }

        Spacer(Modifier.height(16.dp))
    }

    pendingDeleteTag?.let { tagToDelete ->
        AlertDialog(
            onDismissRequest = { pendingDeleteTag = null },
            containerColor = CardBg,
            titleContentColor = TextPrimary,
            textContentColor = TextSecondary,
            title = { Text("删除自定义标签 #$tagToDelete？", fontWeight = FontWeight.Bold) },
            text = { Text("将移除该自定义标签并取消所有漫画上的对应标记。") },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDeleteTag = null
                        state.deleteCustomTag(tagToDelete)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed)
                ) {
                    Text("确认删除", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteTag = null }) {
                    Text("取消", color = TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun SettingsSectionCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    iconTint: Color,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = CardBg,
        border = BorderStroke(0.7.dp, DividerColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(iconTint.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Text(
                    text = title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary
                )
            }
            content()
        }
    }
}
