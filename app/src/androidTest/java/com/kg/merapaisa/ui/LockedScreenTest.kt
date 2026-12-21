package com.kg.merapaisa.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kg.merapaisa.LocalAppTheme
import com.kg.merapaisa.themes
import com.kg.merapaisa.ui.theme.MeraPaisaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The app lock with the phone's own screen lock taken away since. The prompt fails at once then, and the
 * locked screen used to say only "Unlock Mera Paisa", with nothing to say why it never opened.
 */
@RunWith(AndroidJUnit4::class)
class LockedScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private var unlocks = 0
    private var settings = 0

    private fun show(noScreenLock: Boolean) {
        val theme = themes.first()
        compose.setContent {
            MeraPaisaTheme(theme) {
                CompositionLocalProvider(LocalAppTheme provides theme) {
                    LockedScreen(onUnlock = { unlocks++ }, noScreenLock = noScreenLock, onSetScreenLock = { settings++ })
                }
            }
        }
    }

    @Test
    fun withNoScreenLockItSaysSoAndOpensThePhonesSettings() {
        show(noScreenLock = true)
        compose.onNodeWithText("your phone has none now", substring = true).assertExists()
        compose.onNodeWithText("Unlock Mera Paisa").assertDoesNotExist()
        compose.onNodeWithText("Set a screen lock").performClick()
        assertEquals(1, settings)
        assertEquals(0, unlocks)
    }

    @Test
    fun withAScreenLockItAsksForIt() {
        show(noScreenLock = false)
        compose.onNodeWithText("your phone has none now", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Unlock Mera Paisa").performClick()
        assertEquals(1, unlocks)
        assertEquals(0, settings)
    }
}
