package io.github.veritasx1.limail.ui

import io.github.veritasx1.limail.data.Stored
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.i18n.trn

/**
 * Search like Mail on iOS 18 (card d3453ff7; Liquid Glass taken back 09.10.): the field at the top with „Abbrechen“, the keyboard opens, results come
 * while typing (the phone's own full-text index – nothing is asked of the server). Before typing: "Zuletzt gesucht".
 * Started from a mailbox, a scope bar switches between "Alle Postfächer" and that mailbox.
 */
@Composable
fun SearchOverlay(model: AppModel, search: AppModel.Search) {
    val colors = palette()
    val version = model.version.intValue
    val results = remember(search, version) { model.results(search) }
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Box(Modifier.fillMaxSize().background(colors.background).statusBarEdge(colors.background)) {
        LazyColumn(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
            item {
                // iOS 18 Mail: the active search field at the top, „Abbrechen“ next to it ends the search.
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).height(36.dp).clip(RoundedCornerShape(10.dp)).background(colors.fill)
                        .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        GlyphIcon(Glyph.Search, colors.secondary, 17.dp)
                        Spacer(Modifier.width(6.dp))
                        Box(Modifier.weight(1f)) {
                            if (search.text.isEmpty()) BasicText(tr("Suchen"), style = style(17f, 400, colors.secondary))
                            BasicTextField(search.text, { model.search.value = search.copy(text = it) }, singleLine = true,
                                textStyle = style(17f, 400, colors.label), cursorBrush = SolidColor(colors.blue),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { model.rememberSearch(search.text); focusManager.clearFocus() }),
                                modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = tr("Suchbegriff") })
                        }
                        if (search.text.isNotEmpty()) Box(Modifier.size(20.dp).clip(CircleShape).background(colors.tertiary)
                            .clickable(role = Role.Button, onClickLabel = tr("Löschen")) { model.search.value = search.copy(text = "") },
                            contentAlignment = Alignment.Center) {
                            BasicText("×", style = style(15f, 600, colors.background))
                        }
                    }
                    BasicText(tr("Abbrechen"), style = style(17f, 400, colors.blue), modifier = Modifier.padding(start = 4.dp).clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button) { focusManager.clearFocus(); model.endSearch() }.padding(horizontal = 8.dp, vertical = 8.dp)
                        .semantics { contentDescription = tr("Suche beenden") })
                }
                search.here?.let { here ->
                    ScopeBar(listOf(tr("Alle Postfächer"), here.title), if (search.everywhere) 0 else 1) { i ->
                        model.search.value = search.copy(everywhere = i == 0)
                    }
                }
            }
            // Tokens: properties as chips (tap to add/remove) and, once chosen, the person.
            item {
                androidx.compose.foundation.lazy.LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                    search.person?.let { p ->
                        item { Chip(p.name.ifBlank { p.address }, true) { model.search.value = search.copy(person = null) } }
                    }
                    items(listOf(AppModel.Filter.UNREAD, AppModel.Filter.FLAGGED, AppModel.Filter.ATTACHMENTS, AppModel.Filter.TODAY)) { f ->
                        val on = f in search.tokens
                        val label = when (f) { AppModel.Filter.ATTACHMENTS -> tr("Mit Anhang"); AppModel.Filter.TODAY -> tr("Heute"); else -> model.filterLabel(f) }
                        Chip(label, on) { model.search.value = search.copy(tokens = if (on) search.tokens - f else search.tokens + f) }
                    }
                }
            }
            // People whose name or address fits what is typed (Apple: "Personen").
            val people = if (search.text.length >= 2 && search.person == null) model.store.suggestions(search.text, 3) else emptyList()
            if (people.isNotEmpty()) {
                item { Caption(tr("Personen")) }
                items(people) { p ->
                    Row(Modifier.fillMaxWidth().clickable { model.search.value = search.copy(person = p, text = "") }
                        .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(p.name, p.address, 32.dp, model.contactPhotos)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            BasicText(p.name.ifBlank { p.address }, style = style(17f, 400, colors.label))
                            if (p.name.isNotBlank()) BasicText(p.address, style = style(13f, 400, colors.secondary))
                        }
                    }
                }
            }
            when {
                search.text.isBlank() && search.tokens.isEmpty() && search.person == null && model.recentSearches.isNotEmpty() -> {
                    item { Caption(tr("Zuletzt gesucht")) }
                    items(model.recentSearches.toList()) { words ->
                        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { model.search.value = search.copy(text = words) }
                            .padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            GlyphIcon(Glyph.Search, colors.secondary, 16.dp)
                            Spacer(Modifier.width(12.dp))
                            BasicText(words, style = style(17f, 400, colors.label))
                        }
                    }
                }
                (search.text.isNotBlank() || search.tokens.isNotEmpty() || search.person != null) && results.isEmpty() -> item {
                    BasicText(tr("Keine Treffer"), style = style(17f, 600, colors.secondary),
                        modifier = Modifier.fillMaxWidth().padding(top = 80.dp).padding(horizontal = 16.dp))
                }
                results.isNotEmpty() -> {
                    val marks = model.searchWords(search.text)
                    val place: (Stored) -> String? = { if (search.everywhere || search.here == null) model.placeOf(it) else null }
                    val open: (Stored) -> Unit = { mail -> model.rememberSearch(search.text); focusManager.clearFocus(); model.read(mail) }
                    val top = model.topHits(search, results)
                    if (top.isNotEmpty()) {
                        item { Caption(tr("Top-Treffer")) }
                        items(top, key = { "top/${it.account}/${it.mailbox}/${it.header.uid}" }) { mail -> MovingRow {
                            MessageRow(mail, mail.preview, vip = model.isVip(mail), marks = marks, place = place(mail)) { open(mail) }
                        }}
                    }
                    // What stands under „Top-Treffer“ is not listed a second time (Michelle 07.10., f6474aa1 – nothing twice).
                    val rest = if (top.isEmpty()) results else results.filter { it !in top }
                    if (rest.isNotEmpty()) item { Caption(if (top.isNotEmpty()) tr("Weitere Ergebnisse") else trn("{n} Treffer", "{n} Treffer", results.size)) }
                    items(rest, key = { "${it.account}/${it.mailbox}/${it.header.uid}" }) { mail -> MovingRow {
                        MessageRow(mail, mail.preview, vip = model.isVip(mail), marks = marks, place = place(mail)) { open(mail) }
                    }}
                }
            }
            // „Auf dem Server suchen“ (card c26feba4): for mails older than the ones kept here – only on this tap.
            if (search.text.isNotBlank()) item {
                val found = model.serverFound.value?.takeIf { it.first == search.text.trim() }?.second
                Row(Modifier.fillMaxWidth().clickable(enabled = !model.searchingServer.value && found == null, role = Role.Button) { model.searchServer(search) }
                    .padding(horizontal = 16.dp, vertical = 14.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    if (model.searchingServer.value) ActivityIndicator(1f, spinning = true, color = colors.secondary, modifier = Modifier.padding(end = 8.dp))
                    BasicText(when {
                        model.searchingServer.value -> tr("Suche auf dem Server …")
                        found == null -> tr("Auf dem Server suchen")
                        found == 0 -> tr("Keine weiteren auf dem Server")
                        else -> trn("{n} weitere gefunden", "{n} weitere gefunden", found)
                    }, style = style(17f, 400, if (found == null && !model.searchingServer.value) colors.blue else colors.secondary))
                }
            }
            item { Spacer(Modifier.height(endRoom(model, 96.dp))) }
        }
    }
}

