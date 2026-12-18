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
        val array = JSONObject(get("/sessions?limit=$limit"))
            .optJSONArray("sessions") ?: JSONArray()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id")
            if (id.isEmpty()) null else Session(id, item.optString("title", "(untitled)"))
        }
    }

    override fun history(sessionId: String, limit: Int): List<Message> {
        val array = JSONObject(get("/sessions/$sessionId/history?limit=$limit"))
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

    private fun get(path: String): String {
        val connection = URL(baseUrl.trimEnd('/') + path)
            .openConnection() as HttpURLConnection
        connection.connectTimeout = 5_000
        connection.readTimeout = 30_000
        return try {
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("bridge returned HTTP $status")
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}
