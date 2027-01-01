package com.zaka.aura.mnemo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * sea/memory/ 重写：向量索引 + 双时序图谱 + Memory Sleep + 四层记忆引擎。
 * 持久化：原版 npz 向量文件安卓无 numpy，改 JSON（ids+mat 同构校验保留）。
 */

class VectorIndex(val dim: Int, private val file: File) {
    init { require(dim > 0) { "VectorIndex dim 必须是正整数，收到 $dim" } }
    val ids = mutableListOf<String>()
    val mat = mutableListOf<FloatArray>()

    init {
        if (file.exists()) {
            try {
                val o = JSONObject(file.readText(Charsets.UTF_8))
                val ia = o.getJSONArray("ids"); val ma = o.getJSONArray("mat")
                require(ia.length() == ma.length()) { "向量索引 ids/mat 错位: ids ${ia.length()} 条，mat ${ma.length()} 行" }
                for (i in 0 until ia.length()) {
                    val row = ma.getJSONArray(i)
                    require(row.length() == dim) { "向量索引维度不符: 行长 ${row.length()}，期望 $dim" }
                    val v = FloatArray(dim) { row.getDouble(it).toFloat() }
                    require(v.all { it.isFinite() }) { "向量索引含 NaN/Inf" }
                    ids.add(ia.getString(i)); mat.add(v)
                }
            } catch (e: Exception) {
                throw IllegalStateException("向量索引文件损坏 ${file.path}: ${e.message}", e)
            }
        }
    }

    private fun validate(vec: FloatArray) {
        require(vec.size == dim) { "向量维度不符: ${vec.size}，期望 $dim" }
        require(vec.all { it.isFinite() }) { "向量含 NaN/Inf" }
    }

    fun add(vec: FloatArray, idx: String) {
        require(idx.isNotEmpty()) { "VectorIndex.add 的 idx 不能为空" }
        validate(vec)
        mat.add(vec.copyOf()); ids.add(idx)
    }

    fun remove(idx: String): Boolean {
        var removed = false
        var i = 0
        while (i < ids.size) {
            if (ids[i] == idx) { ids.removeAt(i); mat.removeAt(i); removed = true } else i++
        }
        return removed
    }

    fun search(q: FloatArray, topK: Int = 5): List<Pair<Double, String>> {
        validate(q)
        val k = max(0, min(topK, ids.size))
        if (k == 0) return emptyList()
        return ids.indices.map { cosine(mat[it], q) to ids[it] }
            .sortedByDescending { it.first }.take(k)
    }

    fun save() {
        file.parentFile?.mkdirs()
        val o = JSONObject().put("ids", JSONArray(ids))
            .put("mat", JSONArray().also { a -> mat.forEach { row -> a.put(JSONArray(row.map { it.toDouble() })) } })
        val tmp = File(file.path + ".tmp")
        tmp.writeText(o.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
    }

    val size: Int get() = ids.size
}

/** 双时序知识图谱（Graphiti 风格）：同 subject+predicate 旧事实失效不删除。 */
class TemporalGraph(private val file: File) {
    val facts = mutableListOf<TemporalFact>()
    init {
        if (file.exists()) {
            try {
                val arr = JSONArray(file.readText(Charsets.UTF_8))
                for (i in 0 until arr.length()) {
                    try { facts.add(TemporalFact.fromJson(arr.getJSONObject(i))) }
                    catch (e: Exception) { /* 坏记录逐条跳过 */ }
                }
            } catch (e: Exception) { /* 整文件坏当空图，不崩 */ }
        }
    }

    fun add(subject: String, predicate: String, obj: String, source: String = ""): TemporalFact {
        require(subject.isNotBlank()) { "TemporalFact subject 不能为空" }
        require(predicate.isNotBlank()) { "TemporalFact predicate 不能为空" }
        val now = System.currentTimeMillis() / 1000.0
        for (f in facts) if (f.subject == subject && f.predicate == predicate && f.validTo == null) f.validTo = now
        val f = TemporalFact(subject, predicate, obj, source = source)
        facts.add(f); save()
        return f.copy()
    }

    fun query(subject: String? = null, predicate: String? = null, includeExpired: Boolean = false): List<TemporalFact> {
        val now = System.currentTimeMillis() / 1000.0
        return facts.filter { f ->
            (includeExpired || f.validTo == null || f.validTo!! > now) &&
                (subject == null || f.subject == subject) &&
                (predicate == null || f.predicate == predicate)
        }.map { it.copy() }
    }

