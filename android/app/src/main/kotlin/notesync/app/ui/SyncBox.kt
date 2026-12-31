package notesync.app.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PersistableBundle
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.annotation.StringRes
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.AutofillManager
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalAutofillManager
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import notesync.app.R
import notesync.app.data.Joined
import notesync.app.data.Keys
import notesync.app.data.Missing
import notesync.app.data.Notes
import notesync.app.data.PAIRING
import notesync.app.data.PROJECT
import notesync.app.data.Problem
import notesync.app.data.Sync
import notesync.app.data.SyncStatus
import notesync.app.data.readCode

// For the top of the list: only when something is wrong
@Composable
fun stateOf(sync: Sync): String? = when {
    !sync.isLinked || sync.status.problem == null -> null
    sync.status.problem == Problem.OFFLINE -> stringResource(R.string.offline)
    sync.status.problem == Problem.USED_UP -> stringResource(R.string.daily_limit)
    else -> stringResource(R.string.not_synced)
}

@StringRes
fun textOf(problem: Problem): Int = when (problem) {
    Problem.OFFLINE -> R.string.sync_offline
    Problem.USED_UP -> R.string.sync_used_up
    Problem.REFUSED -> R.string.sync_refused
    Problem.UNREADABLE -> R.string.sync_unreadable
    Problem.TOO_LONG -> R.string.sync_too_long
    Problem.SHARE_REFUSED -> R.string.share_refused
}

@Composable
fun describe(status: SyncStatus): String {
    val time = status.time?.let { formatTime(it) }
    val problem = status.problem ?: return if (time == null) stringResource(R.string.syncing) else stringResource(R.string.synced_at, time)
    return listOfNotNull(stringResource(textOf(problem)), time?.let { stringResource(R.string.last_synced, it) }).joinToString(" ")
}

// scope must outlive the box: connecting goes on after it is closed
@Composable
fun SyncBox(sync: Sync, scope: CoroutineScope, messages: Messages, onClose: () -> Unit) {
    var askDisconnect by rememberSaveable { mutableStateOf(false) }
    var isSettingUp by rememberSaveable { mutableStateOf(false) }
    var showsCode by rememberSaveable { mutableStateOf(false) }
    val activity = LocalActivity.current
    val resources = LocalResources.current
    val code = sync.code
    val saveCode = {
        if (activity != null && code != null) {
            scope.launch {
                when (activity.savePairingCode(code)) {
                    Saved.YES -> messages.show(resources.getString(R.string.code_saved))
                    Saved.IMPOSSIBLE -> messages.show(resources.getString(R.string.no_password_manager))
                    Saved.NO -> {}
                }
            }
        }
        onClose()
    }
    when {
        // It is linked before the first sync is through, and this box stays until then
        isSettingUp -> SetupBox(
            sync, scope, messages,
            {
                sync.cancelSetUp()
                isSettingUp = false
            },
        ) {
            isSettingUp = false
            showsCode = true
        }
        !sync.isLinked || code == null -> ConnectBox(sync, scope, messages, { isSettingUp = true }, onClose)
        showsCode -> GiveCodeBox(
            stringResource(R.string.pairing_code), stringResource(R.string.own_code_text), code, messages,
            listOfNotNull(Action(stringResource(R.string.save_code), strong = true, onClick = saveCode).takeIf { hasPasswordManager }), onClose,
        )
        askDisconnect -> Question(
            stringResource(R.string.disconnect_question), stringResource(R.string.disconnect_text), stringResource(R.string.disconnect), onClose,
            {
                scope.launch { sync.disconnect() }
                onClose()
            },
        )
        else -> ActionBox(
            stringResource(R.string.sync), describe(sync.status), onClose,
            listOf(
                Action(stringResource(R.string.disconnect)) { askDisconnect = true },
                Action(stringResource(R.string.code)) { showsCode = true },
                Action(stringResource(R.string.sync_now)) { scope.launch { sync.sync() } },
                Action(stringResource(R.string.close), strong = true, onClick = onClose),
            ),
        )
    }
}

