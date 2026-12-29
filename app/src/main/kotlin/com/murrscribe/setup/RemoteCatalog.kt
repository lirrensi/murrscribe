package com.murrscribe.setup

import android.content.Context
import android.util.Log
import com.murrscribe.core.ModelDescriptor
import com.murrscribe.core.ModelFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Remote model index ("update the index on Git, the app reads from it"):
 * Setup fetches [INDEX_URL] (raw `catalog.json` from this repo), parses and
 * fully validates it, caches the exact text, and swaps it in as the live
 * catalog — new packs appear without an app update. Any failure (offline,
 * HTTP≠2xx, malformed JSON, invalid entry) keeps the cached index, and
 * with no cache the bundled [com.murrscribe.core.DefaultCatalog] fallback.
 * Nothing is ever applied partially: one bad entry rejects the whole index.
 *
 * Index format (catalog.json, generated from DefaultCatalog.kt by
 * scripts/gen_catalog_index.py — see docs/CATALOG_INDEX.md):
 * {"indexVersion":1,"packs":[{id,engineId,family,displayName,languages[],
 * section,minRamMb,license,files[{name,sizeBytes,sha256,url,gunzip}]}]}
 */
object RemoteCatalog {

    // GitHub repo: lirrensi/murrscribe, default branch main. Keep this path
    // in sync with catalog.json at the repo root (see docs/CATALOG_INDEX.md).
    const val INDEX_URL =
        "https://raw.githubusercontent.com/lirrensi/murrscribe/main/catalog.json"

    private const val CACHE_FILE = "catalog_index.json"
    private const val TAG = "MurrRemoteCatalog"

    /** Last successfully fetched+validated index, or null in a fresh install. */
    fun loadCached(context: Context): List<ModelDescriptor>? {
        val file = File(context.cacheDir, CACHE_FILE)
        if (file.length() == 0L) return null
        return try {
            parse(file.readText())
        } catch (e: Exception) {
            Log.w(TAG, "cached catalog index unusable, falling back: ${e.message}")
            null
        }
    }

    /** Fetches, validates and caches the remote index. Throws on any problem. */
    suspend fun fetch(context: Context): List<ModelDescriptor> =
        withContext(Dispatchers.IO) {
            val conn = (URL(INDEX_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json")
            }
            try {
                val code = conn.responseCode
                check(code in 200..299) { "HTTP $code from $INDEX_URL" }
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                val packs = parse(text) // validate BEFORE caching/applying
                File(context.cacheDir, CACHE_FILE).writeText(text)
                Log.d(TAG, "remote index applied: ${packs.size} packs")
                packs
            } finally {
                conn.disconnect()
            }
        }

    fun parse(text: String): List<ModelDescriptor> {
        val root = JSONObject(text)
        val arr: JSONArray = root.getJSONArray("packs")
        require(arr.length() > 0) { "remote catalog has no packs" }
        return (0 until arr.length()).map { i ->
            val p = arr.getJSONObject(i)
            val id = p.getString("id")
            val filesArr = p.getJSONArray("files")
            require(filesArr.length() > 0) { "pack $id has no files" }
            val files = (0 until filesArr.length()).map { j ->
                val f = filesArr.getJSONObject(j)
                val name = f.getString("name")
                val size = if (f.has("sizeBytes")) f.getLong("sizeBytes") else f.getLong("size")
                val sha = f.optString("sha256", "")
                val url = f.getString("url")
                require(size > 0) { "pack $id file $name has non-positive size" }
                require(url.startsWith("https://")) { "pack $id file $name url not https: $url" }
                require(sha.isEmpty() || sha.matches(Regex("[0-9a-fA-F]{64}"))) {
                    "pack $id file $name sha256 malformed"
                }
                ModelFile(
                    name = name,
                    sizeBytes = size,
                    sha256 = sha.lowercase(),
                    url = url,
                    gunzip = f.optBoolean("gunzip", false),
                    installName = f.optString("installName", ""),
                )
            }
            val langs = p.getJSONArray("languages")
            require(
                id.isNotBlank() && p.optString("engineId").isNotBlank() &&
                    p.optString("displayName").isNotBlank() && langs.length() > 0,
            ) { "pack $id missing id/engineId/displayName/languages" }
            ModelDescriptor(
                id = id,
                engineId = p.getString("engineId"),
                family = p.optString("family", ""),
                displayName = p.getString("displayName"),
                languages = (0 until langs.length()).map { langs.getString(it) },
                files = files,
                role = p.optString("role", "asr"),
                streaming = p.optBoolean("streaming", false),
                minRamMb = if (p.isNull("minRamMb")) null else p.optInt("minRamMb"),
                license = p.optString("license").ifBlank { null },
                section = p.optString("section", ""),
            )
        }
    }
}
