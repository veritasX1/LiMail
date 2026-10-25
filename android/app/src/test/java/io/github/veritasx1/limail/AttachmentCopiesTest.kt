package io.github.veritasx1.limail

import androidx.test.core.app.ApplicationProvider
import io.github.veritasx1.limail.mail.Attachment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Michelle 08.10. (card 303374c9): plain copies of attachments live only as long as they are needed – the preview's goes
 *  when it closes, one handed to another app when LiMail is in front again or after ten minutes at the latest. Before,
 *  they stayed in the cache until the next cold start, sometimes for days. Invented data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AttachmentCopiesTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val pdf = Attachment("rechnung.pdf", "application/pdf", 20, false)
    private val folder get() = File(context.cacheDir, "anhaenge")
    private fun left() = folder.listFiles()?.size ?: 0

    @Before
    fun clean() = Attachments.clear(context)

    @Test
    fun previewCopyGoesWhenClosed() {
        val file = Attachments.file(context, pdf, "%PDF-1.4 erfunden".toByteArray())
        assertTrue(file.exists())
        Attachments.release(file)
        assertFalse(file.exists())
        assertEquals(0, left())
    }

    @Test
    fun handedOutCopyGoesWhenLiMailIsBack() {
        val preview = Attachments.file(context, pdf, ByteArray(20))
        Attachments.share(context, pdf, ByteArray(20))
        assertEquals(2, left())
        assertTrue(Attachments.handedBack(context)!! > 0)   // LiMail in front right after the share sheet: a fresh copy stays …
        assertEquals(2, left())
        assertEquals(null, Attachments.handedBack(context, System.currentTimeMillis() + Attachments.GRACE_SECONDS * 1000))
        assertEquals(1, left())            // … later it goes – only the handed-out copy: the open preview still needs its own
        assertTrue(preview.exists())
    }

    @Test
    fun atTheLatestAfterTenMinutes() {
        // A handed-out copy as share() leaves it (FileProvider remembers the first test's folder, so it is laid here by hand).
        File(folder, "weiter-1").apply { mkdirs() }.resolve("rechnung.pdf").writeBytes(ByteArray(20))
        val now = System.currentTimeMillis()
        assertTrue(Attachments.sweep(context, now = now))                                              // young: stays, sweep again later
        assertEquals(1, left())
        assertFalse(Attachments.sweep(context, now = now + Attachments.KEEP_MINUTES * 60_000 + 1000))  // old: gone
        assertEquals(0, left())
    }
}
