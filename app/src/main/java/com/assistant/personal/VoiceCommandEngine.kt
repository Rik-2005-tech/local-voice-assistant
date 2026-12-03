package com.assistant.personal

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

sealed class ParsedVoiceAction {
    data object DailyBriefing : ParsedVoiceAction()
    data object CheckImportantEmails : ParsedVoiceAction()
    data class EmailsFrom(val sender: String) : ParsedVoiceAction()
    data object CheckImportantMessages : ParsedVoiceAction()
    data object CheckCalendar : ParsedVoiceAction()
    data object CheckHealth : ParsedVoiceAction()
    data object LogWater : ParsedVoiceAction()
    data object EmergencyCall : ParsedVoiceAction()
    data class AddMedication(val name: String, val timeLabel: String) : ParsedVoiceAction()
    data class MarkMedicationTaken(val name: String) : ParsedVoiceAction()
    data class LogVitals(val summary: String) : ParsedVoiceAction()
    data class AddTask(val title: String) : ParsedVoiceAction()
    data class CompleteTask(val title: String) : ParsedVoiceAction()
    data class RememberNote(val text: String) : ParsedVoiceAction()
    data class ScheduleEvent(val title: String, val hour24: Int, val minute: Int, val tomorrow: Boolean) : ParsedVoiceAction()
    data class SetAlarm(val hour24: Int, val minute: Int) : ParsedVoiceAction()
    data class SetTimer(val seconds: Int) : ParsedVoiceAction()
    data class OpenApp(val appName: String) : ParsedVoiceAction()
    data class SearchContacts(val query: String) : ParsedVoiceAction()
    data class CallTarget(val target: String) : ParsedVoiceAction()
    data class SendSmsTo(val recipient: String, val description: String) : ParsedVoiceAction()
    data class SendEmailTo(val recipient: String, val description: String) : ParsedVoiceAction()
    data class SearchFiles(val query: String) : ParsedVoiceAction()
    data class ReadFile(val fileName: String) : ParsedVoiceAction()
    data class WriteFile(val fileName: String, val content: String) : ParsedVoiceAction()
    data class DeleteFile(val fileName: String) : ParsedVoiceAction()
    data class AskAssistant(val query: String) : ParsedVoiceAction()
}

object VoiceCommandEngine {
    private fun parseTime(text: String): Pair<Int, Int>? {
        val m = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?", RegexOption.IGNORE_CASE).find(text) ?: return null
        var hr = m.groupValues[1].toIntOrNull() ?: return null
        val min = m.groupValues[2].toIntOrNull() ?: 0
        val ampm = m.groupValues[3].lowercase()
        if (ampm == "pm" && hr < 12) hr += 12
        if (ampm == "am" && hr == 12) hr = 0
        return hr.coerceIn(0, 23) to min.coerceIn(0, 59)
    }

    suspend fun parseSmart(
        rawText: String,
        geminiApiKey: String,
        contactNames: List<String> = emptyList(),
        medNames: List<String> = emptyList()
    ): ParsedVoiceAction {
        if (geminiApiKey.isNotBlank()) {
            val llmAction = routeWithGemini(rawText, geminiApiKey.trim(), contactNames, medNames)
            if (llmAction != null) return llmAction
        }
        return parse(rawText)
    }

