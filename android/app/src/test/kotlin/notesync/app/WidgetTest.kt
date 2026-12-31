package notesync.app

import android.app.PendingIntent
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.TextView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.Duration
import notesync.app.data.CHECKLIST
import notesync.app.data.TEXT
import notesync.app.widget.AddActivity
import notesync.app.widget.Look
import notesync.app.widget.NoteWidget
import notesync.app.widget.TapActivity
import notesync.app.widget.TextSize
import notesync.app.widget.WidgetActivity
import notesync.app.widget.WidgetSettings
import notesync.app.widget.buildWidget
import notesync.app.widget.rowsOf
import notesync.app.widget.showWidgets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w400dp-h800dp-xhdpi")
class WidgetTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<NotesApp>()
    private val manager = AppWidgetManager.getInstance(app)
    private val notes get() = app.notes!!

    private fun run(ms: Long = 1000) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Before
    fun waitForNotes() {
        repeat(500) {
            if (app.notes == null) {
                Thread.sleep(10)
                run(10)
            }
        }
    }

    private fun place(note: String, look: Look, showsTitle: Boolean = true, size: TextSize = TextSize.NORMAL): Int {
        val id = shadowOf(manager).createWidget(NoteWidget::class.java, R.layout.widget)
        WidgetSettings(app).save(id, note, look, showsTitle, size)
        showWidgets(app, notes)
        run()
        return id
    }

    private fun shopping(): String {
        val id = notes.addNote(CHECKLIST, null)
        notes.update(id, "title" to "Shopping")
        notes.addRows(id, "Milk\nBread\nCoffee, the dark one from the market hall")
        notes.update(notes.rows(id)[1].id, "done" to true)
        return id
    }

    // As a launcher shows it. Robolectric's own updateAppWidget() leaves out lists, so this calls Android's code directly.
    private fun framed(widget: Int) = AppWidgetHostView(app).apply { addView(buildWidget(app, notes, widget).apply(app, this)) }

    // Over something like a wallpaper, or over nothing
    private fun picture(widgets: List<Int>, name: String = "widget", height: Int = 420, wallpaper: Boolean = true) {
        val width = 640
        val image = Bitmap.createBitmap(width + 80, (height + 40) * widgets.size + 40, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        val colors = intArrayOf(0xFFE8A87C.toInt(), 0xFFC38D9E.toInt(), 0xFF41B3A3.toInt(), 0xFFF5F5F0.toInt())
        if (wallpaper) canvas.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, image.width.toFloat(), image.height.toFloat(), colors, null, Shader.TileMode.CLAMP) })
        for ((i, widget) in widgets.withIndex()) {
            val frame = FrameLayout(app)
            frame.addView(framed(widget))
            repeat(3) {
                frame.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                frame.layout(0, 0, width, height)
                run(100)
            }
            canvas.save()
            canvas.translate(40f, 40f + i * (height + 40))
            frame.draw(canvas)
            canvas.restore()
        }
        val file = File(System.getProperty("screenshots")!!, "$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun `the picture of the README`() {
        importBackup(notes, DEMO)
        fun note(title: String) = notes.list().single { it.text("title") == title }.id
        picture(listOf(place(note("Shopping"), Look.GLASS)), "readme-widget", height = 590, wallpaper = false)
        picture(listOf(place(note("Work"), Look.CLEAR)), "readme-widget-clear", height = 340, wallpaper = false)
    }

    @Test
    fun `it shows the note and follows its changes`() {
        val list = shopping()
        val text = notes.addNote(TEXT, null)
        notes.update(text, "title" to "Trip", "body" to "# Plan\nTrain at **9:05**\n\n- [x] Tickets\n- [ ] Hotel\n- umbrella")
        val untitled = notes.addNote(CHECKLIST, null)
        notes.addRows(untitled, "No title here\nOnly rows")
        val widgets = listOf(place(list, Look.GLASS), place(text, Look.CLEAR), place(list, Look.DARK), place(untitled, Look.CLEAR))
        picture(widgets)
        fun title() = shadowOf(manager).getViewFor(widgets[0]).findViewById<TextView>(R.id.widget_title).text.toString()
        assertEquals("Shopping", title())
        assertEquals(3, framed(widgets[0]).findViewById<ListView>(R.id.widget_rows).adapter.count)
        assertEquals(listOf("Milk", "Coffee, the dark one from the market hall", "Bread"), rowsOf(app, notes, notes.get(list)!!).map { it.text.toString() })
        assertEquals(listOf("Plan", "Train at 9:05", "✓ Tickets", "○ Hotel", "• umbrella"), rowsOf(app, notes, notes.get(text)!!).map { it.text.toString() })

        // Shown by itself after a change, also when sharing gave the note a new id
        notes.update(list, "title" to "Groceries")
        run()
        assertEquals("Groceries", title())
        val shared = notes.shareNote(list)
        notes.update(shared, "title" to "Together")
        run()
        assertEquals("Together", title())
        notes.update(shared, "trashed" to 1)
        run()
        assertEquals("Choose a note", title())
    }

    @Test
    fun `a tap ticks a row`() {
        val row = notes.rows(shopping()).first().id
        val tick = Intent(app, NoteWidget::class.java).setAction("notesync.app.TICK").putExtra("row", row)
        NoteWidget().onReceive(app, tick)
        run()
        assertTrue(notes.get(row)!!.flag("done"))
        NoteWidget().onReceive(app, tick)
        run()
        assertTrue(!notes.get(row)!!.flag("done"))
        // Nothing for a row that is gone
        notes.update(row, "gone" to true)
        NoteWidget().onReceive(app, tick)
        run()
    }

    @Test
    fun `the square ticks, the text opens the note, and without a title there is no line for it`() {
        val list = shopping()
        val row = notes.rows(list).first().id
        val widget = place(list, Look.CLEAR)
        val frame = framed(widget)
        repeat(3) {
            frame.measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(420, View.MeasureSpec.EXACTLY))
            frame.layout(0, 0, 640, 420)
            run(100)
        }
        // The imitated Android sends no taps from widgets. So: both places react, the square by itself and the rest of the
        // row through the list, and then what comes out at the other end.
        val rows = frame.findViewById<ListView>(R.id.widget_rows)
        assertTrue(rows.getChildAt(0).findViewById<View>(R.id.widget_row_box).hasOnClickListeners())
        assertTrue(!rows.getChildAt(0).findViewById<View>(R.id.widget_row_text).hasOnClickListeners() && rows.onItemClickListener != null)
        val template = shadowOf(rows.tag as PendingIntent).savedIntent
        assertEquals(TapActivity::class.java.name, template.component!!.className)
        fun arrive(intent: Intent) = assertTrue(Robolectric.buildActivity(TapActivity::class.java, intent).create().get().isFinishing)
        arrive(Intent(template).putExtra("row", row))
        run()
        assertTrue(notes.get(row)!!.flag("done"))
        arrive(Intent(template))
        val opened = shadowOf(app).nextStartedActivity
        assertEquals(MainActivity::class.java.name to list, opened.component!!.className to opened.getStringExtra(OPEN_NOTE))

        fun title() = framed(widget).findViewById<View>(R.id.widget_title).visibility
        assertEquals(View.VISIBLE, title())
        notes.update(list, "title" to "")
        assertEquals(View.GONE, title())
    }

    @Test
    fun `a title can be hidden, unless there is nothing else`() {
        val list = shopping()
        val widget = place(list, Look.DARK, showsTitle = false)
        fun titleOf(id: Int) = framed(id).findViewById<View>(R.id.widget_title).visibility
        assertEquals(View.GONE, titleOf(widget))
        assertEquals(View.VISIBLE, framed(widget).findViewById<View>(R.id.widget_add).visibility)
        assertEquals(View.VISIBLE, titleOf(place(list, Look.DARK)))
        picture(listOf(widget), "widget-title-hidden")
        val text = notes.addNote(TEXT, null)
        notes.update(text, "title" to "Only a title")
        val other = place(text, Look.CLEAR, showsTitle = false)
        assertEquals(View.VISIBLE, titleOf(other))
        notes.update(text, "body" to "And a text")
        assertEquals(View.GONE, titleOf(other))
        // The widget still says which note to choose
        notes.update(text, "trashed" to 1)
        assertEquals(View.VISIBLE, titleOf(other))
        WidgetSettings(app).forget(other)
        assertTrue(WidgetSettings(app).showsTitle(other))
    }

    @Test
    fun `the text has one of three sizes, and changing how it looks keeps the note`() {
        val list = shopping()
        val widgets = TextSize.entries.map { place(list, Look.DARK, size = it) }
        picture(widgets, "widget-sizes")
        fun sizeOf(id: Int) = framed(id).findViewById<TextView>(R.id.widget_title).textSize / app.resources.displayMetrics.density
        assertEquals(listOf(14f, 17f, 21f), widgets.map(::sizeOf))
        val other = notes.addNote(TEXT, null)
        notes.update(other, "title" to "Other")
        val intent = Intent(app, WidgetActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgets[1])
        ActivityScenario.launchActivityForResult<WidgetActivity>(intent).use { scenario ->
            rule.onNodeWithText("Or choose another note").assertIsDisplayed()
            rule.onNodeWithText("Glass").performClick()
            rule.onNodeWithText("Large").performClick()
            scenario.onActivity { activity ->
                val view = activity.window.decorView
                val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(image))
                File(System.getProperty("screenshots")!!, "widget-change.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            rule.onNodeWithText("Save").performClick()
            assertEquals(android.app.Activity.RESULT_OK, scenario.result.resultCode)
        }
        val settings = WidgetSettings(app)
        assertEquals(Triple(list, Look.GLASS, TextSize.LARGE), Triple(settings.note(widgets[1]), settings.look(widgets[1]), settings.size(widgets[1])))
        assertEquals(21f, sizeOf(widgets[1]))
        settings.forget(widgets[1])
        assertEquals(TextSize.NORMAL, settings.size(widgets[1]))
    }

    @Test
    fun `the plus adds rows over the home screen`() {
        val list = shopping()
        val widget = place(list, Look.CLEAR)
        fun plus() = framed(widget).findViewById<View>(R.id.widget_add)
        assertEquals(View.VISIBLE, plus().visibility)
        assertTrue(plus().hasOnClickListeners())
        fun texts() = notes.rows(list).map { it.text("text") to it.flag("done") }
        val intent = Intent(app, AddActivity::class.java).putExtra(OPEN_NOTE, list)
        ActivityScenario.launch<AddActivity>(intent).use { scenario ->
            rule.onNodeWithText("Shopping").assertIsDisplayed()
            val field = rule.onNode(hasSetTextAction())
            field.assertIsFocused().performTextInput("Eggs")
            field.performImeAction()
            rule.runOnIdle { assertEquals("Eggs" to false, texts().last()) }
            field.performTextInput("bre")
            rule.onNodeWithText("Bring back").assertIsDisplayed()
            scenario.onActivity { activity ->
                val view = activity.window.decorView
                val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(image))
                File(System.getProperty("screenshots")!!, "widget-add.png").apply { parentFile!!.mkdirs() }.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            rule.onNodeWithText("Bring back").performClick()
            rule.runOnIdle { assertTrue(("Bread" to false) in texts()) }
            // Rotated, what is typed stays. Left, it is added.
            field.performTextInput("Salt")
            scenario.recreate()
            rule.onNode(hasSetTextAction() and hasText("Salt")).assertIsDisplayed()
            assertEquals(4, notes.rows(list).size)
            rule.onNodeWithText("Done").performClick()
        }
        run()
        assertEquals(listOf("Eggs", "Salt"), notes.rows(list).takeLast(2).map { it.text("text") })
        assertEquals(5, notes.rows(list).size)

        // Without a title the plus is beside the rows. A text and a list that is read only have none.
        notes.update(list, "title" to "")
        picture(listOf(place(list, Look.DARK)), "widget-untitled")
        assertEquals(View.VISIBLE, plus().visibility)
        notes.update(list, "readOnly" to true)
        assertEquals(View.GONE, plus().visibility)
        val text = notes.addNote(TEXT, null)
        assertEquals(View.GONE, framed(place(text, Look.CLEAR)).findViewById<View>(R.id.widget_add).visibility)
        // Made read only meanwhile: it closes and adds nothing
        val late = Robolectric.buildActivity(AddActivity::class.java, intent).setup()
        rule.waitUntil { late.get().isFinishing }
        assertEquals(5, notes.rows(list).size)
    }

    @Test
    fun `choosing a note when it is placed`() {
        val list = shopping()
        val widget = shadowOf(manager).createWidget(NoteWidget::class.java, R.layout.widget)
        val intent = Intent(app, WidgetActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget)
        ActivityScenario.launchActivityForResult<WidgetActivity>(intent).use { scenario ->
            rule.onNodeWithText("Clear").performClick()
            rule.onNodeWithText("Save").assertDoesNotExist()
            rule.onNodeWithText("Show title").assertIsOn().performClick()
            rule.onNodeWithText("Show title").assertIsOff()
            rule.onNodeWithText("Shopping").assertIsDisplayed()
            scenario.onActivity { activity ->
                val view = activity.window.decorView
                val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(image))
                val file = File(System.getProperty("screenshots")!!, "widget-choice.png").apply { parentFile!!.mkdirs() }
                file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            rule.onNodeWithText("Shopping").performClick()
            assertEquals(android.app.Activity.RESULT_OK, scenario.result.resultCode)
        }
        assertEquals(list to Look.CLEAR, WidgetSettings(app).note(widget) to WidgetSettings(app).look(widget))
        assertFalse(WidgetSettings(app).showsTitle(widget))
        assertEquals(1, manager.getAppWidgetIds(ComponentName(app, NoteWidget::class.java)).size)
    }

    @Test
    fun `a tap on the title opens the note`() {
        val list = shopping()
        val other = notes.addNote(CHECKLIST, null)
        notes.update(other, "title" to "Other")
        fun intent(id: String) = Intent(app, MainActivity::class.java).putExtra(OPEN_NOTE, id)
        ActivityScenario.launch<MainActivity>(intent(list)).use { scenario ->
            rule.onNodeWithText("Milk").assertIsDisplayed()
            rule.onNodeWithText("Done (1)").assertIsDisplayed()
            scenario.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, intent(other)) }
            rule.onNodeWithText("Done (1)").assertDoesNotExist()
            rule.onNodeWithText("Other").assertIsDisplayed()
        }
    }
}
