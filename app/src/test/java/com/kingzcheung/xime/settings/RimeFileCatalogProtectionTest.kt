package com.kingzcheung.xime.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 文件管理里，学习数据目录下面的文件不能当普通配置删掉。 */
class RimeFileCatalogProtectionTest {
    @Test fun learningDataInsideProtectedFoldersCannotBeDeleted() {
        assertFalse(RimeFileCatalog.classify("azookey", true).canDelete)
        assertFalse(RimeFileCatalog.classify("azookey/memory", true).canDelete)
        assertFalse(RimeFileCatalog.classify("azookey/memory/learning.dat", false).canDelete)
        assertFalse(RimeFileCatalog.classify("sync/abc-device/rime_ice.userdb.txt", false).canDelete)
        assertFalse(RimeFileCatalog.classify("sync/abc-device/notes.txt", false).canDelete)
        assertFalse(RimeFileCatalog.classify("cyime_cells/x/y.dict.yaml", false).canDelete)
        assertFalse(RimeFileCatalog.classify("rime_ice.userdb.txt", false).canDelete)
        assertFalse(RimeFileCatalog.classify(".cyime-cache/a.txt", false).canDelete)
    }

    @Test fun ordinaryUserFilesStayDeletable() {
        assertTrue(RimeFileCatalog.classify("my_notes.txt", false).canDelete)
        assertTrue(RimeFileCatalog.classify("mydir", true).canDelete)
        assertTrue(RimeFileCatalog.classify("mydir/sub/a.yaml", false).canDelete)
    }
}
