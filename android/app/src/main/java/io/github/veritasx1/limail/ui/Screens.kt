package io.github.veritasx1.limail.ui

import androidx.compose.foundation.layout.heightIn
import li.material.liMenueFlaeche
import li.material.liTippStelle
import li.material.spec
import androidx.compose.foundation.layout.requiredSize
import li.material.liAbdunkeln
import li.material.liBlattFlaeche
import li.material.liDialogFlaeche
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.foundation.border
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.veritasx1.limail.data.Stored
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.i18n.trn
import io.github.veritasx1.limail.mail.Body
import io.github.veritasx1.limail.mail.Category
import io.github.veritasx1.limail.mail.Mailbox

/** Settings and the search are pages of the stack on screen, though the model keeps them apart from [AppModel.stack]. */
private data object SettingsPage
private class SearchPage(val search: AppModel.Search)

/** A page's key on the stack: its place and what it shows (the search keeps one key while its text changes). */
private fun pageKey(pages: List<Any>, page: Any): String {
    val at = pages.indexOfFirst { it === page }
    return when (page) {
        is SearchPage -> "$at:suche"
        is Screen.Reading -> "$at:mail:${page.mail.account}:${page.mail.mailbox}:${page.mail.header.uid}"
        else -> "$at:${page::class.simpleName}:${page.hashCode()}"
    }
}

/** The whole app: the navigation stack, and the Add Account sheet over it while there is no account. */
@Composable
fun LiMailUi(model: AppModel) {
    val colors = palette()
    @Suppress("UNUSED_VARIABLE") val version = model.version.intValue
    // Where the finger last went down: a menu opened by that tap grows out of it (card f97a1bd3).
    val tap = remember { li.material.LiTippStelle() }
    androidx.compose.runtime.CompositionLocalProvider(li.material.LocalLiTippStelle provides tap) {
    Box(Modifier.fillMaxSize().background(colors.background).liTippStelle(tap)) {
        // The search replaces the list while open (nothing underneath to tap by mistake); a mail opened from it
        // shows on top, and back from the mail returns to the results.
        // Every change of page moves like iOS 27 (card f97a1bd3): LiMaterial's page stack – push, back, the back swipe.
        val search = model.search.value
        val pages = buildList<Any> {
            val reading = model.screen as? Screen.Reading
            addAll(if (reading != null) model.stack.dropLast(1) else model.stack)
            if (model.settingsOpen.value) add(SettingsPage) else if (search != null) add(SearchPage(search))
            if (reading != null) add(reading)
        }
        li.material.LiSeitenstapel(
            seiten = pages,
            schluessel = { page -> pageKey(pages, page) },
            zurueck = {
                when (pages.last()) {
                    SettingsPage -> model.settingsOpen.value = false
                    is SearchPage -> model.endSearch()
                    else -> model.back()
                }
            },
            zurueckErlaubt = model.draft.value == null,
            flaeche = colors.background,
            // iOS: the search takes over the list in place, it does not push
            ueberblenden = { it is SearchPage },
        ) { page ->
            when (page) {
                SettingsPage -> SettingsScreen(model)
                is SearchPage -> SearchOverlay(model, page.search)
                Screen.Mailboxes -> MailboxesScreen(model)
                is Screen.Messages -> MessagesScreen(model, page)
                Screen.Outbox -> OutboxScreen(model)
                is Screen.Thread -> ThreadScreen(model, page)
                Screen.Workshop -> WorkshopScreen(model)
                is Screen.NewsletterEdit -> NewsletterEditScreen(model, page.id)
                is Screen.GroupEdit -> GroupEditScreen(model, page.id)
                is Screen.Reading -> ReadingScreen(model, page.mail)
            }
        }
        li.material.LiErscheinen(model.confirmTrash.value) { mail ->
            ActionSheet(listOf(tr("In den Papierkorb") to { model.trash(mail) }), destructive = setOf(tr("In den Papierkorb"))) { model.confirmTrash.value = null }
        }
        li.material.LiErscheinen(model.draftsOpen.value) { DraftsSheet(model) }   // card 4d25a26e
        // The capsules at the bottom rise and go down too (card f97a1bd3).
        li.material.LiErscheinen(model.pendingSend.value != null) { UndoSendBar(model, Modifier.align(Alignment.BottomCenter).liBlattFlaeche()) }
        li.material.LiErscheinen(model.pendingSend.value == null && (model.undoMoves.value.isNotEmpty() || model.undoProblem.value != null)) {
            UndoMoveBar(model, Modifier.align(Alignment.BottomCenter).liBlattFlaeche())   // card 2b1e434b
        }
        li.material.LiErscheinen(model.draft.value?.takeIf { model.draftMinimized.value }) {
            MinimizedDraft(model, it, Modifier.align(Alignment.BottomCenter).liBlattFlaeche(),
                above = model.pendingSend.value != null || model.undoMoves.value.isNotEmpty() || model.undoProblem.value != null)
        }
        // Verfassen rises from the bottom and goes back down – also when it is minimised (card f97a1bd3).
        li.material.LiErscheinen(model.draft.value?.takeIf { !model.draftMinimized.value }) { ComposeSheet(model, it) }
        li.material.LiErscheinen(model.setupOpen.value) {
            // Rundgang (card 10a5a8ba): four short pages on the very first start, then Add Account.
            if (model.store.setting("rundgang_gesehen") != "1" && model.accounts().isEmpty()) TourScreen {
                model.store.setSetting("rundgang_gesehen", "1"); model.version.intValue++
            } else SetupSheet(model)
        }
        // „Rundgang erneut zeigen“ (Olaf 07.10.): the same tour on top, any time – Fertig closes it, nothing else changes.
        li.material.LiErscheinen(model.tourAgain.value) { TourScreen { model.tourAgain.value = false } }
    }
    }
}

private fun roleGlyph(role: Mailbox.Role) = when (role) {
    Mailbox.Role.INBOX -> Glyph.Inbox
    Mailbox.Role.DRAFTS -> Glyph.Drafts
    Mailbox.Role.SENT -> Glyph.Sent
    Mailbox.Role.JUNK -> Glyph.Junk
    Mailbox.Role.TRASH -> Glyph.Trash
    Mailbox.Role.ARCHIVE -> Glyph.Archive
    Mailbox.Role.OTHER -> Glyph.Folder
}

/** Apple's names for the special mailboxes (the server's own names may be anything). */
fun mailboxTitle(box: Mailbox): String = when (box.role) {
    Mailbox.Role.INBOX -> tr("Eingang")
    Mailbox.Role.DRAFTS -> tr("Entwürfe")
    Mailbox.Role.SENT -> tr("Gesendet")
    Mailbox.Role.JUNK -> tr("Spam")
    Mailbox.Role.TRASH -> tr("Papierkorb")
    Mailbox.Role.ARCHIVE -> tr("Archiv")
    Mailbox.Role.OTHER -> box.name.substringAfterLast('/').substringAfterLast('.')
}

private val ROLE_ORDER = listOf(Mailbox.Role.INBOX, Mailbox.Role.DRAFTS, Mailbox.Role.SENT, Mailbox.Role.JUNK, Mailbox.Role.TRASH, Mailbox.Role.ARCHIVE, Mailbox.Role.OTHER)

@Composable
fun MailboxesScreen(model: AppModel) {
    val colors = palette()
    @Suppress("UNUSED_VARIABLE") val version = model.version.intValue
    val accounts = model.accounts().filter { it.enabled }   // switched off: gone from Postfächer entirely, like iOS
    var editing by remember { mutableStateOf(false) }
    var newBox by remember { mutableStateOf<Long?>(null) }
    // "Postfach bearbeiten" (card 7592e633): the account and the mailbox tapped in Bearbeiten.
    var editBox by remember { mutableStateOf<Pair<Long, Mailbox>?>(null) }
    // Intelligente Postfächer (card b5eaee95): first = the one edited (null = new), shown while second is true.
    var smartEdit by remember { mutableStateOf<Pair<io.github.veritasx1.limail.data.Rule?, Boolean>?>(null) }
    val smartBoxes = model.smartBoxes()
    Box(Modifier.fillMaxSize().background(colors.grouped).statusBarEdge(colors.grouped)) {
        PullToRefresh(model.syncing.value, model::refresh) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.statusBars).padding(bottom = endRoom(model, 96.dp))) {
                NavBar(null, {}, trailing = if (editing) tr("Fertig") else tr("Bearbeiten")) { editing = !editing }
                LargeTitle(tr("Postfächer"))
                // Bearbeiten/Fertig (card f97a1bd3, Michelle 0.1w: harter Schnitt): das Suchfeld klappt weich, die Listen blenden über
                androidx.compose.animation.AnimatedVisibility(!editing,
                    enter = androidx.compose.animation.expandVertically(li.material.LiBewegung.GLATT.spec()) + androidx.compose.animation.fadeIn(li.material.LiBewegung.GLATT.spec()),
                    exit = androidx.compose.animation.shrinkVertically(li.material.LiBewegung.GLATT.spec()) + androidx.compose.animation.fadeOut(li.material.LiBewegung.GLATT.spec())) {
                    SearchField(onClick = model::startSearch)
                }
                val inboxes = model.inboxes()
                androidx.compose.animation.Crossfade(editing, animationSpec = li.material.LiBewegung.GLATT.spec(), label = "bearbeiten") { editing -> Column {
                if (editing) {
                    FavoritesEditor(model)
                    Section(tr("Intelligente Postfächer"), footer = tr("Eigene Postfächer aus Bedingungen – z. B. alle E-Mails vom Verein mit Anhang."), large = true) {
                        smartBoxes.forEach { box -> ListRow(box.name, Glyph.Filter) { smartEdit = box to true } }
                        ListRow(tr("Neues intelligentes Postfach"), Glyph.Filter, chevron = false, divider = false) { smartEdit = null to true }
                    }
                    for (account in accounts) Section(account.label, large = true) {
                        // Like the iPhone: the account's own mailboxes can be tapped to rename or delete them; the standard ones cannot.
                        model.store.mailboxes(account.id).filter { it.role == Mailbox.Role.OTHER }.sortedBy { it.name.lowercase() }.forEach { box ->
                            ListRow(mailboxTitle(box), Glyph.Folder) { editBox = account.id to box }
                        }
                        ListRow(tr("Neues Postfach"), Glyph.Folder, chevron = false, divider = false) { newBox = account.id }
                    }
                } else {
                    Section(null) {
                        val waiting = model.outbox()
                        val later = waiting.isNotEmpty() && waiting.all { it.sendAt > System.currentTimeMillis() }
                        if (waiting.isNotEmpty()) ListRow(if (later) tr("Später senden") else tr("Postausgang"), Glyph.Sent, glyphColor = colors.orange,
                            value = waiting.size.toString()) {
                            model.open(Screen.Outbox)
                        }
                        for ((f, on) in model.favorites()) {
                            if (!on) continue
                            when (f) {
                                AppModel.Favorite.ALL_INBOXES -> if (accounts.size > 1) {
                                    val unread = inboxes.sumOf { (account, name) -> model.store.unread(account, name) }
                                    ListRow(tr("Alle Eingänge"), Glyph.Inboxes, value = unread.takeIf { it > 0 }?.toString()) { model.openFavorite(f) }
                                }
                                AppModel.Favorite.VIP -> {   // shown even without VIPs, like Apple (the list then says how to add one)
                                    val vipUnread = model.store.vipMails(inboxes).count { !it.header.seen }
                                    ListRow(tr("VIP"), Glyph.Star, glyphColor = colors.yellow, value = vipUnread.takeIf { it > 0 }?.toString()) { model.openFavorite(f) }
                                }
                                else -> ListRow(model.favoriteTitle(f), favoriteGlyph(f), glyphColor = if (f == AppModel.Favorite.FLAGGED) colors.orange else null) {
                                    model.openFavorite(f)
                                }
                            }
                        }
                        smartBoxes.forEach { box ->
                            ListRow(box.name, Glyph.Filter) { model.openSmartBox(box) }
                        }
                        accounts.forEachIndexed { i, account ->
                            val inbox = inboxes.firstOrNull { it.first == account.id } ?: return@forEachIndexed
                            val n = model.store.unread(account.id, inbox.second)
                            ListRow(if (accounts.size > 1) account.label else tr("Eingang"), Glyph.Inbox, value = n.takeIf { it > 0 }?.toString(),
                                divider = i < accounts.lastIndex) {
                                model.open(Screen.Messages(if (accounts.size > 1) account.label else tr("Eingang"), listOf(inbox)))
                            }
                        }
                    }
                    for (account in accounts) {
                        // One account: its inbox is already at the top (as on the iPhone), the section starts with Drafts.
                        val boxes = model.store.mailboxes(account.id).filter { accounts.size > 1 || it.role != Mailbox.Role.INBOX }
                            .sortedWith(compareBy({ ROLE_ORDER.indexOf(it.role) }, { it.name.lowercase() }))
                        if (boxes.isEmpty()) continue
                        Section(account.label, large = true) {
                            boxes.forEachIndexed { i, box ->
                                val n = if (box.role == Mailbox.Role.INBOX || box.role == Mailbox.Role.OTHER) model.store.unread(account.id, box.name) else 0
                                ListRow(mailboxTitle(box), roleGlyph(box.role), value = n.takeIf { it > 0 }?.toString(), divider = i < boxes.lastIndex) {
                                    model.open(Screen.Messages(mailboxTitle(box), listOf(account.id to box.name)))
                                }
                            }
                        }
                    }
                    Section(null, Modifier.padding(top = 24.dp)) {
                        ListRow(tr("Newsletter-Werkstatt"), Glyph.Envelope, glyphColor = colors.purple) { model.open(Screen.Workshop) }
                        ListRow(tr("Einstellungen"), Glyph.Gear, glyphColor = colors.gray, divider = false) { model.settingsOpen.value = true }
                    }
                }
                } }
            }
        }
        li.material.LiErscheinen(newBox, li.material.LiAuftrittArt.DIALOG) { account -> MailboxSheet(tr("Neues Postfach"), onSave = { model.createMailbox(account, it); newBox = null }) { newBox = null } }
        li.material.LiErscheinen(editBox, li.material.LiAuftrittArt.DIALOG) { (account, box) ->
            MailboxSheet(tr("Postfach bearbeiten"), initial = mailboxTitle(box),
                onSave = { model.renameMailbox(account, box.name, it); editBox = null },
                onDelete = { model.deleteMailbox(account, box.name); editBox = null }) { editBox = null }
        }
        Toolbar(Modifier.align(Alignment.BottomCenter)) {
            Spacer(Modifier.size(44.dp))
            StatusLine(model, Modifier.weight(1f))
            ToolbarButton(Glyph.Compose, tr("Neue E-Mail"), onClick = model::compose,
                onLongClick = { model.draftsOpen.value = true }, longLabel = tr("Entwürfe"))
        }
        smartEdit?.let { (box, _) -> RuleEditor(model, box, smart = true) { smartEdit = null } }
    }
}

