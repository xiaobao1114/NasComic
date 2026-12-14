package com.nascomic.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LocalOffer
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.ViewComfy
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import kotlin.random.Random

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    state: ComicAppState,
    selectedTabId: String,
    onSelectTab: (String) -> Unit,
    selectedSeries: String?,
    onSelectSeries: (String?) -> Unit,
    selectedTags: Set<String>,
    onToggleTag: (String) -> Unit,
    onClearTags: () -> Unit,
    searchText: String,
    onSearchChange: (String) -> Unit,
    sortMode: SortMode,
    shuffleSeed: Int,
    onSelectSort: (SortMode) -> Unit,
    onOpenComic: (queue: List<ComicItem>, index: Int) -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()
    var showSortMenu by remember { mutableStateOf(false) }
    var showAllTagsSheet by remember { mutableStateOf(false) }
    var quickActionComic by remember { mutableStateOf<ComicItem?>(null) }
    var tagPickerComic by remember { mutableStateOf<ComicItem?>(null) }
    var pendingDeleteComic by remember { mutableStateOf<ComicItem?>(null) }

    val readRelSet = remember(state.history) {
        state.history.asSequence().filter { !it.isDeleted }.map { it.rel }.toHashSet()
    }

    val tabs = remember(state.libraries) {
        buildList {
            add(LibraryTab(LibraryTab.ID_ALL, "全部", LibraryTabKind.ALL))
            state.libraries.forEach { lib ->
                add(
                    LibraryTab(
                        id = lib.id,
                        label = lib.name,
                        kind = LibraryTabKind.LIBRARY,
                        readonly = lib.readonly,
                        seriesMode = lib.seriesMode
                    )
                )
            }
            add(LibraryTab(LibraryTab.ID_LIKED, "👍 喜欢", LibraryTabKind.LIKED))
            add(LibraryTab(LibraryTab.ID_FAVORITED, "⭐ 收藏", LibraryTabKind.FAVORITED))
        }
    }

    val activeTab = remember(tabs, selectedTabId) {
        tabs.firstOrNull { it.id == selectedTabId } ?: tabs.first()
    }
    val inSeriesMode = activeTab.kind == LibraryTabKind.LIBRARY && activeTab.seriesMode

    val tabCounts = remember(state.comics, state.likes, state.favorites, tabs) {
        val all = state.comics
        val bySource = all.groupingBy { it.source }.eachCount()
        tabs.associate { tab ->
            val cnt = when (tab.kind) {
                LibraryTabKind.ALL -> all.size
                LibraryTabKind.LIBRARY -> bySource[tab.id] ?: 0
                LibraryTabKind.LIKED -> all.count { it.rel in state.likes }
                LibraryTabKind.FAVORITED -> all.count { it.rel in state.favorites }
            }
            tab.id to cnt
        }
    }

    // Available series list when viewing a series_mode library
    val seriesList = remember(state.comics, activeTab) {
        if (!inSeriesMode) return@remember emptyList<Pair<String, Int>>()
        val counts = linkedMapOf<String, Int>()
        state.comics.forEach { c ->
            if (c.source.equals(activeTab.id, ignoreCase = true)) {
                val s = c.displaySeries.ifBlank { "其他" }
                counts[s] = (counts[s] ?: 0) + 1
            }
        }
        counts.entries
            .sortedWith(Comparator { a, b -> naturalCompare(a.key, b.key) })
            .map { it.key to it.value }
    }

    val filteredComics = remember(
        state.comics,
        state.likes,
        state.favorites,
        state.customTagsMap,
        activeTab,
        selectedSeries,
        selectedTags,
        searchText,
        sortMode,
        shuffleSeed
    ) {
        val q = searchText.trim().lowercase()
        val base = state.comics.filter { c ->
            val sourceOk = when (activeTab.kind) {
                LibraryTabKind.ALL -> true
                LibraryTabKind.LIBRARY -> c.source.equals(activeTab.id, ignoreCase = true)
                LibraryTabKind.LIKED -> c.rel in state.likes
                LibraryTabKind.FAVORITED -> c.rel in state.favorites
            }
            if (!sourceOk) return@filter false

            if (inSeriesMode && !selectedSeries.isNullOrBlank()) {
                val seriesName = c.displaySeries.ifBlank { "其他" }
                if (!seriesName.equals(selectedSeries, ignoreCase = true)) return@filter false
            }

            val cCustomTags = state.customTagsMap[c.rel] ?: c.customTags
            val combinedTags = (cCustomTags + c.tags)

            if (!inSeriesMode && selectedTags.isNotEmpty()) {
                val allMatch = selectedTags.all { sel ->
                    combinedTags.any { it.equals(sel, ignoreCase = true) }
                }
                if (!allMatch) return@filter false
            }

            if (q.isNotEmpty()) {
                val hit = c.title.lowercase().contains(q) ||
                    c.author.lowercase().contains(q) ||
                    c.displaySeries.lowercase().contains(q) ||
                    combinedTags.any { it.lowercase().contains(q) } ||
                    c.sourceLabel.lowercase().contains(q)
                if (!hit) return@filter false
            }
            true
        }

        when {
            inSeriesMode && sortMode == SortMode.NEWEST -> {
                base.sortedWith(
                    Comparator { a, b ->
                        val sCmp = naturalCompare(a.displaySeries, b.displaySeries)
                        if (sCmp != 0) sCmp else naturalCompare(a.title, b.title)
                    }
                )
            }
            sortMode == SortMode.NEWEST -> base.sortedByDescending { it.mtime }
            sortMode == SortMode.RANDOM -> base.shuffled(Random(shuffleSeed))
            sortMode == SortMode.FEWEST_PAGES -> base.sortedWith(
                compareBy<ComicItem> { if (it.pages <= 0) Int.MAX_VALUE else it.pages }
                    .thenByDescending { it.mtime }
            )
            sortMode == SortMode.LARGEST -> base.sortedByDescending { it.sizeMb }
            else -> base
        }
    }

    val previewTagItems = remember(state.allCustomTags, state.topTags, selectedTags) {
        val topCountMap = state.topTags.associate { it.tag to it.count }
        val customSet = state.allCustomTags.toHashSet()
        val allItems = buildList {
            state.allCustomTags.forEach { ct ->
                add(Triple(ct, topCountMap[ct] ?: 0, true))
            }
            state.topTags.forEach { tc ->
                if (tc.tag !in customSet) {
                    add(Triple(tc.tag, tc.count, false))
                }
            }
        }
        val selectedList = allItems.filter { (tag, _, _) ->
            selectedTags.any { it.equals(tag, ignoreCase = true) }
        }
        val restList = allItems.filterNot { (tag, _, _) ->
            selectedTags.any { it.equals(tag, ignoreCase = true) }
        }.take(14)
        selectedList + restList
    }

    LaunchedEffect(activeTab.id, selectedSeries, selectedTags, sortMode, shuffleSeed) {
        if (filteredComics.isNotEmpty()) {
            gridState.scrollToItem(0)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBg)
            .statusBarsPadding()
    ) {
        // 1. Top Search & Quick Actions Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(CardBg)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = "搜索",
                    tint = TextMuted,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (searchText.isEmpty()) {
                        Text(
                            text = if (inSeriesMode) "搜索作品、系列、卷号..." else "搜索标题、作者、标签...",
                            color = TextMuted,
                            fontSize = 13.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = searchText,
                        onValueChange = onSearchChange,
                        singleLine = true,
                        textStyle = TextStyle(color = TextPrimary, fontSize = 13.5.sp),
                        cursorBrush = SolidColor(BiliPink),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (searchText.isNotEmpty()) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "清除",
                        tint = TextSecondary,
                        modifier = Modifier
                            .size(18.dp)
                            .clickable { onSearchChange("") }
                    )
                }
            }

            // Refresh button
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(CardBg)
                    .clickable(enabled = !state.isRefreshing) { state.loadAll(refreshServer = true) },
                contentAlignment = Alignment.Center
            ) {
                if (state.isRefreshing) {
                    CircularProgressIndicator(
                        color = BiliPink,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp)
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "刷新库",
                        tint = TextPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // Quick History button
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(CardBg)
                    .clickable { onOpenHistory() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.History,
                    contentDescription = "阅读历史",
                    tint = TextPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        // 2. Dynamic Library Tabs
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(tabs, key = { it.id }) { tab ->
                val selected = tab.id == activeTab.id
                val cnt = tabCounts[tab.id] ?: 0
                val accentColor = when (tab.kind) {
                    LibraryTabKind.FAVORITED -> FavGold
                    LibraryTabKind.LIBRARY -> libraryBadgeColor(tab.id)
                    else -> BiliPink
                }
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = if (selected) accentColor.copy(alpha = 0.22f) else CardBg,
                    border = BorderStroke(
                        1.dp,
                        if (selected) accentColor else DividerColor
                    ),
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .clickable { onSelectTab(tab.id) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = tab.label,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) accentColor else TextPrimary
                        )
                        Text(
                            text = cnt.toString(),
                            fontSize = 11.sp,
                            color = if (selected) accentColor.copy(alpha = 0.9f) else TextMuted
                        )
                    }
                }
            }
        }

        // 3. Context Filter Bar: Series pills for series_mode library, OR Pinned [🏷 全部标签] + quick chips
        Spacer(Modifier.height(8.dp))
        if (inSeriesMode) {
            val seriesAccent = libraryBadgeColor(activeTab.id)
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item(key = "__all_series__") {
                    val selected = selectedSeries.isNullOrBlank()
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) seriesAccent.copy(alpha = 0.24f) else CardBg,
                        border = BorderStroke(1.dp, if (selected) seriesAccent else DividerColor),
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onSelectSeries(null) }
                    ) {
                        Text(
                            text = "全部 (${tabCounts[activeTab.id] ?: 0})",
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) seriesAccent else TextSecondary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
                items(seriesList, key = { (seriesName, _) -> seriesName }) { (seriesName, volCount) ->
                    val selected = selectedSeries.equals(seriesName, ignoreCase = true)
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) seriesAccent.copy(alpha = 0.24f) else CardBg,
                        border = BorderStroke(1.dp, if (selected) seriesAccent else DividerColor),
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                onSelectSeries(if (selected) null else seriesName)
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = seriesName,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                color = if (selected) seriesAccent else TextPrimary
                            )
                            Text(
                                text = "${volCount}卷",
                                fontSize = 10.5.sp,
                                color = if (selected) seriesAccent.copy(alpha = 0.85f) else TextMuted
                            )
                        }
                    }
                }
            }
        } else if (previewTagItems.isNotEmpty() || selectedTags.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (selectedTags.isNotEmpty()) BiliPink.copy(alpha = 0.25f) else ElevatedBg,
                    border = BorderStroke(
                        1.dp,
                        if (selectedTags.isNotEmpty()) BiliPink else BiliPink.copy(alpha = 0.55f)
                    ),
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { showAllTagsSheet = true }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.LocalOffer,
                            contentDescription = "全部标签",
                            tint = BiliPink,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = if (selectedTags.isNotEmpty()) "全部标签(${selectedTags.size})" else "全部标签",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = BiliPink
                        )
                    }
                }

                Spacer(Modifier.width(6.dp))

                LazyRow(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(end = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (selectedTags.isNotEmpty()) {
                        item(key = "__clear_tags__") {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = DangerRed.copy(alpha = 0.2f),
                                border = BorderStroke(1.dp, DangerRed),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable { onClearTags() }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = null,
                                        tint = DangerRed,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = "清除",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = DangerRed
                                    )
                                }
                            }
                        }
                    }

                    items(previewTagItems, key = { (tag, _, isCustom) -> "${isCustom}_$tag" }) { (tag, count, isCustom) ->
                        val isSelected = selectedTags.any { it.equals(tag, ignoreCase = true) }
                        val activeAccent = if (isCustom) TagCyan else BiliPink
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = when {
                                isSelected -> activeAccent.copy(alpha = 0.24f)
                                isCustom -> ElevatedBg
                                else -> CardBg
                            },
                            border = BorderStroke(
                                1.dp,
                                when {
                                    isSelected -> activeAccent
                                    isCustom -> TagCyan.copy(alpha = 0.35f)
                                    else -> DividerColor
                                }
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { onToggleTag(tag) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(
                                    text = if (isCustom) "#$tag" else tag,
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    color = when {
                                        isSelected -> activeAccent
                                        isCustom -> TagCyan
                                        else -> TextSecondary
                                    }
                                )
                                if (count > 0) {
                                    Text(
                                        text = count.toString(),
                                        fontSize = 10.5.sp,
                                        color = if (isSelected) activeAccent.copy(alpha = 0.85f) else TextMuted
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Compact Stats + Network Pill + Quick Binge + Sort Pill + Grid Toggle Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f).padding(end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "${filteredComics.size} 本",
                    fontSize = 12.sp,
                    color = TextSecondary,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false
                )

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (state.activeIsRemote) TagCyan.copy(alpha = 0.14f) else SuccessGreen.copy(alpha = 0.14f),
                    border = BorderStroke(
                        0.7.dp,
                        if (state.activeIsRemote) TagCyan.copy(alpha = 0.5f) else SuccessGreen.copy(alpha = 0.5f)
                    ),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onOpenSettings() }
                ) {
                    Text(
                        text = when {
                            state.isProbingNetwork -> "⏳ 探测中"
                            state.activeIsRemote -> "🌐 远程"
                            else -> "🟢 内网"
                        },
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (state.activeIsRemote) TagCyan else SuccessGreen,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.5.dp)
                    )
                }

                if (filteredComics.isNotEmpty() && !inSeriesMode) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = BiliPink.copy(alpha = 0.18f),
                        border = BorderStroke(1.dp, BiliPink.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onOpenComic(filteredComics, 0) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null,
                                tint = BiliPink,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = "连刷",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = BiliPink,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box {
                    val sortDisplay = if (inSeriesMode && sortMode == SortMode.NEWEST) {
                        "卷序"
                    } else {
                        sortMode.label
                    }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = CardBg,
                        border = BorderStroke(1.dp, DividerColor),
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { showSortMenu = true }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Sort,
                                contentDescription = "排序",
                                tint = BiliPink,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = sortDisplay,
                                fontSize = 12.sp,
                                color = TextPrimary,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = showSortMenu,
                        onDismissRequest = { showSortMenu = false },
                        containerColor = ElevatedBg
                    ) {
                        SortMode.entries.forEach { mode ->
                            val itemLabel = when {
                                inSeriesMode && mode == SortMode.NEWEST -> "卷序（自然升序）"
                                mode == SortMode.RANDOM && sortMode == SortMode.RANDOM -> "随机（重新洗牌）"
                                else -> mode.label
                            }
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = itemLabel,
                                        color = if (mode == sortMode) BiliPink else TextPrimary,
                                        fontWeight = if (mode == sortMode) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                onClick = {
                                    showSortMenu = false
                                    onSelectSort(mode)
                                }
                            )
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = CardBg,
                    border = BorderStroke(1.dp, DividerColor),
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .clickable {
                            state.updateGridColumns(if (state.gridColumns == 2) 3 else 2)
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = if (state.gridColumns == 2) Icons.Default.GridView else Icons.Default.ViewComfy,
                            contentDescription = "切换列数",
                            tint = TextSecondary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "${state.gridColumns}列",
                            fontSize = 11.5.sp,
                            color = TextSecondary
                        )
                    }
                }
            }
        }

        // 5. Main Content Area
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                state.isLoading && state.comics.isEmpty() -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(color = BiliPink)
                        Text(
                            text = if (state.activeIsRemote) "正在连接远程漫画库..." else "正在加载 NasComic 书库...",
                            color = TextSecondary,
                            fontSize = 13.sp
                        )
                    }
                }

                state.errorMessage != null && state.comics.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = state.errorMessage ?: "连接失败",
                            color = DangerRed,
                            fontSize = 13.5.sp
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = { state.resolveActiveServer(reloadAfter = true) },
                                colors = ButtonDefaults.buttonColors(containerColor = BiliPink)
                            ) {
                                Text("自动重试")
                            }
                            OutlinedButton(
                                onClick = onOpenSettings,
                                border = BorderStroke(1.dp, DividerColor)
                            ) {
                                Text("配置服务器", color = TextPrimary)
                            }
                        }
                    }
                }

                filteredComics.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.MenuBook,
                            contentDescription = null,
                            tint = TextMuted,
                            modifier = Modifier.size(44.dp)
                        )
                        Text(
                            text = "没有匹配的漫画",
                            color = TextSecondary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        )
                        if (selectedTags.isNotEmpty() || searchText.isNotEmpty() || selectedSeries != null || activeTab.kind != LibraryTabKind.ALL) {
                            OutlinedButton(
                                onClick = {
                                    onClearTags()
                                    onSearchChange("")
                                    onSelectSeries(null)
                                    onSelectTab(LibraryTab.ID_ALL)
                                },
                                border = BorderStroke(1.dp, BiliPink)
                            ) {
                                Text("重置全部筛选", color = BiliPink)
                            }
                        }
                    }
                }

                else -> {
                    val cols = state.gridColumns
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(cols),
                        state = gridState,
                        contentPadding = PaddingValues(
                            start = 10.dp,
                            end = 10.dp,
                            top = 2.dp,
                            bottom = 16.dp
                        ),
                        horizontalArrangement = Arrangement.spacedBy(if (cols == 2) 10.dp else 7.dp),
                        verticalArrangement = Arrangement.spacedBy(if (cols == 2) 10.dp else 8.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        itemsIndexed(
                            items = filteredComics,
                            key = { _, item -> item.rel },
                            contentType = { _, _ -> "comic_card" }
                        ) { index, comic ->
                            val liked = comic.rel in state.likes
                            val favorited = comic.rel in state.favorites
                            val customTags = state.customTagsMap[comic.rel] ?: comic.customTags
                            val isRead = comic.rel in readRelSet || comic.lastPage > 0
                            val isSeries = state.isSeriesMode(comic.source)
                            ComicGridCard(
                                comic = comic,
                                serverUrl = state.serverUrl,
                                isSeriesMode = isSeries,
                                isCompact = cols == 3,
                                isLiked = liked,
                                isFavorited = favorited,
                                customTags = customTags,
                                isRead = isRead,
                                onClick = { onOpenComic(filteredComics, index) },
                                onLongClick = { quickActionComic = comic },
                                onQuickMenuClick = { quickActionComic = comic }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAllTagsSheet) {
        AllTagsFilterSheet(
            state = state,
            selectedTags = selectedTags,
            matchedCount = filteredComics.size,
            onToggleTag = onToggleTag,
            onClearTags = onClearTags,
            onDismiss = { showAllTagsSheet = false }
        )
    }

    quickActionComic?.let { comic ->
        val liked = state.isLiked(comic.rel)
        val favorited = state.isFavorited(comic.rel)
        val customTags = state.customTagsFor(comic.rel)
        val isReadOnly = state.isReadOnly(comic)
        val isSeries = state.isSeriesMode(comic.source)
        val badgeAccent = libraryBadgeColor(comic.source)
        ModalBottomSheet(
            onDismissRequest = { quickActionComic = null },
            containerColor = CardBg,
            contentColor = TextPrimary,
            dragHandle = { BottomSheetDefaults.DragHandle(color = TextMuted) }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    AsyncImage(
                        model = comic.coverUrl(state.serverUrl),
                        contentDescription = comic.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .width(72.dp)
                            .height(100.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(ElevatedBg)
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = comic.title,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (isSeries && comic.displaySeries.isNotBlank()) {
                            Text(
                                text = "作品系列: ${comic.displaySeries}",
                                fontSize = 12.sp,
                                color = badgeAccent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        } else if (comic.author.isNotBlank()) {
                            Text(
                                text = "作者: ${comic.author}",
                                fontSize = 12.sp,
                                color = TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = "${comic.sourceLabel} · ${comic.pages}P · ${comic.formattedSize}",
                            fontSize = 12.sp,
                            color = TextMuted
                        )
                    }
                }

                val displayTags = (customTags + comic.tags).distinct()
                if (displayTags.isNotEmpty() && !isSeries) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        displayTags.take(10).forEach { tag ->
                            val isCustom = tag in customTags
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (isCustom) TagCyan.copy(alpha = 0.16f) else ElevatedBg,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        quickActionComic = null
                                        if (tag !in selectedTags) onToggleTag(tag)
                                    }
                            ) {
                                Text(
                                    text = if (isCustom) "#$tag" else tag,
                                    fontSize = 11.5.sp,
                                    color = if (isCustom) TagCyan else TextSecondary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    QuickActionTile(
                        icon = if (liked) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp,
                        label = if (liked) "已喜欢" else "喜欢",
                        tint = if (liked) BiliPink else TextPrimary,
                        bg = if (liked) BiliPink.copy(alpha = 0.18f) else ElevatedBg,
                        modifier = Modifier.weight(1f),
                        onClick = { state.toggleLike(comic.rel) }
                    )
                    QuickActionTile(
                        icon = if (favorited) Icons.Filled.Star else Icons.Outlined.StarBorder,
                        label = if (favorited) "已收藏" else "收藏",
                        tint = if (favorited) FavGold else TextPrimary,
                        bg = if (favorited) FavGold.copy(alpha = 0.18f) else ElevatedBg,
                        modifier = Modifier.weight(1f),
                        onClick = { state.toggleFavorite(comic.rel) }
                    )
                    QuickActionTile(
                        icon = Icons.Default.LocalOffer,
                        label = "标签",
                        tint = TagCyan,
                        bg = ElevatedBg,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            quickActionComic = null
                            tagPickerComic = comic
                        }
                    )
                    if (!isReadOnly) {
                        QuickActionTile(
                            icon = Icons.Default.DeleteOutline,
                            label = "删除",
                            tint = DangerRed,
                            bg = DangerRed.copy(alpha = 0.14f),
                            modifier = Modifier.weight(1f),
                            onClick = {
                                quickActionComic = null
                                if (state.instantDeleteNoConfirm) {
                                    scope.launch { state.deleteComic(comic) }
                                } else {
                                    pendingDeleteComic = comic
                                }
                            }
                        )
                    } else {
                        QuickActionTile(
                            icon = Icons.Default.Shield,
                            label = "只读保护",
                            tint = SuccessGreen,
                            bg = SuccessGreen.copy(alpha = 0.14f),
                            modifier = Modifier.weight(1f),
                            onClick = { state.showToast("该书库已设为只读保护，不支持删除") }
                        )
                    }
                }

                Button(
                    onClick = {
                        quickActionComic = null
                        val idx = filteredComics.indexOfFirst { it.rel == comic.rel }
                        if (idx >= 0) {
                            onOpenComic(filteredComics, idx)
                        } else {
                            onOpenComic(listOf(comic), 0)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BiliPink,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 46.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("立即阅读", fontWeight = FontWeight.Bold, fontSize = 14.5.sp, maxLines = 1, softWrap = false)
                }
            }
        }
    }

    tagPickerComic?.let { comic ->
        ComicTagPickerSheet(
            comic = comic,
            state = state,
            onDismiss = { tagPickerComic = null }
        )
    }

    pendingDeleteComic?.let { comic ->
        DeleteConfirmDialog(
            comic = comic,
            isReaderMode = false,
            instantDeleteEnabled = state.instantDeleteNoConfirm,
            onToggleInstantDelete = { state.updateInstantDeleteNoConfirm(it) },
            onConfirm = {
                pendingDeleteComic = null
                scope.launch { state.deleteComic(comic) }
            },
            onDismiss = { pendingDeleteComic = null }
        )
    }
}

@Composable
private fun QuickActionTile(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    bg: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = tint, modifier = Modifier.size(20.dp))
        Text(text = label, fontSize = 11.5.sp, color = tint, fontWeight = FontWeight.Medium)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ComicGridCard(
    comic: ComicItem,
    serverUrl: String,
    isSeriesMode: Boolean,
    isCompact: Boolean,
    isLiked: Boolean,
    isFavorited: Boolean,
    customTags: List<String>,
    isRead: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onQuickMenuClick: () -> Unit
) {
    val srcColor = libraryBadgeColor(comic.source)
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = CardBg,
        border = BorderStroke(0.5.dp, DividerColor),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.72f)
                    .background(ElevatedBg)
            ) {
                AsyncImage(
                    model = comic.coverUrl(serverUrl),
                    contentDescription = comic.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f))
                            )
                        )
                )

                // Top-left: Library + Read badge
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(srcColor.copy(alpha = 0.88f))
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = comic.sourceShort,
                            fontSize = if (isCompact) 9.sp else 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }
                    if (isRead) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color.Black.copy(alpha = 0.68f))
                                .padding(horizontal = 5.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = if (comic.lastPage > 0) "P${comic.lastPage + 1}" else "已读",
                                fontSize = if (isCompact) 9.sp else 10.sp,
                                color = SuccessGreen,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                // Top-right: Like / Favorite corner badges
                if (isLiked || isFavorited) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        if (isLiked) {
                            Box(
                                modifier = Modifier
                                    .size(if (isCompact) 20.dp else 22.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.65f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ThumbUp,
                                    contentDescription = "已喜欢",
                                    tint = BiliPink,
                                    modifier = Modifier.size(if (isCompact) 11.dp else 13.dp)
                                )
                            }
                        }
                        if (isFavorited) {
                            Box(
                                modifier = Modifier
                                    .size(if (isCompact) 20.dp else 22.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.65f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Star,
                                    contentDescription = "已收藏",
                                    tint = FavGold,
                                    modifier = Modifier.size(if (isCompact) 12.dp else 14.dp)
                                )
                            }
                        }
                    }
                }

                // Bottom-left: series (when seriesMode) or first custom tag
                if (!isCompact && isSeriesMode && comic.displaySeries.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(srcColor.copy(alpha = 0.85f))
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = comic.displaySeries,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = DarkBg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else if (!isCompact && customTags.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(TagCyan.copy(alpha = 0.85f))
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "#${customTags.first()}",
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = DarkBg,
                            maxLines = 1
                        )
                    }
                }

                // Bottom-right: Page count badge (+ size on 2-col)
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = if (!isCompact && comic.sizeMb > 0) {
                            "${comic.pages}P · ${comic.formattedSize}"
                        } else {
                            "${comic.pages}P"
                        },
                        fontSize = if (isCompact) 9.5.sp else 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TextPrimary
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = if (isCompact) 6.dp else 8.dp,
                        vertical = if (isCompact) 6.dp else 8.dp
                    ),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = comic.title,
                    fontSize = if (isCompact) 11.5.sp else 13.sp,
                    lineHeight = if (isCompact) 15.sp else 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    minLines = 2
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (isSeriesMode) comic.displaySeries.ifBlank { comic.sourceLabel }
                        else comic.author.ifBlank { comic.sourceLabel },
                        fontSize = if (isCompact) 10.sp else 11.sp,
                        color = TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(onClick = onQuickMenuClick)
                            .padding(2.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "快捷操作",
                            tint = TextMuted,
                            modifier = Modifier.size(if (isCompact) 15.dp else 17.dp)
                        )
                    }
                }

                if (!isCompact && !isSeriesMode && comic.tags.isNotEmpty()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        comic.tags.take(3).forEach { tag ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(ElevatedBg)
                                    .padding(horizontal = 5.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = tag,
                                    fontSize = 9.5.sp,
                                    color = TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
