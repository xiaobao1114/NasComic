package com.nascomic.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.LocalOffer
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun AllTagsFilterSheet(
    state: ComicAppState,
    selectedTags: Set<String>,
    matchedCount: Int,
    onToggleTag: (String) -> Unit,
    onClearTags: () -> Unit,
    onDismiss: () -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var newTagInput by remember { mutableStateOf("") }
    var pendingDeleteCustomTag by remember { mutableStateOf<String?>(null) }

    val q = searchQuery.trim().lowercase()
    val filteredCustomTags = remember(state.allCustomTags, q) {
        if (q.isEmpty()) state.allCustomTags
        else state.allCustomTags.filter { it.lowercase().contains(q) }
    }
    val customSet = remember(state.allCustomTags) { state.allCustomTags.toHashSet() }
    val filteredTopTags = remember(state.topTags, customSet, q) {
        state.topTags.filter { tc ->
            tc.tag !in customSet && (q.isEmpty() || tc.tag.lowercase().contains(q))
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = CardBg,
        contentColor = TextPrimary,
        dragHandle = { BottomSheetDefaults.DragHandle(color = TextMuted) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.82f)
                .navigationBarsPadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.LocalOffer,
                            contentDescription = null,
                            tint = BiliPink,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "全部标签筛选",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary
                        )
                    }
                    if (selectedTags.isNotEmpty()) {
                        Text(
                            text = "已选 ${selectedTags.size} 个",
                            fontSize = 12.5.sp,
                            color = BiliPink,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("搜标签...", fontSize = 13.5.sp, color = TextMuted) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "清除",
                                    tint = TextSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    },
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
            }

            Spacer(Modifier.height(10.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "自定义标签（点选筛选 · 长按删除）",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TagCyan
                    )
                    Text(
                        text = "${state.allCustomTags.size} 个",
                        fontSize = 11.5.sp,
                        color = TextMuted
                    )
                }

                if (filteredCustomTags.isEmpty()) {
                    Text(
                        text = if (q.isEmpty()) "暂无自定义标签，可在下方直接添加" else "无匹配的自定义标签",
                        fontSize = 12.sp,
                        color = TextMuted
                    )
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        filteredCustomTags.forEach { tag ->
                            val selected = selectedTags.any { it.equals(tag, ignoreCase = true) }
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = if (selected) TagCyan.copy(alpha = 0.25f) else ElevatedBg,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) TagCyan else TagCyan.copy(alpha = 0.4f)
                                ),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(18.dp))
                                    .combinedClickable(
                                        onClick = { onToggleTag(tag) },
                                        onLongClick = { pendingDeleteCustomTag = tag }
                                    )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    if (selected) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = null,
                                            tint = TagCyan,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                    Text(
                                        text = "#$tag",
                                        fontSize = 13.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = TagCyan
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
                        placeholder = { Text("添加新标签，如：神作 / 必留", fontSize = 12.5.sp, color = TextMuted) },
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
                        shape = RoundedCornerShape(12.dp),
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
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("添加", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }

                HorizontalDivider(color = DividerColor)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "全部热门标签（支持多选）",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TextSecondary
                    )
                    Text(
                        text = "${filteredTopTags.size} 个",
                        fontSize = 11.5.sp,
                        color = TextMuted
                    )
                }

                if (filteredTopTags.isEmpty()) {
                    Text(
                        text = "没有找到匹配的热门标签",
                        fontSize = 12.5.sp,
                        color = TextMuted
                    )
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        filteredTopTags.forEach { tc ->
                            val selected = selectedTags.any { it.equals(tc.tag, ignoreCase = true) }
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = if (selected) BiliPink.copy(alpha = 0.24f) else ElevatedBg,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) BiliPink else DividerColor
                                ),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(18.dp))
                                    .clickable { onToggleTag(tc.tag) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    if (selected) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = null,
                                            tint = BiliPink,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                    Text(
                                        text = tc.tag,
                                        fontSize = 13.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                        color = if (selected) BiliPink else TextPrimary
                                    )
                                    Text(
                                        text = tc.count.toString(),
                                        fontSize = 11.sp,
                                        color = if (selected) BiliPink.copy(alpha = 0.85f) else TextMuted
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
            }

            HorizontalDivider(color = DividerColor)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CardBg)
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onClearTags,
                    enabled = selectedTags.isNotEmpty(),
                    border = BorderStroke(1.dp, if (selectedTags.isNotEmpty()) DangerRed else DividerColor),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier.heightIn(min = 44.dp)
                ) {
                    Text(
                        text = "清空筛选",
                        color = if (selectedTags.isNotEmpty()) DangerRed else TextMuted,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Button(
                    onClick = onDismiss,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BiliPink,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                ) {
                    Text(
                        text = "确定（匹配 $matchedCount 本）",
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }

    pendingDeleteCustomTag?.let { tagToDelete ->
        AlertDialog(
            onDismissRequest = { pendingDeleteCustomTag = null },
            containerColor = CardBg,
            titleContentColor = TextPrimary,
            textContentColor = TextSecondary,
            title = { Text("删除自定义标签 #$tagToDelete？", fontWeight = FontWeight.Bold) },
            text = { Text("将从自定义标签列表中移除，并取消所有已贴该标签漫画的标记。") },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDeleteCustomTag = null
                        if (selectedTags.any { it.equals(tagToDelete, ignoreCase = true) }) {
                            onToggleTag(tagToDelete)
                        }
                        state.deleteCustomTag(tagToDelete)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed)
                ) {
                    Text("确认删除", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteCustomTag = null }) {
                    Text("取消", color = TextSecondary)
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun ComicTagPickerSheet(
    comic: ComicItem,
    state: ComicAppState,
    onDismiss: () -> Unit
) {
    val activeCustomTags = state.customTagsFor(comic.rel)
    var searchOrNewInput by remember { mutableStateOf("") }
    var pendingDeleteCustomTag by remember { mutableStateOf<String?>(null) }

    val catalog = remember(state.allCustomTags, activeCustomTags, searchOrNewInput) {
        val all = (state.allCustomTags + activeCustomTags).distinct()
        val q = searchOrNewInput.trim().lowercase()
        if (q.isEmpty()) all else all.filter { it.lowercase().contains(q) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = CardBg,
        contentColor = TextPrimary,
        dragHandle = { BottomSheetDefaults.DragHandle(color = TextMuted) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.LocalOffer,
                    contentDescription = null,
                    tint = BiliPink,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "编辑漫画标签",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary
                )
            }

            Text(
                text = comic.title,
                fontSize = 13.sp,
                color = TextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = searchOrNewInput,
                    onValueChange = { searchOrNewInput = it },
                    placeholder = { Text("搜索或输入新标签，如：神作 / 待看", fontSize = 13.sp, color = TextMuted) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        val t = searchOrNewInput.trim()
                        if (t.isNotEmpty()) {
                            state.addCustomTag(t, applyToRel = comic.rel)
                            searchOrNewInput = ""
                        }
                    }),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = BiliPink,
                        unfocusedBorderColor = DividerColor,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        cursorColor = BiliPink
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        val t = searchOrNewInput.trim()
                        if (t.isNotEmpty()) {
                            state.addCustomTag(t, applyToRel = comic.rel)
                            searchOrNewInput = ""
                        }
                    },
                    enabled = searchOrNewInput.trim().isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BiliPink,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("贴上", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            Text(
                text = "自定义标签（点选贴上/取消 · 长按删除标签）",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = TextSecondary
            )

            if (catalog.isEmpty()) {
                Text(
                    text = if (searchOrNewInput.isBlank()) "暂无自定义标签，可直接输入并点「贴上」" else "未找到匹配标签，点右侧「贴上」直接创建",
                    fontSize = 12.sp,
                    color = TextMuted
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    catalog.forEach { tag ->
                        val selected = tag in activeCustomTags
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = if (selected) BiliPink.copy(alpha = 0.22f) else ElevatedBg,
                            border = BorderStroke(
                                1.dp,
                                if (selected) BiliPink else DividerColor
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .combinedClickable(
                                    onClick = { state.toggleCustomTag(comic.rel, tag) },
                                    onLongClick = { pendingDeleteCustomTag = tag }
                                )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                if (selected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = null,
                                        tint = BiliPink,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                                Text(
                                    text = "#$tag",
                                    fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) BiliPink else TextPrimary
                                )
                            }
                        }
                    }
                }
            }

            if (comic.tags.isNotEmpty()) {
                HorizontalDivider(color = DividerColor)
                Text(
                    text = "自动识别标签",
                    fontSize = 12.sp,
                    color = TextMuted
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    comic.tags.forEach { tag ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(ElevatedBg)
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        ) {
                            Text(text = tag, fontSize = 11.5.sp, color = TextSecondary)
                        }
                    }
                }
            }
        }
    }

    pendingDeleteCustomTag?.let { tagToDelete ->
        AlertDialog(
            onDismissRequest = { pendingDeleteCustomTag = null },
            containerColor = CardBg,
            titleContentColor = TextPrimary,
            textContentColor = TextSecondary,
            title = { Text("删除自定义标签 #$tagToDelete？", fontWeight = FontWeight.Bold) },
            text = { Text("将从自定义标签列表中移除，并取消所有已贴该标签漫画的标记。") },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDeleteCustomTag = null
                        state.deleteCustomTag(tagToDelete)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed)
                ) {
                    Text("确认删除", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteCustomTag = null }) {
                    Text("取消", color = TextSecondary)
                }
            }
        )
    }
}