@Composable
private fun ConnectBox(sync: Sync, scope: CoroutineScope, messages: Messages, onSetUp: () -> Unit, onClose: () -> Unit) {
    val resources = LocalResources.current
    val activity = LocalActivity.current
    val own = Action(stringResource(R.string.own_server), onClick = onSetUp)
    CodeBox(R.string.sync, R.string.sync_intro, R.string.connect, R.string.pairing_code, scope, onClose, own) { code ->
        if (!sync.connect(code)) {
            R.string.code_incomplete
        } else {
            messages.show(resources.getString(sync.status.problem?.let(::textOf) ?: R.string.connected))
            if (hasPasswordManager && activity != null && sync.status.problem == null) {
                scope.launch { activity.savePairingCode(code.trim()) }
            }
            null
        }
    }
}

private const val GUIDE = "$PROJECT#your-own-server"

@StringRes
private fun textOf(missing: Missing): Int = when (missing) {
    Missing.ADDRESS -> R.string.setup_address_wrong
    Missing.OFFLINE -> R.string.setup_offline
    Missing.USED_UP -> R.string.setup_used_up
    Missing.NO_ADMIN -> R.string.setup_no_admin
    Missing.OTHER_ADMIN -> R.string.setup_other_admin
    Missing.NO_SERVER -> R.string.setup_no_server
}

// A new server and a new key. The key is made here, and the server only gets a line that tells who its admin is.
@Composable
private fun SetupBox(sync: Sync, scope: CoroutineScope, messages: Messages, onClose: () -> Unit, onDone: () -> Unit) {
    val resources = LocalResources.current
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val colors = MaterialTheme.colorScheme
    val secret = remember { sync.adminSecret() }
    var address by rememberSaveable { mutableStateOf("") }
    val isBusy = sync.isSettingUp
    val connect = {
        if (!sync.isSettingUp) {
            scope.launch { sync.setUp(address) }
        }
    }
    // Not where it was started: the phone can be turned meanwhile, and then this is another box
    val isDone = sync.isLinked && !isBusy
    LaunchedEffect(isDone) {
        if (isDone) {
            messages.show(resources.getString(sync.status.problem?.let(::textOf) ?: R.string.connected))
            onDone()
        }
    }
    ActionBox(
        stringResource(R.string.own_server), stringResource(R.string.setup_intro), onClose,
        listOf(Action(stringResource(R.string.cancel), onClick = onClose), Action(stringResource(if (isBusy) R.string.connecting else R.string.connect), strong = true) { connect() }),
    ) {
        val step = MaterialTheme.typography.bodyMedium
        Text(stringResource(R.string.setup_line), color = colors.onSurfaceVariant, style = step)
        Text(
            secret, Modifier.fillMaxWidth().border(1.dp, colors.outlineVariant).padding(14.dp), colors.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis, style = step.copy(fontFamily = FontFamily.Monospace),
        )
        LineButton(stringResource(R.string.copy_line), {
            scope.launch {
                clipboard.setClipEntry(ClipData.newPlainText(null, secret).toClipEntry())
                messages.show(resources.getString(R.string.copied))
            }
        })
        Text(stringResource(R.string.setup_deploy), color = colors.onSurfaceVariant, style = step)
        LineButton(stringResource(R.string.open_guide), {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, GUIDE.toUri()))
            } catch (_: ActivityNotFoundException) {
                messages.show(resources.getString(R.string.no_browser, GUIDE))
            }
        })
        LineField(
            address, { address = it }, stringResource(R.string.setup_address),
            KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done), KeyboardActions { connect() },
            problem = sync.missing?.let { stringResource(textOf(it)) },
        )
    }
}

@Composable
fun AddSharedBox(sync: Sync, scope: CoroutineScope, messages: Messages, onClose: () -> Unit) {
    val resources = LocalResources.current
    CodeBox(R.string.add_shared, R.string.add_shared_intro, R.string.add, R.string.shared_code, scope, onClose) { code ->
        when (sync.join(code)) {
            Joined.INCOMPLETE -> R.string.code_incomplete
            Joined.PAIRING_CODE -> R.string.code_is_pairing
            Joined.OTHER_SERVER -> R.string.other_server
            Joined.NOT_YET -> {
                messages.show(resources.getString(sync.status.problem?.takeIf { it == Problem.OFFLINE || it == Problem.USED_UP }?.let(::textOf) ?: R.string.shared_not_yet))
                null
            }
            Joined.ADDED -> {
                messages.show(resources.getString(R.string.shared_added))
                null
            }
        }
    }
}

