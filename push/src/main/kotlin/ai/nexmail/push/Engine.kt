package ai.nexmail.push

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

internal const val SDK_VERSION = "0.1.0"

internal interface Scheduler {
    /** One at a time, in the order given: everything that touches the state. */
    fun state(run: () -> Unit)

    /** Off the state's thread, so a slow request never holds up a logout. */
    fun network(run: () -> Unit)

    /** Back on the state's thread, after a while. */
    fun later(delayMs: Long, run: () -> Unit)
}

/**
 * Keeps the server in step with this install. Callers change the stored state,
 * in order; one request at a time then sends whatever the server lacks, and is
 * tried again until the server has it.
 */
internal class Engine(
    private val store: StateStore,
    private val transport: Transport,
    private val scheduler: Scheduler,
    private val now: () -> Long = System::currentTimeMillis,
    private val onFirebase: (FirebaseConfig) -> Unit,
    private val report: (NexmailError) -> Unit,
) {
    // All below belong to the state's thread.
    private var state: InstallState? = null

    /** Changes made before there was an app key. */
    private val waiting = mutableListOf<(InstallState) -> InstallState>()
    private var busy = false
    private var failures = 0
    private var retries = 0
    private var notBefore = 0L
    private var registeredAgain = false

    /** The server refused the app itself; only a start or a foreground asks again. */
    private var halted = false

    /** What people do waits on its own, so it never holds up a login or a logout. */
    private var notesAfter = 0L
    private var notesFailures = 0
    private var firebaseMissing = false

    /** False when the key is refused here. */
    fun start(given: String): Boolean {
        val key = given.trim()
        if (key.startsWith("nxm_")) {
            report(NexmailError.SecretKeyInApp)
            return false
        }
        if (!APP_KEY.matches(key)) {
            report(NexmailError.InvalidAppKey)
            return false
        }
        scheduler.state {
            if (state?.appKey != key) {
                val opened = store.load()?.takeIf { it.appKey == key } ?: InstallState(key)
                state = opened
                store.save(opened)
                opened.firebase?.let(onFirebase)
                val changes = waiting.toList()
                waiting.clear()
                changes.forEach(::mutate)
            }
            wake()
        }
        return true
    }

    /** Each time the app comes to the front. */
    fun resume() = scheduler.state(::wake)

    private fun wake() {
        halted = false
        firebaseMissing = false
        flushNow()
    }

    /** The app is leaving the screen: send now what was waiting for company. */
    fun flush() = scheduler.state(::flushNow)

    private fun flushNow() {
        if (notesFailures == 0) notesAfter = 0
        kick()
    }

    /** Everything but the token, which comes on its own. */
    fun describe(phone: Registration) =
        edit { it.copy(registration = phone.copy(token = it.registration.token)) }

    fun setToken(token: String) = edit { it.copy(registration = it.registration.copy(token = token)) }

    fun badgeCleared() = edit { it.copy(badgeCleared = true) }

    fun login(userId: String, signature: String?, email: String? = null) {
        val fine = userId.isNotEmpty() && userId.codePointCount(0, userId.length) <= 255 &&
            userId.trim() == userId && '\u0000' !in userId && '\n' !in userId
        if (!fine) return report(NexmailError.InvalidUserId)
        edit { before ->
            // What was done before signing in was done by whoever signs in.
            val it = before.copy(notes = before.notes.map { n -> if (n.userId == null) n.copy(userId = userId) else n })
            // Apps call login at every start; once a day is enough.
            if (it.pendingPerson == null && it.userId == userId && it.email == email && fresh(it.loggedInAt)) {
                it
            } else {
                it.copy(pendingPerson = Person(userId, signature, email))
            }
        }
    }

    fun identify(firstName: String?, lastName: String?, properties: Map<String, Any?>) {
        val json = Properties.json(properties) ?: return report(NexmailError.InvalidProperties)
        edit {
            val note = Note(
                userId = it.person,
                firstName = firstName,
                lastName = lastName,
                properties = json.takeIf { properties.isNotEmpty() },
            )
            // Apps say this at every start too.
            val last = it.notes.lastOrNull { n -> n.event == null } ?: it.identified.takeIf { _ -> fresh(it.identifiedAt) }
            if (last?.repeats(note) == true) it else it.keep(note)
        }
    }

    fun track(given: String, properties: Map<String, Any?>, value: Double?) {
        val name = given.trim()
        if (name.isEmpty()) return report(NexmailError.EventRefused(name, "invalid_metric"))
        val json = Properties.json(properties).takeIf { value?.isFinite() ?: true }
            ?: return report(NexmailError.InvalidProperties)
        val time = now()
        edit {
            it.keep(
                Note(
                    userId = it.person,
                    event = name,
                    value = value,
                    time = time,
                    properties = json.takeIf { properties.isNotEmpty() },
                ),
            )
        }
    }

    private fun InstallState.keep(note: Note) = copy(notes = (notes + note).takeLast(NOTES_KEPT))

    fun logout() = edit {
        if (it.pendingPerson == null && it.userId == null) it else it.copy(pendingPerson = Person(null, null))
    }

    fun opened(messageId: String) = edit {
        if (messageId in it.pendingOpens) {
            it
        } else {
            it.copy(pendingOpens = (it.pendingOpens + messageId).takeLast(OPENS_KEPT))
        }
    }

    private fun edit(change: (InstallState) -> InstallState) = scheduler.state {
        if (state == null) waiting += change else mutate(change)
        kick()
    }

    private fun mutate(change: (InstallState) -> InstallState) {
        val before = state ?: return
        val after = change(before)
        if (after == before) return
        state = after
        store.save(after)
    }

    /** A time ahead of the clock is a clock that was wrong. */
    private fun fresh(at: Long?): Boolean = at != null && now() - at in 0 until REFRESH_EVERY_MS

    private sealed class Step {
        data object Firebase : Step()
        data class Register(val registration: Registration, val badgeCleared: Boolean) : Step()
        data class SignIn(val person: Person) : Step()
        data class Opened(val messageId: String) : Step()
        data class Notes(val notes: List<Note>) : Step()
    }

    private fun next(s: InstallState): Step? = when {
        halted -> null
        !firebaseMissing && (s.firebase == null || !fresh(s.firebaseAt)) -> Step.Firebase
        !fresh(s.registeredAt) || s.registration != s.registered || s.badgeCleared ->
            Step.Register(s.registration, s.badgeCleared)
        // What the last person did goes out while they are still signed in.
        s.pendingPerson != null ->
            due(s).takeIf { s.pendingPerson.userId != s.userId } ?: Step.SignIn(s.pendingPerson)
        else -> s.pendingOpens.firstOrNull()?.let(Step::Opened) ?: due(s)
    }

    /**
     * The next notes of the person signed in, when it is time for them: one the
     * app said about them, or events together.
     */
    private fun due(s: InstallState): Step.Notes? {
        val theirs = s.notes.filter { it.userId != null && it.userId == s.userId }
        val first = theirs.firstOrNull() ?: return null
        val inHurry = notesFailures == 0 &&
            (s.pendingPerson != null || first.event == null || theirs.size >= EVENTS_TOGETHER)
        if (!inHurry && now() < notesAfter) return null
        return Step.Notes(
            if (first.event == null) listOf(first) else theirs.takeWhile { it.event != null }.take(EVENTS_TOGETHER),
        )
    }

    private fun kick() {
        val s = state ?: return
        if (busy || now() < notBefore) return
        val step = next(s)
        if (step == null) {
            registeredAgain = false
            return
        }
        busy = true
        val (path, body) = request(step, s)
        scheduler.network {
            val answer = transport.send(path, s.appKey, body)
            scheduler.state {
                busy = false
                take(step, answer)
            }
        }
    }

    private fun request(step: Step, s: InstallState): Pair<String, JSONObject?> {
        val body = JSONObject().put("installId", s.installId)
        return when (step) {
            Step.Firebase -> "config" to null
            is Step.Register -> "register" to step.registration.toJson()
                .put("installId", s.installId)
                .put("platform", "android")
                .put("sdkVersion", SDK_VERSION)
                .apply { if (step.badgeCleared) put("badge", 0) }
            is Step.SignIn ->
                (if (step.person.userId == null) "logout" else "login") to body
                    .putOpt("userId", step.person.userId)
                    .putOpt("signature", step.person.signature)
                    .putOpt("email", step.person.email)
            is Step.Opened -> "opened" to body.put("messageId", step.messageId)
            is Step.Notes -> describe(step.notes, body.putOpt("userId", s.userId))
        }
    }

    private fun describe(notes: List<Note>, body: JSONObject): Pair<String, JSONObject> {
        val first = notes.first()
        if (first.event == null) {
            return "identify" to body
                .putOpt("firstName", first.firstName)
                .putOpt("lastName", first.lastName)
                .putOpt("properties", first.properties?.let(::JSONObject))
        }
        val events = notes.map {
            JSONObject()
                .put("id", it.id)
                .put("name", it.event)
                .put("time", Properties.iso(it.time ?: now()))
                .putOpt("value", it.value)
                .putOpt("properties", it.properties?.let(::JSONObject))
        }
        return "events" to body.put("sentAt", Properties.iso(now())).put("events", JSONArray(events))
    }

    private fun take(step: Step, answer: Answer) {
        when (answer) {
            is Answer.Ok -> {
                failures = 0
                notBefore = 0
                accept(step, answer.data)
            }
            // The rest waits for the retry, or for the app's next change.
            is Answer.Later -> {
                if (step !is Step.Notes) return wait(answer.afterSeconds)
                // Only these wait: a logout must not.
                notesFailures++
                holdNotes(max(asked(answer.afterSeconds), backoff(notesFailures)))
            }
            is Answer.Refused -> when {
                answer.code == "not_registered" && !registeredAgain -> {
                    // The server no longer has this install.
                    registeredAgain = true
                    mutate { it.copy(registeredAt = null, loggedInAt = null) }
                }
                // They are sent once the app logs the person in again.
                answer.code == "not_logged_in" && step is Step.Notes ->
                    mutate { it.copy(userId = null, loggedInAt = null) }
                else -> refuse(step, answer.code)
            }
        }
        kick()
    }

    private fun accept(step: Step, data: JSONObject) {
        when (step) {
            Step.Firebase -> {
                val config = FirebaseConfig.of(data.optJSONObject("firebase"))
                if (config == null) {
                    firebaseMissing = true
                    report(NexmailError.FirebaseNotSetUp)
                } else {
                    val changed = config != state?.firebase
                    mutate { it.copy(firebase = config, firebaseAt = now()) }
                    if (changed) onFirebase(config)
                }
            }
            is Step.Register -> mutate {
                it.copy(
                    registered = step.registration,
                    registeredAt = now(),
                    badgeCleared = it.badgeCleared && !step.badgeCleared,
                )
            }
            is Step.SignIn -> mutate {
                it.copy(
                    // Kept when the app asked for something else in the meantime.
                    pendingPerson = it.pendingPerson.takeIf { wish -> wish != step.person },
                    userId = step.person.userId,
                    email = step.person.email,
                    loggedInAt = step.person.userId?.let { now() },
                )
            }
            is Step.Opened -> forget(step)
            is Step.Notes -> {
                notesFailures = 0
                forget(step)
                val first = step.notes.first()
                if (first.event == null) {
                    mutate { it.copy(identified = first, identifiedAt = now()) }
                } else {
                    reportRefused(step.notes, data.optJSONArray("rejected") ?: JSONArray())
                    holdNotes(EVENTS_EVERY_MS)
                }
            }
        }
    }

    private fun reportRefused(notes: List<Note>, refused: JSONArray) {
        for (i in 0 until refused.length()) {
            val one = refused.optJSONObject(i) ?: continue
            val name = notes.find { it.id == one.text("id") }?.event ?: continue
            report(NexmailError.EventRefused(name, one.text("reason") ?: "refused"))
        }
    }

    private fun forget(step: Step.Notes) {
        val ids = step.notes.map { it.id }.toSet()
        mutate { it.copy(notes = it.notes.filter { n -> n.id !in ids }) }
    }

    private fun holdNotes(delayMs: Long) {
        notesAfter = now() + delayMs
        scheduler.later(delayMs, ::kick)
    }

    private fun forget(step: Step.Opened) = mutate { it.copy(pendingOpens = it.pendingOpens - step.messageId) }

    private fun refuse(step: Step, code: String) {
        when {
            code == "unauthorized" || code == "secret_key_in_app" -> halted = true
            step is Step.Firebase || step is Step.Register -> halted = true
            step is Step.SignIn -> mutate {
                // Someone else is using the phone now, so the last person's pushes
                // must stop even though this login failed.
                val leaves = step.person.userId != null && it.userId != null && it.userId != step.person.userId
                when {
                    it.pendingPerson != step.person -> it
                    leaves -> it.copy(pendingPerson = Person(null, null))
                    else -> it.copy(pendingPerson = null)
                }
            }
            step is Step.Opened -> forget(step)
            step is Step.Notes -> forget(step)
        }
        report(
            when (code) {
                "unauthorized" -> NexmailError.InvalidAppKey
                "secret_key_in_app" -> NexmailError.SecretKeyInApp
                "invalid_signature" -> NexmailError.InvalidSignature
                else -> NexmailError.Refused(code)
            },
        )
    }

    /** Doubles from 2 seconds to 5 minutes, or as long as the server asked for. */
    private fun wait(afterSeconds: Long?) {
        failures++
        val asked = asked(afterSeconds)
        // Held to only when the server asked: a new change may try at once.
        notBefore = if (asked > 0) now() + asked else 0
        val mine = ++retries
        scheduler.later(max(asked, backoff(failures))) { if (mine == retries) kick() }
    }

    private fun asked(afterSeconds: Long?) = min(max(afterSeconds ?: 0, 0), 86_400) * 1000

    private fun backoff(failures: Int) =
        min(1000L shl min(failures, 10), LONGEST_WAIT_MS) * (75..125).random() / 100

    companion object {
        const val REFRESH_EVERY_MS = 24 * 60 * 60 * 1000L
        const val OPENS_KEPT = 50
        const val NOTES_KEPT = 500

        /** What the server takes at once. */
        const val EVENTS_TOGETHER = 25

        /** The first event goes at once; those soon after it go together. */
        const val EVENTS_EVERY_MS = 5000L
        private const val LONGEST_WAIT_MS = 300_000L
        private val APP_KEY = Regex("nxa_[A-Za-z0-9]{32}")
    }
}
