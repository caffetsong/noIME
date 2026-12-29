# App ProGuard rules
-dontobfuscate

-optimizations !class/merging/*

# Keep utility classes used by Application and services
-keep class com.kingzcheung.xime.util.** { *; }

# luaj 插件运行时: 库注册依赖反射（bind 通过 getConstructor/getMethod 按名查找实现类），
# R8 无法静态发现 Bit32LibV 等实现类，整体保留不裁剪
-keep class org.luaj.vm2.** { *; }

# luaj 可选依赖（Android 上不存在）：JSR-223 script / bcel 后端 / JDK 内部类
-dontwarn javax.script.**
-dontwarn org.apache.bcel.**
-dontwarn com.sun.nio.file.**
-dontwarn kotlin.Cloneable$DefaultImpls

# Keep Kotlin stdlib classes used by plugins via parent classloader
# Plugins use compileOnly(plugin-core), so Kotlin stdlib resolves from host app.
# R8 strips unused stdlib methods — these rules ensure plugins can call them.
-keep class kotlin.Metadata { *; }

-keep class com.kingzcheung.xime.plugin.** { *; }
-keepclassmembers class com.kingzcheung.xime.plugin.** { *; }

-keep class com.kingzcheung.xime.rime.** { *; }
-keep class com.kingzcheung.xime.**Jni** { *; }

-keepattributes SourceFile,LineNumberTable

-dontwarn java.lang.management.ManagementFactory
-dontwarn java.lang.management.RuntimeMXBean

-processkotlinnullchecks remove
# Kotlin configuration fields are read by sherpa-onnx JNI.
-keep class com.k2fsa.sherpa.onnx.** { *; }

# OCR native bindings construct these classes and access their members by name.
-keep class ai.onnxruntime.** { *; }
-keep class org.opencv.** { *; }

# CPU 测速：电脑上的校准脚本用 app_process 直接跑 main（tools/ime_lab/cpu_bench_calibrate.py），正式包也要留着。
-keep class com.kingzcheung.xime.runtime.adaptation.CpuBenchmark {
    public static void main(java.lang.String[]);
    native <methods>;
}

# 九键主体 T9KeyboardContent 和它的 lambda 钉住，不让 R8 往里内联、不改参数表（11-30 正式包一弹九键就闪退）。
# R8 把几十个 lambda 内联进这个可组合函数后，它用到 257 个寄存器（上一个包正好 256）；最后一个参数 $changed 落在 v256，
# R8 却把它直接写进只有 8 位寄存器号的指令（and-int），256 截成了 v0，v0 里是 shadowShapeRadius（Float），ART 校验报
# 「register v0 has type Float but expected Integer」，整个 T9KeyboardLayoutKt 类加载不了。T9 代码没人改，是别处改动
# （表情三个补丁）让寄存器多了一个才碰上。钉住后 lambda 留在外面，这个函数是 247 个寄存器。方法体照常优化、照常裁剪。
# 以后任何带参数的方法在正式包里到 257 个寄存器都可能这样崩：出包后可用 dexdump 看 registers，接近 256 的要拆。
-keepclassmembers,allowobfuscation,allowshrinking class com.kingzcheung.xime.ui.keyboard.T9KeyboardLayoutKt {
    *** T9KeyboardContent*(...);
}

# KeyboardView 的内容 lambda 同理（12-01）：加了键盘下方那排按钮后它到了 261 个寄存器（上一个包 252）。
# 那一排的外壳挪成单独函数 KeyboardBottomRowHost 后还有 257，所以把 KeyboardView 和它的 lambda 也钉住，
# 不让 R8 把里层 lambda 再内联进外层。
-keepclassmembers,allowobfuscation,allowshrinking class com.kingzcheung.xime.ui.keyboard.KeyboardViewKt {
    *** KeyboardView*(...);
    *** KeyboardBottomRowHost*(...);
    *** KeyboardVoiceNoticeLayer*(...);
    *** KeyboardSchemePreparingLayer*(...);
    *** KeyboardDeployOverlay*(...);
}

# 键盘调节框（12-07 f11 包一弹键盘就闪退）：R8 把里层代码内联进 BoxWithConstraints 的内容 lambda 后，
# 它到了 249 个寄存器，R8 在一处用 move/from16（只搬数值）搬了一个对象，ART 校验报「copy1 … type=Reference」，
# 整个 KeyboardResizeOverlayKt 类加载不了（上一个能用的包是 245）。钉住 lambda 本身没用，所以把透明度那一行拆成
# ResizeOpacityRow，钉住它不让 R8 内联回去。
-keepclassmembers,allowobfuscation,allowshrinking class com.kingzcheung.xime.ui.keyboard.KeyboardResizeOverlayKt {
    *** ResizeOpacityRow*(...);
    *** ResizeActionButtonsRow*(...);
}

# 自定义按键页（#873/#876/#921）：键盘预览拆成单独函数并钉住，避免 R8 内联进外层可组合 lambda 产生大寄存器帧及双精度权重混用。
-keepclassmembers,allowobfuscation,allowshrinking class com.kingzcheung.xime.ui.settings.QwertySymbolEditorKt {
    *** LetterSymbolBoardPreview*(...);
}

# 键盘输入偏好 read（12-14 gi4 包）：R8 把 readFlags、withStoredKeySlides 和里面的小函数全内联进 read，
# read 到了 257 个寄存器（gi3 是 248），带参数的方法到 257 就可能像上面那样校验失败、键盘弹不出来。
# 钉住这两段不让内联回去。KeyboardInputPreferences 的构造参数已经很多（copy$default 255），以后再加字段要分组。
-keepclassmembers,allowobfuscation,allowshrinking class com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences$Companion {
    *** readFlags(...);
    *** withStoredKeySlides(...);
}
