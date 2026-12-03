package com.assistant.personal

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class AssistantMemoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("assistant_memory_prefs", Context.MODE_PRIVATE)

    fun getGeminiApiKey(): String = prefs.getString("gemini_api_key", "") ?: ""

    fun saveGeminiApiKey(key: String) {
        prefs.edit().putString("gemini_api_key", key.trim()).apply()
    }

    fun getGmailCredentials(): Pair<String, String> {
        val email = prefs.getString("gmail_address", "") ?: ""
        val pw = prefs.getString("gmail_app_password", "") ?: ""
        return email to pw
    }

    fun saveGmailCredentials(email: String, appPassword: String) {
        prefs.edit()
            .putString("gmail_address", email.trim())
            .putString("gmail_app_password", appPassword.filterNot { it.isWhitespace() })
            .apply()
    }

    fun isMonitorEnabled(): Boolean = prefs.getBoolean("monitor_enabled", true)

    fun setMonitorEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("monitor_enabled", enabled).apply()
    }

    fun loadTasks(): List<TaskItem> {
        val raw = prefs.getString("tasks_json", "[]") ?: "[]"
        val arr = JSONArray(raw)
        return (0 until arr.length()).map { idx ->
            val obj = arr.getJSONObject(idx)
            TaskItem(
                id = obj.getString("id"),
                title = obj.getString("title"),
                done = obj.optBoolean("done", false),
                createdAtMillis = obj.optLong("createdAtMillis", System.currentTimeMillis())
            )
        }
    }

    fun saveTasks(tasks: List<TaskItem>) {
        val arr = JSONArray()
        tasks.forEach { t ->
            arr.put(JSONObject().apply {
                put("id", t.id)
                put("title", t.title)
                put("done", t.done)
                put("createdAtMillis", t.createdAtMillis)
            })
        }
        prefs.edit().putString("tasks_json", arr.toString()).apply()
    }

    fun addTask(title: String): List<TaskItem> {
        val updated = listOf(TaskItem(id = System.currentTimeMillis().toString(), title = title.trim())) + loadTasks()
        saveTasks(updated)
        return updated
    }

    fun toggleTask(id: String): List<TaskItem> {
        val updated = loadTasks().map { if (it.id == id) it.copy(done = !it.done) else it }
        saveTasks(updated)
        return updated
    }

    fun completeTaskByTitle(query: String): Pair<List<TaskItem>, String?> {
        val tasks = loadTasks()
        val q = query.trim().lowercase()
        val target = tasks.firstOrNull { !it.done && (q.isBlank() || it.title.lowercase().contains(q)) }
            ?: return tasks to null
        val updated = tasks.map { if (it.id == target.id) it.copy(done = true) else it }
        saveTasks(updated)
        return updated to target.title
    }

    fun deleteTask(id: String): List<TaskItem> {
        val updated = loadTasks().filterNot { it.id == id }
        saveTasks(updated)
        return updated
    }

    fun loadNotes(): List<MemoryNote> {
        val raw = prefs.getString("notes_json", "[]") ?: "[]"
        val arr = JSONArray(raw)
        return (0 until arr.length()).map { idx ->
            val obj = arr.getJSONObject(idx)
            MemoryNote(
                id = obj.getString("id"),
                text = obj.getString("text"),
                createdAtMillis = obj.optLong("createdAtMillis", System.currentTimeMillis())
            )
        }
    }

    fun addNote(text: String): List<MemoryNote> {
        val updated = listOf(MemoryNote(id = System.currentTimeMillis().toString(), text = text.trim())) + loadNotes()
        val arr = JSONArray()
        updated.forEach { n ->
            arr.put(JSONObject().apply {
                put("id", n.id)
                put("text", n.text)
                put("createdAtMillis", n.createdAtMillis)
            })
        }
        prefs.edit().putString("notes_json", arr.toString()).apply()
        return updated
    }
}
