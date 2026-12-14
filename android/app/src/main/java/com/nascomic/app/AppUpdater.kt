package com.nascomic.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

@Immutable
data class AppUpdateInfo(
    val appId: String,
    val versionCode: Int,
    val versionName: String,
    val changelog: String,
    val sizeBytes: Long,
    val sha256: String,
    val downloadPath: String,
    val publishedAt: String
) {
    val formattedSize: String
        get() = if (sizeBytes > 0L) {
            String.format(Locale.US, "%.1f MB", sizeBytes / (1024.0 * 1024.0))
        } else {
            ""
        }
}

sealed interface UpdateDownloadState {
    data object Idle : UpdateDownloadState
    data class Downloading(val downloadedBytes: Long, val totalBytes: Long) : UpdateDownloadState
    data class ReadyToInstall(val apkFile: File) : UpdateDownloadState
    data class NeedsInstallPermission(val apkFile: File) : UpdateDownloadState
    data class Error(val message: String) : UpdateDownloadState
}

object AppUpdater {
    private const val UPDATES_DIR_NAME = "updates"
    private const val APK_TMP_NAME = "nascomic-update.apk.tmp"
    private const val APK_FINAL_NAME = "nascomic-update.apk"

    fun cleanupStaleUpdates(context: Context) {
        runCatching {
            val dir = File(context.cacheDir, UPDATES_DIR_NAME)
            if (dir.exists() && dir.isDirectory) {
                dir.listFiles()?.forEach { it.delete() }
            }
        }
    }

    suspend fun checkUpdate(baseUrl: String, token: String?): Result<AppUpdateInfo> =
        withContext(Dispatchers.IO) {
            if (baseUrl.isBlank()) {
                return@withContext Result.failure(IllegalStateException("未配置服务器地址"))
            }
            var conn: HttpURLConnection? = null
            try {
                val urlStr = "${baseUrl.trimEnd('/')}/api/app-update"
                conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8_000
                    readTimeout = 15_000
                    setRequestProperty("Accept", "application/json")
                    if (!token.isNullOrBlank()) {
                        setRequestProperty("Authorization", "Bearer $token")
                        setRequestProperty("X-Media-Token", token)
                    }
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.let {
                    BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() }
                } ?: ""
                if (code == 401) {
                    return@withContext Result.failure(IllegalStateException("访问认证失败 (401)，请检查 API Token"))
                }
                if (code !in 200..299) {
                    val err = runCatching { JSONObject(text).optString("error") }.getOrNull()
                    return@withContext Result.failure(
                        IllegalStateException(err?.takeIf { it.isNotBlank() } ?: "检查更新失败 (HTTP $code)")
                    )
                }
                val json = JSONObject(text)
                if (!json.optBoolean("ok", true)) {
                    return@withContext Result.failure(
                        IllegalStateException(json.optString("error", "暂无可用更新信息"))
                    )
                }
                Result.success(
                    AppUpdateInfo(
                        appId = json.optString("app_id", BuildConfig.APPLICATION_ID),
                        versionCode = json.optInt("version_code", 0),
                        versionName = json.optString("version_name", ""),
                        changelog = json.optString("changelog", ""),
                        sizeBytes = json.optLong("size_bytes", 0L),
                        sha256 = json.optString("sha256", "").trim().lowercase(Locale.ROOT),
                        downloadPath = json.optString("download_path", "/download-apk").ifBlank { "/download-apk" },
                        publishedAt = json.optString("published_at", "")
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Result.failure(e)
            } finally {
                conn?.disconnect()
            }
        }

    suspend fun downloadAndVerifyApk(
        context: Context,
        baseUrl: String,
        token: String?,
        info: AppUpdateInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, UPDATES_DIR_NAME).apply { mkdirs() }
        val tmpFile = File(updatesDir, APK_TMP_NAME)
        val finalFile = File(updatesDir, APK_FINAL_NAME)
        var conn: HttpURLConnection? = null
        try {
            if (tmpFile.exists()) tmpFile.delete()
            if (finalFile.exists()) finalFile.delete()

            val downloadUrl = if (info.downloadPath.startsWith("http://") || info.downloadPath.startsWith("https://")) {
                info.downloadPath
            } else {
                "${baseUrl.trimEnd('/')}/${info.downloadPath.trimStart('/')}"
            }

            conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                if (!token.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("X-Media-Token", token)
                }
            }
            val code = conn.responseCode
            if (code == 401) {
                return@withContext Result.failure(IllegalStateException("访问认证失败 (401)，无法下载更新包"))
            }
            if (code !in 200..299) {
                return@withContext Result.failure(IllegalStateException("下载失败 (HTTP $code)"))
            }

            val contentLen = conn.contentLengthLong
            val expectedTotal = when {
                info.sizeBytes > 0L -> info.sizeBytes
                contentLen > 0L -> contentLen
                else -> -1L
            }

            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastEmitMs = 0L
            onProgress(0L, expectedTotal)

            BufferedInputStream(conn.inputStream, 64 * 1024).use { input ->
                FileOutputStream(tmpFile).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        digest.update(buf, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmitMs >= 120L) {
                            lastEmitMs = now
                            onProgress(downloaded, expectedTotal)
                        }
                    }
                    output.flush()
                }
            }
            onProgress(downloaded, expectedTotal)

            if (downloaded <= 0L) {
                tmpFile.delete()
                return@withContext Result.failure(IllegalStateException("下载的安装包为空"))
            }
            if (info.sizeBytes > 0L && downloaded != info.sizeBytes) {
                tmpFile.delete()
                return@withContext Result.failure(
                    IllegalStateException("安装包大小校验失败（期望 ${info.sizeBytes}B，实际 ${downloaded}B）")
                )
            }
            if (info.sha256.isNotBlank()) {
                val actualHex = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actualHex.equals(info.sha256, ignoreCase = true)) {
                    tmpFile.delete()
                    return@withContext Result.failure(
                        IllegalStateException("安装包 SHA-256 校验不匹配，已中止安装")
                    )
                }
            }

            if (!tmpFile.renameTo(finalFile)) {
                tmpFile.copyTo(finalFile, overwrite = true)
                tmpFile.delete()
            }
            Result.success(finalFile)
        } catch (e: CancellationException) {
            tmpFile.delete()
            throw e
        } catch (e: Throwable) {
            tmpFile.delete()
            Result.failure(e)
        } finally {
            conn?.disconnect()
        }
    }

    fun canInstallPackages(context: Context): Boolean =
        runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(true)

    fun openUnknownSourcesSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    fun launchInstaller(context: Context, apkFile: File): Result<Unit> = runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

