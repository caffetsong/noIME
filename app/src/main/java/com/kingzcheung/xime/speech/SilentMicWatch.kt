package com.kingzcheung.xime.speech

/**
 * 录音开着、麦克风却没给声音时怎么办（#1244：手机连着车机时语音没反应，别的输入法正常）。
 *
 * 安卓同一时刻只把麦克风给一个应用，没拿到的那个照样能录，录到的全是 0，也不报错；录音被指到车机、
 * 蓝牙这类没在工作的麦克风上时同样全是 0。以前键盘上只看到一直没有字。
 *
 * 真麦克风再安静也有底噪，所以只看「一个采样都不为 0」：
 * - 系统说这段录音被静音了：0.2 秒就换（[Step.RETAKE]：重新开麦，说明这段录音不能分给别人）；
 * - 系统没说：从开麦起一直全是 0 才换。录音指到了车机、蓝牙这类麦克风时等 1 秒；用的就是手机自己的或插线的，
 *   或者刚打开蓝牙耳机（通话声道要一会儿才接通）时等 3 秒——有的手机降噪后安静时也会给 0，听到过声音的就不算。
 * 一次听写只换一回；换了还是没有声音，提示一次（[Step.WARN]），录音不停。
 * 通话时麦克风归通话，不去抢，只提示。
 */
internal class SilentMicWatch {
    enum class Step { NONE, RETAKE, WARN }

    /** 从上一个不为 0 的采样到现在多久。 */
    private var zeroMs = 0
    /** 这支麦克风给过声音。 */
    private var heard = false
    private var retaken = false
    private var warned = false

    /**
     * 每读到一块调一次。[silenced]、[inCall]、[patient]（多等一会儿）要问系统，只在全是 0 够久时才调用。
     */
    fun next(allZero: Boolean, ms: Int, silenced: () -> Boolean, inCall: () -> Boolean, patient: () -> Boolean): Step {
        if (!allZero) {
            zeroMs = 0
            heard = true
            return Step.NONE
        }
        if (warned) return Step.NONE
        zeroMs += ms
        if (zeroMs < SILENCED_MS) return Step.NONE
        val taken = silenced()
        val dead = !heard && zeroMs >= DEAD_MS && (zeroMs >= PATIENT_MS || !retaken && !patient())
        if (!taken && !dead) return Step.NONE
        if (!retaken && !inCall()) {
            retaken = true
            heard = false
            zeroMs = 0
            return Step.RETAKE
        }
        // 刚换过麦，系统的状态要一会儿才更新：多等一等再说没有声音。
        if (retaken && zeroMs < DEAD_MS) return Step.NONE
        warned = true
        return Step.WARN
    }

    companion object {
        const val SILENCED_MS = 200
        const val DEAD_MS = 1000
        /** 麦克风看着没问题，或者已经换过一次：多等一会儿，免得把开口前的安静当成坏了。 */
        const val PATIENT_MS = 3000

        fun allZero(buffer: ShortArray, count: Int): Boolean {
            for (i in 0 until count) if (buffer[i].toInt() != 0) return false
            return true
        }

        fun warning(silenced: Boolean, inCall: Boolean): String = when {
            inCall -> "正在通话，麦克风归通话用，听不到你说话"
            silenced -> "麦克风被别的应用占着，听不到声音。关掉它再试"
            else -> "麦克风没有声音。请看看系统的麦克风开关，或断开车机、蓝牙再试"
        }
    }
}
