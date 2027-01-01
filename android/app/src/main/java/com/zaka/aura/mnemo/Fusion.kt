package com.zaka.aura.mnemo

import android.content.Context
import com.zaka.aura.LlmBrain
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * sea/fusion/fused_agent.py 重写 + Aura 融合门面：
 * 模型（Gemma 3 1B 本地 / 规则兜底）× Agent × 记忆 × 进化，全部离线。
 * MainActivity 只跟这一层打交道。
 */

/** Gemma 3 1B 后端：阻塞式 generate（在后台线程调用），模型未就绪抛错由上层降级。 */
class LocalGemmaBackend(private val ctx: Context) : ModelBackend() {
    override val name = "gemma3-1b-litert"
    override val variant = "gemma3-1b"

    override fun generate(messages: List<Message>, config: GenerationConfig?): String {
        if (!LlmBrain.isReady()) throw IllegalStateException("Gemma 3 1B 模型未就绪")
        val prompt = messages.joinToString("\n\n") { m ->
            when (m.role) {
                "system" -> m.content
                "assistant" -> "助手：${m.content}"
                else -> "用户：${m.content}"
            }
        } + "\n助手："
        val latch = CountDownLatch(1)
        var out: String? = null
        LlmBrain.generateRaw(ctx, prompt) { text -> out = text; latch.countDown() }
        if (!latch.await(120, TimeUnit.SECONDS)) throw IllegalStateException("模型生成超时")
        return out ?: throw IllegalStateException("模型生成失败")
    }
}

class FusedAgent(
    private val backend: ModelBackend,
    val memory: MemoryEngine,
    private val tools: ToolRegistry,
    private val trajFile: File,
    config: AgentConfig = AgentConfig()
) {
    val agent = ReActAgent(backend, memory, tools, trajFile, cfg = config)

    fun chat(task: String): String = agent.run(task).finalAnswer

    /** 教一条事实：时序图谱与语义记忆双写，保证之后能 recall。 */
    fun teach(subject: String, predicate: String, obj: String): String {
        val parts = listOf(subject.trim(), predicate.trim(), obj.trim())
        require(parts.all { it.isNotEmpty() }) { "subject / predicate / obj 均不能为空" }
        memory.graph.add(parts[0], parts[1], parts[2])
        val text = "${parts[0]} ${parts[1]} ${parts[2]}"
        memory.remember(text, MemoryLayer.SEMANTIC, "fact", 0.9,
            JSONObject().put("subject", parts[0]).put("predicate", parts[1]).put("obj", parts[2]))
        return text
    }

    fun modelCard(): String = backend.describe()
}

/** Aura × Mnemo 融合门面（Java UI 入口）。 */
class AuraMnemo private constructor(ctx: Context) {
    private val appCtx = ctx.applicationContext
    private val root = File(appCtx.filesDir, "mnemo").apply { mkdirs() }
    val memory = MemoryEngine(File(root, "memory"))
    val workspace = Workspace(File(root, "workspaces"))
    val tools = ToolRegistry(workspace.path("main"), memory)
    val evolution = EvolutionLoop(File(root, "evolution"))
    private val trajFile = File(root, "trajectories.json")
    val checkpoint = Checkpoint(File(root, "checkpoint.json"))

    /** 模型就绪用 Gemma，未就绪规则兜底；每次调用现判，下载完自动切换。 */
    fun fused(): FusedAgent {
        val backend: ModelBackend =
            if (LlmBrain.isReady()) LocalGemmaBackend(appCtx) else RuleBackend()
        return FusedAgent(backend, memory, tools, trajFile)
    }

    fun backendName(): String =
        if (LlmBrain.isReady()) "Gemma 3 1B 本地模型" else "规则兜底（模型未下载/未就绪）"

    // ---- 事项进记忆 ----
    fun onTaskCreated(title: String, kind: String, raw: String, timeMs: Long) {
        val clean = sanitizeToolOutput(raw)
        memory.remember(clean, MemoryLayer.EPISODIC, "task_input", 0.6,
            JSONObject().put("title", title).put("kind", kind),
            originTs = System.currentTimeMillis() / 1000.0)
        memory.remember("事项「$title」类型 $kind" +
            if (timeMs > 0) " 时间 ${java.util.Date(timeMs)}" else "",
            MemoryLayer.SEMANTIC, "task", 0.7)
        memory.graph.add(title, "类型", kind)
        if (timeMs > 0) memory.graph.add(title, "时间", java.util.Date(timeMs).toString())
    }

