package notesync.app.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.GeneralSecurityException
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

// The server takes this many people at once
private const val MAX_PEOPLE = 50
private const val MAX_PUSH = 100
private const val MAX_PUSH_CHARS = 1_500_000
// The server takes no bigger record. One like that waits here and must not hold up the others.
private const val MAX_RECORD_CHARS = 1_500_000
private const val MAX_ROUNDS = 200
private const val MAX_SHARES = 40

// When to sync, as in extension/shared/timing.js. Every sync counts for the daily limit of the server, so there is none
// that only looks for news again and again while the app is open. Only the widget does so, every 30 minutes.
private const val MINUTE = 60_000L
// Several edits in a row go out together
private const val WAIT_AFTER_CHANGE = 10_000L
// Coming back within this time after a sync doesn't start another one
private const val FRESH = MINUTE
// Without a connection it is worth another try sooner
private const val FRESH_OFFLINE = 5_000L
// What could not be sent is tried again after the first, then the second, and from then on the last
private val RETRIES = listOf(MINUTE, 5 * MINUTE, 15 * MINUTE)

private const val TIMEOUT = 30_000

// The page of an error can be long before it says what is wrong
private const val MAX_ERROR_BYTES = 20_000

// In one sync. The rest follows a little later, so a new phone with many images is not stopped by the firewall.
private const val IMAGES_AT_ONCE = 6
private const val WAIT_FOR_IMAGES = 10_000L
// An image that can't be sent or got now waits before its next try, longer each time
private const val FIRST_WAIT = 20_000L
private const val LONGEST_WAIT = 60 * 60_000L
// One that waits longer than this has failed several times. No sync is started for it any more, it goes along with others.
private const val NOT_WORTH_IT = 10 * 60_000L

// USED_UP: no more requests today
enum class Problem { OFFLINE, USED_UP, REFUSED, UNREADABLE, TOO_LONG, SHARE_REFUSED }

// What is missing when a server isn't ready for its admin. NO_ADMIN: it has no secret ADMINS, or one that can't be read.
// OTHER_ADMIN: that secret is someone else's. NO_SERVER: something else than our server answers there.
enum class Missing { ADDRESS, OFFLINE, USED_UP, NO_ADMIN, OTHER_ADMIN, NO_SERVER }

enum class Joined { ADDED, NOT_YET, INCOMPLETE, PAIRING_CODE, OTHER_SERVER }

// time: when a sync worked last. tried: when the last one was, also when it failed. admin: may add and remove people, as the server says
data class SyncStatus(val time: Long? = null, val problem: Problem? = null, val admin: Boolean = false, val tried: Long? = null) {
    // A clock that was set back must not stop it
    fun isOld(now: Long): Boolean {
        val last = tried ?: time ?: return true
        return now - last !in 0 until if (problem == Problem.OFFLINE) FRESH_OFFLINE else FRESH
    }
}

class RefusedException : IOException("The server refused the code")

class UsedUpException : IOException("No more requests today")

private val USED_UP = Regex("""error\D{0,60}1027\b""", RegexOption.IGNORE_CASE)

// Cloudflare answers so itself, in place of the server, once the requests of the day are used up (free plan). It counts
// again from midnight UTC. The firewall gives other numbers, also with status 429. No other digits in between: the page of
// another error can have an address with that number. As in extension/shared/check.js.
fun isUsedUp(status: Int, text: String): Boolean = status >= 400 && USED_UP.containsMatchIn(text)

class ImageAnswer(val status: Int, val bytes: ByteArray? = null)

fun interface Transport {
    // Sends a request to the server and returns its answer, or throws
    suspend fun send(pairing: Pairing, keys: Keys, body: String): String

    // Asks something that changes nothing, and that only the admin gets a yes for
    // withToken: false = only to see whether it is one of our servers
    suspend fun check(pairing: Pairing, keys: Keys, withToken: Boolean): ImageAnswer = ImageAnswer(404)

    // PUT or GET of the file of an image. share: the keys of the shared note it is in, or null.
    suspend fun image(pairing: Pairing, keys: Keys, method: String, id: String, share: Keys?, bytes: ByteArray? = null): ImageAnswer = ImageAnswer(404)
}

