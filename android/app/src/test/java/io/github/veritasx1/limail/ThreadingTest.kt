package io.github.veritasx1.limail

import io.github.veritasx1.limail.mail.Header
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Card d863895f (Michelle 08.10.): a 20-mail chain whose References kept only the last ten IDs fell apart after the 11th
 *  mail. Any known reference counts now, and conversations that began apart join – also when an answer comes before the
 *  mail it answers. Twin of test_conversation_with_cut_references (Ubuntu). Invented mails only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThreadingTest {
    private fun h(uid: Long, id: String, subject: String, thread: String?, related: List<String>) =
        Header(uid, id, "Bernd", "bernd@beispiel.test", listOf("erna@beispiel.test"), subject, 1_000L * uid, true, false, false, 900,
            thread = thread, related = related)

    @Test
    fun cutReferencesAndAnswersFirst() {
        val store = ScreensShotTest().demoStore()
        val account = store.accounts().single().id
        val ids = (0 until 20).map { "<kette$it@beispiel.test>" }
        // As the mail client reads them: thread = first of References, related = In-Reply-To, then References newest first.
        store.putHeaders(account, "INBOX", (0 until 20).map { i ->
            val refs = ids.take(i).takeLast(10)
            h(1_000L + i, ids[i], if (i == 0) "Kette" else "Re: Kette", refs.firstOrNull() ?: ids[i],
                (listOfNotNull(ids.getOrNull(i - 1)) + refs.reversed()).distinct())
        })
        assertEquals(20, store.conversation(account, ids[0]).size)

        // The answer first, the mail it answers later (its own References start further up).
        store.putHeaders(account, "INBOX", listOf(h(2_000, "<antwort@beispiel.test>", "Re: Frage", "<frage@beispiel.test>", listOf("<frage@beispiel.test>"))))
        store.putHeaders(account, "INBOX", listOf(h(2_001, "<frage@beispiel.test>", "Re: Frage", "<anfang@beispiel.test>", listOf("<anfang@beispiel.test>"))))
        assertEquals(setOf("<frage@beispiel.test>", "<antwort@beispiel.test>"),
            store.conversation(account, "<anfang@beispiel.test>").map { it.header.messageId }.toSet())
    }
}
