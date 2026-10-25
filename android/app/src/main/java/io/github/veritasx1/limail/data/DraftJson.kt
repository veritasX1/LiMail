package io.github.veritasx1.limail.data

import io.github.veritasx1.limail.mail.Draft
import io.github.veritasx1.limail.mail.Header
import org.json.JSONArray
import org.json.JSONObject

/**
 * The mail being written, kept in the encrypted database on every change (card 2896be5c): if the app is closed or
 * killed mid-sentence, the compose sheet comes back exactly as it was – nothing typed is lost.
 */
object DraftJson {
    private fun ref(mail: Stored?): JSONObject? = mail?.let {
        JSONObject().put("konto", it.account).put("postfach", it.mailbox).put("uid", it.header.uid).put("messageId", it.header.messageId)
    }

    // Only where the mail lives matters later (flag it answered, replace the saved copy) – not its contents.
    private fun unref(o: JSONObject?): Stored? = o?.let {
        Stored(it.getLong("konto"), it.getString("postfach"), Header(it.getLong("uid"), it.optString("messageId").ifEmpty { null },
            "", "", emptyList(), "", 0L, seen = true, flagged = false, answered = false, size = 0))
    }

    fun encode(d: Draft): String = JSONObject()
        .put("konto", d.account).put("an", d.to).put("kopie", d.cc).put("blind", d.bcc).put("betreff", d.subject).put("text", d.text)
        .put("inReplyTo", d.inReplyTo).put("references", JSONArray(d.references))
        .put("answers", ref(d.answers)).put("saved", ref(d.saved))
        .put("html", d.html).put("signieren", d.sign).put("verschluesseln", d.encrypt)
        .put("roh", d.raw).put("ohneKopie", d.noCopy).put("nurKopie", d.copyOnly).put("forwards", ref(d.forwards))
        .put("files", JSONArray(d.files.map { JSONObject().put("id", it.id).put("name", it.name).put("type", it.type).put("size", it.size) }))
        .toString()

    fun decode(text: String): Draft? = runCatching {
        val o = JSONObject(text)
        Draft(o.getLong("konto"), o.optString("an"), o.optString("kopie"), o.optString("blind"), o.optString("betreff"), o.optString("text"),
            o.optString("inReplyTo").ifEmpty { null }, o.optJSONArray("references")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty(),
            unref(o.optJSONObject("answers")), unref(o.optJSONObject("saved")),
            o.optJSONArray("files")?.let { a -> List(a.length()) { a.getJSONObject(it).let { f ->
                Draft.Attached(f.getString("id"), f.getString("name"), f.getString("type"), f.getInt("size")) } } }.orEmpty(),
            o.optString("html").ifEmpty { null }, o.optBoolean("signieren"), o.optBoolean("verschluesseln"),
            o.optString("roh"), o.optBoolean("ohneKopie"), o.optBoolean("nurKopie"), unref(o.optJSONObject("forwards")))
    }.getOrNull()
}
