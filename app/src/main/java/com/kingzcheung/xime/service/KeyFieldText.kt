package com.kingzcheung.xime.service

/**
 * 密码、号码、数字框里填一段字，先后不乱（#903：自定义按键设的 aaa123bbb，打出来是 aaabbb123）。
 * 这些框里数字按键发（有的安全框只认按键），别的字符用 commitText。两条路到应用的先后不一样：commitText 当场写进去，
 * 按键要在应用里再排一次队。所以数字后面还有别的字符时，那些字符会跑到数字前面。
 */
internal object KeyFieldText {
    /** 按键发的字符。[periodIsKey]：数字框的小数点也按键发（#92）。 */
    private fun isKey(c: Char, periodIsKey: Boolean) = c in '0'..'9' || periodIsKey && c == '.'

    /** 全是按键发的字符。 */
    fun allKeys(text: String, periodIsKey: Boolean): Boolean = text.all { isKey(it, periodIsKey) }

    /** 照旧一个个发，先后也不会乱：别的字符都在按键发的前面（+86138…、abc123），或者根本没有。 */
    fun keepsOrder(text: String, periodIsKey: Boolean): Boolean =
        allKeys(text.dropWhile { !isKey(it, periodIsKey) }, periodIsKey)

    /** [key] 按键发一个字符（不是数字的由它自己 commitText），[period] 按键发小数点，[whole] 整段 commitText。 */
    inline fun type(text: String, periodIsKey: Boolean, key: (Char) -> Unit, period: () -> Unit, whole: (String) -> Unit) {
        if (!keepsOrder(text, periodIsKey)) whole(text)
        else text.forEach { if (periodIsKey && it == '.') period() else key(it) }
    }
}
