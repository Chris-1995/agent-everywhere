package de.hohlbein.agenteverywhere.shared

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

class HttpBridgeClient(
    private val baseUrl: String = DEFAULT_BRIDGE_URL,
) : BridgeClient {
    override fun sessions(limit: Int): List<Session> {
        val array = JSONObject(request("GET", "/sessions?limit=$limit"))
            .optJSONArray("sessions") ?: JSONArray()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id")
            if (id.isEmpty()) null else Session(id, item.optString("title", "(untitled)"))
        }
    }

    override fun history(sessionId: String, limit: Int): List<Message> {
        val array = JSONObject(request("GET", "/sessions/$sessionId/history?limit=$limit"))
            .optJSONArray("messages") ?: JSONArray()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            Message(
                role = item.optString("role"),
                text = item.optString("text"),
                time = item.optLong("time", 0L),
            )
        }
    }

    override fun say(sessionId: String, text: String): Reply {
        val body = JSONObject().put("text", text).toString()
        // The bridge waits up to 120 s for the turn; keep the read timeout above that.
        val response = JSONObject(
            request("POST", "/sessions/$sessionId/say", body, readTimeoutMs = 130_000),
        )
        val user = response.optJSONObject("user") ?: JSONObject()
        return Reply(
            answer = response.optString("answer"),
            user = Message(
                role = "user",
                text = user.optString("text", text),
                time = user.optLong("time", 0L),
            ),
            time = response.optLong("time", 0L),
        )
    }

    private fun request(
        method: String,
        path: String,
        body: String? = null,
        readTimeoutMs: Int = 30_000,
    ): String {
        val connection = URL(baseUrl.trimEnd('/') + path)
            .openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 5_000
        connection.readTimeout = readTimeoutMs
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
        }
        return try {
            if (body != null) {
                connection.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(body) }
            }
            val status = connection.responseCode
            if (status !in 200..299) {
                val errorBody = connection.errorStream?.bufferedReader()?.use { it.readText() }
                throw IOException(errorMessage(errorBody, status))
            }
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun errorMessage(body: String?, status: Int): String {
        val error = runCatching { JSONObject(body.orEmpty()).optString("error") }.getOrNull()
        return if (error.isNullOrEmpty()) "bridge returned HTTP $status" else error
    }
}
