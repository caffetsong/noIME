package com.kingzcheung.xime.plugin.core.lua

import com.kingzcheung.xime.plugin.core.config.NoopPluginConfigStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.luaj.vm2.LuaString
import java.io.File

/** 插件 Lua 状态只暴露白名单标准库和 host；见 [LuaSandbox]。 */
class LuaSandboxTest {

    private fun runtimeFor(name: String, script: String): LuaScriptRuntime {
        val dir = File("build/lua-sandbox-$name")
        dir.deleteRecursively()
        dir.mkdirs()
        File(dir, "main.lua").writeText(script)
        val runtime = LuaScriptRuntime("sandbox-$name", dir, "main.lua", NoopPluginConfigStore)
        assertTrue("main.lua 应能加载", runtime.load())
        return runtime
    }

    /** 在插件里对每个表达式求 type()，表达式出错记为 "error"。 */
    private fun typesInPlugin(name: String, expressions: List<String>): Map<String, String> {
        val probes = expressions.joinToString(",\n") { expr ->
            "  [${luaString(expr)}] = probe(function() return $expr end)"
        }
        val runtime = runtimeFor(
            name,
            """
            local function probe(f)
              local ok, v = pcall(f)
              if not ok then return "error" end
              return type(v)
            end
            return { run = function() return {
            $probes
            } end }
            """.trimIndent()
        )
        return LuaScriptRuntime.tableToMap(runtime.call("run")).mapValues { it.value.tojstring() }
    }

    private fun luaString(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    @Test
    fun `no file system process or java reflection is reachable`() {
        val unreachable = listOf(
            "io", "os", "luajava", "debug", "loadfile", "dofile",
            "package.loaded.io", "package.loaded.os", "package.loaded.luajava", "package.loaded.debug",
            "package.loadlib", "package.searchers", "package.loaders", "package.searchpath",
            "package.preload", "package.path", "package.cpath",
        )
        val types = typesInPlugin("unreachable", unreachable)
        for (expr in unreachable) {
            assertEquals("$expr 应为 nil", "nil", types[expr])
        }
    }

    @Test
    fun `package loaded holds only the allowed pure libraries`() {
        val runtime = runtimeFor(
            "loaded",
            """
            return { names = function()
              local out = {}
              for k in pairs(package.loaded) do out[#out + 1] = k end
              table.sort(out)
              return table.concat(out, ",")
            end }
            """.trimIndent()
        )
        assertEquals(
            LuaSandbox.ALLOWED_LIBRARIES.sorted().joinToString(","),
            runtime.call("names").tojstring()
        )
    }

    @Test
    fun `binary chunks cannot be loaded`() {
        val runtime = runtimeFor(
            "binary",
            """
            return { tryBinary = function()
              local f = load(string.dump(function() return 1 end))
              return f == nil
            end,
            tryText = function()
              return load("return 1 + 1")()
            end,
            tryGlobals = function()
              return load("return tostring(3)")()
            end,
            tryOwnEnvironment = function()
              return load("return x", "c", "t", { x = 4 })()
            end }
            """.trimIndent()
        )
        assertTrue("二进制 chunk 应被拒绝", runtime.call("tryBinary").toboolean())
        assertEquals("源码 load 照常能用", 2, runtime.call("tryText").toint())
        assertEquals("编出来的函数读得到全局变量", "3", runtime.call("tryGlobals").tojstring())
        assertEquals("自己给的环境照用", 4, runtime.call("tryOwnEnvironment").toint())
    }

    @Test
    fun `string methods are not shared between plugins`() {
        // A 改自己的 string 表；B 里 s:upper() 仍是原来的实现。
        // 清空 LuaJ 的静态字段，模拟 A 是进程里第一个创建的插件。
        LuaString.s_metatable = null
        val a = runtimeFor(
            "string-a",
            """
            string.upper = function() return "HIJACKED" end
            return { mt = function() return type(getmetatable("")) end,
                     own = function() return ("x"):upper() end }
            """.trimIndent()
        )
        val b = runtimeFor("string-b", "return { up = function() return ('abc'):upper() end }")

        assertEquals("ABC", b.call("up").tojstring())
        assertEquals("A 自己的方法调用也不受它改 string 表影响", "X", a.call("own").tojstring())
        assertFalse("getmetatable(\"\") 不应拿到字符串方法表", a.call("mt").tojstring() == "table")
    }

    @Test
    fun `allowed libraries keep working`() {
        val runtime = runtimeFor(
            "allowed",
            """
            return { run = function()
              local parts = {}
              parts[#parts + 1] = string.format("%d-%s", 7, "a")
              parts[#parts + 1] = ("a,b"):gsub(",", ";")
              parts[#parts + 1] = tostring(math.floor(2.7)) .. tostring(math.max(1, 3))
              parts[#parts + 1] = tostring(bit32.band(6, 3))
              local co = coroutine.wrap(function() coroutine.yield("y") end)
              parts[#parts + 1] = co()
              local ok = pcall(error, "boom")
              parts[#parts + 1] = tostring(ok)
              parts[#parts + 1] = tostring(select("#", 1, 2, 3))
              parts[#parts + 1] = type(host) .. type(require)
              return table.concat(parts, "|")
            end }
            """.trimIndent()
        )
        assertEquals("7-a|a;b|23|2|y|false|3|tablefunction", runtime.call("run").tojstring())
    }
}
