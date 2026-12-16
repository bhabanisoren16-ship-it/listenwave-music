package com.wave.ui.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.wave.data.addons.AddonManifest
import com.wave.data.addons.AddonStore
import com.wave.data.addons.AudioAddon
import com.wave.data.library.LibraryStore
import com.wave.data.settings.AppSettings
import com.wave.data.settings.ThemeMode
import com.wave.data.settings.ThemeSettings
import com.wave.ui.theme.WaveTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Account & integrations: every service sits in one card with its own Connect button, and
 * Spotify's own options only show once Spotify is connected. Audio sources: a tapped source
 * offers its actions, and moving it changes the order sources are tried in.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi", application = android.app.Application::class)
class AccountPageTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val context get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Test fun servicesShareOneCardAndSpotifyOptionsWaitForSpotify() {
        AppSettings.init(context)
        LibraryStore.init(context)
        compose.setContent {
            WaveTheme(ThemeSettings().copy(mode = ThemeMode.DARK, dynamicColor = false)) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    SettingsScreen(PaddingValues(), onBack = {}, onOpenEqualizer = {}, onOpenReplay = {})
                }
            }
        }
        compose.onNodeWithText("Account & integrations").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Sign in").assertExists()
        val list = compose.onNode(hasScrollToNodeAction())
        list.performScrollToNode(hasText("Connected services", ignoreCase = true))
        list.performScrollToNode(hasText("Spotify"))
        compose.onNodeWithText("Spotify").assertExists()
        listOf("Discord", "Last.fm", "ListenBrainz", "Music server", "Telegram").forEach { service ->
            compose.onAllNodesWithText(service).assertCountEquals(0)
        }
        list.performScrollToNode(hasText("Link a device"))
        compose.onAllNodesWithText("Spotify Canvas").assertCountEquals(0)
        compose.onAllNodesWithText("Connect Spotify in Account first").assertCountEquals(0)
    }

    @Test fun amazonImportSitsUnderConnectedServicesAndOpensItsInstructions() {
        AppSettings.init(context)
        LibraryStore.init(context)
        compose.setContent {
            WaveTheme(ThemeSettings().copy(mode = ThemeMode.DARK, dynamicColor = false)) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    SettingsScreen(PaddingValues(), onBack = {}, onOpenEqualizer = {}, onOpenReplay = {})
                }
            }
        }
        compose.onNodeWithText("Account & integrations").performClick()
        compose.waitForIdle()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Import data", ignoreCase = true))
        compose.onNodeWithText("Import Amazon Music metadata from Personal Data backup").assertExists()
        compose.onNodeWithText("Instructions").performClick()
        compose.waitForIdle()
        // The writeup: how to ask Amazon, what arrives, and what only is taken from it.
        val page = compose.onNode(hasScrollToNodeAction())
        page.performScrollToNode(hasText("Steps to Request Your Data", ignoreCase = true))
        compose.onNodeWithText("Steps to Request Your Data", ignoreCase = true).assertExists()
        page.performScrollToNode(hasText("What to Expect in the Export", ignoreCase = true))
        compose.onNodeWithText("What to Expect in the Export", ignoreCase = true).assertExists()
        page.performScrollToNode(hasText("Saved Music", substring = true))
        compose.onNodeWithText("Your personal information is not imported. Only these come over:").assertExists()
        compose.onNodeWithText("Saved Music", substring = true).assertExists()
        page.performScrollToNode(hasText("Import metadata"))
        compose.onNodeWithText("Import metadata").assertExists()
        // Back returns to the account page, with the row still there.
        compose.onNodeWithText("Back").performClick()
        compose.waitForIdle()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Import Amazon Music metadata from Personal Data backup"))
        compose.onNodeWithText("Instructions").assertExists()
    }

    @Test fun movingASourceChangesTheOrder() {
        AppSettings.init(context)
        AddonStore.init(context)
        AddonStore.add("https://first.example.com", AddonManifest("a", "First Source", "1"))
        AddonStore.add("https://second.example.com", AddonManifest("b", "Second Source", "1"))
        compose.setContent {
            WaveTheme(ThemeSettings().copy(mode = ThemeMode.DARK, dynamicColor = false)) {
                AudioAddonsPage(onDismiss = {}, onAdd = {}, notice = null, onNotice = {})
            }
        }
        compose.onNodeWithText("First Source").performClick()
        compose.onAllNodesWithText("Move up").assertCountEquals(0)
        compose.onNodeWithText("Move down").performClick()
        compose.waitForIdle()
        assertEquals(listOf("Second Source", "First Source"), AddonStore.addons.value.map { it.manifest.name })
    }

    @Test fun adminAndEmptyLosslessListStayHidden() {
        AppSettings.init(context)
        AddonStore.init(context)
        try {
            AddonStore.syncCommunity(listOf(AudioAddon("admin:x", "https://example.com", AddonManifest("admin:x", "Opentune Bridge", "1"), admin = true)))
            compose.setContent {
                WaveTheme(ThemeSettings().copy(mode = ThemeMode.DARK, dynamicColor = false)) {
                    AudioAddonsPage(onDismiss = {}, onAdd = {}, notice = null, onNotice = {})
                }
            }
            compose.onAllNodesWithText("Lossless, in order").assertCountEquals(0)
            compose.onAllNodesWithText("Admin").assertCountEquals(0)
            compose.onAllNodesWithText("Opentune Bridge").assertCountEquals(0)
        } finally {
            AddonStore.syncCommunity(emptyList())
        }
    }

    @Test fun aTallerRowCanStillBeDraggedToTheTop() {
        // The second row is taller than the first (a divider, a wrapped status): dragged all
        // the way up it must land first, not stop second.
        assertEquals(0, sourceDropIndex(listOf(200, 260, 200), from = 1, top = 0f))
        assertEquals(0, sourceDropIndex(listOf(200, 202, 200), from = 1, top = 0f))
        // And to the bottom from the top.
        assertEquals(2, sourceDropIndex(listOf(260, 200, 200), from = 0, top = 400f))
        // Barely moved: stays put.
        assertEquals(1, sourceDropIndex(listOf(200, 200, 200), from = 1, top = 150f))
    }

    @Test fun audioSourcesIsOnTheMainSettingsPage() {
        AppSettings.init(context)
        LibraryStore.init(context)
        compose.setContent {
            WaveTheme(ThemeSettings().copy(mode = ThemeMode.DARK, dynamicColor = false)) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    SettingsScreen(PaddingValues(), onBack = {}, onOpenEqualizer = {}, onOpenReplay = {})
                }
            }
        }
        val list = compose.onNode(hasScrollToNodeAction())
        list.performScrollToNode(hasText("Audio sources"))
        compose.onAllNodesWithText("Audio sources").assertCountEquals(1)
        // Not on Sound and quality any more.
        compose.onNodeWithText("Sound and quality").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Audio sources").assertCountEquals(0)
        compose.onAllNodesWithText("Audio add-ons").assertCountEquals(0)
    }
}
