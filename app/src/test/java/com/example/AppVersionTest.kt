package com.example

import com.example.util.AppVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppVersionTest {

    @Test
    fun buildConfigVersionIsValidSemVer() {
        assertTrue(
            "BuildConfig.VERSION_NAME (${BuildConfig.VERSION_NAME}) must follow SemVer MAJOR.MINOR.PATCH",
            AppVersion.isValidSemVer(BuildConfig.VERSION_NAME),
        )
        assertEquals(10800, BuildConfig.VERSION_CODE)
        assertEquals("1.8.0", BuildConfig.VERSION_NAME)
    }

    @Test
    fun semVerFormattingAndCodeFormula() {
        assertEquals("1.8.0", AppVersion.formatVersionName(1, 8, 0))
        assertEquals(10800, AppVersion.formatVersionCode(1, 8, 0))
        assertEquals(20003, AppVersion.formatVersionCode(2, 0, 3))
        assertTrue(AppVersion.isValidSemVer("1.0.0"))
        assertTrue(AppVersion.isValidSemVer("2.3.4-beta.1"))
        assertFalse(AppVersion.isValidSemVer("1.0"))
        assertFalse(AppVersion.isValidSemVer("v1.0.0"))
    }

    @Test
    fun changelogEntriesUseValidSemVerAndStartWithCurrentVersion() {
        assertTrue(AppVersion.changelog.isNotEmpty())
        assertEquals(BuildConfig.VERSION_NAME, AppVersion.changelog.first().version)
        AppVersion.changelog.forEach { entry ->
            assertTrue("Invalid changelog SemVer: ${entry.version}", AppVersion.isValidSemVer(entry.version))
            assertTrue(entry.highlights.isNotEmpty())
        }
    }

    @Test
    fun minSdkIsS5MiniCompatible() {
        assertTrue(
            "minSdk (${BuildConfig.MIN_SDK_VERSION}) must be <= 23 for official Galaxy S5 mini Android 6.0.1",
            BuildConfig.MIN_SDK_VERSION <= 23,
        )
    }
}
