package io.github.veritasx1.limail.ui

import li.material.liBlattFlaeche
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.veritasx1.limail.data.Condition
import io.github.veritasx1.limail.data.Rule
import io.github.veritasx1.limail.data.RuleAction
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.mail.Category

fun fieldLabel(f: Condition.Field) = when (f) {
    Condition.Field.FROM -> tr("Absender")
    Condition.Field.TO -> tr("An")
    Condition.Field.ANY_RECIPIENT -> tr("Beliebiger Empfänger")
    Condition.Field.SUBJECT -> tr("Betreff")
    Condition.Field.CONTENT -> tr("Inhalt")
    Condition.Field.ATTACHMENT -> tr("Hat Anhang")
    Condition.Field.VIP -> tr("Absender ist VIP")
    Condition.Field.UNREAD -> tr("Ist ungelesen")
    Condition.Field.FLAGGED -> tr("Ist markiert")
    Condition.Field.TODAY -> tr("Von heute")
    Condition.Field.CATEGORY -> tr("Kategorie ist")
}

fun opLabel(o: Condition.Op) = when (o) {
    Condition.Op.CONTAINS -> tr("enthält")
    Condition.Op.NOT_CONTAINS -> tr("enthält nicht")
    Condition.Op.IS -> tr("ist")
    Condition.Op.STARTS -> tr("beginnt mit")
    Condition.Op.ENDS -> tr("endet mit")
}

fun flagName(i: Int) = listOf(tr("Rot"), tr("Orange"), tr("Gelb"), tr("Grün"), tr("Blau"), tr("Lila"), tr("Grau")).getOrElse(i) { tr("Rot") }

fun actionLabel(a: RuleAction.Kind) = when (a) {
    RuleAction.Kind.MOVE -> tr("Bewegen nach")
    RuleAction.Kind.FLAG -> tr("Markieren")
    RuleAction.Kind.READ -> tr("Als gelesen markieren")
    RuleAction.Kind.FORWARD -> tr("Weiterleiten an")
    RuleAction.Kind.TRASH -> tr("In den Papierkorb")
}

/**
 * A rule or an intelligent mailbox (card b5eaee95), Apple-Mac style in iPhone clothes: a name, "Alle Bedingungen" or
 * "Eine Bedingung", the conditions, and for a rule what then happens. [rule] null = a new one.
 */
