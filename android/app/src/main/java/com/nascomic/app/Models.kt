package com.nascomic.app

import androidx.compose.runtime.Immutable
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Immutable
data class ComicLibrary(
    val id: String,
    val name: String,
    val readonly: Boolean = false,
    val seriesMode: Boolean = false
)

@Immutable
data class ComicItem(
    val rel: String,
    val id: String,
    val source: String,
    val sourceName: String = "",
    val readonly: Boolean = false,
    val title: String,
    val author: String,
    val series: String = "",
    val tags: List<String>,
    val customTags: List<String>,
    val pages: Int,
    val sizeMb: Double,
    val mtime: Double,
    val date: String,
    val thumbKey: String,
    val isLiked: Boolean,
    val isFavorited: Boolean,
    val lastPage: Int
) {
    val displaySeries: String
        get() = series.ifBlank {
            val sub = rel.removePrefix("$source/")
            if ('/' in sub) sub.substringBefore('/').trim() else author
        }

    val sourceLabel: String
        get() = sourceName.ifBlank { source.ifBlank { "漫画" } }

    val sourceShort: String
        get() = sourceLabel.take(4)

    val allTags: List<String>
        get() = (customTags + tags).distinct()

    fun coverUrl(baseUrl: String): String {
        if (thumbKey.isBlank()) return ""
        return "${baseUrl.trimEnd('/')}/cover/$thumbKey.jpg"
    }

    val formattedSize: String
        get() = when {
            sizeMb >= 1024.0 -> String.format(Locale.US, "%.2fGB", sizeMb / 1024.0)
            sizeMb >= 100.0 -> String.format(Locale.US, "%.0fMB", sizeMb)
            else -> String.format(Locale.US, "%.1fMB", sizeMb)
        }
}

@Immutable
data class TagCount(
    val tag: String,
    val count: Int
)

@Immutable
data class ComicPage(
    val index: Int,
    val name: String,
    val url: String
) {
    fun resolvedUrl(baseUrl: String, rel: String, width: Int? = null): String {
        val base = baseUrl.trimEnd('/')
        val raw = if (url.isNotBlank()) {
            if (url.startsWith("http://") || url.startsWith("https://")) url
            else "$base/${url.trimStart('/')}"
        } else {
            "$base/page/$index?rel=${encodeQueryValue(rel)}"
        }
        if (width == null || width <= 0) {
            return raw
        }
        return if (raw.contains("w=")) raw
        else if (raw.contains("?")) "$raw&w=$width" else "$raw?w=$width"
    }
}

@Immutable
data class ReadHistoryItem(
    val rel: String,
    val id: String,
    val source: String,
    val title: String,
    val author: String,
    val tags: List<String>,
    val pages: Int,
    val sizeMb: Double,
    val thumbKey: String,
    val firstReadAt: Double,
    val lastReadAt: Double,
    val lastPage: Int,
    val status: String,
    val deletedAt: Double,
    val deletedAtStr: String,
    val isLiked: Boolean,
    val isFavorited: Boolean
) {
    val isDeleted: Boolean
        get() = status.startsWith("deleted", ignoreCase = true)

    val sourceShort: String
        get() = source.ifBlank { "漫画" }.take(6)

    fun coverUrl(baseUrl: String): String {
        if (thumbKey.isBlank()) return ""
        return "${baseUrl.trimEnd('/')}/cover/$thumbKey.jpg"
    }

    val deletedDateLabel: String
        get() {
            if (deletedAt > 0.0) return formatEpochDate(deletedAt)
            if (deletedAtStr.isNotBlank()) return deletedAtStr.take(10)
            return ""
        }

    val lastReadLabel: String
        get() = if (lastReadAt > 0.0) formatEpochDateTime(lastReadAt) else ""
}

data class ComicsResponse(
    val libraries: List<ComicLibrary>,
    val comics: List<ComicItem>,
    val topTags: List<TagCount>,
    val allCustomTags: List<String>
)

data class StateResponse(
    val likes: Set<String>,
    val favorites: Set<String>,
    val customTags: Map<String, List<String>>,
    val allCustomTags: List<String>,
    val history: List<ReadHistoryItem>
)

data class PingResult(
    val ok: Boolean,
    val latencyMs: Long,
    val comicCount: Int,
    val message: String
)

data class DualPingResult(
    val lan: PingResult,
    val remote: PingResult?
)

enum class ServerMode(val id: String, val label: String) {
    AUTO("auto", "自动切换"),
    LAN("lan", "仅内网"),
    REMOTE("remote", "仅远程");

    companion object {
        fun fromId(raw: String?): ServerMode =
            entries.firstOrNull { it.id == raw } ?: AUTO
    }
}

enum class LibraryTabKind {
    ALL,
    LIBRARY,
    LIKED,
    FAVORITED
}

@Immutable
data class LibraryTab(
    val id: String,
    val label: String,
    val kind: LibraryTabKind,
    val readonly: Boolean = false,
    val seriesMode: Boolean = false
) {
    companion object {
        const val ID_ALL = "all"
        const val ID_LIKED = "liked"
        const val ID_FAVORITED = "favorited"
    }
}

enum class SortMode(val label: String) {
    NEWEST("最新"),
    RANDOM("随机"),
    FEWEST_PAGES("页数少"),
    LARGEST("最大")
}

enum class ReaderMode(val id: String, val label: String) {
    VERTICAL("vertical", "条漫竖滑"),
    HORIZONTAL("horizontal", "翻页横滑")
}

enum class HistoryFilter(val label: String) {
    ALL("全部"),
    ACTIVE("在库"),
    DELETED("已删除")
}

fun encodeQueryValue(value: String): String =
    URLEncoder.encode(value, "UTF-8").replace("+", "%20")

fun formatEpochDate(epochSec: Double): String {
    if (epochSec <= 0.0) return ""
    val millis = if (epochSec > 1e12) epochSec.toLong() else (epochSec * 1000.0).toLong()
    return SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(millis))
}

fun formatEpochDateTime(epochSec: Double): String {
    if (epochSec <= 0.0) return ""
    val millis = if (epochSec > 1e12) epochSec.toLong() else (epochSec * 1000.0).toLong()
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(millis))
}

/**
 * Natural alphanumeric comparison so volumes sort Vol 1, Vol 2, ..., Vol 10, Vol 42.
 */
fun naturalCompare(a: String, b: String): Int {
    var i = 0
    var j = 0
    val na = a.length
    val nb = b.length
    while (i < na && j < nb) {
        val ca = a[i]
        val cb = b[j]
        if (ca.isDigit() && cb.isDigit()) {
            var iEnd = i
            while (iEnd < na && a[iEnd].isDigit()) iEnd++
            var jEnd = j
            while (jEnd < nb && b[jEnd].isDigit()) jEnd++

            val numA = a.substring(i, iEnd).trimStart('0')
            val numB = b.substring(j, jEnd).trimStart('0')
            if (numA.length != numB.length) return numA.length.compareTo(numB.length)
            val cmp = numA.compareTo(numB)
            if (cmp != 0) return cmp
            val rawLenCmp = (iEnd - i).compareTo(jEnd - j)
            if (rawLenCmp != 0) return rawLenCmp
            i = iEnd
            j = jEnd
        } else {
            val cmp = ca.lowercaseChar().compareTo(cb.lowercaseChar())
            if (cmp != 0) return cmp
            i++
            j++
        }
    }
    return na.compareTo(nb)
}
