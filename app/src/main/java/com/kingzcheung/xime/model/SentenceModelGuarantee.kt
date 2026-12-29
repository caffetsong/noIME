package com.kingzcheung.xime.model

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/**
 * 轻量版必定装上整句模型（12-14 他：轻量版用户在推荐配置、设置首页点「以后再说」就一直没有整句模型，打字差还骂他；
 * 安装包嫌大，模型不能打进包里）。
 *
 * 规矩：轻量版手机上任何时候都有一档整句模型（[CandidateModelCatalog.NGRAM_TIERS]），没有就自己下小模型：
 * - 不等推荐配置、不问、没有「以后再说」；应用进程一起来、打开键盘、联网时都会查一次（[ensure]）。
 * - 移动数据也下：小模型只有二十几 MB，键盘和设置首页上写明在用流量、一共多大（[noticeText]）。
 * - 失败自动重试，越等越久，最长 10 分钟一次（[retryDelayMs]）；断点续传由 ModelDownloader 管（backlog-1214 A10）。
 * - 推荐配置里选了完整或精简、正连着 Wi-Fi：直接下选的那一档；移动数据下先下小的，选的那档照旧等 Wi-Fi，下好自动替换。
 * - 最后一档不能删、不能关（[keepsTier]）：模型管理、模型详情、存储清理、推荐配置都不给删，只能下别的档替换。
 * - 老用户升级后没有整句模型（以前点过「以后再说」或删过）：同样自动补下。
 *
 * 所有布局一个规矩：九键、14 键、26 键、双拼都读同一个 rime/t9_ngram.lm，不按现在用的布局判断要不要。
 * 完整版安装包自带整句模型，不归这里管。
 */
object SentenceModelGuarantee {
    private const val TAG = "SentenceModel"

    sealed interface Status {
        /** 已经有一档整句模型（或完整版，不需要）。 */
        data object Ready : Status
        /** 正在下；[metered]：用的是移动数据或热点。 */
        data class Downloading(val done: Long, val total: Long, val metered: Boolean) : Status
        /**
         * 还没装好、在等下一次自动重试；[offline]：现在没联网；[waitingWifi]：用移动数据连着失败 [METERED_TRIES] 次，
         * 改等 Wi-Fi（核对不过要整份重下，不能一直烧流量）。
         */
        data class Retrying(val total: Long, val offline: Boolean, val waitingWifi: Boolean = false) : Status
    }

    private val _status = MutableStateFlow<Status>(Status.Ready)
    /** 键盘上方提示和设置首页读它；完整版一直是 [Status.Ready]。 */
    val status: StateFlow<Status> = _status

    private val running = AtomicBoolean(false)
    /** 应用起来时已经查过一次；键盘只叫醒它，不自己开头（[wakeUp]）。 */
    @Volatile private var started = false
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 用移动数据失败几次后改等 Wi-Fi：防核对不过一遍遍整份重下。断网不算（[countsAgainstMetered]）。 */
    internal const val METERED_TRIES = 3

    /** 断网、连不上不烧流量（已下的部分留着续传），不能算进 [METERED_TRIES]：只用移动数据的人会再也下不到。 */
    internal fun countsAgainstMetered(failure: String?): Boolean = failure != NETWORK_FAILURE_TEXT

    /** 下载进度换成提示用的字节数：逐个文件下载时只报比例、不报字节（bytesDownloaded 恒为 0），按比例算。 */
    internal fun downloading(state: ModelDownloadState.Downloading, total: Long, metered: Boolean): Status.Downloading =
        if (state.totalBytes > 0) Status.Downloading(state.bytesDownloaded.coerceAtLeast(0L), state.totalBytes, metered)
        else Status.Downloading((state.progress.coerceIn(0f, 1f).toDouble() * total).toLong(), total, metered)