private fun InputStream.readUpTo(max: Int): ByteArray {
    val bytes = ByteArray(max)
    var size = 0
    while (size < max) {
        val count = read(bytes, size, max - size)
        if (count < 0) break
        size += count
    }
    return bytes.copyOf(size)
}

object Http : Transport {
    private suspend fun request(pairing: Pairing, keys: Keys, path: String, method: String, headers: Map<String, String>, body: ByteArray?, isCheck: Boolean = false, withToken: Boolean = true): ImageAnswer =
        withContext(Dispatchers.IO) {
            val connection = URL("${pairing.server}/v1/${keys.vault}/$path").openConnection() as HttpURLConnection
            try {
                connection.requestMethod = method
                connection.connectTimeout = TIMEOUT
                connection.readTimeout = TIMEOUT
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                if (withToken) {
                    connection.setRequestProperty("Authorization", "Bearer ${keys.token}")
                }
                headers.forEach(connection::setRequestProperty)
                if (body != null) {
                    connection.doOutput = true
                    connection.outputStream.use { it.write(body) }
                }
                val status = connection.responseCode
                // What is wrong is told in a few words. Something else may answer with a whole page.
                val stream = if (status == 200) connection.inputStream else connection.errorStream
                ImageAnswer(status, stream?.use { if (status == 200 && !isCheck) it.readBytes() else it.readUpTo(MAX_ERROR_BYTES) })
            } finally {
                connection.disconnect()
            }
        }

    override suspend fun send(pairing: Pairing, keys: Keys, body: String): String {
        val answer = request(pairing, keys, "sync", "POST", mapOf("Content-Type" to "application/json"), body.toByteArray())
        return when {
            answer.status == 200 -> answer.bytes!!.decodeToString()
            isUsedUp(answer.status, answer.bytes?.decodeToString().orEmpty()) -> throw UsedUpException()
            answer.status in listOf(401, 403, 404) -> throw RefusedException()
            else -> throw IOException("Status ${answer.status}")
        }
    }

    override suspend fun check(pairing: Pairing, keys: Keys, withToken: Boolean): ImageAnswer {
        val body = """{"people":{"add":[],"remove":[]}}""".toByteArray()
        return request(pairing, keys, "sync", "POST", mapOf("Content-Type" to "application/json"), body, isCheck = true, withToken = withToken)
    }

    override suspend fun image(pairing: Pairing, keys: Keys, method: String, id: String, share: Keys?, bytes: ByteArray?): ImageAnswer {
        val headers = if (share == null) emptyMap() else mapOf("Share" to "${share.vault}.${share.token}")
        return request(pairing, keys, "image/$id", method, headers + if (bytes == null) emptyMap() else mapOf("Content-Type" to "application/octet-stream"), bytes)
    }
}

// What is remembered between starts: the pairing code, and the notes that were here before, until the first sync is through
interface LinkStore {
    var code: String?
    var joined: Set<String>?
    var status: SyncStatus

    // The images that could not be sent or got, as Sync writes them
    var imageFailures: String?

    // The key for a server that is being set up, base64url
    var setupKey: String?
}

private class Failure(val wait: Long, val until: Long)

// One line for each image: its id, the wait, and until when
private fun readFailures(text: String?, now: Long): MutableMap<String, Failure> {
    val failures = mutableMapOf<String, Failure>()
    for (line in text.orEmpty().lines()) {
        val parts = line.split(' ')
        val wait = parts.getOrNull(1)?.toLongOrNull()
        val until = parts.getOrNull(2)?.toLongOrNull()
        if (parts.size == 3 && isId(parts[0]) && wait != null && until != null) {
            // Not longer than the longest wait, also when the clock of the phone was set back meanwhile
            failures[parts[0]] = Failure(wait, until.coerceAtMost(now + LONGEST_WAIT))
        }
    }
    return failures
}

// Talks to the server. Everything works without it; sync() catches up. Notes are only touched on the main thread.
class Sync(private val notes: Notes, private val store: LinkStore, private val scope: CoroutineScope, private val transport: Transport = Http) {
    var isLinked by mutableStateOf(store.code != null)
        private set
    var status by mutableStateOf(store.status)
        private set

    // Since the button in the top bar was pressed. Here, so that it goes on when the phone is turned.
    var isPressed by mutableStateOf(false)

