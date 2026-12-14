package com.nascomic.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

private inline fun <T> safeCatching(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}

object ComicApi {
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 25_000
    private const val REFRESH_READ_TIMEOUT_MS = 60_000

    private fun applyAuthHeaders(conn: HttpURLConnection, token: String?) {
        if (!token.isNullOrBlank()) {
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("X-Media-Token", token)
        }
    }

    suspend fun probeHead(
        baseUrl: String,
        timeoutMs: Int = 1_500,
        token: String? = null
    ): Pair<Boolean, Long> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank()) return@withContext (false to 0L)
        val start = System.currentTimeMillis()
        var conn: HttpURLConnection? = null
        try {
            val urlStr = "${baseUrl.trimEnd('/')}/api/comics"
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                applyAuthHeaders(this, token)
            }
            val code = conn.responseCode
            val elapsed = System.currentTimeMillis() - start
            (code in 200..299) to elapsed
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            false to (System.currentTimeMillis() - start)
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun fetchComics(
        baseUrl: String,
        refresh: Boolean = false,
        token: String? = null
    ): Result<ComicsResponse> =
        withContext(Dispatchers.IO) {
            safeCatching {
                val query = if (refresh) "?refresh=1" else ""
                val url = "${baseUrl.trimEnd('/')}/api/comics$query"
                val timeout = if (refresh) REFRESH_READ_TIMEOUT_MS else READ_TIMEOUT_MS
                val json = httpGetJson(url, timeout, token)
                if (!json.optBoolean("ok", true)) {
                    throw IllegalStateException(json.optString("error", "获取漫画列表失败"))
                }

                val libsArr = json.optJSONArray("libraries")
                val parsedLibs = ArrayList<ComicLibrary>()
                if (libsArr != null) {
                    for (i in 0 until libsArr.length()) {
                        val o = libsArr.optJSONObject(i) ?: continue
                        val id = o.optString("id").trim()
                        if (id.isNotEmpty()) {
                            parsedLibs.add(
                                ComicLibrary(
                                    id = id,
                                    name = o.optString("name", id).ifBlank { id },
                                    readonly = o.optBoolean("readonly", false),
                                    seriesMode = o.optBoolean("series_mode", false)
                                )
                            )
                        }
                    }
                }
                val libNameMap = parsedLibs.associate { it.id to it.name }
                val libRoMap = parsedLibs.associate { it.id to it.readonly }

                val comicsArr = json.optJSONArray("comics") ?: JSONArray()
                val comics = ArrayList<ComicItem>(comicsArr.length())
                for (i in 0 until comicsArr.length()) {
                    val o = comicsArr.optJSONObject(i) ?: continue
                    comics.add(parseComicItem(o, libNameMap, libRoMap))
                }

                val libraries = if (parsedLibs.isNotEmpty()) {
                    parsedLibs
                } else {
                    comics.map { it.source }.distinct().filter { it.isNotBlank() }.map { src ->
                        val sample = comics.firstOrNull { it.source == src }
                        ComicLibrary(
                            id = src,
                            name = sample?.sourceName?.ifBlank { src } ?: src,
                            readonly = sample?.readonly ?: false
                        )
                    }
                }

                val topArr = json.optJSONArray("top_tags") ?: JSONArray()
                val topTags = ArrayList<TagCount>(topArr.length())
                for (i in 0 until topArr.length()) {
                    val o = topArr.optJSONObject(i) ?: continue
                    val tag = o.optString("tag").trim()
                    if (tag.isNotEmpty()) {
                        topTags.add(TagCount(tag = tag, count = o.optInt("count", 0)))
                    }
                }
                val allCustomTags = parseStringList(json.optJSONArray("all_custom_tags"))
                ComicsResponse(
                    libraries = libraries,
                    comics = comics,
                    topTags = topTags,
                    allCustomTags = allCustomTags
                )
            }
        }

    suspend fun fetchState(baseUrl: String, token: String? = null): Result<StateResponse> =
        withContext(Dispatchers.IO) {
            safeCatching {
                val url = "${baseUrl.trimEnd('/')}/api/state"
                val json = httpGetJson(url, READ_TIMEOUT_MS, token)
                if (!json.optBoolean("ok", true)) {
                    throw IllegalStateException(json.optString("error", "获取状态失败"))
                }
                val likes = parseStringList(json.optJSONArray("likes")).toSet()
                val favorites = parseStringList(json.optJSONArray("favorites")).toSet()
                val allCustomTags = parseStringList(json.optJSONArray("all_custom_tags"))
                val customTagsMap = mutableMapOf<String, List<String>>()
                val ctObj = json.optJSONObject("custom_tags")
                if (ctObj != null) {
                    val keys = ctObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        customTagsMap[k] = parseStringList(ctObj.optJSONArray(k))
                    }
                }
                val histArr = json.optJSONArray("history") ?: JSONArray()
                val history = ArrayList<ReadHistoryItem>(histArr.length())
                for (i in 0 until histArr.length()) {
                    val o = histArr.optJSONObject(i) ?: continue
                    history.add(parseHistoryItem(o))
                }
                StateResponse(
                    likes = likes,
                    favorites = favorites,
                    customTags = customTagsMap,
                    allCustomTags = allCustomTags,
                    history = history
                )
            }
        }

    suspend fun fetchPages(
        baseUrl: String,
        rel: String,
        token: String? = null
    ): Result<List<ComicPage>> =
        withContext(Dispatchers.IO) {
            safeCatching {
                val url = "${baseUrl.trimEnd('/')}/api/pages?rel=${encodeQueryValue(rel)}"
                val json = httpGetJson(url, READ_TIMEOUT_MS, token)
                if (!json.optBoolean("ok", true)) {
                    throw IllegalStateException(json.optString("error", "加载漫画页面失败"))
                }
                val arr = json.optJSONArray("pages") ?: JSONArray()
                val pages = ArrayList<ComicPage>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    pages.add(
                        ComicPage(
                            index = o.optInt("index", i),
                            name = o.optString("name", "page_${i + 1}"),
                            url = o.optString("url", "")
                        )
                    )
                }
                pages
            }
        }

    suspend fun postRead(
        baseUrl: String,
        rel: String,
        page: Int,
        token: String? = null
    ): Result<Unit> =
        withContext(Dispatchers.IO) {
            safeCatching {
                val body = JSONObject().apply {
                    put("rel", rel)
                    put("page", page.coerceAtLeast(0))
                }
                val json = httpPostJson("${baseUrl.trimEnd('/')}/api/read", body, token)
                if (!json.optBoolean("ok", true)) {
                    throw IllegalStateException(json.optString("error", "记录阅读进度失败"))
                }
            }
        }

    suspend fun postLike(
        baseUrl: String,
        rel: String,
        value: Boolean,
        token: String? = null
    ): Result<Boolean> =
        withContext(Dispatchers.IO) {
            safeCatching {
                val body = JSONObject().apply {
                    put("rel", rel)
                    put("value", value)
                }
                val json = httpPostJson("${baseUrl.trimEnd('/')}/api/like", body, token)
                if (!json.optBoolean("ok", true)) {
                    throw IllegalStateException(json.optString("error", "点赞失败"))
                }
                json.optBoolean("liked", value)
            }
        }

    suspend fun postFavorite(
        baseUrl: String,
        rel: String,
        value: Boolean,
        token: String? = null
    ): Result<Boolean> =
        withContext(Dispatchers.IO) {
            safeCatching {
                val body = JSONObject().apply {
                    put("rel", rel)
                    put("value", value)
                }
                val json = httpPostJson("${baseUrl.trimEnd('/')}/api/favorite", body, token)
                if (!json.optBoolean("ok", true)) {
                    throw IllegalStateException(json.optString("error", "收藏失败"))
                }
                json.optBoolean("favorited", value)
            }
        }

    suspend fun postTag(
        baseUrl: String,
        rel: String,
        tag: String,
        value: Boolean,
        token: String? = null
    ): Result<List<String>> =
        withContext(Dispatchers.IO) {
            safeCatching {
                val body = JSONObject().apply {
                    put("rel", rel)
                    put("tag", tag)
                    put("value", value)
                }
                val json = httpPostJson("${baseUrl.trimEnd('/')}/api/tag", body, token)
                if (!json.optBoolean("ok", true)) {
                    throw IllegalStateException(json.optString("error", "更新标签失败"))
                }
                parseStringList(json.optJSONArray("tags"))
            }
        }

    suspend fun postAddTag(
        baseUrl: String,
        tag: String,
        token: String? = null
    ): Result<List<String>> =
        withContext(Dispatchers.IO) {
            safeCatching {
                val body = JSONObject().apply { put("tag", tag) }
                val json = httpPostJson("${baseUrl.trimEnd('/')}/api/tags/add", body, token)
                if (!json.optBoolean("ok", true)) {
                    throw IllegalStateException(json.optString("error", "新增标签失败"))
                }
                parseStringList(json.optJSONArray("all_custom_tags"))
            }
        }

    suspend fun postDeleteTag(
        baseUrl: String,
        tag: String,
        token: String? = null
    ): Result<List<String>> =
        withContext(Dispatchers.IO) {
            safeCatching {
                val body = JSONObject().apply { put("tag", tag) }
                val json = httpPostJson("${baseUrl.trimEnd('/')}/api/tags/delete", body, token)
                if (!json.optBoolean("ok", true)) {
                    throw IllegalStateException(json.optString("error", "删除标签失败"))
                }
                parseStringList(json.optJSONArray("all_custom_tags"))
            }
        }

    suspend fun postDelete(
        baseUrl: String,
        rel: String,
        token: String? = null
    ): Result<Double> =
        withContext(Dispatchers.IO) {
            safeCatching {
                val body = JSONObject().apply { put("rel", rel) }
                val json = httpPostJson("${baseUrl.trimEnd('/')}/api/delete", body, token)
                if (!json.optBoolean("ok", false)) {
                    throw IllegalStateException(json.optString("error", "删除漫画失败"))
                }
                json.optDouble("freed_mb", 0.0)
            }
        }

    suspend fun postHistoryDelete(
        baseUrl: String,
        rel: String? = null,
        clearDeleted: Boolean = false,
        token: String? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {
        safeCatching {
            val body = JSONObject().apply {
                if (clearDeleted) {
                    put("clear_deleted", true)
                } else if (rel != null) {
                    put("rel", rel)
                }
            }
            val json = httpPostJson("${baseUrl.trimEnd('/')}/api/history/delete", body, token)
            if (!json.optBoolean("ok", true)) {
                throw IllegalStateException(json.optString("error", "删除历史失败"))
            }
        }
    }

    suspend fun pingServer(baseUrl: String, token: String? = null): PingResult =
        withContext(Dispatchers.IO) {
            if (baseUrl.isBlank()) {
                return@withContext PingResult(false, 0L, 0, "未配置地址")
            }
            val start = System.currentTimeMillis()
            try {
                val res = fetchComics(baseUrl, refresh = false, token = token).getOrThrow()
                val latency = System.currentTimeMillis() - start
                PingResult(
                    ok = true,
                    latencyMs = latency,
                    comicCount = res.comics.size,
                    message = "连接成功 · ${latency}ms · 共 ${res.comics.size} 本"
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val latency = System.currentTimeMillis() - start
                PingResult(
                    ok = false,
                    latencyMs = latency,
                    comicCount = 0,
                    message = "失败: ${e.message ?: "无法访问"}"
                )
            }
        }

    private fun parseComicItem(
        o: JSONObject,
        libNameMap: Map<String, String>,
        libRoMap: Map<String, Boolean>
    ): ComicItem {
        val lastPageRaw = if (o.isNull("last_page")) -1 else o.optInt("last_page", -1)
        val source = o.optString("source")
        val sourceName = o.optString("source_name", "").ifBlank { libNameMap[source] ?: source }
        val readonly = if (o.has("readonly")) o.optBoolean("readonly", false) else (libRoMap[source] ?: false)
        return ComicItem(
            rel = o.optString("rel"),
            id = o.optString("id"),
            source = source,
            sourceName = sourceName,
            readonly = readonly,
            title = o.optString("title").ifBlank { o.optString("rel") },
            author = o.optString("author"),
            series = o.optString("series", ""),
            tags = parseStringList(o.optJSONArray("tags")),
            customTags = parseStringList(o.optJSONArray("custom_tags")),
            pages = o.optInt("pages", 0),
            sizeMb = o.optDouble("size_mb", 0.0),
            mtime = o.optDouble("mtime", 0.0),
            date = o.optString("date"),
            thumbKey = o.optString("thumb_key"),
            isLiked = o.optBoolean("is_liked", false),
            isFavorited = o.optBoolean("is_favorited", false),
            lastPage = lastPageRaw
        )
    }

    private fun parseHistoryItem(o: JSONObject): ReadHistoryItem {
        val deletedAtNum = o.optDouble("deleted_at", 0.0).let { if (it.isNaN()) 0.0 else it }
        val deletedAtStr = if (deletedAtNum == 0.0 && !o.isNull("deleted_at")) {
            o.optString("deleted_at", "")
        } else {
            ""
        }
        return ReadHistoryItem(
            rel = o.optString("rel"),
            id = o.optString("id"),
            source = o.optString("source"),
            title = o.optString("title").ifBlank { o.optString("rel") },
            author = o.optString("author"),
            tags = parseStringList(o.optJSONArray("tags")),
            pages = o.optInt("pages", 0),
            sizeMb = o.optDouble("size_mb", 0.0),
            thumbKey = o.optString("thumb_key"),
            firstReadAt = o.optDouble("first_read_at", 0.0).let { if (it.isNaN()) 0.0 else it },
            lastReadAt = o.optDouble("last_read_at", 0.0).let { if (it.isNaN()) 0.0 else it },
            lastPage = if (o.isNull("last_page")) 0 else o.optInt("last_page", 0),
            status = o.optString("status", "active"),
            deletedAt = deletedAtNum,
            deletedAtStr = deletedAtStr,
            isLiked = o.optBoolean("is_liked", false),
            isFavorited = o.optBoolean("is_favorited", false)
        )
    }

    private fun parseStringList(arr: JSONArray?): List<String> {
        if (arr == null || arr.length() == 0) return emptyList()
        val list = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optString(i).trim()
            if (s.isNotEmpty()) list.add(s)
        }
        return list
    }

    private fun httpGetJson(urlStr: String, readTimeoutMs: Int, token: String?): JSONObject {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = readTimeoutMs
            setRequestProperty("Accept", "application/json")
            applyAuthHeaders(this, token)
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() } } ?: ""
            if (code == 401) {
                throw IllegalStateException("访问认证失败 (401)，请检查「我的 → 服务器与设置」中的 API Token")
            }
            if (code !in 200..299) {
                val errMsg = runCatching { JSONObject(text).optString("error") }.getOrNull()
                throw IllegalStateException(errMsg?.takeIf { it.isNotBlank() } ?: "HTTP $code")
            }
            if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPostJson(urlStr: String, body: JSONObject, token: String?): JSONObject {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            applyAuthHeaders(this, token)
        }
        return try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(body.toString())
                writer.flush()
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() } } ?: ""
            if (code == 401) {
                throw IllegalStateException("访问认证失败 (401)，请检查 API Token")
            }
            if (code !in 200..299) {
                val errMsg = runCatching { JSONObject(text).optString("error") }.getOrNull()
                throw IllegalStateException(errMsg?.takeIf { it.isNotBlank() } ?: "HTTP $code")
            }
            if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }
}
