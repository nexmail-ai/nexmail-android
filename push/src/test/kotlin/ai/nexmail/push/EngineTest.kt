package ai.nexmail.push

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Date

private val KEY = "nxa_" + "a".repeat(32)
private val CONFIG = FirebaseConfig("p", "1:2:android:3", "k", "2")

class EngineTest {
    private var saved: InstallState? = null
    private var clock = 1_800_000_000_000L
    private val errors = mutableListOf<NexmailError>()
    private val configs = mutableListOf<FirebaseConfig>()
    private val calls = mutableListOf<Pair<String, JSONObject?>>()
    private val answers = mutableMapOf<String, MutableList<Answer>>()
    private val timers = mutableListOf<() -> Unit>()
    private var during: (String) -> Unit = {}
    private var config: FirebaseConfig? = CONFIG

    private val paths get() = calls.map { it.first }

    private fun engine() = Engine(
        store = object : StateStore {
            // Through JSON, as the file does.
            override fun load() = saved?.let { InstallState.of(JSONObject(it.toJson().toString())) }
            override fun save(state: InstallState) {
                saved = state
            }
        },
        transport = { path, _, body ->
            calls += path to body
            during(path)
            answers[path]?.removeFirstOrNull()
                ?: Answer.Ok(JSONObject().putOpt("firebase", config?.toJson()))
        },
        scheduler = object : Scheduler {
            override fun state(run: () -> Unit) = run()
            override fun network(run: () -> Unit) = run()
            override fun later(delayMs: Long, run: () -> Unit) {
                timers += run
            }
        },
        now = { clock },
        onFirebase = { configs += it },
        report = { errors += it },
    )

    private fun started() = engine().also { it.start(KEY) }

    private fun answer(path: String, vararg given: Answer) {
        answers[path] = given.toMutableList()
    }

    @Test
    fun `gets Firebase, registers, then logs in`() {
        val engine = engine()
        engine.login("u1", "s")
        assertTrue(engine.start(KEY))
        assertEquals(listOf("config", "register", "login"), paths)
        assertEquals(listOf(CONFIG), configs)
        assertEquals("u1", calls[2].second?.getString("userId"))
        assertEquals(calls[1].second?.getString("installId"), calls[2].second?.getString("installId"))
        assertNull("the signature is not kept once used", saved?.pendingPerson)
    }

