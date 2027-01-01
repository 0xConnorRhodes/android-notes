package com.connor.notes.data

import android.content.Context
import android.net.Uri
import com.connor.notes.org.OrgDocument
import com.connor.notes.org.OrgParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * A source of org-mode document bytes, mirroring the original's `DataSource`.
 *
 * Read-only sources implement [DataSource]; writable sources additionally
 * implement [WritableDataSource]. The document page tests `source is
 * WritableDataSource` before enabling auto-save.
 */
interface DataSource {
    /** User-facing display name. */
    val name: String
    /** Stable, unique identifier (URIs may collide across source types). */
    val id: String
    suspend fun content(): String
    suspend fun bytes(): ByteArray
    /** A lighter view for persistence (drop in-memory caches). */
    fun minimize(): DataSource = this
    suspend fun resolveRelative(relativePath: String): DataSource
    fun toJson(): Map<String, Any?>
    /** Parse the content into an OrgDocument on a background thread. */
    suspend fun parse(): ParsedOrgFile = withContext(Dispatchers.Default) {
        ParsedOrgFile(minimize(), OrgParser.parse(content()))
    }
}

interface WritableDataSource : DataSource {
    suspend fun write(content: String)
}

/** A parsed file: its source + the resulting document tree. */
data class ParsedOrgFile(val source: DataSource, val doc: OrgDocument)

/** in-app asset URI. */
class AssetDataSource(val context: Context, val assetPath: String) : DataSource {
    override val name: String get() = assetPath.substringAfterLast('/')
    override val id: String get() = "asset:$assetPath"
    override suspend fun content(): String = withContext(Dispatchers.IO) {
        context.assets.open(assetPath).bufferedReader().use { it.readText() }
    }
    override suspend fun bytes(): ByteArray = withContext(Dispatchers.IO) {
        context.assets.open(assetPath).use { it.readBytes() }
    }
    override fun minimize(): DataSource = AssetDataSource(context, assetPath)
    override suspend fun resolveRelative(relativePath: String): DataSource {
        val dir = assetPath.substringBeforeLast('/', "")
        val joined = if (dir.isEmpty()) relativePath else "$dir/$relativePath"
        return AssetDataSource(context, joined)
    }
    override fun toJson() = mapOf("type" to "asset", "name" to name, "id" to id, "path" to assetPath)
}

/** A remote URL. */
class WebDataSource(val url: String) : DataSource {
    override val name: String get() = url
    override val id: String get() = url
    override suspend fun content(): String = String(bytes(), Charsets.UTF_8)
    override suspend fun bytes(): ByteArray = withContext(Dispatchers.IO) {
        val client = com.connor.notes.net.Tls.newClient()
        client.newCall(okhttp3.Request.Builder().url(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code} ${resp.message}")
            resp.body?.bytes() ?: ByteArray(0)
        }
    }
    override fun minimize(): DataSource = WebDataSource(url)
    override suspend fun resolveRelative(relativePath: String): DataSource {
        val base = Uri.parse(url).buildUpon().path(relativePath).build().toString()
        return WebDataSource(base)
    }
    override fun toJson() = mapOf("type" to "web", "name" to name, "id" to id, "url" to url)
}

/** A content:// URI chosen via the system file picker (SAF). Writable if the
 *  persisted permission was granted. */
class NativeDataSource(
    val context: Context,
    val uri: String,
    override val name: String,
    val writable: Boolean = false,
) : DataSource, WritableDataSource {
    override val id: String get() = uri
    private val resolver get() = context.contentResolver
    override suspend fun content(): String = String(bytes(), Charsets.UTF_8)
    override suspend fun bytes(): ByteArray = withContext(Dispatchers.IO) {
        resolver.openInputStream(Uri.parse(uri))?.use { it.readBytes() }
            ?: error("Cannot open $uri")
    }
    override fun minimize(): DataSource = NativeDataSource(context, uri, name, writable)
    override suspend fun resolveRelative(relativePath: String): DataSource =
        error("Relative paths not resolved for content URIs in this build")
    override suspend fun write(content: String) = withContext(Dispatchers.IO) {
        resolver.openOutputStream(Uri.parse(uri), "wt")?.use { it.write(content.toByteArray()) }
            ?: error("Cannot write $uri")
    }
    override fun toJson() = mapOf("type" to "native", "name" to name, "id" to id, "uri" to uri)
}

/** Reconstitute a [DataSource] from its persisted JSON shape. */
fun dataSourceFromJson(context: Context, json: Map<String, Any?>): DataSource? {
    return when (json["type"]) {
        "asset" -> AssetDataSource(context, json["path"] as? String ?: return null)
        "web" -> WebDataSource(json["url"] as? String ?: return null)
        "native" -> NativeDataSource(
            context,
            json["uri"] as? String ?: return null,
            json["name"] as? String ?: "",
        )
        "couch-synced" -> {
            // Resolved lazily via the sync engine; caller handles this path.
            null
        }
        else -> null
    }
}

/** Map a [DataSource] to the `(sourceType, sourceArg)` pair used by document
 *  navigation (see [com.connor.notes.ui.Routes.document] + `resolveSource`),
 *  so a freshly-resolved source can be reopened in its native form. Returns
 *  null for sources that have no navigable representation. */
fun DataSource.toNavArg(): Pair<String, String>? = when (this) {
    is com.connor.notes.sync.FileDataSource -> "couch" to relativePath
    is AssetDataSource -> "asset" to assetPath
    is WebDataSource -> "web" to url
    is NativeDataSource -> "native" to uri
    else -> null
}