/** "Gerade aktualisiert" or the problem, in the middle of the tool bar (iOS 18 Mail). */
@Composable
private fun StatusLine(model: AppModel, modifier: Modifier = Modifier) {
    val colors = palette()
    val text = when {
        model.syncing.value -> tr("Suche nach E-Mails …")
        model.problem.value != null -> model.problem.value!!
        model.notice.value != null -> model.notice.value!!
        model.outbox().isNotEmpty() -> trn("{n} E-Mail im Postausgang", "{n} E-Mails im Postausgang", model.outbox().size)
        else -> Dates.updated(model.lastSync.value)
    }
    val error = model.problem.value != null && model.problem.value !in setOf(io.github.veritasx1.limail.OFFLINE, io.github.veritasx1.limail.SERVER_SILENT) &&
        !model.syncing.value
    BasicText(text, style = style(12f, 400, if (error) colors.red else colors.secondary)
        .copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = modifier.padding(horizontal = 8.dp))
}

/** From this many mails the message list is worked out off the main thread (card 45ec0bca). */
private const val BIG_LIST = 2_000

/** What the message list shows, worked out together (off the main thread for big lists, card 45ec0bca). */
private class ListData(val all: List<Stored>, val mails: List<Pair<Stored, Int>>, val unread: Map<Category, Int>,
                       val followUps: List<Stored>, val important: List<Stored>,
                       /** [AppModel.olderLoaded] it was worked out for – the newer one wins. */
                       val older: Int,
                       /** Everything else it was worked out for (version, filter, category …): older mails may only be added to the same. */
                       val basis: List<Any?>)