// Takes a code by scanning or pasting. onCode returns what is wrong with it, or null when the box can close.
@Composable
private fun CodeBox(
    @StringRes title: Int, @StringRes intro: Int, @StringRes confirm: Int, @StringRes label: Int,
    scope: CoroutineScope, onClose: () -> Unit, extra: Action? = null, onCode: suspend (String) -> Int?,
) {
    val context = LocalContext.current
    var code by rememberSaveable { mutableStateOf("") }
    var problem by remember { mutableStateOf<Int?>(null) }
    val isPairing = label == R.string.pairing_code
    var autofill by remember { mutableStateOf<AutofillManager?>(null) }
    val use = { text: String ->
        scope.launch {
            problem = onCode(text)
            if (problem == null) {
                if (isPairing && !hasPasswordManager) {
                    autofill?.commit()
                }
                onClose()
            }
        }
        Unit
    }
    var isScanning by remember { mutableStateOf(false) }
    val askForCamera = rememberLauncherForActivityResult(RequestPermission()) { isAllowed ->
        if (isAllowed) isScanning = true else problem = R.string.scan_denied
    }
    val scan = {
        problem = null
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            problem = R.string.scan_failed
        } else if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            isScanning = true
        } else {
            askForCamera.launch(Manifest.permission.CAMERA)
        }
    }
    if (isScanning) {
        ScanBox({ isScanning = false }) {
            isScanning = false
            use(it)
        }
        return
    }
    ActionBox(
        stringResource(title), stringResource(intro), onClose,
        listOfNotNull(
            Action(stringResource(R.string.cancel), onClick = onClose),
            extra,
            Action(stringResource(confirm)) { use(code) },
            Action(stringResource(R.string.scan), strong = true, onClick = scan),
        ),
    ) {
        val ofWindow = LocalAutofillManager.current
        SideEffect { autofill = ofWindow }
        LineField(
            code, { code = it }, stringResource(label),
            KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Password), KeyboardActions.Default,
            // Password managers offer the code where they see a field for a password
            if (isPairing) Modifier.semantics { contentType = ContentType.Password } else Modifier,
            // l, 1 and I look different there
            MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            problem?.let { stringResource(it) },
        )
    }
}

// For a backup that was made with another pairing code. onKeys returns whether it was the right one.
@Composable
fun BackupCodeBox(scope: CoroutineScope, onClose: () -> Unit, onKeys: suspend (Keys) -> Boolean) =
    CodeBox(R.string.pairing_code, R.string.backup_code_intro, R.string.import_short, R.string.pairing_code, scope, onClose) { code ->
        val pairing = readCode(PAIRING, code)
        when {
            pairing == null -> R.string.code_incomplete
            onKeys(Keys(pairing.vaultKey)) -> null
            else -> R.string.backup_other_code
        }
    }

// onShared: gets the new id of the note once it is shared. scope must outlive the box: the sync before the sharing goes
// on when the box is closed. Only the sharing itself is given up then.
@Composable
fun ShareBox(
    notes: Notes, sync: Sync, noteId: String, scope: CoroutineScope, messages: Messages,
    onSetUp: () -> Unit, onShared: (String) -> Unit, onClose: () -> Unit,
) {
    val title = stringResource(R.string.share)
    val code = sync.shareCode(noteId)
    val box = rememberCoroutineScope()
    val stillLoading = stringResource(R.string.images_loading)
    val noServer = stringResource(R.string.share_no_server)
    val usedUp = stringResource(R.string.share_used_up)
    val codeRefused = stringResource(R.string.share_code_refused)
    val changedElsewhere = stringResource(R.string.share_changed_elsewhere)
    var isBusy by remember { mutableStateOf(false) }
    val share = {
        if (!isBusy) {
            isBusy = true
            box.launch {
                // Sharing moves the note as it is here, so what the other devices wrote into it has to be here first
                scope.launch { sync.sync() }.join()
                val isHere = { notes.get(noteId)?.number("trashed") == 0L && !notes.isShared(noteId) }
                val problem = when {
                    sync.status.problem == Problem.OFFLINE -> noServer
                    sync.status.problem == Problem.USED_UP -> usedUp
                    sync.status.problem == Problem.REFUSED -> codeRefused
                    !isHere() -> changedElsewhere
                    else -> null
                }
                val newIds = if (problem == null) notes.copyImages(noteId) else null
                val tell = { text: String ->
                    messages.show(text)
                    onClose()
                }
                when {
                    problem != null -> tell(problem)
                    newIds == null -> tell(stillLoading)
                    // A sync can have come in while the files were copied
                    !isHere() -> tell(changedElsewhere)
                    else -> onShared(notes.shareNote(noteId, newIds))
                }
                isBusy = false
            }
        }
    }
    when {
        !sync.isLinked -> Question(title, stringResource(R.string.share_needs_sync), stringResource(R.string.set_up), onClose, onSetUp)
        code != null -> GiveCodeBox(title, stringResource(R.string.share_code_text), code, messages, onClose = onClose)
        // Closing it gives up the sharing
        isBusy -> ActionBox(title, stringResource(R.string.syncing), onClose, listOf(Action(stringResource(R.string.cancel), onClick = onClose)))
        else -> Question(stringResource(R.string.share_question), stringResource(R.string.share_text), title, onClose, share)
    }
}

