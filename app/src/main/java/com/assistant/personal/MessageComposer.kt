package com.assistant.personal

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object MessageComposer {
    suspend fun askGeminiWithContext(
        userQuery: String,
        contextSummary: String,
        geminiApiKey: String
    ): String {
        if (geminiApiKey.isBlank()) {
            return "Add your Gemini API key in the Compose tab to unlock conversational AI answers. " +
                "Here is your current summary:\n$contextSummary"
        }
        val prompt = """
            You are a helpful, proactive Android personal assistant.
            Answer the user's request concisely using their live phone context below.

            Live Context:
            $contextSummary

            User Request: "$userQuery"
        """.trimIndent()

        return callGeminiRaw(geminiApiKey.trim(), prompt)
            ?: "Couldn't reach Gemini right now. Live summary:\n$contextSummary"
    }

    suspend fun generate(
        recipientName: String,
        description: String,
        channel: String,
        tone: String,
        geminiApiKey: String
    ): GeneratedDraft {
        val firstName = recipientName.trim().split(" ").firstOrNull().orEmpty().ifEmpty { "there" }

        if (geminiApiKey.isNotBlank()) {
            val llmResult = callGeminiDraft(
                apiKey = geminiApiKey.trim(),
                recipientFirstName = firstName,
                description = description,
                channel = channel,
                tone = tone
            )
            if (llmResult != null) return llmResult
        }

        return generateOfflineFallback(
            firstName = firstName,
            description = description,
            channel = channel,
            tone = tone
        )
    }

    private suspend fun callGeminiRaw(apiKey: String, prompt: String): String? = withContext(Dispatchers.IO) {
        val endpoint =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey"
        val payload = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                )
            )
        }
        try {
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                connectTimeout = 12000
                readTimeout = 15000
                doOutput = true
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) return@withContext null
            val raw = conn.inputStream.bufferedReader().readText()
            JSONObject(raw)
                .getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")
                .trim()
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun callGeminiDraft(
        apiKey: String,
        recipientFirstName: String,
        description: String,
        channel: String,
        tone: String
    ): GeneratedDraft? {
        val prompt = if (channel.equals("Email", ignoreCase = true)) {
            "Write a natural, well-structured $tone email to $recipientFirstName based on this request: " +
                "\"$description\". Return ONLY valid JSON with keys \"subject\" and \"body\"."
        } else {
            "Write a concise, natural $tone $channel text message to $recipientFirstName based on this request: " +
                "\"$description\". Return ONLY valid JSON with keys \"subject\" (empty string) and \"body\"."
        }
        val text = callGeminiRaw(apiKey, prompt) ?: return null
        val cleaned = text.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        return try {
            val json = JSONObject(cleaned)
            val subject = json.optString("subject", "Quick Update").trim()
            val body = json.optString("body", "").trim()
            if (body.isEmpty()) null else GeneratedDraft(subject = subject, body = body, usedGemini = true)
        } catch (_: Exception) {
            null
        }
    }

    private fun generateOfflineFallback(
        firstName: String,
        description: String,
        channel: String,
        tone: String
    ): GeneratedDraft {
        val cleaned = description.trim()
            .replace(Regex("^(?:please\\s+)?(?:tell|ask|inform|let)\\s+(?:him|her|them|[A-Z][a-z]+)\\s+(?:to\\s+|that\\s+)?", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\b(him|her)\\b", RegexOption.IGNORE_CASE), "you")
            .replace(Regex("\\b(his|her)\\b", RegexOption.IGNORE_CASE), "your")
            .trim(' ', '.')

        val lower = description.lowercase()
        val (subject, sentence) = when {
            lower.contains("reschedul") -> "Request to Reschedule" to
                "Would it be possible to reschedule our meeting? Please let me know what time works best for you."
            lower.contains("late") || lower.contains("delay") -> "Quick Update on Timing" to
                "Just a quick heads-up that $cleaned. Thank you for your patience."
            lower.contains("sick") || lower.contains("leave") -> "Leave Notification" to
                "I wanted to let you know that $cleaned. I will catch up on urgent items as soon as I'm back."
            lower.startsWith("ask ") || lower.contains("please ") -> "Quick Request" to
                "Could you please ${cleaned.replaceFirstChar { it.lowercase() }}?"
            else -> "Quick Update" to
                cleaned.replaceFirstChar { it.uppercase() }.let { if (it.endsWith(".") || it.endsWith("?")) it else "$it." }
        }

        val body = if (channel.equals("Email", ignoreCase = true)) {
            val closing = if (tone.equals("Friendly", true)) "Thanks!\nBest," else "Best regards,"
            "Hi $firstName,\n\n$sentence\n\n$closing"
        } else {
            "Hi $firstName, ${sentence.replaceFirstChar { it.lowercase() }}"
        }

        return GeneratedDraft(subject = subject, body = body, usedGemini = false)
    }
}