    @Test
    fun `refuses a secret key and a wrong one`() {
        assertFalse(engine().start("nxm_secret"))
        assertFalse(engine().start("nxa_short"))
        assertEquals(listOf(NexmailError.SecretKeyInApp, NexmailError.InvalidAppKey), errors)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `an offline login then logout only logs out`() {
        val engine = started()
        calls.clear()
        answer("login", Answer.Later())
        engine.login("u1", "s")
        engine.logout()
        assertEquals(listOf("login", "logout"), paths)
        assertNull(saved?.userId)
    }

    @Test
    fun `a logout during a login still logs out`() {
        val engine = started()
        during = { if (it == "login") engine.logout() }
        engine.login("u1", "s")
        assertEquals(listOf("login", "logout"), paths.takeLast(2))
        assertNull(saved?.userId)
    }

    @Test
    fun `a refused login still takes the last person off`() {
        val engine = started()
        engine.login("u1", "s")
        calls.clear()
        answer("login", Answer.Refused("invalid_signature"))
        engine.login("u2", "bad")
        assertEquals(listOf("login", "logout"), paths)
        assertEquals(listOf(NexmailError.InvalidSignature), errors)
    }

    @Test
    fun `a login at each start is sent once a day`() {
        val engine = started()
        engine.login("u1", "s")
        calls.clear()
        engine.login("u1", "s")
        assertTrue(calls.isEmpty())
        clock += Engine.REFRESH_EVERY_MS
        engine.login("u1", "s")
        assertEquals(listOf("config", "register", "login"), paths)
    }

    @Test
    fun `registers again when the server forgot the install, but never loops`() {
        val engine = started()
        calls.clear()
        answer("login", Answer.Refused("not_registered"))
        engine.login("u1", "s")
        assertEquals(listOf("login", "register", "login"), paths)
        assertEquals("u1", saved?.userId)

        calls.clear()
        answer("login", *Array(5) { Answer.Refused("not_registered") })
        engine.login("u2", "s")
        assertEquals(listOf("login", "register", "login", "logout"), paths)
        assertEquals(listOf(NexmailError.Refused("not_registered")), errors)
    }

    @Test
    fun `a refused app asks once until the next foreground`() {
        answer("config", Answer.Refused("unauthorized"))
        val engine = started()
        engine.setToken("t")
        assertEquals(listOf("config"), paths)
        assertEquals(listOf(NexmailError.InvalidAppKey), errors)
        engine.resume()
        assertEquals(listOf("config", "config", "register"), paths)
    }

    @Test
    fun `without Firebase files it still registers, and looks again next time`() {
        config = null
        val engine = started()
        engine.login("u1", "s")
        assertEquals(listOf("config", "register", "login"), paths)
        assertEquals(listOf(NexmailError.FirebaseNotSetUp), errors)
        config = CONFIG
        engine.resume()
        assertEquals("config", paths.last())
        assertEquals(listOf(CONFIG), configs)
    }

    @Test
    fun `waits as long as the server asks, then tries by itself`() {
        answer("config", Answer.Later(60))
        val engine = started()
        engine.setToken("t")
        assertEquals(listOf("config"), paths)
        clock += 60_000
        timers.single()()
        assertEquals(listOf("config", "config", "register"), paths)
    }

    @Test
    fun `sends only a changed registration`() {
        val engine = started()
        engine.setToken("t")
        calls.clear()
        engine.setToken("t")
        engine.describe(Registration())
        assertTrue(calls.isEmpty())
        engine.describe(Registration(permission = "granted"))
        assertEquals("t", calls.last().second?.getString("token"))
        assertEquals("granted", calls.last().second?.getString("permission"))
        assertFalse(calls.last().second!!.has("badge"))
        engine.badgeCleared()
        assertEquals(0, calls.last().second?.getInt("badge"))
        assertEquals(false, saved?.badgeCleared)
    }

    @Test
    fun `an open outlives the app`() {
        val first = started()
        answer("opened", Answer.Later())
        first.opened("m1")
        calls.clear()
        configs.clear()
        started()
        assertEquals(listOf("opened"), paths)
        assertEquals("Firebase starts from what is saved", listOf(CONFIG), configs)
        assertEquals(emptyList<String>(), saved?.pendingOpens)
    }

    @Test
    fun `another app key starts over`() {
        started()
        val first = saved?.installId
        engine().start("nxa_" + "b".repeat(32))
        assertNotEquals(first, saved?.installId)
    }

    @Test
    fun `refuses a user ID the server would`() {
        val engine = started()
        listOf("", " u1", "u1\n", "u\n1", "x".repeat(256)).forEach { engine.login(it, "s") }
        assertEquals(List(5) { NexmailError.InvalidUserId }, errors)
        assertEquals(listOf("config", "register"), paths)
    }

    private fun loggedIn() = started().also {
        it.login("u1", "s")
        calls.clear()
    }

    private fun events(call: Int) = calls[call].second!!.getJSONArray("events").let { all ->
        (0 until all.length()).map { all.getJSONObject(it) }
    }

    private fun names(call: Int) = events(call).map { it.getString("name") }

    private fun Engine.track(name: String) = track(name, emptyMap(), null)

    @Test
    fun `the first event goes at once and the next ones together`() {
        val engine = loggedIn()
        engine.track("A", mapOf("n" to 1, "at" to Date(clock), "list" to listOf("x", null)), 2.5)
        val event = events(0).single()
        assertEquals("2027-01-15T08:00:00.000Z", event.getString("time"))
        assertEquals(2.5, event.getDouble("value"), 0.0)
        assertEquals("2027-01-15T08:00:00.000Z", event.getJSONObject("properties").getString("at"))
        engine.track("B")
        engine.track("C")
        assertEquals(listOf("events"), paths)
        clock += Engine.EVENTS_EVERY_MS
        timers.last()()
        assertEquals(listOf("events", "events"), paths)
        assertEquals(listOf("B", "C"), names(1))
        assertEquals(emptyList<Note>(), saved?.notes)
    }

    @Test
    fun `events before a login go to whoever logs in`() {
        val engine = started()
        calls.clear()
        engine.track("Opened App")
        assertTrue(calls.isEmpty())
        engine.login("u1", "s", "a@x.test")
        assertEquals(listOf("login", "events"), paths)
        assertEquals("a@x.test", calls[0].second?.getString("email"))
        assertEquals("u1", calls[1].second?.getString("userId"))
    }

    @Test
    fun `events stay with the person who made them`() {
        val engine = loggedIn()
        engine.track("First")
        engine.track("Last")
        engine.login("u2", "s")
        engine.track("Theirs")
        engine.flush()
        assertEquals(listOf("events", "events", "login", "events"), paths)
        assertEquals(listOf("Last"), names(1))
        assertEquals("u1", calls[1].second?.getString("userId"))
        assertEquals(listOf("Theirs"), names(3))
        assertEquals("u2", calls[3].second?.getString("userId"))
    }

    @Test
    fun `events that cannot be sent never hold up a logout`() {
        val engine = loggedIn()
        answer("events", Answer.Later(600))
        engine.track("A")
        engine.logout()
        assertEquals(listOf("events", "logout"), paths)
        assertEquals("kept for when they are back", listOf("u1"), saved?.notes?.map { it.userId })
        clock += 601_000
        engine.login("u1", "s")
        assertEquals(listOf("events", "logout", "login", "events"), paths)
    }

    @Test
    fun `a login the server forgot keeps the events`() {
        val engine = loggedIn()
        answer("events", Answer.Refused("not_logged_in"))
        engine.track("A")
        assertEquals(listOf("events"), paths)
        engine.login("u1", "s")
        assertEquals(listOf("events", "login", "events"), paths)
        assertTrue(errors.isEmpty())
    }

    @Test
    fun `says which event was refused`() {
        val engine = loggedIn()
        engine.track("Kept")
        engine.track("Placed Order")
        val refused = JSONObject().put("id", saved!!.notes.single().id).put("reason", "refused_metric")
        answer("events", Answer.Ok(JSONObject().put("rejected", JSONArray(listOf(refused)))))
        engine.flush()
        assertEquals(listOf(NexmailError.EventRefused("Placed Order", "refused_metric")), errors)
        assertEquals(emptyList<Note>(), saved?.notes)
    }

    @Test
    fun `identify at each start is sent once unless it changed`() {
        val engine = loggedIn()
        engine.identify("Ana", null, mapOf("plan" to "pro"))
        engine.identify("Ana", null, mapOf("plan" to "pro"))
        assertEquals(listOf("identify"), paths)
        assertEquals("Ana", calls[0].second?.getString("firstName"))
        assertEquals("pro", calls[0].second?.getJSONObject("properties")?.getString("plan"))
        engine.identify("Ana", null, mapOf("plan" to null))
        assertEquals(listOf("identify", "identify"), paths)
        assertTrue("a null removes one", calls[1].second!!.getJSONObject("properties").isNull("plan"))
    }

    @Test
    fun `refuses properties JSON cannot hold`() {
        val engine = loggedIn()
        engine.track("A", mapOf("view" to Any()), null)
        engine.track("A", mapOf("n" to Double.NaN), null)
        engine.track("A", emptyMap(), Double.POSITIVE_INFINITY)
        engine.identify(null, null, mapOf("x" to "x".repeat(9000)))
        assertEquals(List(4) { NexmailError.InvalidProperties }, errors)
        assertTrue(calls.isEmpty())
    }
}

class PartsTest {
    @Test
    fun `reads a push`() {
        val push = NexmailNotification.parse("""{"messageId":"m1","url":"/a?b=1","data":{"n":1}}""")!!
        assertEquals("m1", push.messageId)
        assertEquals("/a?b=1", push.url)
        assertEquals(1, push.data.getInt("n"))
        assertNull(NexmailNotification.parse(null))
        assertNull(NexmailNotification.parse("not json"))
    }

