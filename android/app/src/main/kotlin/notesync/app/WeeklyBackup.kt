package notesync.app

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import java.io.IOException
import java.io.OutputStream
import java.time.LocalDate

const val BACKUP_EVERY = 7 * 24 * 60 * 60 * 1000L

// Older ones need a permission for all files
@ChecksSdkIntAtLeast(api = Build.VERSION_CODES.Q)
val canSaveToDownloads = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

const val BACKUP_TYPE = "application/octet-stream"

private const val KEPT_BACKUPS = 8
private const val FOLDER = "Notes"
// Only the weekly ones are called that. By their name they are told from those that were saved by hand, which are never
// deleted.
private val WEEKLY = Regex("""notes-weekly-\d{4}-\d{2}-\d{2}(?: \(\d+\))?\.notesync""")

fun weeklyName(day: LocalDate = LocalDate.now()) = "notes-weekly-$day.notesync"

// files: id and name. Returns the ids of the weekly backups that are too many. Higher ids are newer.
fun tooManyWeekly(files: List<Pair<Long, String>>): List<Long> =
    files.filter { (_, name) -> WEEKLY.matches(name) }.map { it.first }.sortedDescending().drop(KEPT_BACKUPS)

// Android only shows this app the files it made itself, and none from before it was installed again
@RequiresApi(Build.VERSION_CODES.Q)
fun deleteOldWeekly(context: Context) {
    val files = context.contentResolver
    val place = MediaStore.Downloads.EXTERNAL_CONTENT_URI
    try {
        val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME)
        val found = files.query(place, columns, "${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf("${Environment.DIRECTORY_DOWNLOADS}/$FOLDER/"), null)?.use {
            buildList { while (it.moveToNext()) add(it.getLong(0) to it.getString(1).orEmpty()) }
        }
        for (id in tooManyWeekly(found.orEmpty())) {
            files.delete(ContentUris.withAppendedId(place, id), null, null)
        }
    } catch (_: SecurityException) {
        // They stay. The new one is saved, and that is what counts.
    } catch (_: IllegalStateException) {
    } catch (_: IllegalArgumentException) {
    }
}

// Into Download/Notes, where it stays when the app is removed. Returns whether it worked.
@RequiresApi(Build.VERSION_CODES.Q)
fun saveToDownloads(context: Context, name: String, type: String, write: (OutputStream) -> Unit): Boolean {
    val files = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, type)
        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    return try {
        val file = files.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
        val isWritten = try {
            files.openOutputStream(file)?.use { write(it) } != null
        } catch (_: IOException) {
            false
        }
        if (isWritten) {
            files.update(file, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } else {
            files.delete(file, null, null)
        }
        isWritten
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalStateException) {
        // For example without space, or while the storage is not there
        false
    } catch (_: IllegalArgumentException) {
        false
    }
}
