package dev.petrov.ymplayer2

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.petrov.ymplayer2.designsystem.skin.Backdrop
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SkinUiTest {
    @get:Rule val compose = createAndroidComposeRule<SkinTestActivity>()
    private fun node(tag: String): SemanticsNodeInteraction {
        if (tag.startsWith("skin_choose") || tag in setOf("skin_restore", "skin_active"))
            compose.onNodeWithTag("skins_list").performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag)
    }
    private fun dpad(tag: String) {
        if (compose.activity.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK != android.content.res.Configuration.UI_MODE_TYPE_TELEVISION) {
            node(tag).performClick()
            return
        }
        node(tag).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithTag(tag).assertIsFocused().performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionCenter) }
    }
    @Test fun sectionButtonsRevealTheSameSkinTextureAsTheScreen() {
        val repo = compose.activity.skins
        compose.waitUntil(10000) { repo.state.value.ready }
        runBlocking { repo.restore().join() }
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val header = node("shell_header").fetchSemanticsNode().boundsInWindow
        val button = node("nav_library").assertIsDisplayed().fetchSemanticsNode().boundsInWindow
        val plain = requireNotNull(automation.takeScreenshot())
        fun changed(frame: Bitmap, region: Rect): Boolean {
            var pixels = 0
            for (x in region.left.toInt() until region.right.toInt()) {
                for (y in region.top.toInt() until region.bottom.toInt()) {
                    if (plain.getPixel(x, y) != frame.getPixel(x, y)) pixels++
                }
            }
            return pixels > region.width * region.height * .02f
        }
        try {
            runBlocking { repo.previewBackground(Backdrop.GRID).join(); repo.applyPreview().join() }
            assertEquals(Backdrop.GRID, repo.state.value.background)
            // An idle Compose tree can still have the old frame on the display. Use the
            // header as a control, then check the button in that exact same frame.
            compose.waitUntil(10_000) {
                val frame = requireNotNull(automation.takeScreenshot())
                try {
                    if (!changed(frame, header)) return@waitUntil false
                    assertTrue("Skin texture hidden behind section buttons", changed(frame, button))
                    true
                } finally { frame.recycle() }
            }
        } finally {
            plain.recycle()
            runBlocking { repo.restore().join() }
        }
    }

    @Test fun previewBackgroundCancelApplyAndRestoreUseSeparateActions() {
        val repo = compose.activity.skins
        compose.waitUntil(10000) { repo.state.value.ready }
        runBlocking { repo.restore().join() }
        compose.onNodeWithTag("profiles").performClick()
        compose.onNodeWithTag("profiles_list").performScrollToNode(hasTestTag("profile_settings"))
        compose.onNodeWithTag("profile_settings").performClick()
        compose.onNodeWithTag("settings_skins").performScrollTo().performClick()
        dpad("skin_choose_harbor")
        node("skin_preview_name").assertTextEquals("Предпросмотр: Гавань")
        assertEquals("prism", repo.state.value.active.id)
        assertEquals("harbor", repo.state.value.displayed.id)
        node("skin_bg_PLAIN").performScrollTo().performClick()
        compose.waitUntil(10000) { repo.state.value.previewBackground != null }
        node("skin_cancel").performClick()
        compose.waitUntil(10000) { repo.state.value.preview == null }
        assertEquals("prism", repo.state.value.active.id)
        node("skin_choose_olive").performClick()
        dpad("skin_apply")
        compose.waitUntil(10000) { repo.state.value.active.id == "olive" }
        node("skin_active").assertTextEquals("Сейчас: Олива")
        node("skin_restore").performClick()
        compose.waitUntil(10000) { repo.state.value.preview != null }
        assertEquals("olive", repo.state.value.active.id)
        node("skin_apply").performClick()
        compose.waitUntil(10000) { repo.state.value.active.id == "prism" }
        compose.onNodeWithTag("navigate_up").performClick()
        compose.onNodeWithTag("settings_skins").assertExists()
    }
}
