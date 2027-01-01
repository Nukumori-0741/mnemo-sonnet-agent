package com.zaka.aura.mnemo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * sea/evolution/ 重写：轨迹收集 → SFT 数据构建 → A/B 评测判定 → promote/rollback。
 * 边界（明说）：手机上不做真训练（无 GPU/框架），SFT 数据导出为 JSONL 文件，
 * 可拿去电脑端训练；promote/rollback 判定逻辑与原版一致，作用于技能/策略版本记录。
 */

class SFTBuilder(private val minScore: Double = 0.75) {
    init { require(minScore.isFinite()) { "min_score 必须有限" } }

    fun build(trajs: List<Trajectory>): List<JSONObject> {
        val best = LinkedHashMap<String, JSONObject>()
        for (t in trajs) {
            if (t.success != true || !t.score.isFinite() || t.score < minScore) continue
            val msgs = trajectoryToMessages(t)
            if (msgs.isEmpty() || msgs[0].optString("role") != "user") continue
            val last = try { JSONObject(msgs.last().optString("content")) } catch (e: Exception) { continue }
            if (msgs.last().optString("role") != "assistant" || !last.has("final")) continue
            val sample = JSONObject()
                .put("messages", JSONArray(msgs))
                .put("meta", JSONObject().put("score", t.score).put("model_version", t.modelVersion))
            val prev = best[t.task]
            if (prev == null || t.score > prev.getJSONObject("meta").getDouble("score")) {
                best[t.task] = sample
            }
        }
        return best.values.toList()
    }

    private fun trajectoryToMessages(t: Trajectory): List<JSONObject> {
        val msgs = mutableListOf<JSONObject>()
        for (e in t.events) {
            when (e.type) {
                EventType.TASK -> {
                    val text = e.content.optString("task").ifEmpty { t.task }
                    if (text.isNotEmpty()) msgs.add(msg("user", text))
                }
                EventType.ACTION -> {
                    val action = e.content.optJSONObject("action")
                    val payload = when {
                        action != null -> JSONObject()
                            .put("thought", e.content.optString("thought")).put("action", action)
                        e.content.optString("tool").isNotEmpty() -> JSONObject()
                            .put("thought", e.content.optString("thought"))
                            .put("action", JSONObject()
                                .put("tool", e.content.optString("tool"))
                                .put("args", e.content.optJSONObject("args") ?: JSONObject()))
                        else -> continue
                    }
                    msgs.add(msg("assistant", payload.toString()))
                }
                EventType.OBSERVATION -> msgs.add(msg("user",
                    "observation: ${e.content.optString("result").take(200)}"))
                EventType.FINAL -> {
                    val payload = JSONObject()
                    e.content.optString("thought").takeIf { it.isNotEmpty() }
                        ?.let { payload.put("thought", it) }
                    payload.put("final", e.content.optString("answer")
                        .ifEmpty { e.content.optString("final") })
                    msgs.add(msg("assistant", payload.toString()))
                }
                else -> { } // plan/reflection/error/system 不进 SFT
            }
        }
        return msgs
    }

    private fun msg(role: String, content: String) =
        JSONObject().put("role", role).put("content", content)
}

class EvolutionLoop(
    private val root: File,
    val minScore: Double = 0.75,
    val minSamples: Int = 4,
    private val promoteMinDelta: Double = 0.0,
    private val circuitBreakDelta: Double = -0.05
) {
    val history = mutableListOf<JSONObject>()

    init {
        require(minScore.isFinite() && promoteMinDelta.isFinite() && circuitBreakDelta.isFinite()) {
            "进化参数必须为有限数"
        }
        require(circuitBreakDelta <= 0) { "circuit_break_delta 应为负数（跌幅熔断线）" }
        root.mkdirs()
        val f = File(root, "history.json")
        if (f.exists()) try {
            val arr = JSONArray(f.readText(Charsets.UTF_8))
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { history.add(it) }
        } catch (e: Exception) { }
    }

    fun collectTrajectories(trajs: List<Trajectory>): List<Trajectory> =
        trajs.filter { it.success == true && it.score.isFinite() && it.score >= minScore }

    fun buildSft(trajs: List<Trajectory>): List<JSONObject> =
        SFTBuilder(minScore).build(trajs)

    /** A/B 判定：promote 必须真有提升，跌破熔断线 circuit_break。 */
    fun evaluate(baseline: Double, candidate: Double): String {
        require(baseline.isFinite() && candidate.isFinite()) { "baseline/candidate 必须为有限数" }
        val delta = candidate - baseline
        if (delta < circuitBreakDelta) return "circuit_break"
        if (delta > 0 && delta >= promoteMinDelta - 1e-9) return "promote"
        return "rollback"
    }

    fun record(entry: JSONObject) {
        history.add(entry)
        root.mkdirs()
        val tmp = File(root, "history.json.tmp")
        tmp.writeText(JSONArray(history).toString(), Charsets.UTF_8)
        val target = File(root, "history.json")
        if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
    }

    /** 导出 SFT JSONL 到工作区，返回文件与条数。 */
    fun exportSft(trajs: List<Trajectory>, outFile: File): Pair<File, Int> {
        val samples = buildSft(trajs)
        outFile.parentFile?.mkdirs()
        outFile.writeText(samples.joinToString("\n") { it.toString() }, Charsets.UTF_8)
        record(JSONObject().put("event", "sft_export").put("samples", samples.size)
            .put("ts", System.currentTimeMillis() / 1000.0))
        return outFile to samples.size
    }
}

/** 黄金集 A/B 评测：逐题隔离异常，一题崩只记该题失败。 */
class Evaluator(private val golden: List<JSONObject> = emptyList()) {
    fun run(agent: ReActAgent, tasks: List<JSONObject>? = null): JSONObject {
        val list = tasks ?: golden
        val results = JSONArray()
        val errors = JSONArray()
        var passed = 0
        var scoreSum = 0.0
        for (t in list) {
            val taskText = t.optString("task").takeIf { it.isNotEmpty() }
            try {
                require(taskText != null) { "题目缺 task 字段: $t" }
                val traj = agent.run(taskText,
                    if (t.isNull("expected")) null else t.optString("expected").ifEmpty { null })
                require(traj.score.isFinite()) { "轨迹 score 非法: ${traj.score}" }
                val success = traj.success == true
                if (success) passed++
                scoreSum += traj.score
                results.put(JSONObject().put("task", taskText).put("success", success)
                    .put("score", traj.score).put("error", JSONObject.NULL))
            } catch (e: Exception) {
                val err = "${e.javaClass.simpleName}: ${e.message}"
                results.put(JSONObject().put("task", taskText ?: JSONObject.NULL)
                    .put("success", false).put("score", 0.0).put("error", err))
                errors.put(JSONObject().put("task", taskText ?: JSONObject.NULL).put("error", err))
            }
        }
        val n = list.size
        return JSONObject()
            .put("pass_rate", if (n > 0) passed.toDouble() / n else 0.0)
            .put("avg_score", if (n > 0) scoreSum / n else 0.0)
            .put("n", n).put("errors", errors).put("results", results)
    }
}
