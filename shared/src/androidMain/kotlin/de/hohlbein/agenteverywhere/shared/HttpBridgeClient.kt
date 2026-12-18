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

    override fun card(sessionId: String): DecisionCard? =
        request("GET", "/sessions/$sessionId/card")?.let(::parseCard)

    override fun decision(
        sessionId: String,
        questionId: String,
        optionId: String,
        end: Boolean,
    ): DecisionCard? {
        val body = JSONObject()
            .put("question", questionId)
            .put("option", optionId)
            .put("end", end)
        return request("POST", "/sessions/$sessionId/decision", body)?.let(::parseCard)
    }

    private fun parseCard(raw: String): DecisionCard {
        val obj = JSONObject(raw)
        val questionsJson = obj.optJSONArray("questions") ?: JSONArray()
        val questions = (0 until questionsJson.length()).mapNotNull { index ->
            val item = questionsJson.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id")
            if (id.isEmpty()) return@mapNotNull null
            val optionsJson = item.optJSONArray("options") ?: JSONArray()
            val options = (0 until optionsJson.length()).mapNotNull { optionIndex ->
                val option = optionsJson.optJSONObject(optionIndex) ?: return@mapNotNull null
                val optionId = option.optString("id")
                if (optionId.isEmpty()) return@mapNotNull null
                DecisionOption(
                    id = optionId,
                    label = option.optString("label"),
                    hint = optionalString(option, "hint"),
                )
            }
            DecisionQuestion(
                id = id,
                label = item.optString("label"),
                options = options,
                recommended = optionalString(item, "recommended"),
            )
        }
        val answersJson = obj.optJSONObject("answers")
        val answers = buildMap {
            if (answersJson != null) {
                for (key in answersJson.keys()) put(key, answersJson.optString(key))
            }
        }
        return DecisionCard(
            title = obj.optString("title"),
            subtitle = obj.optString("subtitle"),
            questions = questions,
            answers = answers,
            closed = obj.optBoolean("closed", false),
        )
    }

    private fun optionalString(obj: JSONObject, key: String): String? =
        if (obj.isNull(key)) null else obj.optString(key).ifBlank { null }

    private fun get(path: String): String =
        request("GET", path) ?: throw IOException("bridge returned HTTP 404")

    private fun request(method: String, path: String, body: JSONObject? = null): String? {
        val connection = URL(baseUrl.trimEnd('/') + path)
            .openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 5_000
        connection.readTimeout = 30_000
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        }
        return try {
            val status = connection.responseCode
            when {
                status == 404 -> null
                status !in 200..299 -> throw IOException("bridge returned HTTP $status")
                else -> connection.inputStream.bufferedReader().use { it.readText() }
            }
        } finally {
            connection.disconnect()
        }
    }
}