@Composable
fun MessagesScreen(model: AppModel, screen: Screen.Messages) {
    val colors = palette()
    val version = model.version.intValue
    // Posteingang mit Kategorien (card 961b209e): only in inbox lists, only when switched on.
    val inbox = remember(screen, version) { model.isInboxList(screen) }
    val categories = inbox && model.categoriesOn == true
    val category = if (categories) model.category.value else null
    val grouped = categories && category != null && category != Category.PRIMARY && model.groupBySender
    var suggest by remember(screen) { mutableStateOf(false) }
    var viewMenu by remember { mutableStateOf(false) }
    var sortSheet by remember { mutableStateOf(false) }
    var followUpMenu by remember { mutableStateOf<Stored?>(null) }
    var categoryFor by remember { mutableStateOf<Stored?>(null) }
    var filterSheet by remember { mutableStateOf(false) }
    var openRow by remember { mutableStateOf<Any?>(null) }
    var more by remember { mutableStateOf<Stored?>(null) }
    var moving by remember { mutableStateOf<Stored?>(null) }
    var peek by remember { mutableStateOf<Stored?>(null) }
    var selecting by remember(screen) { mutableStateOf(false) }
    val selected = remember(screen) { androidx.compose.runtime.mutableStateListOf<String>() }
    var markMenu by remember { mutableStateOf(false) }
    var movingMany by remember { mutableStateOf<List<Stored>?>(null) }
    var askEmpty by remember { mutableStateOf<Pair<Long, String>?>(null) }
    // „Alle löschen“ (card f9219d89, iPhone 27 per Michelle): in one account's trash or junk, „Alle auswählen“ and then
    // Löschen ask in a dialog and erase the whole mailbox – not a button without a selection.
    val emptiable = screen.boxes.singleOrNull()?.takeIf { (a, name) ->
        model.store.mailboxes(a).firstOrNull { it.name == name }?.role.let { it == Mailbox.Role.TRASH || it == Mailbox.Role.JUNK } }
    fun keyOf(m: Stored) = "${m.account}/${m.mailbox}/${m.header.uid}"
    // Nachfassen und Wichtig (card 5907269d): at the top of the inbox – in Primär or the plain list, not while filtering.
    val showTop = inbox && !model.filterOn.value && !selecting && (category == null || category == Category.PRIMARY)
    val filterOn = model.filterOn.value
    val filters = model.filters.value
    val older = model.olderLoaded.intValue
    val basis = listOf(screen, version, filterOn, filters, category, grouped, showTop)
    fun fetch(): List<Stored> = when {
        screen.remind -> model.remindedMails()
        screen.smart != null -> model.smartMails(screen.smart)
        screen.vip -> model.store.vipMails(screen.boxes)
        screen.smartBox != null -> model.smartBoxMails(screen.smartBox)
        screen.sender != null -> model.store.list(screen.boxes, limit = 5000).filter { it.header.fromAddress.lowercase() == screen.sender }
        else -> model.listMails(screen)
    }
    fun derive(all: List<Stored>, older: Int): ListData {
        val shown = model.filtered(if (categories) model.inCategory(all, category) else all)
        val mails = if (grouped) model.bySender(shown) else model.sortedRows(model.conversations(shown))
        val unread = if (!categories) emptyMap() else {
            val senders = model.store.senderCategories(); val vipSet = model.store.vips().keys
            all.filter { !it.header.seen }.groupingBy { model.categoryOf(it, senders, vipSet) }.eachCount()
        }
        val followUps = if (showTop) model.followUps(screen.boxes) else emptyList()
        // Over every mail, not only each conversation's newest – an answer must not hide the wichtig mail (like model.py).
        val important = model.importantKept(screen, shown, showTop)
            .distinctBy { m -> m.header.thread?.let { "${m.account}/$it" } ?: "${m.account}/${m.mailbox}/${m.header.uid}" }
        return ListData(all, mails, unread, followUps, important, older, basis)
    }
    fun load(older: Int) = derive(fetch(), older)
    // Older mails came in (Michelle's second measurement 08.10.: still 34–50 % stuttering frames): only those below the list's
    // oldest UID are read and put in by date – re-reading up to 20 000 rows after every 200 kept the database and the
    // garbage collector busy all through the first pass. Anything else changed meanwhile: the whole list, as before.
    fun grow(base: ListData, older: Int): ListData {
        val box = screen.boxes.singleOrNull()
        val floor = base.all.filter { it.header.uid > 0 }.minOfOrNull { it.header.uid }
        val plain = !screen.remind && screen.smart == null && !screen.vip && screen.smartBox == null && screen.sender == null
        if (box == null || floor == null || !plain || base.basis != basis) return load(older)
        val now = System.currentTimeMillis()
        fun shownAt(m: Stored) = if (m.remindAt in 1..now) m.remindAt else m.header.date   // like MailStore.list
        // Card ba83cec1: only up to the list's limit – the next page of those here, or the server's older ones.
        val want = model.listLimit(screen)
        val room = (want - base.all.size).coerceAtLeast(0)
        val below = if (room == 0) emptyList() else model.store.listBelow(box.first, box.second, floor, room)
        model.noteListFull(screen, room > 0 && below.size >= room)
        val all = (base.all + below)
            .sortedWith(compareByDescending<Stored> { shownAt(it) }.thenByDescending { it.header.uid }).take(want)
        return derive(all, older)
    }
    // Big mailboxes (card 45ec0bca, 20 000 mails): reading and grouping the list runs off the main thread. While it works the
    // list keeps what it shows – before, every „Ältere nachladen“ stopped the scrolling for it. Small lists and the first
    // look stay at once, as before: a deleted mail leaves them in the same frame.
    // Older mails coming in while scrolling (Michelle 08.10.: 25–38 % stuttering frames on the first pass) are always worked
    // out in the background, whatever the size – the list grows at its end, where nobody looks yet.
    var kept by remember(screen) { mutableStateOf(load(older)) }
    val big = kept.all.size >= BIG_LIST
    val now = if (!big) remember(screen, version, filterOn, filters, category, grouped, showTop) {
        val start = System.nanoTime()
        load(older).also { model.listLog("Liste: gelesen Version $version, ${it.all.size} Mails in ${(System.nanoTime() - start) / 1_000_000} ms") }
    }.takeIf { it.older >= kept.older } else null
    if (now != null) androidx.compose.runtime.SideEffect { kept = now }
    // A new mail at the top of a big list (card 761bc242, Michelle 24.10.: the row came ≈ 1 s after its header, the time
    // the whole list took to read): first only the mails newer than the newest here are read and put on top, then the
    // whole list as before (flags, mails gone).
    fun fresher(base: ListData): ListData? {
        val plain = !screen.remind && screen.smart == null && !screen.vip && screen.smartBox == null && screen.sender == null
        if (!plain || base.basis.drop(2) != basis.drop(2) || base.basis[0] != basis[0]) return null
        val above = screen.boxes.flatMap { (account, box) ->
            val top = base.all.filter { it.account == account && it.mailbox == box && it.header.uid > 0 }.maxOfOrNull { it.header.uid } ?: return@flatMap emptyList()
            model.store.listAbove(account, box, top)
        }
        if (above.isEmpty() || grouped || model.sortBy != AppModel.SortBy.DATE || model.sortAscending) return null   // another order: all anew
        // Only the new rows are worked in (Michelle's film 24.10.: deriving the whole list again – conversations, categories,
        // Nachfassen – took as long as reading it): filtered like the list, then on top, taking their conversation along.
        val shownNew = model.filtered(if (categories) model.inCategory(above, category) else above)
        if (shownNew.isEmpty()) return null
        var mails = base.mails
        for (m in shownNew.sortedWith(compareBy<Stored> { it.header.date }.thenBy { it.header.uid })) {   // the newest ends on top
            val key = m.header.thread
            val at = if (key == null || !model.byConversation) -1
                else mails.indexOfFirst { it.first.account == m.account && it.first.header.thread == key }
            val count = if (at >= 0) mails[at].second + 1 else 1
            mails = listOf(m to count) + (if (at >= 0) mails.filterIndexed { i, _ -> i != at } else mails)
        }
        return ListData(above + base.all, mails, base.unread, base.followUps, base.important, base.older, basis)
    }
    LaunchedEffect(screen, version, filterOn, filters, category, grouped, showTop, big, older) {
        val base = kept
        if (older > base.older) kept = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { grow(base, older) }
        else if (big) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { fresher(base) }?.let {
                kept = it
                model.listLog("Liste: neue Zeile eingeschoben")   // for Michelle's film (card 761bc242)
            }
            kept = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { load(older) }
            model.listLog("Liste: ganz neu gelesen")
        }
    }
    val data = now ?: kept
    val all = data.all
    val mails = data.mails
    // The newest row changed and is composed – drawn in the next frame (card 761bc242).
    val topUid = mails.firstOrNull()?.first?.header?.uid
    LaunchedEffect(topUid) { if (topUid != null) model.listLog("Liste: oberste Zeile neu gezeichnet, Version $version") }
    val unreadByCategory = data.unread
    val followUps = data.followUps
    val important = data.important
    LaunchedEffect(inbox, all.isNotEmpty()) { if (inbox && all.isNotEmpty() && model.categoriesOn == null) suggest = true }
    val importantKeys = important.map { "${it.account}/${it.mailbox}/${it.header.uid}" }.toSet()
    // A wichtig mail stands for its whole conversation there – an answer to it must not bring the same conversation
    // into the list a second time (Michelle 07.10., card 0e0e5931; twin of model.py rows).
    val importantThreads = important.mapNotNull { m -> m.header.thread?.let { m.account to it } }.toSet()
    fun threadCount(m: Stored) = m.header.thread?.let { t -> mails.firstOrNull { it.first.account == m.account && it.first.header.thread == t }?.second } ?: 1
    val rest = if (importantKeys.isEmpty()) mails else mails.filter { "${it.first.account}/${it.first.mailbox}/${it.first.header.uid}" !in importantKeys &&
        (it.first.header.thread == null || (it.first.account to it.first.header.thread) !in importantThreads) }
    val vips = remember(version) { model.store.vips().keys }
    val previewLines = remember(version) { model.previewLines }
    val mutedSet = remember(version) { model.store.muted() }
    val watchedSet = remember(version) { model.store.watched() }
    val photos = remember(version) { model.contactPhotos }
    // What each row asks for, read once per change – not per row while scrolling (card 45ec0bca): every one was a query.
    val swipeLeftArchive = remember(version) { model.swipeLeft == AppModel.SwipeLeft.ARCHIVE }
    val swipeRightFlag = remember(version) { model.swipeRight == AppModel.SwipeRight.FLAG }
    val toCcMark = remember(version) { model.toCcMarker() }
    val archiveBoxes = remember(version) { mutableMapOf<Long, String?>() }
    val discards = remember(version) { mutableMapOf<Long, Boolean>() }
    fun canArchive(m: Stored) = archiveBoxes.getOrPut(m.account) { model.mailboxOf(m, Mailbox.Role.ARCHIVE) } != m.mailbox
    fun discardsToArchive(m: Stored) = discards.getOrPut(m.account) { model.discardsToArchive(m.account) }
    // One mail row with Apple's swipes – the same in "Wichtig" and in the list.
    val SwipeMailRow: @Composable (Stored, Int, String) -> Unit = { mail, count, key ->
        val flag = SwipeAction(if (mail.header.flagged) tr("Markierung entfernen") else tr("Markieren"), Glyph.Flag,
            colors.orange) { model.toggleFlag(mail) }   // Apple: the swipe is always orange (it was the last flag colour, Michelle 07.10.)
        val canArchive = canArchive(mail)
        // Streichoptionen: the last (full-swipe) action and the right swipe follow the user's choice.
        val last = if ((swipeLeftArchive || discardsToArchive(mail)) && canArchive)
            SwipeAction(tr("Archivieren"), Glyph.Archive, colors.flags[5]) { model.archive(mail) }
            else SwipeAction(tr("Papierkorb"), Glyph.Trash, colors.red) { model.requestTrash(mail) }
        SwipeRow(key, openRow, { openRow = it },
            leading = if (swipeRightFlag) flag
                else if (mail.header.seen) SwipeAction(tr("Ungelesen"), Glyph.Envelope, colors.blue) { model.toggleSeen(mail) }
                else SwipeAction(tr("Gelesen"), Glyph.Envelope, colors.blue) { model.toggleSeen(mail) },
            trailing = listOfNotNull(
                SwipeAction(tr("Mehr"), Glyph.More, colors.gray) { more = mail },
                if (swipeRightFlag) (if (mail.header.seen) SwipeAction(tr("Ungelesen"), Glyph.Envelope, colors.blue) { model.toggleSeen(mail) }
                    else SwipeAction(tr("Gelesen"), Glyph.Envelope, colors.blue) { model.toggleSeen(mail) }) else flag,
                last,
            )) {
            Box(Modifier.background(colors.background)) {
                MessageRow(mail, mail.preview, showAccount = screen.boxes.size > 1, vip = mail.header.fromAddress.lowercase() in vips,
                    lines = previewLines, count = count, muted = mail.header.thread != null && mail.header.thread in mutedSet, toCc = toCcMark(mail),
                    watched = mail.header.thread != null && mail.header.thread in watchedSet,
                    photo = photos, onLongClick = { openRow = null; peek = mail }) {
                    if (openRow != null) openRow = null
                    else if (grouped && count > 1) model.openSender(mail, screen.boxes)
                    else if (count > 1) model.openConversation(mail) else model.read(mail)
                }
            }
        }
    }
    Box(Modifier.fillMaxSize().background(colors.background).statusBarEdge(colors.background)) {
        // Ältere E-Mails nachladen (card c26feba4): near the end of the list the next ones come by themselves, like Apple.
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        LaunchedEffect(listState, screen) {
            androidx.compose.runtime.snapshotFlow {
                val info = listState.layoutInfo
                info.totalItemsCount > 0 && (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - 6
            }.collect { nearEnd -> if (nearEnd && listState.firstVisibleItemIndex > 0) model.loadOlder(screen) }
        }
        // A new mail on top (card 761bc242, Michelle's film 24.10.: the row was drawn at once but came in sight only on the
        // next pass): LazyColumn keeps the row that was first in sight where it is, so a new one lands above, out of sight.
        // When the newest row was in sight, the list keeps its place by position instead – the new mail shows where the
        // newest was, like Apple's Mail. Scrolled further down, it stays as it is.
        val newest = mails.firstOrNull()?.first?.let { "${it.account}/${it.mailbox}/${it.header.uid}" }
        var newestBefore by remember(screen) { mutableStateOf(newest) }
        if (newest != newestBefore) {
            val before = newestBefore
            androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation {
                if (listState.layoutInfo.visibleItemsInfo.any { it.key == before })
                    listState.requestScrollToItem(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
            }
        }
        androidx.compose.runtime.SideEffect { newestBefore = newest }
        // Messfassung (card 761bc242, Michelle 24.10.): the list's state as numbers, a frame after each new version.
        LaunchedEffect(version) {
            androidx.compose.runtime.withFrameNanos { }
            val info = listState.layoutInfo
            val row = info.visibleItemsInfo.firstOrNull { it.key == newest }
            val ahead = 1 + (if (important.isNotEmpty()) 1 + important.size else 0) + (if (followUps.isNotEmpty()) 1 + followUps.size else 0)
            model.listLog("Liste: Zustand Version $version: erste ${listState.firstVisibleItemIndex}/${listState.firstVisibleItemScrollOffset}, " +
                "neueste Zeile ${row?.let { "Index ${it.index} bei ${it.offset}+${it.size}" } ?: "nicht im Bild"}, Bild ${info.viewportStartOffset}..${info.viewportEndOffset}, " +
                "Einträge ${info.totalItemsCount}, vor der ersten Mail $ahead, Zeilen ${mails.size}, Filter ${if (filterOn) filters.joinToString("+") { it.name } else "aus"}, " +
                "Kategorie ${if (categories) category?.name ?: "alle" else "aus"}, gruppiert $grouped, Abgleich ${model.syncing.value}")
        }
        PullToRefresh(model.syncing.value, { model.forgetKeptImportant(); model.refresh() }) {   // card 84671f71
            LazyColumn(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars), state = listState) {
                item {
                    NavBar(model.backTitle(), model::back, trailing = if (selecting) tr("Fertig") else tr("Bearbeiten"),
                        onTrailing = { selecting = !selecting; selected.clear(); openRow = null },
                        onMore = if (inbox && !selecting) ({ viewMenu = true }) else null)
                    // Counted the way they are acted on: every mail of the chosen conversations (card 5a769cc0 – it said 128, the sheet 130).
                    val chosenMails = if (selecting) model.expand(mails.map { it.first }.filter { keyOf(it) in selected }).size else 0
                    LargeTitle(if (selecting) trn("{n} ausgewählt", "{n} ausgewählt", chosenMails) else screen.title)
                    if (!selecting) SearchField(onClick = model::startSearch)
                    if (categories && !selecting) CategoryBar(model, unreadByCategory)
                    if (selecting) BasicText(if (selected.size == mails.size && mails.isNotEmpty()) tr("Keine auswählen") else tr("Alle auswählen"),
                        style = style(17f, 400, colors.blue), modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).clickable {
                            if (selected.size == mails.size) selected.clear() else { selected.clear(); selected.addAll(mails.map { keyOf(it.first) }) }
                        })
                }
                if (important.isNotEmpty()) {
                    item { ListCaption(tr("Wichtig")) }
                    items(important, key = { "w/${it.account}/${it.mailbox}/${it.header.uid}" }) { mail -> MovingRow { SwipeMailRow(mail, threadCount(mail), "w/" + keyOf(mail)) }}
                }
                if (followUps.isNotEmpty()) {
                    item { ListCaption(tr("Nachfassen")) }
                    items(followUps, key = { "n/${it.account}/${it.mailbox}/${it.header.uid}" }) { mail -> MovingRow {
                        val days = ((model.clock() - mail.header.date) / 86_400_000L).toInt()
                        val shown = mail.copy(header = mail.header.copy(from = tr("An {name}", "name" to (mail.header.to.firstOrNull()?.let { a ->
                            model.store.suggestions(a, 3).firstOrNull { it.address.equals(a, true) }?.name?.ifBlank { null } ?: a } ?: ""))),
                            preview = trn("Keine Antwort seit {n} Tag.", "Keine Antwort seit {n} Tagen.", days) + " " + mail.preview)
                        SwipeRow("n/${keyOf(mail)}", openRow, { openRow = it },
                            leading = SwipeAction(tr("Nachfassen"), Glyph.Reply, colors.blue) { model.reply(mail, null) },
                            trailing = listOf(SwipeAction(tr("Erledigt"), Glyph.Check, colors.gray) { model.followUpDone(mail) })) {
                            Box(Modifier.background(colors.background)) {
                                MessageRow(shown, shown.preview, lines = previewLines, onLongClick = { openRow = null; followUpMenu = mail }) {
                                    if (openRow != null) openRow = null else followUpMenu = mail
                                }
                            }
                        }
                    }}
                    if (rest.isNotEmpty()) item { ListCaption(tr("Eingang")) }
                } else if (important.isNotEmpty() && rest.isNotEmpty()) item { ListCaption(tr("Weitere")) }
                if (mails.isEmpty()) item {
                    BasicText(if (model.filterOn.value) tr("Keine gefilterten E-Mails") else tr("Keine E-Mails"), style = style(17f, 600, colors.secondary),
                        modifier = Modifier.fillMaxWidth().padding(top = 120.dp).padding(horizontal = 16.dp))
                    if (screen.vip && vips.isEmpty()) BasicText(
                        tr("Noch keine VIPs. Tippe in einer E-Mail auf den Absender und wähle „Zu VIP hinzufügen“."),
                        style = style(15f, 400, colors.secondary), modifier = Modifier.fillMaxWidth().padding(16.dp))
                }
                items(rest, key = { "${it.first.account}/${it.first.mailbox}/${it.first.header.uid}" }) { (mail, count) -> MovingRow {
                    val key = keyOf(mail)
                    // Auswählen: a circle in front of each mail, tap to (un)select. „Bearbeiten“ slides the rows aside
                    // and the circles in, „Fertig“ back (card f97a1bd3) – no jump.
                    val on = selecting && key in selected
                    val aside by androidx.compose.animation.core.animateFloatAsState(if (selecting) 1f else 0f,
                        li.material.LiBewegung.GLATT.spec(0.001f), label = "auswahl")
                    Row(Modifier.fillMaxWidth().background(colors.background).semantics { if (selecting) this.selected = on }, verticalAlignment = Alignment.CenterVertically) {
                        if (aside > 0f) Box(Modifier.width((38 * aside).dp).graphicsLayer { alpha = aside }) {
                            Box(Modifier.padding(start = 14.dp).requiredSize(24.dp).clip(CircleShape).background(if (on) colors.blue else colors.fill),
                                contentAlignment = Alignment.Center) { if (on) GlyphIcon(Glyph.Check, androidx.compose.ui.graphics.Color.White, 14.dp) }
                        }
                        Box(Modifier.weight(1f)) {
                            if (selecting) MessageRow(mail, mail.preview, vip = mail.header.fromAddress.lowercase() in vips, lines = previewLines, count = count,
                                muted = mail.header.thread != null && mail.header.thread in mutedSet,
                                watched = mail.header.thread != null && mail.header.thread in watchedSet) {
                                if (on) selected.remove(key) else selected.add(key)
                            }
                            else SwipeMailRow(mail, count, key)
                        }
                    }
                }}
                if (model.loadingOlder.value) item {
                    Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                        ActivityIndicator(1f, spinning = true, color = colors.secondary)
                        BasicText(tr("Ältere E-Mails werden geladen …"), style = style(13f, 400, colors.secondary), modifier = Modifier.padding(start = 8.dp))
                    }
                }
                // The last mail can scroll above status line and bar – and above a minimized mail's bar (card 4feab07b).
                item { Spacer(Modifier.height(endRoom(model, 72.dp))) }
            }
        }
        if (selecting) Toolbar(Modifier.align(Alignment.BottomCenter)) {
            val chosen = mails.map { it.first }.filter { keyOf(it) in selected }
            val any = chosen.isNotEmpty()
            ToolbarTextButton(tr("Markieren …"), any) { markMenu = true }
            ToolbarTextButton(tr("Bewegen"), any && chosen.map { it.account }.distinct().size == 1) { movingMany = model.expand(chosen) }
            ToolbarTextButton(tr("Papierkorb"), any, tint = colors.red) {
                if (emptiable != null && chosen.size == mails.size) askEmpty = emptiable
                else { model.trashAll(model.expand(chosen)); selected.clear(); selecting = false }
            }
        } else Toolbar(Modifier.align(Alignment.BottomCenter)) {
            ToolbarButton(Glyph.Filter, if (model.filterOn.value) tr("Filter aus") else tr("Filter"), onClick = model::toggleFilter, on = model.filterOn.value)
            if (model.filterOn.value) {
                // "Gefiltert nach: Ungelesen" in the middle of the bar – tapping it chooses the criteria (iOS 18 Mail).
                BasicText(tr("Gefiltert nach: {criteria}", "criteria" to model.filters.value.sortedBy { it.ordinal }.joinToString(", ") { model.filterLabel(it) }),
                    style = style(12f, 400, colors.blue).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center), maxLines = 2,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable { filterSheet = true }.padding(4.dp))
            } else StatusLine(model, Modifier.weight(1f))
            ToolbarButton(Glyph.Compose, tr("Neue E-Mail"), onClick = model::compose,
                onLongClick = { model.draftsOpen.value = true }, longLabel = tr("Entwürfe"))
        }
        li.material.LiErscheinen(filterSheet) { FilterSheet(model) { filterSheet = false } }
        li.material.LiErscheinen(askEmpty, li.material.LiAuftrittArt.DIALOG) { (account, name) ->
            EraseAllDialog(onCancel = { askEmpty = null }) { model.emptyMailbox(account, name); selected.clear(); selecting = false; askEmpty = null }
        }
        li.material.LiErscheinen(more) { mail ->
            ActionSheet(listOfNotNull(
                tr("Bewegen …") to { moving = mail },
                (if (model.canArchive(mail)) tr("Archivieren") to { model.archive(mail) } else null),
                if (model.canJunk(mail)) (if (model.isJunk(mail)) tr("Kein Spam") else tr("In „Spam“ bewegen")) to { model.junk(mail) } else null,
                (if (model.isVip(mail)) tr("Von VIP entfernen") else tr("Zu VIP hinzufügen")) to { model.toggleVip(mail) },
                if (model.categoriesOn == true) tr("Absender:in kategorisieren …") to { categoryFor = mail } else null,
            )) { more = null }
        }
        li.material.LiErscheinen(categoryFor) { mail ->
            val now = model.categoryOf(mail)
            ActionSheet(Category.entries.map { c -> model.categoryLabel(c) to { model.setCategory(mail, c) } },
                checked = setOf(model.categoryLabel(now))) { categoryFor = null }
        }
        li.material.LiErscheinen(viewMenu, li.material.LiAuftrittArt.MENUE) {
            val on = model.categoriesOn == true
            PopupMenu(listOfNotNull(
                tr("Kategorien") to { model.categoriesOn = true; model.category.value = Category.PRIMARY },
                tr("Listenansicht") to { model.categoriesOn = false },
                if (on) tr("Nach Absender gruppieren") to { model.groupBySender = !model.groupBySender } else null,
                tr("Kontaktfotos anzeigen") to { model.contactPhotos = !model.contactPhotos },
                // Olaf 25.10. („besser als apple“): sorting, out of the way in this menu – the iPhone layout stays.
                tr("Sortieren nach: {what}", "what" to model.sortLabel(model.sortBy)) to { sortSheet = true },
            ), checked = setOfNotNull(if (on) tr("Kategorien") else tr("Listenansicht"),
                if (on && model.groupBySender) tr("Nach Absender gruppieren") else null,
                if (model.contactPhotos) tr("Kontaktfotos anzeigen") else null)) { viewMenu = false }
        }
        li.material.LiErscheinen(sortSheet) {
            val up = model.sortAscending
            ActionSheet(AppModel.SortBy.entries.map { by -> model.sortLabel(by) to { model.sortBy = by } } +
                listOf((if (up) tr("Absteigend") else tr("Aufsteigend")) to { model.sortAscending = !up }),
                message = tr("Sortieren nach: {what}", "what" to model.sortLabel(model.sortBy) + " · " + (if (up) tr("Aufsteigend") else tr("Absteigend")))) { sortSheet = false }
        }
        li.material.LiErscheinen(suggest) { CategorySuggestion(model, all) { suggest = false } }
        li.material.LiErscheinen(followUpMenu) { mail ->
            ActionSheet(listOf(
                tr("Nachfassen") to { model.reply(mail, null) },
                tr("E-Mail öffnen") to { model.read(mail) },
                tr("Erledigt") to { model.followUpDone(mail) },
            )) { followUpMenu = null }
        }
        li.material.LiErscheinen(moving) { mail -> MoveSheet(model, mail) { moving = null } }
        li.material.LiErscheinen(movingMany) { list -> MoveSheet(model, list.first(), onPick = { target -> model.moveAll(list, target); selected.clear(); selecting = false },
            count = list.size) { movingMany = null } }
        li.material.LiErscheinen(markMenu) {
            val chosen = model.expand(mails.map { it.first }.filter { keyOf(it) in selected })
            fun done() { selected.clear(); selecting = false }
            ActionSheet(listOfNotNull(
                tr("Markieren") to { model.flagAll(chosen, true); done() },
                tr("Markierung entfernen") to { model.flagAll(chosen, false); done() },
                tr("Als gelesen markieren") to { model.seenAll(chosen, true); done() },
                tr("Als ungelesen markieren") to { model.seenAll(chosen, false); done() },
                if (chosen.any { model.canJunk(it) && !model.isJunk(it) }) tr("In „Spam“ bewegen") to { model.junkAll(chosen); done() } else null,
            )) { markMenu = false }
        }
        li.material.LiErscheinen(peek, li.material.LiAuftrittArt.DIALOG) { mail -> PeekSheet(model, mail, onMove = { moving = mail }) { peek = null } }
    }
}

