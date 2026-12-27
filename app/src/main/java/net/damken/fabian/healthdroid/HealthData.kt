package net.damken.fabian.healthdroid

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.UUID
import java.util.concurrent.Executors

data class Server(val id: String, val name: String, val url: String, val key: String)
data class Check(
    val name: String,
    val status: String,
    val started: Boolean,
    val sinceMillis: Long? = null,
    val lookupKey: String? = null
) {
    val isUnhealthy: Boolean
        get() = status.equals("down", true) || status.equals("grace", true) || status.equals("late", true)

    val displayStatus: String
        get() {
            val label = when (status.lowercase()) {
                "up" -> "Up"
                "down" -> "Down"
                "grace", "late" -> "Late"
                "paused" -> "Paused"
                "new" -> "New"
                else -> status.ifBlank { "Unknown" }
            }
            return if (started) "$label · Running" else label
        }
}
data class Result(val server: Server, val checks: List<Check>, val error: String?)

enum class AgeUnit { NOW, MINUTES, HOURS, DAYS }
data class RelativeAge(val unit: AgeUnit, val amount: Int)

fun relativeAge(since: Long, now: Long): RelativeAge? {
    if (since > now) return null
    val elapsed = try {
        Math.subtractExact(now, since)
    } catch (e: ArithmeticException) {
        return null
    }
    val minutes = elapsed / 60_000
    return when {
        minutes == 0L -> RelativeAge(AgeUnit.NOW, 0)
        minutes < 60 -> RelativeAge(AgeUnit.MINUTES, minutes.toInt())
        minutes < 1440 -> RelativeAge(AgeUnit.HOURS, (minutes / 60).toInt())
        else -> RelativeAge(AgeUnit.DAYS, (minutes / 1440).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }
}

fun parseTimestamp(value: String?): Long? {
    if (value.isNullOrBlank()) return null
    return try {
        OffsetDateTime.parse(value).toInstant().toEpochMilli()
    } catch (e: DateTimeParseException) {
        null
    } catch (e: ArithmeticException) {
        null
    }
}

fun scheduledSince(status: String, started: Boolean, nextPing: String?, graceSeconds: Long?, now: Long): Long? {
    val start = parseTimestamp(nextPing) ?: return null
    val since = when {
        (status.equals("grace", true) || status.equals("late", true)) && !started -> start
        status.equals("down", true) && graceSeconds != null && graceSeconds in 0..31_536_000 ->
            try {
                Math.addExact(start, graceSeconds * 1000)
            } catch (e: ArithmeticException) {
                return null
            }
        else -> return null
    }
    return since.takeIf { it <= now }
}

fun latestDownSince(flips: JSONArray, now: Long): Long? {
    if (flips.length() == 0) return null
    val latest = flips.getJSONObject(0)
    if (latest.optInt("up", -1) != 0) return null
    return parseTimestamp(latest.optString("timestamp")).let { it?.takeIf { time -> time <= now } }
}

fun downSinceFromResponse(response: String, now: Long): Long? {
    val flips = when (val decoded = JSONTokener(response).nextValue()) {
        is JSONArray -> decoded
        is JSONObject -> decoded.getJSONArray("flips")
        else -> throw org.json.JSONException("Invalid flips response")
    }
    return latestDownSince(flips, now)
}

data class WidgetRow(val name: String, val detail: String, val check: Check? = null, val error: Boolean = false)

fun widgetRows(results: List<Result>): List<WidgetRow> = results.flatMap { result ->
    when {
        result.error != null -> listOf(WidgetRow(result.server.name, result.error, error = true))
        result.checks.isEmpty() -> listOf(WidgetRow(result.server.name, "No checks"))
        else -> result.checks.map { WidgetRow(it.name, result.server.name, check = it) }
    }
}.sortedBy { it.check?.isUnhealthy != true }

fun <T> moveItem(items: List<T>, index: Int, delta: Int): List<T> {
    val target = index + delta
    if (index !in items.indices || target !in items.indices || delta !in listOf(-1, 1)) return items
    return items.toMutableList().apply { add(target, removeAt(index)) }
}

fun upsertServer(servers: List<Server>, server: Server): List<Server> =
    if (servers.any { it.id == server.id }) servers.map { if (it.id == server.id) server else it }
    else servers + server

object HealthData {
    private val executor = Executors.newSingleThreadExecutor()
    private val lock = Any()
    private var lastRequestNanos = 0L

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("health_data", Context.MODE_PRIVATE)

    fun servers(context: Context): List<Server> = synchronized(lock) {
        val array = JSONArray(prefs(context).getString("servers", "[]"))
        (0 until array.length()).map {
            val item = array.getJSONObject(it)
            Server(item.getString("id"), item.getString("name"), item.getString("url"), item.getString("key"))
        }
    }

    fun saveServer(context: Context, id: String?, name: String, url: String, key: String) {
        synchronized(lock) {
            val existing = servers(context)
            val server = Server(id ?: UUID.randomUUID().toString(), name, url, key)
            val updated = upsertServer(existing, server)
            val array = JSONArray()
            updated.forEach {
                array.put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url).put("key", it.key))
            }
            val saved = JSONObject(prefs(context).getString("results", "{}")!!)
            if (id != null) saved.remove(id)
            prefs(context).edit().putString("servers", array.toString()).putString("results", saved.toString()).apply()
        }
    }

    fun moveServer(context: Context, id: String, delta: Int) {
        synchronized(lock) {
            val current = servers(context)
            val updated = moveItem(current, current.indexOfFirst { it.id == id }, delta)
            val array = JSONArray()
            updated.forEach {
                array.put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url).put("key", it.key))
            }
            prefs(context).edit().putString("servers", array.toString()).apply()
        }
    }

    fun removeServer(context: Context, id: String) {
        synchronized(lock) {
            val array = JSONArray()
            servers(context).filterNot { it.id == id }.forEach {
                array.put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url).put("key", it.key))
            }
            val saved = JSONObject(prefs(context).getString("results", "{}")!!)
            saved.remove(id)
            prefs(context).edit().putString("servers", array.toString()).putString("results", saved.toString()).apply()
        }
    }

    fun normalizeUrl(value: String): String {
        val uri = URI(value.trim())
        require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() &&
            uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null) {
            "Enter an HTTPS server URL without credentials, query, or fragment."
        }
        return uri.toASCIIString().trimEnd('/')
    }

    fun results(context: Context): Pair<Long, List<Result>> = synchronized(lock) {
        val preferences = prefs(context)
        val saved = JSONObject(preferences.getString("results", "{}")!!)
        val results = servers(context).map { server ->
            val item = saved.optJSONObject(server.id)
            if (item == null) {
                Result(server, emptyList(), "Not refreshed yet")
            } else {
                val checks = item.getJSONArray("checks")
                Result(server, (0 until checks.length()).map { index ->
                    val check = checks.getJSONObject(index)
                    Check(check.getString("name"), check.getString("status"), check.getBoolean("started"),
                        if (check.has("since") && !check.isNull("since")) check.getLong("since") else null)
                }, item.optString("error").ifEmpty { null })
            }
        }
        preferences.getLong("updated", 0) to results
    }

    fun refresh(context: Context, done: () -> Unit = {}) {
        val app = context.applicationContext
        executor.execute {
            try {
                val fetched = servers(app).map { fetch(it) }
                saveResults(app, fetched, updateTime = true)
                ChecksWidget.renderAll(app)
                fetched.forEach { result ->
                    var rateLimited = false
                    val checks = result.checks.map { check ->
                        if (!check.status.equals("down", true) || check.sinceMillis != null ||
                            check.lookupKey == null || rateLimited) {
                            check
                        } else {
                            val since = try {
                                val response = request(result.server, "checks/${check.lookupKey}/flips/")
                                downSinceFromResponse(response, System.currentTimeMillis())
                            } catch (e: ApiException) {
                                if (e.code == 429) rateLimited = true
                                null
                            } catch (e: IOException) {
                                null
                            } catch (e: org.json.JSONException) {
                                null
                            }
                            check.copy(sinceMillis = since)
                        }
                    }
                    saveResults(app, listOf(result.copy(checks = checks)), updateTime = false)
                    ChecksWidget.renderAll(app)
                }
            } finally {
                done()
            }
        }
    }

    private fun saveResults(context: Context, results: List<Result>, updateTime: Boolean) {
        synchronized(lock) {
            val current = servers(context).associateBy { it.id }
            val preferences = prefs(context)
            val saved = JSONObject(preferences.getString("results", "{}")!!)
            results.forEach { result ->
                if (current[result.server.id] == result.server) {
                    val checks = JSONArray()
                    result.checks.forEach {
                        checks.put(JSONObject().put("name", it.name).put("status", it.status)
                            .put("started", it.started).put("since", it.sinceMillis ?: JSONObject.NULL))
                    }
                    saved.put(result.server.id, JSONObject().put("checks", checks).put("error", result.error ?: ""))
                }
            }
            val editor = preferences.edit().putString("results", saved.toString())
            if (updateTime) editor.putLong("updated", System.currentTimeMillis())
            editor.apply()
        }
    }

    private class ApiException(val code: Int) : IOException("HTTP $code")

    private fun request(server: Server, path: String): String {
        val waitNanos = 800_000_000L - (System.nanoTime() - lastRequestNanos)
        if (lastRequestNanos != 0L && waitNanos > 0) {
            try {
                Thread.sleep(waitNanos / 1_000_000, (waitNanos % 1_000_000).toInt())
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Request interrupted", e)
            }
        }
        lastRequestNanos = System.nanoTime()
        val connection = URL("${server.url}/api/v3/$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10000
            connection.readTimeout = 15000
            connection.setRequestProperty("X-Api-Key", server.key)
            connection.setRequestProperty("Accept", "application/json")
            val code = connection.responseCode
            if (code != 200) throw ApiException(code)
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun fetch(server: Server): Result {
        return try {
            val json = JSONObject(request(server, "checks/"))
            val items = json.getJSONArray("checks")
            val checks = (0 until items.length()).map { index ->
                val item = items.getJSONObject(index)
                val name = item.optString("name").ifBlank { item.optString("slug").ifBlank { "Unnamed check" } }
                val status = item.getString("status")
                val started = item.optBoolean("started", false)
                val key = item.optString("unique_key").ifBlank { item.optString("uuid") }
                    .takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) }
                Check(name, status, started,
                    scheduledSince(status, started, item.optString("next_ping"),
                        if (item.has("grace") && !item.isNull("grace")) item.optLong("grace", -1) else null,
                        System.currentTimeMillis()),
                    key)
            }
            Result(server, checks, null)
        } catch (e: ApiException) {
            Result(server, emptyList(), "HTTP ${e.code}")
        } catch (e: IOException) {
            Result(server, emptyList(), "Connection failed")
        } catch (e: org.json.JSONException) {
            Result(server, emptyList(), "Invalid API response")
        }
    }
}
