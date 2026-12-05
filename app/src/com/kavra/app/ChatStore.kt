package com.kavra.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One saved conversation. */
class Session(
    val id: Long,
    var title: String,
    var updated: Long,
    val messages: MutableList<Pair<String, String>> = ArrayList()
)

/**
 * Persists chat sessions in files/sessions.json. The old single-conversation
 * files/chat.json is migrated once so existing users keep their history.
 */
class ChatStore(private val ctx: Context) {

    private val file = File(ctx.filesDir, "sessions.json")
    private val legacy = File(ctx.filesDir, "chat.json")

    fun load(): ArrayList<Session> {
        val out = ArrayList<Session>()
        if (file.exists()) {
            try {
                val root = JSONObject(file.readText())
                val arr = root.optJSONArray("sessions") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optLong("id", 0L)
                    val title = o.optString("title", "")
                    val updated = o.optLong("updated", id)
                    val msgs = ArrayList<Pair<String, String>>()
                    val ma = o.optJSONArray("messages") ?: JSONArray()
                    for (j in 0 until ma.length()) {
                        val m = ma.optJSONObject(j) ?: continue
                        val role = m.optString("role")
                        val content = m.optString("content")
                        if (role.isNotEmpty() && content.isNotEmpty()) {
                            msgs.add(role to content)
                        }
                    }
                    if (msgs.isNotEmpty()) {
                        out.add(Session(id, title, updated, msgs))
                    }
                }
            } catch (_: Throwable) {
                out.clear()
            }
        }
        if (out.isEmpty() && legacy.exists()) {
            migrateLegacy(out)
        }
        out.sortByDescending { it.updated }
        return out
    }

    private fun migrateLegacy(out: MutableList<Session>) {
        try {
            val arr = JSONArray(legacy.readText())
            val msgs = ArrayList<Pair<String, String>>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val role = o.optString("role")
                val content = o.optString("content")
                if (role.isNotEmpty() && content.isNotEmpty()) {
                    msgs.add(role to content)
                }
            }
            if (msgs.isEmpty()) return
            val stamp = legacy.lastModified().takeIf { it > 0 } ?: System.currentTimeMillis()
            val firstUser = msgs.firstOrNull { it.first == "user" }?.second ?: ""
            out.add(Session(stamp, titleFor(firstUser), stamp, msgs))
            save(out)
            // Do not migrate the same legacy file again after the user deletes
            // every session; sessions.json is now the source of truth.
            legacy.delete()
        } catch (_: Throwable) {
        }
    }

    fun save(sessions: List<Session>) {
        try {
            val arr = JSONArray()
            for (s in sessions) {
                val o = JSONObject()
                o.put("id", s.id)
                o.put("title", s.title)
                o.put("updated", s.updated)
                val ma = JSONArray()
                for ((role, content) in s.messages) {
                    ma.put(JSONObject().put("role", role).put("content", content))
                }
                o.put("messages", ma)
                arr.put(o)
            }
            val text = JSONObject().put("sessions", arr).toString()
            val tmp = File(ctx.filesDir, "sessions.json.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
        } catch (_: Throwable) {
        }
    }

    /** A short title from the first user message. */
    fun titleFor(text: String): String {
        val one = text.replace(Regex("\\s+"), " ").trim()
        if (one.isEmpty()) return "Yeni sohbet"
        return if (one.length > 42) one.take(41) + "…" else one
    }
}
