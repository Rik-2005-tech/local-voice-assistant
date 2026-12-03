package com.assistant.personal

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HealthCareManager(context: Context) {
    private val prefs = context.getSharedPreferences("assistant_health_prefs", Context.MODE_PRIVATE)

    private fun todayKey(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun resetDayIfNeeded() {
        val today = todayKey()
        val lastDay = prefs.getString("last_health_day", "")
        if (lastDay != today) {
            prefs.edit()
                .putString("last_health_day", today)
                .putInt("water_glasses", 0)
                .apply()
            val resetMeds = loadMedications().map { it.copy(takenToday = false) }
            saveMedications(resetMeds)
        }
    }

    fun getWaterGlasses(): Int {
        resetDayIfNeeded()
        return prefs.getInt("water_glasses", 0)
    }

    fun getWaterGoal(): Int = prefs.getInt("water_goal", 8)

    fun addWaterGlass(count: Int = 1): Int {
        resetDayIfNeeded()
        val updated = (getWaterGlasses() + count).coerceAtLeast(0)
        prefs.edit().putInt("water_glasses", updated).apply()
        return updated
    }

    fun loadMedications(): List<MedicationItem> {
        val raw = prefs.getString("medications_json", "[]") ?: "[]"
        val arr = JSONArray(raw)
        return (0 until arr.length()).map { idx ->
            val obj = arr.getJSONObject(idx)
            MedicationItem(
                id = obj.getString("id"),
                name = obj.getString("name"),
                dosage = obj.optString("dosage", ""),
                timeLabel = obj.optString("timeLabel", "09:00"),
                takenToday = obj.optBoolean("takenToday", false)
            )
        }
    }

    fun saveMedications(meds: List<MedicationItem>) {
        val arr = JSONArray()
        meds.forEach { m ->
            arr.put(JSONObject().apply {
                put("id", m.id)
                put("name", m.name)
                put("dosage", m.dosage)
                put("timeLabel", m.timeLabel)
                put("takenToday", m.takenToday)
            })
        }
        prefs.edit().putString("medications_json", arr.toString()).apply()
    }

    fun addMedication(name: String, dosage: String = "", timeLabel: String = "09:00"): List<MedicationItem> {
        val updated = loadMedications() + MedicationItem(
            id = System.currentTimeMillis().toString(),
            name = name.trim(),
            dosage = dosage.trim(),
            timeLabel = timeLabel.trim().ifBlank { "09:00" }
        )
        saveMedications(updated)
        return updated
    }

    fun toggleMedicationTaken(id: String): List<MedicationItem> {
        val updated = loadMedications().map { if (it.id == id) it.copy(takenToday = !it.takenToday) else it }
        saveMedications(updated)
        return updated
    }

    fun markMedicationTakenByName(query: String): Pair<List<MedicationItem>, String?> {
        val meds = loadMedications()
        val q = query.trim().lowercase()
        val target = if (q.isBlank()) {
            meds.firstOrNull { !it.takenToday }
        } else {
            meds.firstOrNull { it.name.lowercase().contains(q) }
        } ?: return meds to null

        val updated = meds.map { if (it.id == target.id) it.copy(takenToday = true) else it }
        saveMedications(updated)
        return updated to target.name
    }

    fun deleteMedication(id: String): List<MedicationItem> {
        val updated = loadMedications().filterNot { it.id == id }
        saveMedications(updated)
        return updated
    }

    fun loadVitals(): List<VitalEntry> {
        val raw = prefs.getString("vitals_json", "[]") ?: "[]"
        val arr = JSONArray(raw)
        return (0 until arr.length()).map { idx ->
            val obj = arr.getJSONObject(idx)
            VitalEntry(
                id = obj.getString("id"),
                summary = obj.getString("summary"),
                timestampMillis = obj.optLong("timestampMillis", System.currentTimeMillis())
            )
        }
    }

    fun addVital(summary: String): List<VitalEntry> {
        val updated = listOf(VitalEntry(id = System.currentTimeMillis().toString(), summary = summary.trim())) + loadVitals()
        val arr = JSONArray()
        updated.take(50).forEach { v ->
            arr.put(JSONObject().apply {
                put("id", v.id)
                put("summary", v.summary)
                put("timestampMillis", v.timestampMillis)
            })
        }
        prefs.edit().putString("vitals_json", arr.toString()).apply()
        return updated.take(50)
    }

    fun getEmergencyContact(): Pair<String, String> {
        val name = prefs.getString("emergency_name", "") ?: ""
        val phone = prefs.getString("emergency_phone", "") ?: ""
        return name to phone
    }

    fun saveEmergencyContact(name: String, phone: String) {
        prefs.edit()
            .putString("emergency_name", name.trim())
            .putString("emergency_phone", phone.trim())
            .apply()
    }

    fun buildHealthSummary(stepsToday: Int): String {
        val glasses = getWaterGlasses()
        val goal = getWaterGoal()
        val meds = loadMedications()
        val pendingMeds = meds.count { !it.takenToday }
        val latestVital = loadVitals().firstOrNull()?.summary ?: "none logged"
        return "Health Summary: $glasses/$goal glasses of water, $stepsToday steps, " +
            "$pendingMeds pending medication(s), latest vital: $latestVital."
    }
}
