package notesync.app

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import notesync.app.data.TEXT
import notesync.app.widget.TapActivity

// Not the one of the widgets: Android tells such intents apart by their action, not by what is in them
private const val NEW_NOTE = "notesync.app.NEW_NOTE"

// A button in the quick settings of Android: a new note, from any app
class NewNoteTile : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            // It does something, it is never on
            state = Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        // On the lock screen the phone has to be unlocked first
        if (isLocked) unlockAndRun { start() } else start()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun start() {
        val intent = Intent(this, TapActivity::class.java).setAction(NEW_NOTE).putExtra(START, TEXT).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}

// Older ones only let people add it themselves
@ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
val canAskForTile = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

// Android shows its own question. onAnswer gets a text to show, or null when nothing has to be said.
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
fun askForTile(context: Context, onAnswer: (Int?) -> Unit) {
    val answer = { result: Int ->
        onAnswer(
            when (result) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> R.string.tile_added
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> R.string.tile_there
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> null
                else -> R.string.tile_failed
            }
        )
    }
    val manager = context.getSystemService(StatusBarManager::class.java)
    if (manager == null) {
        onAnswer(R.string.tile_failed)
        return
    }
    manager.requestAddTileService(
        ComponentName(context, NewNoteTile::class.java), context.getString(R.string.new_note), Icon.createWithResource(context, R.drawable.ic_add), context.mainExecutor, answer,
    )
}