/** A small grey caption between groups of a list ("Wichtig", "Nachfassen"). */
@Composable
fun ListCaption(text: String) {
    BasicText(text, style = style(15f, 600, palette().secondary),
        modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 2.dp).semantics { heading() })
}

/** The mail's attachments as tiles under the header (card 901ef362): tap opens, hold shares. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun AttachmentList(body: Body, onOpen: (Int) -> Unit, onShare: (Int) -> Unit) {
    val colors = palette()
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
        body.attachments.forEachIndexed { i, a ->
            // Pictures and PDFs show right in the mail (card 901ef362), like Apple; the tile below stays for name and size.
            if (body.complete && (a.type.startsWith("image/") || a.type == "application/pdf"))
                AttachmentPreview(body, i, Modifier.combinedClickable(onLongClick = { onShare(i) }) { onOpen(i) })
            Row(Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp)).background(colors.cell)
                .border(0.5.dp, colors.separator, androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                .combinedClickable(onClickLabel = tr("Öffnen"), onLongClickLabel = tr("Teilen"), onLongClick = { onShare(i) }) { onOpen(i) }
                .padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                GlyphIcon(Glyph.Paperclip, colors.secondary, 20.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    BasicText(a.name, style = style(15f, 600, colors.label), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    BasicText(fileSize(a.size), style = style(13f, 400, colors.secondary))
                }
            }
        }
    }
}

/** A picture (scaled down) or a PDF's first page, decoded off the main thread; nothing shown if it can't be read. */
@Composable
fun AttachmentPreview(body: Body, index: Int, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var image by remember(body, index) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    LaunchedEffect(body, index) {
        image = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val bytes = body.bytes(index) ?: return@runCatching null
                val bitmap = if (body.attachments[index].type == "application/pdf") pdfFirstPage(context, bytes)
                else {
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    var sample = 1
                    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1600) sample *= 2
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
                }
                bitmap?.asImageBitmap()
            }.getOrNull()
        }
    }
    image?.let {
        androidx.compose.foundation.Image(it, contentDescription = body.attachments[index].name,
            modifier = modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                .border(0.5.dp, palette().separator, androidx.compose.foundation.shape.RoundedCornerShape(10.dp)),
            contentScale = androidx.compose.ui.layout.ContentScale.FillWidth)
    }
}

/** First page of a PDF as a picture (Android's own PdfRenderer; the file sits briefly in the private cache). */
private fun pdfFirstPage(context: android.content.Context, bytes: ByteArray): android.graphics.Bitmap? {
    val file = java.io.File(java.io.File(context.cacheDir, "anhaenge").apply { mkdirs() }, "vorschau-${System.nanoTime()}.pdf")
    return try {
        file.writeBytes(bytes)
        android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            android.graphics.pdf.PdfRenderer(fd).use { pdf ->
                pdf.openPage(0).use { page ->
                    val scale = 1200f / page.width
                    android.graphics.Bitmap.createBitmap(1200, (page.height * scale).toInt(), android.graphics.Bitmap.Config.ARGB_8888).also { bmp ->
                        bmp.eraseColor(android.graphics.Color.WHITE)
                        page.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
            }
        }
    } finally {
        file.delete()
    }
}

/** "245 KB", "1,2 MB" – like Apple, in the language's number format. */
fun fileSize(bytes: Int): String = when {
    bytes < 1000 -> tr("{n} Byte", "n" to bytes)
    bytes < 1_000_000 -> tr("{n} KB", "n" to (bytes + 500) / 1000)
    else -> tr("{n} MB", "n" to String.format(java.util.Locale.getDefault(), "%.1f", bytes / 1_000_000.0))
}

/**
 * Gedrückt halten (card a22a0387): the mail in a card – sender, subject, the first lines – and Apple's menu under it.
 * Reading it here does not mark it read (like Apple's preview).
 */
@Composable
fun PeekSheet(model: AppModel, mail: Stored, onMove: () -> Unit, onClose: () -> Unit) = Elevated {
    val colors = palette()
    var body by remember(mail) { mutableStateOf<Body?>(null) }
    LaunchedEffect(mail) { model.body(mail) { b, _ -> body = b } }
    val h = mail.header
    Box(Modifier.fillMaxSize().liAbdunkeln(androidx.compose.ui.graphics.Color(0x99000000)).clickable(onClick = onClose)
        .windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(WindowInsets.navigationBars).padding(16.dp)) {
        Column(Modifier.liDialogFlaeche().align(Alignment.Center).fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).background(colors.cell)
                .clickable { onClose(); model.read(mail) }.padding(16.dp)) {
                Row {
                    BasicText(h.from, style = style(17f, 600, colors.label), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    BasicText(Dates.list(h.date), style = style(15f, 400, colors.secondary), modifier = Modifier.padding(start = 6.dp))
                }
                BasicText(h.subject.ifBlank { tr("Kein Betreff") }, style = style(17f, 600, colors.label), modifier = Modifier.padding(top = 4.dp))
                val text = body?.let { it.text ?: it.html?.let(Body::htmlToText) }?.trim() ?: mail.preview
                BasicText(text, style = style(15f, 400, colors.secondary), maxLines = 9, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
            }
            Spacer(Modifier.height(10.dp))
            // Apple's context menu: the word left, its symbol right (card 9d60c389); Papierkorb in red.
            val actions = listOf(
                Triple(tr("Antworten"), Glyph.Reply) { model.reply(mail, body) },
                Triple(tr("Allen antworten"), Glyph.ReplyAll) { model.reply(mail, body, all = true) },
                Triple(tr("Weiterleiten"), Glyph.Forward) { model.forward(mail, body) },
                Triple(tr("Bewegen …"), Glyph.Move, onMove),
                Triple(if (h.flagged) tr("Markierung entfernen") else tr("Markieren"), Glyph.Flag) { model.toggleFlag(mail) },
                Triple(if (h.seen) tr("Als ungelesen markieren") else tr("Als gelesen markieren"), Glyph.Envelope) { model.toggleSeen(mail) },
                Triple(tr("Papierkorb"), Glyph.Trash) { model.requestTrash(mail) },
            )
            Column(Modifier.fillMaxWidth(0.72f).clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).background(colors.cell)) {
                actions.forEachIndexed { i, (label, glyph, action) ->
                    if (i > 0) Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.separator))
                    val tint = if (i == actions.lastIndex) colors.red else colors.label
                    Row(Modifier.fillMaxWidth().clickable { onClose(); action() }.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        BasicText(label, style = style(17f, 400, tint), modifier = Modifier.weight(1f))
                        GlyphIcon(glyph, tint, 20.dp)
                    }
                }
            }
        }
    }
}

/**
 * A conversation (card 41202ed2): every mail of it – also the own answers from "Gesendet" – oldest first, like Apple's
 * default. The newest is open with its text; tap any card to read it whole.
 */
