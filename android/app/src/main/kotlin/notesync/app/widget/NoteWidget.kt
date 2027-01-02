// A note on the home screen: see-through, with rows that can be ticked there
package notesync.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.text.SpannableString
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.widget.RemoteViewsCompat
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import notesync.app.MainActivity
import notesync.app.NotesApp
import notesync.app.OPEN_NOTE
import notesync.app.R
import notesync.app.data.Block
import notesync.app.data.CHECKLIST
import notesync.app.data.COUNTER
import notesync.app.data.Inline
import notesync.app.data.Notes
import notesync.app.data.Record
import notesync.app.data.TEXT
import notesync.app.data.parseMarkdown

internal const val TICK = "notesync.app.TICK"
internal const val ROW = "row"
private const val MAX_ROWS = 100
private const val MAX_CHARS = 4000
// Android stops a widget that works longer than about 10 seconds
private const val SYNC_TIME = 8_000L

// How much of the wallpaper shows through
enum class Look(@param:StringRes val label: Int, @param:DrawableRes val background: Int) {
    CLEAR(R.string.look_clear, R.drawable.widget_clear),
    GLASS(R.string.look_glass, R.drawable.widget_glass),
    DARK(R.string.look_dark, R.drawable.widget_dark),
}

// Of the title and the text, in sp
enum class TextSize(@param:StringRes val label: Int, val sp: Float) {
    SMALL(R.string.size_small, 14f),
    NORMAL(R.string.size_normal, 17f),
    LARGE(R.string.size_large, 21f),
}

// Which note each widget shows, and how
class WidgetSettings(context: Context) {
    private val stored = context.getSharedPreferences("widgets", Context.MODE_PRIVATE)

    fun note(widget: Int): String? = stored.getString("note-$widget", null)
    fun look(widget: Int): Look = Look.entries.find { it.name == stored.getString("look-$widget", null) } ?: Look.CLEAR
    fun showsTitle(widget: Int): Boolean = stored.getBoolean("title-$widget", true)
    fun size(widget: Int): TextSize = TextSize.entries.find { it.name == stored.getString("size-$widget", null) } ?: TextSize.NORMAL
    fun save(widget: Int, note: String, look: Look, showsTitle: Boolean = true, size: TextSize = TextSize.NORMAL) =
        stored.edit().putString("note-$widget", note).putString("look-$widget", look.name).putBoolean("title-$widget", showsTitle).putString("size-$widget", size.name).apply()
    fun forget(widget: Int) = stored.edit().remove("note-$widget").remove("look-$widget").remove("title-$widget").remove("size-$widget").apply()

    // Null when none was chosen yet, or it is gone
    fun shownNote(notes: Notes, widget: Int): Record? = note(widget)?.let(notes::current)?.let(notes::get)?.takeIf { it.number("trashed") == 0L }
}

class NoteWidget : AppWidgetProvider() {
    // Also every 30 minutes, so changes from other devices arrive without opening the app
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = work(context) { app, notes ->
        showWidgets(context, notes)
        withTimeoutOrNull(SYNC_TIME) { app.syncNow().join() }
    }

    override fun onDeleted(context: Context, ids: IntArray) = ids.forEach(WidgetSettings(context)::forget)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TICK) {
            super.onReceive(context, intent)
            return
        }
        val row = intent.getStringExtra(ROW) ?: return
        work(context) { app, notes ->
            notes.get(row)?.let { notes.update(row, "done" to !it.flag("done")) }
            showWidgets(context, notes)
            withTimeoutOrNull(SYNC_TIME) { app.syncNow().join() }
        }
    }

    private fun work(context: Context, block: suspend (NotesApp, Notes) -> Unit) {
        val app = context.applicationContext as NotesApp
        val pending = goAsync()
        app.scope.launch {
            try {
                block(app, app.waitForNotes())
            } finally {
                // Null when it is called directly
                pending?.finish()
            }
        }
    }
}

fun showWidgets(context: Context, notes: Notes) {
    val manager = AppWidgetManager.getInstance(context) ?: return
    for (widget in manager.getAppWidgetIds(ComponentName(context, NoteWidget::class.java))) {
        manager.updateAppWidget(widget, buildWidget(context, notes, widget))
    }
}

