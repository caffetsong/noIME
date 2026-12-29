package com.kingzcheung.xime.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ImeRestoreTest {
    private val pkg = "com.cyletix.cyime"

    @Test fun readsThePackagesFromTheEnabledList() {
        val withUs = "com.oplus.keyboard/.service.ImeService:$pkg/com.kingzcheung.xime.service.XimeInputMethodService;-921088104"
        assertEquals(true, ImeRestore.listed(withUs, pkg))
        // ColorOS 17 用户消失时抓到的值：只剩系统键盘和 LatinIME。
        val gone = "com.oplus.keyboard/.service.ImeService:com.android.inputmethod.latin/.LatinIME"
        assertEquals(false, ImeRestore.listed(gone, pkg))
        assertEquals(false, ImeRestore.listed("", pkg))
        assertNull(ImeRestore.listed(null, pkg))
        // 只是前缀相同的别的包不算。
        assertEquals(false, ImeRestore.listed("$pkg.v2/x.Service", pkg))
    }

    @Test fun logLineKeepsOnlyPackageNames() {
        assertEquals("com.oplus.keyboard,com.android.inputmethod.latin",
            ImeRestore.packagesOf("com.oplus.keyboard/.service.ImeService;1;2:com.android.inputmethod.latin/.LatinIME"))
        assertEquals("空", ImeRestore.packagesOf(null))
    }
}
