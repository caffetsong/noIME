package com.kingzcheung.xime.speech

import android.content.Context
import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.settings.SettingsPreferences
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 键盘上的语音图标要不要显示「离线模型已在内存，按下就能说」（用户 12-07：群友想像 Feelime 那样知道离线语音加载好没有）。
 *
 * 只有走本地离线识别、且现在按下要用的那个模型（按当前语言、整句定稿设置算）已经装在 :asr 里才算就绪；
 * 没下载、没用过、被空闲卸载或系统收回、优先走在线接口，都不算（图标照常）。
 * 状态来自 :asr 主动通知（装入、卸掉、连上、断开）和键盘弹出、换语言时各查一次：不轮询，
 * 也从不为了查一下去拉起语音进程（没连着就是不在内存）。
 */
object VoiceModelResidency {
    private val state = MutableStateFlow(false)
    /** true：现在按麦克风不用等加载。 */
    val ready: StateFlow<Boolean> = state.asStateFlow()

    @Volatile private var appContext: Context? = null
    @Volatile private var language: InputLanguage = InputLanguage.CHINESE
    private val queued = AtomicBoolean(false)
    private val defaultWorker: Executor by lazy {
        Executors.newSingleThreadExecutor { task -> Thread(task, "NoIME-VoiceReady").apply { isDaemon = true } }
    }
    /** 查询在这里跑（读模型文件信息 + 一次 binder 调用，不能上主线程）；测试换成当场执行。 */
    @Volatile internal var worker: Executor? = null
    /** 测试换成假的。 */
    @Volatile internal var probe: (Context, InputLanguage) -> Boolean = ::residentNow

    /** 键盘弹出、语音语言变了：记下这次按麦克风会用的语言，重查一次。 */
    fun refresh(context: Context, language: InputLanguage) {
        appContext = context.applicationContext
        this.language = language
        changed()
    }

    /** 模型可能装入或卸掉了：重查。连着来几次只排一次。还没有键盘（语音进程里、设置页单独开）时什么都不做。 */
    fun changed() {
        val context = appContext ?: return
        if (!queued.compareAndSet(false, true)) return
        (worker ?: defaultWorker).execute {
            // 先放开再查：查的过程中又来的变化会再排一次，不会漏掉最后那次。
            queued.set(false)
            state.value = try { probe(context, language) } catch (_: Exception) { false }
        }
    }

    private fun residentNow(context: Context, language: InputLanguage): Boolean =
        language != InputLanguage.UNSPECIFIED &&
            SettingsPreferences.isSttEnabled(context) && SettingsPreferences.isSttUseLocal(context) &&
            AsrSupport.dictationResident(language)
}
