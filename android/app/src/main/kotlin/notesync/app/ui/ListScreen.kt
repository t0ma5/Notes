package notesync.app.ui

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import notesync.app.NotesApp
import notesync.app.R
import notesync.app.data.CHECKLIST
import notesync.app.data.COUNTER
import notesync.app.data.Notes
import notesync.app.data.Record
import notesync.app.data.ShortRow
import notesync.app.data.TEXT
import notesync.app.data.doneLike
import notesync.app.data.firstLines
import notesync.app.data.linesWith
import notesync.app.data.marksIn
import notesync.app.data.searchWords

private const val PINNED_ROWS = 12
private const val MAX_REMINDERS = 3
private val PreviewHeight = 180.dp
private val TileGap = 14.dp
private val LineStart = Regex("""^[#>\-*\s]+""")

@Composable
fun ListScreen(
    notes: Notes,
    showing: Showing,
    gridState: LazyGridState,
    messages: Messages,
    files: BackupFiles,
    // Copied images, into a new note
    onPaste: () -> Unit,
    syncState: String?,
    // Null without a server
    onSync: (() -> Unit)?,
    isSyncing: Boolean,
    onAddShared: () -> Unit,
    onSettings: () -> Unit,
    startSearch: Boolean,
    onSearching: () -> Unit,
    now: Long,
    onOpen: (id: String, isNew: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    var place by showing::place
    var words by showing::words
    val inBin = place == Place.BIN
    val inArchive = place == Place.ARCHIVE
    val inList = place == Place.LIST
    var toDelete by remember { mutableStateOf<List<String>>(emptyList()) }
    // The notes that are selected, or null while none can be
    var selected by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var askTags by rememberSaveable { mutableStateOf(false) }
    var editTag by rememberSaveable { mutableStateOf(false) }
    val tags = notes.tags()
    val tag = tags.find { it.equals(showing.tag, ignoreCase = true) }?.takeIf { inList }
    LaunchedEffect(inList, tag) {
        // The last note with it lost it. It must not filter again by itself when some note gets it later.
        if (inList && tag == null) {
            showing.tag = null
        }
        if (tag == null) {
            editTag = false
        }
    }
    LaunchedEffect(startSearch) {
        if (startSearch) {
            place = Place.LIST
            selected = null
            askTags = false
            editTag = false
            words = ""
            onSearching()
        }
    }
    val searched = remember(words) { searchWords(words.orEmpty()) }
    val shown = (if (inBin) notes.bin() else if (inArchive) notes.archive() else if (searched.isEmpty()) notes.list() else notes.all())
        .filter { (tag == null || notes.hasTag(it, tag)) && notes.matches(it, searched) }
        .associateBy { it.id }
    val reorder = rememberReorder(gridState)
    val order = reorder.order?.filter { it in shown }.orEmpty()
    // While dragging only the group that is dragged is in the new order
    val ids = if (order.isEmpty()) shown.keys.toList() else shown.keys.filter { it !in order }.let { rest ->
        if (shown[order.first()]?.flag("pinned") == true) order + rest else rest + order
    }

    // Only those that a search or a tag doesn't hide, so nothing is changed unseen
    val chosen = selected?.filter { it in shown }

    BackHandler(!inList || words != null || selected != null) {
        if (selected != null) selected = null else if (words != null) words = null else place = Place.LIST
    }

    Column(Modifier.fillMaxSize().statusBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        TopRow {
            val search = words
            if (chosen != null) {
                val pinned = chosen.isNotEmpty() && chosen.all { shown.getValue(it).flag("pinned") }
                val archived = chosen.isNotEmpty() && chosen.all { shown.getValue(it).flag("archived") }
                IconAction(R.drawable.ic_close, stringResource(R.string.stop_selecting), { selected = null }, Modifier.padding(start = 6.dp))
                Caps(stringResource(R.string.selected_count, chosen.size), Modifier.weight(1f).padding(start = 6.dp).semantics { liveRegion = LiveRegionMode.Polite }, MaterialTheme.typography.labelLarge)
                if (chosen.isNotEmpty()) {
                    val delete = {
                        notes.update(chosen, "trashed" to System.currentTimeMillis())
                        selected = null
                        messages.show(resources.getQuantityString(R.plurals.notes_to_bin, chosen.size, chosen.size)) { notes.update(chosen, "trashed" to 0) }
                    }
                    Box(Modifier.clickable(role = Role.Button, onClick = delete).heightIn(min = 48.dp).padding(horizontal = 12.dp), Alignment.Center) {
                        Caps(stringResource(R.string.delete), color = MaterialTheme.colorScheme.onSurface)
                    }
                }
                MenuAction(R.drawable.ic_more, stringResource(R.string.menu)) {
                    listOfNotNull(
                        Choice(R.string.select_all) { selected = ids },
                        Choice(if (pinned) R.string.unpin else R.string.pin) {
                            notes.update(chosen, "pinned" to !pinned)
                            selected = null
                        }.takeIf { chosen.isNotEmpty() && !inArchive },
                        Choice(if (archived) R.string.unarchive else R.string.archive) {
                            // Only those that change, or "Undo" would change the others
                            setArchived(notes, chosen.filter { shown.getValue(it).flag("archived") == archived }, !archived, messages, resources)
                            selected = null
                        }.takeIf { chosen.isNotEmpty() },
                        Choice(R.string.add_tags) { askTags = true }.takeIf { chosen.isNotEmpty() },
                    )
                }
            } else if (search != null) {
                val focus = remember { FocusRequester() }
                // Back from a note, the keyboard would cover what was found
                LaunchedEffect(search.isEmpty()) { if (search.isEmpty()) focus.requestFocus() }
                PlainField(
                    search, { words = it }, stringResource(R.string.search), Modifier.weight(1f).padding(start = SidePadding).focusRequester(focus),
                    stringResource(R.string.search), singleLine = true, keyboard = KeyboardOptions(imeAction = ImeAction.Search),
                )
                IconAction(R.drawable.ic_close, stringResource(R.string.close_search), { words = null })
            } else {
                if (!inList) {
                    IconAction(R.drawable.ic_back, stringResource(R.string.back), { place = Place.LIST }, Modifier.padding(start = 6.dp))
                }
                Caps(
                    stringResource(if (inBin) R.string.bin else if (inArchive) R.string.archive else R.string.notes),
                    Modifier.padding(start = if (inList) SidePadding else 6.dp, end = 12.dp).semantics { heading() },
                    MaterialTheme.typography.labelLarge,
                )
                Caps(syncState.orEmpty(), Modifier.weight(1f), MaterialTheme.typography.labelSmall, MaterialTheme.colorScheme.onSurfaceVariant)
                IconAction(R.drawable.ic_search, stringResource(R.string.search), { words = "" })
                if (inList) {
                    if (onSync != null) {
                        SyncAction(isSyncing, onSync)
                    }
                    MenuAction(R.drawable.ic_add, stringResource(R.string.new_note)) {
                        listOf(R.string.text_note to TEXT, R.string.checklist to CHECKLIST, R.string.counter to COUNTER).map { (name, type) ->
                            Choice(name) { onOpen(notes.addNote(type, tag), true) }
                        } + listOfNotNull(Choice(R.string.paste_image, divider = true, action = onPaste).takeIf { context.hasCopiedImage() })
                    }
                }
                // Nothing to choose in an empty archive
                if (!inArchive || ids.isNotEmpty()) MenuAction(R.drawable.ic_more, stringResource(R.string.menu)) {
                    if (inArchive) {
                        listOf(Choice(R.string.select_notes) { selected = emptyList() })
                    } else if (inBin) {
                        listOf(Choice(R.string.empty_bin) { toDelete = notes.bin().map { it.id } })
                    } else {
                        listOfNotNull(
                            Choice(R.string.select_notes) { selected = emptyList() }.takeIf { ids.size > 1 },
                            Choice(R.string.edit_tag) { editTag = true }.takeIf { tag != null },
                            Choice(R.string.archive) { place = Place.ARCHIVE },
                            Choice(R.string.bin) { place = Place.BIN },
                            Choice(R.string.add_shared, action = onAddShared),
                            Choice(R.string.settings, action = onSettings),
                        )
                    }
                }
            }
        }
        if (tags.isNotEmpty() && inList) {
            Tags(tags, tag) { showing.tag = it }
        }
        if (inList) {
            // The others come up once these are done. Also for a note in the archive: somebody asked for it.
            for (note in notes.all().filter { it.number("remind") in 1..now }.sortedBy { it.number("remind") }.take(MAX_REMINDERS)) {
                Reminder(notes, note, messages) { onOpen(note.id, false) }
            }
        }
        if (ids.isEmpty()) {
            val isStart = inList && words.isNullOrBlank()
            Empty(
                stringResource(if (isStart) R.string.no_notes else if (!words.isNullOrBlank()) R.string.nothing_found else if (inArchive) R.string.archive_empty else R.string.bin_empty),
                if (isStart) ({ onOpen(notes.addNote(CHECKLIST, null), true) }) else null,
                files.open,
            )
            return@Column
        }
        // Two columns. Not in the bin, where each note has buttons, and not while searching, where what was found is shown.
        val hasTiles = (context.applicationContext as NotesApp).tiles && !inBin && searched.isEmpty()
        val tiles = if (hasTiles) ids.filter { inArchive || !shown.getValue(it).flag("pinned") } else emptyList()
        val sides = tiles.withIndex().associate { (i, id) -> id to if (i % 2 == 0) Side.LEFT else Side.RIGHT }
        val tileHeight = tileHeight()
        LazyVerticalGrid(
            GridCells.Fixed(2),
            Modifier.page().weight(1f),
            gridState,
            contentPadding = PaddingValues(bottom = 32.dp + WindowInsets.navigationBars.union(WindowInsets.ime).asPaddingValues().calculateBottomPadding()),
        ) {
            items(ids, { it }, { GridItemSpan(if (it in sides) 1 else maxLineSpan) }) { id ->
                val note = shown.getValue(id)
                val group = shown.values.filter { it.flag("pinned") == note.flag("pinned") }.map { it.id }
                val moved = Modifier.movedBy(reorder, id).background(MaterialTheme.colorScheme.background)
                val side = sides[id]
                val line = MaterialTheme.colorScheme.outlineVariant
                val tile = if (side == null) Modifier else Modifier.height(tileHeight)
                // Between the columns
                val between = if (side != Side.LEFT) Modifier else Modifier.drawBehind {
                    val width = 1.dp.toPx()
                    drawRect(line, Offset(size.width - width, 0f), Size(width, size.height))
                }
                Column((if (reorder.dragged == id) moved else moved.animateItem()).fillMaxWidth().then(tile).then(between)) {
                    HorizontalDivider(Modifier.padding(start = if (side == Side.RIGHT) 0.dp else SidePadding, end = if (side == Side.LEFT) 0.dp else SidePadding), color = line)
                    if (inBin) {
                        BinEntry(notes, note, searched, { notes.update(id, "trashed" to 0, "archived" to false) }, { toDelete = listOf(id) })
                    } else {
                        // Moving among notes that a search or a tag hides would put it in unexpected places
                        val canMove = inList && tag == null && words.isNullOrBlank() && chosen == null
                        Entry(notes, note, searched, reorder, group, canMove, chosen?.contains(id), inArchive, side, messages) {
                            if (chosen == null) onOpen(id, false) else selected = if (id in chosen) chosen - id else chosen + id
                        }
                    }
                }
            }
        }
    }

    if (askTags && chosen != null) {
        TagsBox({ askTags = false }) {
            notes.addTags(chosen, it)
            askTags = false
            selected = null
            messages.show(resources.getString(R.string.tags_added))
        }
    }
    if (editTag && tag != null) {
        EditTagBox(tag, notes.countTag(tag), { editTag = false }) { name ->
            editTag = false
            val renamed = notes.renameTag(tag, name)
            val kept = if (renamed.left > 0) resources.getQuantityString(R.plurals.tag_kept, renamed.left, renamed.left) else null
            if (renamed.changed == 0) {
                messages.show(kept ?: resources.getString(R.string.nothing_changed))
            } else {
                showing.tag = name.ifEmpty { null }
                val text = resources.getQuantityString(if (name.isEmpty()) R.plurals.tag_removed else R.plurals.tag_renamed, renamed.changed, renamed.changed)
                messages.show(listOfNotNull(text, kept).joinToString(". ")) {
                    renamed.undo()
                    // Unless another one was chosen meanwhile
                    if (showing.tag.orEmpty().equals(name, ignoreCase = true)) {
                        showing.tag = tag
                    }
                }
            }
        }
    }
    if (toDelete.isNotEmpty()) {
        val extra = if (toDelete.any(notes::isShared)) stringResource(R.string.shared_stays) else ""
        DeleteQuestion(R.plurals.delete_many, toDelete.size, { toDelete = emptyList() }, extra) {
            notes.delete(toDelete)
            // It may offer to undo what is gone now
            messages.clear()
            toDelete = emptyList()
        }
    }
}

private enum class Side { LEFT, RIGHT }

// All tiles are equally high: two lines for the name, three for the text and one below them, at any size of the text
@Composable
private fun tileHeight(): Dp {
    val type = MaterialTheme.typography
    return with(LocalDensity.current) {
        val lines = type.titleMedium.lineHeight.toPx() * 2 + type.bodySmall.lineHeight.toPx() * 3 + type.labelSmall.lineHeight.toPx()
        // The line on top, the space inside, and what is between its parts
        lines.toDp() + 1.dp + 24.dp + 8.dp
    }
}

// Turns as long as it takes
@Composable
private fun SyncAction(isSyncing: Boolean, onSync: () -> Unit) {
    val angle = if (isSyncing) {
        rememberInfiniteTransition().animateFloat(0f, 360f, infiniteRepeatable(tween(1000, easing = LinearEasing)))
    } else {
        null
    }
    val syncing = stringResource(R.string.syncing)
    IconAction(
        R.drawable.ic_sync, stringResource(R.string.sync_now), onSync,
        Modifier.graphicsLayer { rotationZ = angle?.value ?: 0f }.semantics { if (isSyncing) stateDescription = syncing },
    )
}

enum class Place { LIST, ARCHIVE, BIN }

// What the list shows. Kept outside of it, so that a note leads back to the same place, search and tag.
// words: null = not searching
class Showing(place: Place = Place.LIST, words: String? = null, tag: String? = null) {
    var place by mutableStateOf(place)
    var words by mutableStateOf(words)
    var tag by mutableStateOf(tag)

    // For what comes from outside of the app
    fun reset() {
        place = Place.LIST
        words = null
        tag = null
    }

    companion object {
        val Saver = listSaver<Showing, Any?>({ listOf(it.place, it.words, it.tag) }) { (place, words, tag) -> Showing(place as Place, words as String?, tag as String?) }
    }
}

fun setArchived(notes: Notes, ids: List<String>, archived: Boolean, messages: Messages, resources: Resources) {
    notes.update(ids, "archived" to archived)
    val text = if (archived) resources.getQuantityString(R.plurals.notes_archived, ids.size, ids.size) else resources.getString(R.string.back_in_list)
    messages.show(text) { notes.update(ids, "archived" to !archived) }
}

@Composable
private fun Tags(tags: List<String>, chosen: String?, onChoose: (String?) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.page().horizontalScroll(rememberScrollState()).padding(horizontal = SidePadding - 8.dp)) {
        for (tag in listOf(null) + tags) {
            val isOn = tag == chosen
            val requester = remember { BringIntoViewRequester() }
            LaunchedEffect(tag, isOn) {
                // Back from a note, the row starts at its beginning again. It has its place after the next frame.
                if (isOn) {
                    withFrameNanos {}
                    requester.bringIntoView()
                }
            }
            Box(
                Modifier.bringIntoViewRequester(requester).selectable(isOn, role = Role.Tab) { onChoose(tag) }.heightIn(min = 48.dp).padding(horizontal = 8.dp),
                Alignment.Center,
            ) {
                Caps(tag ?: stringResource(R.string.all), Modifier.lineBelow(isOn), color = if (isOn) colors.onSurface else colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun Empty(text: String, onNew: (() -> Unit)?, onImport: () -> Unit) {
    Column(
        Modifier.page().padding(SidePadding).padding(top = 140.dp),
        Arrangement.spacedBy(24.dp),
        Alignment.CenterHorizontally,
    ) {
        Caps(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (onNew != null) {
            // Below each other with large text
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LineButton(stringResource(R.string.new_checklist), onNew, strong = true)
                LineButton(stringResource(R.string.import_short), onImport)
            }
        }
    }
}

// Without a title the first words of the note stand in
fun nameOf(notes: Notes, note: Record): String = note.text("title")
    .ifEmpty { note.text("body").trim().lineSequence().first().replace(LineStart, "").take(80) }
    .ifEmpty { notes.rows(note.id).firstOrNull()?.text("text").orEmpty() }

@Composable
private fun NameLine(notes: Notes, note: Record, searched: List<String>, inArchive: Boolean = false) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Name(notes, note, searched, Modifier.weight(1f))
        Info(notes, note, inArchive)
    }
}

@Composable
private fun Name(notes: Notes, note: Record, searched: List<String>, modifier: Modifier = Modifier) {
    val name = nameOf(notes, note)
    val hasImages = notes.imagesOf(note.id).isNotEmpty()
    Text(
        if (name.isEmpty()) AnnotatedString(stringResource(if (hasImages) R.string.image else R.string.untitled)) else marked(name, searched),
        modifier,
        // Quiet around what was found in it, or that would look like the rest
        if (name.isEmpty() && !hasImages || marksIn(name, searched).isNotEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
private fun Info(notes: Notes, note: Record, inArchive: Boolean, maxLines: Int = Int.MAX_VALUE) {
    val rows = notes.rows(note.id)
    val open = rows.count { !it.flag("done") }
    val images = notes.imagesOf(note.id).size
    val remind = note.number("remind").takeIf { it > System.currentTimeMillis() }?.let { formatTime(it) }
    val info = listOfNotNull(
        if (note.flag("archived") && !inArchive) stringResource(R.string.archived) else null,
        if (notes.isShared(note.id)) stringResource(R.string.shared) else null,
        remind,
        if (images > 0) pluralStringResource(R.plurals.images, images, images) else null,
        if (note.text("type") != CHECKLIST || rows.isEmpty()) null else if (open == 0) stringResource(R.string.done) else stringResource(R.string.open_count, open),
    )
    if (info.isNotEmpty()) {
        Caps(info.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = maxLines)
    }
}

// Below the name in a tile: its first lines, or an image when there are none
@Composable
private fun FirstLines(notes: Notes, note: Record, modifier: Modifier) {
    val rows = notes.rows(note.id)
    val image = notes.imagesOf(note.id).firstOrNull()
    val lines = remember(note, rows) {
        firstLines(note.text("type"), note.text("title"), note.text("body"), rows.map { ShortRow(it.text("text"), it.flag("done"), it.number("count")) })
    }
    if (lines.isEmpty() && image != null) {
        SmallImage(notes, image, modifier.fillMaxWidth())
    } else {
        Text(lines.joinToString("\n"), modifier.fillMaxWidth(), MaterialTheme.colorScheme.onSurfaceVariant, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
    }
}

// The words of the search stand out: bright and stronger, in a text that is quiet
@Composable
private fun marked(text: String, searched: List<String>): AnnotatedString {
    val color = MaterialTheme.colorScheme.onSurface
    return remember(text, searched, color) {
        buildAnnotatedString {
            append(text)
            for ((start, end) in marksIn(text, searched)) {
                addStyle(SpanStyle(color, fontWeight = FontWeight.Medium), start, end)
            }
        }
    }
}

// Where the words of the search are in a note, besides its name
@Composable
private fun Hits(notes: Notes, note: Record, searched: List<String>) {
    val name = nameOf(notes, note)
    val rows = notes.rows(note.id)
    val found = remember(note, rows, searched) {
        linesWith(note.text("body").split('\n') + rows.map { it.text("text") } + note.list("tags").map { "#$it" }, searched).filter { it != name }
    }
    for (line in found) {
        Text(
            marked(line, searched), Modifier.padding(top = 4.dp), MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
        )
    }
}

// isSelected: null while notes can't be selected. side: null for one over the whole width, otherwise it is a tile.
@Composable
private fun Entry(notes: Notes, note: Record, searched: List<String>, reorder: Reorder, group: List<String>, canMove: Boolean, isSelected: Boolean?, inArchive: Boolean, side: Side?, messages: Messages, onOpen: () -> Unit) {
    val resources = LocalResources.current
    val id = note.id
    val moveToBin = {
        notes.update(id, "trashed" to System.currentTimeMillis())
        messages.show(resources.getString(R.string.moved_to_bin)) { notes.update(id, "trashed" to 0) }
    }
    val index = group.indexOf(id)
    fun swapped(with: Int) = group.toMutableList().apply { add(with, removeAt(index)) }
    // Dragging and swiping, for those who can't do either
    val actions = listOfNotNull(
        CustomAccessibilityAction(stringResource(R.string.delete)) { moveToBin(); true },
        if (canMove && index > 0) CustomAccessibilityAction(stringResource(R.string.move_up)) { notes.moveTo(id, swapped(index - 1)); true } else null,
        if (canMove && index < group.lastIndex) CustomAccessibilityAction(stringResource(R.string.move_down)) { notes.moveTo(id, swapped(index + 1)); true } else null,
    )
    val drag = if (canMove) Modifier.dragToMove(reorder, id, group, longPress = true) { notes.moveTo(id, it) } else Modifier
    val react = if (isSelected == null) Modifier.clickable(onClick = onOpen) else Modifier.toggleable(isSelected, role = Role.Checkbox) { onOpen() }
    Row(
        Modifier
            .swipeAway(reorder.dragged == null && isSelected == null, moveToBin)
            .then(react)
            .then(drag)
            .semantics { if (isSelected == null) customActions = actions }
            .fillMaxWidth()
            .then(
                if (side == null) {
                    Modifier.padding(horizontal = SidePadding, vertical = 14.dp)
                } else {
                    Modifier.fillMaxHeight().padding(start = if (side == Side.LEFT) SidePadding else TileGap, end = if (side == Side.LEFT) TileGap else SidePadding).padding(vertical = 12.dp)
                },
            ),
        Arrangement.spacedBy(if (side == null) 14.dp else 10.dp),
    ) {
        if (isSelected != null) {
            Square(isSelected, Modifier.padding(top = 3.dp))
        }
        if (side != null) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                Name(notes, note, searched)
                FirstLines(notes, note, Modifier.weight(1f))
                Info(notes, note, inArchive, maxLines = 1)
            }
        } else Column(Modifier.weight(1f)) {
            NameLine(notes, note, searched, inArchive)
            if (searched.isNotEmpty()) {
                Hits(notes, note, searched)
            } else if (note.flag("pinned") && isSelected == null && !inArchive) {
                PinnedContent(notes, note)
            }
        }
    }
}

@Composable
private fun PinnedContent(notes: Notes, note: Record) {
    val editable = !note.flag("readOnly")
    if (note.text("type") == TEXT) {
        if (note.text("title").isNotEmpty() && note.text("body").isNotBlank()) {
            val background = MaterialTheme.colorScheme.background
            // Fades out when there is more
            val fade = Modifier.drawWithContent {
                drawContent()
                if (size.height >= PreviewHeight.toPx() - 1) {
                    drawRect(Brush.verticalGradient(listOf(Color.Transparent, background), size.height * 0.6f, size.height))
                }
            }
            MarkdownView(note.text("body").take(2000), Modifier.padding(top = 8.dp).then(fade).heightIn(max = PreviewHeight).clipToBounds(), MaterialTheme.typography.bodyMedium, notes.ticker(note).takeIf { editable })
        }
        return
    }
    val isCounter = note.text("type") == COUNTER
    for (row in notes.rows(note.id).filter { isCounter || !it.flag("done") }.take(PINNED_ROWS)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!isCounter) {
                CheckSquare(row, { notes.update(row.id, "done" to it) }, editable)
            }
            Text(row.text("text"), Modifier.weight(1f).padding(vertical = 6.dp), style = MaterialTheme.typography.bodyLarge)
            if (isCounter) {
                CounterButtons(row, { notes.update(row.id, "count" to it) }, editable)
            }
        }
    }
    if (editable) {
        AddField(notes, note.id, Modifier.fillMaxWidth())
    }
}

// Every line becomes a row, and the keyboard stays for the next one. Below it is what is done and may be meant: a tap
// brings it back instead of having it there twice.
@Composable
fun AddField(notes: Notes, noteId: String, modifier: Modifier = Modifier, text: String? = null, onText: ((String) -> Unit)? = null) {
    val drafts = LocalDrafts.current
    val value = text ?: drafts[noteId].orEmpty()
    val change: (String) -> Unit = onText ?: { if (it.isEmpty()) drafts.remove(noteId) else drafts[noteId] = it }
    val isList = notes.get(noteId)?.text("type") == CHECKLIST
    val rows = notes.rows(noteId)
    val offered = remember(rows, value, isList) {
        val (done, open) = rows.partition { it.flag("done") }
        if (isList) doneLike(done.map { it.text("text") }, open.map { it.text("text") }, value).map(done::get) else emptyList()
    }
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(offered) {
        // Or the keyboard would cover it. It has its place after the next frame.
        if (offered.isNotEmpty()) {
            withFrameNanos {}
            requester.bringIntoView()
        }
    }
    Column(modifier.bringIntoViewRequester(requester)) {
        NewRowField(value, change) { notes.addRows(noteId, it) }
        for (row in offered) {
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) {
                    notes.update(row.id, "done" to false)
                    change("")
                }.semantics { liveRegion = LiveRegionMode.Polite }.heightIn(min = 48.dp),
                Arrangement.spacedBy(16.dp),
                Alignment.CenterVertically,
            ) {
                Text(row.text("text"), Modifier.weight(1f), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                Caps(stringResource(R.string.bring_back), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun NewRowField(value: String, change: (String) -> Unit, add: (String) -> Unit) {
    PlainField(
        value,
        {
            if ('\n' in it) {
                add(it)
                change("")
            } else {
                change(it)
            }
        },
        stringResource(R.string.add_row),
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        stringResource(R.string.add),
        keyboard = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
        actions = KeyboardActions {
            add(value)
            change("")
        },
    )
}

@Composable
private fun BinEntry(notes: Notes, note: Record, searched: List<String>, onRestore: () -> Unit, onDelete: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = SidePadding, vertical = 14.dp)) {
        NameLine(notes, note, searched)
        if (searched.isNotEmpty()) {
            Hits(notes, note, searched)
        }
        Row(Modifier.padding(top = 12.dp), Arrangement.spacedBy(8.dp)) {
            LineButton(stringResource(R.string.restore), onRestore)
            LineButton(stringResource(R.string.delete), onDelete, danger = true)
            Spacer(Modifier)
        }
    }
}