    private suspend fun routeWithGemini(
        rawText: String,
        apiKey: String,
        contactNames: List<String>,
        medNames: List<String>
    ): ParsedVoiceAction? = withContext(Dispatchers.IO) {
        val prompt = """
            Classify this Android assistant command into ONE JSON object.
            Known contacts: ${contactNames.take(30).joinToString(", ")}
            Known medications: ${medNames.joinToString(", ")}

            Allowed intents & exact JSON schemas:
            - {"intent":"daily_briefing"}
            - {"intent":"check_emails"}
            - {"intent":"emails_from","sender":"..."}
            - {"intent":"check_messages"}
            - {"intent":"check_calendar"}
            - {"intent":"check_health"}
            - {"intent":"log_water"}
            - {"intent":"emergency_call"}
            - {"intent":"add_medication","name":"...","time":"HH:mm"}
            - {"intent":"mark_medication_taken","name":"..."}
            - {"intent":"log_vitals","summary":"..."}
            - {"intent":"add_task","title":"..."}
            - {"intent":"complete_task","title":"..."}
            - {"intent":"remember_note","text":"..."}
            - {"intent":"schedule_event","title":"...","hour24":15,"minute":0,"tomorrow":false}
            - {"intent":"set_alarm","hour24":7,"minute":0}
            - {"intent":"set_timer","seconds":300}
            - {"intent":"open_app","appName":"..."}
            - {"intent":"search_contacts","query":"..."}
            - {"intent":"call","target":"..."}
            - {"intent":"send_sms","recipient":"...","description":"..."}
            - {"intent":"send_email","recipient":"...","description":"..."}
            - {"intent":"search_files","query":"..."}
            - {"intent":"read_file","fileName":"..."}
            - {"intent":"write_file","fileName":"...","content":"..."}
            - {"intent":"delete_file","fileName":"..."}
            - {"intent":"ask_assistant","query":"..."}

            User command: "$rawText"
            Return ONLY valid JSON.
        """.trimIndent()

        val endpoint =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey"
        val payload = JSONObject().put(
            "contents",
            JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt))))
        )

        try {
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                connectTimeout = 8000
                readTimeout = 10000
                doOutput = true
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) return@withContext null

            val raw = conn.inputStream.bufferedReader().readText()
            val text = JSONObject(raw)
                .getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts").getJSONObject(0)
                .getString("text")
                .trim()
                .removePrefix("```json").removePrefix("```").removeSuffix("```").trim()

            val obj = JSONObject(text)
            when (obj.optString("intent")) {
                "daily_briefing" -> ParsedVoiceAction.DailyBriefing
                "check_emails" -> ParsedVoiceAction.CheckImportantEmails
                "emails_from" -> ParsedVoiceAction.EmailsFrom(obj.optString("sender", ""))
                "check_messages" -> ParsedVoiceAction.CheckImportantMessages
                "check_calendar" -> ParsedVoiceAction.CheckCalendar
                "check_health" -> ParsedVoiceAction.CheckHealth
                "log_water" -> ParsedVoiceAction.LogWater
                "emergency_call" -> ParsedVoiceAction.EmergencyCall
                "add_medication" -> ParsedVoiceAction.AddMedication(
                    obj.optString("name", "Medicine"),
                    obj.optString("time", "09:00")
                )
                "mark_medication_taken" -> ParsedVoiceAction.MarkMedicationTaken(obj.optString("name", ""))
                "log_vitals" -> ParsedVoiceAction.LogVitals(obj.optString("summary", rawText))
                "add_task" -> ParsedVoiceAction.AddTask(obj.optString("title", rawText))
                "complete_task" -> ParsedVoiceAction.CompleteTask(obj.optString("title", ""))
                "remember_note" -> ParsedVoiceAction.RememberNote(obj.optString("text", rawText))
                "schedule_event" -> ParsedVoiceAction.ScheduleEvent(
                    obj.optString("title", "Meeting"),
                    obj.optInt("hour24", 10).coerceIn(0, 23),
                    obj.optInt("minute", 0).coerceIn(0, 59),
                    obj.optBoolean("tomorrow", false)
                )
                "set_alarm" -> ParsedVoiceAction.SetAlarm(
                    obj.optInt("hour24", 7).coerceIn(0, 23),
                    obj.optInt("minute", 0).coerceIn(0, 59)
                )
                "set_timer" -> ParsedVoiceAction.SetTimer(obj.optInt("seconds", 60).coerceAtLeast(1))
                "open_app" -> ParsedVoiceAction.OpenApp(obj.optString("appName", ""))
                "search_contacts" -> ParsedVoiceAction.SearchContacts(obj.optString("query", ""))
                "call" -> ParsedVoiceAction.CallTarget(obj.optString("target", ""))
                "send_sms" -> ParsedVoiceAction.SendSmsTo(
                    obj.optString("recipient", ""),
                    obj.optString("description", "")
                )
                "send_email" -> ParsedVoiceAction.SendEmailTo(
                    obj.optString("recipient", ""),
                    obj.optString("description", "")
                )
                "search_files" -> ParsedVoiceAction.SearchFiles(obj.optString("query", ""))
                "read_file" -> ParsedVoiceAction.ReadFile(obj.optString("fileName", ""))
                "write_file" -> ParsedVoiceAction.WriteFile(
                    obj.optString("fileName", "note.txt"),
                    obj.optString("content", "")
                )
                "delete_file" -> ParsedVoiceAction.DeleteFile(obj.optString("fileName", ""))
                "ask_assistant" -> ParsedVoiceAction.AskAssistant(obj.optString("query", rawText))
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun parse(rawText: String): ParsedVoiceAction {
        val cleaned = rawText.trim()
            .replace(Regex("^(hey assistant|ok assistant|okay assistant|assistant)[,:\\s]*", RegexOption.IGNORE_CASE), "")
            .trim()
        val lower = cleaned.lowercase()

        if (lower.contains("emergency") || lower.contains("sos")) {
            return ParsedVoiceAction.EmergencyCall
        }

        if (lower.contains("log water") || lower.contains("drank water") || lower.contains("drink water") || lower.contains("add water")) {
            return ParsedVoiceAction.LogWater
        }

        val tookMedMatch = Regex("^(?:i\\s+)?(?:took|taken|mark)\\s+(?:my\\s+)?(?:medicine|medication|pill|(.+?))?(?:\\s+as\\s+taken)?$", RegexOption.IGNORE_CASE).find(cleaned)
        if ((lower.contains("took") || lower.contains("taken")) && (lower.contains("medicine") || lower.contains("medication") || lower.contains("pill") || lower.contains("vitamin"))) {
            return ParsedVoiceAction.MarkMedicationTaken(tookMedMatch?.groupValues?.getOrNull(1).orEmpty().trim())
        }

        val medMatch = Regex("^(?:add|remind)\\s+(?:medicine|medication|pill|supplement)\\s+(.+?)(?:\\s+at\\s+(.+))?$", RegexOption.IGNORE_CASE).find(cleaned)
        if (medMatch != null) {
            val formattedTime = parseTime(medMatch.groupValues[2].trim())?.let { (h, m) -> "%02d:%02d".format(h, m) } ?: "09:00"
            return ParsedVoiceAction.AddMedication(medMatch.groupValues[1].trim(), formattedTime)
        }

        val vitalMatch = Regex("^log\\s+(?:vitals?|heart rate|bp|blood pressure|weight|sleep)\\s*(.+)$", RegexOption.IGNORE_CASE).find(cleaned)
        if (vitalMatch != null) {
            return ParsedVoiceAction.LogVitals(cleaned.removePrefix("log ").trim())
        }

        if (lower.contains("health") || lower.contains("water") || lower.contains("steps") || lower.contains("medicine")) {
            return ParsedVoiceAction.CheckHealth
        }

        if (lower.contains("briefing") || lower.contains("my day") || lower.contains("catch me up")) {
            return ParsedVoiceAction.DailyBriefing
        }

        val emailsFromMatch = Regex("(?:e-?mails?|mails?)\\s+from\\s+(.+)$", RegexOption.IGNORE_CASE).find(cleaned)
        if (emailsFromMatch != null) {
            return ParsedVoiceAction.EmailsFrom(emailsFromMatch.groupValues[1].trim())
        }

        val emailMatch = Regex("^(?:send|write)\\s+(?:an?\\s+)?(?:e-?mail|mail)\\s+to\\s+(.+?)\\s+(?:about|saying|that|asking|telling|for)\\s+(.+)$", RegexOption.IGNORE_CASE).find(cleaned)
        if (emailMatch != null) {
            return ParsedVoiceAction.SendEmailTo(emailMatch.groupValues[1].trim(), emailMatch.groupValues[2].trim())
        }

        if (lower.contains("email") || lower.contains("mail") || lower.contains("inbox")) {
            return ParsedVoiceAction.CheckImportantEmails
        }

        val completeTaskMatch = Regex("^(?:complete|finish|done)\\s+(?:task\\s+)?(.+)$", RegexOption.IGNORE_CASE).find(cleaned)
        if (completeTaskMatch != null) {
            return ParsedVoiceAction.CompleteTask(completeTaskMatch.groupValues[1].trim())
        }

        val rememberMatch = Regex("^(?:remember|note)(?:\\s+that)?\\s+(.+)$", RegexOption.IGNORE_CASE).find(cleaned)
        if (rememberMatch != null) {
            return ParsedVoiceAction.RememberNote(rememberMatch.groupValues[1].trim())
        }

        val taskMatch = Regex("^(?:add\\s+(?:a\\s+)?task|remind\\s+me\\s+to|todo)\\s+(.+)$", RegexOption.IGNORE_CASE).find(cleaned)
        if (taskMatch != null) {
            return ParsedVoiceAction.AddTask(taskMatch.groupValues[1].trim())
        }

        if (Regex("\\bset\\s+(?:an?\\s+)?alarm\\b|\\bwake\\s+me\\b").containsMatchIn(lower)) {
            parseTime(lower)?.let { (h, m) -> return ParsedVoiceAction.SetAlarm(h, m) }
        }

        val timerMatch = Regex("set\\s+(?:a\\s+)?timer\\s+(?:for\\s+)?(\\d+)\\s*(second|sec|minute|min|hour|hr)", RegexOption.IGNORE_CASE).find(lower)
        if (timerMatch != null) {
            val num = timerMatch.groupValues[1].toIntOrNull() ?: 1
            val unit = timerMatch.groupValues[2]
            val secs = when {
                unit.startsWith("hour") || unit.startsWith("hr") -> num * 3600
                unit.startsWith("min") -> num * 60
                else -> num
            }
            return ParsedVoiceAction.SetTimer(secs)
        }

        val schedMatch = Regex("^(?:schedule|add\\s+(?:an?\\s+)?event|book)\\s+(.+?)\\s+(?:at|for)\\s+(.+)$", RegexOption.IGNORE_CASE).find(cleaned)
        if (schedMatch != null) {
            val title = schedMatch.groupValues[1].replace(Regex("\\b(today|tomorrow)\\b", RegexOption.IGNORE_CASE), "").trim()
            parseTime(schedMatch.groupValues[2])?.let { (h, m) ->
                return ParsedVoiceAction.ScheduleEvent(title.ifBlank { "Meeting" }, h, m, lower.contains("tomorrow"))
            }
        }

        if (lower.contains("calendar") || lower.contains("schedule") || lower.contains("events") || lower.contains("meetings")) {
            return ParsedVoiceAction.CheckCalendar
        }

        val openAppMatch = Regex("^(?:open|launch|start)\\s+([a-z0-9\\s]+)$", RegexOption.IGNORE_CASE).find(cleaned)
        if (openAppMatch != null && !lower.contains("file")) {
            return ParsedVoiceAction.OpenApp(openAppMatch.groupValues[1].trim())
        }

        val writeMatch = Regex("^(?:create|write|save)\\s+(?:a\\s+)?file\\s+(\\S+)\\s+(?:with|saying|content)\\s+(.+)$", RegexOption.IGNORE_CASE).find(cleaned)
        if (writeMatch != null) {
            return ParsedVoiceAction.WriteFile(writeMatch.groupValues[1].trim(), writeMatch.groupValues[2].trim())
        }

        val deleteFileMatch = Regex("^(?:delete|remove)\\s+(?:the\\s+)?file\\s+(.+)$", RegexOption.IGNORE_CASE).find(cleaned)
        if (deleteFileMatch != null) {
            return ParsedVoiceAction.DeleteFile(deleteFileMatch.groupValues[1].trim())
        }

        val readFileMatch = Regex("^(?:read|open)\\s+(?:the\\s+)?file\\s+(.+)$", RegexOption.IGNORE_CASE).find(cleaned)
        if (readFileMatch != null) {
            return ParsedVoiceAction.ReadFile(readFileMatch.groupValues[1].trim())
        }

        val searchFileMatch = Regex("(?:search|find|list)\\s+(?:my\\s+)?files?\\s*(?:for|matching)?\\s*(.*)$", RegexOption.IGNORE_CASE).find(cleaned)
        if ((lower.contains("file") || lower.contains("storage")) && searchFileMatch != null) {
            return ParsedVoiceAction.SearchFiles(searchFileMatch.groupValues[1].trim())
        }

        val smsMatch = Regex("^(?:(?:send|write)\\s+(?:an?\\s+)?(?:sms|text|message)\\s+to|text)\\s+(.+?)\\s+(?:about|saying|that|asking|telling|for)\\s+(.+)$", RegexOption.IGNORE_CASE).find(cleaned)
        if (smsMatch != null) {
            return ParsedVoiceAction.SendSmsTo(smsMatch.groupValues[1].trim(), smsMatch.groupValues[2].trim())
        }

        val callMatch = Regex("^(?:call|dial|ring)\\s+(.+)$", RegexOption.IGNORE_CASE).find(cleaned)
        if (callMatch != null) {
            return ParsedVoiceAction.CallTarget(callMatch.groupValues[1].trim())
        }

        val searchMatch = Regex("(?:search|find|lookup)\\s+(?:contact\\s+)?(.+)$", RegexOption.IGNORE_CASE).find(cleaned)
        if (lower.contains("contact") && searchMatch != null) {
            return ParsedVoiceAction.SearchContacts(searchMatch.groupValues[1].trim())
        }

        if (lower.contains("important message") || lower.contains("important sms") || lower.contains("check sms") || lower.contains("read sms")) {
            return ParsedVoiceAction.CheckImportantMessages
        }

        return ParsedVoiceAction.AskAssistant(cleaned)
    }
}
