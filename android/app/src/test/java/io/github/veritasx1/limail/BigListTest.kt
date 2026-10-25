package io.github.veritasx1.limail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsDisplayed
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.mail.Header
import io.github.veritasx1.limail.ui.AppModel
import io.github.veritasx1.limail.ui.LiMailUi
import io.github.veritasx1.limail.ui.LocalPalette
import io.github.veritasx1.limail.ui.Palette
import io.github.veritasx1.limail.ui.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Card 45ec0bca (Michelle 08.10.): in a mailbox of 20 000 mails fast scrolling stuttered while older mails came in – the
 *  whole list was read and grouped again on the main thread each time. Big lists are now worked out in the background;
 *  the list must still follow every change (here: a mail deleted in a list of 2 500). Invented mails only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class BigListTest {
    @get:Rule val compose = createComposeRule()

    /** Card 761bc242: a new mail on top of a big list is read alone and put on top (then the whole list follows). */
    @Test
    fun newMailOnTopOfBigList() {
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        val id = store.accounts().single().id
        val now = System.currentTimeMillis()
        store.putHeaders(id, "INBOX", (1..2_500).map { i ->
            Header(10_000L + i, "<gross$i@beispiel.test>", "Leistung", "leistung@beispiel.test", listOf("erna@beispiel.test"),
                "Leistung $i", now - (2_500 - i) * 60_000L, true, false, false, 900)
        })
        val model = AppModel(store, helper.fake(), background = { it() }, main = { it() })
        compose.setContent { CompositionLocalProvider(LocalPalette provides Palette(false)) { LiMailUi(model) } }
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText("Leistung 2500").assertExists()
        compose.runOnIdle {
            store.putHeaders(id, "INBOX", listOf(Header(20_000L, "<neu@beispiel.test>", "Erna", "erna@beispiel.test",
                listOf("erika@beispiel.test"), "Ganz neu", now + 60_000L, false, false, false, 400)))
            model.version.intValue++
        }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Ganz neu")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Leistung 2500").assertExists()
    }

    /** Card 761bc242 (Michelle's film 24.10.): the list stands at the top, a new mail comes – it is in sight in the next
     *  frame, not only after the next pass. Also when the user had scrolled a little into the rows. */
    @Test
    fun newMailInSightAtTop() {
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        val id = store.accounts().single().id
        val now = System.currentTimeMillis()
        store.putHeaders(id, "INBOX", (1..40).map { i ->
            Header(30_000L + i, "<klein$i@beispiel.test>", "Bahn", "bahn@beispiel.test", listOf("erna@beispiel.test"),
                "Fahrplan $i", now - (40 - i) * 60_000L, true, false, false, 900)
        })
        val model = AppModel(store, helper.fake(), background = { it() }, main = { it() })
        compose.setContent { CompositionLocalProvider(LocalPalette provides Palette(false)) { LiMailUi(model) } }
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText("Fahrplan 40").assertIsDisplayed()
        fun arrive(uid: Long, subject: String) {
            compose.runOnIdle {
                store.putHeaders(id, "INBOX", listOf(Header(uid, "<$uid@beispiel.test>", "Erna", "erna@beispiel.test",
                    listOf("erika@beispiel.test"), subject, System.currentTimeMillis() + uid, false, false, false, 400)))
                model.version.intValue++
            }
            compose.waitForIdle()
            compose.onNodeWithText(subject).assertIsDisplayed()
        }
        arrive(40_001, "Ganz neu oben")
        // Scrolled until the title is gone and the newest row stands at the very top: a new one comes in sight too.
        compose.onAllNodes(hasScrollAction()).onFirst().performScrollToIndex(1)
        compose.waitForIdle()
        assertTrue("the title is still in sight", runCatching { compose.onNodeWithText(tr("Suchen")).assertIsDisplayed() }.isFailure)
        compose.onNodeWithText("Ganz neu oben").assertIsDisplayed()
        arrive(40_002, "Noch neuer")
    }

    @Test
    fun bigListFollowsChanges() {
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        val id = store.accounts().single().id
        val now = System.currentTimeMillis()
        store.putHeaders(id, "INBOX", (1..2_500).map { i ->
            Header(10_000L + i, "<gross$i@beispiel.test>", "Leistung", "leistung@beispiel.test", listOf("erna@beispiel.test"),
                "Leistung $i", now - (2_500 - i) * 60_000L, true, false, false, 900)
        })
        val model = AppModel(store, helper.fake(), background = { it() }, main = { it() })
        compose.setContent { CompositionLocalProvider(LocalPalette provides Palette(false)) { LiMailUi(model) } }
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText("Leistung 2500").assertExists()
        val newest = store.list(listOf(id to "INBOX"), limit = 1).single()
        compose.runOnIdle { model.trash(newest) }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Leistung 2500")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Leistung 2499").assertExists()
    }

    /** Michelle's second measurement (08.10.): the first pass still stuttered while older mails came in. Now they come
     *  without a new [AppModel.version] (that made the whole app ask the database again on the main thread) and the list
     *  works itself out in the background – also when it is small; and the backend finds where to go on with one number. */
    @Test
    fun olderMailsComeInQuietly() {
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        val id = store.accounts().single().id
        val now = System.currentTimeMillis()
        fun batch(from: Int, to: Int) = (from..to).map { i ->
            Header(i.toLong(), "<alt$i@beispiel.test>", "Leistung", "leistung@beispiel.test", listOf("erna@beispiel.test"),
                "Alt $i", now - 86_400_000L - (1_000 - i) * 60_000L, true, false, false, 900)
        }
        // The oldest kept UID, as the whole list would say it – without reading the list.
        assertEquals(store.list(listOf(id to "INBOX"), limit = Int.MAX_VALUE).minOf { it.header.uid }, store.oldestUid(id, "INBOX"))
        assertEquals(null, store.oldestUid(id, "Gibt es nicht"))
        // What a batch brought is read on its own – below the list's oldest UID, newest first – not the whole mailbox again.
        store.putHeaders(id, "INBOX", batch(70, 72))
        assertEquals(listOf(71L, 70L), store.listBelow(id, "INBOX", 72).map { it.header.uid })
        val backend = object : io.github.veritasx1.limail.ui.Backend by helper.fake() {
            override fun loadOlder(account: Long, mailbox: String, limit: Int): Int {
                store.putHeaders(account, mailbox, batch(1, 60)); return 60
            }
        }
        val model = AppModel(store, backend, background = { it() }, main = { it() })
        compose.setContent { CompositionLocalProvider(LocalPalette provides Palette(false)) { LiMailUi(model) } }
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.waitForIdle()
        val before = model.version.intValue
        compose.runOnIdle { model.loadOlder(model.screen as Screen.Messages) }
        compose.waitForIdle()
        assertEquals(before, model.version.intValue)
        assertEquals(1, model.olderLoaded.intValue)
        compose.waitUntil(5_000) {
            runCatching { compose.onNode(hasScrollAction()).performScrollToNode(hasText("Alt 1")); true }.getOrDefault(false)
        }
    }

    /** Michelle's simpleperf (08.10.): 13 % of the main thread went into the swipe buttons behind every row, built while
     *  nobody swiped. They are there only while a row is moved – and then fully, as before. */
    @Test
    fun swipeButtonsOnlyWhileSwiping() {
        val helper = ScreensShotTest()
        val model = AppModel(helper.demoStore(), helper.fake(), background = { it() }, main = { it() })
        compose.setContent { CompositionLocalProvider(LocalPalette provides Palette(false)) { LiMailUi(model) } }
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.waitForIdle()
        fun behind() = compose.onAllNodesWithTag(io.github.veritasx1.limail.ui.SWIPE_BEHIND, useUnmergedTree = true).fetchSemanticsNodes().size
        assertEquals(0, behind())
        val first = model.store.list(model.store.accounts().map { it.id to "INBOX" }, limit = 1).single()
        compose.onAllNodesWithText(first.header.subject).onFirst().performTouchInput { swipeLeft(startX = right - 10f, endX = right - 600f) }
        compose.waitForIdle()
        assertEquals(1, behind())
        compose.onNodeWithText(tr("Papierkorb")).assertExists()
    }
}
