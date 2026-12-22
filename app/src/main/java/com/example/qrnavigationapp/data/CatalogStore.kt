package com.example.qrnavigationapp.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class CatalogStore(context: Context, private val session: SessionStore) {

    private val appContext = context.applicationContext
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val materialsDir = File(appContext.filesDir, "materials").apply { mkdirs() }
    private val catalogFile = File(appContext.filesDir, "catalog.json")
    private val legacyViewedFile = File(appContext.filesDir, "viewed.json")
    private val downloadLocks = HashMap<String, Any>()

    private val _labs = MutableStateFlow(loadLocalCatalog())
    val labs: StateFlow<List<Lab>> = _labs

    private val _viewed = MutableStateFlow(loadViewed())
    val viewed: StateFlow<Map<String, Long>> = _viewed

    private val _sync = MutableStateFlow<SyncState>(SyncState.Idle)
    val sync: StateFlow<SyncState> = _sync

    fun pdfFile(id: String): File = File(materialsDir, "$id.pdf")

    fun textFile(id: String): File = File(materialsDir, "$id.txt")

    fun labById(id: String): Lab? = _labs.value.firstOrNull { it.id == id }

    fun refreshViewed() {
        _viewed.value = loadViewed()
    }

    fun markViewed(id: String) {
        val account = currentAccountKey() ?: return
        val map = _viewed.value.toMutableMap()
        map[id] = System.currentTimeMillis()
        _viewed.value = map
        runCatching { viewedFileFor(account).writeText(JSONObject(map).toString()) }
    }

    fun registerUrl(url: String): Lab {
        val normalized = url.trim().substringBefore('#')
        val id = sha1(normalized).take(8)
        _labs.value.firstOrNull { it.id == id }?.let { return it }

        val lab = Lab(
            id = id,
            title = titleFromUrl(normalized),
            url = normalized,
            version = "",
            hasText = false,
            textVersion = null
        )
        val updated = _labs.value + lab
        _labs.value = updated
        persist(updated)
        return lab
    }

    fun rename(id: String, newTitle: String) {
        val title = newTitle.trim()
        if (title.isEmpty()) return
        val updated = _labs.value.map { if (it.id == id) it.copy(title = title) else it }
        _labs.value = updated
        persist(updated)
    }

    suspend fun sync() = withContext(Dispatchers.IO) {
        if (_sync.value is SyncState.Running) return@withContext
        _sync.value = SyncState.Running
        try {
            for (lab in _labs.value) {
                runCatching { ensureDownloaded(lab) }
            }
            _sync.value = SyncState.Success
        } catch (e: Exception) {
            _sync.value = SyncState.Error(e.message ?: "Ошибка синхронизации")
        }
    }

    fun ensureDownloaded(lab: Lab) {
        val url = lab.url ?: return
        val lock = synchronized(downloadLocks) { downloadLocks.getOrPut(lab.id) { Any() } }
        synchronized(lock) {
            var current = lab

            val pdf = pdfFile(lab.id)
            val pdfRemote = remoteVersion(url)
            val pdfNeedsDownload = when {
                pdfRemote is Remote.Absent -> false
                !pdf.exists() -> true
                pdfRemote is Remote.Known && pdfRemote.value != current.version -> true
                else -> false
            }
            if (pdfNeedsDownload) {
                val version = download(url, pdf)
                current = current.copy(version = version)
            }

            val textUrl = textUrlOf(url)
            if (textUrl != null) {
                val txt = textFile(lab.id)
                val txtRemote = remoteVersion(textUrl)
                when (txtRemote) {
                    is Remote.Absent -> {
                        if (txt.exists()) txt.delete()
                        if (current.hasText || current.textVersion != "absent") {
                            current = current.copy(hasText = false, textVersion = "absent")
                        }
                    }
                    is Remote.Known -> {
                        val stored = current.textVersion
                        if (!txt.exists() || stored == null ||
                            (stored != "absent" && stored != txtRemote.value)
                        ) {
                            val tv = download(textUrl, txt)
                            current = current.copy(
                                textVersion = tv,
                                hasText = txt.exists() && txt.length() > 0
                            )
                        }
                    }
                    is Remote.Unknown -> {
                        if (!txt.exists() && current.textVersion != "absent") {
                            runCatching {
                                val tv = download(textUrl, txt)
                                current = current.copy(
                                    textVersion = tv,
                                    hasText = txt.exists() && txt.length() > 0
                                )
                            }
                        }
                    }
                }
            }

            if (current !== lab) {
                val updated = _labs.value.map { if (it.id == lab.id) current else it }
                _labs.value = updated
                persist(updated)
            }
        }
    }


    private sealed interface Remote {
        data class Known(val value: String) : Remote
        data object Absent : Remote
        data object Unknown : Remote
    }

    private fun remoteVersion(url: String): Remote = try {
        http.newCall(Request.Builder().url(url).head().build()).execute().use { resp ->
            when {
                resp.code == 404 || resp.code == 410 -> Remote.Absent
                resp.isSuccessful -> Remote.Known(headerVersion(resp) ?: "unknown")
                else -> Remote.Unknown
            }
        }
    } catch (e: Exception) {
        Remote.Unknown
    }

    private fun download(url: String, dest: File): String {
        val resp = http.newCall(Request.Builder().url(url).build()).execute()
        resp.use {
            if (resp.code == 404 || resp.code == 410) {
                throw IOException("Файл не найден на хранилище")
            }
            if (!resp.isSuccessful) throw IOException("Ошибка загрузки (код ${resp.code})")
            val bytes = resp.body?.bytes() ?: throw IOException("Пустой файл")
            val version = headerVersion(resp) ?: "unknown"
            writeFile(dest, bytes)
            return version
        }
    }

    private fun headerVersion(resp: Response): String? =
        resp.header("Last-Modified")
            ?: resp.header("ETag")
            ?: resp.header("Content-Length")?.let { "len:$it" }

    private fun writeFile(dest: File, bytes: ByteArray) {
        val tmp = File(dest.parentFile, dest.name + ".tmp")
        tmp.writeBytes(bytes)
        if (dest.exists()) dest.delete()
        if (!tmp.renameTo(dest)) {
            dest.writeBytes(bytes)
            tmp.delete()
        }
    }


    private fun textUrlOf(url: String): String? {
        val clean = url.substringBefore('?').substringBefore('#')
        return if (clean.endsWith(".pdf", ignoreCase = true)) {
            clean.dropLast(4) + ".txt"
        } else null
    }

    private fun titleFromUrl(url: String): String {
        val path = try {
            java.net.URI(url).path
        } catch (e: Exception) {
            url.substringBefore('?').substringAfterLast('/')
        }
        val name = URLDecoder.decode(path.substringAfterLast('/'), "UTF-8")
        return name.removeSuffix(".pdf").removeSuffix(".PDF").trim().ifBlank { "Методичка" }
    }

    private fun sha1(data: String): String =
        MessageDigest.getInstance("SHA-1")
            .digest(data.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private fun persist(labs: List<Lab>) {
        runCatching {
            catalogFile.writeText(JSONArray(labs.map { labToJson(it) }).toString())
        }
    }

    private fun labToJson(lab: Lab): JSONObject = JSONObject()
        .put("id", lab.id)
        .put("title", lab.title)
        .put("url", lab.url)
        .put("version", lab.version)
        .put("hasText", lab.hasText)
        .put("textVersion", lab.textVersion)

    private fun parseCatalog(json: String): List<Lab> {
        val arr = JSONArray(json)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Lab(
                id = o.getString("id"),
                title = o.getString("title"),
                url = if (o.isNull("url")) null else o.optString("url").ifBlank { null },
                version = o.optString("version", ""),
                hasText = o.optBoolean("hasText", false),
                textVersion = if (o.isNull("textVersion")) null else o.optString("textVersion")
            )
        }
    }

    private fun loadLocalCatalog(): List<Lab> = runCatching {
        if (!catalogFile.exists()) return emptyList()
        parseCatalog(catalogFile.readText())
    }.getOrDefault(emptyList())

    private fun currentAccountKey(): String? =
        session.login.trim().lowercase().ifEmpty { null }

    private fun viewedFileFor(account: String): File =
        File(appContext.filesDir, "viewed_${sha1(account).take(16)}.json")

    private fun loadViewed(): Map<String, Long> = runCatching {
        val account = currentAccountKey() ?: return emptyMap()
        val file = viewedFileFor(account)
        if (!file.exists()) {
            if (!legacyViewedFile.exists()) return emptyMap()
            val legacy = readViewed(legacyViewedFile)
            if (legacy.isNotEmpty()) file.writeText(JSONObject(legacy).toString())
            legacyViewedFile.delete()
            return legacy
        }
        readViewed(file)
    }.getOrDefault(emptyMap())

    private fun readViewed(file: File): Map<String, Long> {
        val obj = JSONObject(file.readText())
        return obj.keys().asSequence().associateWith { obj.getLong(it) }
    }
}
