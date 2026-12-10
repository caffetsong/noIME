package com.kingzcheung.xime.contacts

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.kingzcheung.xime.util.HanziPinyin
import com.kingzcheung.xime.plugin.core.runtime.PluginManager
import com.kingzcheung.xime.settings.CustomKeyboardLayout
import com.kingzcheung.xime.settings.CustomKeyboardLayouts
import com.kingzcheung.xime.settings.DoublePinyinScheme
import com.kingzcheung.xime.settings.DoublePinyinSchemes
import com.kingzcheung.xime.settings.InputLayout
import com.kingzcheung.xime.settings.InputProfile
import com.kingzcheung.xime.settings.InputScheme
import com.kingzcheung.xime.settings.LayoutKind
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.util.FileLogger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * 通讯录插件（manifest `capabilities.contacts: true`）的宿主一侧：联系人姓名联想。
 *
 * 隐私约定：
 * - 只在插件启用、并且用户给了通讯录权限时才读；权限只在打开插件时申请。
 * - 只读名字，不读电话号码；不导入、不建数据库。名字和按键盘编好的查找表只放在内存里：
 *   不写文件，所以不进备份、不同步；插件脚本拿不到；进程退出就没了。
 * - 按需刷新：通讯录改了只记一笔，下次弹出键盘时才在后台重读。
 * - 关掉插件、卸载插件或收回权限：内存里的表立刻丢掉。
 * - 候选上屏走 [com.kingzcheung.xime.service.CandidateAction.isPrivate]：不学习、不进联想、
 *   不进打字统计和英文记忆、不发给插件；密码框里不给。复制的联系人名字不进键盘剪贴板、不同步。
 */
object ContactSuggestions {
    private const val TAG = "ContactSuggestions"
    private const val MAX_CONTACTS = 5000
    /** 同时留着几个键盘的查找表（来回切九键、26 键时不用重编）。 */
    private const val MAX_KEYED = 4

