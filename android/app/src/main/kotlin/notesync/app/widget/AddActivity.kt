package notesync.app.widget

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import notesync.app.NotesApp
import notesync.app.OPEN_NOTE
import notesync.app.R
import notesync.app.data.Record
import notesync.app.data.TEXT
import notesync.app.ui.Action
import notesync.app.ui.ActionPanel
import notesync.app.ui.AddField
import notesync.app.ui.NotesTheme
import notesync.app.ui.nameOf

private const val TYPED = "typed"

// Adds rows to the list of a widget, in a small box over the home screen. Like the squares of the widget it works without
// the app lock: it shows nothing that isn't on the widget already.
class AddActivity : ComponentActivity() {
    private val app get() = application as NotesApp
    private var typed by mutableStateOf("")

    private fun note(): Record? {
        val notes = app.notes ?: return null
        return intent.getStringExtra(OPEN_NOTE)?.let(notes::current)?.let(notes::get)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SystemBarStyle.dark(Color.TRANSPARENT).let { enableEdgeToEdge(it, it) }
        typed = savedInstanceState?.getString(TYPED).orEmpty()
        setContent {
            NotesTheme(app.light) {
                val notes = app.notes
                // Null when it was deleted or made read only meanwhile
                val list = note()?.takeIf(::canAddRows)
                if (notes != null && list == null) {
                    LaunchedEffect(Unit) { finish() }
                }
                if (notes != null && list != null) {
                    val focus = remember { FocusRequester() }
                    LaunchedEffect(Unit) { focus.requestFocus() }
                    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { finish() } }.safeDrawingPadding().padding(24.dp), Alignment.Center) {
                        // A tap beside the field must not close it
                        Box(Modifier.pointerInput(Unit) { detectTapGestures {} }) {
                            ActionPanel(nameOf(notes, list).ifEmpty { stringResource(R.string.untitled) }, "", listOf(Action(stringResource(R.string.done), strong = true) { finish() })) {
                                AddField(notes, list.id, Modifier.fillMaxWidth().focusRequester(focus), typed) { typed = it }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(TYPED, typed)
    }

    // However it is left, what is typed is added, as in the app. The next tap on a widget begins anew.
    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations) {
            return
        }
        // Also when it became a text meanwhile: then it goes to its end
        note()?.takeIf { it.number("trashed") == 0L && !it.flag("readOnly") }?.let { app.notes?.addRows(it.id, typed) }
        typed = ""
        if (app.notes?.unsent()?.isNotEmpty() == true) {
            app.syncNow()
        }
        finish()
    }
}

fun canAddRows(note: Record) = note.number("trashed") == 0L && note.text("type") != TEXT && !note.flag("readOnly")