@Composable
fun ThreadScreen(model: AppModel, screen: Screen.Thread) {
    val colors = palette()
    val version = model.version.intValue
    val mails = remember(screen, version) { model.store.conversation(screen.account, screen.key) }
    LaunchedEffect(mails.isEmpty()) { if (mails.isEmpty()) model.back() }
    // Apple's settings (card e12171df): read mails folded to one line, and which end the newest is on.
    val collapse = remember(version) { model.collapseRead }
    val shown = remember(mails, version) { if (model.newestOnTop) mails.reversed() else mails }
    val newest = mails.lastOrNull()
    val opened = remember(screen) { androidx.compose.runtime.mutableStateListOf<String>() }
    Box(Modifier.fillMaxSize().background(colors.grouped).statusBarEdge(colors.grouped)) {
        LazyColumn(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
            item {
                NavBar(model.backTitle(), model::back)
                BasicText(screen.title, style = style(22f, 700, colors.label), modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                BasicText(trn("{n} E-Mail", "{n} E-Mails", mails.size), style = style(15f, 400, colors.secondary),
                    modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp))
            }
            items(shown, key = { "${it.mailbox}/${it.header.uid}" }) { mail -> MovingRow {
                val h = mail.header
                val me = mail.mailbox == model.mailboxOf(mail, Mailbox.Role.SENT)
                val key = "${mail.mailbox}/${h.uid}"
                // Open: the newest, the unread ones and those tapped – all of them with „Gelesene E-Mails reduzieren“ off.
                val open = !collapse || mail == newest || !h.seen || key in opened
                // An open card shows the whole text (loaded like the mail itself); a tap on it opens the mail with everything.
                var text by remember(key) { mutableStateOf<String?>(null) }
                if (open) LaunchedEffect(key) {
                    // Shown open, it counts as read – like the iPhone (Michelle 08.10.); it stays open once read.
                    if (!h.seen) { opened += key; model.markSeen(mail) }
                    model.body(mail) { b, _ -> text = b?.let { it.text ?: it.html?.let(Body::htmlToText) }?.trim() }
                }
                Column(Modifier.padding(horizontal = 12.dp, vertical = 5.dp).fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                    .background(colors.cell).clickable(onClickLabel = if (open) tr("Öffnen") else tr("Einblenden")) {
                        if (open) model.read(mail) else opened += key
                    }.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (!h.seen) Box(Modifier.padding(end = 6.dp).size(9.dp).clip(CircleShape).background(colors.blue))
                        BasicText(if (me) tr("Ich") else h.from.ifBlank { h.fromAddress }, style = style(16f, 600, colors.label), maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        BasicText(Dates.list(h.date), style = style(14f, 400, colors.secondary))
                    }
                    if (open) BasicText(tr("An: {names}", "names" to h.to.joinToString(", ")), style = style(14f, 400, colors.secondary), maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    // Folded like Apple: one line of it, grey.
                    if (open) Column(Modifier.padding(top = 6.dp)) { QuotedBlocks((text ?: mail.preview).ifBlank { " " }, model::link, size = 16f) }
                    else BasicText(mail.preview.ifBlank { " " }, style = style(15f, 400, colors.secondary), maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                }
            }}
            item { Spacer(Modifier.height(endRoom(model, 96.dp))) }
        }
        // Like Apple's conversation view (card 9d60c389): the bar acts on the newest mail someone else wrote.
        val target = mails.lastOrNull { it.mailbox != model.mailboxOf(it, Mailbox.Role.SENT) } ?: mails.lastOrNull()
        var targetBody by remember(target) { mutableStateOf<Body?>(null) }
        LaunchedEffect(target) { target?.let { t -> model.body(t) { b, _ -> targetBody = b } } }
        var replyMenu by remember { mutableStateOf(false) }
        var moving by remember { mutableStateOf(false) }
        Toolbar(Modifier.align(Alignment.BottomCenter)) {
            if (target != null) {
                // Account set to „Gelöschte E-Mails ins Archiv“: the button says and shows what it does (card f67644fd), like Apple.
                if (model.discardsToArchive(target.account)) ToolbarButton(Glyph.Archive, tr("Archivieren"), onClick = { model.requestTrash(target) })
                else ToolbarButton(Glyph.Trash, tr("Papierkorb"), onClick = { model.requestTrash(target) })
                ToolbarButton(Glyph.Move, tr("Bewegen"), onClick = { moving = true })
                ToolbarButton(Glyph.Reply, tr("Antworten"), onClick = { replyMenu = true })
            } else Spacer(Modifier.weight(1f))
            ToolbarButton(Glyph.Compose, tr("Neue E-Mail"), onClick = model::compose,
                    onLongClick = { model.draftsOpen.value = true }, longLabel = tr("Entwürfe"))
        }
        li.material.LiErscheinen(target?.takeIf { replyMenu }, li.material.LiAuftrittArt.MENUE) { target -> PopupMenu(listOf(
            tr("Antworten") to { model.reply(target, targetBody) },
            tr("Allen antworten") to { model.reply(target, targetBody, all = true) },
            tr("Weiterleiten") to { model.forward(target, targetBody) },
            // Like Apple, in the conversation too, not only in the single mail (Michelle, card 8224053e).
            (if (model.isWatched(target)) tr("Nicht mehr benachrichtigen") else tr("Benachrichtige mich")) to { model.toggleWatch(target) },
        )) { replyMenu = false } }
        li.material.LiErscheinen(target?.takeIf { moving }) { target -> MoveSheet(model, target) { moving = false } }
    }
}

/** Postausgang: what waits for a connection, with the reason if a server refused it; tap to change or send again. */
@Composable
fun OutboxScreen(model: AppModel) {
    val colors = palette()
    @Suppress("UNUSED_VARIABLE") val version = model.version.intValue
    val waiting = model.outbox()
    LaunchedEffect(waiting.isEmpty()) { if (waiting.isEmpty()) model.back() }
    // All of them planned for later: Apple's „Später senden“ list – its own title and words (card 9d60c389).
    val later = waiting.isNotEmpty() && waiting.all { it.sendAt > System.currentTimeMillis() }
    var chosen by remember { mutableStateOf<io.github.veritasx1.limail.data.MailStore.Queued?>(null) }
    var newTime by remember { mutableStateOf<io.github.veritasx1.limail.data.MailStore.Queued?>(null) }
    Box(Modifier.fillMaxSize().background(colors.background).statusBarEdge(colors.background)) {
        LazyColumn(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
            item {
                NavBar(model.backTitle(), model::back)
                LargeTitle(if (later) tr("Später senden") else tr("Postausgang"))
                BasicText(if (later) tr("Diese E-Mails werden zur angegebenen Zeit gesendet. Antippen, um die Zeit zu ändern, sofort zu senden oder zu löschen.")
                    else tr("Diese E-Mails werden gesendet, sobald das Gerät wieder online ist."), style = style(15f, 400, colors.secondary),
                    modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp))
            }
            items(waiting, key = { it.id }) { q -> MovingRow {
                val d = io.github.veritasx1.limail.data.DraftJson.decode(q.draft)
                Column(Modifier.fillMaxWidth().clickable { if (q.sendAt > System.currentTimeMillis()) chosen = q else model.editQueued(q) }
                    .padding(start = 28.dp, end = 16.dp, top = 10.dp)) {
                    BasicText(d?.to?.ifBlank { null } ?: tr("Kein Empfänger"), style = style(17f, 600, colors.label), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    BasicText(d?.subject?.ifBlank { null } ?: tr("Kein Betreff"), style = style(15f, 400, colors.label), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (q.sendAt > System.currentTimeMillis()) BasicText(tr("Wird {when} gesendet.", "when" to Dates.reminder(q.sendAt)),
                        style = style(15f, 400, colors.blue))
                    q.problem?.let { BasicText(it, style = style(15f, 400, colors.red), maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.separator))
                }
            }}
        }
        li.material.LiErscheinen(chosen) { q ->
            ActionSheet(listOf(
                tr("Zeit ändern") to { newTime = q },
                tr("Jetzt senden") to { model.sendQueuedNow(q) },
                tr("Bearbeiten") to { model.editQueued(q) },
                tr("Löschen") to { model.deleteQueued(q) },
            ), message = tr("Wird {when} gesendet.", "when" to Dates.reminder(q.sendAt)), destructive = setOf(tr("Löschen"))) { chosen = null }
        }
        li.material.LiErscheinen(newTime) { q -> TimeSheet(tr("Später senden"), onPick = { model.rescheduleQueued(q, it) }) { newTime = null } }
    }
}

fun favoriteGlyph(f: AppModel.Favorite) = when (f) {
    AppModel.Favorite.ALL_INBOXES -> Glyph.Inboxes
    AppModel.Favorite.VIP -> Glyph.Star
    AppModel.Favorite.UNREAD -> Glyph.Envelope
    AppModel.Favorite.FLAGGED -> Glyph.Flag
    AppModel.Favorite.TODAY -> Glyph.Calendar
    AppModel.Favorite.ATTACHMENTS -> Glyph.Paperclip
    AppModel.Favorite.TO_ME -> Glyph.Inbox
    AppModel.Favorite.REMIND -> Glyph.Clock
}

/**
 * „Bearbeiten“ in Postfächer (card 7592e633): every favourite with a check circle (shown or not) and a handle to drag
 * it to another place – like Apple. Changes are kept at once.
 */
@Composable
fun FavoritesEditor(model: AppModel) {
    val colors = palette()
    val list = remember { androidx.compose.runtime.mutableStateListOf<Pair<AppModel.Favorite, Boolean>>().apply { addAll(model.favorites()) } }
    var dragging by remember { mutableStateOf<AppModel.Favorite?>(null) }
    var offset by remember { mutableStateOf(0f) }
    val rowPx = with(androidx.compose.ui.platform.LocalDensity.current) { 48.dp.toPx() }
    fun keep() = model.setFavorites(list.toList())
    Section(tr("Favoriten"), footer = tr("Häkchen zeigt das Postfach oben an. Am Griff ziehen ändert die Reihenfolge."), large = true) {
        list.forEachIndexed { i, (f, on) ->
            val moving = dragging == f
            Row(Modifier.fillMaxWidth().height(48.dp).zIndex(if (moving) 1f else 0f)
                .graphicsLayer { translationY = if (moving) offset else 0f }.background(colors.cell)
                .clickable(role = androidx.compose.ui.semantics.Role.Checkbox) { list[i] = f to !on; keep() }
                .semantics { stateDescription = if (on) tr("Angezeigt") else tr("Ausgeblendet") }
                .padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(24.dp).clip(CircleShape).background(if (on) colors.blue else colors.fill), contentAlignment = Alignment.Center) {
                    if (on) GlyphIcon(Glyph.Check, androidx.compose.ui.graphics.Color.White, 14.dp)
                }
                Spacer(Modifier.width(12.dp))
                GlyphIcon(favoriteGlyph(f), colors.blue, 22.dp)
                Spacer(Modifier.width(12.dp))
                BasicText(model.favoriteTitle(f), style = style(17f, 400, colors.label), modifier = Modifier.weight(1f))
                Box(Modifier.size(48.dp).semantics { contentDescription = tr("{name} verschieben", "name" to model.favoriteTitle(f)) }
                    .pointerInput(f) {
                        detectDragGestures(onDragStart = { dragging = f; offset = 0f }, onDragEnd = { dragging = null; offset = 0f; keep() },
                            onDragCancel = { dragging = null; offset = 0f }) { change, amount ->
                            change.consume()
                            offset += amount.y
                            val from = list.indexOfFirst { it.first == f }
                            val to = (from + (offset / rowPx).toInt()).coerceIn(0, list.lastIndex)
                            if (to != from) { list.add(to, list.removeAt(from)); offset -= (to - from) * rowPx }
                        }
                    }, contentAlignment = Alignment.Center) {
                    GlyphIcon(Glyph.Handle, colors.tertiary, 20.dp)
                }
            }
            if (i < list.lastIndex) Box(Modifier.padding(start = 52.dp).fillMaxWidth().height(0.5.dp).background(colors.separator))
        }
    }
}

/** "Neues Postfach" and "Postfach bearbeiten": a name, then Sichern. Editing also offers "Postfach löschen", asked once more. */
@Composable
fun MailboxSheet(title: String, initial: String = "", onSave: (String) -> Unit, onDelete: (() -> Unit)? = null,
                 placeholder: String = tr("Name"), label: String = tr("Name des Postfachs"), onClose: () -> Unit) = Elevated {
    val colors = palette()
    var name by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial, androidx.compose.ui.text.TextRange(initial.length))) }
    var confirm by remember { mutableStateOf(false) }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val ready = name.text.isNotBlank() && name.text.trim() != initial
    Box(Modifier.fillMaxSize().liAbdunkeln(androidx.compose.ui.graphics.Color(0x66000000)).clickable(onClick = onClose).imePadding(),
        contentAlignment = Alignment.Center) {
        Column(Modifier.liDialogFlaeche().padding(32.dp).fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).background(colors.cell)
            .clickable(enabled = false) {}) {
            if (confirm) {
                BasicText(tr("Postfach löschen?"), style = style(17f, 600, colors.label).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                    modifier = Modifier.fillMaxWidth().padding(top = 18.dp, start = 16.dp, end = 16.dp))
                BasicText(tr("„{name}“ und alle E-Mails darin werden auf dem Server gelöscht.", "name" to initial),
                    style = style(13f, 400, colors.label).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                    modifier = Modifier.fillMaxWidth().padding(16.dp))
            } else {
                BasicText(title, style = style(17f, 600, colors.label).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                    modifier = Modifier.fillMaxWidth().padding(top = 18.dp))
                Box(Modifier.padding(16.dp).fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp)).background(colors.grouped)
                    .padding(10.dp)) {
                    if (name.text.isEmpty()) BasicText(placeholder, style = style(17f, 400, colors.tertiary))
                    androidx.compose.foundation.text.BasicTextField(name, { name = it }, singleLine = true, textStyle = style(17f, 400, colors.label),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.blue),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = label })
                }
                if (onDelete != null) {
                    Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.separator))
                    Box(Modifier.fillMaxWidth().height(48.dp).clickable(role = androidx.compose.ui.semantics.Role.Button) { confirm = true },
                        contentAlignment = Alignment.Center) {
                        BasicText(tr("Postfach löschen"), style = style(17f, 400, colors.red))
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.separator))
            Row(Modifier.fillMaxWidth().height(48.dp)) {
                Box(Modifier.weight(1f).fillMaxHeight().clickable(onClick = { if (confirm) confirm = false else onClose() }), contentAlignment = Alignment.Center) {
                    BasicText(tr("Abbrechen"), style = style(17f, 400, colors.blue))
                }
                Box(Modifier.width(0.5.dp).fillMaxHeight().background(colors.separator))
                if (confirm) {
                    Box(Modifier.weight(1f).fillMaxHeight().clickable { onDelete?.invoke() }, contentAlignment = Alignment.Center) {
                        BasicText(tr("Löschen"), style = style(17f, 600, colors.red))
                    }
                } else {
                    Box(Modifier.weight(1f).fillMaxHeight().clickable(enabled = ready) { onSave(name.text) }, contentAlignment = Alignment.Center) {
                        BasicText(tr("Sichern"), style = style(17f, 600, if (ready) colors.blue else colors.tertiary))
                    }
                }
            }
        }
    }
}

