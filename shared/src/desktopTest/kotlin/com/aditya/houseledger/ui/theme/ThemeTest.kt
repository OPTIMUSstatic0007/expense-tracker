package com.aditya.houseledger.ui.theme

import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.Color
import com.aditya.houseledger.platform.PlatformUi
import com.aditya.houseledger.platform.ThemeMode
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private object FakePlatform : PlatformUi {
    override val reducedMotion = false
    override fun dynamicLightAccent(): Color? = null
}

@OptIn(ExperimentalTestApi::class)
class ThemeTest {
    private fun resolve(mode: ThemeMode, systemDark: Boolean): HlColors {
        var seen: HlColors? = null
        runComposeUiTest {
            setContent {
                HouseLedgerTheme(mode, FakePlatform, systemDark = systemDark) { seen = LocalHlColors.current }
            }
            waitForIdle()
        }
        return seen!!
    }

    @Test
    fun followsSystemAndManual() {
        assertEquals(Tokens.Dark, resolve(ThemeMode.DARK, systemDark = false))
        assertEquals(Tokens.Light, resolve(ThemeMode.LIGHT, systemDark = true))
        assertEquals(Tokens.Dark, resolve(ThemeMode.SYSTEM, systemDark = true))
        assertEquals(Tokens.Light, resolve(ThemeMode.SYSTEM, systemDark = false))
    }

    @Test
    fun reducedMotionSnaps() {
        assertTrue(Motion(reduced = true).spec(tween<Float>(300)) is SnapSpec<*>)
        assertTrue(Motion(reduced = false).spec(tween<Float>(300)) !is SnapSpec<*>)
    }
}