    fun onTaskDone(title: String, done: Boolean) {
        memory.remember("事项「$title」${if (done) "已完成" else "取消完成"}",
            MemoryLayer.EPISODIC, "task_done", 0.5)
        memory.graph.add(title, "状态", if (done) "已完成" else "未完成")
    }

    fun recallContext(text: String): String = memory.buildContext(text, 4)

    // ---- 夜间整理流水线（Orchestrator 真执行）----
    fun nightlyPipeline(): String {
        val orch = Orchestrator()
        orch.addTask(DagTask("sleep", "Memory Sleep L1/L2 整理"))
        orch.addTask(DagTask("retire", "低成功率技能退休", listOf("sleep")))
        orch.addTask(DagTask("sft", "收集轨迹导出 SFT", listOf("retire")))
        val (_, results) = orch.run { task, _ ->
            when (task.name) {
                "sleep" -> {
                    val r = memory.sleep()
                    "整理：重复归档 ${r.optInt("l1_duplicates")}，过期 ${r.optInt("l1_expired")}，" +
                        "相似合并 ${r.optInt("l2_merged")}，保留 ${r.optInt("kept")}"
                }
                "retire" -> {
                    val retired = memory.skills.retireLowPerformers()
                    if (retired.isEmpty()) "无技能退休" else "退休技能：${retired.joinToString("、")}"
                }
                "sft" -> {
                    val trajs = loadTrajectories()
                    val (file, n) = evolution.exportSft(trajs,
                        File(workspace.path("main"), "sft.jsonl"))
                    "SFT 样本 $n 条 → ${file.name}（工作区内，可导出到电脑训练）"
                }
                else -> "未知任务"
            }
        }
        checkpoint.save(JSONObject().put("last_nightly", System.currentTimeMillis()))
        return results.values.joinToString("\n") { "· $it" }
    }

    fun loadTrajectories(): List<Trajectory> {
        if (!trajFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(trajFile.readText(Charsets.UTF_8))
            (0 until arr.length()).mapNotNull {
                arr.optJSONObject(it)?.let { o -> Trajectory.fromJson(o) }
            }
        } catch (e: Exception) { emptyList() }
    }

    /** 黄金集评测（内置小集，规则/模型后端都可跑）。 */
    fun runGoldenEval(): String {
        val golden = listOf(
            JSONObject().put("task", "计算 (12 + 8) * 3 等于多少？").put("expected", "60"),
            JSONObject().put("task", "什么是 Transformer？").put("expected", "自注意力"),
            JSONObject().put("task", "计算 100 / 4 等于多少？").put("expected", "25")
        )
        val before = loadTrajectories().size
        val report = Evaluator(golden).run(fused().agent)
        val verdict = evolution.evaluate(0.0, report.optDouble("avg_score"))
        evolution.record(JSONObject().put("event", "golden_eval")
            .put("pass_rate", report.optDouble("pass_rate"))
            .put("avg_score", report.optDouble("avg_score"))
            .put("verdict_vs_zero", verdict)
            .put("ts", System.currentTimeMillis() / 1000.0))
        return "黄金集 ${report.optInt("n")} 题，通过率 " +
            "${(report.optDouble("pass_rate") * 100).toInt()}%，平均分 " +
            "${"%.2f".format(report.optDouble("avg_score"))}（后端：${backendName()}，新增轨迹 ${loadTrajectories().size - before} 条）"
    }

    fun statsText(): String {
        val items = memory.items.values
        val current = items.count { it.status == "current" }
        val superseded = items.count { it.status == "superseded" }
        val archived = items.count { it.status == "archived" }
        val skills = memory.skills.skills.values
        return "记忆：当前 $current 条（情景 ${items.count { it.layer == MemoryLayer.EPISODIC && it.status == "current" }} / " +
            "语义 ${items.count { it.layer == MemoryLayer.SEMANTIC && it.status == "current" }}），" +
            "已改口 $superseded，已归档 $archived\n" +
            "时序事实：${memory.graph.query(includeExpired = true).size} 条（当前有效 ${memory.graph.query().size}）\n" +
            "技能：${skills.size} 个（在用 ${skills.count { it.status == "active" }} / " +
            "待审 ${skills.count { it.status == "draft" }} / 退休 ${skills.count { it.status == "retired" }}）\n" +
            "轨迹：${loadTrajectories().size} 条\n" +
            "后端：${backendName()}" +
            if (memory.degraded) "\n⚠ 记忆降级：${memory.degradedReason}" else ""
    }

    companion object {
        @Volatile private var instance: AuraMnemo? = null
        @JvmStatic
        fun get(ctx: Context): AuraMnemo =
            instance ?: synchronized(this) { instance ?: AuraMnemo(ctx).also { instance = it } }
    }
}