    /** 打开键盘、联网时最快多久再试一次：键盘反复开合不能把失败的下载一直重开。 */
    internal const val MIN_GAP_MS = 30_000L
    private val RETRY_DELAYS_MS = longArrayOf(10_000L, 30_000L, 60_000L, 120_000L, 300_000L, 600_000L)

    /** 第 [failures] 次失败后等多久再自动试（不算打开键盘、联网时提前叫醒）。 */
    internal fun retryDelayMs(failures: Int): Long = RETRY_DELAYS_MS[(failures - 1).coerceIn(0, RETRY_DELAYS_MS.size - 1)]

    /** 这一版要不要管：只有轻量版（安装包不带整句模型）。 */
    fun required(): Boolean = required(com.kingzcheung.xime.BuildConfig.BUNDLED_MODELS)
    internal fun required(bundledModels: Boolean): Boolean = !bundledModels

    /**
     * 这个模型是不是必须留着的整句模型：轻量版的整句模型几档只有一档能生效（共用 rime/t9_ngram.lm），
     * 装着的那一档就是最后一档，不给删、不给关；要换只能下别的档，装好自动替换掉它。
     */
    fun keepsTier(id: String): Boolean = keepsTier(required(), id)
    internal fun keepsTier(required: Boolean, id: String): Boolean = required && id in CandidateModelCatalog.NGRAM_TIERS

    /** 删 [id] 会不会让手机上一档整句模型都不剩；会就不删（[ModelManager.deleteModel] 的总闸）。 */
    fun blocksDelete(context: Context, id: String): Boolean = keepsTier(id) &&
        ModelManager.isModelDownloaded(context, id) &&
        CandidateModelCatalog.NGRAM_TIERS.none { it != id && ModelManager.isModelDownloaded(context, it) }

    /**
     * 手机上有能用的整句模型：装着某一档；或者 rime/ 里有自己放的 t9_ngram.lm（认不出版本，引擎照样读它），
     * 那是用户自己的模型，不去下、也不会一遍遍下了装不上。
     */
    fun hasTier(context: Context): Boolean = CandidateModelCatalog.NGRAM_TIERS.any { ModelManager.isModelDownloaded(context, it) } ||
        java.io.File(context.filesDir, "rime/t9_ngram.lm").isFile

    /**
     * 现在下哪一档：推荐配置里选了别的档、还在排队、又正连着不计流量的网络，就下那一档；
     * 否则（没选、或在用移动数据）下小模型，选的那档照旧等 Wi-Fi，下好替换小模型。
     */
    internal fun pickTier(chosen: String?, metered: Boolean): String =
        chosen?.takeIf { !metered && it in CandidateModelCatalog.NGRAM_TIERS } ?: CandidateModelCatalog.NGRAM_LITE

    /** 键盘上方、设置首页的一行提示；装好了为 null。 */
    fun noticeText(status: Status): String? = when (status) {
        Status.Ready -> null
        is Status.Downloading -> {
            val percent = if (status.total > 0) " ${(status.done * 100 / status.total).coerceIn(0, 99)}%" else ""
            val size = if (status.total > 0) SetupGuidePlanner.mbText(status.total) else ""
            val network = if (status.metered) "用移动数据下载，共 $size" else "共 $size"
            "正在下载整句模型$percent（$network）。下完长句才打得准，不用管它，下完自动生效。"
        }
        is Status.Retrying -> {
            val size = if (status.total > 0) "（${SetupGuidePlanner.mbText(status.total)}）" else ""
            when {
                status.offline -> "整句模型还没装好$size：联网后自动下载。没装好前长句不准。"
                status.waitingWifi -> "整句模型用移动数据没下成$size：连上 Wi-Fi 后自动接着下。没装好前长句不准。"
                else -> "整句模型还没下完$size：会自动接着下。没装好前长句不准。"
            }
        }
    }