fun buildWidget(context: Context, notes: Notes, widget: Int): RemoteViews {
    val settings = WidgetSettings(context)
    val views = RemoteViews(context.packageName, R.layout.widget)
    views.setInt(R.id.widget, "setBackgroundResource", settings.look(widget).background)
    val note = settings.shownNote(notes, widget)
    val size = settings.size(widget).sp

    val rows = note?.let { rowsOf(context, notes, it) }.orEmpty()
    val title = when {
        note == null -> context.getString(R.string.choose_note)
        // With nothing below it, a hidden title would leave nothing to see or to tap
        settings.showsTitle(widget) || rows.all { it.text.isBlank() } -> note.text("title")
        else -> ""
    }
    views.setTextViewText(R.id.widget_title, title)
    views.setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, size)
    views.setViewVisibility(R.id.widget_title, if (title.isEmpty()) View.GONE else View.VISIBLE)
    // The + is beside the title, or beside the rows when there is no title
    val canAdd = note != null && canAddRows(note)
    views.setViewVisibility(R.id.widget_add, if (canAdd) View.VISIBLE else View.GONE)
    val top = if (title.isEmpty()) 14 else 11
    views.setViewPadding(R.id.widget_add, context.pixels(12), context.pixels(top), context.pixels(12), context.pixels(24 - top))
    views.setViewPadding(R.id.widget_title, context.pixels(14), context.pixels(6), context.pixels(if (canAdd) 48 else 14), 0)
    views.setViewPadding(R.id.widget_rows, 0, if (title.isEmpty()) context.pixels(6) else 0, if (canAdd && title.isEmpty()) context.pixels(34) else 0, context.pixels(8))

    val open = if (note == null) {
        Intent(context, WidgetActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget)
    } else {
        Intent(context, MainActivity::class.java).putExtra(OPEN_NOTE, note.id)
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    val flags = PendingIntent.FLAG_UPDATE_CURRENT
    val openIntent = PendingIntent.getActivity(context, widget, open, flags or PendingIntent.FLAG_IMMUTABLE)
    views.setOnClickPendingIntent(R.id.widget, openIntent)
    views.setOnClickPendingIntent(R.id.widget_title, openIntent)
    val add = Intent(context, AddActivity::class.java).putExtra(OPEN_NOTE, note?.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    views.setOnClickPendingIntent(R.id.widget_add, PendingIntent.getActivity(context, widget, add, flags or PendingIntent.FLAG_IMMUTABLE))

    // The rows of a list all share one intent, which each of them completes. So it has to be changeable.
    val changeable = flags or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
    val canTick = note?.text("type") == CHECKLIST && !note.flag("readOnly")
    views.setPendingIntentTemplate(
        R.id.widget_rows,
        if (canTick) {
            PendingIntent.getActivity(context, widget, Intent(context, TapActivity::class.java).putExtra(OPEN_NOTE, note.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), changeable)
        } else {
            // Another request code, or it would replace the one for the title
            PendingIntent.getActivity(context, -widget, open, changeable)
        },
    )
    val items = RemoteViewsCompat.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(1)
    rows.forEachIndexed { i, row -> items.addItem(row.id?.hashCode()?.toLong() ?: i.toLong(), row.build(context, size)) }
    RemoteViewsCompat.setRemoteAdapter(context, views, widget, R.id.widget_rows, items.build())
    return views
}

private fun Context.pixels(dp: Int) = (dp * resources.displayMetrics.density).roundToInt()

// id: null = a line of a text. done: null = without a box.
class WidgetRow(val text: CharSequence, val id: String? = null, val done: Boolean? = null, val info: String = "") {
    fun build(context: Context, size: Float) = RemoteViews(context.packageName, R.layout.widget_row).also { views ->
        views.setTextViewText(R.id.widget_row_text, text)
        views.setTextViewText(R.id.widget_row_info, info)
        listOf(R.id.widget_row_text, R.id.widget_row_info).forEach { views.setTextViewTextSize(it, TypedValue.COMPLEX_UNIT_SP, size) }
        views.setViewVisibility(R.id.widget_row_info, if (info.isEmpty()) View.GONE else View.VISIBLE)
        views.setViewVisibility(R.id.widget_row_box, if (done == null) View.GONE else View.VISIBLE)
        views.setImageViewResource(R.id.widget_row_box, if (done == true) R.drawable.widget_box_done else R.drawable.widget_box)
        views.setContentDescription(R.id.widget_row_box, if (done == true) "$text, ${context.getString(R.string.done)}" else text)
        // The square brings its own space
        views.setViewPadding(R.id.widget_row_text, if (done == null) context.pixels(14) else 0, 0, 0, 0)
        views.setOnClickFillInIntent(R.id.widget_row, Intent())
        views.setOnClickFillInIntent(R.id.widget_row_box, Intent().putExtra(ROW, id))
    }
}

fun rowsOf(context: Context, notes: Notes, note: Record): List<WidgetRow> {
    if (note.text("type") == TEXT) {
        return linesOf(parseMarkdown(note.text("body").take(MAX_CHARS))).take(MAX_ROWS)
    }
    val rows = notes.rows(note.id)
    if (note.text("type") == COUNTER) {
        return rows.take(MAX_ROWS).map { WidgetRow(it.text("text"), it.id, info = it.number("count").toString()) }
    }
    val (done, open) = rows.partition { it.flag("done") }
    return (open + done).take(MAX_ROWS).map { row ->
        val text = SpannableString(row.text("text"))
        if (row.flag("done")) {
            text.setSpan(StrikethroughSpan(), 0, text.length, 0)
        }
        WidgetRow(text, row.id, row.flag("done"))
    }.ifEmpty { listOf(WidgetRow(context.getString(R.string.empty_list))) }
}

private fun plain(content: List<Inline>): String = content.joinToString("") {
    when (it) {
        is Inline.Text -> it.text
        is Inline.Code -> it.text
        is Inline.NoteLink -> it.name
        is Inline.Bold -> plain(it.content)
        is Inline.Italic -> plain(it.content)
        is Inline.Struck -> plain(it.content)
        is Inline.Link -> plain(it.content)
    }
}

private fun linesOf(blocks: List<Block>, indent: String = ""): List<WidgetRow> = blocks.flatMap { block ->
    when (block) {
        is Block.Paragraph -> listOf(WidgetRow(indent + plain(block.content)))
        is Block.Heading -> listOf(WidgetRow(SpannableString(plain(block.content)).apply { setSpan(StyleSpan(Typeface.BOLD), 0, length, 0) }))
        is Block.Code -> listOf(WidgetRow(block.text))
        is Block.Quote -> linesOf(block.content, "$indent  ")
        is Block.Rule -> listOf(WidgetRow("—"))
        // The rows of a widget are apart already, and there is little room
        is Block.Space -> emptyList()
        is Block.Items -> block.items.flatMapIndexed { i, item ->
            val mark = when (item.done) {
                true -> "✓"
                false -> "○"
                null -> block.start?.let { "${it + i}." } ?: "•"
            }
            listOf(WidgetRow("$indent$mark ${plain(item.content)}")) + linesOf(item.nested, "$indent    ")
        }
    }
}
