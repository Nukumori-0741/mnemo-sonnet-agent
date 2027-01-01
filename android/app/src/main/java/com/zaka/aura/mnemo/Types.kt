package com.zaka.aura.mnemo

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/** mnemo sea/types.py 的 Kotlin 重写：事件流、轨迹、记忆、技能、时序事实。 */

fun newId(prefix: String): String = prefix + "_" + UUID.randomUUID().toString().replace("-", "").take(10)

fun sha1(text: String): String {
    val d = MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8))
    return d.joinToString("") { "%02x".format(it) }.take(16)
}

enum class EventType(val v: String) {
    TASK("task"), PLAN("plan"), ACTION("action"), OBSERVATION("observation"),
    REFLECTION("reflection"), ERROR("error"), FINAL("final"), SYSTEM("system");
    companion object { fun from(s: String) = values().firstOrNull { it.v == s } ?: SYSTEM }
}

enum class MemoryLayer(val v: String) {
    WORKING("working"), EPISODIC("episodic"), SEMANTIC("semantic"), PROCEDURAL("procedural");
    companion object {
        fun from(s: String): MemoryLayer =
            values().firstOrNull { it.v == s.trim().lowercase() }
                ?: throw IllegalArgumentException("MemoryItem.layer 不合法: $s")
    }
}

data class Event(
    val type: EventType, val sessionId: String, val agentId: String,
    val content: JSONObject = JSONObject(), val parent: String? = null,
    val id: String = newId("ev"), val ts: Double = System.currentTimeMillis() / 1000.0
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("type", type.v); put("session_id", sessionId); put("agent_id", agentId)
        put("content", content); put("parent", parent ?: JSONObject.NULL)
        put("id", id); put("ts", ts)
    }
    companion object {
        fun fromJson(o: JSONObject) = Event(
            EventType.from(o.optString("type")), o.optString("session_id"),
            o.optString("agent_id"), o.optJSONObject("content") ?: JSONObject(),
            if (o.isNull("parent")) null else o.optString("parent").ifEmpty { null },
            o.optString("id").ifEmpty { newId("ev") }, o.optDouble("ts", System.currentTimeMillis() / 1000.0)
        )
    }
}

data class MemoryItem(
    val layer: MemoryLayer, val kind: String, val text: String,
    val meta: JSONObject = JSONObject(), var salience: Double = 0.5,
    val ts: Double = System.currentTimeMillis() / 1000.0, val id: String = newId("mem"),
    val originTs: Double? = null, val originId: String = "", val originTz: String = "",
    var status: String = "current", var supersededBy: String = "",
    var accessCount: Int = 0, val ttlSeconds: Double? = null
) {
    init { salience = min(1.0, max(0.0, if (salience.isFinite()) salience else 0.5)) }
    fun toJson(): JSONObject = JSONObject().apply {
        put("layer", layer.v); put("kind", kind); put("text", text); put("meta", meta)
        put("salience", salience); put("ts", ts); put("id", id)
        put("origin_ts", originTs ?: JSONObject.NULL); put("origin_id", originId)
        put("origin_tz", originTz); put("status", status); put("superseded_by", supersededBy)
        put("access_count", accessCount); put("ttl_seconds", ttlSeconds ?: JSONObject.NULL)
    }
    companion object {
        fun fromJson(o: JSONObject): MemoryItem {
            val kind = o.optString("kind"); require(kind.isNotEmpty()) { "MemoryItem.kind 必须是非空字符串" }
            require(o.has("text") && o.get("text") is String) { "MemoryItem.text 必须是字符串" }
            val st = o.optString("status", "current")
            return MemoryItem(
                MemoryLayer.from(o.optString("layer")), kind, o.optString("text"),
                o.optJSONObject("meta") ?: JSONObject(),
                o.optDouble("salience", 0.5), o.optDouble("ts", System.currentTimeMillis() / 1000.0),
                o.optString("id").ifEmpty { newId("mem") },
                if (o.isNull("origin_ts")) null else o.optDouble("origin_ts"),
                o.optString("origin_id"), o.optString("origin_tz"),
                if (st in listOf("current", "superseded", "archived")) st else "current",
                o.optString("superseded_by"), max(0, o.optInt("access_count", 0)),
                if (o.isNull("ttl_seconds")) null else o.optDouble("ttl_seconds")
            )
        }
    }
}

