package com.nascomic.app

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val appState = (application as NasComicApp).appState
        if (appState.comics.isEmpty() && !appState.isLoading) {
            appState.resolveActiveServer(reloadAfter = true)
        }

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = BiliPink,
                    secondary = FavGold,
                    background = DarkBg,
                    surface = CardBg,
                    onPrimary = Color.White,
                    onBackground = TextPrimary,
                    onSurface = TextPrimary
                )
            ) {
                NasComicRoot(appState)
            }
        }
    }
}

private data class ReaderSession(
    val queue: List<ComicItem>,
    val index: Int
)

@Composable
private fun NasComicRoot(state: ComicAppState) {
    // 0 = 书库, 1 = 我的 (历史 & 设置)
    var selectedNavTab by remember { mutableIntStateOf(0) }
    var mineSubTab by remember { mutableIntStateOf(0) } // 0 = 历史, 1 = 设置

    // Home filter state preserved across reader opens
    var selectedTabId by remember { mutableStateOf(LibraryTab.ID_ALL) }
    var selectedSeries by remember { mutableStateOf<String?>(null) }
    var selectedTags by remember { mutableStateOf<Set<String>>(emptySet()) }
    var searchText by remember { mutableStateOf("") }
    var sortMode by remember { mutableStateOf(SortMode.NEWEST) }
    var shuffleSeed by remember { mutableIntStateOf(1) }

    var readerSession by remember { mutableStateOf<ReaderSession?>(null) }

    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.toastNonce) {
        val msg = state.toastMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
                message = msg,
                duration = SnackbarDuration.Short
            )
            state.clearToast()
        }
    }

    BackHandler(enabled = readerSession == null && selectedNavTab != 0) {
        selectedNavTab = 0
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = DarkBg,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                if (readerSession == null) {
                    NavigationBar(
                        containerColor = CardBg,
                        tonalElevation = 0.dp
                    ) {
                        NavigationBarItem(
                            selected = selectedNavTab == 0,
                            onClick = { selectedNavTab = 0 },
                            icon = { Icon(Icons.Default.AutoStories, contentDescription = "书库") },
                            label = { Text("书库") },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = BiliPink,
                                selectedTextColor = BiliPink,
                                unselectedIconColor = TextSecondary,
                                unselectedTextColor = TextSecondary,
                                indicatorColor = BiliPink.copy(alpha = 0.16f)
                            )
                        )
                        NavigationBarItem(
                            selected = selectedNavTab == 1,
                            onClick = { selectedNavTab = 1 },
                            icon = { Icon(Icons.Default.Person, contentDescription = "我的") },
                            label = { Text("我的") },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = BiliPink,
                                selectedTextColor = BiliPink,
                                unselectedIconColor = TextSecondary,
                                unselectedTextColor = TextSecondary,
                                indicatorColor = BiliPink.copy(alpha = 0.16f)
                            )
                        )
                    }
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
            ) {
                if (selectedNavTab == 0) {
                    HomeScreen(
                        state = state,
                        selectedTabId = selectedTabId,
                        onSelectTab = { newId ->
                            selectedTabId = newId
                            selectedSeries = null
                        },
                        selectedSeries = selectedSeries,
                        onSelectSeries = { selectedSeries = it },
                        selectedTags = selectedTags,
                        onToggleTag = { tag ->
                            selectedTags = if (selectedTags.any { it.equals(tag, ignoreCase = true) }) {
                                selectedTags.filterNot { it.equals(tag, ignoreCase = true) }.toSet()
                            } else {
                                selectedTags + tag
                            }
                        },
                        onClearTags = { selectedTags = emptySet() },
                        searchText = searchText,
                        onSearchChange = { searchText = it },
                        sortMode = sortMode,
                        shuffleSeed = shuffleSeed,
                        onSelectSort = { mode ->
                            if (mode == SortMode.RANDOM) {
                                shuffleSeed++
                            }
                            sortMode = mode
                        },
                        onOpenComic = { queue, idx ->
                            readerSession = ReaderSession(queue = queue, index = idx)
                        },
                        onOpenHistory = {
                            mineSubTab = 0
                            selectedNavTab = 1
                        },
                        onOpenSettings = {
                            mineSubTab = 1
                            selectedNavTab = 1
                        }
                    )
                } else {
                    HistorySettingsScreen(
                        state = state,
                        activeSubTab = mineSubTab,
                        onSelectSubTab = { mineSubTab = it },
                        onOpenComicFromHistory = { comic ->
                            readerSession = ReaderSession(queue = listOf(comic), index = 0)
                        }
                    )
                }
            }
        }

        // Fullscreen Reader overlay
        readerSession?.let { session ->
            ComicReaderScreen(
                initialQueue = session.queue,
                initialIndex = session.index,
                state = state,
                onExit = { readerSession = null }
            )
        }

        // In-app self-update dialog
        val updateInfo = state.latestUpdateInfo
        if (state.showUpdateDialog && updateInfo != null) {
            AppUpdateDialog(
                info = updateInfo,
                downloadState = state.updateDownloadState,
                onStartDownload = { state.startUpdateDownload() },
                onCancelDownload = { state.cancelUpdateDownload() },
                onOpenPermissionSettings = { state.openInstallPermissionSettings() },
                onContinueInstall = { state.continueUpdateInstall() },
                onSkipVersion = { state.skipCurrentUpdateVersion() },
                onDismiss = { state.dismissUpdateDialog() }
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = if (readerSession != null) 92.dp else 84.dp)
                .padding(horizontal = 16.dp)
        ) { data ->
            Snackbar(
                snackbarData = data,
                containerColor = ElevatedBg,
                contentColor = TextPrimary,
                shape = RoundedCornerShape(12.dp)
            )
        }
    }
}
