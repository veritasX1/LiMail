package io.github.veritasx1.limail.ui

import li.material.liAbdunkeln
import li.material.liBlattFlaeche
import li.material.liDialogFlaeche
import androidx.compose.foundation.background
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.veritasx1.limail.data.Stored
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.i18n.trn
import io.github.veritasx1.limail.mail.Category

/** Each category's colour, as on Apple: Primär blue, Transaktionen green, Updates purple, Werbeaktionen pink. */
@Composable
fun categoryColor(c: Category): Color {
    val colors = palette()
    return when (c) {
        Category.PRIMARY -> colors.blue
        Category.TRANSACTIONS -> colors.flags[3]
        Category.UPDATES -> colors.flags[5]
        Category.PROMOTIONS -> Color(0xFFFF2D55)
    }
}

/**
 * The category bar under the large title (card 961b209e): Primär · Transaktionen · Updates · Werbeaktionen · Alle E-Mails.
 * The chosen one in its colour; a small number tells how many unread mails wait in the others.
 */
fun categoryGlyph(c: Category?): Glyph = when (c) {
    Category.PRIMARY -> Glyph.Person
    Category.TRANSACTIONS -> Glyph.Cart
    Category.UPDATES -> Glyph.Megaphone
    Category.PROMOTIONS -> Glyph.Tag
    null -> Glyph.Inboxes
}

/**
 * Like iOS Mail (card 152271eb): one row that always fits – the chosen category a capsule with symbol and word, the others
 * round buttons with their symbol (a dot for unread). Nothing is cut off; TalkBack hears name, „ausgewählt“ and unread.
 */
@Composable
fun CategoryBar(model: AppModel, unread: Map<Category, Int>) {
    val colors = palette()
    val chosen = model.category.value
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        (Category.entries.toList<Category?>() + null).forEach { c ->
            val on = c == chosen
            val tint = c?.let { categoryColor(it) } ?: colors.label
            val name = c?.let { model.categoryLabel(it) } ?: tr("Alle E-Mails")
            val n = c?.let { unread[it] } ?: 0
            Row(Modifier.then(if (on) Modifier.weight(1f) else Modifier).height(40.dp).clip(CircleShape)
                .background(if (on) tint else colors.fill)
                .selectable(selected = on, role = Role.Tab) { model.category.value = c }
                .semantics(mergeDescendants = true) { contentDescription = if (n > 0) trn("{name}, {n} ungelesen", "{name}, {n} ungelesen", n, "name" to name) else name }
                .padding(horizontal = if (on) 14.dp else 10.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Box {
                    GlyphIcon(categoryGlyph(c), if (on) (if (c == null) colors.background else Color.White) else tint, 20.dp)
                    if (!on && n > 0) Box(Modifier.align(Alignment.TopEnd).size(7.dp).clip(CircleShape).background(colors.blue))
                }
                if (on) BasicText(name, style = style(15f, 600, if (c == null) colors.background else Color.White), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp))
            }
        }
    }
}

/** Shown once (Olaf 05.10.): "Posteingang ordnen?" with what each category would hold – Einschalten / Nicht jetzt. */
@Composable
fun CategorySuggestion(model: AppModel, mails: List<Stored>, onClose: () -> Unit) = Elevated {
    val colors = palette()
    val senders = model.store.senderCategories(); val vips = model.store.vips().keys
    val counts = mails.groupingBy { model.categoryOf(it, senders, vips) }.eachCount()
    Box(Modifier.fillMaxSize().liAbdunkeln(Color(0x99000000)).clickable(enabled = false) {}.windowInsetsPadding(WindowInsets.navigationBars)) {
        Column(Modifier.liBlattFlaeche().align(Alignment.BottomCenter).fillMaxWidth().clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
            .background(colors.cell).padding(20.dp)) {
            BasicText(tr("Posteingang ordnen?"), style = style(22f, 700, colors.label).copy(textAlign = TextAlign.Center), modifier = Modifier.fillMaxWidth())
            BasicText(tr("LiMail sortiert neue E-Mails in vier Kategorien – nach festen Regeln, direkt auf dem Gerät. Nichts verlässt dein Telefon."),
                style = style(15f, 400, colors.secondary).copy(textAlign = TextAlign.Center), modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 14.dp))
            val hints = mapOf(
                Category.PRIMARY to tr("Menschen, die du kennst, und alles Wichtige"),
                Category.TRANSACTIONS to tr("Bestellungen, Rechnungen, Lieferungen"),
                Category.UPDATES to tr("Neuigkeiten, Newsletter, Benachrichtigungen"),
                Category.PROMOTIONS to tr("Angebote und Rabatte"),
            )
            Category.entries.forEach { c ->
                Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(12.dp).clip(CircleShape).background(categoryColor(c)))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        BasicText(model.categoryLabel(c), style = style(17f, 600, colors.label))
                        BasicText(hints.getValue(c), style = style(13f, 400, colors.secondary))
                    }
                    BasicText(trn("{n} E-Mail", "{n} E-Mails", counts[c] ?: 0), style = style(15f, 400, colors.secondary))
                }
            }
            Spacer(Modifier.height(16.dp))
            BasicText(tr("Einschalten"), style = style(17f, 600, Color.White).copy(textAlign = TextAlign.Center),
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.blue)
                    .clickable(role = Role.Button) { model.categoriesOn = true; model.category.value = Category.PRIMARY; onClose() }.padding(vertical = 14.dp))
            BasicText(tr("Nicht jetzt"), style = style(17f, 400, colors.blue).copy(textAlign = TextAlign.Center),
                modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { model.categoriesOn = false; onClose() }.padding(vertical = 14.dp))
            BasicText(tr("Später jederzeit über „⋯“ oben rechts."), style = style(13f, 400, colors.secondary).copy(textAlign = TextAlign.Center),
                modifier = Modifier.fillMaxWidth())
        }
    }
}