    private val turn = Mutex()
    private var waiting: Job? = null
    private var moreImages: Job? = null
    private var retry: Job? = null
    private var retries = 0

    // Kept between starts: Android stops the app often, and every start would ask again for each image that is missing
    private val failures = readFailures(store.imageFailures, System.currentTimeMillis())

    private fun keepFailures() {
        val text = failures.entries.joinToString("\n") { (id, failure) -> "$id ${failure.wait} ${failure.until}" }.ifEmpty { null }
        if (text != store.imageFailures) {
            store.imageFailures = text
        }
    }

    // What failed with one server says nothing about another
    private fun forgetFailures() {
        failures.clear()
        store.imageFailures = null
    }

    init {
        notes.onChange = {
            waiting?.cancel()
            waiting = scope.launch {
                delay(WAIT_AFTER_CHANGE)
                // Not to be cancelled by the next change once it runs. Nothing to send: for example a new note that was closed empty.
                scope.launch { sync { hasUnsent() } }
            }
        }
    }

    // Returns false when the code can't be read. The notes stay when another server is chosen.
    suspend fun connect(code: String): Boolean {
        if (readCode(PAIRING, code) == null) {
            return false
        }
        turn.withLock {
            notes.startOver(null)
            forgetFailures()
            store.joined = notes.records("note").mapTo(mutableSetOf()) { it.id }
            store.code = code.trim()
            show(SyncStatus())
            isLinked = true
        }
        sync()
        return true
    }

    val code: String? get() = store.code

    // A server of one's own. The key is made here and kept until it is used: people leave the app to set the server up.
    private fun setupKey(): ByteArray {
        val key = store.setupKey ?: Base64.getUrlEncoder().withoutPadding().encodeToString(newVaultKey()).also { store.setupKey = it }
        return Base64.getUrlDecoder().decode(key)
    }

    fun adminSecret(): String = Keys(setupKey()).adminSecret

    // Whether setUp() is on its way, and what it found missing last. Here, so that both stay when the phone is turned.
    var isSettingUp by mutableStateOf(false)
        private set
    var missing by mutableStateOf<Missing?>(null)
        private set
    private var setupRun = 0

    // Connects when the server at that address is ready. Returns what is missing, or null.
    suspend fun setUp(address: String): Missing? {
        val run = ++setupRun
        isSettingUp = true
        missing = null
        val server = readAddress(address)
        val pairing = server?.let { Pairing(it, setupKey()) }
        var found = if (pairing == null) Missing.ADDRESS else findMissing(pairing)
        // Cancelled meanwhile
        if (run != setupRun) {
            return found
        }
        if (found == null) {
            if (connect(makeCode(PAIRING, pairing!!.server, pairing.vaultKey))) {
                store.setupKey = null
            } else {
                found = Missing.ADDRESS
            }
        }
        if (run == setupRun) {
            missing = found
            isSettingUp = false
        }
        return found
    }

    // Also forgets what was missing. Once it is connected it stays so.
    fun cancelSetUp() {
        setupRun++
        isSettingUp = false
        missing = null
    }

    private suspend fun findMissing(pairing: Pairing): Missing? {
        val keys = Keys(pairing.vaultKey)
        var answer = ImageAnswer(0)
        var body: JsonObject? = null
        fun said(name: String) = (body?.get(name) as? JsonPrimitive)?.contentOrNull
        // Without the token first: a typing mistake must not give it to a stranger's server
        for (withToken in listOf(false, true)) {
            answer = try {
                transport.check(pairing, keys, withToken)
            } catch (_: IOException) {
                return Missing.OFFLINE
            }
            body = try {
                answer.bytes?.decodeToString()?.let(Json::parseToJsonElement) as? JsonObject
            } catch (_: IllegalArgumentException) {
                null
            }
            if (withToken && answer.status == 200 && said("people") == "true") {
                return null
            }
            if (said("error") != "no token") {
                break
            }
        }
        return when {
            isUsedUp(answer.status, answer.bytes?.decodeToString().orEmpty()) -> Missing.USED_UP
            said("error") == "no admin" -> Missing.NO_ADMIN
            said("error") == "unknown" -> Missing.OTHER_ADMIN
            answer.status == 429 || answer.status >= 500 -> Missing.OFFLINE
            else -> Missing.NO_SERVER
        }
    }

