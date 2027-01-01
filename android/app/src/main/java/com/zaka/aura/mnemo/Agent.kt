package com.zaka.aura.mnemo

import org.json.JSONObject
import java.io.File
import kotlin.math.abs

/**
 * sea/agent/ 重写：ReAct（思考→行动→观察→反思→沉淀）+ 提示词模板。
 * 护栏接入：Budget 步数预算、CircuitBreaker 工具熔断、工具输出消毒（在 Tools 内）。
 * 轨迹落盘 trajectories.json，进化闭环从这里收集。
 */

object Prompts {
    fun system(tools: String, memory: String): String = """
你是一个 ReAct 智能体：交替进行思考（Thought）与行动（Action），借助工具完成任务，而不是凭记忆直接作答。

$tools

$memory

每一步只输出一个 JSON 对象，不要有任何前缀、解释或 markdown 代码块。两种形态二选一：
1. 调用工具：{"thought": "你的简短思考", "action": {"tool": "工具名", "args": {"参数名": "参数值"}}}
2. 给出最终答案：{"thought": "你的简短思考", "final": "最终答案"}
也可以用 finish 工具结束任务（args 里给 answer），效果与 final 相同。

- 涉及计算、查证、读写文件时，必须先调用工具核实，不要心算或凭印象作答。
- 查新知识（概念、文档、外部信息）用 search；只有回忆自己过去的记录与经验时才用 memory_search，不要混淆。
- 只有用户原话里已经写出表达式时才用 expr_exec，不要为了查名词自己编表达式。
- 每次只调用一个工具；拿到观察结果后再决定下一步。
- 参数必须原样取自用户任务或观察结果，不要改写、不要编造。
- 信息足够时立刻用 final 作答，不要重复调用已经拿过结果的工具。

${fewshot()}
""".trimIndent()

    fun observation(result: String) = "观察：$result"
    const val STEP_HINT = "请根据上面的观察结果继续下一步：还需要信息就再调用一个工具，" +
        "信息已足够就直接输出 final 给出最终答案。只输出一个 JSON 对象。"
    const val FINALIZE = "步数即将用完，请立即根据已有的观察结果输出 final 给出最终答案，" +
        "不要再调用工具。只输出一个 JSON 对象。"
    fun reflect(task: String, answer: String, reason: String) = """
上一轮任务失败了，请做一次复盘反思，找出问题出在哪、教训是什么、下次怎么做。

任务：$task
上一轮的回答：$answer
失败原因：$reason

只输出一个 JSON 对象，不要有任何其他文字，格式为：
{"diagnosis": "失败根源的诊断", "lesson": "应当吸取的教训", "next_plan": "下一次的具体行动计划"}
""".trimIndent()

    fun fewshot(): String = """
用户：计算 (12 + 8) * 3 等于多少？
助手：{"thought": "需要先核实信息，调用 calculator", "action": {"tool": "calculator", "args": {"expression": "(12 + 8) * 3"}}}
观察：60
助手：{"thought": "工具已返回结果", "final": "根据工具结果：(12 + 8) * 3 = 60"}

用户：什么是 Transformer？
助手：{"thought": "需要先核实信息，调用 search", "action": {"tool": "search", "args": {"query": "什么是 Transformer？"}}}
观察：- Transformer 由 Vaswani 等人在 2017 年提出，核心是自注意力机制。
助手：{"thought": "工具已返回结果", "final": "根据工具结果：Transformer 由 Vaswani 等人在 2017 年提出，核心是自注意力机制。"}
""".trimIndent()
}

data class AgentConfig(
    var maxSteps: Int = 6, var maxRetries: Int = 1,
    val temperature: Double = 0.2, val maxTokens: Int = 512,
    val reflectOnFail: Boolean = true, val injectMemory: Boolean = true,
    val skillRouteMinConfidence: Double = 0.7, val skillRouteMinScore: Double = 0.55
)