    @Test
    fun `reads an answer`() {
        val refusal = """{"error":{"code":"invalid_signature","message":"x"}}"""
        assertTrue(HttpTransport.answer(200, null, """{"data":{}}""") is Answer.Ok)
        assertEquals(Answer.Refused("invalid_signature"), HttpTransport.answer(403, null, refusal))
        assertEquals(Answer.Later(7), HttpTransport.answer(429, "7", refusal))
        assertEquals(Answer.Later(), HttpTransport.answer(503, null, refusal))
        assertEquals("a Wi-Fi sign-in page", Answer.Later(), HttpTransport.answer(200, null, "<html>"))
        assertEquals(Answer.Later(), HttpTransport.answer(302, null, ""))
    }

    @Test
    fun `the file survives, and a broken one starts over`() {
        val folder = Files.createTempDirectory("nexmail").toFile()
        try {
            val file = File(folder, "a/state.json")
            val store = FileStateStore(file)
            assertNull(store.load())
            val state = InstallState(KEY, firebase = CONFIG, pendingPerson = Person(null, null), pendingOpens = listOf("m"), notes = listOf(Note(userId = "u", event = "E", value = 2.0, time = 5, properties = "{}")))
            store.save(InstallState(KEY))
            store.save(state)
            assertEquals(state, store.load())
            file.writeText("not json")
            assertNull(store.load())
        } finally {
            folder.deleteRecursively()
        }
    }
}