    // What backups are encrypted with, or null without a pairing code
    fun backupKeys(): Keys? = pairing()?.let { Keys(it.vaultKey) }

    private fun pairing() = store.code?.let { readCode(PAIRING, it) }

    // What to give to someone else for a shared note
    fun shareCode(noteId: String): String? = notes.shareKey(noteId)?.let { key -> pairing()?.let { makeCode(SHARING, it.server, key) } }

    suspend fun join(code: String): Joined {
        val shared = readCode(SHARING, code) ?: return if (readCode(PAIRING, code) != null) Joined.PAIRING_CODE else Joined.INCOMPLETE
        if (shared.server != pairing()?.server) {
            return Joined.OTHER_SERVER
        }
        val share = notes.joinShare(shared.vaultKey)
        sync()
        return if (notes.sharedNotes(share).isEmpty()) Joined.NOT_YET else Joined.ADDED
    }

    // People. The server refuses this from everyone but the admin.

    fun personCode(id: String): String? = notes.personKey(id)?.let { key -> pairing()?.let { makeCode(PAIRING, it.server, key) } }

    // Returns the id of the new person, or null when the server could not be reached
    suspend fun addPerson(name: String): String? {
        val key = newVaultKey()
        return if (changePeople(add = listOf(access(Keys(key))))) notes.addPerson(name, key) else null
    }

    suspend fun removePerson(id: String): Boolean {
        val vault = Keys(notes.personKey(id) ?: return false).vault
        return changePeople(remove = listOf(JsonPrimitive(vault))).also { if (it) notes.update(id, "gone" to true) }
    }

    private fun access(keys: Keys) = JsonObject(mapOf("vault" to JsonPrimitive(keys.vault), "tokenHash" to JsonPrimitive(keys.tokenHash)))

    private suspend fun tellPeople(pairing: Pairing, keys: Keys, add: List<JsonObject>, remove: List<JsonPrimitive>): Boolean {
        val people = JsonObject(mapOf("add" to JsonArray(add), "remove" to JsonArray(remove)))
        val answer = transport.send(pairing, keys, JsonObject(mapOf("people" to people)).toString())
        return Json.parseToJsonElement(answer).jsonObject["people"]?.jsonPrimitive?.booleanOrNull == true
    }

    // A server that lost its database doesn't know them any more
    private suspend fun sendPeople(pairing: Pairing, keys: Keys) {
        for (part in notes.people().mapNotNull { notes.personKey(it.id) }.map { access(Keys(it)) }.chunked(MAX_PEOPLE)) {
            require(tellPeople(pairing, keys, part, emptyList())) { "Not an answer of the server" }
        }
    }