/**
 * When? Apple's quick choices and "Eigene Zeit …" (the system's date and time pickers). For Erinnern and Später senden;
 * [note] says honestly what it depends on.
 */
@Composable
fun TimeSheet(title: String, note: String? = null, onPick: (Long) -> Unit, onClose: () -> Unit) = Elevated {
    val colors = palette()
    // „Eigene Zeit …“: iOS's one sheet with calendar and time wheels (card 9d60c389), not two Android dialogs.
    var custom by remember { mutableStateOf(false) }
    if (custom) { DateTimeSheet(title, onPick = onPick) { custom = false; onClose() }; return@Elevated }
    Box(Modifier.fillMaxSize().liAbdunkeln(androidx.compose.ui.graphics.Color(0x66000000)).clickable(onClick = onClose), contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.liBlattFlaeche().windowInsetsPadding(WindowInsets.navigationBars).padding(10.dp).fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).background(colors.cell)) {
                BasicText(title, style = style(15f, 600, colors.secondary).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                    modifier = Modifier.fillMaxWidth().padding(top = 14.dp, start = 16.dp, end = 16.dp))
                note?.let { BasicText(it, style = style(13f, 400, colors.secondary).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) }
                (Dates.quickTimes().map { (label, at) -> "$label · ${Dates.reminder(at)}" to { onClose(); onPick(at) } } +
                    (tr("Eigene Zeit …") to { custom = true })).forEach { (label, action) ->
                    Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.separator))
                    Box(Modifier.fillMaxWidth().height(56.dp).clickable { action() }, contentAlignment = Alignment.Center) {
                        BasicText(label, style = style(18f, 400, colors.blue))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(56.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).background(colors.cell)
                .clickable(onClick = onClose), contentAlignment = Alignment.Center) { BasicText(tr("Abbrechen"), style = style(20f, 600, colors.blue)) }
        }
    }
}

/** "Markieren": Apple's seven colour dots in a row, and "Markierung entfernen" when flagged (card 97fb02dd). */
@Composable
fun FlagSheet(model: AppModel, mail: Stored, onClose: () -> Unit) = Elevated {
    val colors = palette()
    val names = listOf(tr("Rot"), tr("Orange"), tr("Gelb"), tr("Grün"), tr("Blau"), tr("Lila"), tr("Grau"))
    Box(Modifier.fillMaxSize().liAbdunkeln(androidx.compose.ui.graphics.Color(0x66000000)).clickable(onClick = onClose), contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.liBlattFlaeche().windowInsetsPadding(WindowInsets.navigationBars).padding(10.dp).fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).background(colors.cell).padding(vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                BasicText(tr("Markieren"), style = style(15f, 600, colors.secondary))
                Row(Modifier.padding(top = 12.dp, start = 8.dp, end = 8.dp).fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceEvenly) {
                    colors.flags.forEachIndexed { i, c ->
                        val chosen = mail.header.flagged && mail.header.flagColor == i
                        // selectable: click and „ausgewählt“ on one node, so TalkBack says which colour is set (card 9d60c389).
                        Box(Modifier.size(38.dp).clip(CircleShape).background(c)
                            .selectable(selected = chosen, role = androidx.compose.ui.semantics.Role.RadioButton) { onClose(); model.flagWith(mail, i) }
                            .semantics { contentDescription = names[i] }, contentAlignment = Alignment.Center) {
                            if (chosen) GlyphIcon(Glyph.Check, androidx.compose.ui.graphics.Color.White, 18.dp)
                        }
                    }
                }
                if (mail.header.flagged) BasicText(tr("Markierung entfernen"), style = style(17f, 400, colors.red),
                    modifier = Modifier.padding(top = 14.dp).clickable { onClose(); model.toggleFlag(mail) })
            }
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(56.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).background(colors.cell)
                .clickable(onClick = onClose), contentAlignment = Alignment.Center) { BasicText(tr("Abbrechen"), style = style(20f, 600, colors.blue)) }
        }
    }
}

/** „An:“/„Kopie:“ with each address as its own blue tap target, wrapping like Apple's header. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun RecipientLine(label: String, addresses: List<String>, nameOf: (String) -> String = { "" }, onTap: (String) -> Unit) {
    val colors = palette()
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        BasicText(label, style = style(15f, 400, colors.secondary))
        addresses.forEachIndexed { i, a ->
            // Apple shows the name when it is known, the address otherwise (card 9d60c389).
            BasicText(nameOf(a).ifBlank { a } + if (i < addresses.lastIndex) "," else "", style = style(15f, 400, colors.blue),
                modifier = Modifier.clickable(onClickLabel = tr("Empfänger")) { onTap(a) })
        }
    }
}

/** One calm line above a mail with an action at its end (blocked sender, mailing list …). */
@Composable
fun Banner(text: String, action: String? = null, onClick: () -> Unit = {}) {
    val colors = palette()
    Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
        .background(colors.cell).then(if (action != null) Modifier.clickable(onClick = onClick) else Modifier)
        .padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicText(text, style = style(14f, 400, colors.secondary), modifier = Modifier.weight(1f))
        if (action != null) BasicText(action, style = style(15f, 600, colors.blue), modifier = Modifier.padding(start = 8.dp))
    }
}

/** „Neue E-Mail“ held down (card 4d25a26e): the newest drafts, like the iPhone – tap one to write on. */
@Composable
fun DraftsSheet(model: AppModel) {
    val drafts = remember(model.version.intValue) { model.recentDrafts() }
    val close = { model.draftsOpen.value = false }
    if (drafts.isEmpty()) {
        ActionSheet(emptyList(), message = tr("Keine Entwürfe"), onClose = close)
        return
    }
    ActionSheet(drafts.map { d ->
        val subject = d.header.subject.ifBlank { tr("Kein Betreff") }
        val to = d.header.to.firstOrNull()?.let { " – $it" }.orEmpty()
        (subject + to) to { model.openDraft(d) }
    }, message = tr("Entwürfe"), onClose = close)
}

/** Where the pulled-down mail's bar stands over the navigation bar (card 4feab07b), and what it needs at the list's end. */
private val MINIMIZED_BOTTOM = 56.dp   // over the tool bar (TOOLBAR_HEIGHT + 10)

/** Room at a list's end: [base], and while a mail waits minimized enough to scroll the last row above its bar too – on every
 *  screen it shows over (Michelle 08.10.: „Einstellungen“ stayed half under it in the Postfächer). */
@Composable
fun endRoom(model: AppModel, base: androidx.compose.ui.unit.Dp) = if (model.draftMinimized.value && model.draft.value != null) base + 80.dp else base

/** The pulled-down mail (card 4feab07b): a bar over the bottom bar like the iPhone – a tap brings the sheet back. */
@Composable
fun MinimizedDraft(model: AppModel, draft: io.github.veritasx1.limail.mail.Draft, modifier: Modifier = Modifier, above: Boolean = false) {
    val colors = palette()
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
    val title = draft.subject.ifBlank { tr("Neue E-Mail") }
    // Above the tool bar (status in its middle, Michelle 08.10.); over the
    // undo capsule when that shows too.
    Box(modifier.windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = if (above) 112.dp else MINIMIZED_BOTTOM).padding(horizontal = 16.dp).fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().height(48.dp).shadow(10.dp, shape, ambientColor = androidx.compose.ui.graphics.Color(0x22000000), spotColor = androidx.compose.ui.graphics.Color(0x22000000))
            .clip(shape).background(colors.material)
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = tr("Öffnen")) { model.restoreDraft() }
            .semantics(mergeDescendants = true) {}.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicText(title, style = style(15f, 600, colors.label), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f))
        }
    }
}

/** "Senden widerrufen" as a capsule over the bottom bar, while the mail waits (Apple: at the bottom of the list). */
@Composable
fun UndoSendBar(model: AppModel, modifier: Modifier = Modifier) {
    val colors = palette()
    Box(modifier.windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = MINIMIZED_BOTTOM).fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(Modifier.clip(RoundedCornerShape(13.dp)).background(colors.material).clickable(onClick = model::undoSend)
            .semantics(mergeDescendants = true) {}.padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicText(tr("Wird gesendet …"), style = style(15f, 400, colors.secondary))
            Spacer(Modifier.width(12.dp))
            BasicText(tr("Senden widerrufen"), style = style(15f, 600, colors.blue))
        }
    }
}

/** "Filter": which criteria apply – a checklist like Apple's sheet. */
@Composable
fun FilterSheet(model: AppModel, onClose: () -> Unit) = Elevated {
    val colors = palette()
    Box(Modifier.fillMaxSize().liAbdunkeln(androidx.compose.ui.graphics.Color(0x33000000)).clickable(onClick = onClose)) {
        Column(Modifier.liBlattFlaeche().align(Alignment.BottomCenter).fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
            .background(colors.grouped).clickable(enabled = false) {}.windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 16.dp)) {
            Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                BasicText(tr("Filter"), style = style(17f, 600, colors.label))
                BasicText(tr("Fertig"), style = style(17f, 600, colors.blue),
                    modifier = Modifier.align(Alignment.CenterEnd).clickable(onClick = onClose).padding(vertical = 10.dp))
            }
            Section(tr("Gefiltert nach")) {
                val all = AppModel.Filter.entries
                all.forEachIndexed { i, f ->
                    val on = f in model.filters.value
                    ListRow(model.filterLabel(f), chevron = false, checked = on, divider = i < all.lastIndex) {
                        model.setFilter(f, !on)
                    }
                }
            }
            val accounts = model.accounts()
            if (accounts.size > 1) Section(tr("Accounts")) {
                accounts.forEachIndexed { i, a ->
                    val on = a.id in model.filterAccounts.value
                    ListRow(a.label, chevron = false, checked = on, divider = i < accounts.lastIndex) { model.setFilterAccount(a.id, !on) }
                }
            }
        }
    }
}

