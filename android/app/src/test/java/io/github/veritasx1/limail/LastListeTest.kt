package io.github.veritasx1.limail

import io.github.veritasx1.limail.mail.Header
import io.github.veritasx1.limail.ui.AppModel
import io.github.veritasx1.limail.ui.Screen
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

/** Lasttest Nachrichtenliste (card ba83cec1, „flüssig bei 50 000 Mails“) – the data side of the list on the JVM: store,
 *  query and the steps of MessagesScreen's derive. Invented mails; plain SQLite here, SQLCipher on the phone is slower –
 *  frames and scrolling need the phone (card 3e9318c9). Only on request:
 *  LIMAIL_LAST=1 ./gradlew testDebugUnitTest --tests '*LastListeTest*' -i   (the numbers are in the output). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LastListeTest {
    @Test
    fun fiftyThousandMails() {
        assumeTrue(System.getenv("LIMAIL_LAST") == "1")
        val count = 50_000
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        val id = store.accounts().single().id
        val rnd = Random(8)
        val people = listOf("Bernd Beispiel", "Erna Muster", "Stadtwerke Musterstadt", "Verein Gartenfreunde", "Paketdienst")
        val now = System.currentTimeMillis()
        fun ms(start: Long) = "${(System.nanoTime() - start) / 1_000_000} ms"
        val out = mutableListOf<String>()
        var t = System.nanoTime()
        (1L..count).chunked(5000).forEach { chunk ->
            store.putHeaders(id, "Last", chunk.map { uid ->
                val who = people[rnd.nextInt(people.size)]
                Header(uid, "<m$uid@beispiel.test>", who, who.lowercase().replace(" ", ".") + "@beispiel.test", listOf("erika@beispiel.test"),
                    "Nachricht Nr. $uid", now - (count - uid) * 600_000, rnd.nextDouble() > 0.1, rnd.nextDouble() < 0.03,
                    rnd.nextDouble() < 0.1, 4000, attachments = rnd.nextDouble() < 0.15,
                    thread = if (uid % 5 != 0L) "<faden${uid / 4}@beispiel.test>" else null, forwarded = rnd.nextDouble() < 0.03)
            })
        }
        out += "Speicher füllen ($count): ${ms(t)}"
        val model = AppModel(store, helper.fake(), background = { it() }, main = { it() })
        val screen = Screen.Messages("Last", listOf(id to "Last"))
        repeat(2) { round ->
            t = System.nanoTime()
            val all = model.listMails(screen)
            out += "listMails (${if (round == 0) "kalt" else "warm"}): ${ms(t)} · ${all.size} Mails"
            t = System.nanoTime()
            val rows = model.conversations(model.filtered(all))
            out += "filtered + conversations: ${ms(t)} · ${rows.size} Zeilen"
            t = System.nanoTime()
            model.followUps(screen.boxes); model.importantKept(screen, all, true)
            out += "Nachfassen + Wichtig: ${ms(t)}"
        }
        var pages = 0
        t = System.nanoTime()
        while (true) {
            val before = model.listLimit(screen)
            model.loadOlder(screen)
            if (model.listLimit(screen) == before) break
            model.listMails(screen); pages++
        }
        out += "Seitenweise bis zur letzten Mail: $pages Seiten in ${ms(t)} · ${model.listMails(screen).size} Mails"
        println("\nLasttest Nachrichtenliste Android (JVM) – $count erfundene E-Mails\n" + out.joinToString("\n") { "  $it" })
    }
}