    fun save() {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(JSONArray().also { a -> facts.forEach { a.put(it.toJson()) } }.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
    }
}

/** Memory Sleep：L1 精确重复+TTL 过期，L2 向量相似聚类；归档不删除。 */
object Sleep {
    private fun identity(it: MemoryItem): Triple<String, String, String> {
        var day = ""
        it.originTs?.let { anchor ->
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            day = fmt.format(Date((anchor * 1000).toLong()))
        }
        return Triple(it.layer.v, it.text.trim(), day)
    }
    private fun survivorKey(it: MemoryItem) = Triple(it.salience, it.accessCount.toDouble(), it.ts)

    fun sleep(
        items: MutableMap<String, MemoryItem>, embedder: Embedder? = null,
        now: Double = System.currentTimeMillis() / 1000.0, l2Threshold: Double = 0.92
    ): JSONObject {
        val report = JSONObject().put("l1_duplicates", 0).put("l1_expired", 0)
            .put("l2_merged", 0).put("kept", 0)
        val archived = JSONArray()
        var live = items.values.filter { it.status == "current" }

        for (it in live) {
            val ttl = it.ttlSeconds ?: continue
            val base = it.originTs ?: it.ts
            if (now - base > ttl) {
                it.status = "archived"
                report.put("l1_expired", report.getInt("l1_expired") + 1)
                archived.put(it.id)
            }
        }
        live = live.filter { it.status == "current" }

        val groups = live.groupBy { identity(it) }
        for (group in groups.values) {
            if (group.size < 2) continue
            val sorted = group.sortedWith(compareByDescending<MemoryItem> { survivorKey(it).first }
                .thenByDescending { survivorKey(it).second }.thenByDescending { survivorKey(it).third })
            for (dup in sorted.drop(1)) {
                dup.status = "archived"; dup.supersededBy = sorted[0].id
                report.put("l1_duplicates", report.getInt("l1_duplicates") + 1)
                archived.put(dup.id)
            }
        }
        live = live.filter { it.status == "current" }

        if (embedder != null && live.size > 1) {
            try {
                val vecs = embedder.encode(live.map { it.text })
                val taken = mutableSetOf<Int>()
                val order = live.indices.sortedWith(
                    compareByDescending<Int> { survivorKey(live[it]).first }
                        .thenByDescending { survivorKey(live[it]).second }
                        .thenByDescending { survivorKey(live[it]).third })
                for (i in order) {
                    if (i in taken || live[i].status != "current") continue
                    for (j in order) {
                        if (j == i || j in taken) continue
                        if (live[j].layer != live[i].layer) continue
                        if (cosine(vecs[i], vecs[j]) >= l2Threshold) {
                            live[j].status = "archived"; live[j].supersededBy = live[i].id
                            taken.add(j)
                            report.put("l2_merged", report.getInt("l2_merged") + 1)
                            archived.put(live[j].id)
                        }
                    }
                    taken.add(i)
                }
            } catch (e: Exception) {
                report.put("l2_error", "${e.javaClass.simpleName}: ${e.message}")
            }
        }
        report.put("kept", items.values.count { it.status == "current" })
        report.put("archived_ids", archived)
        return report
    }
}

data class Recalled(val item: MemoryItem, val score: Double)

const val DEFAULT_RECALL_MIN_SCORE = 0.15

/** 统一记忆引擎：工作/情景/语义/程序（技能库）四层。 */
class MemoryEngine(
    private val root: File,
    val embedder: Embedder = HashingEmbedder(),
    private val workingCapacity: Int = 20
) {
    val dim: Int = embedder.dim
    val working = mutableListOf<MemoryItem>()
    val items = LinkedHashMap<String, MemoryItem>()
    var degraded = false; private set
    var degradedReason = ""; private set
    val episodic = VectorIndex(dim, File(root, "episodic.json"))
    val semantic = VectorIndex(dim, File(root, "semantic.json"))
    val graph = TemporalGraph(File(root, "facts.json"))
    val skills = SkillLibrary(File(root, "skills"), embedder)

    init {
        root.mkdirs()
        val f = File(root, "items.json")
        if (f.exists()) {
            try {
                val arr = JSONArray(f.readText(Charsets.UTF_8))
                for (i in 0 until arr.length()) {
                    try {
                        val it = MemoryItem.fromJson(arr.getJSONObject(i))
                        items[it.id] = it
                    } catch (e: Exception) { /* 坏记录逐条跳过 */ }
                }
            } catch (e: Exception) { /* 整文件坏当空库 */ }
        }
    }

    fun remember(
        text: String, layer: MemoryLayer = MemoryLayer.SEMANTIC, kind: String = "note",
        salience: Double = 0.5, meta: JSONObject = JSONObject(),
        originTs: Double? = null, originId: String = "", originTz: String = "",
        ttlSeconds: Double? = null
    ): MemoryItem {
        val it = MemoryItem(layer, kind.ifEmpty { "note" }, text, meta,
            if (salience.isFinite()) salience else 0.5,
            originTs = originTs, originId = originId, originTz = originTz, ttlSeconds = ttlSeconds)
        if (layer == MemoryLayer.WORKING) {
            working.add(it)
            while (working.size > max(0, workingCapacity)) working.removeAt(0)
            return it
        }
        val index = when (layer) {
            MemoryLayer.EPISODIC -> episodic
            MemoryLayer.SEMANTIC -> semantic
            else -> null
        }
        if (index != null) {
            try {
                index.add(embedder.encodeOne(it.text), it.id)
            } catch (e: Exception) {
                // 降级不丢数据：文本照存、词检索兜底，且明说
                degraded = true
                degradedReason = "embedder 不可用: ${e.javaClass.simpleName}: ${e.message}"
            }
        }
        items[it.id] = it
        try { save() } catch (e: Exception) {
            items.remove(it.id); index?.remove(it.id); throw e
        }
        return it
    }

    fun recall(query: String, topK: Int = 5, minScore: Double = DEFAULT_RECALL_MIN_SCORE): List<Recalled> {
        if (topK <= 0 || query.isBlank()) return emptyList()
        val qv = try {
            embedder.encodeOne(query)
        } catch (e: Exception) {
            degraded = true
            degradedReason = "embedder 不可用: ${e.javaClass.simpleName}: ${e.message}"
            return recallKeyword(query, topK)
        }
        val best = HashMap<String, Double>()
        for (index in listOf(episodic, semantic)) {
            for ((score, idx) in index.search(qv, topK)) {
                if (score >= minScore && score > (best[idx] ?: Double.NEGATIVE_INFINITY)) best[idx] = score
            }
        }
        val out = best.entries.mapNotNull { (idx, score) ->
            items[idx]?.takeIf { it.status == "current" }?.let { Recalled(it, score) }
        }.sortedWith(compareByDescending<Recalled> { it.score }
            .thenByDescending { it.item.salience }.thenByDescending { it.item.ts })
            .take(topK)
        out.forEach { it.item.accessCount++ }
        if (out.isNotEmpty()) try { save() } catch (e: Exception) { }
        return out
    }

    private fun recallKeyword(query: String, k: Int): List<Recalled> {
        val q = searchTokens(query)
        if (q.isEmpty()) return emptyList()
        return items.values.filter { it.status == "current" }.mapNotNull { it ->
            val overlap = q.intersect(searchTokens(it.text)).size
            if (overlap > 0) Recalled(it, overlap.toDouble() / max(1, q.size)) else null
        }.sortedWith(compareByDescending<Recalled> { it.score }
            .thenByDescending { it.item.salience }.thenByDescending { it.item.ts }).take(k)
    }

    /** 冲突处理：旧条目标 superseded（不删），新条目为 current。 */
    fun supersede(oldId: String, newText: String): MemoryItem {
        val old = items[oldId] ?: throw NoSuchElementException("未找到记忆: $oldId")
        val new = remember(newText, old.layer, old.kind)
        old.status = "superseded"; old.supersededBy = new.id
        save()
        return new
    }

    fun sleep(): JSONObject {
        val report = Sleep.sleep(items, embedder)
        val arr = report.getJSONArray("archived_ids")
        for (i in 0 until arr.length()) {
            episodic.remove(arr.getString(i)); semantic.remove(arr.getString(i))
        }
        save()
        return report
    }

    fun exportAll(): List<JSONObject> = items.values.map { it.toJson() }

    fun buildContext(query: String, k: Int = 4): String {
        val hits = recall(query, k)
        if (hits.isEmpty()) return ""
        return hits.joinToString("\n") { "- [${it.item.kind}] ${it.item.text.take(150)}" }
    }

    fun save() {
        root.mkdirs()
        val tmp = File(root, "items.json.tmp")
        tmp.writeText(JSONArray().also { a -> items.values.forEach { a.put(it.toJson()) } }.toString(), Charsets.UTF_8)
        val target = File(root, "items.json")
        if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
        episodic.save(); semantic.save(); graph.save()
    }
}
