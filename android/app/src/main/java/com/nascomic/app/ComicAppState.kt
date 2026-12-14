package com.nascomic.app

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

class ComicAppState(private val context: Context) {
    companion object {
        const val DEFAULT_LAN_URL = "http://192.168.1.100:18890"
        const val DEFAULT_REMOTE_URL = ""
        private const val PREFS_NAME = "nascomic_prefs"
        private const val KEY_LEGACY_SERVER_URL = "server_url"
        private const val KEY_LAN_URL = "lan_url"
        private const val KEY_REMOTE_URL = "remote_url"
        private const val KEY_REMOTE_TOKEN = "remote_token"
        private const val KEY_SERVER_MODE = "server_mode"
        private const val KEY_REMOTE_DATA_SAVER = "remote_data_saver"
        private const val KEY_READER_MODE = "reader_mode"
        private const val KEY_INSTANT_DELETE = "instant_delete_no_confirm"
        private const val KEY_GRID_COLUMNS = "grid_columns"
        private const val KEY_HIDDEN_CUSTOM_TAGS = "hidden_custom_tags"
        private const val KEY_SKIPPED_UPDATE_CODE = "skipped_update_version_code"
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var lanUrl by mutableStateOf(
        (prefs.getString(KEY_LAN_URL, null)
            ?: prefs.getString(KEY_LEGACY_SERVER_URL, null))
            ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_LAN_URL
    )
        private set

    var remoteUrl by mutableStateOf(
        prefs.getString(KEY_REMOTE_URL, DEFAULT_REMOTE_URL)?.trim() ?: DEFAULT_REMOTE_URL
    )
        private set

    var remoteToken by mutableStateOf(
        prefs.getString(KEY_REMOTE_TOKEN, null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: BuildConfig.DEFAULT_REMOTE_TOKEN
    )
        private set

    var serverMode by mutableStateOf(
        ServerMode.fromId(prefs.getString(KEY_SERVER_MODE, ServerMode.AUTO.id))
    )
        private set

    var activeIsRemote by mutableStateOf(
        serverMode == ServerMode.REMOTE && remoteUrl.isNotBlank()
    )
        private set

    var isProbingNetwork by mutableStateOf(false)
        private set

    val serverUrl: String
        get() = if (activeIsRemote && remoteUrl.isNotBlank()) remoteUrl else lanUrl

    var remoteDataSaver by mutableStateOf(
        prefs.getBoolean(KEY_REMOTE_DATA_SAVER, false)
    )
        private set

    var defaultReaderMode by mutableStateOf(
        if (prefs.getString(KEY_READER_MODE, ReaderMode.VERTICAL.id) == ReaderMode.HORIZONTAL.id) {
            ReaderMode.HORIZONTAL
        } else {
            ReaderMode.VERTICAL
        }
    )
        private set

    var instantDeleteNoConfirm by mutableStateOf(
        prefs.getBoolean(KEY_INSTANT_DELETE, false)
    )
        private set

    var gridColumns by mutableIntStateOf(
        prefs.getInt(KEY_GRID_COLUMNS, 2).coerceIn(2, 3)
    )
        private set

    private var hiddenCustomTags: Set<String> =
        prefs.getStringSet(KEY_HIDDEN_CUSTOM_TAGS, emptySet())?.toSet() ?: emptySet()

    var libraries by mutableStateOf<List<ComicLibrary>>(emptyList())
        private set
    var comics by mutableStateOf<List<ComicItem>>(emptyList())
        private set
    var topTags by mutableStateOf<List<TagCount>>(emptyList())
        private set
    var allCustomTags by mutableStateOf<List<String>>(emptyList())
        private set
    var likes by mutableStateOf<Set<String>>(emptySet())
        private set
    var favorites by mutableStateOf<Set<String>>(emptySet())
        private set
    var customTagsMap by mutableStateOf<Map<String, List<String>>>(emptyMap())
        private set
    var history by mutableStateOf<List<ReadHistoryItem>>(emptyList())
        private set

    var isLoading by mutableStateOf(false)
        private set
    var isRefreshing by mutableStateOf(false)
        private set
    var errorMessage by mutableStateOf<String?>(null)
        private set

    var toastMessage by mutableStateOf<String?>(null)
        private set
    var toastNonce by mutableIntStateOf(0)
        private set

    // In-app self-update state
    var latestUpdateInfo by mutableStateOf<AppUpdateInfo?>(null)
        private set
    var showUpdateDialog by mutableStateOf(false)
        private set
    var isCheckingUpdate by mutableStateOf(false)
        private set
    var updateDownloadState by mutableStateOf<UpdateDownloadState>(UpdateDownloadState.Idle)
        private set

    val hasAvailableUpdate: Boolean
        get() = latestUpdateInfo?.let { it.versionCode > BuildConfig.VERSION_CODE } == true

    private val pagesCache = ConcurrentHashMap<String, List<ComicPage>>()
    private var loadJob: Job? = null
    private var resolveJob: Job? = null
    private var networkChangeJob: Job? = null
    private var updateDownloadJob: Job? = null
    private var autoUpdateCheckedThisSession = false
    private var lastKnownWifi: Boolean? = null

    @Volatile
    private var volatileLanHost: String? = null

    @Volatile
    private var volatileRemoteHost: String? = null

    @Volatile
    private var volatileRemoteToken: String = ""

    init {
        syncAuthMirrors()
        registerNetworkCallback()
        scope.launch(Dispatchers.IO) {
            AppUpdater.cleanupStaleUpdates(context)
        }
    }

    private fun syncAuthMirrors() {
        volatileLanHost = extractHost(lanUrl)
        volatileRemoteHost = extractHost(remoteUrl)
        volatileRemoteToken = remoteToken.trim()
    }

    fun libraryFor(sourceId: String): ComicLibrary? =
        libraries.firstOrNull { it.id.equals(sourceId, ignoreCase = true) }

    fun libraryLabel(sourceId: String): String =
        libraryFor(sourceId)?.name ?: sourceId.ifBlank { "漫画" }

    fun isReadOnly(comic: ComicItem): Boolean =
        comic.readonly || (libraryFor(comic.source)?.readonly == true)

    fun isSeriesMode(sourceId: String): Boolean =
        libraryFor(sourceId)?.seriesMode == true

    fun showToast(msg: String) {
        toastMessage = msg
        toastNonce++
    }

    fun clearToast() {
        toastMessage = null
    }

    fun authTokenFor(url: String): String? {
        val tok = volatileRemoteToken
        if (tok.isEmpty()) return null
        val targetHost = extractHost(url) ?: return null
        val remoteHost = volatileRemoteHost
        val lanHost = volatileLanHost
        return if ((remoteHost != null && targetHost.equals(remoteHost, ignoreCase = true)) ||
            (lanHost != null && targetHost.equals(lanHost, ignoreCase = true))
        ) {
            tok
        } else {
            null
        }
    }

    private fun activeToken(): String? = authTokenFor(serverUrl)

    fun readerPageWidth(): Int? = if (activeIsRemote && remoteDataSaver) 1600 else null

    private fun extractHost(url: String): String? = runCatching {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) null else URI(trimmed).host
    }.getOrNull()

    private fun isOnWifiTransport(): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        }.getOrDefault(false)
    }

    private fun registerNetworkCallback() {
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return
            lastKnownWifi = isOnWifiTransport()
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    scheduleAutoReprobe()
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    val nowWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                    if (lastKnownWifi != nowWifi) {
                        lastKnownWifi = nowWifi
                        scheduleAutoReprobe()
                    }
                }

                override fun onLost(network: Network) {
                    scheduleAutoReprobe()
                }
            })
        }
    }

    private fun scheduleAutoReprobe() {
        if (serverMode != ServerMode.AUTO || remoteUrl.isBlank()) return
        networkChangeJob?.cancel()
        networkChangeJob = scope.launch {
            delay(600)
            val nowWifi = isOnWifiTransport()
            lastKnownWifi = nowWifi
            resolveActiveServer(reloadAfter = false, notifyIfSwitched = true)
        }
    }

    fun resolveActiveServer(
        reloadAfter: Boolean = true,
        notifyIfSwitched: Boolean = false
    ) {
        resolveJob?.cancel()
        resolveJob = scope.launch {
            val prevRemote = activeIsRemote
            val prevUrl = serverUrl
            val hasRemote = remoteUrl.isNotBlank()
            isProbingNetwork = true
            val nextRemote = when {
                !hasRemote -> false
                serverMode == ServerMode.LAN -> false
                serverMode == ServerMode.REMOTE -> true
                else -> {
                    val onWifi = isOnWifiTransport()
                    lastKnownWifi = onWifi
                    if (!onWifi) {
                        true
                    } else {
                        val (lanOk, _) = ComicApi.probeHead(
                            lanUrl,
                            timeoutMs = 1_500,
                            token = authTokenFor(lanUrl)
                        )
                        !lanOk
                    }
                }
            }
            activeIsRemote = nextRemote
            isProbingNetwork = false

            val changed = (prevRemote != nextRemote) || (prevUrl != serverUrl)
            if (changed) {
                pagesCache.clear()
                if (notifyIfSwitched) {
                    showToast(if (nextRemote) "已自动切换至远程地址" else "已自动切换至内网直连")
                }
            }
            if (reloadAfter || changed || comics.isEmpty()) {
                loadAll(refreshServer = false)
            }
            if (!autoUpdateCheckedThisSession) {
                autoUpdateCheckedThisSession = true
                checkForAppUpdate(manual = false)
            }
        }
    }

    fun checkForAppUpdate(manual: Boolean) {
        if (isCheckingUpdate) return
        scope.launch {
            isCheckingUpdate = true
            val url = serverUrl
            val tok = authTokenFor(url)
            val res = AppUpdater.checkUpdate(url, tok)
            isCheckingUpdate = false
            res.onSuccess { info ->
                latestUpdateInfo = info
                val isNewer = info.versionCode > BuildConfig.VERSION_CODE
                if (isNewer) {
                    val skippedCode = prefs.getInt(KEY_SKIPPED_UPDATE_CODE, -1)
                    if (manual || info.versionCode != skippedCode) {
                        if (updateDownloadState is UpdateDownloadState.Error) {
                            updateDownloadState = UpdateDownloadState.Idle
                        }
                        showUpdateDialog = true
                    }
                } else if (manual) {
                    showToast("当前已是最新版本 v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})")
                }
            }.onFailure { err ->
                if (manual) {
                    showToast("检查更新失败: ${err.message ?: "请检查网络"}")
                }
            }
        }
    }

    fun openUpdateDialogIfAvailable() {
        if (latestUpdateInfo != null) {
            showUpdateDialog = true
        }
    }

    fun dismissUpdateDialog() {
        if (updateDownloadState is UpdateDownloadState.Downloading) return
        showUpdateDialog = false
    }

    fun skipCurrentUpdateVersion() {
        val code = latestUpdateInfo?.versionCode ?: return
        prefs.edit().putInt(KEY_SKIPPED_UPDATE_CODE, code).apply()
        showUpdateDialog = false
        showToast("已忽略此版本提醒，可在「我的 → 应用更新」手动更新")
    }

    fun startUpdateDownload() {
        val info = latestUpdateInfo ?: return
        if (updateDownloadState is UpdateDownloadState.Downloading) return
        updateDownloadJob?.cancel()
        updateDownloadState = UpdateDownloadState.Downloading(0L, info.sizeBytes)
        updateDownloadJob = scope.launch {
            val url = serverUrl
            val tok = authTokenFor(url)
            val res = AppUpdater.downloadAndVerifyApk(
                context = context,
                baseUrl = url,
                token = tok,
                info = info,
                onProgress = { dl, total ->
                    scope.launch {
                        if (updateDownloadState is UpdateDownloadState.Downloading) {
                            updateDownloadState = UpdateDownloadState.Downloading(dl, total)
                        }
                    }
                }
            )
            res.onSuccess { apkFile ->
                if (AppUpdater.canInstallPackages(context)) {
                    updateDownloadState = UpdateDownloadState.ReadyToInstall(apkFile)
                    AppUpdater.launchInstaller(context, apkFile).onFailure { err ->
                        updateDownloadState = UpdateDownloadState.Error("无法调起系统安装器: ${err.message}")
                    }
                } else {
                    updateDownloadState = UpdateDownloadState.NeedsInstallPermission(apkFile)
                }
            }.onFailure { err ->
                updateDownloadState = UpdateDownloadState.Error(err.message ?: "下载更新失败")
            }
        }
    }

    fun cancelUpdateDownload() {
        updateDownloadJob?.cancel()
        updateDownloadJob = null
        updateDownloadState = UpdateDownloadState.Idle
    }

    fun openInstallPermissionSettings() {
        runCatching {
            AppUpdater.openUnknownSourcesSettings(context)
        }.onFailure {
            showToast("请手动在系统设置中开启「安装未知应用」权限")
        }
    }

    fun continueUpdateInstall() {
        val apkFile = when (val st = updateDownloadState) {
            is UpdateDownloadState.ReadyToInstall -> st.apkFile
            is UpdateDownloadState.NeedsInstallPermission -> st.apkFile
            else -> null
        } ?: return

        if (!apkFile.exists()) {
            updateDownloadState = UpdateDownloadState.Idle
            startUpdateDownload()
            return
        }

        if (!AppUpdater.canInstallPackages(context)) {
            showToast("请先开启「允许来自此来源的应用」权限")
            openInstallPermissionSettings()
            return
        }

        updateDownloadState = UpdateDownloadState.ReadyToInstall(apkFile)
        AppUpdater.launchInstaller(context, apkFile).onFailure { err ->
            updateDownloadState = UpdateDownloadState.Error("无法调起系统安装器: ${err.message}")
        }
    }

    fun updateServerConfig(
        newLanUrl: String,
        newRemoteUrl: String,
        newRemoteToken: String,
        newMode: ServerMode
    ) {
        lanUrl = normalizeServerUrl(newLanUrl, DEFAULT_LAN_URL)
        remoteUrl = normalizeOptionalUrl(newRemoteUrl)
        remoteToken = newRemoteToken.trim()
        serverMode = newMode
        syncAuthMirrors()
        prefs.edit()
            .putString(KEY_LAN_URL, lanUrl)
            .putString(KEY_REMOTE_URL, remoteUrl)
            .putString(KEY_REMOTE_TOKEN, remoteToken)
            .putString(KEY_SERVER_MODE, serverMode.id)
            .apply()
        pagesCache.clear()
        resolveActiveServer(reloadAfter = true, notifyIfSwitched = false)
    }

    fun updateServerMode(newMode: ServerMode) {
        serverMode = newMode
        prefs.edit().putString(KEY_SERVER_MODE, newMode.id).apply()
        resolveActiveServer(reloadAfter = true, notifyIfSwitched = true)
    }

    fun updateRemoteDataSaver(enabled: Boolean) {
        remoteDataSaver = enabled
        prefs.edit().putBoolean(KEY_REMOTE_DATA_SAVER, enabled).apply()
    }

    fun updateDefaultReaderMode(mode: ReaderMode) {
        defaultReaderMode = mode
        prefs.edit().putString(KEY_READER_MODE, mode.id).apply()
    }

    fun updateInstantDeleteNoConfirm(enabled: Boolean) {
        instantDeleteNoConfirm = enabled
        prefs.edit().putBoolean(KEY_INSTANT_DELETE, enabled).apply()
    }

    fun updateGridColumns(cols: Int) {
        val c = cols.coerceIn(2, 3)
        gridColumns = c
        prefs.edit().putInt(KEY_GRID_COLUMNS, c).apply()
    }

    fun loadAll(refreshServer: Boolean = false) {
        loadJob?.cancel()
        loadJob = scope.launch {
            if (comics.isEmpty()) isLoading = true else isRefreshing = true
            errorMessage = null
            val url = serverUrl
            val tok = authTokenFor(url)
            val comicsDeferred = async { ComicApi.fetchComics(url, refresh = refreshServer, token = tok) }
            val stateDeferred = async { ComicApi.fetchState(url, token = tok) }

            var comicsResult = comicsDeferred.await()
            if (comicsResult.isFailure && serverMode == ServerMode.AUTO && !activeIsRemote && remoteUrl.isNotBlank()) {
                stateDeferred.cancel()
                activeIsRemote = true
                pagesCache.clear()
                showToast("内网不可达，已自动切换至远程地址")
                val rUrl = serverUrl
                val rTok = authTokenFor(rUrl)
                val rComicsDef = async { ComicApi.fetchComics(rUrl, refresh = refreshServer, token = rTok) }
                val rStateDef = async { ComicApi.fetchState(rUrl, token = rTok) }
                comicsResult = rComicsDef.await()
                val rStateRes = rStateDef.await()
                applyLoadResults(rUrl, refreshServer, comicsResult, rStateRes)
                isLoading = false
                isRefreshing = false
                return@launch
            }
            val stateResult = stateDeferred.await()
            applyLoadResults(url, refreshServer, comicsResult, stateResult)
            isLoading = false
            isRefreshing = false
        }
    }

    private fun applyLoadResults(
        url: String,
        refreshServer: Boolean,
        comicsResult: Result<ComicsResponse>,
        stateResult: Result<StateResponse>
    ) {
        var nextComics = comics
        var nextLikes = likes
        var nextFavorites = favorites
        var nextCustomTagsMap = customTagsMap
        var nextAllCustomTags = allCustomTags

        comicsResult.onSuccess { resp ->
            libraries = resp.libraries
            nextComics = resp.comics
            topTags = resp.topTags
            if (resp.allCustomTags.isNotEmpty()) {
                nextAllCustomTags = resp.allCustomTags.filterNot { it in hiddenCustomTags }
            }
            nextLikes = resp.comics.filter { it.isLiked }.map { it.rel }.toSet()
            nextFavorites = resp.comics.filter { it.isFavorited }.map { it.rel }.toSet()
            if (refreshServer) {
                pagesCache.clear()
                showToast("已刷新漫画库，共 ${resp.comics.size} 本")
            }
        }.onFailure { err ->
            errorMessage = "无法连接 $url：${err.message ?: "请检查网络与服务器地址"}"
        }

        stateResult.onSuccess { st ->
            nextLikes = st.likes
            nextFavorites = st.favorites
            nextCustomTagsMap = st.customTags
            if (st.allCustomTags.isNotEmpty()) {
                nextAllCustomTags = st.allCustomTags.filterNot { it in hiddenCustomTags }
            }
            history = st.history
            if (nextComics.isNotEmpty()) {
                val histPageMap = st.history.associate { it.rel to it.lastPage }
                nextComics = nextComics.map { c ->
                    c.copy(
                        isLiked = c.rel in st.likes,
                        isFavorited = c.rel in st.favorites,
                        customTags = st.customTags[c.rel] ?: c.customTags,
                        lastPage = histPageMap[c.rel] ?: c.lastPage
                    )
                }
            }
        }

        comics = nextComics
        likes = nextLikes
        favorites = nextFavorites
        customTagsMap = nextCustomTagsMap
        allCustomTags = nextAllCustomTags
    }

    fun refreshStateOnly() {
        scope.launch {
            val url = serverUrl
            ComicApi.fetchState(url, token = authTokenFor(url)).onSuccess { st ->
                likes = st.likes
                favorites = st.favorites
                customTagsMap = st.customTags
                if (st.allCustomTags.isNotEmpty()) {
                    allCustomTags = st.allCustomTags.filterNot { it in hiddenCustomTags }
                }
                history = st.history
            }
        }
    }

    suspend fun getPages(rel: String, forceRefresh: Boolean = false): Result<List<ComicPage>> {
        if (!forceRefresh) {
            pagesCache[rel]?.let { return Result.success(it) }
        }
        val url = serverUrl
        val res = ComicApi.fetchPages(url, rel, token = authTokenFor(url))
        res.onSuccess { pagesCache[rel] = it }
        return res
    }

    fun prefetchPagesMetadata(rel: String) {
        if (pagesCache.containsKey(rel)) return
        scope.launch {
            val url = serverUrl
            ComicApi.fetchPages(url, rel, token = authTokenFor(url)).onSuccess { pagesCache[rel] = it }
        }
    }

    fun isLiked(rel: String): Boolean = rel in likes

    fun isFavorited(rel: String): Boolean = rel in favorites

    fun customTagsFor(rel: String): List<String> =
        customTagsMap[rel] ?: comics.firstOrNull { it.rel == rel }?.customTags ?: emptyList()

    fun toggleLike(rel: String) {
        val nextVal = rel !in likes
        val prevLikes = likes
        likes = if (nextVal) likes + rel else likes - rel
        comics = comics.map { if (it.rel == rel) it.copy(isLiked = nextVal) else it }
        history = history.map { if (it.rel == rel) it.copy(isLiked = nextVal) else it }

        scope.launch {
            ComicApi.postLike(serverUrl, rel, nextVal, token = activeToken()).onFailure { err ->
                likes = prevLikes
                comics = comics.map { if (it.rel == rel) it.copy(isLiked = !nextVal) else it }
                history = history.map { if (it.rel == rel) it.copy(isLiked = !nextVal) else it }
                showToast("点赞失败: ${err.message}")
            }
        }
    }

    fun toggleFavorite(rel: String) {
        val nextVal = rel !in favorites
        val prevFavs = favorites
        favorites = if (nextVal) favorites + rel else favorites - rel
        comics = comics.map { if (it.rel == rel) it.copy(isFavorited = nextVal) else it }
        history = history.map { if (it.rel == rel) it.copy(isFavorited = nextVal) else it }

        scope.launch {
            ComicApi.postFavorite(serverUrl, rel, nextVal, token = activeToken()).onFailure { err ->
                favorites = prevFavs
                comics = comics.map { if (it.rel == rel) it.copy(isFavorited = !nextVal) else it }
                history = history.map { if (it.rel == rel) it.copy(isFavorited = !nextVal) else it }
                showToast("收藏失败: ${err.message}")
            }
        }
    }

    fun toggleCustomTag(rel: String, tag: String) {
        val cleanTag = tag.trim()
        if (cleanTag.isEmpty()) return
        val current = customTagsFor(rel)
        val nextVal = cleanTag !in current
        val nextList = if (nextVal) (current + cleanTag).distinct() else current - cleanTag
        val prevMap = customTagsMap

        customTagsMap = customTagsMap + (rel to nextList)
        if (nextVal) {
            if (cleanTag in hiddenCustomTags) {
                hiddenCustomTags = hiddenCustomTags - cleanTag
                prefs.edit().putStringSet(KEY_HIDDEN_CUSTOM_TAGS, hiddenCustomTags).apply()
            }
            if (cleanTag !in allCustomTags) {
                allCustomTags = allCustomTags + cleanTag
            }
        }
        comics = comics.map { if (it.rel == rel) it.copy(customTags = nextList) else it }

        scope.launch {
            ComicApi.postTag(serverUrl, rel, cleanTag, nextVal, token = activeToken()).onSuccess { serverTags ->
                if (serverTags.isNotEmpty() || !nextVal) {
                    customTagsMap = customTagsMap + (rel to serverTags)
                    comics = comics.map { if (it.rel == rel) it.copy(customTags = serverTags) else it }
                }
            }.onFailure { err ->
                customTagsMap = prevMap
                val restored = prevMap[rel] ?: emptyList()
                comics = comics.map { if (it.rel == rel) it.copy(customTags = restored) else it }
                showToast("标签更新失败: ${err.message}")
            }
        }
    }

    fun addCustomTag(tag: String, applyToRel: String? = null) {
        val clean = tag.trim()
        if (clean.isEmpty()) return
        if (clean in hiddenCustomTags) {
            hiddenCustomTags = hiddenCustomTags - clean
            prefs.edit().putStringSet(KEY_HIDDEN_CUSTOM_TAGS, hiddenCustomTags).apply()
        }
        scope.launch {
            ComicApi.postAddTag(serverUrl, clean, token = activeToken()).onSuccess { updatedAll ->
                val filtered = updatedAll.filterNot { it in hiddenCustomTags }
                allCustomTags = if (filtered.isNotEmpty()) filtered else (allCustomTags + clean).distinct()
                if (applyToRel != null && clean !in customTagsFor(applyToRel)) {
                    toggleCustomTag(applyToRel, clean)
                }
                showToast("已添加标签 #$clean")
            }.onFailure { err ->
                showToast("新增标签失败: ${err.message}")
            }
        }
    }

    fun deleteCustomTag(tag: String) {
        val clean = tag.trim()
        if (clean.isEmpty()) return
        val affectedRels = customTagsMap.entries
            .filter { (_, tags) -> clean in tags }
            .map { it.key }
        allCustomTags = allCustomTags.filterNot { it == clean }
        customTagsMap = customTagsMap.mapValues { (_, tags) -> tags.filterNot { it == clean } }
        comics = comics.map { c ->
            if (clean in c.customTags) c.copy(customTags = c.customTags.filterNot { it == clean })
            else c
        }
        hiddenCustomTags = hiddenCustomTags + clean
        prefs.edit().putStringSet(KEY_HIDDEN_CUSTOM_TAGS, hiddenCustomTags).apply()

        scope.launch {
            val url = serverUrl
            val tok = authTokenFor(url)
            ComicApi.postDeleteTag(url, clean, token = tok)
            affectedRels.forEach { rel ->
                ComicApi.postTag(url, rel, clean, value = false, token = tok)
            }
            showToast("已移除自定义标签 #$clean")
        }
    }

    fun markRead(comic: ComicItem, page: Int) {
        val safePage = page.coerceAtLeast(0)
        val nowSec = System.currentTimeMillis() / 1000.0
        comics = comics.map { if (it.rel == comic.rel) it.copy(lastPage = safePage) else it }

        val existing = history.firstOrNull { it.rel == comic.rel }
        val updatedEntry = if (existing != null) {
            existing.copy(lastReadAt = nowSec, lastPage = safePage, status = "active")
        } else {
            ReadHistoryItem(
                rel = comic.rel,
                id = comic.id,
                source = comic.source,
                title = comic.title,
                author = comic.author,
                tags = comic.allTags,
                pages = comic.pages,
                sizeMb = comic.sizeMb,
                thumbKey = comic.thumbKey,
                firstReadAt = nowSec,
                lastReadAt = nowSec,
                lastPage = safePage,
                status = "active",
                deletedAt = 0.0,
                deletedAtStr = "",
                isLiked = isLiked(comic.rel),
                isFavorited = isFavorited(comic.rel)
            )
        }
        history = listOf(updatedEntry) + history.filter { it.rel != comic.rel }

        scope.launch {
            ComicApi.postRead(serverUrl, comic.rel, safePage, token = activeToken())
        }
    }

    suspend fun deleteComic(comic: ComicItem): Result<Double> {
        val res = ComicApi.postDelete(serverUrl, comic.rel, token = activeToken())
        res.onSuccess { freedMb ->
            pagesCache.remove(comic.rel)
            comics = comics.filterNot { it.rel == comic.rel }
            val nowSec = System.currentTimeMillis() / 1000.0
            val existing = history.firstOrNull { it.rel == comic.rel }
            val deletedEntry = if (existing != null) {
                existing.copy(
                    status = "deleted_manual",
                    deletedAt = nowSec,
                    lastReadAt = maxOf(existing.lastReadAt, nowSec)
                )
            } else {
                ReadHistoryItem(
                    rel = comic.rel,
                    id = comic.id,
                    source = comic.source,
                    title = comic.title,
                    author = comic.author,
                    tags = comic.allTags,
                    pages = comic.pages,
                    sizeMb = comic.sizeMb,
                    thumbKey = comic.thumbKey,
                    firstReadAt = nowSec,
                    lastReadAt = nowSec,
                    lastPage = comic.lastPage.coerceAtLeast(0),
                    status = "deleted_manual",
                    deletedAt = nowSec,
                    deletedAtStr = "",
                    isLiked = isLiked(comic.rel),
                    isFavorited = isFavorited(comic.rel)
                )
            }
            history = listOf(deletedEntry) + history.filter { it.rel != comic.rel }
            val freedStr = if (freedMb > 0.0) String.format(java.util.Locale.US, "%.1f MB", freedMb)
            else comic.formattedSize
            showToast("已删除《${comic.title.take(14)}》释放 $freedStr")
        }.onFailure { err ->
            showToast("删除失败: ${err.message}")
        }
        return res
    }

    fun deleteHistoryItem(rel: String) {
        val prev = history
        history = history.filterNot { it.rel == rel }
        scope.launch {
            ComicApi.postHistoryDelete(serverUrl, rel = rel, token = activeToken()).onFailure { err ->
                history = prev
                showToast("删除记录失败: ${err.message}")
            }
        }
    }

    fun clearDeletedHistory() {
        val prev = history
        history = history.filterNot { it.isDeleted }
        scope.launch {
            ComicApi.postHistoryDelete(serverUrl, clearDeleted = true, token = activeToken()).onSuccess {
                showToast("已清空已删除的历史记录")
            }.onFailure { err ->
                history = prev
                showToast("清空失败: ${err.message}")
            }
        }
    }

    fun normalizeServerUrl(raw: String, fallback: String = DEFAULT_LAN_URL): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return fallback
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "http://$trimmed"
        }
    }

    fun normalizeOptionalUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }
}