class ReActAgent(
    private val backend: ModelBackend,
    private val memory: MemoryEngine?,
    private val tools: ToolRegistry,
    private val trajFile: File? = null,
    val name: String = "agent",
    private val cfg: AgentConfig = AgentConfig()
) {
    init {
        cfg.maxSteps = maxOf(1, cfg.maxSteps)
        cfg.maxRetries = maxOf(0, cfg.maxRetries)
    }

    private val breaker = CircuitBreaker(failureThreshold = 3, cooldownSeconds = 30.0)

    fun run(task: String, expected: String? = null, sessionId: String? = null): Trajectory {
        val traj = Trajectory(task, sessionId ?: newId("sess"), name,
            modelVersion = try { backend.version } catch (e: Exception) { "unknown" })
        traj.add(EventType.TASK, JSONObject().put("task", task))
        val budget = Budget(maxSteps = cfg.maxSteps * (cfg.maxRetries + 1), maxChars = 200000)
        var memoryBlock = ""
        if (memory != null && cfg.injectMemory) {
            try {
                memory.remember(task, MemoryLayer.WORKING, "task", 0.4)
                memoryBlock = memory.buildContext(task, 4).ifEmpty { "（暂无相关记忆）" }
            } catch (e: Exception) {
                traj.add(EventType.ERROR, JSONObject().put("reason", "记忆注入失败: ${e.message}"))
                memoryBlock = "（暂无相关记忆）"
            }
        }
        // 技能路由：高置信技能直接执行
        val routed = trySkillRoute(task)
        if (routed != null) {
            val (skillName, result, args) = routed
            traj.add(EventType.ACTION, JSONObject().put("tool", "skill:$skillName").put("args", args))
            traj.add(EventType.OBSERVATION, JSONObject().put("result", result))
            traj.finalAnswer = result
            traj.success = judge(traj.finalAnswer, expected)
            traj.score = score(traj)
            traj.add(EventType.FINAL, JSONObject().put("answer", traj.finalAnswer))
            persist(traj)
            return traj
        }

        var attempt = 0
        while (true) {
            attempt++
            var backendFailed = false
            val messages = buildMessages(task, memoryBlock)
            var finished = false
            for (step in 0 until cfg.maxSteps) {
                if (!budget.spend()) {
                    traj.add(EventType.ERROR, JSONObject().put("reason", "预算耗尽: ${budget.report()}"))
                    break
                }
                val raw = try {
                    backend.generate(messages, GenerationConfig(cfg.temperature, cfg.maxTokens))
                } catch (e: Exception) {
                    backendFailed = true
                    traj.add(EventType.ERROR, JSONObject()
                        .put("reason", "模型后端异常: ${e.javaClass.simpleName}: ${e.message}"))
                    if (traj.finalAnswer.isEmpty()) {
                        traj.finalAnswer = bestObservation(traj)
                            ?: "[模型后端异常] ${e.javaClass.simpleName}: ${e.message}"
                    }
                    break
                }
                budget.spend(raw.length)
                val parsed = try { extractJson(raw) } catch (e: Exception) { null }
                if (parsed == null) {
                    traj.add(EventType.ERROR, JSONObject().put("raw", raw.take(300))
                        .put("reason", "JSON 解析失败"))
                    messages.add(Message("user",
                        "你的输出无法解析为 JSON 对象。请只输出一个 JSON 对象，不要有任何前缀、解释或 markdown 代码块。"))
                    continue
                }
                val thought = parsed.optString("thought")
                var action = parsed.optJSONObject("action")
                if (action == null && parsed.opt("action") is String) {
                    action = JSONObject().put("tool", parsed.optString("action")).put("args", JSONObject())
                }
                val tool = action?.optString("tool") ?: ""
                val argsObj = action?.optJSONObject("args")
                if (tool.isNotEmpty() && tool != "finish" && action != null && argsObj == null &&
                    action.has("args")) {
                    traj.add(EventType.ERROR, JSONObject().put("raw", raw.take(300))
                        .put("reason", "action.args 不是 JSON 对象"))
                    messages.add(Message("user", "action.args 必须是 JSON 对象。"))
                    continue
                }
                if (tool.isNotEmpty() && tool != "finish") {
                    val args = argsObj ?: JSONObject()
                    val ev = traj.add(EventType.ACTION, JSONObject()
                        .put("thought", thought).put("tool", tool).put("args", args))
                    val obs = if (!breaker.allow()) {
                        "[熔断] 工具连续失败，冷却中，暂不调用"
                    } else {
                        val r = tools.runTool(tool, jsonToMap(args))
                        if (r.startsWith("[错误]") || r.startsWith("[工具异常]") || r.startsWith("[计算失败]")) {
                            breaker.recordFailure()
                        } else breaker.recordSuccess()
                        r
                    }
                    traj.add(EventType.OBSERVATION, JSONObject()
                        .put("tool", tool).put("result", obs), ev.id)
                    messages.add(Message("assistant", parsed.toString()))
                    messages.add(Message("user", Prompts.observation(obs)))
                    messages.add(Message("user",
                        if (step >= cfg.maxSteps - 2) Prompts.FINALIZE else Prompts.STEP_HINT))
                    continue
                }
                if (tool == "finish") {
                    traj.finalAnswer = (argsObj?.opt("answer") ?: "").toString()
                    traj.add(EventType.FINAL, JSONObject()
                        .put("thought", thought).put("answer", traj.finalAnswer))
                    finished = true; break
                }
                if (parsed.has("final")) {
                    traj.finalAnswer = parsed.opt("final")?.toString() ?: ""
                    traj.add(EventType.FINAL, JSONObject()
                        .put("thought", thought).put("answer", traj.finalAnswer))
                    finished = true; break
                }
                traj.add(EventType.ERROR, JSONObject().put("raw", raw.take(300))
                    .put("reason", "既无 action 也无 final"))
                messages.add(Message("user",
                    "每条输出必须包含 action（调用工具）或 final（给出最终答案）之一。"))
            }
            if (!finished && traj.finalAnswer.isEmpty()) {
                traj.add(EventType.ERROR, JSONObject().put("reason", "达到最大步数仍未作答"))
                traj.finalAnswer = bestObservation(traj) ?: ""
            }
            traj.success = judge(traj.finalAnswer, expected)
            traj.score = score(traj)
            if (traj.success == false && !backendFailed && cfg.reflectOnFail &&
                attempt <= cfg.maxRetries) {
                val reason = failureReason(traj, expected)
                val reflection = reflect(task, traj.finalAnswer, reason)
                traj.reflections.add(reflection)
                traj.add(EventType.REFLECTION, JSONObject().put("content", reflection))
                memoryBlock += "\n【上一次失败的经验】$reflection"
                traj.metadata.put("prev_answer", traj.finalAnswer)
                traj.finalAnswer = ""
                continue
            }
            break
        }
        traj.add(EventType.SYSTEM, JSONObject().put("attempts", attempt).put("score", traj.score))
        persist(traj)
        return traj
    }

    private fun buildMessages(task: String, memoryBlock: String): MutableList<Message> =
        mutableListOf(
            Message("system", Prompts.system(tools.toolsPrompt(),
                if (memoryBlock.isNotEmpty()) "相关记忆：\n$memoryBlock" else "")),
            Message("user", task)
        )

    private fun trySkillRoute(task: String): Triple<String, String, JSONObject>? {
        val m = memory ?: return null
        val hits = try {
            m.skills.search(task, 1, cfg.skillRouteMinConfidence)
        } catch (e: Exception) { return null }
        if (hits.isEmpty()) return null
        val (skill, score) = hits[0]
        if (score < cfg.skillRouteMinScore) return null
        val kwargs = inferSkillArgs(task) ?: return null
        val (ok, _) = m.skills.validate(skill)
        if (!ok) return null
        val (result, msg) = m.skills.execute(skill.name, kwargs)
        if (result == null) return null
        return Triple(skill.name, Expr.format(result),
            JSONObject().also { o -> kwargs.forEach { (k, v) -> o.put(k, v) } })
    }

    private fun inferSkillArgs(task: String): Map<String, Any?>? {
        val nums = extractNumbers(task)
        return if (nums.isNotEmpty()) mapOf("x" to nums[0]) else null
    }

    private fun bestObservation(traj: Trajectory): String? =
        traj.events.lastOrNull { it.type == EventType.OBSERVATION }
            ?.content?.optString("result")?.takeIf { it.isNotEmpty() }

    private fun reflect(task: String, answer: String, reason: String): String {
        return try {
            val raw = backend.generate(listOf(Message("user", Prompts.reflect(task, answer, reason))))
            val o = extractJson(raw)
            listOf("diagnosis", "lesson", "next_plan")
                .mapNotNull { o.optString(it).takeIf { s -> s.isNotEmpty() } }
                .joinToString("；").ifEmpty { raw.take(300) }
        } catch (e: Exception) {
            "反思失败: ${e.message}"
        }
    }

    private fun failureReason(traj: Trajectory, expected: String?): String =
        "期望包含「$expected」，实际回答「${traj.finalAnswer.take(120)}」"

    private fun judge(answer: String, expected: String?): Boolean? {
        if (expected == null) return null
        if (answer.contains(expected)) return true
        val expNums = extractNumbers(expected)
        val ansNums = extractNumbers(answer)
        if (expNums.isNotEmpty() && ansNums.isNotEmpty()) {
            return expNums.all { e -> ansNums.any { a -> abs(a - e) < 1e-9 } }
        }
        return false
    }

    private fun score(traj: Trajectory): Double = when (traj.success) {
        true -> 1.0
        false -> 0.0
        null -> if (traj.finalAnswer.isNotEmpty()) 0.8 else 0.0
    }

    private fun persist(traj: Trajectory) {
        val f = trajFile ?: return
        try {
            f.parentFile?.mkdirs()
            val arr = if (f.exists()) {
                try { org.json.JSONArray(f.readText(Charsets.UTF_8)) }
                catch (e: Exception) { org.json.JSONArray() }
            } else org.json.JSONArray()
            arr.put(traj.toJson())
            // 只留最近 200 条轨迹，防无限膨胀
            val trimmed = org.json.JSONArray()
            for (i in maxOf(0, arr.length() - 200) until arr.length()) trimmed.put(arr.get(i))
            val tmp = File(f.path + ".tmp")
            tmp.writeText(trimmed.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
            // 成功轨迹沉淀为情景记忆
            if (traj.success != false && traj.finalAnswer.isNotEmpty()) {
                memory?.remember("任务「${traj.task}」→ ${traj.finalAnswer.take(200)}",
                    MemoryLayer.EPISODIC, "trajectory", 0.6)
            }
        } catch (e: Exception) { }
    }

    companion object {
        private val NUM_RE = Regex("(?<![\\d.,])(-?(?:\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?|\\.\\d+))(?![\\d]|\\.\\d)")
        fun extractNumbers(text: String): List<Double> {
            val normalized = text.map { c ->
                when (c) {
                    in '０'..'９' -> '0' + (c - '０')
                    '．' -> '.'; '－', '−' -> '-'; else -> c
                }
            }.joinToString("")
            return NUM_RE.findAll(normalized).mapNotNull {
                it.value.replace(",", "").toDoubleOrNull()
            }.toList()
        }
        fun jsonToMap(o: JSONObject): Map<String, Any?> {
            val m = HashMap<String, Any?>()
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                m[k] = if (o.isNull(k)) null else o.get(k)
            }
            return m
        }
    }
}
