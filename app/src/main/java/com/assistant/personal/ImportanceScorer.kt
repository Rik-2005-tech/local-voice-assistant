package com.assistant.personal

object ImportanceScorer {
    private val urgentKeywords = listOf(
        "urgent", "asap", "emergency", "otp", "verification", "code",
        "security", "call me", "call back", "deadline", "today", "now",
        "meeting", "payment", "due", "important", "arriving", "delivery",
        "invoice", "interview", "offer", "reschedule", "action required"
    )

    private val promoKeywords = listOf(
        "unsubscribe", "discount", "sale", "% off", "promo",
        "cashback", "win a", "lottery", "offer ends", "newsletter"
    )

    fun scoreSms(sms: SmsItem, vipPhonesOrNames: Set<String> = emptySet()): ScoredSms {
        var score = 20
        val reasons = mutableListOf<String>()
        val bodyLower = sms.body.lowercase()
        val senderLower = sms.senderName.lowercase()

        if (sms.isUnread) {
            score += 10
            reasons.add("Unread")
        }

        if (vipPhonesOrNames.any { vip ->
                val v = vip.trim().lowercase()
                v.isNotEmpty() && (senderLower.contains(v) || sms.address.contains(v))
            }
        ) {
            score += 35
            reasons.add("VIP contact")
        }

        val matchedUrgent = urgentKeywords.filter { bodyLower.contains(it) }
        if (matchedUrgent.isNotEmpty()) {
            score += minOf(45, 20 * matchedUrgent.size)
            reasons.add("Urgent: ${matchedUrgent.take(3).joinToString(", ")}")
        }

        if (sms.body.contains("?") ||
            listOf("please", "let me know", "can you", "reply").any { bodyLower.contains(it) }
        ) {
            score += 15
            reasons.add("Reply requested")
        }

        if (promoKeywords.any { bodyLower.contains(it) }) {
            score -= 25
            reasons.add("Promotional")
        }

        val clamped = score.coerceIn(0, 100)
        val priority = when {
            clamped >= 60 -> "HIGH"
            clamped >= 40 -> "MEDIUM"
            else -> "LOW"
        }
        return ScoredSms(sms = sms, score = clamped, priority = priority, reasons = reasons)
    }

    fun scoreEmail(email: EmailItem, vipNamesOrEmails: Set<String> = emptySet()): ScoredEmail {
        var score = 25
        val reasons = mutableListOf<String>()
        val subjLower = email.subject.lowercase()
        val bodyLower = email.preview.lowercase()
        val fromLower = email.from.lowercase()

        if (email.isUnread) {
            score += 15
            reasons.add("Unread")
        }

        if (vipNamesOrEmails.any { vip ->
                val v = vip.trim().lowercase()
                v.isNotEmpty() && fromLower.contains(v)
            }
        ) {
            score += 35
            reasons.add("VIP sender")
        }

        val subjHits = urgentKeywords.filter { subjLower.contains(it) }
        if (subjHits.isNotEmpty()) {
            score += minOf(35, 20 * subjHits.size)
            reasons.add("Urgent subject: ${subjHits.take(2).joinToString(", ")}")
        }

        val bodyHits = urgentKeywords.filter { bodyLower.contains(it) && !subjHits.contains(it) }
        if (bodyHits.isNotEmpty()) {
            score += minOf(20, 10 * bodyHits.size)
            reasons.add("Urgent body: ${bodyHits.take(2).joinToString(", ")}")
        }

        if (promoKeywords.any { subjLower.contains(it) || bodyLower.contains(it) }) {
            score -= 25
            reasons.add("Promotional")
        }

        if (fromLower.contains("noreply") || fromLower.contains("no-reply")) {
            if (!subjLower.contains("security") && !subjLower.contains("otp") && !subjLower.contains("invoice")) {
                score -= 10
                reasons.add("No-reply")
            }
        }

        val clamped = score.coerceIn(0, 100)
        val priority = when {
            clamped >= 60 -> "HIGH"
            clamped >= 40 -> "MEDIUM"
            else -> "LOW"
        }
        return ScoredEmail(email = email, score = clamped, priority = priority, reasons = reasons)
    }
}
