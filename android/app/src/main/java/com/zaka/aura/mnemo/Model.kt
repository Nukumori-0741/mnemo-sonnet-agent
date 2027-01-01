package com.zaka.aura.mnemo

import org.json.JSONObject

/**
 * sea/model/ 重写（安卓版）：
 * - ModelBackend 抽象 + extractJson（base.py）
 * - LocalBackend：Aura 的 Gemma 3 1B LiteRT-LM（经回调注入，见 Fusion.kt）
 * - RuleBackend：模型没下载/没就绪时的确定性规则规划器（mock.py + cascade.py 规则层合并）：
 *   识别计算/查概念/查记忆/写文件意图，输出协议 JSON；拿到观察后给 final。
 *   明说：这是规则兜底，不是模型推理，能力边界就是这几类意图。
 * 砍掉：api.py（云端 API，与离线定位冲突）、numpy_lm/numpy_backend（自研 numpy 语言模型，
 * 安卓已有真模型 Gemma 3 1B 替代）、cascade 的 formatter 二段模型（1B 单模型直出协议 JSON）。
 */

data class GenerationConfig(val temperature: Double = 0.2, val maxTokens: Int = 512,
                            val jsonMode: Boolean = false)

data class Message(val role: String, val content: String)

abstract class ModelBackend {
    abstract val name: String
    open val variant: String get() = name
    val version: String get() = "Mnemo-Sonnet/$variant"
    abstract fun generate(messages: List<Message>, config: GenerationConfig? = null): String
    open fun reload(adapterPath: String?) { }
    open fun describe(): String = "$version [$name] — 记忆驱动的自我进化模型（Memory-native Self-evolving Model）"
}

/** 从模型输出提取第一个 JSON 对象；非对象 JSON 明确抛错。 */
fun extractJson(text: String): JSONObject {
    var s = text.trim()
    if (s.startsWith("```")) {
        s = s.replace(Regex("^```[A-Za-z0-9_-]*\\s*\\n?"), "")
            .replace(Regex("\\n?```\\s*$"), "").trim()
    }
    try {
        return JSONObject(s)
    } catch (e: Exception) {
        // 合法但非对象（list/number/string）与坏 JSON 都往下逐个 { 试
        if (s.startsWith("[") || s.startsWith("\"") || s.toDoubleOrNull() != null) {
            throw IllegalArgumentException("模型输出是合法 JSON 但不是对象：${s.take(200)}")
        }
    }
    for (i in s.indices) {
        if (s[i] != '{') continue
        // 从 i 起找能解析的最短对象（逐个 } 收缩试）
        var end = s.length
        while (end > i) {
            val cand = s.substring(i, end)
            try { return JSONObject(cand) } catch (e: Exception) {
                end = cand.lastIndexOf('}')
                if (end <= 0) break
                end += i
            }
        }
    }
    throw IllegalArgumentException("JSON 解析失败: ${s.take(200)}")
}

/** 规则规划器后端：无模型时的确定性兜底，协议与 ReAct 对齐。 */
class RuleBackend : ModelBackend() {
    override val name = "rule"
    override val variant = "base-rule"

    override fun generate(messages: List<Message>, config: GenerationConfig?): String {
        val lastUser = messages.lastOrNull { it.role == "user" }?.content ?: ""
        // 拿到观察结果 -> final（观察后还跟着 STEP_HINT，往回找最近一条观察）
        val lastObs = messages.lastOrNull {
            it.role == "user" && it.content.startsWith("观察：")
        }?.content
        if (lastObs != null) {
            val obs = lastObs.removePrefix("观察：").trim()
            return JSONObject().put("thought", "工具已返回结果")
                .put("final", "根据工具结果：$obs").toString()
        }
        if (lastUser.contains("反思") && lastUser.contains("失败")) {
            return JSONObject()
                .put("diagnosis", "规则规划器未覆盖该意图或工具返回为空")
                .put("lesson", "换个说法或拆小任务；计算/查概念/查记忆是当前覆盖面")
                .put("next_plan", "先查记忆与概念，再决定是否需要模型").toString()
        }
        val task = extractTask(messages)
        return plan(task).toString()
    }

    private fun extractTask(messages: List<Message>): String {
        // system 里没有任务；第一条 user 是任务（可能带记忆块前缀，取最后一段）
        val first = messages.firstOrNull { it.role == "user" }?.content ?: ""
        return first.substringAfterLast("\n\n").trim().ifEmpty { first.trim() }
    }

    private fun plan(task: String): JSONObject {
        val t = task.trim()
        // 计算：含算术表达式
        val expr = Regex("[-+*/().0-9\\s]{3,}").findAll(t)
            .map { it.value.trim() }
            .filter { it.any { c -> c.isDigit() } && it.any { c -> c in "+-*/" } }
            .maxByOrNull { it.length }
        if (expr != null && (t.contains("计算") || t.contains("等于") || t.contains("多少") ||
                Regex("^[\\d\\s+\\-*/().=？?]+$").matches(t))) {
            return action("需要先核实信息，调用 calculator", "calculator",
                JSONObject().put("expression", expr.replace("=", "").trim()))
        }
        if (Regex("什么是|查查|了解|介绍").containsMatchIn(t)) {
            return action("需要先核实信息，调用 search", "search",
                JSONObject().put("query", t))
        }
        if (Regex("记得|回忆|之前|上次|我.*说过").containsMatchIn(t)) {
            return action("回忆过去的记录，调用 memory_search", "memory_search",
                JSONObject().put("query", t))
        }
        if (t.startsWith("记住")) {
            return action("写入长期记忆", "memory_remember",
                JSONObject().put("text", t.removePrefix("记住").trim()))
        }
        // 覆盖不到就如实 final，不编造
        return JSONObject().put("thought", "规则规划器未覆盖该意图")
            .put("final", "这件事超出规则兜底的覆盖面（计算/查概念/查记忆/记住）。" +
                "下载并加载 Gemma 3 1B 模型后，Agent 能处理更自由的任务。").toString()
            .let { JSONObject(it) }
    }

    private fun action(thought: String, tool: String, args: JSONObject): JSONObject =
        JSONObject().put("thought", thought)
            .put("action", JSONObject().put("tool", tool).put("args", args))
}
