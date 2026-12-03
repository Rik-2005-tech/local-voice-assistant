package com.assistant.personal

sealed class ParsedVoiceAction {
    data object DailyBriefing : ParsedVoiceAction()
    data object CheckImportantMessages : ParsedVoiceAction()
    data object CheckCalendar : ParsedVoiceAction()
    data object CheckHealth : ParsedVoiceAction()
    data object LogWater : ParsedVoiceAction()
    data object EmergencyCall : ParsedVoiceAction()
    data class AddMedication(val name: String, val timeLabel: String) : ParsedVoiceAction()
    data class LogVitals(val summary: String) : ParsedVoiceAction()
    data class AddTask(val title: String) : ParsedVoiceAction()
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

    fun parse(rawText: String): ParsedVoiceAction {
        val cleaned = rawText.trim()
            .replace(Regex("^(hey assistant|ok assistant|assistant)[,:\\s]*", RegexOption.IGNORE_CASE), "")
            .trim()
        val lower = cleaned.lowercase()

        if (lower.contains("emergency") || lower.contains("sos")) {
            return ParsedVoiceAction.EmergencyCall
        }

        if (lower.contains("log water") || lower.contains("drank water") || lower.contains("drink water") || lower.contains("add water")) {
            return ParsedVoiceAction.LogWater
        }

        val medMatch = Regex("^(?:add|remind)\\s+(?:medicine|medication|pill|supplement)\\s+(.+?)(?:\\s+at\\s+(.+))?$", RegexOption.IGNORE_CASE).find(cleaned)
        if (medMatch != null) {
            val medName = medMatch.groupValues[1].trim()
            val timePart = medMatch.groupValues[2].trim()
            val formattedTime = parseTime(timePart)?.let { (h, m) -> "%02d:%02d".format(h, m) } ?: "09:00"
            return ParsedVoiceAction.AddMedication(medName, formattedTime)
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

        val rememberMatch = Regex("^(?:remember|note)(?:\\s+that)?\\s+(.+)$", RegexOption.IGNORE_CASE).find(cleaned)
        if (rememberMatch != null) {
            return ParsedVoiceAction.RememberNote(rememberMatch.groupValues[1].trim())
        }

        val taskMatch = Regex("^(?:add\\s+task|remind\\s+me\\s+to|todo)\\s+(.+)$", RegexOption.IGNORE_CASE).find(cleaned)
        if (taskMatch != null) {
            return ParsedVoiceAction.AddTask(taskMatch.groupValues[1].trim())
        }

        if (lower.startsWith("set alarm") || lower.startsWith("wake me")) {
            parseTime(lower)?.let { (h, m) -> return ParsedVoiceAction.SetAlarm(h, m) }
        }

        val timerMatch = Regex("set\\s+timer\\s+(?:for\\s+)?(\\d+)\\s*(second|sec|minute|min|hour|hr)", RegexOption.IGNORE_CASE).find(lower)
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

        val schedMatch = Regex("^(?:schedule|add\\s+event|book)\\s+(.+?)\\s+(?:at|for)\\s+(.+)$", RegexOption.IGNORE_CASE).find(cleaned)
        if (schedMatch != null) {
            val title = schedMatch.groupValues[1].replace(Regex("\\b(today|tomorrow)\\b", RegexOption.IGNORE_CASE), "").trim()
            parseTime(schedMatch.groupValues[2])?.let { (h, m) ->
                return ParsedVoiceAction.ScheduleEvent(title.ifBlank { "Meeting" }, h, m, lower.contains("tomorrow"))
            }
        }

        if (lower.contains("calendar") || lower.contains("schedule") || lower.contains("events")) {
            return ParsedVoiceAction.CheckCalendar
        }

        val openAppMatch = Regex("^open\\s+([a-z0-9\\s]+)$", RegexOption.IGNORE_CASE).find(cleaned)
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

        val emailMatch = Regex("^(?:send|write)\\s+(?:an?\\s+)?(?:e-?mail|mail)\\s+to\\s+(.+?)\\s+(?:about|saying|that|asking|telling)\\s+(.+)$", RegexOption.IGNORE_CASE).find(cleaned)
        if (emailMatch != null) {
            return ParsedVoiceAction.SendEmailTo(emailMatch.groupValues[1].trim(), emailMatch.groupValues[2].trim())
        }

        val smsMatch = Regex("^(?:(?:send|write)\\s+(?:an?\\s+)?(?:sms|text|message)\\s+to|text)\\s+(.+?)\\s+(?:about|saying|that|asking|telling)\\s+(.+)$", RegexOption.IGNORE_CASE).find(cleaned)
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

        if (lower.contains("important message") || lower.contains("important sms") || lower.contains("check sms")) {
            return ParsedVoiceAction.CheckImportantMessages
        }

        return ParsedVoiceAction.AskAssistant(cleaned)
    }
}