@Composable
fun RuleEditor(model: AppModel, rule: Rule?, smart: Boolean, onClose: () -> Unit) {
    val colors = palette()
    var name by remember { mutableStateOf(rule?.name.orEmpty()) }
    var all by remember { mutableStateOf(rule?.all ?: true) }
    var on by remember { mutableStateOf(rule?.on ?: true) }
    val conditions = remember { mutableStateListOf<Condition>().apply { addAll(rule?.conditions ?: listOf(Condition(Condition.Field.FROM))) } }
    val actions = remember { mutableStateListOf<RuleAction>().apply { addAll(rule?.actions ?: if (smart) emptyList() else listOf(RuleAction(RuleAction.Kind.FLAG, "0"))) } }
    var picker by remember { mutableStateOf<List<Pair<String, () -> Unit>>?>(null) }
    val usable = conditions.any { !it.field.text || it.value.isNotBlank() }
    val ready = name.isNotBlank() && usable && (smart || actions.isNotEmpty())
    fun save() {
        val r = Rule(rule?.id ?: java.util.UUID.randomUUID().toString(), name.trim(), all, conditions.toList(), actions.toList(), on)
        if (smart) model.saveSmartBox(r) else model.saveRule(r)
        onClose()
    }
    Box(Modifier.liBlattFlaeche().fillMaxSize().background(colors.grouped).statusBarEdge(colors.grouped).clickable(enabled = false) {}) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.statusBars)
            .windowInsetsPadding(WindowInsets.navigationBars).imePadding().padding(bottom = 24.dp)) {
            NavBar(tr("Abbrechen"), onClose, trailing = tr("Sichern"), onTrailing = { if (ready) save() })
            LargeTitle(if (smart) tr("Intelligentes Postfach")
                else (if (rule == null) tr("Neue Regel") else tr("Regel")))
            Section(null) {
                Field(name, tr("Name"), tr("Name")) { name = it }
                if (!smart) {
                    Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(0.5.dp).background(colors.separator))
                    SwitchRow(tr("Regel ist aktiv"), on) { on = it }
                }
            }
            Section(tr("Wenn"), footer = if (smart) tr("Das Postfach zeigt alle passenden E-Mails aus allen Accounts – immer aktuell.")
                else tr("Die Regel wirkt auf neue E-Mails im Eingang, sobald sie ankommen.")) {
                ScopeBar(listOf(tr("Alle Bedingungen"), tr("Eine Bedingung")), if (all) 0 else 1) { all = it == 0 }
                conditions.forEachIndexed { i, c ->
                    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Pill(fieldLabel(c.field)) {
                                picker = Condition.Field.entries.map { f -> fieldLabel(f) to {
                                    conditions[i] = Condition(f, c.op, if (f == Condition.Field.CATEGORY) Category.PROMOTIONS.name else if (f.text) c.value else "")
                                } }
                            }
                            if (c.field.text) {
                                Spacer(Modifier.width(6.dp))
                                Pill(opLabel(c.op)) { picker = Condition.Op.entries.map { o -> opLabel(o) to { conditions[i] = c.copy(op = o) } } }
                            }
                            if (c.field == Condition.Field.CATEGORY) {
                                Spacer(Modifier.width(6.dp))
                                Pill(model.categoryLabel(runCatching { Category.valueOf(c.value) }.getOrDefault(Category.PRIMARY))) {
                                    picker = Category.entries.map { k -> model.categoryLabel(k) to { conditions[i] = c.copy(value = k.name) } }
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            if (conditions.size > 1) RemoveButton(tr("Bedingung entfernen")) { conditions.removeAt(i) }
                        }
                        if (c.field.text) Field(c.value, tr("Text"), tr("Wert der Bedingung {n}", "n" to (i + 1)), Modifier.padding(top = 6.dp)) {
                            conditions[i] = c.copy(value = it)
                        }
                    }
                    Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(0.5.dp).background(colors.separator))
                }
                ListRow(tr("Bedingung hinzufügen"), chevron = false, divider = false) { conditions.add(Condition(Condition.Field.SUBJECT)) }
            }
            if (!smart) Section(tr("Dann")) {
                actions.forEachIndexed { i, a ->
                    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Pill(actionLabel(a.kind)) {
                                picker = RuleAction.Kind.entries.map { k -> actionLabel(k) to {
                                    actions[i] = RuleAction(k, when (k) {
                                        RuleAction.Kind.FLAG -> "0"; RuleAction.Kind.MOVE -> model.ruleTargets().firstOrNull().orEmpty(); else -> ""
                                    })
                                } }
                            }
                            when (a.kind) {
                                RuleAction.Kind.FLAG -> { Spacer(Modifier.width(6.dp)); Pill(flagName(a.value.toIntOrNull() ?: 0)) {
                                    picker = (0..6).map { n -> flagName(n) to { actions[i] = a.copy(value = n.toString()) } } } }
                                RuleAction.Kind.MOVE -> { Spacer(Modifier.width(6.dp)); Pill(a.value.ifBlank { tr("Postfach wählen") }.let { if (a.value.isBlank()) it else model.ruleTargetTitle(it) }) {
                                    picker = model.ruleTargets().map { t -> model.ruleTargetTitle(t) to { actions[i] = a.copy(value = t) } } } }
                                else -> {}
                            }
                            Spacer(Modifier.weight(1f))
                            RemoveButton(tr("Aktion entfernen")) { actions.removeAt(i) }
                        }
                        if (a.kind == RuleAction.Kind.FORWARD) Field(a.value, tr("E-Mail-Adresse"), tr("Weiterleiten an"), Modifier.padding(top = 6.dp)) {
                            actions[i] = a.copy(value = it)
                        }
                    }
                    Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(0.5.dp).background(colors.separator))
                }
                ListRow(tr("Aktion hinzufügen"), chevron = false, divider = false) { actions.add(RuleAction(RuleAction.Kind.READ)) }
            }
            if (rule != null) Section(null, Modifier.padding(top = 24.dp)) {
                BasicText(if (smart) tr("Postfach löschen") else tr("Regel löschen"), style = style(17f, 400, colors.red),
                    modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) {
                        if (smart) model.deleteSmartBox(rule) else model.deleteRule(rule); onClose()
                    }.padding(horizontal = 16.dp, vertical = 14.dp))
            }
        }
        li.material.LiErscheinen(picker) { list -> ActionSheet(list) { picker = null } }
    }
}

/** A tappable grey pill that opens a choice. */
@Composable
private fun Pill(label: String, onClick: () -> Unit) {
    val colors = palette()
    Box(Modifier.clip(RoundedCornerShape(8.dp)).background(colors.fill).clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 10.dp, vertical = 6.dp)) {
        BasicText("$label ▾", style = style(15f, 500, colors.blue))
    }
}

@Composable
private fun RemoveButton(label: String, onClick: () -> Unit) {
    val colors = palette()
    Box(Modifier.size(36.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(22.dp).clip(CircleShape).background(colors.red), contentAlignment = Alignment.Center) {
            BasicText("−", style = style(17f, 700, androidx.compose.ui.graphics.Color.White))
        }
    }
}

@Composable
private fun Field(value: String, hint: String, description: String, modifier: Modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                  onChange: (String) -> Unit) {
    val colors = palette()
    Box(modifier.fillMaxWidth().heightIn(min = 24.dp)) {
        if (value.isEmpty()) BasicText(hint, style = style(17f, 400, colors.tertiary))
        BasicTextField(value, onChange, singleLine = true, textStyle = style(17f, 400, colors.label), cursorBrush = SolidColor(colors.blue),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = description })
    }
}
