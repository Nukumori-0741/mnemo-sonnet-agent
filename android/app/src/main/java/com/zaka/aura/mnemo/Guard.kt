package com.zaka.aura.mnemo

import org.json.JSONObject
import java.io.File
import kotlin.math.max

/** sea/guard.py 重写：熔断、预算、工具输出消毒、常驻断点恢复。 */

private val INJECTION = Regex(
    "(ignore (all )?(previous|above) instructions|" +
        "忽略(以上|之前|前面)(的)?(指令|指示|要求)|" +
        "system\\s*prompt|系统提示词|" +
        "<\\s*/?\\s*(system|assistant|tool)\\s*>|" +
        "\\[INST\\]|\\[/INST\\]|<\\|im_start\\|>|<\\|im_end\\|>)",
    RegexOption.IGNORE_CASE
)
private val CONTROL = Regex("[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f\\x7f]")

/** 消毒工具输出：去控制字符、标记注入尝试、截断。 */
fun sanitizeToolOutput(text: String, maxChars: Int = 8000): String {
    var s = CONTROL.replace(text, "")
    s = INJECTION.replace(s, "[已拦截的注入文本]")
    if (s.length > maxChars) s = s.take(maxChars) + "\n[输出过长，已截断，原长 ${s.length} 字符]"
    return s
}

/** 连续失败达到阈值后打开，冷却期内拒绝调用，之后半开试探。 */
class CircuitBreaker(failureThreshold: Int = 3, private val cooldownSeconds: Double = 30.0) {
    private val threshold = max(1, failureThreshold)
    var failures = 0; private set
    private var openedAt: Double? = null
    val state: String get() {
        val o = openedAt ?: return "closed"
        return if (System.currentTimeMillis() / 1000.0 - o >= cooldownSeconds) "half_open" else "open"
    }
    fun allow(): Boolean = state != "open"
    fun recordSuccess() { failures = 0; openedAt = null }
    fun recordFailure() {
        failures++
        if (failures >= threshold) openedAt = System.currentTimeMillis() / 1000.0
    }
}

/** 步数/字符预算：超了就停，不无限烧。 */
class Budget(maxSteps: Int = 50, maxChars: Int = 200000) {
    val maxSteps = max(1, maxSteps)
    val maxChars = max(1, maxChars)
    var steps = 0; private set
    var chars = 0; private set
    fun spend(chars: Int = 0): Boolean {
        steps++; this.chars += max(0, chars)
        return steps <= maxSteps && this.chars <= maxChars
    }
    val exhausted: Boolean get() = steps > maxSteps || chars > maxChars
    fun report(): JSONObject = JSONObject().apply {
        put("steps", steps); put("max_steps", maxSteps)
        put("chars", chars); put("max_chars", maxChars); put("exhausted", exhausted)
    }
}

/** 常驻断点：状态原子写盘，进程重启后 load 接着跑。 */
class Checkpoint(private val file: File) {
    fun save(state: JSONObject) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(
            JSONObject().put("saved_at", System.currentTimeMillis() / 1000.0)
                .put("state", state).toString(), Charsets.UTF_8
        )
        if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
    }
    fun load(): JSONObject? = try {
        JSONObject(file.readText(Charsets.UTF_8)).optJSONObject("state")
    } catch (e: Exception) { null }
    fun clear() { try { file.delete() } catch (e: Exception) { } }
}