    @Volatile private var index: ContactIndex? = null
    /** 通讯录改过，下次弹出键盘时重读。 */
    @Volatile private var stale = false
    /** 每次清空或重读加一：在途的后台读取发现代际变了就丢掉结果。 */
    private val generation = AtomicInteger()
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "contacts-index").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private var observer: ContentObserver? = null
    private var observedApp: Context? = null

    /** 某个键盘按它的编码编好的查找表；方案、布局、双拼键位任何一个变了就重编。 */
    private class Slot(
        val index: ContactIndex,
        val layout: InputLayout,
        val double: DoublePinyinScheme?,
        val custom: CustomKeyboardLayout?,
        val keyed: ContactIndex.Keyed,
    ) {
        fun matches(table: ContactIndex, layout: InputLayout, double: DoublePinyinScheme?, custom: CustomKeyboardLayout?) =
            index === table && this.layout == layout && this.double === double && this.custom === custom
    }
    private val slots = ConcurrentHashMap<String, Slot>()
    private val building = ConcurrentHashMap.newKeySet<String>()

    val isActive: Boolean get() = index != null

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** 已安装、已启用的通讯录插件 id；没有返回 null。 */
    fun enabledPluginId(context: Context): String? = runCatching {
        if (!PluginManager.isInitialized) return null
        PluginManager.getAllInstallPlugins().firstOrNull {
            it.capabilities?.contacts == true && SettingsPreferences.isPluginEnabled(context, it.id)
        }?.id
    }.getOrNull()

    fun isContactsPlugin(pluginId: String): Boolean = runCatching {
        PluginManager.isInitialized && PluginManager.getAllInstallPlugins().any { it.id == pluginId && it.capabilities?.contacts == true }
    }.getOrDefault(false)

    /**
     * 按插件开关和权限开始或停止；表还没有、或通讯录改过时在后台（重新）读。
     * 弹出键盘、拨插件开关、卸载插件时调用；主线程调用，只读偏好和权限。
     */
    fun sync(context: Context) {
        val app = context.applicationContext
        if (enabledPluginId(app) == null || !hasPermission(app)) {
            clear()
            return
        }
        ensureObserver(app)
        if (index != null && !stale) return
        stale = false
        val gen = generation.incrementAndGet()
        worker.execute { if (generation.get() == gen) load(app, gen) }
    }

    /** 丢掉内存里的名字和查找表，不再监听变化。 */
    fun clear() {
        generation.incrementAndGet()
        index = null
        stale = false
        slots.clear()
        val app = observedApp
        val current = observer
        if (app != null && current != null) runCatching { app.contentResolver.unregisterContentObserver(current) }
        observer = null
        observedApp = null
    }

    /**
     * 当前编码对得上的名字（密码框由调用方挡）。按键线程调用，只查内存：
     * 这个键盘的查找表还没编好时交给后台去编，这一次只按组字区的全拼查。
     * [input]：引擎收到的原样按键；[preedit]：组字区显示的编码（九键、显示全拼的双拼是拼音）。
     */
    internal fun itemsFor(profile: InputProfile, schemaId: String, input: String, preedit: String): List<ContactItem> {
        val table = index ?: return emptyList()
        val hits = LinkedHashSet<ContactIndex.Entry>()
        if (profile.scheme == InputScheme.PINYIN || profile.scheme == InputScheme.DOUBLE_PINYIN) {
            keyedFor(table, profile, schemaId)?.let { hits += it.lookup(input) }
        }
        // 组字区显示的就是打的键（双拼默认、14 键、五笔）时不再按全拼查，免得键码碰巧是别人名字的全拼。
        val shown = ContactIndex.lettersOf(preedit)
        if (shown != null && shown != ContactIndex.lettersOf(input)) hits += table.lookup(shown)
        if (hits.isEmpty()) return emptyList()
        return ContactCandidates.items(hits.take(ContactIndex.MAX_HITS))
    }

    /** 剪贴板历史和同步用：这段字是联系人的名字时不记、不发。 */
    fun isContactText(text: CharSequence?): Boolean {
        val table = index ?: return false
        return text != null && table.containsText(text.toString())
    }

    /** 英文记忆用：刚打完的英文词是英文联系人名字里的词时不记。 */
    fun isContactWord(word: String): Boolean = index?.hasLatinWord(word) == true

    private fun keyedFor(table: ContactIndex, profile: InputProfile, schemaId: String): ContactIndex.Keyed? {
        val double = if (profile.scheme == InputScheme.DOUBLE_PINYIN) DoublePinyinSchemes.find(schemaId) ?: return null else null
        val layout = profile.layout
        // 乱序十七自带的 17 键：双拼两键本身就是键上的字母，不用再换。
        val custom = if (layout.kind == LayoutKind.MERGED && layout != InputLayout.MERGED14 && double?.ownLayout != layout.id)
            CustomKeyboardLayouts.find(layout.id) ?: return null else null
        val slot = slots[schemaId]
        if (slot != null && slot.matches(table, layout, double, custom)) return slot.keyed
        val keys = keysFor(layout, double, custom) ?: return null
        if (building.add(schemaId)) worker.execute {
            try {
                if (index === table) {
                    if (slots.size >= MAX_KEYED) slots.clear()
                    slots[schemaId] = Slot(table, layout, double, custom, table.keyed(keys))
                }
            } finally {
                building.remove(schemaId)
            }
        }
        return null
    }

    /**
     * 这个键盘打出的编码：双拼先换成双拼两键，九键、14 键、自建合并键布局再换成键。
     * 别的键盘（17、18 键这类没有键位表的合并键盘段）返回 null，只按组字区显示的全拼查。
     */
    internal fun keysFor(layout: InputLayout, double: DoublePinyinScheme?, custom: CustomKeyboardLayout?): ContactIndex.Keys? {
        val keys: ((String) -> String?)? = when {
            layout.kind == LayoutKind.T9 -> ContactIndex.T9
            layout == InputLayout.MERGED14 -> ContactIndex.MERGED14
            custom != null -> { text ->
                text.lowercase().takeIf { t -> t.all { it in 'a'..'z' || it == ';' } }?.let(custom::encode)
            }
            layout.kind == LayoutKind.ALPHABETIC || double?.ownLayout == layout.id -> null
            else -> return null
        }
        return ContactIndex.Keys(double = double?.let { it::code }, layout = keys)
    }

    private fun ensureObserver(app: Context) {
        if (observer != null) return
        val created = object : ContentObserver(main) {
            // 通讯录改了：只记一笔，下次弹出键盘时（[sync]）再读，不在后台跟着读。
            override fun onChange(selfChange: Boolean) {
                if (observer === this) stale = true
            }
        }
        runCatching {
            app.contentResolver.registerContentObserver(ContactsContract.Contacts.CONTENT_URI, true, created)
            observer = created
            observedApp = app
        }.onFailure { FileLogger.w(TAG, "通讯录变化监听失败：${it.message}") }
    }

    private fun load(app: Context, gen: Int) {
        try {
            val built = ContactIndex.build(read(app), HanziPinyin.readTable(app)::lookup)
            if (generation.get() != gen) return
            index = built
            slots.clear()
            // 只记条数，不记名字。
            FileLogger.i(TAG, "通讯录姓名已读入：${built.size} 人")
        } catch (error: SecurityException) {
            if (generation.get() == gen) index = null
        } catch (error: Exception) {
            FileLogger.w(TAG, "通讯录读取失败：${error.javaClass.simpleName}")
        }
    }

    /** 只查联系人表的显示名一列：不碰号码、邮箱等数据表。 */
    private fun read(app: Context): List<String> {
        val names = ArrayList<String>()
        app.contentResolver.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext() && names.size < MAX_CONTACTS) {
                c.getString(0)?.takeIf { it.isNotBlank() }?.let(names::add)
            }
        }
        return names
    }
}
