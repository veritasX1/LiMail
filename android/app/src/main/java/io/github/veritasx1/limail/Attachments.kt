package io.github.veritasx1.limail

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.mail.Attachment
import java.io.File

/**
 * Opening and sharing attachments (card 901ef362). The mails live encrypted in the database; an attachment leaves
 * that only when the user taps it – as a plain copy in the app's private cache, only as long as it is needed
 * (card 303374c9, Michelle 08.10.: before, copies stayed until the next cold start, sometimes for days):
 * - the preview's copy goes when the preview closes ([release]);
 * - a copy handed to another app (FileProvider, read permission for that one file) goes when LiMail is back in front
 *   ([handedBack]) – the other app has had it then – and at the latest after [KEEP_MINUTES] ([AttachmentSweeper]);
 * - whatever is left, when the app starts again ([clear]).
 */
object Attachments {
    /** At the latest after this long a handed-out copy is wiped, even if LiMail is not opened again. */
    const val KEEP_MINUTES = 10L
    private const val HANDED = "weiter-"
    private const val PREVIEW = "vorschau-"

    private fun folder(context: Context) = File(context.cacheDir, "anhaenge")

    fun clear(context: Context) {
        folder(context).deleteRecursively()
    }

    /** The preview is closed: its copy goes at once. */
    fun release(file: File) {
        file.parentFile?.takeIf { it.name.startsWith(PREVIEW) }?.deleteRecursively() ?: file.delete()
    }

    /** A copy younger than this stays when LiMail is in front again (Richard/Michelle 08.10., twin of reader.GRACE_SECONDS):
     *  right after the share sheet chose an app LiMail can be resumed for a moment before that app has read it. */
    const val GRACE_SECONDS = 30L

    /** LiMail is in front again (onResume – the share sheet is see-through, so a cancelled one brings no onStart): the
     *  copies handed to other apps have been read – they go, the ones younger than [GRACE_SECONDS] not yet. Returns
     *  the milliseconds until the youngest left is old enough to check again, or null when none is left. */
    fun handedBack(context: Context, now: Long = System.currentTimeMillis()): Long? {
        val handed = folder(context).listFiles()?.filter { it.name.startsWith(HANDED) }.orEmpty()
        val (old, young) = handed.partition { now - it.lastModified() >= GRACE_SECONDS * 1000 }
        old.forEach { it.deleteRecursively() }
        return young.maxOfOrNull { it.lastModified() }?.let { (it + GRACE_SECONDS * 1000 - now).coerceAtLeast(1) }
    }

    /** Handed-out copies older than [minutes] (the sweeper); returns whether younger ones are left. */
    fun sweep(context: Context, minutes: Long = KEEP_MINUTES, now: Long = System.currentTimeMillis()): Boolean {
        val handed = folder(context).listFiles()?.filter { it.name.startsWith(HANDED) }.orEmpty()
        val (old, young) = handed.partition { now - it.lastModified() >= minutes * 60_000 }
        old.forEach { it.deleteRecursively() }
        return young.isNotEmpty()
    }

    /** The attachment as a file in our private cache folder – for the preview (card 48c46926). */
    fun file(context: Context, attachment: Attachment, bytes: ByteArray): File {
        val name = attachment.name.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[\\x00-\\x1f:*?\"<>|]"), "_")
            .trim().trimStart('.').ifBlank { "anhang" }
        val dir = File(folder(context), PREVIEW + System.nanoTime()).apply { mkdirs() }
        return File(dir, name).apply { writeBytes(bytes) }
    }

    private fun copy(context: Context, attachment: Attachment, bytes: ByteArray): android.net.Uri {
        // Only the last path segment of the sender's name, no tricks like "../": the file stays in our folder.
        val name = attachment.name.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[\\x00-\\x1f:*?\"<>|]"), "_")
            .trim().trimStart('.').ifBlank { "anhang" }
        val dir = File(folder(context), HANDED + System.nanoTime()).apply { mkdirs() }
        val file = File(dir, name).apply { writeBytes(bytes) }
        AttachmentSweeper.schedule(context)
        return FileProvider.getUriForFile(context, "${context.packageName}.anhaenge", file)
    }

    /** Tap: show it in an app that can (photos, PDF, …). Returns a problem in words, or null. */
    fun open(context: Context, attachment: Attachment, bytes: ByteArray): String? {
        val uri = copy(context, attachment, bytes)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, attachment.type.ifBlank { "application/octet-stream" })
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent); null }.getOrElse { tr("Keine App zum Öffnen von „{name}“ gefunden.", "name" to attachment.name) }
    }

    /** Hold: the share sheet ("In Dateien sichern", messengers …). */
    fun share(context: Context, attachment: Attachment, bytes: ByteArray) {
        val uri = copy(context, attachment, bytes)
        val send = Intent(Intent.ACTION_SEND).setType(attachment.type.ifBlank { "application/octet-stream" })
            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(attachment.name, uri)
        context.startActivity(Intent.createChooser(send, attachment.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** Wipes handed-out attachment copies after [Attachments.KEEP_MINUTES], also when LiMail is not opened again (card 303374c9). */
class AttachmentSweeper(context: Context, params: androidx.work.WorkerParameters) : androidx.work.Worker(context, params) {
    override fun doWork(): Result {
        if (Attachments.sweep(applicationContext)) schedule(applicationContext)   // a younger one is left: once more
        return Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            val request = androidx.work.OneTimeWorkRequestBuilder<AttachmentSweeper>()
                .setInitialDelay(Attachments.KEEP_MINUTES, java.util.concurrent.TimeUnit.MINUTES).build()
            runCatching { androidx.work.WorkManager.getInstance(context).enqueueUniqueWork("anhaenge", androidx.work.ExistingWorkPolicy.REPLACE, request) }
        }
    }
}
