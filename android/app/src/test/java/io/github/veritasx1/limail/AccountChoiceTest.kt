package io.github.veritasx1.limail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performSemanticsAction
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.ui.LiMailUi
import io.github.veritasx1.limail.ui.LocalPalette
import io.github.veritasx1.limail.ui.Palette
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import io.github.veritasx1.limail.ui.AppModel
import io.github.veritasx1.limail.ui.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Cards 52d5c104 and b5693086 (Michelle 24.10., a Gmail and an own-domain account): two accounts with the same sender's name
 *  are told apart by their „Beschreibung“; a new mail is written from the mailbox's account, and „Von:“ changes it – the
 *  signature goes along. Invented accounts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccountChoiceTest {
    @get:org.junit.Rule
    val compose = createComposeRule()

    /** Michelle 24.10. (0.1r): a tap on the Gmail entry of „Von“ chose nothing – here the same on the screen. And a
     *  „Beschreibung“ equal to the address is shown once, not „a – a“. */
    @Test
    fun chooseSenderOnScreen() {
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        val first = store.accounts().single()
        val gmail = Server("imap.gmail.com", 993, Security.SSL, "erna.beispiel@gmail.com")
        val own = Server("mail.beispiel.test", 993, Security.SSL, "erna@eigene.test")
        val second = store.addAccount(first.name, "erna.beispiel@gmail.com", gmail, gmail)
        val third = store.addAccount(first.name, "erna@eigene.test", own, own)
        val model = AppModel(store, helper.fake(), background = { it() }, main = { it() })
        compose.setContent { CompositionLocalProvider(LocalPalette provides Palette(false)) { LiMailUi(model) } }
        compose.runOnIdle { model.open(Screen.Messages("eigene", listOf(third to "INBOX"))); model.compose() }
        compose.waitForIdle()
        // The rows by their click action (a touch did not reach them under Robolectric); the choice itself by a real touch.
        compose.onNodeWithText(tr("Kopie/Blindkopie, Von:")).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.onNodeWithText("erna@eigene.test").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)   // the Von row
        assertTrue("the address is shown twice", compose.onAllNodes(hasText("erna@eigene.test – erna@eigene.test")).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Gmail – erna.beispiel@gmail.com").performClick()
        compose.waitForIdle()
        assertEquals(second, model.draft.value!!.account)
        compose.onNodeWithText("erna.beispiel@gmail.com").assertExists()
    }

    @Test
    fun descriptionAndSender() {
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        val first = store.accounts().single()
        val gmail = Server("imap.gmail.com", 993, Security.SSL, "erna.beispiel@gmail.com")
        val own = Server("mail.beispiel.test", 993, Security.SSL, "erna@beispiel.test")
        val second = store.addAccount(first.name, "erna.beispiel@gmail.com", gmail, gmail)
        val third = store.addAccount(first.name, "erna@eigene.test", own, own)
        val model = AppModel(store, helper.fake(), background = { it() }, main = { it() })
        val accounts = model.accounts().associateBy { it.id }
        // The same sender's name, three different labels: the provider, else the address.
        assertEquals("Gmail", accounts.getValue(second).label)
        assertEquals("erna@eigene.test", accounts.getValue(third).label)
        assertEquals(first.name, accounts.getValue(third).name)
        model.setAccountDescription(accounts.getValue(third), "  Verein  ")
        assertEquals("Verein", model.accounts().first { it.id == third }.label)
        model.setAccountDescription(model.accounts().first { it.id == third }, "")
        assertEquals("erna@eigene.test", model.accounts().first { it.id == third }.label)

        // A new mail from the mailbox open now – not always the first account.
        model.setSignature(second, "Gruß aus Gmail")
        model.setSignature(third, "Gruß vom Verein")
        model.open(Screen.Messages("Verein", listOf(third to "INBOX")))
        model.compose()
        assertEquals(third, model.draft.value!!.account)
        assertTrue(model.draft.value!!.text.contains("Gruß vom Verein"))
        // „Von:“: the other account writes, its signature takes the old one's place.
        model.setDraftAccount(second)
        assertEquals(second, model.draft.value!!.account)
        assertTrue(model.draft.value!!.text.contains("Gruß aus Gmail"))
        assertFalse(model.draft.value!!.text.contains("Gruß vom Verein"))
    }
}