// last: instead of sending it to somebody, for one's own code
@Composable
private fun GiveCodeBox(title: String, text: String, code: String, messages: Messages, last: List<Action>? = null, onClose: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    ActionBox(
        title, text, onClose,
        listOf(
            Action(stringResource(R.string.close), onClick = onClose),
            Action(stringResource(R.string.copy_code)) {
                scope.launch {
                    // Not to be shown in the preview of what was copied, where Android has one
                    val clip = ClipData.newPlainText(null, code)
                    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                    clipboard.setClipEntry(clip.toClipEntry())
                    messages.show(resources.getString(R.string.copied))
                }
            },
        ) + (last ?: listOf(
            Action(stringResource(R.string.send_code), strong = true) {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, code)
                context.startActivity(Intent.createChooser(send, null))
            },
        )),
    ) {
        if (code.isNotEmpty()) {
            QrCode(code)
        }
    }
}

// The admin's list of who may sync
@Composable
fun PeopleBox(notes: Notes, sync: Sync, scope: CoroutineScope, messages: Messages, onClose: () -> Unit) {
    val resources = LocalResources.current
    var shownId by rememberSaveable { mutableStateOf<String?>(null) }
    var removeId by rememberSaveable { mutableStateOf<String?>(null) }
    var isAdding by rememberSaveable { mutableStateOf(false) }
    val people = notes.people()
    val shown = people.find { it.id == shownId }
    val toRemove = people.find { it.id == removeId }
    val failed = { messages.show(resources.getString(R.string.people_failed)) }
    when {
        shown != null -> GiveCodeBox(shown.text("name"), stringResource(R.string.person_code_text, shown.text("name")), sync.personCode(shown.id).orEmpty(), messages) { shownId = null }
        toRemove != null -> Question(
            stringResource(R.string.remove_question, toRemove.text("name")), stringResource(R.string.remove_text), stringResource(R.string.remove), { removeId = null },
            {
                scope.launch {
                    if (!sync.removePerson(toRemove.id)) {
                        failed()
                    }
                    removeId = null
                }
            },
            danger = true,
        )
        isAdding -> AddPersonBox({ isAdding = false }) { name ->
            isAdding = false
            scope.launch {
                val id = sync.addPerson(name)
                if (id == null) failed() else shownId = id
            }
        }
        else -> ActionBox(
            stringResource(R.string.people), stringResource(if (people.isEmpty()) R.string.people_empty else R.string.people_text), onClose,
            listOf(Action(stringResource(R.string.close), onClick = onClose), Action(stringResource(R.string.add_person), strong = true) { isAdding = true }),
        ) {
            for (person in people) {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    Text(person.text("name"), Modifier.weight(1f), MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                    LineButton(stringResource(R.string.code), { shownId = person.id })
                    LineButton(stringResource(R.string.remove), { removeId = person.id }, danger = true)
                }
            }
        }
    }
}

@Composable
private fun AddPersonBox(onCancel: () -> Unit, onAdd: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    val add = { if (name.isNotBlank()) onAdd(name.trim()) }
    Question(stringResource(R.string.add_person), stringResource(R.string.add_person_text), stringResource(R.string.add), onCancel, add) {
        LineField(name, { name = it }, stringResource(R.string.name), KeyboardOptions(KeyboardCapitalization.Words, imeAction = ImeAction.Done), KeyboardActions { add() })
    }
}
