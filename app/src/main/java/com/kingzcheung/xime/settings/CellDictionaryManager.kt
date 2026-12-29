package com.kingzcheung.xime.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import com.kingzcheung.xime.BuildConfig
import com.kingzcheung.xime.rime.RimeEngine
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

object CellDictionaryManager {
    internal const val NETWORK_UNAVAILABLE = "此版本无法联网更新词库，可从本地导入"
    private class NetworkDenied(cause: Throwable? = null) : IOException(NETWORK_UNAVAILABLE, cause)

    fun canDownload(context: Context): Boolean =
        BuildConfig.BUILD_TYPE != "offline" &&
            context.checkSelfPermission(Manifest.permission.INTERNET) == PackageManager.PERMISSION_GRANTED

    // OkHttp executes asynchronous calls on its own dispatcher thread.
    internal val permissionGuard = Interceptor { chain ->
        try {
            chain.proceed(chain.request())
        } catch (denied: SecurityException) {
            throw NetworkDenied(denied)
        }
    }

    private val client by lazy {
        OkHttpClient.Builder().addInterceptor(permissionGuard)
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS).followSslRedirects(false).build()
    }

    fun store(context: Context) = CellDictionaryStore(File(context.filesDir, "cell-dictionaries"))

    suspend fun download(context: Context, offer: CellDictionaryOffer): ByteArray {
        if (!canDownload(context)) throw NetworkDenied()
        return downloadBytes(Request.Builder().url(offer.downloadUrl).header("Referer", offer.sourceUrl).build(),
            ScelDictionary.MAX_BYTES, "搜狗暂时无法下载，可从来源页下载后导入")
    }

    private suspend fun downloadBytes(request: Request, limit: Int, failure: String): ByteArray = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val bytes = response.use {
                        if (!it.isSuccessful || !it.request.url.isHttps) throw IOException("$failure（${it.code}）")
                        val body = requireNotNull(it.body) { "下载内容为空" }
                        require(body.contentLength() <= limit) { "词库文件过大" }
                        body.byteStream().use { input -> ScelDictionary.readBounded(input, limit) }
                    }
                    if (continuation.isActive) continuation.resumeWith(Result.success(bytes))
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        })
    }

    private fun bundledUpdates(context: Context): CellWordUpdates = context.assets.open(CellWordUpdates.ASSET).use {
        CellWordUpdates.parse(ScelDictionary.readBounded(it, CellWordUpdates.MAX_BYTES))
    }

    private suspend fun downloadFromMirrors(relativePath: String, limit: Int, failure: String): ByteArray {
        var lastError: IOException? = null
        for (base in CYIME_STORE_BASE_URLS) {
            val url = base.removeSuffix("store/") + relativePath
            try {
                return downloadBytes(Request.Builder().url(url).build(), limit, failure)
            } catch (e: CancellationException) { throw e }
            catch (e: NetworkDenied) { throw e }
            catch (e: IOException) { lastError = e }
        }
        throw lastError ?: IOException(failure)
    }

    /** Runs in background auto-update or when requested in settings. A failed check leaves active dictionaries alone. */
    suspend fun checkWordUpdates(context: Context): Boolean {
        if (!canDownload(context)) throw NetworkDenied()
        val store = store(context)
        val bundled = bundledUpdates(context)
        var changed = false
        var anySourceReached = false
        var lastError: Exception? = null
        try {
            val bytes = downloadFromMirrors("app/src/main/assets/" + CellWordUpdates.ASSET,
                CellWordUpdates.MAX_BYTES, "词库更新源暂不可用")
            anySourceReached = true
            if (store.stageWordUpdates(bytes, bundled)) changed = true
        } catch (e: CancellationException) { throw e }
        catch (e: NetworkDenied) { throw e }
        catch (e: Exception) { lastError = e }

        try {
            if (checkBuiltinDictionaryUpdates(store)) changed = true
            anySourceReached = true
        } catch (e: CancellationException) { throw e }
        catch (e: NetworkDenied) { throw e }
        catch (e: Exception) { if (lastError == null) lastError = e }

        if (!anySourceReached) throw lastError ?: IOException("词库更新源暂不可用")
        return changed
    }

    /** Check per-dictionary whole-table versions for enabled built-in dictionaries and stage newer tables. */
    internal suspend fun checkBuiltinDictionaryUpdates(
        store: CellDictionaryStore,
        fetch: suspend (relativePath: String, limit: Int) -> ByteArray = { rel, lim ->
            downloadFromMirrors(rel, lim, "内置词库更新源暂不可用")
        },
    ): Boolean {
        val state = store.read()
        val enabledBuiltins = CellDictionaryCatalog.builtins.filter { it.id in state.selected }
        if (enabledBuiltins.isEmpty()) return false
        val manifestBytes = fetch(CellBuiltinUpdates.INDEX_PATH, CellBuiltinUpdates.MAX_INDEX_BYTES)
        val manifest = CellBuiltinUpdates.parseManifest(manifestBytes)
        var updated = false
        for (builtin in enabledBuiltins) {
            val entry = manifest.dictionaries[builtin.id] ?: continue
            val existing = state.installed.firstOrNull { it.id == builtin.id }
            val currentVersion = existing?.builtinVersion?.takeIf { it > 0 }
                ?: store.dictionaryFile(builtin.id).takeIf { it.isFile }?.let { CellBuiltinUpdates.parseVersion(it.readText()) }
                ?: 0
            if (entry.version <= currentVersion) continue
            val artifact = entry.android
            val dictBytes = fetch(artifact.path, CellBuiltinUpdates.MAX_DICT_BYTES)
            val dictText = CellBuiltinUpdates.validateDictionary(builtin.id, dictBytes, entry.version, artifact.sha256)
            val english = if (artifact.englishPath != null && artifact.englishSha256 != null) {
                val enBytes = fetch(artifact.englishPath, CellBuiltinUpdates.MAX_ENGLISH_BYTES)
                CellBuiltinUpdates.validateEnglish(enBytes, artifact.englishSha256)
            } else emptyList()
            if (store.stageBuiltinUpdate(builtin, dictText, english, entry.version)) updated = true
        }
        return updated
    }

    /** Copy bundled dictionaries into the store before the applied set is prepared for Rime. */
    fun syncBuiltins(context: Context) {
        val store = store(context)
        CellDictionaryCatalog.builtins.forEach { builtin ->
            // The packager can leave a built-in dictionary out of an APK; skip it instead of failing deployment.
            val stream = try { context.assets.open(builtin.asset) } catch (_: java.io.FileNotFoundException) { return@forEach }
            val text = stream.bufferedReader().use { it.readText() }
            val english = try {
                context.assets.open(builtin.englishAsset).bufferedReader().use { it.readLines() }.filter { it.isNotBlank() }
            } catch (_: java.io.FileNotFoundException) { emptyList() }
            store.installBuiltin(builtin, text, english)
        }
    }

    fun prepare(context: Context, ids: Set<String> = store(context).read().applied,
        english: Boolean = store(context).read().appliedEnglish, wordRevision: Int? = null): List<CellDictionaryRime.Binding> {
        val store = store(context)
        val bundled = runCatching { bundledUpdates(context) }.getOrDefault(CellWordUpdates.empty)
        // Main dictionary words apply with or without cell dictionaries (CellWordUpdates.main).
        val updates = if (wordRevision != null) store.wordUpdates(wordRevision, bundled)
        else runCatching { store.wordUpdates(store.read().appliedWordRevision, bundled) }.getOrDefault(bundled)
        return CellDictionaryRime.prepare(SchemaManager.getRimeDir(context), store,
            SchemaManager.discoverSchemas(context), ids, english, updates)
    }

    /** Native deployment can report success even when an optional pack failed to compile. */
    fun verify(context: Context, bindings: List<CellDictionaryRime.Binding>): Boolean {
        val enabled = SchemaManager.getEnabledSchemas(context).toSet()
        val engine = RimeEngine.getInstance()
        return bindings.filter { it.schemaId in enabled }.all {
            val table = File(com.kingzcheung.xime.rime.RimePaths.candidateBuild(context), "${it.pack}.table.bin")
            val source = File(SchemaManager.getRimeDir(context), "${it.pack}.dict.yaml")
            it.pack in engine.getSchemaPacks(it.schemaId) && table.isFile && table.length() > 64 &&
                table.lastModified() >= source.lastModified() &&
                table.inputStream().use { input ->
                    val head = ByteArray(12)
                    input.read(head) == head.size && head.toString(Charsets.US_ASCII).startsWith("Rime::Table/")
                }
        }
    }
}