    private suspend fun changePeople(add: List<JsonObject> = emptyList(), remove: List<JsonPrimitive> = emptyList()): Boolean = turn.withLock {
        val pairing = pairing() ?: return@withLock false
        try {
            tellPeople(pairing, Keys(pairing.vaultKey), add, remove)
        } catch (_: IOException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    suspend fun disconnect() = turn.withLock {
        planRetry(false)
        store.code = null
        store.joined = null
        forgetFailures()
        show(SyncStatus())
        isLinked = false
    }

    // isNeeded: asked when its turn comes, because one before it may have done it already
    suspend fun sync(isNeeded: suspend (SyncStatus) -> Boolean = { true }): Unit = turn.withLock {
        val pairing = pairing() ?: return@withLock
        if (!isNeeded(status)) {
            return@withLock
        }
        // This one sends it
        waiting?.cancel()
        val result = Result()
        val problem = try {
            val keys = Keys(pairing.vaultKey)
            syncAll(pairing, keys, result)
            store.joined?.let { joined ->
                notes.deleteDoubles(joined)
                syncAll(pairing, keys, result)
                store.joined = null
            }
            notes.emptyOldBin()
            notes.showHiddenRows()
            when {
                result.unreadable > 0 -> Problem.UNREADABLE
                result.tooLong.isNotEmpty() -> Problem.TOO_LONG
                result.refused > 0 -> Problem.SHARE_REFUSED
                else -> null
            }
        } catch (_: RefusedException) {
            Problem.REFUSED
        } catch (_: UsedUpException) {
            Problem.USED_UP
        } catch (_: IOException) {
            Problem.OFFLINE
        } catch (_: IllegalArgumentException) {
            // An answer that isn't one of our server, for example the login page of a hotel
            Problem.OFFLINE
        } catch (_: NoSuchElementException) {
            Problem.OFFLINE
        }
        keepFailures()
        if (result.imagesLeft) {
            moreImages?.cancel()
            moreImages = scope.launch {
                delay(WAIT_FOR_IMAGES)
                scope.launch { sync() }
            }
        }
        planRetry(if (problem == Problem.OFFLINE || problem == Problem.USED_UP) hasUnsent() else problem != Problem.REFUSED && result.imagesWaiting)
        val failed = problem in listOf(Problem.OFFLINE, Problem.USED_UP, Problem.REFUSED)
        val now = System.currentTimeMillis()
        show(if (failed) status.copy(problem = problem, tried = now) else SyncStatus(now, problem, result.admin, now))
    }

    private suspend fun hasUnsent() = notes.unsent().isNotEmpty() || unsentImages().isNotEmpty()

    private suspend fun unsentImages() = withContext(Dispatchers.IO) { notes.images.unsent() }.filter { notes.get(it) != null }

    // One that is planned already stays, or trying in between would move it further and further away
    private fun planRetry(isNeeded: Boolean) {
        if (!isNeeded) {
            retry?.cancel()
            retry = null
            retries = 0
        } else if (retry?.isActive != true) {
            retry = scope.launch {
                delay(RETRIES[retries.coerceAtMost(RETRIES.lastIndex)])
                retries++
                // 0 again when one before it sent everything
                scope.launch { sync { retries > 0 } }
            }
        }
    }

    private fun show(new: SyncStatus) {
        status = new
        store.status = new
    }

    private class Change(val record: Record, val base: Long, val data: String)

    private class Result {
        var unreadable = 0
        var refused = 0
        var admin = false
        var imagesLeft = false
        // Whether one that failed should be tried again soon
        var imagesWaiting = false
        // Record id -> the version of it that is too long to be sent
        val tooLong = mutableMapOf<String, Record>()
    }

    // One vault in a request: the person's own (space = null) or that of a shared note
    private class Part(val space: String?, val keys: Keys, val state: SyncState, val unsent: List<Entry>) {
        val pushed = mutableListOf<Change>()

        fun toJson(): JsonObject {
            val access = if (space == null) emptyMap() else mapOf("vault" to JsonPrimitive(keys.vault), "token" to JsonPrimitive(keys.token))
            val push = pushed.map {
                // drop: the server can delete the file of this image
                val drop = if (it.record.kind == "image" && it.record.isGone) mapOf("drop" to JsonPrimitive(true)) else emptyMap()
                JsonObject(mapOf("id" to JsonPrimitive(it.record.id), "base" to JsonPrimitive(it.base), "data" to JsonPrimitive(it.data)) + drop)
            }
            return JsonObject(access + mapOf("epoch" to (state.epoch?.let(::JsonPrimitive) ?: JsonNull), "since" to JsonPrimitive(state.cursor), "push" to JsonArray(push)))
        }
    }

    // The limits are for the whole request
    private fun encryptChanges(parts: List<Part>, tooLong: MutableMap<String, Record>) {
        var count = 0
        var chars = 0
        for (part in parts) {
            for (entry in part.unsent) {
                val record = entry.record
                if (tooLong[record.id] == record) {
                    continue
                }
                if (count == MAX_PUSH) {
                    return
                }
                val data = part.keys.encrypt(record)
                if (data.length > MAX_RECORD_CHARS) {
                    tooLong[record.id] = record
                    continue
                }
                tooLong -= record.id
                if (count > 0 && chars + data.length > MAX_PUSH_CHARS) {
                    return
                }
                part.pushed += Change(record, entry.seq, data)
                count++
                chars += data.length
            }
        }
    }

    // The records, and the files of images before and after them
    private suspend fun syncAll(pairing: Pairing, keys: Keys, result: Result) {
        val files = notes.images
        var left = IMAGES_AT_ONCE
        var isStopped = false

        // work returns the status of the answer
        suspend fun each(ids: List<String>, work: suspend (id: String, share: Keys?) -> Int) {
            for (id in ids) {
                val failure = failures[id]
                if (left == 0 || isStopped) {
                    return
                }
                if (failure != null && System.currentTimeMillis() < failure.until) {
                    continue
                }
                left--
                val status = try {
                    work(id, notes.imageKeys(id))
                } catch (_: IOException) {
                    // No connection, or too slow for this one. The notes must not wait for it.
                    0
                }
                isStopped = status == 0 || status >= 429
                if (status == 200) {
                    failures -= id
                } else {
                    val wait = ((failure?.wait ?: (FIRST_WAIT / 2)) * 2).coerceAtMost(LONGEST_WAIT)
                    failures[id] = Failure(wait, System.currentTimeMillis() + wait)
                }
            }
        }

        suspend fun upload(id: String, share: Keys?): Int {
            val data = withContext(Dispatchers.IO) { files.read(id)?.let { (share ?: keys).encryptBytes("image|$id", it) } } ?: return 404
            val status = transport.image(pairing, keys, "PUT", id, share, data).status
            // 413: it will never take it
            if (status == 200 || status == 413) {
                withContext(Dispatchers.IO) { files.markSent(id) }
            }
            return status
        }

        suspend fun download(id: String, share: Keys?): Int {
            val answer = transport.image(pairing, keys, "GET", id, share)
            val data = answer.bytes?.takeIf { answer.status == 200 } ?: return answer.status
            try {
                withContext(Dispatchers.IO) { files.save(id, (share ?: keys).decryptBytes("image|$id", data), sent = true) }
            } catch (_: GeneralSecurityException) {
                // Damaged
                return 422
            }
            notes.imagesArrived()
            return 200
        }

        // Files first, so the others find them as soon as they hear about the image. Before the first sync with a server it
        // is not clear yet whether it is a new one.
        each(unsentImages().filter { notes.stateOf(notes.spaceOf(it)).epoch != null }, ::upload)
        exchange(pairing, keys, result)

        val images = notes.allImages().map { it.id }
        val (here, missing) = withContext(Dispatchers.IO) { images.partition(files::has) }
        // A new server, or a new code: it has none of them
        val again = here.filter { notes.stateOf(notes.spaceOf(it)).restarted }
        withContext(Dispatchers.IO) { again.forEach(files::markUnsent) }
        if (notes.syncState.restarted || notes.syncState.shares.values.any { it.restarted }) {
            if (result.admin && notes.syncState.restarted) {
                sendPeople(pairing, keys)
            }
            // What failed with the old one says nothing about this one
            failures.clear()
            // Only now, so that it is done after all when this was cut off
            notes.restartDone()
        }
        each(unsentImages(), ::upload)
        each(missing, ::download)
        result.imagesLeft = left == 0 && !isStopped
        val waiting = unsentImages() + withContext(Dispatchers.IO) { missing.filterNot(files::has) }
        result.imagesWaiting = waiting.any { (failures[it]?.wait ?: LONGEST_WAIT) < NOT_WORTH_IT }
    }

    // What tells whether a sync still gets anywhere
    private class Progress {
        // The vaults that were read from the start once more, and those that said they are new, both in this sync
        val readAgain = mutableSetOf<String?>()
        val renewed = mutableSetOf<String?>()

        // Whether any vault got further in this round, and whether one has something to do that takes another round
        var isMoving = false
        var isWaiting = false
    }

    // The own vault and all shared ones go into the same request, so many shared notes don't mean many requests
    private suspend fun exchange(pairing: Pairing, keys: Keys, result: Result) {
        val settled = mutableSetOf<String?>()
        val broken = mutableSetOf<String>()
        val progress = Progress()
        fun hasUnsent(space: String?) = notes.unsent(space).any { result.tooLong[it.record.id] != it.record }
        fun openShares() = notes.shares().filterKeys { it !in broken && (it !in settled || hasUnsent(it)) }
        notes.forgetLeft()

        repeat(MAX_ROUNDS) {
            val parts = mutableListOf(Part(null, keys, notes.stateOf(null), notes.unsent(null)))
            for ((space, key) in openShares().entries.take(MAX_SHARES)) {
                val shareKey = try {
                    Base64.getUrlDecoder().decode(key).takeIf { it.size == 32 }
                } catch (_: IllegalArgumentException) {
                    null
                }
                if (shareKey == null) {
                    broken += space
                    result.unreadable++
                } else {
                    parts += Part(space, Keys(shareKey), notes.stateOf(space), notes.unsent(space))
                }
            }
            withContext(Dispatchers.Default) { encryptChanges(parts, result.tooLong) }
            val shares = if (parts.size > 1) mapOf("shares" to JsonArray(parts.drop(1).map { it.toJson() })) else emptyMap()
            val body = JsonObject(parts.first().toJson() + shares).toString()
            val answer = Json.parseToJsonElement(transport.send(pairing, keys, body)).jsonObject
            val answers = listOf(answer) + if (parts.size > 1) answer.getValue("shares").jsonArray.map { it.jsonObject } else emptyList()
            result.admin = answer["admin"]?.jsonPrimitive?.booleanOrNull == true
            require(answers.size == parts.size) { "Not one answer for each part" }

            progress.isMoving = false
            progress.isWaiting = false
            for ((part, partAnswer) in parts.zip(answers)) {
                if (part.space != null && partAnswer["refused"]?.jsonPrimitive?.booleanOrNull == true) {
                    broken += part.space
                    result.refused++
                    progress.isMoving = true
                } else {
                    apply(part, partAnswer, settled, result, progress)
                }
            }
            if (null in settled && !hasUnsent(null) && openShares().isEmpty()) {
                // Left on another device, as this sync just told
                notes.forgetLeft()
                return
            }
            // No vault got any further: the next round would be the same, and each one counts for the limit of the server
            if (progress.isWaiting && !progress.isMoving) {
                throw IOException("Sync did not settle")
            }
        }
        throw IOException("Sync did not settle")
    }

    private suspend fun apply(part: Part, answer: JsonObject, settled: MutableSet<String?>, result: Result, progress: Progress) {
        fun field(name: String) = requireNotNull(answer[name]) { "No $name in the answer" }

        val epoch = field("epoch").jsonPrimitive
        require(epoch.isString) { "No epoch in the answer" }
        if (epoch.content != part.state.epoch) {
            // Another one again: it would never end
            if (progress.renewed.add(part.space)) {
                progress.isMoving = true
            }
            progress.isWaiting = true
            notes.startOver(epoch.content, part.space)
            settled -= part.space
            return
        }
        val changes = field("changed").jsonArray.map { it.jsonObject }
        // The id and the number of each
        val places = changes.map { it.getValue("id").jsonPrimitive.content to it.getValue("seq").jsonPrimitive.long }
        // Null for one that can't be read
        val records = withContext(Dispatchers.Default) {
            changes.zip(places).map { (change, place) ->
                try {
                    part.keys.decrypt(place.first, change.getValue("data").jsonPrimitive.content)
                } catch (_: GeneralSecurityException) {
                    null
                } catch (_: RuntimeException) {
                    null
                }
            }
        }
        val received = records.zip(places).mapNotNull { (record, place) -> record?.let { it to place.second } }
        val unreadable = places.filterIndexed { index, _ -> records[index] == null }
        result.unreadable += unreadable.size
        val sent = part.pushed.associate { it.record.id to it.record }
        val accepted = field("accepted").jsonArray.map { it.jsonObject }
            .map { sent.getValue(it.getValue("id").jsonPrimitive.content) to it.getValue("seq").jsonPrimitive.long }
        val cursor = field("cursor").jsonPrimitive.long
        val isMore = field("more").jsonPrimitive.boolean
        notes.applySync(received, accepted, cursor, part.space, unreadable)
        val isSame = cursor == part.state.cursor && accepted.isEmpty()
        if (isSame && part.pushed.isNotEmpty() && progress.readAgain.add(part.space)) {
            // The server has another version of something than this device thinks, for example one that nobody could read when it
            // came, of a record that was only made here later. Reading this vault again tells its number. Once is enough.
            notes.readAgain(part.space)
            progress.isMoving = true
        } else if (!isSame || (!isMore && part.space !in settled)) {
            progress.isMoving = true
        }
        if (part.pushed.isNotEmpty() || isMore) {
            progress.isWaiting = true
        }
        if (isMore) settled -= part.space else settled += part.space
    }
}