@Composable
fun DeleteConfirmDialog(
    comic: ComicItem,
    isReaderMode: Boolean,
    instantDeleteEnabled: Boolean,
    onToggleInstantDelete: (Boolean) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CardBg,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        icon = {
            Icon(
                imageVector = Icons.Default.DeleteForever,
                contentDescription = null,
                tint = DangerRed,
                modifier = Modifier.size(28.dp)
            )
        },
        title = {
            Text(
                text = if (isReaderMode) "删除并切下一本？" else "确认永久删除？",
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = comic.title,
                    color = TextPrimary,
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "将从服务器永久删除原文件（${comic.pages}P · ${comic.formattedSize}），阅读历史与封面缩略图会自动保留。",
                    fontSize = 12.5.sp,
                    color = TextSecondary,
                    lineHeight = 18.sp
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(ElevatedBg)
                        .clickable { onToggleInstantDelete(!instantDeleteEnabled) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "极速免确认删",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TextPrimary
                        )
                        Text(
                            text = "下次点 🗑 直接删并跳下一本",
                            fontSize = 11.sp,
                            color = TextMuted
                        )
                    }
                    Switch(
                        checked = instantDeleteEnabled,
                        onCheckedChange = onToggleInstantDelete,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = DangerRed,
                            uncheckedThumbColor = TextSecondary,
                            uncheckedTrackColor = DarkBg
                        )
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = DangerRed,
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(
                    text = if (isReaderMode) "删并下一本" else "确认删除",
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = TextSecondary)
            }
        }
    )
}
