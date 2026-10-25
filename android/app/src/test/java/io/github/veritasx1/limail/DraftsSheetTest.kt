package io.github.veritasx1.limail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.mail.Header
import io.github.veritasx1.limail.ui.AppModel
import io.github.veritasx1.limail.ui.LiMailUi
import io.github.veritasx1.limail.ui.LocalPalette
import io.github.veritasx1.limail.ui.Palette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Card 4d25a26e (from e9c58b84): „Neue E-Mail“ held down lists the drafts, like the iPhone; tapping one writes on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class DraftsSheetTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun holdComposeForDrafts() {
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        val id = store.accounts().single().id
        store.putHeaders(id, "Entwürfe", listOf(Header(501, "<entwurf@beispiel.test>", "Erna", "erna@beispiel.test",
            listOf("karl.beispiel@beispiel.test"), "Kuchen für Samstag", System.currentTimeMillis(), true, false, false, 300)))
        val model = AppModel(store, helper.fake(), background = { it() }, main = { it() })
        compose.setContent { CompositionLocalProvider(LocalPalette provides Palette(false)) { LiMailUi(model) } }
        compose.onAllNodesWithContentDescription(tr("Neue E-Mail")).onFirst().performTouchInput { longClick() }
        // „Entwürfe“ is also a mailbox in the list behind – check the sheet itself.
        assertTrue(model.draftsOpen.value)
        compose.onNodeWithText("Kuchen für Samstag – karl.beispiel@beispiel.test").performClick()
        compose.waitForIdle()
        assertFalse(model.draftsOpen.value)
        assertEquals("Kuchen für Samstag", model.draft.value?.subject)
    }
}