/** A token chip: grey, blue when on. */
@Composable
private fun Chip(label: String, on: Boolean, onClick: () -> Unit) {
    val colors = palette()
    Box(Modifier.clip(CircleShape).background(if (on) colors.blue else colors.fill).clickable(role = Role.Button, onClick = onClick)
        .semantics { selected = on }.padding(horizontal = 14.dp, vertical = 7.dp)) {
        BasicText(label, style = style(15f, 500, if (on) androidx.compose.ui.graphics.Color.White else colors.label))
    }
}

@Composable
private fun Caption(text: String) {
    BasicText(text, style = style(15f, 600, palette().secondary), modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp))
}

/** Apple's segmented control: a gray track, the chosen part as a white pill. */
@Composable
fun ScopeBar(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val colors = palette()
    Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().height(32.dp).clip(RoundedCornerShape(9.dp)).background(colors.fill)
        .padding(2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        labels.forEachIndexed { i, label ->
            val on = i == selected
            Box(Modifier.weight(1f).fillMaxSize().clip(RoundedCornerShape(7.dp)).background(if (on) colors.cell else colors.fill.copy(alpha = 0f))
                .clickable(role = Role.Tab) { onSelect(i) }.semantics { this.selected = on }, contentAlignment = Alignment.Center) {
                BasicText(label, style = style(13f, if (on) 600 else 400, colors.label), maxLines = 1)
            }
        }
    }
}
