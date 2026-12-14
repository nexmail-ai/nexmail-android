package ai.nexmail.push

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

/** A string that is there, unlike optString, which makes one up. */
internal fun JSONObject.text(name: String): String? = opt(name) as? String

private fun JSONObject.time(name: String): Long? = (opt(name) as? Number)?.toLong()

/** What the server is told about this install. It keeps the stored value for a null. */
internal data class Registration(
    val token: String? = null,
    val permission: String? = null,
    val appVersion: String? = null,
    val osVersion: String? = null,
    val deviceModel: String? = null,
    val locale: String? = null,
    val timezone: String? = null,
) {
    /** A null is left out. */
    fun toJson(): JSONObject = JSONObject()
        .putOpt("token", token)
        .putOpt("permission", permission)
        .putOpt("appVersion", appVersion)
        .putOpt("osVersion", osVersion)
        .putOpt("deviceModel", deviceModel)
        .putOpt("locale", locale)
        .putOpt("timezone", timezone)

    companion object {
        fun of(json: JSONObject): Registration = Registration(
            token = json.text("token"),
            permission = json.text("permission"),
            appVersion = json.text("appVersion"),
            osVersion = json.text("osVersion"),
            deviceModel = json.text("deviceModel"),
            locale = json.text("locale"),
            timezone = json.text("timezone"),
        )
    }
}

/**
 * Who should be signed in here; a null userId is nobody. Only the latest wish is
 * kept, so a login and a logout made offline can never arrive in the wrong order.
 */
internal data class Person(val userId: String?, val signature: String?, val email: String? = null)

/**
 * Something the app said about a person, or that they did. It stays with the
 * person it was made for; a null userId until somebody logs in.
 */
internal data class Note(
    val id: String = UUID.randomUUID().toString(),
    val userId: String?,
    /** An event's name; null for what the app said about the person. */
    val event: String? = null,
    val value: Double? = null,
    val time: Long? = null,
    val firstName: String? = null,
    val lastName: String? = null,
    /** A JSON object. */
    val properties: String? = null,
) {
    /** Whether it says the same thing, whenever it was said. */
    fun repeats(other: Note): Boolean = copy(id = other.id, time = other.time) == other

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .putOpt("userId", userId)
        .putOpt("event", event)
        .putOpt("value", value)
        .putOpt("time", time)
        .putOpt("firstName", firstName)
        .putOpt("lastName", lastName)
        .putOpt("properties", properties)

    companion object {
        fun of(json: JSONObject): Note? {
            return Note(
                id = json.text("id") ?: return null,
                userId = json.text("userId"),
                event = json.text("event"),
                value = (json.opt("value") as? Number)?.toDouble(),
                time = json.time("time"),
                firstName = json.text("firstName"),
                lastName = json.text("lastName"),
                properties = json.text("properties"),
            )
        }
    }
}

/** What Firebase is started with, from the brand's google-services.json. */
internal data class FirebaseConfig(
    val projectId: String,
    val applicationId: String,
    val apiKey: String,
    val senderId: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("projectId", projectId)
        .put("applicationId", applicationId)
        .put("apiKey", apiKey)
        .put("senderId", senderId)

    companion object {
        fun of(json: JSONObject?): FirebaseConfig? {
            return FirebaseConfig(
                projectId = json?.text("projectId") ?: return null,
                applicationId = json.text("applicationId") ?: return null,
                apiKey = json.text("apiKey") ?: return null,
                senderId = json.text("senderId") ?: return null,
            )
        }
    }
}

internal data class InstallState(
    val appKey: String,
    val installId: String = UUID.randomUUID().toString(),
    val firebase: FirebaseConfig? = null,
    val firebaseAt: Long? = null,
    val registration: Registration = Registration(),
    /** What the server last accepted, and when. */
    val registered: Registration? = null,
    val registeredAt: Long? = null,
    /** Tell the server nothing is unread. */
    val badgeCleared: Boolean = false,
    /** Still to be told to the server. */
    val pendingPerson: Person? = null,
    val userId: String? = null,
    val email: String? = null,
    val loggedInAt: Long? = null,
    /** What the person did and what the app said about them, still to be sent, oldest first. */
    val notes: List<Note> = emptyList(),
    /** What the server last took about the person, so saying it at each start costs nothing. */
    val identified: Note? = null,
    val identifiedAt: Long? = null,
    /** Message IDs of opens still to be reported, oldest first. */
    val pendingOpens: List<String> = emptyList(),
) {
    /** Who is using the app, whether or not the server knows yet. */
    val person: String? get() = if (pendingPerson != null) pendingPerson.userId else userId

    fun toJson(): JSONObject = JSONObject()
        .put("appKey", appKey)
        .put("installId", installId)
        .putOpt("firebase", firebase?.toJson())
        .putOpt("firebaseAt", firebaseAt)
        .put("registration", registration.toJson())
        .putOpt("registered", registered?.toJson())
        .putOpt("registeredAt", registeredAt)
        .put("badgeCleared", badgeCleared)
        .putOpt("pendingPerson", pendingPerson?.let {
            JSONObject().putOpt("userId", it.userId).putOpt("signature", it.signature).putOpt("email", it.email)
        })
        .putOpt("userId", userId)
        .putOpt("email", email)
        .putOpt("loggedInAt", loggedInAt)
        .put("notes", JSONArray(notes.map(Note::toJson)))
        .putOpt("identified", identified?.toJson())
        .putOpt("identifiedAt", identifiedAt)
        .put("pendingOpens", JSONArray(pendingOpens))

    companion object {
        fun of(json: JSONObject): InstallState? {
            val opens = json.optJSONArray("pendingOpens") ?: JSONArray()
            val notes = json.optJSONArray("notes") ?: JSONArray()
            return InstallState(
                appKey = json.text("appKey") ?: return null,
                installId = json.text("installId") ?: return null,
                firebase = FirebaseConfig.of(json.optJSONObject("firebase")),
                firebaseAt = json.time("firebaseAt"),
                registration = Registration.of(json.optJSONObject("registration") ?: JSONObject()),
                registered = json.optJSONObject("registered")?.let(Registration::of),
                registeredAt = json.time("registeredAt"),
                badgeCleared = json.optBoolean("badgeCleared"),
                pendingPerson = json.optJSONObject("pendingPerson")
                    ?.let { Person(it.text("userId"), it.text("signature"), it.text("email")) },
                userId = json.text("userId"),
                email = json.text("email"),
                loggedInAt = json.time("loggedInAt"),
                notes = (0 until notes.length()).mapNotNull { notes.optJSONObject(it)?.let(Note::of) },
                identified = json.optJSONObject("identified")?.let(Note::of),
                identifiedAt = json.time("identifiedAt"),
                pendingOpens = (0 until opens.length()).mapNotNull { opens.opt(it) as? String },
            )
        }
    }
}

internal interface StateStore {
    /** Null: nothing saved, or nothing readable. */
    fun load(): InstallState?

    fun save(state: InstallState)
}

/**
 * One file in the app's no-backup folder: a backup put on a second phone would
 * give both the same install.
 */
internal class FileStateStore(private val file: File) : StateStore {
    override fun load(): InstallState? = try {
        if (file.exists()) InstallState.of(JSONObject(file.readText())) else null
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    }

    override fun save(state: InstallState) {
        // Written beside it and moved over, so a crash leaves the old one whole.
        val next = File(file.path + ".new")
        try {
            file.parentFile?.mkdirs()
            next.writeText(state.toJson().toString())
            if (!next.renameTo(file)) Log.error("Could not save the push state")
        } catch (_: IOException) {
            Log.error("Could not save the push state")
        }
    }
}
