package com.kingzcheung.xime.rime

import com.kingzcheung.xime.util.FileLogger
import android.content.Context
import android.util.Log
import com.kingzcheung.xime.BuildConfig
import com.kingzcheung.xime.settings.PersonalDictManager
import com.kingzcheung.xime.settings.SchemaConfigHelper
import com.kingzcheung.xime.settings.SchemaManifestManager
import com.kingzcheung.xime.settings.MarketVersionStore
import com.kingzcheung.xime.settings.SchemaManager
import com.kingzcheung.xime.settings.SettingsPreferences
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

object RimeConfigHelper {
    private const val TAG = "RimeConfigHelper"
    private const val ASSETS_RIME_DIR = "rime"
    /** app 固定的 default.custom.yaml 模板（assets 根，与 xime.yaml 并列，不随 submodule 分发）。 */
    private const val ASSETS_DEFAULT_CUSTOM = "default.custom.yaml"
    /** 旧模板方案选单热键补 F4、Control+grave 的一次性标记；值沿用 1.16.13 内部包写过的键，跑过的设备不再重跑。 */
    private const val PREF_DEFAULT_CUSTOM_MIGRATED_V1 = "default_custom_slash_hotkeys_v1"
    private const val BUFFER_SIZE = 8192

    /** 市场索引中随 app 发布的内置默认方案集条目 id（见 rimes/index.yaml 的 `builtin`）。 */
    private const val BUILTIN_MARKET_ID = "builtin"
    /** 内置方案集的初始占位版本：`0.0.0` 保证不等于任何真实 git tag，从而在市场提示「更新」。 */
    private const val BUILTIN_PLACEHOLDER_VERSION = "0.0.0"

    /** 部署互斥：Application 预初始化与输入法服务初始化可能并发触发部署，串行化避免重复/并发全量编译。 */
    private val deploymentLock = Any()
    private val assetInitializationMutex = kotlinx.coroutines.sync.Mutex()
    
    private val preparationMutex = kotlinx.coroutines.sync.Mutex()
    private var preparedInProcess = false
    const val DEPLOYMENT_REVISION = "rime_deployment_revision"
    /** 最近一次部署没过的方案和原因（给设置页、输入法提示用）；空表示上次部署没有问题。 */
    const val DEPLOYMENT_PROBLEM = "rime_deployment_problem"
    /** 同一次部署里每个没生效的方案和原因（JSON：方案 id → 原因），设置页在那个方案自己那一行显示。 */
    const val DEPLOYMENT_SCHEMA_PROBLEMS = "rime_deployment_schema_problems"
    private const val NOT_IN_LIST = "部署结果里没有它"

    /** Retry failures, never queue user keystrokes, and never overlap a running native deployment. */
    suspend fun prepareAutomatically(context: Context, status: (String) -> Unit = {}) {
        // 已经准备好就直接返回，不报「正在准备」：改语言、刷新语言列表都会走到这里，键盘不该为此闪一下提示。
        // 别的准备正在进行（拿不到锁）时照常报进度。
        if (preparationMutex.tryLock()) {
            try { if (readyInProcess(context)) return } finally { preparationMutex.unlock() }
        }
        retryPreparation(status = status, problem = { deploymentProblem(context) },
            preparing = { preparingNotice(context) }) { prepareEngine(context) }
    }

    // A previous IME service may have destroyed the process-wide engine.
    // Cached preparation is valid only while that native session is still usable.
    private fun readyInProcess(context: Context): Boolean =
        preparedInProcess && SettingsPreferences.isDeploymentDone(context) && RimeEngine.isInitialized() &&
            RimeEngine.getInstance().ensureSession(1_000L)

    /** 进程内是否已就绪且原生会话可用，供 Service 重建时直接确认状态。 */
    internal fun isReadyInProcess(context: Context): Boolean = readyInProcess(context)

