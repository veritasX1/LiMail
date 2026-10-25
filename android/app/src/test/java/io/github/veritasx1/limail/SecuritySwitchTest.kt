package io.github.veritasx1.limail

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.ui.AppModel
import io.github.veritasx1.limail.ui.LocalPalette
import io.github.veritasx1.limail.ui.Palette
import io.github.veritasx1.limail.ui.SecuritySection
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Card ab04cbed: „Verschlüsselung und Signatur“ turns on with one tap – and the per-account rows appear. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SecuritySwitchTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun switchTurnsOn() {
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        val model = AppModel(store, helper.fake(), background = { it() }, main = { it() })
        compose.setContent { CompositionLocalProvider(LocalPalette provides Palette(false)) { Column { SecuritySection(model) } } }
        val switch = compose.onAllNodes(isToggleable())[0]
        switch.assertIsOff()
        switch.performClick()
        compose.waitForIdle()
        switch.assertIsOn()
        assertTrue(compose.onAllNodesWithText(tr("S/MIME-Zertifikat importieren …")).fetchSemanticsNodes().isNotEmpty())
    }

    /** Card 70468439: „Quelltext zeigen“ is off from the start; on, a kept mail gives its source with every header line. */
    @Test
    fun showSourceIsAProfiFunktion() {
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        val model = AppModel(store, helper.fake(), background = { it() }, main = { it() })
        org.junit.Assert.assertFalse(model.showSource)
        model.showSource = true
        assertTrue(model.showSource)
        val mail = store.list(store.accounts().flatMap { a -> store.mailboxes(a.id).map { a.id to it.name } }, limit = 1000)
            .first { store.raw(it.account, it.mailbox, it.header.uid) != null || true }
        store.putRaw(mail.account, mail.mailbox, mail.header.uid, "Message-ID: <x@limail.test>\r\nSubject: S\r\n\r\nText".toByteArray())
        val (text, size) = model.sourceOf(mail)!!
        assertTrue(text.startsWith("Message-ID: <x@limail.test>"))
        org.junit.Assert.assertEquals(text.length, size)
    }

    /** Card 49e45530: „Entfernte Inhalte blockieren“ is on from the start; off, every mail may load its pictures. */
    @Test
    fun privacySwitch() {
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        val model = AppModel(store, helper.fake(), background = { it() }, main = { it() })
        val mail = store.list(store.accounts().flatMap { a -> store.mailboxes(a.id).map { a.id to it.name } }, limit = 1000).first()
        assertTrue(model.blockRemote && !model.remoteAllowed(mail))
        model.blockRemote = false
        assertTrue(!model.blockRemote && model.remoteAllowed(mail))
    }
}
