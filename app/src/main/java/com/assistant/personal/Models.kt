package com.assistant.personal

data class ContactItem(
    val id: String,
    val name: String,
    val phone: String,
    val email: String = "",
    val isVip: Boolean = false
)

data class SmsItem(
    val id: String,
    val address: String,
    val senderName: String,
    val timestampMillis: Long,
    val body: String,
    val isUnread: Boolean
)

data class ScoredSms(
    val sms: SmsItem,
    val score: Int,
    val priority: String,
    val reasons: List<String>
)

data class EmailItem(
    val id: String,
    val from: String,
    val subject: String,
    val date: String,
    val preview: String,
    val isUnread: Boolean
)

data class ScoredEmail(
    val email: EmailItem,
    val score: Int,
    val priority: String,
    val reasons: List<String>
)

data class GeneratedDraft(
    val subject: String,
    val body: String,
    val usedGemini: Boolean
)

data class CalendarEventItem(
    val id: Long,
    val title: String,
    val startMillis: Long,
    val endMillis: Long,
    val location: String = ""
)

data class TaskItem(
    val id: String,
    val title: String,
    val done: Boolean = false,
    val createdAtMillis: Long = System.currentTimeMillis()
)

data class MemoryNote(
    val id: String,
    val text: String,
    val createdAtMillis: Long = System.currentTimeMillis()
)

data class MedicationItem(
    val id: String,
    val name: String,
    val dosage: String,
    val timeLabel: String,
    val takenToday: Boolean = false
)

data class VitalEntry(
    val id: String,
    val summary: String,
    val timestampMillis: Long = System.currentTimeMillis()
)