    internal fun currentApkStamp(context: Context): String = runCatching {
        val pm = context.packageManager ?: return ""
        @Suppress("DEPRECATION")
        val info = pm.getPackageInfo(context.packageName, 0)
        val code = androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info)
        "$code:${info.lastUpdateTime}"
    }.getOrDefault("")

    /** 纯判定逻辑，供单测直接验证冷启动快路径门禁。 */
    internal fun shouldUseColdStartFastPath(
        deploymentDone: Boolean,
        storedHashNotEmpty: Boolean,
        apkStamp: String,
        deployedApkStamp: String,
        osFingerprint: String,
        deployedOsFingerprint: String,
        defaultCustomMigrated: Boolean,
        hasInstallMarker: Boolean,
        activeBuildHealthy: Boolean,
        hasRequiredArtifacts: Boolean,
        compiledCoversEnabled: Boolean,
        changedSinceHash: String,
        cellDictPending: Boolean,
        candidateModelPending: Boolean,
        japaneseDictPending: Boolean,
    ): Boolean = coldStartBlocker(deploymentDone, storedHashNotEmpty, apkStamp, deployedApkStamp, osFingerprint, deployedOsFingerprint, defaultCustomMigrated, hasInstallMarker, activeBuildHealthy, hasRequiredArtifacts, compiledCoversEnabled, changedSinceHash, cellDictPending, candidateModelPending, japaneseDictPending) == null

    /** 冷启快路走不上时是哪一道门槛，走得上为 null。进共享日志：「每次开键盘都要等」时一眼看出卡在哪。 */
    internal fun coldStartBlocker(
        deploymentDone: Boolean,
        storedHashNotEmpty: Boolean,
        apkStamp: String,
        deployedApkStamp: String,
        osFingerprint: String,
        deployedOsFingerprint: String,
        defaultCustomMigrated: Boolean,
        hasInstallMarker: Boolean,
        activeBuildHealthy: Boolean,
        hasRequiredArtifacts: Boolean,
        compiledCoversEnabled: Boolean,
        changedSinceHash: String,
        cellDictPending: Boolean,
        candidateModelPending: Boolean,
        japaneseDictPending: Boolean,
    ): String? = when {
        !deploymentDone || !storedHashNotEmpty -> "not deployed"
        apkStamp.isEmpty() || apkStamp != deployedApkStamp -> "app updated"
        osFingerprint.isNotEmpty() && osFingerprint != deployedOsFingerprint -> "system updated"
        !defaultCustomMigrated || hasInstallMarker -> "unfinished install"
        !activeBuildHealthy || !hasRequiredArtifacts -> "build incomplete"
        !compiledCoversEnabled -> "schema list"
        changedSinceHash != "none" -> "changed $changedSinceHash"
        cellDictPending || candidateModelPending || japaneseDictPending ->
            "pending" + (if (cellDictPending) " cells" else "") + (if (candidateModelPending) " model" else "") + (if (japaneseDictPending) " japanese" else "")
        else -> null
    }

    /**
     * 同版本已部署冷启快路径判定（借鉴 CJIME V2.0 冷启快路径，适配 CyIME RimePaths / 扩展字表 / 候选模型 / 日语词库）：
     * 进程被系统回收重启后，若 APK 与系统版本均未更新、build 产物完整、启用列表已编入且无未同步的 yaml/词库/模型改动，
     * 直接拉起引擎会话，跳过全量资源遍历与大词典 SHA-256。任一门禁不满足或会话不可用时自动无缝回退完整初始化。
     */
    internal fun canUseColdStartFastPath(context: Context): Boolean = coldStartBlocker(context) == null

    internal fun coldStartBlocker(context: Context): String? {
        val prefs = SettingsPreferences.getPrefsPublic(context)
        val editDir = RimePaths.edit(context)
        val activeBuild = RimePaths.activeBuild(context)
        val enabled = runCatching { SchemaManager.getEnabledSchemas(context) }.getOrDefault(emptyList())
        val compiled = compiledSchemaList(context, activeBuild)?.toSet()
        val activeBuildHealthy = activeBuild.isDirectory &&
            activeBuild.listFiles().orEmpty().none { it.isFile && isBrokenBuildArtifact(it) }
        val cellState = runCatching { com.kingzcheung.xime.settings.CellDictionaryManager.store(context).read() }.getOrNull()
        val cellPending = cellState != null &&
            (cellState.selected != cellState.applied || cellState.selectedEnglish != cellState.appliedEnglish)
        val modelPending = runCatching { com.kingzcheung.xime.model.CandidateModelAssets.hasPendingInstall(context) }
            .getOrDefault(true)
        val jpPending = runCatching { com.kingzcheung.xime.settings.JapanesePack.hasPendingDictionaryInstall(context) }
            .getOrDefault(true)
        return coldStartBlocker(
            deploymentDone = SettingsPreferences.isDeploymentDone(context),
            storedHashNotEmpty = SettingsPreferences.getDeploymentHash(context).isNotEmpty(),
            apkStamp = currentApkStamp(context),
            deployedApkStamp = prefs.getString(DEPLOYED_APK_STAMP, "").orEmpty(),
            osFingerprint = android.os.Build.FINGERPRINT.orEmpty(),
            deployedOsFingerprint = prefs.getString(DEPLOYED_OS_FINGERPRINT, "").orEmpty(),
            defaultCustomMigrated = prefs.getBoolean(PREF_DEFAULT_CUSTOM_MIGRATED_V1, false),
            hasInstallMarker = !editDir.isDirectory || File(editDir, SchemaManager.ASSET_INSTALL_MARKER).exists(),
            activeBuildHealthy = activeBuildHealthy,
            hasRequiredArtifacts = activeBuildHealthy && hasRequiredBuildArtifacts(context),
            compiledCoversEnabled = compiled != null && enabled.isNotEmpty() && enabled.all { it in compiled },
            changedSinceHash = changedSinceHash(context),
            cellDictPending = cellPending,
            candidateModelPending = modelPending,
            japaneseDictPending = jpPending,
        )
    }

    /** 这次要准备的是哪些语言：只看还没编译出来的启用方案，中文早已编译好时不再说「准备中文」。 */
    private fun preparingNotice(context: Context): String {
        val build = RimePaths.activeBuild(context)
        val missing = runCatching {
            SchemaManager.getEnabledSchemas(context).filter { missingBuildArtifact(build, it, RimePaths.edit(context)) != null }
                .map { com.kingzcheung.xime.settings.InputLanguage.forSchema(it) }
        }.getOrDefault(listOf(com.kingzcheung.xime.settings.InputLanguage.CHINESE))
        return preparingMessage(missing, firstTime = build.listFiles().isNullOrEmpty())
    }

    /** Share the entire copy/init/deploy operation, not just the final compilation lock. */
    suspend fun prepareEngine(context: Context): Boolean = preparationMutex.withLock {
        if (readyInProcess(context)) return@withLock true
        preparedInProcess = false
        // 每步用时进共享日志：用户报「键盘加载半分钟」时一眼看出慢在拷资源、起引擎还是重新编译。
        // 每一步也报给 PreparationProgress，设置向导显示第几步、在做什么（11-20 用户卡在「正在准备词库」不知道在干什么）。
        val t0 = android.os.SystemClock.elapsedRealtime()
        val blocker = coldStartBlocker(context)
        if (blocker == null) {
            runCatching { com.kingzcheung.xime.settings.JapanesePack.exportLibraryPath(context) }
            PreparationProgress.enter(PreparationProgress.Step.ENGINE)
            RimeEngine.getInstance().initialize(
                RimePaths.user(context).absolutePath,
                RimePaths.active(context).absolutePath,
            )
            if (deploymentUsable(context)) {
                PreparationProgress.enter(PreparationProgress.Step.DONE)
                preparedInProcess = true
                FileLogger.w(TAG, "prepareEngine: fastPath init=${android.os.SystemClock.elapsedRealtime() - t0}ms")
                return@withLock true
            }
        }
        PreparationProgress.enter(PreparationProgress.Step.COPY)
        val (user, shared) = initializeRimeDataAsync(context)
        val t1 = android.os.SystemClock.elapsedRealtime()
        PreparationProgress.enter(PreparationProgress.Step.ENGINE)
        RimeEngine.getInstance().initialize(user, shared)
        val t2 = android.os.SystemClock.elapsedRealtime()
        PreparationProgress.enter(PreparationProgress.Step.COMPILE, "正在检查哪些词库要重新编译")
        val usable = ensureDeployment(context) || (retryWithoutCellEnglish(context) && ensureDeployment(context)) ||
            (addBuiltinWhenNothingCompiles(context) && ensureDeployment(context))
        FileLogger.w(TAG, "prepareEngine: data=${t1 - t0}ms init=${t2 - t1}ms deploy=${android.os.SystemClock.elapsedRealtime() - t2}ms usable=$usable full=${blocker ?: "fast path unusable"}")
        if (usable) PreparationProgress.enter(PreparationProgress.Step.DONE)
        preparedInProcess = usable
        usable
    }

    /**
     * 启停、导入方案后自动应用（#340，由 [SchemaChangeApplier] 调）：和 [prepareEngine] 同一步，但不走「已准备好」的捷径，
     * 新方案文件、新的启用列表要按哈希增量编译进去。当前方案已经停用就换到同语言还开着的方案。
     * 部署能用时通知输入法重新选方案（[DEPLOYMENT_REVISION]），键盘、布局栏跟着新的方案列表走。
     */
    suspend fun applySchemaChanges(context: Context): Boolean {
        val before = SettingsPreferences.getDeploymentHash(context)
        val wasDone = SettingsPreferences.isDeploymentDone(context)
        val startedAt = android.os.SystemClock.elapsedRealtime()
        val usable = preparationMutex.withLock {
            val lockedAt = android.os.SystemClock.elapsedRealtime()
            preparedInProcess = false
            // 也报给 PreparationProgress：设置向导这时在等这把锁，不报的话只看到一根不动的进度条、不知道在等什么。
            PreparationProgress.enter(PreparationProgress.Step.COPY)
            val (user, shared) = initializeRimeDataAsync(context)
            val dataAt = android.os.SystemClock.elapsedRealtime()
            PreparationProgress.enter(PreparationProgress.Step.ENGINE)
            RimeEngine.getInstance().initialize(user, shared)
            val initAt = android.os.SystemClock.elapsedRealtime()
            PreparationProgress.enter(PreparationProgress.Step.COMPILE, "正在检查哪些词库要重新编译")
            val usable = ensureDeployment(context) || (retryWithoutCellEnglish(context) && ensureDeployment(context)) ||
            (addBuiltinWhenNothingCompiles(context) && ensureDeployment(context))
            // 进共享日志：用户说「启停方案、部署要等很久」时，看是等锁、准备文件、起引擎还是编译慢（12-08 群友）。
            FileLogger.w(TAG, "applySchemaChanges: wait=${lockedAt - startedAt}ms data=${dataAt - lockedAt}ms " +
                "init=${initAt - dataAt}ms deploy=${android.os.SystemClock.elapsedRealtime() - initAt}ms usable=$usable")
            if (usable) PreparationProgress.enter(PreparationProgress.Step.DONE)
            preparedInProcess = usable
            usable
        }
        // 语法模型不算部署输入（不用重编词库），会话却要重开才用得上（#1249：导入后说「正在应用」，其实要重启才生效）。
        // 重开会丢掉正在打的字：导入完时人可能已经在聊天了，等这个词打完，最多等一分钟。
        var waited = 0
        while (usable && waited++ < 200 && RimeEngine.getInstance().isTyping()) kotlinx.coroutines.delay(300L)
        val modelsReloaded = usable && RimeEngine.getInstance().reloadGrammarIfChanged()
        if (modelsReloaded) FileLogger.w(TAG, "applySchemaChanges: grammar changed, session reopened")
        val moved = moveOffDisabledSchema(context) != null
        // 什么都没变（导入的只是图片、重复点同一项）就不叫输入法重来一遍，免得键盘闪一下「正在加载」。
        val changed = moved || !wasDone || modelsReloaded || SettingsPreferences.getDeploymentHash(context) != before
        if (usable && changed) {
            val prefs = SettingsPreferences.getPrefsPublic(context)
            com.kingzcheung.xime.settings.RimeSwitcherHotkeys.invalidateCache()
            prefs.edit().putLong(DEPLOYMENT_REVISION, prefs.getLong(DEPLOYMENT_REVISION, 0L) + 1L).apply()
        }
        return usable
    }

    /** 当前方案不在启用列表里（刚被停用、卸载）：换到同语言还开着的方案，并记成该语言选中的条目。手写、英文不在列表里，不动。 */
    fun moveOffDisabledSchema(context: Context): String? {
        val current = SettingsPreferences.getCurrentSchema(context)
        val enabled = SchemaManager.getEnabledSchemas(context)
        // 键盘配置还没读进来时 isHandwritingSchema 认不出手写，再按方案本身的描述认一遍，不能把用户从手写换走。
        val handwriting = com.kingzcheung.xime.ui.keyboard.isHandwritingSchema(current) ||
            com.kingzcheung.xime.settings.InputProfiles.describe(current).layout.kind == com.kingzcheung.xime.settings.LayoutKind.HANDWRITING
        val fallback = replacementForDisabled(current, enabled, handwriting) ?: return null
        SettingsPreferences.setCurrentSchema(context, fallback)
        com.kingzcheung.xime.settings.InputModes.selectProfile(context, fallback)
        FileLogger.w(TAG, "Current schema $current is disabled, moved to $fallback")
        return fallback
    }

    /** 纯判断，可单测：[current] 已停用时换成哪个方案；不用换返回 null。 */
    internal fun replacementForDisabled(current: String, enabled: List<String>, handwriting: Boolean): String? {
        if (current.isBlank() || handwriting || current == com.kingzcheung.xime.settings.InputModes.ENGLISH) return null
        if (enabled.isEmpty() || current in enabled) return null
        return fallbackSchema(current, enabled, emptySet())?.takeIf { it != current }
    }

    /**
     * 启用的方案一个都没编译出来（比如从备份恢复了只开着导入方案的配置，这台机器上却没有那个方案的文件；
     * 11-16 用户截图：「部署失败：wanxiang（没有编译出 wanxiang.schema.yaml）」，键盘一直卡在「正在加载词库」）：
     * 把内置拼音加进启用列表并切过去，先让键盘能打字。原来的方案留在列表里，文件补齐后照常能用，
     * 提示里照旧写着它没编译出来。已经有能用的方案、内置拼音本身就在列表里时不动。
     */
    private fun addBuiltinWhenNothingCompiles(context: Context): Boolean {
        val build = RimePaths.activeBuild(context)
        val enabled = SchemaManager.getEnabledSchemas(context)
        val inputs = enabled.filter { it !in com.kingzcheung.xime.settings.CyimeInputDefaults.dependencies &&
            it != com.kingzcheung.xime.settings.InputModes.ENGLISH }
        if (inputs.any { missingBuildArtifact(build, it, RimePaths.edit(context)) == null }) return false
        val available = File(context.filesDir, "rime").listFiles().orEmpty()
            .filter { it.name.endsWith(".schema.yaml") }.map { it.name.removeSuffix(".schema.yaml") }.toSet()
        val native = SchemaManager.fallbackNativeSchema(available).firstOrNull()?.takeIf { it !in enabled } ?: return false
        SchemaManager.setEnabledSchemas(context, enabled + native)
        SettingsPreferences.setCurrentSchema(context, native)
        com.kingzcheung.xime.settings.InputModes.selectProfile(context, native)
        FileLogger.w(TAG, "No enabled schema compiled ($enabled), added built-in $native")
        return true
    }

    /** Restore Chinese packs without the optional English translator. Keep the user's requested
     * setting pending so the dictionary screen can explicitly retry it after a successful startup. */
    private fun retryWithoutCellEnglish(context: Context): Boolean {
        val manager = com.kingzcheung.xime.settings.CellDictionaryManager
        return try {
            val store = manager.store(context)
            val state = store.read()
            if (!state.appliedEnglish) return false
            manager.prepare(context, state.applied, english = false)
            store.markApplied(state.applied, english = false)
            FileLogger.w(TAG, "Optional English cell candidates disabled for Chinese startup")
            true
        } catch (e: Exception) {
            FileLogger.w(TAG, "Could not restore Chinese cell packs: ${e.message}")
            false
        }
    }

    /** Explicit repair from settings: initialize first, then validate both files and the live session. */
    suspend fun redeploy(context: Context): Boolean = preparationMutex.withLock {
        preparedInProcess = false
        SettingsPreferences.setDeploymentDone(context, false)
        recordProblem(context, "", usable = false)
        PreparationProgress.enter(PreparationProgress.Step.COPY)
        val (user, shared) = initializeRimeDataAsync(context)
        val engine = RimeEngine.getInstance()
        PreparationProgress.enter(PreparationProgress.Step.ENGINE)
        engine.initialize(user, shared)
        PreparationProgress.enter(PreparationProgress.Step.COMPILE, "重新编译全部词库")
        val success = synchronized(deploymentLock) {
            // 「重新部署(修复)」也重编方案列表：librime 只按秒级修改时间判断要不要重编，列表旧了它会一直认为不用编。
            dropCompiledSchemaList(context, "redeploy")
            // 编译前算：编的当中又改了文件，下次启动才认得出（同 ensureDeployment）。
            val checkedAt = System.currentTimeMillis()
            val hash = computeDeploymentHash(context)
            val usable = engine.deploy() && deploymentUsable(context)
            if (usable) storeDeploymentHash(context, hash, checkedAt = checkedAt)
            SettingsPreferences.setDeploymentDone(context, usable)
            usable
        }
        preparedInProcess = success
        if (success) PreparationProgress.enter(PreparationProgress.Step.DONE)
        if (success) {
            // An already-created IME may still be showing its failed-startup screen.
            val prefs = SettingsPreferences.getPrefsPublic(context)
            com.kingzcheung.xime.settings.RimeSwitcherHotkeys.invalidateCache()
            prefs.edit().putLong(DEPLOYMENT_REVISION, prefs.getLong(DEPLOYMENT_REVISION, 0L) + 1L).apply()
        }
        success
    }

    /**
     * 部署结果能不能用：会话建好，内置方案和当前方案都编译出来了。
     * 导入、下载的方案（如雾凇原包里的搜狗双拼）编译不出来时只记下来提示用户，不再连累整个输入法
     * 「部署失败」：以前任何一个启用方案缺产物，切回内置方案也一直失败。
     */
    private fun deploymentUsable(context: Context): Boolean {
        val engine = RimeEngine.getInstance()
        val enabled = SchemaManager.getEnabledSchemas(context)
        if (enabled.isEmpty()) return recordProblem(context, "部署失败：没有启用的输入方案", usable = false)
        if (!RimeEngine.isInitialized() || !engine.ensureSession(10_000L) || engine.getCurrentSchema().isBlank())
            return recordProblem(context, "部署失败：输入引擎没有建好会话" + storageHint(context), usable = false)
        val available = engine.getAvailableSchemas().toSet()
        val build = RimePaths.activeBuild(context)
        val broken = enabled.mapNotNull { id ->
            (missingBuildArtifact(build, id, RimePaths.edit(context)) ?: if (id !in available) NOT_IN_LIST else null)?.let { id to it }
        }.toMap()
        recordSchemaProblems(context, broken)
        if (broken.isEmpty()) return recordProblem(context, "", usable = true)
        if (broken.containsValue(NOT_IN_LIST)) logSchemaListDiagnostics(context, enabled, available)
        val current = SettingsPreferences.getCurrentSchema(context)
        // 一个方案编译不出来（内置的也一样）只提示它，不再挡住整个键盘：2026-11-02 用户手机上 14 键两个方案没编译出来，
        // 26 键明明能用，键盘却一直卡在「正在加载词库」。当前方案坏了就先换到同语言能用的方案。
        val fallback = if (current in broken) fallbackSchema(current, enabled, broken.keys) else current
        val usable = fallback != null
        if (fallback != null && fallback != current) SettingsPreferences.setCurrentSchema(context, fallback)
        val names = broken.entries.joinToString("；") { (id, reason) ->
            "${SchemaManager.getSchemaDisplayName(context, id) ?: id}（$id，$reason）"
        }
        FileLogger.w(TAG, "Deployment problems: $broken, current=$current, fallback=$fallback, " +
            "free=${context.filesDir.usableSpace / (1L shl 20)}MB")
        val message = if (usable) "这些方案没有编译成功，暂时不能用：$names。其他方案正常；" +
            (if (broken.keys.any { isAppSchema(context, it) }) "可在「已安装的方案」点「重新部署(修复)」重试。" else "可在「已安装的方案」停用或卸载它们。") +
            storageHint(context)
            else "部署失败：$names。" + storageHint(context)
        return recordProblem(context, message, usable)
    }

    /** 当前方案没编译出来时换用的方案：同语言优先，其次任一能用的输入方案；都不能用返回 null。 */
    internal fun fallbackSchema(current: String, enabled: List<String>, broken: Set<String>): String? {
        val working = enabled.filter {
            it !in broken && !com.kingzcheung.xime.settings.CyimeInputDefaults.isDependency(it) &&
                it != com.kingzcheung.xime.settings.InputModes.ENGLISH
        }
        val language = com.kingzcheung.xime.settings.InputLanguage.forSchema(current)
        return working.firstOrNull { com.kingzcheung.xime.settings.InputLanguage.forSchema(it) == language } ?: working.firstOrNull()
    }

    /** CyIME 自带或自己生成的方案：编译失败多半是它引用的文件被改坏，提示里让用户重试而不是卸载。 */
    internal fun isAppSchema(context: Context, id: String): Boolean =
        id in com.kingzcheung.xime.settings.ChineseSchemas.ids || id in com.kingzcheung.xime.settings.CyimeInputDefaults.recommended ||
            com.kingzcheung.xime.settings.DoublePinyinSchemes.isGenerated(id) ||
            // 双拼停顿纠错索引（cyime_pause_*）等依赖方案也是 CyIME 生成的，不列进「导入方案的语言」。
            com.kingzcheung.xime.settings.CyimeInputDefaults.isDependency(id) ||
            com.kingzcheung.xime.settings.CustomKeyboardLayouts.isCustom(id) || bundledSchemaIds(context).contains(id)

    @Volatile private var bundledSchemaIdsCache: Set<String>? = null
    private fun bundledSchemaIds(context: Context): Set<String> = bundledSchemaIdsCache ?: runCatching {
        context.assets.open("rime-bundled-manifest.tsv").bufferedReader().useLines { lines ->
            lines.mapNotNull { it.substringAfterLast('\t').takeIf { name -> name.endsWith(".schema.yaml") && '/' !in name } }
                .map { it.removeSuffix(".schema.yaml") }.toSet()
        }
    }.getOrDefault(emptySet()).also { bundledSchemaIdsCache = it }

    /** 剩余空间太少时词库编译会写不完（部署每次都失败、有些字打不出来），提示里带上。 */
    private fun storageHint(context: Context): String {
        val freeMb = context.filesDir.usableSpace / (1L shl 20)
        return if (freeMb < LOW_STORAGE_MB) "手机剩余空间只有 $freeMb MB，词库编译可能写不下，请先清理空间再到「已安装的方案」点「重新部署(修复)」。" else ""
    }
    private const val LOW_STORAGE_MB = 300L

    private fun recordProblem(context: Context, message: String, usable: Boolean): Boolean {
        if (message.isNotEmpty()) FileLogger.w(TAG, message)
        SettingsPreferences.getPrefsPublic(context).edit().putString(DEPLOYMENT_PROBLEM, message).apply()
        return usable
    }

    /** 上次部署留下的说明；空表示没有问题。 */
    fun deploymentProblem(context: Context): String =
        SettingsPreferences.getPrefsPublic(context).getString(DEPLOYMENT_PROBLEM, "").orEmpty()

    /** 部署过程抛出异常（文件读写、内置资源校验等）时也留下原因，不再只显示「部署失败」。 */
    fun recordFailure(context: Context, error: Throwable) {
        recordProblem(context, "部署失败：${error.message ?: error.javaClass.simpleName}" + storageHint(context), usable = false)
    }

    /** Apply the selected supplemental dictionaries through the same serialized deployment path. */
    suspend fun applyCellDictionaries(context: Context): Boolean = preparationMutex.withLock {
        val manager = com.kingzcheung.xime.settings.CellDictionaryManager
        val store = manager.store(context)
        val selected = store.read()
        preparedInProcess = false
        val (user, shared) = initializeRimeDataAsync(context, restoreCellDictionaries = false)
        val engine = RimeEngine.getInstance()
        engine.initialize(user, shared)
        synchronized(deploymentLock) {
            store.activate(selected.selected, selected.selectedEnglish) { ids, english, revision ->
                val bindings = manager.prepare(context, ids, english, revision)
                // Recreate the live session, as ordinary incremental maintenance retains loaded tables.
                // Native compilation still reuses unchanged dictionaries by checksum.
                val checkedAt = System.currentTimeMillis()
                val hash = computeDeploymentHash(context)
                val usable = engine.deploy() && deploymentUsable(context) &&
                    manager.verify(context, bindings)
                SettingsPreferences.setDeploymentDone(context, usable)
                check(usable) { "词库编译失败，已保留待应用选择" }
                storeDeploymentHash(context, hash, checkedAt = checkedAt)
                preparedInProcess = true
            }
        }
        val prefs = SettingsPreferences.getPrefsPublic(context)
        com.kingzcheung.xime.settings.RimeSwitcherHotkeys.invalidateCache()
        prefs.edit().putLong(DEPLOYMENT_REVISION, prefs.getLong(DEPLOYMENT_REVISION, 0L) + 1L).apply()
        com.kingzcheung.xime.service.VoiceUserWords.refreshAsync(context)
        true
    }

    suspend fun initializeRimeDataAsync(context: Context, restoreCellDictionaries: Boolean = true): Pair<String, String> = assetInitializationMutex.withLock {
        val rimeDir = File(context.filesDir, "rime")
        
        // 迁移旧目录结构 (rime/shared/ + rime/user/) → 单一 rime/ 目录
        migrateOldStructure(context, rimeDir)
        
        // 迁移旧版 market 目录（rime/market/ → market/）
        migrateOldMarketDir(context)
        
        if (!rimeDir.exists()) {
            rimeDir.mkdirs()
        }
        
        // Settings/IME may query schemas concurrently while the directory is only half copied.
        // Readers must not persist a legacy/empty schema list or consume migration flags then.
        val installing = File(rimeDir, SchemaManager.ASSET_INSTALL_MARKER)
        installing.writeText("installing")
        PreparationProgress.touch("检查安装包里的方案文件")
        copyAssetsToRimeDir(context, rimeDir)
        PreparationProgress.touch("核对内置词库和模型")
        val bundledStartedAt = android.os.SystemClock.elapsedRealtime()
        val bundledChanged = com.kingzcheung.xime.settings.BundledRimeSync.install(
            rimeDir, File(context.filesDir, "rime-upgrade-backups"),
            com.kingzcheung.xime.model.CandidateModelAssets.filterBundledManifest(context,
                context.assets.open("rime-bundled-manifest.tsv").bufferedReader().use { it.readText() }),
        ) { context.assets.open(it) }
        importWubiWords(rimeDir)
        // 进共享日志：升级后第一次弹键盘慢时，看内置资源核对、替换用了多久。
        if (bundledChanged) FileLogger.w(TAG, "Bundled assets updated in ${android.os.SystemClock.elapsedRealtime() - bundledStartedAt}ms")
        // 扩展汉字由设备的实际字体决定。只在系统或字表更新后重建，索引失败不能挡住输入法。
        try {
            val paint by lazy { android.graphics.Paint() }
            ExtendedHanziGlyphs.prepare(rimeDir, android.os.Build.FINGERPRINT) { paint.hasGlyph(it) }
        } catch (e: Exception) {
            FileLogger.e(TAG, "Cannot check optional character glyphs", e)
        }
        // 日语词典装不上只影响日语转换，不能连累其它输入方案启动。
        // 词典和引擎在安装包里或是「日语」插件下载的（JapanesePack）；告诉日语翻译器下载的引擎在哪。
        PreparationProgress.touch("安装日语词典")
        try {
            com.kingzcheung.xime.settings.JapanesePack.exportLibraryPath(context)
            com.kingzcheung.xime.settings.JapanesePack.installDictionary(context)
        } catch (e: Exception) {
            FileLogger.e(TAG, "Failed to install the Japanese dictionary", e)
        }
        // Optional downloads become available at the normal engine initialization boundary.
        // Never restart or replay an active editor merely because a model download finished.
        PreparationProgress.touch("安装候选模型")
        com.kingzcheung.xime.model.CandidateModelAssets.installAvailable(context)
        com.kingzcheung.xime.model.CandidateModelAssets.dropSupersededDownloads(context)
        com.kingzcheung.xime.settings.ChineseSchemas.installOptionalLayoutSchemas(context, rimeDir)
        com.kingzcheung.xime.settings.DoublePinyinSchemes.install(context, rimeDir)
        check(installing.delete()) { "Cannot finish bundled asset installation" }
        // 内置排列和自建布局是中文26键方案的副本：26 键方案随版本更新后，按当前方案重新生成，不停在旧快照。
        com.kingzcheung.xime.settings.CustomKeyboardLayouts.followBaseSchema(context)
        com.kingzcheung.xime.settings.CustomKeyboardLayouts.enableMeasuredCorrection(context)
        // F1: assets 会用内置 default.yaml 覆盖，这里把启用方案重新写回 schema_list
        SchemaManager.applyEnabledSchemasToDefaultYaml(context)
        // 为所有启用方案打个人词库补丁
        PreparationProgress.touch("写入方案设置和个人词库补丁")
        PersonalDictManager.ensureSchemaPacks(context)
        // 模糊音等拼写补丁：新建的布局、随版本更新的方案规则都按当前开关重写一遍，没变不写。
        try {
            com.kingzcheung.xime.settings.SpellingPatches.sync(context, rimeDir)
        } catch (e: Exception) {
            FileLogger.e(TAG, "Failed to sync spelling patches", e)
        }
        // 方案包自带的标点表：和上面的模糊音、纠错补丁分开写，那些开关怎么关都不影响；没变不写。
        try {
            com.kingzcheung.xime.settings.PackageDefaults.sync(context, rimeDir)
        } catch (e: Exception) {
            FileLogger.e(TAG, "Failed to sync package punctuation", e)
        }
        // 内置分类词库（如明日方舟）随 APK 更新，新装默认都关着；失败不影响输入法启动。
        try {
            com.kingzcheung.xime.settings.CellDictionaryManager.syncBuiltins(context)
        } catch (e: Exception) {
            FileLogger.e(TAG, "Failed to sync built-in cell dictionaries", e)
        }
        // 分类词库合不进某个方案（比如方案自定义文件写法不支持）时，prepare 一个文件都不写、原样保留上次的配置；
        // 这是配置问题，重试也不会好，不能因此卡住整个键盘。「导入的词库」页点「应用更改」时仍会显示原因。
        PreparationProgress.touch("合并分类词库")
        if (restoreCellDictionaries) try {
            com.kingzcheung.xime.settings.CellDictionaryManager.prepare(context)
        } catch (e: Exception) {
            FileLogger.w(TAG, "Cell dictionaries not merged, previous config kept: ${e.message}")
            retryWithoutCellEnglish(context)
        }
        // 内置资源替换后部署哈希变了，由 ensureDeployment 增量维护：librime 按源文件校验和只重编变了的词库。

        // 引擎的用户目录放学习记录和源文件，共享目录是正在用的成品（脚本、opencc、词表只从这里读）。
        Pair(RimePaths.user(context).absolutePath, RimePaths.active(context).absolutePath)
    }

    /**
     * 统一部署入口（进程内互斥）：
     * - 部署 hash 一致 → build 已是最新，对齐 deploymentDone 标记，跳过编译；
     * - hash 缺失/不一致 → 优先增量维护（librime 按文件时间戳只编译变更），
     *   仅当 build 缺失/为空或增量失败时才清空全量编译。
     *
     * 必须由调用方保证 engine 已 initialize（deploy() 未初始化时返回 false）。
     * 该入口被 Application 预初始化与输入法服务共享，配合 deploymentLock
     * 避免两者并发触发两次全量编译。
     */
    fun ensureDeployment(context: Context): Boolean {
        synchronized(deploymentLock) {
            if (!RimeEngine.isInitialized()) {
                SettingsPreferences.setDeploymentDone(context, false)
                return recordProblem(context, "部署失败：输入引擎未初始化" + storageHint(context), usable = false)
            }
            val buildDir = RimePaths.candidateBuild(context)
            val damaged = removeBrokenBuildArtifacts(buildDir)
            if (damaged.isNotEmpty()) {
                SettingsPreferences.setDeploymentHash(context, "")
                FileLogger.w(TAG, "Rebuilding damaged Rime cache: ${damaged.joinToString()}")
            }
            val hashStartedAt = android.os.SystemClock.elapsedRealtime()
            val hashStartedWall = System.currentTimeMillis()
            val currentHash = computeDeploymentHash(context)
            val storedHash = SettingsPreferences.getDeploymentHash(context)
            val hashMs = android.os.SystemClock.elapsedRealtime() - hashStartedAt
            // 部署只写 build/，不改这些输入：哈希、分方案摘要各算一次，存的时候直接用，不再把词典整个读两三遍。
            // 用部署前算的值也更稳：部署期间设置页又改了文件时，存的是旧哈希，下次照样会重新部署。
            val parts by lazy { deploymentParts(context) }
            if (damaged.isEmpty() && currentHash.isNotEmpty() && currentHash == storedHash && deploymentUsable(context)) {
                // 升级前部署的还没有分方案摘要：补存一次，下次启停方案就能走快路。
                if (storedDeploymentParts(context) == null) storeDeploymentParts(context)
                storeFastPathStamps(context, hashStartedWall)
                SettingsPreferences.setDeploymentDone(context, true)
                return true
            }
            // 进共享日志：每次冷启动都走到这里（哈希每次都变）就是「每次开键盘都要等半分钟」。
            FileLogger.w(TAG, "Deployment hash ${if (storedHash.isEmpty()) "missing" else if (currentHash == storedHash) "same, build unusable" else "changed"}" +
                " damaged=${damaged.size} hashMs=$hashMs changedSince=${changedSinceHash(context)}")
            val buildExists = buildDir.exists() && buildDir.listFiles()?.isNotEmpty() == true
            val engine = RimeEngine.getInstance()
            // librime 不报进度：看 build 目录里正在写哪个文件、启用方案的词典写完了几个，报给设置向导。
            val stopWatching = PreparationProgress.watchBuild(buildDir,
                PreparationProgress.enabledDictionaries(File(context.filesDir, "rime"), SchemaManager.getEnabledSchemas(context)))
            try {
            var deployed: Boolean
            // 只启停了方案、或只改了留着的方案的补丁：快路只重编方案列表和新开、改了的方案，几秒内完；不行再走下面原来的部署。
            val quick = if (buildExists && damaged.isEmpty()) quickSchemaListChange(context, parts) else null
            val quickStartedAt = android.os.SystemClock.elapsedRealtime()
            val quickDone = quick != null && engine.deploySchemaListChange(quick.added + quick.changed) &&
                (quick.added + quick.changed).all { missingBuildArtifact(buildDir, it, RimePaths.edit(context)) == null }
            if (quick != null) FileLogger.w(TAG, "Quick schema list update +${quick.added} -${quick.removed} ~${quick.changed} " +
                "${if (quickDone) "done" else "failed, falling back"} in ${android.os.SystemClock.elapsedRealtime() - quickStartedAt} ms")
            // 编译出的方案列表少了启用的方案：librime 按秒级修改时间判断 default.yaml 要不要重编，
            // 列表旧了它可能一直认为不用编（11-15 首道双拼一直「不在部署结果的方案列表里」）。删掉编译出的列表再部署。
            val staleList = !quickDone && buildExists && damaged.isEmpty() && dropStaleSchemaList(context)
            if (quickDone) {
                deployed = true
            } else if (staleList) {
                deployed = engine.deploy()
            } else if (buildExists && damaged.isEmpty()) {
                // build 已就位但配置有变化：增量维护，只编译变更的 schema/dict，
                // 避免 custom.yaml 补丁等小幅改动触发 60MB 词库全量重编译（持锁 30s+）。
                FileLogger.w(TAG, "Build exists, running incremental maintenance")
                val compileStartedAt = android.os.SystemClock.elapsedRealtime()
                if (engine.deployIncremental()) {
                    // 进共享日志：打开一个方案后要等多久（用户 11-23「等十几秒才切过去」），编译占了几秒。
                    FileLogger.w(TAG, "Incremental maintenance done in ${android.os.SystemClock.elapsedRealtime() - compileStartedAt} ms")
                    deployed = true
                } else {
                    FileLogger.w(TAG, "Incremental maintenance failed, falling back to full deploy")
                    buildDir.deleteRecursively()
                    buildDir.mkdirs()
                    deployed = engine.deploy()
                }
            } else {
                FileLogger.w(TAG, "Build directory missing, empty or damaged, running full deploy")
                buildDir.mkdirs()
                deployed = engine.deploy()
            }
            if (!deployed) {
                SettingsPreferences.setDeploymentDone(context, false)
                return recordProblem(context, "部署失败：词库编译未完成" + storageHint(context), usable = false)
            }
            var usable = deploymentUsable(context)
            // 部署完列表还是少了启用的方案：再重编一次列表、整个部署一遍（会话先关掉），只试这一次。
            if (schemaProblems(context).containsValue(NOT_IN_LIST) && dropCompiledSchemaList(context, "still stale after deploy")) {
                deployed = engine.deploy()
                usable = deployed && deploymentUsable(context)
            }
            if (usable) {
                storeDeploymentHash(context, currentHash, parts, hashStartedWall)
                SettingsPreferences.setDeploymentDone(context, true)
                return true
            }
            SettingsPreferences.setDeploymentDone(context, false)
            return false
            } finally { stopWatching() }
        }
    }

    /**
     * 编译出的 default.yaml 里的方案列表（只读文件，不经引擎）；没有这个文件或没有列表时为 null。
     * librime 写出的是块格式：`schema_list:` 下每项一行 `- schema: id`（可能带 case 等别的键）。
     */
    internal fun compiledSchemaList(text: String): List<String>? {
        val lines = text.lines()
        val header = lines.indexOfFirst { it.trimEnd() == "schema_list:" }
        if (header < 0) return null
        val item = Regex("""^\s*(?:-\s*)?\{?\s*schema:\s*["']?([^"',}\s#]+)""")
        return lines.drop(header + 1).takeWhile { it.isBlank() || it.first().isWhitespace() || it.startsWith("-") }
            .mapNotNull { item.find(it)?.groupValues?.get(1) }
    }

    /** 编译出的方案列表，默认看正在用的那份（键盘里有哪些）。 */
    fun compiledSchemaList(context: Context, build: File = RimePaths.activeBuild(context)): List<String>? =
        File(build, "default.yaml").takeIf { it.isFile }
            ?.let { runCatching { compiledSchemaList(it.readText()) }.getOrNull() }

    /**
     * 纯判断，可单测：启用了、也编译过（[built]），编译出的列表里却没有的方案。读不到列表时不判（交给部署）。
     * 没编译过的（刚打开、文件缺了）不算：那是正常的增量部署要做的事，不用为它整个重来。
     */
    internal fun missingFromCompiledList(enabled: List<String>, compiled: List<String>?, built: (String) -> Boolean): List<String> =
        if (compiled == null) emptyList() else enabled.filter { it !in compiled && built(it) }

    private fun dropStaleSchemaList(context: Context): Boolean {
        val build = RimePaths.candidateBuild(context)
        val missing = missingFromCompiledList(SchemaManager.getEnabledSchemas(context), compiledSchemaList(context, build)) {
            File(build, "$it.schema.yaml").isFile
        }
        return missing.isNotEmpty() && dropCompiledSchemaList(context, "missing $missing")
    }

    private fun dropCompiledSchemaList(context: Context, why: String): Boolean {
        val compiled = File(RimePaths.candidateBuild(context), "default.yaml")
        if (!compiled.isFile) return false
        FileLogger.w(TAG, "Recompiling the schema list ($why)")
        return compiled.delete()
    }

    private fun recordSchemaProblems(context: Context, problems: Map<String, String>) {
        val json = org.json.JSONObject().apply { problems.forEach { (id, reason) -> put(id, reason) } }
        SettingsPreferences.getPrefsPublic(context).edit().putString(DEPLOYMENT_SCHEMA_PROBLEMS, json.toString()).apply()
    }

    /** 上次部署没生效的方案和原因；没有问题时为空。 */
    fun schemaProblems(context: Context): Map<String, String> = runCatching {
        val json = org.json.JSONObject(SettingsPreferences.getPrefsPublic(context).getString(DEPLOYMENT_SCHEMA_PROBLEMS, "{}").orEmpty())
        json.keys().asSequence().associateWith { json.getString(it) }
    }.getOrDefault(emptyMap())

    /**
     * 方案编译出来了却不在方案列表里时，把三方的列表和文件时间写进日志：启用列表、编译出的文件、引擎读到的。
     * 文件里有、引擎读到的没有，是引擎还拿着旧列表；文件里也没有，是列表没重编。
     */
    private fun logSchemaListDiagnostics(context: Context, enabled: List<String>, available: Set<String>) {
        val rime = File(context.filesDir, "rime")
        val compiled = File(RimePaths.candidateBuild(context), "default.yaml")
        fun time(file: File) = file.takeIf { it.isFile }?.lastModified()?.div(1000) ?: 0
        val stamps = compiled.takeIf { it.isFile }?.readLines().orEmpty()
            .dropWhile { it.trim() != "timestamps:" }.drop(1).takeWhile { it.startsWith("    ") }.joinToString(",") { it.trim() }
        FileLogger.w(TAG, "Schema list mismatch: enabled=$enabled compiledFile=${compiledSchemaList(context, RimePaths.candidateBuild(context))} " +
            "engine=${available.sorted()} mtime default.yaml=${time(File(rime, "default.yaml"))} " +
            "default.custom.yaml=${time(File(rime, "default.custom.yaml"))} build/default.yaml=${time(compiled)} recorded=[$stamps]")
    }
    
    fun initializeRimeData(context: Context): Pair<String, String> = runBlocking {
        initializeRimeDataAsync(context)
    }

    fun storeDeploymentHash(context: Context, hash: String,
                            parts: Map<String, String>? = null, checkedAt: Long) {
        if (hash.isNotEmpty()) {
            // 三条部署的路（启动、「重新部署」、应用词库）都从这里记下结果：上次记下以后新编的文件马上写进闪存。
            flushBuildArtifacts(RimePaths.candidateBuild(context),
                SettingsPreferences.getPrefsPublic(context).getLong(DEPLOYMENT_HASH_AT, 0L) - 1000L)
            SettingsPreferences.setDeploymentHash(context, hash)
            storeDeploymentParts(context, parts ?: deploymentParts(context))
            val editor = SettingsPreferences.getPrefsPublic(context).edit()
            // 记开始算哈希的时刻，不是编完的时刻：编译要几秒到几十秒，当中改的文件不在这份哈希里，要算「改过」。
            // 算的当中在文件浏览器里删过文件（[requireFullStart]）：这份哈希不算数，记号留着。
            if (!fullStartAskedSince(context, checkedAt))
                editor.putLong(DEPLOYMENT_HASH_AT, checkedAt - 50L).remove(FULL_START_ASKED_AT)
            val apkStamp = currentApkStamp(context)
            if (apkStamp.isNotEmpty()) editor.putString(DEPLOYED_APK_STAMP, apkStamp)
            val osFp = android.os.Build.FINGERPRINT.orEmpty()
            if (osFp.isNotEmpty()) editor.putString(DEPLOYED_OS_FINGERPRINT, osFp)
            editor.apply()
        }
    }

    /**
     * 哈希刚核对过、和部署时一样：补上快路要的版本标记，并把「核对过」的时刻推到这次开始算之前（[checkedAt]）。
     * 时刻以前只在真部署时记。部署以后原样重写过一次的文件（模糊音补丁）内容没变、不会再部署，却永远算「改过」，快路一直走不上。
     */
    private fun storeFastPathStamps(context: Context, checkedAt: Long) {
        val prefs = SettingsPreferences.getPrefsPublic(context)
        val editor = prefs.edit()
        var dirty = false
        val apkStamp = currentApkStamp(context)
        if (apkStamp.isNotEmpty() && prefs.getString(DEPLOYED_APK_STAMP, "") != apkStamp) {
            editor.putString(DEPLOYED_APK_STAMP, apkStamp)
            dirty = true
        }
        val osFp = android.os.Build.FINGERPRINT.orEmpty()
        if (osFp.isNotEmpty() && prefs.getString(DEPLOYED_OS_FINGERPRINT, "") != osFp) {
            editor.putString(DEPLOYED_OS_FINGERPRINT, osFp)
            dirty = true
        }
        // 留 50 毫秒：文件时间取自内核的粗时钟，比 currentTimeMillis 早几毫秒，算的当中被改的文件不能漏过。
        if (prefs.getLong(DEPLOYMENT_HASH_AT, 0L) != checkedAt - 50L && !fullStartAskedSince(context, checkedAt)) {
            editor.putLong(DEPLOYMENT_HASH_AT, checkedAt - 50L).remove(FULL_START_ASKED_AT)
            dirty = true
        }
        if (dirty) editor.apply()
    }

    private const val DEPLOYMENT_HASH_AT = "rime_deployment_hash_at"
    internal const val DEPLOYED_APK_STAMP = "rime_deployed_apk_stamp"
    internal const val DEPLOYED_OS_FINGERPRINT = "rime_deployed_os_fingerprint"

    /** 上次存哈希之后改过的部署输入文件（只记文件名，最多 12 个）：查「为什么又重新部署」、能不能走冷启快路。 */
    internal fun changedSinceHash(context: Context): String {
        val since = SettingsPreferences.getPrefsPublic(context).getLong(DEPLOYMENT_HASH_AT, 0L)
        return changedSince(File(context.filesDir, "rime"), since)
    }

    /** 在文件浏览器里存过、删过 rime/ 里的文件：下次起进程完整核对一遍。删掉的文件从时间上看不出来，lua、txt 也不在 [changedSince] 里。 */
    fun requireFullStart(context: Context) {
        SettingsPreferences.getPrefsPublic(context).edit().putLong(DEPLOYMENT_HASH_AT, 1L)
            .putLong(FULL_START_ASKED_AT, System.currentTimeMillis()).apply()
    }

    /** 这次核对开始（[checkedAt]）以后才要求过完整核对：正在跑的部署记下结果时不能把那个记号盖掉（12-26 复查）。 */
    private fun fullStartAskedSince(context: Context, checkedAt: Long): Boolean =
        SettingsPreferences.getPrefsPublic(context).getLong(FULL_START_ASKED_AT, 0L) >= checkedAt - 50L

    private const val FULL_START_ASKED_AT = "rime_full_start_asked_at"

    /**
     * user.yaml 不算：它是引擎自己记的状态（上次的方案、开关），不是编译词库用的。每次起引擎选方案都会重写它，
     * 算进来的话冷启快路（[canUseColdStartFastPath]）装好以后的第二次启动起就再也走不上，每次都要把词典整个读一遍算哈希。
     */
    internal fun changedSince(rimeDir: File, since: Long): String {
        // 记下的时刻比现在还晚：手机的日期往回调过，按它比什么都像没改过，不能信。
        if (since <= 0L || since > System.currentTimeMillis()) return "unknown"
        val state = File(rimeDir, "user.yaml")
        // 「我的短语」原稿：九键、14 键、双拼各自换算的那几份只在完整核对时重做。
        val phrases = File(rimeDir, "custom_phrase.txt")
        val changed = rimeDir.walkTopDown().onEnter { it == rimeDir || it.name !in setOf("build", "market") }
            .filter { it.isFile && it.lastModified() > since && (it.name.endsWith(".yaml") && it != state || it == phrases) }
            .map { it.relativeTo(rimeDir).invariantSeparatorsPath }.sorted().toList()
        return if (changed.isEmpty()) "none" else changed.take(12).joinToString(",") + if (changed.size > 12) ",+${changed.size - 12}" else ""
    }

    /**
     * 部署产物完整性检查（半成品检测）：librime 的 table/prism 产物文件头是固定
     * magic（"Rime::Table/" / "Rime::Prism/"，Metadata.format 位于文件偏移 0）。
     * 部署进行中进程被杀会留下空文件或截断的半成品——其 mtime 比源文件新，
     * librime 增量维护会视为"已是最新"而跳过重编，导致该方案查询永远零命中
     * （症状：九键方案切换正常、按键进 buffer，但候选恒空、候选栏恒 IDLE）。
     */
    internal fun isBrokenBuildArtifact(file: File): Boolean {
        val expectedMagic = when {
            file.name.endsWith(".prism.bin") -> "Rime::Prism/"
            file.name.endsWith(".table.bin") -> "Rime::Table/"
            // 反查表没有固定文件头，只查末尾。
            file.name.endsWith(".reverse.bin") -> ""
            // 未知类型（如日志）不判损坏，避免误删触发部署循环
            else -> return false
        }
        if (!file.isFile || file.length() == 0L) return true
        if (file.length() < expectedMagic.length) return true
        return try {
            java.io.FileInputStream(file).use { input ->
                val head = ByteArray(expectedMagic.length)
                var read = 0
                while (read < head.size) {
                    val n = input.read(head, read, head.size - read)
                    if (n < 0) return true
                    read += n
                }
                !String(head, Charsets.US_ASCII).startsWith(expectedMagic)
            } || endsInUnwrittenBlock(file)
        } catch (_: IOException) {
            // 读不了不臆断损坏，交由 librime 运行时自检兜底
            false
        }
    }

    /**
     * 断电时长度已经记下、内容没落盘，后半截读出来全是 0：文件头还对，打「你好」出来的却是乱的
     * （升级检查 12-22 的「音节表后一半没落盘」）。这三种文件末尾都是字符串表，正常最多十几个 0。
     */
    private fun endsInUnwrittenBlock(file: File): Boolean = java.io.RandomAccessFile(file, "r").use { input ->
        if (input.length() < UNWRITTEN_TAIL) return false
        val tail = ByteArray(UNWRITTEN_TAIL)
        input.seek(input.length() - tail.size)
        input.readFully(tail)
        tail.all { it == 0.toByte() }
    }

    private const val UNWRITTEN_TAIL = 64

    /**
     * 编好的词库马上写进闪存。librime 用内存映射写，不催的话系统过半分钟才落盘，这时断电、强制重启就留下上面那种文件。
     * 放在后台线程：六七十兆要写零点几秒，不让键盘等它；写不成也不影响这次打字。
     */
    private fun flushBuildArtifacts(buildDir: File, since: Long) {
        kotlin.concurrent.thread(name = "rime-build-sync", isDaemon = true) {
            buildDir.listFiles().orEmpty().filter { it.isFile && it.lastModified() >= since }.forEach { file ->
                runCatching { java.io.FileInputStream(file).use { it.fd.sync() } }
            }
        }
    }

    internal fun removeBrokenBuildArtifacts(buildDir: File): List<String> {
        val damaged = buildDir.listFiles().orEmpty().filter { it.isFile && isBrokenBuildArtifact(it) }
        for (file in damaged) check(file.delete()) { "无法清理损坏的编译文件 ${file.name}" }
        return damaged.map { it.name }
    }

    fun isDeploymentComplete(context: Context): Boolean = synchronized(deploymentLock) {
        val buildDir = RimePaths.candidateBuild(context)
        if (!buildDir.exists()) return false

        val enabledSchemas = SchemaManager.getEnabledSchemas(context)
        if (enabledSchemas.isEmpty()) return false

        // 损坏产物统一扫描：*.prism.bin / *.table.bin 存在但 magic 不对（部署中断
        // 半成品）→ 删除并判定未完成。产物被删除后 librime 增量维护才会重建它；
        // 同时清 stored hash，避免 ensureDeployment 因 hash 一致而短路跳过重建。
        // 词典产物按 dictionary 名生成，可能与 schemaId 不同名（如 t9_pinyin 用
        // pinyin_simp 词典），故扫描整个 build 目录而非按方案枚举。
        if (removeBrokenBuildArtifacts(buildDir).isNotEmpty()) {
            SettingsPreferences.setDeploymentHash(context, "")
            return false
        }

        for (schemaId in enabledSchemas) {
            if (!File(buildDir, "$schemaId.prism.bin").exists() &&
                !File(buildDir, "$schemaId.schema.yaml").exists()) {
                return false
            }
        }

        if (!hasRequiredBuildArtifacts(context)) return false
        val currentHash = computeDeploymentHash(context)
        if (currentHash.isEmpty()) return false

        val storedHash = SettingsPreferences.getDeploymentHash(context)
        if (storedHash.isEmpty()) {
            SettingsPreferences.setDeploymentHash(context, currentHash)
            return true
        }

        if (currentHash != storedHash) {
            return false
        }

        return true
    }

    /** A compiled YAML alone is not a usable dictionary. Never cache that as ready. */
    internal fun hasRequiredBuildArtifacts(context: Context): Boolean {
        val build = RimePaths.candidateBuild(context)
        val enabled = SchemaManager.getEnabledSchemas(context)
        return enabled.isNotEmpty() && enabled.all { missingBuildArtifact(build, it, RimePaths.edit(context)) == null }
    }

    /** 方案没编译出来时返回缺的是什么（给用户看的一句），齐全时返回 null。[build] 是编译结果，[sources] 是放方案文件的编辑区。 */
    internal fun missingBuildArtifact(build: File, id: String, sources: File): String? {
        val schema = File(build, "$id.schema.yaml")
        // 方案文件本身就不在（从备份恢复了导入方案的启用记录，文件没跟过来）：说清要重新导入，不是编译出错。
        if (!schema.isFile) return if (!File(sources, "$id.schema.yaml").isFile)
            "这台设备上没有 $id.schema.yaml，请重新导入这个方案" else "没有编译出 $id.schema.yaml"
        val chinese = id in com.kingzcheung.xime.settings.ChineseSchemas.ids
        val translator = Regex("""(?ms)^translator:\s*\n(.*?)(?=^\S|\z)""")
            .find(schema.readText())?.groupValues?.get(1) ?: return if (chinese) "方案里没有 translator" else null
        fun value(key: String) = Regex("(?m)^  $key: *([^#\r\n]+)")
            .find(translator)?.groupValues?.get(1)?.trim()?.trim('"', '\'')
        val dictionary = value("dictionary")?.takeIf { it.isNotBlank() } ?: return if (chinese) "方案里没有词库" else null
        val prism = value("prism") ?: dictionary
        return listOf(File(build, "$dictionary.table.bin"), File(build, "$prism.prism.bin"))
            .firstOrNull { !it.isFile || isBrokenBuildArtifact(it) }?.let { "缺少 ${it.name}" }
    }

    private fun fileUpdateDigest(digest: java.security.MessageDigest, file: File) {
        if (!file.exists()) return
        java.io.FileInputStream(file).use { input ->
            java.security.DigestInputStream(input, digest).use { dis ->
                val buffer = ByteArray(8192)
                while (dis.read(buffer) != -1) { }
            }
        }
    }

    /**
     * 只启停了方案、或只改了留着的方案自己的文件时：新开的（要编译）、关掉的（只从列表拿掉）、
     * 留着但方案文件或补丁变了的（[changed]，同新开的一样只重编它自己）。
     */
    internal data class SchemaListChange(val added: List<String>, val removed: List<String>,
                                         val changed: List<String> = emptyList())

    private const val DEPLOYMENT_PARTS = "rime_deployment_parts"
    /** [deploymentParts] 里方案以外的部分（内置资源版本、全部词典、default 里方案列表以外的内容）。 */
    internal const val SHARED_PART = ""

    /**
     * 部署输入按方案拆开的摘要，和部署哈希同时存（[storeDeploymentHash]）：下次哈希变了时比一比，
     * 看是不是只启停了方案（[schemaListChange]）。方案列表本身不算进去。
     */
    private fun deploymentParts(context: Context): Map<String, String> {
        val rimeDir = File(context.filesDir, "rime")
        fun hex(digest: java.security.MessageDigest) = digest.digest().joinToString("") { String.format("%02x", it) }
        val shared = java.security.MessageDigest.getInstance("SHA-256")
        fileUpdateDigest(shared, File(rimeDir, ".cyime-bundled-revision"))
        rimeDir.listFiles()?.filter { it.isFile && it.name.endsWith(".dict.yaml") }?.sortedBy { it.name }?.forEach {
            shared.update(it.name.toByteArray())
            fileUpdateDigest(shared, it)
        }
        // 导入的语法模型（.gram，如万象 wanxiang-lts-zh-hans.gram）变更须失效部署哈希与冷启快路径（#1249）。
        rimeDir.listFiles()?.filter { it.isFile && it.name.endsWith(".gram", ignoreCase = true) }?.sortedBy { it.name }?.forEach {
            shared.update("gram:${it.name}:${it.length()}:${it.lastModified()}".toByteArray())
        }
        rimeDir.walkTopDown().onEnter { it == rimeDir || it.name !in setOf("build", "market") }
            .filter { it.isFile && it.parentFile != rimeDir && it.name.endsWith(".dict.yaml") }
            .sortedBy { it.relativeTo(rimeDir).path }.forEach {
                shared.update("${it.relativeTo(rimeDir).invariantSeparatorsPath}:${it.length()}:${it.lastModified()}".toByteArray())
            }
        for (name in listOf("default.yaml", "default.custom.yaml")) {
            val file = File(rimeDir, name)
            if (file.isFile) shared.update("$name\n${withoutSchemaList(file.readText())}".toByteArray())
        }
        val parts = linkedMapOf(SHARED_PART to hex(shared))
        for (id in SchemaManager.getEnabledSchemas(context).sorted()) {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            for (file in listOf("$id.schema.yaml", "$id.custom.yaml")) {
                digest.update(file.toByteArray())
                fileUpdateDigest(digest, File(rimeDir, file))
            }
            parts[id] = hex(digest)
        }
        return parts
    }

    private fun storeDeploymentParts(context: Context, parts: Map<String, String> = deploymentParts(context)) {
        val json = org.json.JSONObject().apply { parts.forEach { (key, value) -> put(key, value) } }
        SettingsPreferences.getPrefsPublic(context).edit().putString(DEPLOYMENT_PARTS, json.toString()).apply()
    }

    private fun storedDeploymentParts(context: Context): Map<String, String>? = runCatching {
        val text = SettingsPreferences.getPrefsPublic(context).getString(DEPLOYMENT_PARTS, null) ?: return null
        val json = org.json.JSONObject(text)
        json.keys().asSequence().associateWith { json.getString(it) }
    }.getOrNull()

    /** 哈希变了但只启停了方案：返回要做的；还有别的变化（词典、方案文件、default 的其他设置）返回 null，走原来的部署。 */
    private fun quickSchemaListChange(context: Context, now: Map<String, String>): SchemaListChange? {
        val stored = storedDeploymentParts(context) ?: return null
        val rimeDir = File(context.filesDir, "rime")
        val build = RimePaths.candidateBuild(context)
        // 依赖的方案（如英文混输、反查）不在启用列表里也行，只要已经编译过、源文件没比编译结果新。
        fun compiled(id: String): Boolean {
            val output = File(build, "$id.schema.yaml")
            val newestSource = listOf("$id.schema.yaml", "$id.custom.yaml").maxOf { File(rimeDir, it).lastModified() }
            return output.isFile && output.lastModified() >= newestSource && missingBuildArtifact(build, id, rimeDir) == null
        }
        // 别的方案用 __include/__patch 引了这个方案的内容（xxx.schema:/…）时，改它要连引它的一起重编：交给原来的部署。
        val texts = (now.keys - SHARED_PART).associateWith { id ->
            listOf("$id.schema.yaml", "$id.custom.yaml").joinToString("\n") { File(rimeDir, it).takeIf { f -> f.isFile }?.readText().orEmpty() }
        }
        return schemaListChange(stored, now, { id ->
            File(rimeDir, "$id.schema.yaml").takeIf { it.isFile }?.let { schemaDependencies(it.readText()) }.orEmpty()
        }, ::compiled) { id -> texts.any { (other, text) -> other != id && ("$id.schema:" in text || "$id.custom:" in text) } }
            .also { change ->
                // 进共享日志：快路没走时是哪部分变了（"" 是词典、default 等共用部分），查「为什么又整个部署」。
                if (change == null) FileLogger.w(TAG, "Quick path skipped, changed parts: " +
                    (stored.keys + now.keys).filter { stored[it] != now[it] }.sorted().joinToString { it.ifEmpty { "shared" } })
            }
    }

    /**
     * 纯判断，可单测：上次部署时的 [before] 和现在的 [now]（[deploymentParts]）只差在开了/关了哪些方案、
     * 或留着的方案自己的文件（方案文件、补丁）变了时返回差别。
     * 共用部分（词典、default 的其他设置）变了、新开或改了的方案依赖的方案没编译好（[compiled]）、
     * 改了的方案被别的方案引用（[referenced]），都返回 null（交给原来的部署，它会把相关的一起编）。
     * 12-04 平板：开「双拼编码显示全拼」只改了几个双拼方案的补丁，却走原来的部署把每个方案的词典都读一遍，
     * 卡 17 秒，期间按的键全排队。
     */
    internal fun schemaListChange(before: Map<String, String>, now: Map<String, String>,
                                  dependenciesOf: (String) -> List<String>, compiled: (String) -> Boolean,
                                  referenced: (String) -> Boolean = { false }): SchemaListChange? {
        if (before[SHARED_PART] == null || before[SHARED_PART] != now[SHARED_PART]) return null
        val beforeIds = before.keys - SHARED_PART
        val nowIds = now.keys - SHARED_PART
        val changed = (beforeIds intersect nowIds).filter { before[it] != now[it] }.sorted()
        val added = (nowIds - beforeIds).sorted()
        val removed = (beforeIds - nowIds).sorted()
        if (added.isEmpty() && removed.isEmpty() && changed.isEmpty()) return null
        if (changed.any(referenced)) return null
        if ((added + changed).any { id -> dependenciesOf(id).any { (it !in beforeIds || it !in nowIds) && !compiled(it) } }) return null
        return SchemaListChange(added, removed, changed)
    }

    /** 纯函数：方案文件 schema 段里的 dependencies（块或 [a, b] 两种写法）。 */
    internal fun schemaDependencies(schemaText: String): List<String> {
        val inline = Regex("""(?m)^\s+dependencies:\s*\[([^\]]*)]""").find(schemaText)
        if (inline != null) return inline.groupValues[1].split(',').map { it.trim().trim('"', '\'') }.filter { it.isNotEmpty() }
        val lines = schemaText.lines()
        val header = lines.indexOfFirst { Regex("""^\s+dependencies:\s*(#.*)?$""").matches(it) }
        if (header < 0) return emptyList()
        val indent = lines[header].takeWhile { it == ' ' }.length
        return lines.drop(header + 1).takeWhile { it.isBlank() || it.takeWhile { c -> c == ' ' }.length > indent ||
            it.trimStart().startsWith("-") && it.takeWhile { c -> c == ' ' }.length >= indent }
            .mapNotNull { Regex("""^\s*-\s*["']?([^"'#\s]+)""").find(it)?.groupValues?.get(1) }
    }

    /**
     * 纯函数：去掉 default(.custom).yaml 里的方案列表，其余原样（[SchemaManager] 写的块写法、行内 schema_list: [...] 两种都去）。
     * 菜单、开关等别的设置变了照样算变化，走原来的部署（每个方案都要重编进新设置）。
     */
    internal fun withoutSchemaList(text: String): String {
        val inline = Regex("""schema_list\s*:\s*\[[^\]]*]\s*,?\s*""")
        val out = mutableListOf<String>()
        var skipIndent = -1
        for (line in text.lines()) {
            val indent = line.takeWhile { it == ' ' }.length
            if (skipIndent >= 0) {
                if (line.isBlank() || indent > skipIndent || (indent == skipIndent && line.trimStart().startsWith("-"))) continue
                skipIndent = -1
            }
            if (Regex("""^\s*schema_list:\s*(#.*)?$""").matches(line)) { skipIndent = indent; continue }
            out += inline.replace(line, "")
        }
        return out.joinToString("\n")
    }

    private fun computeDeploymentHash(context: Context): String {
        val rimeDir = File(context.filesDir, "rime")
        val digest = java.security.MessageDigest.getInstance("SHA-256")

        fileUpdateDigest(digest, File(rimeDir, ".cyime-bundled-revision"))
        val enabledSchemas = SchemaManager.getEnabledSchemas(context)
        for (schemaId in enabledSchemas.sorted()) {
            val schemaFile = File(rimeDir, "$schemaId.schema.yaml")
            if (schemaFile.exists()) {
                digest.update(schemaId.toByteArray())
                fileUpdateDigest(digest, schemaFile)
            }
            val customFile = File(rimeDir, "$schemaId.custom.yaml")
            if (customFile.exists()) {
                fileUpdateDigest(digest, customFile)
            }
            // merged dict 由 app 生成、librime 实际编译，计入 hash 以便其变更（如转发器展开修复）触发重编译
            val mergedDictFile = File(rimeDir, "${schemaId}_merged.dict.yaml")
            if (mergedDictFile.exists()) {
                digest.update("${schemaId}_merged".toByteArray())
                fileUpdateDigest(digest, mergedDictFile)
            }
        }

        // 所有词典文件（内置词典与个人词库）纳入 hash：
        // 否则词典新增/变更（如 pinyin_simp.dict.yaml）不会改变 hash，
        // build 目录不重建、不重新部署，导致 table.bin 缺失（运行时反复报错）。
        rimeDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".dict.yaml") }
            ?.sortedBy { it.name }
            ?.forEach { dictFile ->
                digest.update(dictFile.name.toByteArray())
                fileUpdateDigest(digest, dictFile)
            }
        rimeDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".gram", ignoreCase = true) }
            ?.sortedBy { it.name }
            ?.forEach { gramFile ->
                digest.update("gram:${gramFile.name}:${gramFile.length()}:${gramFile.lastModified()}".toByteArray())
            }

        rimeDir.walkTopDown().onEnter { it == rimeDir || it.name !in setOf("build", "market") }
            .filter { it.isFile && it.parentFile != rimeDir && it.name.endsWith(".dict.yaml") }
            .sortedBy { it.relativeTo(rimeDir).path }.forEach {
                digest.update("${it.relativeTo(rimeDir).invariantSeparatorsPath}:${it.length()}:${it.lastModified()}".toByteArray())
            }

        val defaultYaml = File(rimeDir, "default.yaml")
        if (defaultYaml.exists()) {
            digest.update("default".toByteArray())
            fileUpdateDigest(digest, defaultYaml)
        }

        // default.custom.yaml 变化（patch 基线修补/方案列表启停）也要触发重部署：
        // librime 编译各方案时经 DefaultConfigPlugin include default 的 menu 等节，
        // 且其 __build_info/timestamps 记录了 default.custom.yaml 的 mtime，
        // hash 失配 → 增量维护 → 各方案配置重编 → 新 page_size 编入产物全局生效。
        val defaultCustomYaml = File(rimeDir, "default.custom.yaml")
        if (defaultCustomYaml.exists()) {
            digest.update("default.custom".toByteArray())
            fileUpdateDigest(digest, defaultCustomYaml)
        }

        return digest.digest().joinToString("") { String.format("%02x", it) }
    }

    private fun copyAssetsToRimeDir(context: Context, targetDir: File): Boolean {
        // 判断 rime/ 是否已部署过任何方案（存在任意 <name>.schema.yaml）。
        // 全新安装时 rime/ 为空 → 全量复制内置默认方案与系统文件，保证开箱即用。
        // 一旦已部署过方案（内置旧版或从市场安装的第三方方案），app 更新时
        // 一律不再用内置 assets 覆盖，避免覆盖第三方同名文件造成污染；
        // 需要更新的方案统一走方案市场。此判定不依赖具体方案 id/文件名，天然鲁棒。
        val alreadyHasSchemas = targetDir.listFiles()
            ?.any { it.isFile && it.name.endsWith(".schema.yaml") } == true
        if (alreadyHasSchemas) {
            // 仅兜底确保 default.yaml 存在（librime 入口必需），缺失时补一份，不覆盖已有。
            ensureDefaultYaml(context, targetDir)
            // 只更新确实由内置包管理且未经修改的文件，市场同名版本及个人修改保留。
            val updated = updateBuiltinAssets(context, targetDir)
            if (updated > 0) {
                Log.i(TAG, "Updated $updated builtin asset file(s)")
            }
            syncBuiltinDefaultCustom(context, targetDir)
            return false
        }
        val previousCustom = File(targetDir, ASSETS_DEFAULT_CUSTOM).takeIf { it.isFile }?.readBytes()
        val copied = try {
            copyAssetsRecursively(context, ASSETS_RIME_DIR, targetDir)
        } catch (e: IOException) {
            FileLogger.e(TAG, "Failed to copy assets", e)
            false
        }
        if (copied) {
            seedBuiltinPackageVersion(context)
            val custom = File(targetDir, ASSETS_DEFAULT_CUSTOM)
            if (previousCustom != null) custom.writeBytes(previousCustom)
            else context.assets.open(ASSETS_DEFAULT_CUSTOM).use { input ->
                custom.outputStream().use { input.copyTo(it) }
            }
        }
        syncBuiltinDefaultCustom(context, targetDir)
        return copied
    }

    /**
     * 把 app 固定的 assets/default.custom.yaml 同步/修补到用户 rime 目录。
     *
     * 背景：menu/page_size 等全局默认经 default.custom.yaml patch 进 default.yaml，
     * 再由 librime DefaultConfigPlugin 编入每个方案的编译产物。submodule 里的同名
     * 文件只在全新安装复制一次（*.custom.yaml 被排除出强制更新），且旧版
     * setEnabledSchemas 启停方案时会把整文件重写成只剩 schema_list 的空壳——
     * page_size patch 就此丢失，候选数在 5（引擎兜底）与 20（运行时内存覆盖，
     * 重启/部署后失效）之间漂移。
     *
     * 规则：文件缺失 → 复制模板；已存在 → 内容对齐 app 设置值
     * （[patchDefaultCustomContent]，.custom.yaml 可以被覆盖，不保留 PC 遗留值）。
     * 文件变化使部署 hash 失配，由 ensureDeployment 增量重编后全局生效。
     */
    private fun syncBuiltinDefaultCustom(context: Context, targetDir: File) {
        val target = File(targetDir, ASSETS_DEFAULT_CUSTOM)
        val pageSize = SettingsPreferences.getPageSize(context).coerceAtLeast(1)
        val prefs = SettingsPreferences.getPrefsPublic(context)
        try {
            if (!target.exists()) {
                copyAssetFile(context, ASSETS_DEFAULT_CUSTOM, target)
                // 模板基线（20）与用户设置不一致时（如 slider 调过）以设置为准
                val aligned = patchDefaultCustomContent(target.readText(), pageSize)
                if (aligned != null) {
                    target.writeText(aligned)
                }
                prefs.edit().putBoolean(PREF_DEFAULT_CUSTOM_MIGRATED_V1, true).apply()
                return
            }
            var content = target.readText()
            var changed = false
            if (!prefs.getBoolean(PREF_DEFAULT_CUSTOM_MIGRATED_V1, false)) {
                migrateLegacySwitcherHotkeys(content)?.let { content = it; changed = true }
                prefs.edit().putBoolean(PREF_DEFAULT_CUSTOM_MIGRATED_V1, true).apply()
            }
            patchDefaultCustomContent(content, pageSize)?.let { content = it; changed = true }
            if (!changed) return
            target.writeText(content)
            Log.i(TAG, "Aligned ${target.name} menu/page_size=$pageSize")
        } catch (e: IOException) {
            FileLogger.e(TAG, "Failed to sync $ASSETS_DEFAULT_CUSTOM", e)
        }
    }

    /**
     * 一次性迁移旧版 default.custom.yaml 模板遗留的 `switcher/hotkeys`（#1121）：
     * 仅当 `hotkeys` 列表完全等于旧模板的 `["Control+0", "Shift+Control+0"]`（说明用户未手工改过）时，
     * 补入 Rime 标准默认热键 `F4` 与 `Control+grave`；用户自行改过的列表原样保留。
     */
    internal fun migrateLegacySwitcherHotkeys(text: String): String? {
        val sep = if (text.contains("\r\n")) "\r\n" else "\n"
        val lines = text.lines().toMutableList()
        var inSwitcher = false
        var switcherIndent = -1
        var inHotkeys = false
        var hotkeysIndent = -1
        val itemIndices = mutableListOf<Int>()
        val items = mutableListOf<String>()

        for (i in lines.indices) {
            val line = lines[i]
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val indent = line.takeWhile { it == ' ' }.length
            if (inSwitcher && indent <= switcherIndent) {
                inSwitcher = false
                inHotkeys = false
            }
            if (!inSwitcher) {
                if (trimmed == "switcher:") {
                    inSwitcher = true
                    switcherIndent = indent
                }
                continue
            }
            if (inHotkeys && indent <= hotkeysIndent && !trimmed.startsWith("-")) {
                break
            }
            if (!inHotkeys) {
                if (trimmed.startsWith("hotkeys:")) {
                    inHotkeys = true
                    hotkeysIndent = indent
                }
                continue
            }
            if (trimmed.startsWith("-")) {
                val value = trimmed.removePrefix("-").substringBefore('#').trim().trim('"', '\'')
                itemIndices.add(i)
                items.add(value)
            }
        }
        if (items != listOf("Control+0", "Shift+Control+0") || itemIndices.isEmpty()) return null
        val firstIdx = itemIndices.first()
        val itemIndent = lines[firstIdx].takeWhile { it == ' ' }
        lines.add(firstIdx, """${itemIndent}- "Control+grave"""")
        lines.add(firstIdx, """${itemIndent}- "F4"""")
        return lines.joinToString(sep)
    }

    /**
     * default.custom.yaml 的基线对齐（纯函数）：
     * 1. 移除抢占双拼编码键的 key_binder 绑定——`semicolon`/`apostrophe` 在微软双拼
     *    等方案中是合法编码键（`;` = ing，`'` 为音节分隔符），而 key_binder 优先级高于
     *    speller，has_menu 时绑定会拦截按键，按 `;` 直接选词上屏、无法组码（issue #884）；
     * 2. 把 page_size 强制对齐为 app 当前设置值。
     * 注意 page_size 只是磁盘配置基线——方案自带的 menu/page_size（内置与第三方
     * 方案多为 PC 遗留默认 5，不适配手机）经 librime MergeTree 语义压过 default
     * 层，运行时的实际生效靠 JNI 层 setPageSize 直接注入（rime_jni.cc）。
     * 无需变化时返回 null。
     */
    internal fun patchDefaultCustomContent(text: String, pageSize: Int): String? {
        val sep = if (text.contains("\r\n")) "\r\n" else "\n"
        val lines = text.lines()
        var changed = false
        val updated = lines.toMutableList()

        // 1. 清理与双拼编码键冲突的 key_binder 绑定（旧版模板/用户目录残留）
        val kept = updated.filterNot { isConflictingKeyBindingLine(it) }
        if (kept.size != updated.size) {
            updated.clear()
            updated.addAll(kept)
            changed = true
        }

        // 2. 对齐 menu/page_size
        val pageSizeIdx = updated.indexOfFirst { it.trimStart().startsWith("page_size:") }
        if (pageSizeIdx >= 0) {
            val raw = updated[pageSizeIdx].trimStart().removePrefix("page_size:")
                .substringBefore('#').trim()
            if (raw.toIntOrNull() != pageSize) {
                val indent = updated[pageSizeIdx].takeWhile { it == ' ' || it == '\t' }
                updated[pageSizeIdx] = "${indent}page_size: $pageSize"
                changed = true
            }
        } else {
            val patchIdx = updated.indexOfFirst { it.trim() == "patch:" }
            if (patchIdx >= 0) {
                updated.add(patchIdx + 1, "  menu:")
                updated.add(patchIdx + 2, "    page_size: $pageSize")
                changed = true
            }
        }

        return if (changed) updated.joinToString(sep) else null
    }

    /**
     * 判断一行是否为抢占分号/单引号的 key_binder 绑定（如
     * `- { when: has_menu, accept: semicolon, send: 2 }`）。这类绑定在双拼方案下
     * 会拦截 `;`（ing）/`'`（音节分隔符），必须从配置中移除。
     */
    private fun isConflictingKeyBindingLine(line: String): Boolean {
        val trimmed = line.trim()
        if (!trimmed.startsWith("-") || trimmed.startsWith("#")) return false
        if (!trimmed.contains("send:")) return false
        return trimmed.contains("accept: semicolon") || trimmed.contains("accept: apostrophe")
    }

    /**
     * 全新安装复制内置默认方案集后，为市场条目 `builtin`（type=built-in 的默认方案包，
     * 一个压缩包里含多个 schema）写入一个初始占位版本号。
     *
     * 市场方案的版本号与具体 .schema.yaml 无关，是方案集所属 git 仓库的 tag（见
     * rimes/index.yaml 中 builtin 条目）。随 app 发布的内置方案集在运行时无法自报其
     * 对应的 git tag，因此写入一个不等于任何真实 tag 的占位值，使市场 `hasUpdate`
     * （installedVersion != currentVersion）成立，从而向用户提示「更新」，把默认方案
     * 从市场更新到带真实版本号的版本。仅当该条目尚无版本记录时写入。
     */
    private fun seedBuiltinPackageVersion(context: Context) {
        if (MarketVersionStore.getSchemeVersion(context, BUILTIN_MARKET_ID) == null) {
            MarketVersionStore.setSchemeVersion(context, BUILTIN_MARKET_ID, BUILTIN_PLACEHOLDER_VERSION)
        }
    }

    /** 兜底确保 default.yaml 存在（首次复制失败/旧结构迁移时可能缺失），缺失才补且不覆盖已有内容。 */
    private fun ensureDefaultYaml(context: Context, targetDir: File) {
        val defaultYaml = File(targetDir, "default.yaml")
        if (defaultYaml.exists()) return
        copyAssetFile(context, "$ASSETS_RIME_DIR/default.yaml", defaultYaml)
    }
    
    /**
     * 内置方案更新：只替换仍由内置包独占且未修改的旧版本。
     * 市场同名文件、个人修改和新版中文资源由各自安装流程管理。
     *
     * 覆盖 default.yaml 会重置 schema_list，由调用方
     * [SchemaManager.applyEnabledSchemasToDefaultYaml] 紧随其后恢复用户启用列表。
     *
     * @return 覆盖（含新增）的文件数。
     */
    private fun updateBuiltinAssets(context: Context, targetDir: File): Int {
        var updated = 0
        val registryFile = SchemaManifestManager.getRegistryFile(context)
        val manifestFile = SchemaManifestManager.getManifestFile(context, "builtin")
        val registry = runCatching { org.json.JSONObject(registryFile.readText()) }.getOrNull()
        val entries = registry?.optJSONObject("files")
        val manifest = runCatching { org.json.JSONObject(manifestFile.readText()) }.getOrNull()
        val manifestEntries = manifest?.optJSONObject("files")
        fun suppliedByNewBundle(path: String): Boolean = listOf("rime_ice", "rime_chinese").any { root ->
            runCatching { context.assets.open("$root/$path").use { } }.isSuccess
        }
        fun sync(assetSub: String, targetSub: File) {
            val assetPath = if (assetSub.isEmpty()) ASSETS_RIME_DIR else "$ASSETS_RIME_DIR/$assetSub"
            for (fileName in context.assets.list(assetPath) ?: return) {
                val childAsset = if (assetSub.isEmpty()) fileName else "$assetSub/$fileName"
                val childTarget = File(targetSub, fileName)
                val subFiles = context.assets.list("$ASSETS_RIME_DIR/$childAsset")
                if (!subFiles.isNullOrEmpty()) {
                    childTarget.mkdirs()
                    sync(childAsset, childTarget)
                } else if (fileName.endsWith(".yaml") || fileName.endsWith(".lua")) {
                    if (fileName.endsWith(".custom.yaml") || suppliedByNewBundle(childAsset)) continue
                    if (childTarget.exists()) {
                        if (assetContentEquals(context, "$ASSETS_RIME_DIR/$childAsset", childTarget)) continue
                        if (!SchemaManifestManager.canUpdateBuiltinFile(entries?.optJSONObject(childAsset),
                                SchemaManifestManager.fileSha256(childTarget))) continue
                    }
                    copyAssetFile(context, "$ASSETS_RIME_DIR/$childAsset", childTarget)
                    val hash = SchemaManifestManager.fileSha256(childTarget) ?: continue
                    entries?.optJSONObject(childAsset)?.apply { put("sha256", hash); put("size", childTarget.length()) }
                    manifestEntries?.optJSONObject(childAsset)?.apply { put("sha256", hash); put("size", childTarget.length()) }
                    SchemaManifestManager.copyToBuiltinBackup(childTarget,
                        SchemaManager.getMarketDir(context, "builtin"), childAsset)
                    updated++
                }
            }
        }
        sync("", targetDir)
        if (repairWubi86SortOrder(targetDir, RimePaths.candidateBuild(context))) updated++
        if (updated > 0) {
            if (registry != null) registryFile.writeText(registry.toString(2))
            if (manifest != null) manifestFile.writeText(manifest.toString(2))
        }
        return updated
    }

    /**
     * 修复已落盘五笔 86 主码表（含旧内置及市场下载副本）声明 `sort: by_weight` 却无权重列，
     * 导致导入 `wubi86_extra` 时带权重的英文/扩展词（如 `bb -> BlackBerry`、`it -> IT`、`fm -> FM`）抢占二级简码首选的问题。
     */
    internal fun repairWubi86SortOrder(targetDir: File, buildDir: File): Boolean {
        val dictFile = File(targetDir, "wubi86.dict.yaml")
        if (!dictFile.isFile) return false
        val header = java.io.FileInputStream(dictFile).use { input ->
            val buf = ByteArray(512)
            val n = input.read(buf)
            if (n <= 0) return false
            String(buf, 0, n, Charsets.UTF_8)
        }
        if (!header.contains("sort: by_weight") || !header.contains("wubi86_extra")) return false
        val full = dictFile.readText(Charsets.UTF_8)
        val dotEnd = full.indexOf("\n...")
        if (dotEnd <= 0) return false
        val yamlHead = full.substring(0, dotEnd)
        if (!yamlHead.contains("sort: by_weight") || !yamlHead.contains("wubi86_extra")) return false
        val patchedHead = yamlHead
            .replaceFirst("sort: by_weight", "sort: original")
            .replaceFirst("version: \"4.3\"", "version: \"4.4\"")
        if (patchedHead == yamlHead) return false
        dictFile.writeText(patchedHead + full.substring(dotEnd), Charsets.UTF_8)
        File(buildDir, "wubi86.table.bin").delete()
        File(buildDir, "wubi86.prism.bin").delete()
        File(buildDir, "wubi86.reverse.bin").delete()
        return true
    }

    /**
     * 五笔 86、98 的码表里没有「我要、你在、什么时候」这类日常组合，补在 cyime_wubi86_words、cyime_wubi98_words 里
     * （tools/wubi/build_common_words.py，只补原来四码是空的）。这里只在主码表的 import_tables 里加一行，
     * 不动用户自己加过词的 wubi86_extra。从方案市场装的别的同名码表（文件头不一样）不碰。
     */
    internal fun importWubiWords(targetDir: File): Boolean {
        val added86 = addDictImport(targetDir, "wubi86", "cyime_wubi86_words",
            after = Regex("""(?m)^([ \t]*-[ \t]*)wubi86_extra[ \t]*(?:#.*)?$""")) { it.groupValues[1] }
        val added98 = addDictImport(targetDir, "wubi98", "cyime_wubi98_words",
            // 内置这份的来源注释；它没有 import_tables，整段一起加在 name 后面。
            after = Regex("""(?m)^name: wubi98$"""), only = "github.com/yanhuacuo/98wubi") { "import_tables:\n  - " }
        return added86 || added98
    }

    private fun addDictImport(targetDir: File, dict: String, words: String, after: Regex, only: String = "",
                              lead: (MatchResult) -> String): Boolean {
        val dictFile = File(targetDir, "$dict.dict.yaml")
        if (!dictFile.isFile || !File(targetDir, "$words.dict.yaml").isFile) return false
        // 每次启动都会走到这里：先只读文件头，已经加过的不读几兆的整份。
        val start = dictFile.bufferedReader().use { reader -> CharArray(1024).let { String(it, 0, maxOf(0, reader.read(it))) } }
        if (words in start || only !in start || after.find(start.substringBefore("\n...")) == null) return false
        if (only.isNotEmpty() && "import_tables" in start) return false
        val bytes = dictFile.readBytes()
        val full = String(bytes, Charsets.UTF_8)
        // 用户的码表里有不是 UTF-8 的字节：重写会把它们变成乱码，不动。
        if (!full.toByteArray(Charsets.UTF_8).contentEquals(bytes)) return false
        val headEnd = full.indexOf("\n...")
        if (headEnd <= 0 || words in full.substring(0, headEnd)) return false
        val line = after.find(full.substring(0, headEnd)) ?: return false
        val at = line.range.last + 1
        val insert = ("\n" + lead(line) + words).let { if (full.startsWith("\r", at)) it.replace("\n", "\r\n") else it }
        val pending = File(targetDir, "$dict.dict.yaml.installing")
        try {
            // 先落盘再换：这份里可能有用户自己改的，断电时不能只剩一个空文件。
            pending.outputStream().use { stream ->
                stream.write((full.substring(0, at) + insert + full.substring(at)).toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            java.nio.file.Files.move(pending.toPath(), dictFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            FileLogger.w(TAG, "Cannot add the common words to $dict: ${e.message}")
            return false
        } finally { pending.delete() }
        return true
    }

    /** assets 文件与本地文件内容逐块比对（流式，避免大词典整读进内存）。 */
    private fun assetContentEquals(context: Context, assetPath: String, target: File): Boolean {
        return try {
            context.assets.open(assetPath).use { assetStream ->
                java.io.FileInputStream(target).use { fileStream ->
                    val assetBuf = ByteArray(BUFFER_SIZE)
                    val fileBuf = ByteArray(BUFFER_SIZE)
                    while (true) {
                        val nAsset = assetStream.read(assetBuf)
                        val nFile = fileStream.read(fileBuf)
                        if (nAsset != nFile) return false
                        if (nAsset < 0) return true
                        for (i in 0 until nAsset) {
                            if (assetBuf[i] != fileBuf[i]) return false
                        }
                    }
                    @Suppress("UNREACHABLE_CODE")
                    true
                }
            }
        } catch (_: IOException) {
            false
        }
    }

    private fun copyAssetsRecursively(context: Context, assetPath: String, targetDir: File): Boolean {
        val files = context.assets.list(assetPath)
        
        if (files.isNullOrEmpty()) {
            return false
        }
        
        var copiedAny = false
        
        for (fileName in files) {
            val fullAssetPath = "$assetPath/$fileName"
            val targetFile = File(targetDir, fileName)
            
            try {
                val subFiles = context.assets.list(fullAssetPath)
                if (!subFiles.isNullOrEmpty()) {
                    if (!targetFile.exists()) {
                        targetFile.mkdirs()
                    }
                    if (copyAssetsRecursively(context, fullAssetPath, targetFile)) {
                        copiedAny = true
                    }
                } else if (fileName.endsWith(".yaml") || fileName.endsWith(".lua")) {
                    val needsCopy = try {
                        if (targetFile.exists()) {
                            val fd = context.assets.openFd(fullAssetPath)
                            val sameSize = targetFile.length() == fd.length
                            fd.close()
                            !sameSize
                        } else true
                    } catch (_: Exception) {
                        true
                    }
                    if (needsCopy) {
                        copyAssetFile(context, fullAssetPath, targetFile)
                        copiedAny = true
                    }
                }
            } catch (e: IOException) {
                FileLogger.e(TAG, "Failed to process: $fullAssetPath", e)
            }
        }
        
        return copiedAny
    }
    
    private fun copyAssetFile(context: Context, assetPath: String, targetFile: File) {
        try {
            if (targetFile.exists() && targetFile.name.contains("custom")) {
                return
            }

            targetFile.parentFile?.mkdirs()
            PreparationProgress.touch("复制 $assetPath")
            context.assets.open(assetPath).use { input ->
                FileOutputStream(targetFile).use { output ->
                    input.copyTo(output)
                }
            }
        } catch (e: IOException) {
            FileLogger.e(TAG, "Failed to copy: $assetPath", e)
        }
    }

    private fun migrateOldStructure(context: Context, rimeDir: File) {
        for (name in listOf("user", "shared")) {
            val old = File(context.filesDir, "rime/$name")
            if (!migrateLegacyEntries(old, rimeDir, File(context.filesDir, "rime-upgrade-backups/legacy-$name"))) {
                FileLogger.w(TAG, "Legacy $name migration incomplete. Remaining entries retained in the original directory.")
            }
        }
    }

    private fun migrateOldMarketDir(context: Context) {
        val old = File(context.filesDir, "rime/market")
        if (!old.exists()) return
        if (!migrateLegacyEntries(old, SchemaManager.getMarketDir(context),
                File(context.filesDir, "rime-upgrade-backups/legacy-market"))) {
            FileLogger.w(TAG, "Legacy market migration incomplete. Remaining entries retained in the original directory.")
        }
    }

    /** Keep an existing active entry and archive the entire conflicting legacy entry.
     * In particular, files from two LevelDB directories must never be interleaved. */
    internal fun migrateLegacyEntries(old: File, target: File, conflicts: File): Boolean {
        if (!old.exists()) return true
        val entries = old.listFiles() ?: return false
        if (!target.isDirectory && !target.mkdirs()) return false
        for (entry in entries) {
            var dest = File(target, entry.name)
            if (dest.exists()) {
                if (!conflicts.isDirectory && !conflicts.mkdirs()) continue
                dest = File(conflicts, entry.name)
                // 归档里已有同名的（以前迁移留下的）：另起名字，不然这一项永远搬不走，每次启动都告警。
                var copy = 1
                while (dest.exists()) dest = File(conflicts, "${entry.name}.${copy++}")
            }
            try {
                java.nio.file.Files.move(entry.toPath(), dest.toPath())
            } catch (_: java.io.IOException) {
                // Another intact copy or a failed move leaves the source available on the next launch.
            }
        }
        return old.delete() // Only an empty directory can be removed.
    }

}
