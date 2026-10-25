package io.github.veritasx1.limail.data

import io.github.veritasx1.limail.mail.Category
import org.json.JSONArray
import org.json.JSONObject

/**
 * Regeln und Intelligente Postfächer (card b5eaee95) – a Profi-Funktion, like Apple Mail on the Mac: conditions over
 * a mail (Absender, Betreff, …), "alle" or "eine" of them; a rule then acts on new mails as they arrive, an intelligent
 * mailbox shows every mail that fits, live. All on the device.
 */
data class Condition(val field: Field, val op: Op = Op.CONTAINS, val value: String = "") {
    enum class Field(val text: Boolean) {
        FROM(true), TO(true), ANY_RECIPIENT(true), SUBJECT(true), CONTENT(true),
        ATTACHMENT(false), VIP(false), UNREAD(false), FLAGGED(false), TODAY(false),
        CATEGORY(false),  // value = Category name
    }
    enum class Op { CONTAINS, NOT_CONTAINS, IS, STARTS, ENDS }
}

data class RuleAction(val kind: Kind, val value: String = "") {
    /** MOVE: value = mailbox name; FLAG: value = colour 0–6; FORWARD: value = address. */
    enum class Kind { MOVE, FLAG, READ, FORWARD, TRASH }
}

data class Rule(val id: String, val name: String, val all: Boolean, val conditions: List<Condition>,
                val actions: List<RuleAction> = emptyList(), val on: Boolean = true)

object Rules {
    /** What a condition may look at besides the mail itself. */
    class Context(val vips: Set<String>, val categoryOf: (Stored) -> Category, val now: Long = System.currentTimeMillis()) {
        val startOfToday: Long = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
            .atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

    /** The category a mail shows under: the user's choice for the sender, VIPs Primär, else the rules of [Category]. */
    fun category(mail: Stored, senders: Map<String, Category>, vips: Set<String>): Category {
        val address = mail.header.fromAddress.lowercase()
        return senders[address] ?: if (address in vips) Category.PRIMARY else mail.header.category
    }

    /** Settings keys. */
    const val RULES = "regeln"
    const val SMART_BOXES = "intelligente_postfaecher"

    fun matches(rule: Rule, mail: Stored, ctx: Context): Boolean = matches(rule.all, rule.conditions, mail, ctx)

    fun matches(all: Boolean, conditions: List<Condition>, mail: Stored, ctx: Context): Boolean {
        val usable = conditions.filter { !it.field.text || it.value.isNotBlank() }
        if (usable.isEmpty()) return false
        return if (all) usable.all { holds(it, mail, ctx) } else usable.any { holds(it, mail, ctx) }
    }

    private fun holds(c: Condition, mail: Stored, ctx: Context): Boolean {
        val h = mail.header
        fun text(vararg candidates: String): Boolean {
            val v = c.value.trim().lowercase()
            val hits = candidates.map { it.lowercase() }.any { s ->
                when (c.op) {
                    Condition.Op.CONTAINS, Condition.Op.NOT_CONTAINS -> v in s
                    Condition.Op.IS -> s.trim() == v
                    Condition.Op.STARTS -> s.trim().startsWith(v)
                    Condition.Op.ENDS -> s.trim().endsWith(v)
                }
            }
            return if (c.op == Condition.Op.NOT_CONTAINS) !hits else hits
        }
        return when (c.field) {
            Condition.Field.FROM -> text(h.from, h.fromAddress)
            Condition.Field.TO -> text(*h.to.toTypedArray().ifEmpty { arrayOf("") })
            Condition.Field.ANY_RECIPIENT -> text(*(h.to + h.cc).toTypedArray().ifEmpty { arrayOf("") })
            Condition.Field.SUBJECT -> text(h.subject)
            Condition.Field.CONTENT -> text(mail.preview)
            Condition.Field.ATTACHMENT -> h.attachments
            Condition.Field.VIP -> h.fromAddress.lowercase() in ctx.vips
            Condition.Field.UNREAD -> !h.seen
            Condition.Field.FLAGGED -> h.flagged
            Condition.Field.TODAY -> h.date >= ctx.startOfToday
            Condition.Field.CATEGORY -> ctx.categoryOf(mail).name == c.value
        }
    }

    // ---------- kept as JSON in the encrypted settings ----------

    private fun conditionsJson(list: List<Condition>) = JSONArray(list.map { JSONObject().put("feld", it.field.name).put("art", it.op.name).put("wert", it.value) })

    private fun conditions(a: JSONArray?) = (0 until (a?.length() ?: 0)).mapNotNull { i ->
        val o = a!!.getJSONObject(i)
        runCatching { Condition(Condition.Field.valueOf(o.getString("feld")), Condition.Op.valueOf(o.optString("art", "CONTAINS")), o.optString("wert")) }.getOrNull()
    }

    fun encode(rules: List<Rule>): String = JSONArray(rules.map { r ->
        JSONObject().put("id", r.id).put("name", r.name).put("alle", r.all).put("an", r.on).put("bedingungen", conditionsJson(r.conditions))
            .put("aktionen", JSONArray(r.actions.map { JSONObject().put("art", it.kind.name).put("wert", it.value) }))
    }).toString()

    fun decode(json: String?): List<Rule> = runCatching {
        val a = JSONArray(json ?: return emptyList())
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val acts = o.optJSONArray("aktionen")
            Rule(o.getString("id"), o.optString("name"), o.optBoolean("alle", true), conditions(o.optJSONArray("bedingungen")),
                (0 until (acts?.length() ?: 0)).mapNotNull { j ->
                    val x = acts!!.getJSONObject(j)
                    runCatching { RuleAction(RuleAction.Kind.valueOf(x.getString("art")), x.optString("wert")) }.getOrNull()
                }, o.optBoolean("an", true))
        }
    }.getOrDefault(emptyList())
}
