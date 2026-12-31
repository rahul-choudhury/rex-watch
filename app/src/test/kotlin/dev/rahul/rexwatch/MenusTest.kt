package dev.rahul.rexwatch

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.rahul.rexwatch.ui.GroupedMenu
import dev.rahul.rexwatch.ui.MenuAction
import dev.rahul.rexwatch.ui.RexTheme
import dev.rahul.rexwatch.ui.SettingsContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class MenusTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aMenuActsAndCloses() {
        val done = mutableListOf<String>()
        var open by mutableStateOf(true)
        compose.setContent { RexTheme(dynamic = false) {
            GroupedMenu(open, { open = false },
                listOf(MenuAction("New tab", R.drawable.ic_add, enabled = false) { done += "new" }),
                listOf(MenuAction("Copy text", R.drawable.ic_copy) { done += "copy" }, MenuAction("Rename session", R.drawable.ic_edit) { done += "rename" }))
        } }
        compose.onNodeWithText("New tab").assertIsNotEnabled()
        compose.onNodeWithText("Rename session").performClick()
        compose.waitForIdle()
        assertFalse(open)
        assertEquals(listOf("rename"), done)
        compose.onNodeWithText("Copy text").assertDoesNotExist()
    }

    @Test fun onlySettingsThatDoSomethingAnswerATap() {
        compose.setContent { RexTheme(dynamic = false) { SettingsContent("https://a.example.ts.net", listOf("~/code"), first = false, version = "1") } }
        compose.onNodeWithText("Rex Watch").assertHasNoClickAction()
        compose.onNodeWithText("Font licences").assertHasClickAction()
    }
}