@Composable
fun AppUpdateDialog(
    info: AppUpdateInfo,
    downloadState: UpdateDownloadState,
    onStartDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onOpenPermissionSettings: () -> Unit,
    onContinueInstall: () -> Unit,
    onSkipVersion: () -> Unit,
    onDismiss: () -> Unit
) {
    val isDownloading = downloadState is UpdateDownloadState.Downloading
    AlertDialog(
        onDismissRequest = {
            if (!isDownloading) onDismiss()
        },
        containerColor = CardBg,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        icon = {
            Icon(
                imageVector = when (downloadState) {
                    is UpdateDownloadState.ReadyToInstall -> Icons.Default.CheckCircle
                    is UpdateDownloadState.NeedsInstallPermission -> Icons.Default.Security
                    else -> Icons.Default.SystemUpdate
                },
                contentDescription = null,
                tint = when (downloadState) {
                    is UpdateDownloadState.ReadyToInstall -> SuccessGreen
                    is UpdateDownloadState.NeedsInstallPermission -> FavGold
                    else -> BiliPink
                },
                modifier = Modifier.size(30.dp)
            )
        },
        title = {
            Text(
                text = "发现新版本 v${info.versionName}",
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = BiliPink.copy(alpha = 0.16f),
                        border = BorderStroke(0.8.dp, BiliPink.copy(alpha = 0.5f))
                    ) {
                        Text(
                            text = "v${BuildConfig.VERSION_NAME} → v${info.versionName}",
                            fontSize = 11.5.sp,
                            color = BiliPink,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    if (info.formattedSize.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = ElevatedBg
                        ) {
                            Text(
                                text = info.formattedSize,
                                fontSize = 11.5.sp,
                                color = TextSecondary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }

                if (info.publishedAt.isNotBlank()) {
                    Text(
                        text = "发布时间：${info.publishedAt.take(16).replace("T", " ")}",
                        fontSize = 11.5.sp,
                        color = TextMuted
                    )
                }

                if (info.changelog.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 160.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(ElevatedBg)
                            .verticalScroll(rememberScrollState())
                            .padding(10.dp)
                    ) {
                        Text(
                            text = info.changelog,
                            fontSize = 12.5.sp,
                            color = TextPrimary,
                            lineHeight = 19.sp
                        )
                    }
                }

                when (downloadState) {
                    is UpdateDownloadState.Downloading -> {
                        val total = downloadState.totalBytes
                        val downloaded = downloadState.downloadedBytes
                        val fraction = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                        val pct = (fraction * 100f).toInt()
                        val dlMb = downloaded / (1024.0 * 1024.0)
                        val totMb = if (total > 0L) total / (1024.0 * 1024.0) else 0.0

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (total > 0L) {
                                LinearProgressIndicator(
                                    progress = { fraction },
                                    color = BiliPink,
                                    trackColor = ElevatedBg,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                )
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "正在下载 %.1f / %.1f MB (%d%%) · 下载后自动校验 SHA-256",
                                        dlMb, totMb, pct
                                    ),
                                    fontSize = 11.5.sp,
                                    color = TagCyan
                                )
                            } else {
                                LinearProgressIndicator(
                                    color = BiliPink,
                                    trackColor = ElevatedBg,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                )
                                Text(
                                    text = String.format(Locale.US, "已下载 %.1f MB...", dlMb),
                                    fontSize = 11.5.sp,
                                    color = TagCyan
                                )
                            }
                        }
                    }

                    is UpdateDownloadState.NeedsInstallPermission -> {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = FavGold.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, FavGold.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "安装包已就绪并通过 SHA-256 校验。请先开启「允许来自此来源的应用」权限，返回后点击「继续安装」即可升级。",
                                fontSize = 12.sp,
                                color = FavGold,
                                lineHeight = 18.sp,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }

                    is UpdateDownloadState.ReadyToInstall -> {
                        Text(
                            text = "✓ 安装包已下载并通过 SHA-256 校验，点击下方按钮立即覆盖升级。",
                            fontSize = 12.sp,
                            color = SuccessGreen,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    is UpdateDownloadState.Error -> {
                        Text(
                            text = downloadState.message,
                            fontSize = 12.sp,
                            color = DangerRed
                        )
                    }

                    UpdateDownloadState.Idle -> Unit
                }
            }
        },
        confirmButton = {
            when (downloadState) {
                is UpdateDownloadState.Downloading -> {
                    OutlinedButton(
                        onClick = onCancelDownload,
                        border = BorderStroke(1.dp, DangerRed),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.heightIn(min = 40.dp)
                    ) {
                        Text("取消下载", color = DangerRed, maxLines = 1, softWrap = false)
                    }
                }

                is UpdateDownloadState.NeedsInstallPermission -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onOpenPermissionSettings,
                            border = BorderStroke(1.dp, FavGold),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                            modifier = Modifier.heightIn(min = 40.dp)
                        ) {
                            Text("开启权限", color = FavGold, fontSize = 12.5.sp, maxLines = 1, softWrap = false)
                        }
                        Button(
                            onClick = onContinueInstall,
                            colors = ButtonDefaults.buttonColors(containerColor = BiliPink, contentColor = Color.White),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier.heightIn(min = 40.dp)
                        ) {
                            Text("继续安装", fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                        }
                    }
                }

                is UpdateDownloadState.ReadyToInstall -> {
                    Button(
                        onClick = onContinueInstall,
                        colors = ButtonDefaults.buttonColors(containerColor = SuccessGreen, contentColor = DarkBg),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.heightIn(min = 40.dp)
                    ) {
                        Text("立即安装", fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                    }
                }

                else -> {
                    Button(
                        onClick = onStartDownload,
                        colors = ButtonDefaults.buttonColors(containerColor = BiliPink, contentColor = Color.White),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.heightIn(min = 40.dp)
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("立即更新", fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                    }
                }
            }
        },
        dismissButton = {
            if (!isDownloading) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (downloadState is UpdateDownloadState.Idle || downloadState is UpdateDownloadState.Error) {
                        TextButton(
                            onClick = onSkipVersion,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text("忽略此版", color = TextMuted, fontSize = 12.5.sp, maxLines = 1, softWrap = false)
                        }
                    }
                    TextButton(
                        onClick = onDismiss,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Text("稍后", color = TextSecondary, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    )
}
