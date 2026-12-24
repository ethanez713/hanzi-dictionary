package com.hanzidictionary.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PackFileTest {
    @Test
    fun aPackAndroidHasOpenedIsStillWhole() {
        assertTrue(isPackFileWhole(installed = 2_588_672, bundled = 2_588_672))
        assertTrue(isPackFileWhole(installed = 2_592_768, bundled = 2_588_672))
    }

    @Test
    fun aCutOffOrEmptyCopyIsNot() {
        assertFalse(isPackFileWhole(installed = 2_000_000, bundled = 2_588_672))
        assertFalse(isPackFileWhole(installed = 0, bundled = null))
    }

    @Test
    fun anUnknownBundledSizeAcceptsAnyContent() = assertTrue(isPackFileWhole(installed = 1, bundled = null))
}
