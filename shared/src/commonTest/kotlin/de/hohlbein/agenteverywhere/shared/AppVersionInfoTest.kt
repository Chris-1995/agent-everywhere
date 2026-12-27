package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals

class AppVersionInfoTest {
    @Test
    fun versionLineJoinsVersionCodeAndBuildDate() {
        val info = AppVersionInfo(
            versionCode = 247001,
            versionName = "0.1.0",
            buildDate = "2026-12-22",
        )

        assertEquals("247001 · built 2026-12-22", info.versionLine)
    }

    @Test
    fun versionLineOmitsVersionCodeWhenAbsent() {
        val info = AppVersionInfo(
            versionCode = null,
            versionName = "0.1.0",
            buildDate = "2026-12-22",
        )

        assertEquals("built 2026-12-22", info.versionLine)
    }
}