/** One mail in the list (card ba83cec1): blue dot when unread, sender, time, subject, two preview lines. */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun MessageRow(mail: Stored, preview: String, showAccount: Boolean = false, vip: Boolean = false, lines: Int = 2, count: Int = 1, muted: Boolean = false,
               watched: Boolean = false,
               photo: Boolean = false,
               /** Search: the words found, marked yellow like Apple; and the mailbox each hit lives in (card 9d60c389). */
               marks: List<String> = emptyList(), place: String? = null, toCc: String? = null,
               onLongClick: (() -> Unit)? = null,
               onClick: () -> Unit) {
    val colors = palette()
    val h = mail.header
    val description = listOfNotNull(if (count > 1) trn("Konversation mit {n} E-Mail", "Konversation mit {n} E-Mails", count) else null,
        if (!h.seen) tr("Ungelesen") else null, if (vip) tr("VIP") else null,
        // TalkBack hears what the eye sees (card 9d60c389): the flag's colour, a reminder, a muted conversation.
        if (h.flagged) tr("Markiert {color}", "color" to flagName(h.flagColor)) else null,
        if (mail.remindAt > 0) tr("Erinnerung {when}", "when" to Dates.reminder(mail.remindAt)) else null,
        if (muted) tr("Stummgeschaltet") else null,
        if (watched) tr("Mitteilungen an") else null,   // Apple's word (card 5a571c1b)
        if (h.answered) tr("Beantwortet") else null,
        if (h.forwarded) tr("Weitergeleitet") else null,
        if (h.attachments) tr("Anhang") else null,
        h.from, h.subject, Dates.list(h.date), preview).joinToString(", ")
    Row(Modifier.fillMaxWidth().combinedClickable(onLongClick = onLongClick, onLongClickLabel = onLongClick?.let { tr("Vorschau") }, onClick = onClick)
        .semantics(mergeDescendants = true) { contentDescription = description }
        .padding(start = 6.dp)) {
        Box(Modifier.width(22.dp).padding(top = 15.dp), contentAlignment = Alignment.TopCenter) {
            // Like Apple: a VIP gets a star instead of the dot – blue while unread, yellow once read.
            if (vip) GlyphIcon(Glyph.Star, if (!h.seen) colors.blue else colors.yellow, 13.dp)
            else if (!h.seen) Box(Modifier.size(10.dp).clip(CircleShape).background(colors.blue))
            else if (h.flagged) GlyphIcon(Glyph.Flag, colors.flags[h.flagColor.coerceIn(0, 6)], 12.dp)
            // Answered (Michelle 07.10., card bf1c20d0): like Apple the small reply arrow in the dot's place.
            else if (h.answered) GlyphIcon(Glyph.Reply, colors.secondary, 12.dp)
            else if (h.forwarded) GlyphIcon(Glyph.Forward, colors.secondary, 12.dp)   // card ba83cec1, like Apple
        }
        // Apple's "Kontaktfotos" in the list: the person's picture (or initials) in front.
        if (photo) Box(Modifier.padding(top = 12.dp, end = 10.dp)) { Avatar(h.from, h.fromAddress, 40.dp, true) }
        Column(Modifier.weight(1f).padding(top = 10.dp, end = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicText(highlighted(h.from.ifBlank { tr("Kein Absender") }, marks, colors), style = style(17f, 600, colors.label), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (place != null) BasicText(place, style = style(13f, 400, colors.secondary), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 6.dp).widthIn(max = 120.dp))
                if (watched) GlyphIcon(Glyph.Bell, colors.secondary, 13.dp, Modifier.padding(start = 6.dp))
                if (muted) GlyphIcon(Glyph.BellOff, colors.secondary, 13.dp, Modifier.padding(start = 6.dp))
                if (h.attachments) GlyphIcon(Glyph.Paperclip, colors.secondary, 13.dp, Modifier.padding(start = 6.dp))
                if ((!h.seen || vip) && h.flagged) GlyphIcon(Glyph.Flag, colors.flags[h.flagColor.coerceIn(0, 6)], 12.dp, Modifier.padding(start = 6.dp))
                val due = mail.remindAt in 1..System.currentTimeMillis()
                BasicText(if (due) tr("Erinnerung") else Dates.list(h.date), style = style(15f, if (due) 600 else 400, if (due) colors.flags[5] else colors.secondary),
                    modifier = Modifier.padding(start = 6.dp))
                // A conversation: how many mails, before the chevron (like Apple).
                if (count > 1) BasicText(count.toString(), style = style(13f, 600, colors.secondary),
                    modifier = Modifier.padding(start = 6.dp).clip(CircleShape).background(colors.fill).padding(horizontal = 6.dp, vertical = 1.dp))
                GlyphIcon(Glyph.Chevron, colors.tertiary, 13.dp, Modifier.padding(start = 4.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (toCc != null) BasicText(toCc, style = style(13f, 600, colors.secondary), modifier = Modifier.padding(end = 6.dp)
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(4.dp)).background(colors.fill).padding(horizontal = 4.dp, vertical = 1.dp))
                BasicText(highlighted(h.subject.ifBlank { tr("Kein Betreff") }, marks, colors), style = style(15f, 400, colors.label), maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
            if (lines > 0) BasicText(highlighted(preview.ifBlank { " " }, marks, colors), style = style(15f, 400, colors.secondary), maxLines = lines, minLines = lines,
                overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.separator))
        }
    }
}

/** The searched words marked like Apple's search (yellow behind, from each word's start, any case). */
fun highlighted(text: String, marks: List<String>, colors: Palette): androidx.compose.ui.text.AnnotatedString =
    androidx.compose.ui.text.buildAnnotatedString {
        append(text)
        val lower = text.lowercase()
        for (w in marks.map { it.trim().lowercase() }.filter { it.isNotEmpty() }) {
            var i = lower.indexOf(w)
            while (i >= 0) {
                addStyle(androidx.compose.ui.text.SpanStyle(background = colors.yellow.copy(alpha = if (colors.dark) 0.45f else 0.55f)), i, i + w.length)
                i = lower.indexOf(w, i + w.length)
            }
        }
    }

@Composable
fun ReadingScreen(model: AppModel, mail: Stored) {
    val colors = palette()
    // Banners and labels read the store (abgemeldet, blockiert, VIP): redraw when it changes – One-Click left the banner
    // unchanged before (card 4a9b50d5, Michelle 07.10.).
    @Suppress("UNUSED_VARIABLE") val version = model.version.intValue
    var body by remember(mail) { mutableStateOf<Body?>(null) }
    var loading by remember(mail) { mutableStateOf(true) }
    var replyMenu by remember(mail) { mutableStateOf(false) }
    var moving by remember(mail) { mutableStateOf(false) }
    var loadChoice by remember(mail) { mutableStateOf(false) }
    // Absender oder Empfänger antippen (cards 327742e8, 0912e71e): the sheet for that one person – name, address.
    var person by remember(mail) { mutableStateOf<Pair<String, String>?>(null) }
    var unsubscribeAsk by remember(mail) { mutableStateOf<Body?>(null) }
    var flagSheet by remember(mail) { mutableStateOf(false) }
    var sourceOpen by remember(mail) { mutableStateOf(false) }
    var look by remember(mail) { mutableStateOf<Triple<io.github.veritasx1.limail.mail.Attachment, ByteArray, java.io.File>?>(null) }
    var remindSheet by remember(mail) { mutableStateOf(false) }
    var categorySheet by remember(mail) { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    var problem by remember(mail) { mutableStateOf<String?>(null) }
    // What happens while the text loads („Verbindung zu imap.gmail.com …“) – never a silent wait (Olaf 24.10.).
    var step by remember(mail) { mutableStateOf<String?>(null) }
    var tries by remember(mail) { mutableIntStateOf(0) }
    // Load; again on "Erneut versuchen"; again by itself when the network is back – until it worked.
    LaunchedEffect(mail, tries, model.networkBack.intValue) {
        if (body == null) { loading = true; step = null; model.body(mail, step = { step = it }) { b, why -> body = b; problem = why; loading = false } }
    }
    val h = mail.header
    Box(Modifier.fillMaxSize().background(colors.background).statusBarEdge(colors.background)) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).verticalScroll(rememberScrollState())) {
            NavBar(model.backTitle(), model::back)
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.Top) {
                Avatar(h.from, h.fromAddress, 40.dp, model.contactPhotos)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row {
                        BasicText(h.from.ifBlank { h.fromAddress }, style = style(17f, 600, colors.blue), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).clickable(onClickLabel = tr("Absender")) { person = h.from to h.fromAddress })
                        BasicText(Dates.list(h.date), style = style(15f, 400, colors.secondary), modifier = Modifier.padding(start = 6.dp))
                    }
                    // Like Apple: every address its own tap target – „An:“ and „Kopie:“ each.
                    val singly = body?.singly
                    if (singly != null && h.to.size > 1) {
                        // A newsletter sent one by one (Olaf 07.10., card bc500c51): one line, the list behind „Details“.
                        var open by remember(mail) { mutableStateOf(false) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            BasicText(trn("Einzeln gesendet an {n} Person aus „{group}“", "Einzeln gesendet an {n} Personen aus „{group}“",
                                h.to.size, "group" to singly), style = style(15f, 400, colors.secondary), modifier = Modifier.weight(1f))
                            BasicText(if (open) tr("Ausblenden") else tr("Details"), style = style(15f, 400, colors.blue),
                                modifier = Modifier.padding(start = 6.dp).clickable(role = androidx.compose.ui.semantics.Role.Button) { open = !open })
                        }
                        if (open) RecipientLine(tr("An:"), h.to, model::knownName) { person = model.knownName(it) to it }
                    } else RecipientLine(tr("An:"), h.to, model::knownName) { person = model.knownName(it) to it }
                    if (h.cc.isNotEmpty()) RecipientLine(tr("Kopie:"), h.cc, model::knownName) { person = model.knownName(it) to it }
                }
            }
            // Protected headers: the real subject, not the outer „...“ (card 035f022c).
            BasicText((body?.subject ?: h.subject).ifBlank { tr("Kein Betreff") }, style = style(22f, 700, colors.label), modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(0.5.dp).background(colors.separator))
            // Blocked sender, mailing list: one calm line each (Apple's banners).
            body?.security?.takeIf { it.any || it.problem.isNotEmpty() }?.let { SecurityLine(it) }
            if (model.isBlocked(mail) && model.blockedMarked) Banner(tr("Dieser Absender ist blockiert."), tr("Freigeben")) { model.setBlocked(mail, false) }
            body?.takeIf { it.unsubscribe.isNotEmpty() && it.singly == null }?.let { b ->   // never on one's own newsletter record
                // Once done it says so and offers nothing more – no second unsubscribe by mistake (card d26956c4).
                if (model.isUnsubscribed(mail)) Banner(tr("Von dieser Liste abgemeldet."))
                else Banner(tr("Diese E-Mail kommt von einer Mailingliste."), tr("Abmelden")) { unsubscribeAsk = b }
            }
            val html = body?.html
            if (html != null) {
                // HTML: cleaned first (no scripts, no trackers, remote content held back), then the closed-off WebView.
                val remote = model.remoteAllowed(mail)
                // Olaf 07.10.: http pictures are asked for over https; those that are not there say so, clearly – and once the
                // failures have come in, the mail is shown again without them (no broken-picture sign, Michelle 07.10.).
                val insecure = remember(html, remote) { androidx.compose.runtime.mutableStateListOf<String>() }
                var dropped by remember(html, remote) { mutableStateOf(emptySet<String>()) }
                LaunchedEffect(insecure.size) { if (insecure.size > dropped.size) { kotlinx.coroutines.delay(800); dropped = insecure.toSet() } }
                val prepared = remember(html, remote, colors.dark, dropped) {
                    io.github.veritasx1.limail.mail.SafeHtml.prepare(html, remote, colors.dark, dropped)
                }
                RemoteBanner(prepared.blocked, prepared.trackers) { loadChoice = true }
                if (insecure.isNotEmpty()) Banner(trn("{n} Bild nicht geladen: unverschlüsselte Verbindung",
                    "{n} Bilder nicht geladen: unverschlüsselte Verbindung", insecure.size))
                MailWebView(prepared.html, remote, onLink = model::link, modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp),
                    onImageFailed = { url -> if (url in prepared.upgraded && url !in insecure) insecure += url })
            } else {
                val text = body?.text
                if (body?.raw == true) BasicText(tr("Diese E-Mail ist ungewöhnlich aufgebaut – hier ihr Text, so wie er ankam."),
                    style = style(13f, 400, colors.secondary), modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp))
                if (text == null && body != null) {
                    // Geladen, aber ohne Textteil (nur ein Anhang, z. B. ein DMARC-Bericht; card 65862a34): kein
                    // „Wird geladen“ – wie Apple nur die Anhänge, und gibt es keine, ein ruhiger Satz.
                    if (body?.attachments.isNullOrEmpty()) BasicText(tr("Diese E-Mail hat keinen Text."),
                        style = style(15f, 400, colors.secondary), modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp))
                } else if (text == null) {
                    // Never a dead end: what the phone already knows, why the rest is missing, and a way on.
                    if (mail.preview.isNotBlank()) BasicText(mail.preview, style = style(17f, 400, colors.label),
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp))
                    Column(Modifier.padding(16.dp).fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).background(colors.cell)
                        .padding(14.dp)) {
                        BasicText(if (loading) step ?: tr("Wird geladen …") else problem ?: tr("Wird geladen …"), style = style(15f, 400, colors.secondary))
                        if (!loading) BasicText(tr("Erneut versuchen"), style = style(17f, 600, colors.blue),
                            modifier = Modifier.padding(top = 10.dp).clickable { tries++ })
                    }
                } else PlainText(text.trim(), onLink = model::link)
            }
            body?.takeIf { it.attachments.isNotEmpty() }?.let { b ->
                // A big mail came text-first: the attachment is fetched now (then the whole mail is here).
                fun withBytes(i: Int, use: (ByteArray) -> Unit) {
                    b.bytes(i)?.let(use) ?: model.full(mail) { whole, why ->
                        if (whole != null) { body = whole; whole.bytes(i)?.let(use) } else model.problem.value = why
                    }
                }
                // A tap shows it right here (Anhang-Vorschau, card 48c46926) – like Quick Look; another app only on request.
                AttachmentList(b, onOpen = { i ->
                    withBytes(i) { bytes -> look = Triple(b.attachments[i], bytes, io.github.veritasx1.limail.Attachments.file(context, b.attachments[i], bytes)) }
                }, onShare = { i ->
                    withBytes(i) { bytes -> io.github.veritasx1.limail.Attachments.share(context, b.attachments[i], bytes) }
                })
            }
            Spacer(Modifier.height(endRoom(model, 96.dp)))
        }
        Toolbar(Modifier.align(Alignment.BottomCenter)) {
            // Account set to „Gelöschte E-Mails ins Archiv“: the button says and shows what it does (card f67644fd), like Apple.
            if (model.discardsToArchive(mail.account) && model.mailboxOf(mail, Mailbox.Role.TRASH) != mail.mailbox)
                ToolbarButton(Glyph.Archive, tr("Archivieren"), onClick = { model.requestTrash(mail) })
            else ToolbarButton(Glyph.Trash, tr("Papierkorb"), onClick = { model.requestTrash(mail) })
            ToolbarButton(Glyph.Move, tr("Bewegen"), onClick = { moving = true })
            ToolbarButton(Glyph.Reply, tr("Antworten"), onClick = { replyMenu = true })
            ToolbarButton(Glyph.Compose, tr("Neue E-Mail"), onClick = model::compose,
                    onLongClick = { model.draftsOpen.value = true }, longLabel = tr("Entwürfe"))
        }
        li.material.LiErscheinen(replyMenu, li.material.LiAuftrittArt.MENUE) { PopupMenu(listOfNotNull(
            tr("Antworten") to { model.reply(mail, body) },
            tr("Allen antworten") to { model.reply(mail, body, all = true) },
            tr("Weiterleiten") to { model.forward(mail, body) },
            tr("Termin erstellen") to { model.makeEvent(mail, body) },
            tr("Als Notiz teilen") to { model.shareAsNote(mail, body) },
            tr("Markieren …") to { flagSheet = true },
            if (mail.remindAt > 0) tr("Erinnerung entfernen") to { model.remind(mail, 0) } else tr("Erinnern …") to { remindSheet = true },
            (if (model.isWatched(mail)) tr("Nicht mehr benachrichtigen") else tr("Benachrichtige mich")) to { model.toggleWatch(mail) },
            (if (model.isMuted(mail)) tr("Stummschaltung aufheben") else tr("Stummschalten")) to { model.toggleMute(mail) },
            tr("Drucken") to { io.github.veritasx1.limail.ui.printMail(context, mail, body, model.remoteAllowed(mail)) },
            tr("Als ungelesen markieren") to { model.markUnread(mail) },
            (if (model.canArchive(mail)) tr("Archivieren") to { model.archive(mail) } else null),
            if (model.canJunk(mail)) (if (model.isJunk(mail)) tr("Kein Spam") else tr("In „Spam“ bewegen")) to { model.junk(mail) } else null,
            (if (model.isVip(mail)) tr("Von VIP entfernen") else tr("Zu VIP hinzufügen")) to { model.toggleVip(mail) },
            // Like Apple (Michelle 07.10., card 961b209e): from the open mail too, not only from the list's swipe menu.
            if (model.categoriesOn == true) tr("Absender:in kategorisieren …") to { categorySheet = true } else null,
            if (model.showSource) tr("Quelltext zeigen") to { sourceOpen = true } else null,
        )) { replyMenu = false } }
        li.material.LiErscheinen(sourceOpen) { SourceScreen(model.sourceOf(mail)) { sourceOpen = false } }
        li.material.LiErscheinen(look, li.material.LiAuftrittArt.ZOOM) { (attachment, bytes, file) ->   // zooms out of the attachment (card f97a1bd3)
            QuickLookScreen(file, attachment.type.lowercase(), attachment.name,
                onShare = { io.github.veritasx1.limail.Attachments.share(context, attachment, bytes) },
                onOpenOther = { io.github.veritasx1.limail.Attachments.open(context, attachment, bytes)?.let { model.problem.value = it } }) { look = null }
        }
        li.material.LiErscheinen(categorySheet) {
            val now = model.categoryOf(mail)
            ActionSheet(Category.entries.map { c -> model.categoryLabel(c) to { model.setCategory(mail, c) } },
                message = mail.header.from.ifBlank { mail.header.fromAddress }, checked = setOf(model.categoryLabel(now))) { categorySheet = false }
        }
        li.material.LiErscheinen(moving) { MoveSheet(model, mail) { moving = false } }
        li.material.LiErscheinen(person) { (name, address) ->
            val blocked = model.isBlockedAddress(address)
            val isSender = address.equals(h.fromAddress, ignoreCase = true)
            // Apple: „Absender blockieren“ for the sender, „Diesen Kontakt blockieren“ for anyone else.
            val blockLabel = when {
                blocked -> if (isSender) tr("Absender freigeben") else tr("Kontakt freigeben")
                isSender -> tr("Absender blockieren")
                else -> tr("Diesen Kontakt blockieren")
            }
            ActionSheet(listOfNotNull(
                tr("Neue E-Mail") to { model.link("mailto:$address") },
                (if (model.isVipAddress(address)) tr("Von VIP entfernen") else tr("Zu VIP hinzufügen")) to { model.toggleVipAddress(address, name) },
                tr("Kontakt anlegen") to {
                    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_INSERT)
                        .setType(android.provider.ContactsContract.Contacts.CONTENT_TYPE)
                        .putExtra(android.provider.ContactsContract.Intents.Insert.NAME, name)
                        .putExtra(android.provider.ContactsContract.Intents.Insert.EMAIL, address)) }
                },
                tr("Adresse kopieren") to {
                    context.getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText(name, address))
                },
                blockLabel to { model.setBlockedAddress(address, name, !blocked) },
            ), message = if (name.isNotBlank() && name != address) "$name\n$address" else address,
                destructive = if (blocked) emptySet() else setOf(blockLabel)) { person = null }
        }
        li.material.LiErscheinen(flagSheet) { FlagSheet(model, mail) { flagSheet = false } }
        li.material.LiErscheinen(remindSheet) { TimeSheet(tr("Erinnern"), onPick = { model.remind(mail, it) }) { remindSheet = false } }
        li.material.LiErscheinen(unsubscribeAsk) { b ->
            ActionSheet(listOf(tr("Von dieser Liste abmelden") to { model.unsubscribe(mail, b) }), message = model.unsubscribeWhat(b)) { unsubscribeAsk = null }
        }
        li.material.LiErscheinen(loadChoice) { ActionSheet(listOf(
            tr("Einmal laden") to { model.loadRemote(mail, always = false) },
            tr("Immer von {sender} laden", "sender" to h.from.ifBlank { h.fromAddress }) to { model.loadRemote(mail, always = true) },
        )) { loadChoice = false } }
        li.material.LiErscheinen(model.pendingLink.value) { url ->
            LinkSheet(url, onOpen = {
                runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
            }) { model.pendingLink.value = null }
        }
    }
}

