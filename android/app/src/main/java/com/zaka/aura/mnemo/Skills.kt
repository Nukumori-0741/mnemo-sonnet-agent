package com.zaka.aura.mnemo

import org.json.JSONArray
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * sea/memory/skill_library.py 重写（Voyager 风格可执行技能库）。
 * 执行边界：技能 code/tests 是受限 DSL（见 Expr.kt），不是 Python；
 * 原版隔离子进程在安卓改成无 IO 能力的解释器，隔离语义保留。
 */
class SkillLibrary(private val root: File, private val embedder: Embedder? = null) {
    val skills = LinkedHashMap<String, Skill>()

    init {
        root.mkdirs()
        val f = File(root, "skills.json")
        if (f.exists()) {
            try {
                val arr = JSONArray(f.readText(Charsets.UTF_8))
                for (i in 0 until arr.length()) {
                    try {
                        val s = Skill.fromJson(arr.getJSONObject(i))
                        skills[s.name] = s
                    } catch (e: Exception) { /* 坏记录逐条跳过 */ }
                }
            } catch (e: Exception) { }
        }
    }

    fun add(skill: Skill): Skill {
        require(skill.name.isNotBlank()) { "Skill.name 不能为空" }
        require(skill.code.isNotBlank()) { "Skill.code 不能为空" }
        val old = skills[skill.name]
        if (old != null && skill.version <= old.version) skill.version = old.version + 1
        skills[skill.name] = skill
        save()
        return skill
    }

    fun get(name: String): Skill? = skills[name]
    val size: Int get() = skills.size

    fun search(query: String, topK: Int = 1, minConfidence: Double = 0.0, minScore: Double = 0.2): List<Pair<Skill, Double>> {
        if (topK <= 0 || query.isBlank()) return emptyList()
        val candidates = skills.values.filter { it.status == "active" && it.confidence >= minConfidence }
        if (candidates.isEmpty()) return emptyList()
        val qTokens = searchTokens(query)
        val embedScores = HashMap<String, Double>()
        if (embedder != null) {
            try {
                val texts = listOf(query) + candidates.map { "${it.name} ${it.description} ${it.tags.joinToString(" ")}" }
                val vecs = embedder.encode(texts)
                candidates.forEachIndexed { i, s ->
                    embedScores[s.name] = max(0.0, cosine(vecs[0], vecs[i + 1]))
                }
            } catch (e: Exception) { embedScores.clear() }
        }
        val scored = mutableListOf<Pair<Skill, Double>>()
        for (s in candidates) {
            val doc = "${s.name} ${s.description} ${s.tags.joinToString(" ")}"
            val dTokens = searchTokens(doc)
            val overlap = qTokens.intersect(dTokens).size
            var tokenScore = 0.0
            if (overlap > 0 && qTokens.isNotEmpty() && dTokens.isNotEmpty()) {
                val cos = overlap / sqrt(qTokens.size.toDouble() * dTokens.size)
                val containment = overlap.toDouble() / min(qTokens.size, dTokens.size)
                tokenScore = max(cos, 0.8 * containment)
            }
            var score = max(tokenScore, embedScores[s.name] ?: 0.0)
            if (query.trim().isNotEmpty() && doc.contains(query.trim())) score = max(score, 0.9)
            if (score >= max(0.0, minScore) && score > 0) {
                scored.add(s to (min(1.0, score) * 1e6).toLong() / 1e6)
            }
        }
        return scored.sortedWith(compareByDescending<Pair<Skill, Double>> { it.second }
            .thenByDescending { it.first.confidence }.thenBy { it.first.name }).take(topK)
    }

    /** 真判失败：tests 在受限解释器里执行，断言失败/出错返回 false。 */
    fun validate(skill: Skill): Pair<Boolean, String> {
        if (skill.tests.isBlank()) return false to "无测试"
        if (skill.code.isBlank()) return false to "无技能代码"
        return try {
            // tests 可用 run(x) 形式引用技能：先把 code 以 x=测试入参方式不可行，
            // 约定 tests 直接写 assert 表达式，其中 run(...) 由解释器替换为技能求值。
            runTests(skill)
            true to "通过"
        } catch (e: Exception) {
            false to "${e.javaClass.simpleName}: ${e.message}"
        }
    }

    private fun runTests(skill: Skill) {
        // 把 tests 里的 run(arg) 逐个替换成技能 code 对 arg 的求值结果字面量
        var tests = skill.tests
        val runCall = Regex("run\\(([^()]*)\\)")
        var guard = 0
        while (true) {
            val m = runCall.find(tests) ?: break
            if (++guard > 50) throw Expr.ExprError("tests 里 run() 调用过多")
            val argExpr = m.groupValues[1].trim()
            val argVal = if (argExpr.isEmpty()) null else Expr.safeEval(argExpr)
            val result = Expr.run(skill.code, mapOf("x" to argVal))
            val literal = when (result) {
                is String -> "\"" + result.replace("\"", "") + "\""
                is Boolean -> if (result) "True" else "False"
                null -> "None"
                else -> Expr.format(result)
            }
            tests = tests.replaceRange(m.range, literal)
        }
        Expr.run(tests)
    }

    /** 执行 active 技能，返回 (结果, 信息)；失败记 failure。 */
    fun execute(name: String, kwargs: Map<String, Any?> = emptyMap()): Pair<Any?, String> {
        val s = skills[name] ?: return null to "未找到技能: $name"
        if (s.status != "active") return null to "技能 $name 状态为 ${s.status}，不可执行"
        return try {
            val result = Expr.run(s.code, kwargs)
            s.success = max(0, s.success) + 1
            saveQuietly()
            result to "成功"
        } catch (e: Exception) {
            s.failure = max(0, s.failure) + 1
            saveQuietly()
            null to "${e.javaClass.simpleName}: ${e.message}"
        }
    }

    /** 新技能先入草稿，审过才进 active，不直接上线。 */
    fun proposeDraft(skill: Skill): Skill {
        skill.status = "draft"
        return add(skill)
    }

    fun approve(name: String): Pair<Boolean, String> {
        val s = skills[name] ?: return false to "未找到技能: $name"
        val (ok, msg) = validate(s)
        if (!ok) return false to "验证未过，不批准: $msg"
        s.status = "active"; save()
        return true to "已批准上线"
    }

    fun reject(name: String): Boolean {
        val s = skills[name] ?: return false
        if (s.status != "draft") return false
        s.status = "retired"; save()
        return true
    }

    fun retireLowPerformers(minSamples: Int = 5, minSuccessRate: Double = 0.3): List<String> {
        val retired = mutableListOf<String>()
        for (s in skills.values) {
            val total = s.success + s.failure
            if (s.status == "active" && total >= minSamples &&
                s.success.toDouble() / total < minSuccessRate) {
                s.status = "retired"; retired.add(s.name)
            }
        }
        if (retired.isNotEmpty()) save()
        return retired
    }

    private fun saveQuietly() { try { save() } catch (e: Exception) { } }

    fun save() {
        root.mkdirs()
        val tmp = File(root, "skills.json.tmp")
        tmp.writeText(JSONArray().also { a -> skills.values.forEach { a.put(it.toJson()) } }.toString(), Charsets.UTF_8)
        val target = File(root, "skills.json")
        if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
    }
}
