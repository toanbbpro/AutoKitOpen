package com.toanbb.autokitopen

import com.toanbb.autokitopen.update.Version
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionTest {

    @Test
    fun parseValidVersions() {
        assertArrayEquals(intArrayOf(1, 2, 0), Version.parse("v1.2.0"))
        assertArrayEquals(intArrayOf(1, 10, 0), Version.parse("V1.10.0-beta+12"))
        assertArrayEquals(intArrayOf(1, 1, 0), Version.parse("1.1"))
    }

    @Test
    fun isNewerComparisons() {
        assertTrue(Version.isNewer("v1.2.0", "1.1.0"))
        assertFalse(Version.isNewer("1.1.0", "1.1.0"))
        assertTrue(Version.isNewer("v1.10.0", "1.9.9"))
        assertFalse(Version.isNewer("v1.1", "1.1.0"))
    }

    @Test
    fun invalidVersions() {
        assertNull(Version.parse("abc"))
        assertNull(Version.parse(""))
        assertNull(Version.parse("1.2.3.4"))
        assertFalse(Version.isNewer("abc", "1.0.0"))
        assertFalse(Version.isNewer("1.2.0", "bad"))
    }
}