data class TemporalFact(
    val subject: String, val predicate: String, val obj: String,
    val eventTime: Double = System.currentTimeMillis() / 1000.0,
    val ingestTime: Double = System.currentTimeMillis() / 1000.0,
    var validTo: Double? = null, val source: String = "", val id: String = newId("fact")
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("subject", subject); put("predicate", predicate); put("obj", obj)
        put("event_time", eventTime); put("ingest_time", ingestTime)
        put("valid_to", validTo ?: JSONObject.NULL); put("source", source); put("id", id)
    }
    companion object {
        fun fromJson(o: JSONObject): TemporalFact {
            require(o.optString("subject").isNotEmpty()) { "TemporalFact.subject 必须是非空字符串" }
            require(o.optString("predicate").isNotEmpty()) { "TemporalFact.predicate 必须是非空字符串" }
            return TemporalFact(
                o.optString("subject"), o.optString("predicate"), o.optString("obj"),
                o.optDouble("event_time", System.currentTimeMillis() / 1000.0),
                o.optDouble("ingest_time", System.currentTimeMillis() / 1000.0),
                if (o.isNull("valid_to")) null else o.optDouble("valid_to"),
                o.optString("source"), o.optString("id").ifEmpty { newId("fact") }
            )
        }
    }
}

data class Skill(
    val name: String, val description: String = "", val code: String,
    val preconditions: String = "", val postconditions: String = "", val tests: String = "",
    val sourceTraj: String = "", var version: Int = 1, var success: Int = 0, var failure: Int = 0,
    val tags: List<String> = emptyList(), val id: String = newId("skill"),
    val createdAt: Double = System.currentTimeMillis() / 1000.0, var status: String = "active"
) {
    val fingerprint: String get() = sha1(code + tests)
    val confidence: Double get() = (max(0, success) + 1.0) / (max(0, success) + max(0, failure) + 2.0)
    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name); put("description", description); put("code", code)
        put("preconditions", preconditions); put("postconditions", postconditions)
        put("tests", tests); put("source_traj", sourceTraj); put("version", version)
        put("success", success); put("failure", failure); put("tags", JSONArray(tags))
        put("id", id); put("created_at", createdAt); put("status", status)
    }
    companion object {
        fun fromJson(o: JSONObject): Skill {
            require(o.optString("name").isNotEmpty()) { "Skill.name 必须是非空字符串" }
            require(o.optString("code").isNotEmpty()) { "Skill.code 必须是非空字符串" }
            val tags = mutableListOf<String>()
            val ta = o.optJSONArray("tags")
            if (ta != null) for (i in 0 until ta.length()) ta.optString(i).takeIf { it.isNotEmpty() }?.let { tags.add(it) }
            else o.optString("tags").takeIf { it.isNotEmpty() }?.let { tags.add(it) }
            val st = o.optString("status", "active")
            return Skill(
                o.optString("name"), o.optString("description"), o.optString("code"),
                o.optString("preconditions"), o.optString("postconditions"), o.optString("tests"),
                o.optString("source_traj"), max(1, o.optInt("version", 1)),
                max(0, o.optInt("success", 0)), max(0, o.optInt("failure", 0)), tags,
                o.optString("id").ifEmpty { newId("skill") },
                o.optDouble("created_at", System.currentTimeMillis() / 1000.0),
                if (st in listOf("draft", "active", "retired")) st else "active"
            )
        }
    }
}

data class Trajectory(
    val task: String, val sessionId: String, val agentId: String = "agent",
    val events: MutableList<Event> = mutableListOf(), var finalAnswer: String = "",
    var success: Boolean? = null, var score: Double = 0.0,
    val reflections: MutableList<String> = mutableListOf(), val modelVersion: String = "base",
    val metadata: JSONObject = JSONObject(), val id: String = newId("traj"),
    val createdAt: Double = System.currentTimeMillis() / 1000.0
) {
    fun add(type: EventType, content: JSONObject, parent: String? = null): Event {
        val ev = Event(type, sessionId, agentId, content, parent); events.add(ev); return ev
    }
    val nSteps: Int get() = events.count { it.type == EventType.ACTION }
    fun toJson(): JSONObject = JSONObject().apply {
        put("task", task); put("session_id", sessionId); put("agent_id", agentId)
        put("events", JSONArray().also { a -> events.forEach { a.put(it.toJson()) } })
        put("final_answer", finalAnswer)
        put("success", success ?: JSONObject.NULL); put("score", score)
        put("reflections", JSONArray(reflections)); put("model_version", modelVersion)
        put("metadata", metadata); put("id", id); put("created_at", createdAt)
    }
    companion object {
        fun fromJson(o: JSONObject): Trajectory {
            val evs = mutableListOf<Event>()
            val ea = o.optJSONArray("events")
            if (ea != null) for (i in 0 until ea.length()) ea.optJSONObject(i)?.let { evs.add(Event.fromJson(it)) }
            val refs = mutableListOf<String>()
            val ra = o.optJSONArray("reflections")
            if (ra != null) for (i in 0 until ra.length()) refs.add(ra.optString(i))
            return Trajectory(
                o.optString("task"), o.optString("session_id"), o.optString("agent_id", "agent"),
                evs, o.optString("final_answer"),
                if (o.isNull("success")) null else o.optBoolean("success"),
                o.optDouble("score", 0.0), refs, o.optString("model_version", "base"),
                o.optJSONObject("metadata") ?: JSONObject(),
                o.optString("id").ifEmpty { newId("traj") },
                o.optDouble("created_at", System.currentTimeMillis() / 1000.0)
            )
        }
    }
}