    /** 查一次：没有整句模型就开始下（已经在下、在等重试时只是提前叫醒）。可以随便多叫，不会重复下。 */
    fun ensure(context: Context) {
        if (!required()) return
        started = true
        val app = context.applicationContext
        wake.trySend(Unit)
        if (!running.compareAndSet(false, true)) return
        scope.launch {
            try { loop(app) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { FileLogger.w(TAG, "整句模型准备出错，下次打开键盘再试：${error.message}") }
            finally { running.set(false) }
        }
    }

    /** 打开键盘时叫一次：在等重试的马上再试。应用进程起来时（[DefaultModelInstaller.start]）已经查过，没查过就不管。 */
    fun wakeUp(context: Context) { if (started) ensure(context) }

    private suspend fun loop(app: Context) {
        var failures = 0
        var meteredFailures = 0
        while (coroutineContext.isActive) {
            // 叫醒这一轮的信号已经用掉；等重试时再来的才算新的。
            wake.tryReceive()
            if (hasTier(app)) {
                if (_status.value != Status.Ready) FileLogger.i(TAG, "整句模型已装好")
                _status.value = Status.Ready
                return
            }
            val metered = isMetered(app)
            val chosen = CandidateModelCatalog.NGRAM_TIERS.firstOrNull { DefaultModelInstaller.isPendingDefault(app, it) }
            val model = ModelManager.getModel(pickTier(chosen, metered)) ?: run {
                FileLogger.w(TAG, "模型目录里没有整句模型 ${pickTier(chosen, metered)}"); return
            }
            val total = model.resolvedVersion()?.files?.sumOf { it.sizeBytes } ?: 0L
            if (!isOnline(app)) {
                _status.value = Status.Retrying(total, offline = true)
                waitForWake(retryDelayMs(failures.coerceAtLeast(1)))
                continue
            }
            if (metered && meteredFailures >= METERED_TRIES) {
                _status.value = Status.Retrying(total, offline = false, waitingWifi = true)
                waitForWake(retryDelayMs(failures.coerceAtLeast(1)))
                continue
            }
            FileLogger.i(TAG, "没有整句模型，自动下载 ${model.id}（${total} B，移动数据=$metered，第 ${failures + 1} 次）")
            _status.value = Status.Downloading(0L, total, metered)
            var complete = false
            var failure: String? = null
            try {
                ModelManager.downloadModel(app, model, { state ->
                    when (state) {
                        is ModelDownloadState.Downloading -> _status.value = downloading(state, total, metered)
                        is ModelDownloadState.Error -> failure = state.message
                        ModelDownloadState.Complete -> complete = true
                        else -> {}
                    }
                })
            } catch (cancelled: CancellationException) {
                // 模型页上点了取消：这一档的下载被停，算一次失败，过一会儿接着下（半截文件留着续传）。
                if (!coroutineContext.isActive) throw cancelled
            }
            if (complete && hasTier(app)) continue
            failures++
            if (metered && countsAgainstMetered(failure)) meteredFailures++
            FileLogger.w(TAG, "整句模型 ${model.id} 第 $failures 次没下好，${retryDelayMs(failures) / 1000} 秒后再试")
            _status.value = Status.Retrying(total, offline = false)
            waitForWake(retryDelayMs(failures))
        }
    }

    /** 等到 [ms] 到点，或被 [ensure] 提前叫醒；但两次尝试至少隔 [MIN_GAP_MS]。 */
    private suspend fun waitForWake(ms: Long) {
        val start = SystemClock.elapsedRealtime()
        withTimeoutOrNull(ms) { wake.receive() }
        val waited = SystemClock.elapsedRealtime() - start
        if (waited < MIN_GAP_MS) delay(MIN_GAP_MS - waited)
    }

    private fun capabilities(context: Context): NetworkCapabilities? = runCatching {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        connectivity.activeNetwork?.let { connectivity.getNetworkCapabilities(it) }
    }.getOrNull()

    private fun isOnline(context: Context): Boolean = capabilities(context)
        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

    private fun isMetered(context: Context): Boolean = capabilities(context)
        ?.let { !it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) } == true
}
