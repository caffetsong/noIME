package com.kingzcheung.xime.plugin.core.lua

import org.luaj.vm2.Globals
import org.luaj.vm2.LuaString
import org.luaj.vm2.LuaTable
import org.luaj.vm2.LuaValue
import org.luaj.vm2.Varargs
import org.luaj.vm2.compiler.LuaC
import org.luaj.vm2.lib.BaseLib
import org.luaj.vm2.lib.Bit32Lib
import org.luaj.vm2.lib.CoroutineLib
import org.luaj.vm2.lib.DebugLib
import org.luaj.vm2.lib.PackageLib
import org.luaj.vm2.lib.StringLib
import org.luaj.vm2.lib.TableLib
import org.luaj.vm2.lib.VarArgFunction
import org.luaj.vm2.lib.jse.JseMathLib

/**
 * 插件 Lua 状态的白名单构造。
 *
 * 只装纯计算的标准库；文件、系统、Java 反射一类的库一个都不装，
 * 所以插件从任何路径（全局变量、`package`、模块加载器）都拿不到它们。
 * 插件和宿主之间唯一的通道是 [LuaScriptRuntime] 注入的 `host` 表。
 *
 * - 不装 io / os / luajava / debug（JsePlatform.standardGlobals 会装，并登记进 package.loaded）
 * - `package` 换成只有 `loaded` 的新表：没有 loadlib / searchers / searchpath / path / preload
 * - 只装文本编译器，不装二进制 chunk 装载器（插件只能 load 源码）
 * - 去掉 BaseLib 的 loadfile / dofile（按路径读文件）
 * - 字符串方法表全进程共用（LuaJ 的静态字段）：换成宿主私有、插件拿不到的一份，
 *   一个插件改自己的 `string` 表不会影响别的插件里 `s:find()` 之类的调用
 */
internal object LuaSandbox {

    /** 插件能看到的标准库（package.loaded 里只有这些）。 */
    val ALLOWED_LIBRARIES: List<String> = listOf("_G", "string", "table", "math", "bit32", "coroutine")

    /** 装库时顺带出现、插件不该看到的全局：按路径读文件的 loadfile/dofile，执行预算钩子的 debug 表。 */
    private val REMOVED_GLOBALS = listOf("loadfile", "dofile", "debug")

    private val TEXT_ONLY: LuaValue = LuaValue.valueOf("t")

    /**
     * 全进程字符串共用的元表：__index 是宿主私有的一份 string 表，插件拿不到；
     * getmetatable("") 只返回 false。
     */
    private val PROTECTED_STRING_METATABLE: LuaValue = run {
        val scratch = Globals()
        scratch.load(PackageLib())
        scratch.load(StringLib())
        LuaValue.tableOf(
            arrayOf(
                LuaValue.INDEX, scratch.get("string"),
                LuaValue.METATABLE, LuaValue.FALSE,
            )
        )
    }

    /**
     * 新建一个插件用的 Lua 状态。
     *
     * @param instructionHook 执行预算钩子（宿主私有，装完后从插件可见处移除）
     */
    fun newGlobals(instructionHook: DebugLib): Globals {
        val g = Globals()
        g.load(BaseLib())
        g.load(PackageLib())
        g.load(Bit32Lib())
        g.load(TableLib())
        g.load(StringLib())
        // StringLib 只在静态字段为空时写它（写成这个插件自己的 string 表）；每次都改回私有的那份
        LuaString.s_metatable = PROTECTED_STRING_METATABLE
        g.load(CoroutineLib())
        g.load(JseMathLib())
        LuaC.install(g)
        g.load(instructionHook)

        for (name in REMOVED_GLOBALS) g.set(name, LuaValue.NIL)

        // load 只收源码：没装二进制装载器，BaseLib 默认的 "bt" 模式会先找装载器而失败，
        // 所以固定成 "t"，插件 load 源码照常能用
        val baseLoad = g.get("load")
        g.set("load", object : VarArgFunction() {
            override fun invoke(args: Varargs): Varargs =
                // 没给第四个参数（环境）时也不能传：传了 nil，编出来的函数一个全局变量都读不到。
                baseLoad.invoke(LuaValue.varargsOf(
                    if (args.narg() < 4) arrayOf(args.arg(1), args.arg(2), TEXT_ONLY)
                    else arrayOf(args.arg(1), args.arg(2), TEXT_ONLY, args.arg(4))))
        })

        val oldLoaded = g.get("package").get("loaded")
        val loaded = LuaTable()
        for (name in ALLOWED_LIBRARIES) {
            loaded.set(name, if (name == "_G") g else oldLoaded.get(name))
        }
        val pkg = LuaTable()
        pkg.set("loaded", loaded)
        g.set("package", pkg)
        return g
    }
}