/** "Nachricht bewegen": the account's mailboxes, the current one greyed out (card 8d6cb793). */
@Composable
fun MoveSheet(model: AppModel, mail: Stored, onPick: ((String) -> Unit)? = null, count: Int = 1, onClose: () -> Unit) = Elevated {
    val colors = palette()
    val boxes = model.store.mailboxes(mail.account).sortedWith(compareBy({ ROLE_ORDER.indexOf(it.role) }, { it.name.lowercase() }))
    Box(Modifier.fillMaxSize().liAbdunkeln(androidx.compose.ui.graphics.Color(0x33000000))) {
        Column(Modifier.liBlattFlaeche().fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).padding(top = 10.dp)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)).background(colors.grouped)) {
            Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                BasicText(tr("Abbrechen"), style = style(17f, 400, colors.blue),
                    modifier = Modifier.align(Alignment.CenterStart).clickable(onClick = onClose).padding(vertical = 10.dp))
                // Like Apple: „115 Nachrichten bewegen“ when several are chosen (card 5a769cc0).
                BasicText(if (count > 1) trn("{n} Nachricht bewegen", "{n} Nachrichten bewegen", count) else tr("Nachricht bewegen"),
                    style = style(17f, 600, colors.label))
            }
            fun pick(name: String) { onClose(); model.rememberTarget(name); onPick?.invoke(name) ?: model.moveTo(mail, name) }
            Column(Modifier.verticalScroll(rememberScrollState())) {
                // Like Apple (Michelle 07.10., card 8d6cb793): the mailboxes used last on top; the one it is in shown, but grey.
                val recent = model.recentTargets().mapNotNull { name -> boxes.firstOrNull { it.name == name && it.name != mail.mailbox } }.take(3)
                if (recent.isNotEmpty()) Section(tr("Zuletzt benutzt")) {
                    recent.forEachIndexed { i, box ->
                        ListRow(mailboxTitle(box), roleGlyph(box.role), chevron = false, divider = i < recent.lastIndex) { pick(box.name) }
                    }
                }
                Section(model.accounts().firstOrNull { it.id == mail.account }?.label) {
                    boxes.forEachIndexed { i, box ->
                        val here = box.name == mail.mailbox
                        ListRow(mailboxTitle(box), roleGlyph(box.role), glyphColor = if (here) colors.tertiary else null, chevron = false, dimmed = here,
                            divider = i < boxes.lastIndex, onClick = if (here) null else ({ pick(box.name) }))
                    }
                }
            }
        }
    }
}

/**
 * A menu like iOS 27 (card f97a1bd3): it grows out of the button that was tapped and shrinks back into it; nothing
 * darkens behind it, a tap beside it closes it. Same choices as [ActionSheet]; shown inside
 * `LiErscheinen(…, LiAuftrittArt.MENUE)`.
 */
@Composable
fun PopupMenu(actions: List<Pair<String, () -> Unit>>, destructive: Set<String> = emptySet(), checked: Set<String>? = null,
              onClose: () -> Unit) = Elevated {
    val colors = palette()
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
    li.material.LiMenueHintergrund(onClose) {
        li.material.LiMenueAmKnopf {
            Column(Modifier.liMenueFlaeche().width(250.dp)
                .shadow(24.dp, shape, ambientColor = androidx.compose.ui.graphics.Color(0x33000000), spotColor = androidx.compose.ui.graphics.Color(0x33000000))
                .clip(shape).background(colors.material).clickable(enabled = false) {}.verticalScroll(rememberScrollState())) {
                actions.forEachIndexed { i, (label, action) ->
                    if (i > 0) Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.separator))
                    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable { onClose(); action() }
                        .semantics { if (checked != null) selected = label in checked }.padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (checked != null) Box(Modifier.width(26.dp)) { if (label in checked) GlyphIcon(Glyph.Check, colors.label, 16.dp) }
                        BasicText(label, style = style(17f, 400, if (label in destructive) colors.red else colors.label))
                    }
                }
            }
        }
    }
}

/** A short choice from the bottom, like iOS (the reply button's menu). */
@Composable
fun ActionSheet(actions: List<Pair<String, () -> Unit>>, message: String? = null, destructive: Set<String> = emptySet(),
                /** Choices that are on: a check symbol in its own column on the left, text left-aligned – like an iOS menu (card 152271eb). */
                checked: Set<String>? = null, onClose: () -> Unit) = Elevated {
    val colors = palette()
    Box(Modifier.fillMaxSize().liAbdunkeln(androidx.compose.ui.graphics.Color(0x66000000)).clickable(onClick = onClose),
        contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.liBlattFlaeche().windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(WindowInsets.navigationBars).padding(10.dp).fillMaxWidth()) {
            // Many choices on a small screen: the list scrolls, "Abbrechen" stays.
            Column(Modifier.weight(1f, fill = false).fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).background(colors.cell)
                .verticalScroll(rememberScrollState())) {
                // Apple's action sheet message: what the choice will do, small and grey above it.
                if (message != null) {
                    BasicText(message, style = style(13f, 400, colors.secondary).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp))
                    Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.separator))
                }
                actions.forEachIndexed { i, (label, action) ->
                    if (i > 0) Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.separator))
                    if (checked != null) Row(Modifier.fillMaxWidth().height(52.dp).clickable { onClose(); action() }
                        .semantics { selected = label in checked }.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(28.dp)) { if (label in checked) GlyphIcon(Glyph.Check, colors.label, 18.dp) }
                        BasicText(label, style = style(17f, 400, if (label in destructive) colors.red else colors.label))
                    } else Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { onClose(); action() }
                        .padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                        // A long one (an address in it, card 1f5af778) wraps centred with room at the sides, never left-aligned.
                        BasicText(label, style = style(20f, 400, if (label in destructive) colors.red else colors.blue)   // HIG: destructive in red
                            .copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(56.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).background(colors.cell)
                .clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                BasicText(tr("Abbrechen"), style = style(20f, 600, colors.blue))
            }
        }
    }
}

fun initials(name: String): String = name.split(Regex("[\\s@._-]+")).filter { it.isNotEmpty() && it[0].isLetter() }
    .take(2).joinToString("") { it.first().uppercase() }.ifEmpty { "?" }

/** iPhone 27 (Michelle 25.10.): „Alle auswählen“ + Löschen im Papierkorb – a dialog, Abbrechen | red „Alle löschen“. */
@Composable
fun EraseAllDialog(onCancel: () -> Unit, onErase: () -> Unit) {
    val colors = palette()
    Box(Modifier.fillMaxSize().liAbdunkeln(androidx.compose.ui.graphics.Color(0x66000000)), contentAlignment = Alignment.Center) {
        Column(Modifier.liDialogFlaeche().padding(36.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.cell)) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 16.dp)) {
                BasicText(tr("Möchtest du wirklich sämtliche E-Mails im Postfach löschen?"),
                    style = style(17f, 600, colors.label).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center), modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                BasicText(tr("Diese E-Mails werden von all deinen Geräten gelöscht."),
                    style = style(13f, 400, colors.label).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center), modifier = Modifier.fillMaxWidth())
            }
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.separator))
            Row(Modifier.fillMaxWidth().height(44.dp)) {
                Box(Modifier.weight(1f).fillMaxHeight().clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onCancel), contentAlignment = Alignment.Center) {
                    BasicText(tr("Abbrechen"), style = style(17f, 400, colors.blue))
                }
                Box(Modifier.width(0.5.dp).fillMaxHeight().background(colors.separator))
                Box(Modifier.weight(1f).fillMaxHeight().clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onErase), contentAlignment = Alignment.Center) {
                    BasicText(tr("Alle löschen"), style = style(17f, 600, colors.red))
                }
            }
        }
    }
}
