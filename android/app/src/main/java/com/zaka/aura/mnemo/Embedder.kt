package com.zaka.aura.mnemo

import java.security.MessageDigest
import kotlin.math.sqrt

/** sea/memory/embedder.py 重写：零依赖哈希嵌入（与 Python 版同 token/同 md5 映射）。
 *  sentence-transformers 版安卓无对应运行时，砍掉并回退哈希，与原版 build_embedder 回退语义一致。 */

val CJK_RUN = Regex("[一-鿿㐀-䶿぀-ヿ가-힣]+")
val LATIN_WORD = Regex("[a-z0-9]+")

/** 中英混合分词：英文单词 + CJK unigram/bigram（skill_library._search_tokens 同款）。 */
fun searchTokens(text: String): Set<String> {
    val t = text.lowercase()
    val toks = mutableSetOf<String>()
    LATIN_WORD.findAll(t).forEach { toks.add(it.value) }
    for (m in CJK_RUN.findAll(t)) {
        val run = m.value
        run.forEach { toks.add(it.toString()) }
        for (i in 0 until run.length - 1) toks.add(run.substring(i, i + 2))
    }
    return toks
}

interface Embedder {
    val name: String
    val dim: Int
    fun encode(texts: List<String>): List<FloatArray>
    fun encodeOne(text: String): FloatArray = encode(listOf(text))[0]
}

class HashingEmbedder(override val dim: Int = 256, val ngram: Int = 2) : Embedder {
    override val name = "hashing"
    init {
        require(dim > 0) { "HashingEmbedder dim 必须是正整数，收到 $dim" }
        require(ngram > 0) { "HashingEmbedder ngram 必须是正整数，收到 $ngram" }
    }

    private fun tokens(text: String): List<String> {
        val t = text.lowercase()
        val toks = mutableListOf<String>()
        LATIN_WORD.findAll(t).forEach { toks.add(it.value) }
        for (m in CJK_RUN.findAll(t)) {
            val run = m.value
            run.forEach { toks.add(it.toString()) }
            if (ngram > 1) for (i in 0..run.length - ngram) toks.add(run.substring(i, i + ngram))
        }
        return toks.ifEmpty { if (t.isNotEmpty()) listOf(t) else listOf("<empty>") }
    }

    override fun encode(texts: List<String>): List<FloatArray> = texts.map { text ->
        val vec = FloatArray(dim)
        val md = MessageDigest.getInstance("MD5")
        for (tok in tokens(text)) {
            val h = md.digest(tok.toByteArray(Charsets.UTF_8))
            // 与 Python int(md5.hexdigest()[:8],16) 一致：前 4 字节大端无符号
            val v = ((h[0].toLong() and 0xff) shl 24) or ((h[1].toLong() and 0xff) shl 16) or
                ((h[2].toLong() and 0xff) shl 8) or (h[3].toLong() and 0xff)
            val idx = (v % dim).toInt()
            val sign = if (((v shr 20) and 1L) == 1L) 1f else -1f
            vec[idx] += sign
        }
        var norm = 0.0
        for (x in vec) norm += x.toDouble() * x
        norm = sqrt(norm)
        if (norm > 0) for (i in vec.indices) vec[i] = (vec[i] / norm).toFloat()
        vec
    }
}

fun buildEmbedder(kind: String = "hashing", dim: Int = 256): Embedder {
    return when (kind.trim().lowercase()) {
        "hashing", "hash" -> HashingEmbedder(dim)
        // 安卓无 sentence-transformers 运行时：与原版一样回退哈希，不假装可用
        "st", "sentence-transformers", "sentence_transformers", "sbert" -> HashingEmbedder(dim)
        else -> throw IllegalArgumentException("未知 embedder kind: $kind（可用: hashing / st）")
    }
}

fun cosine(a: FloatArray, b: FloatArray): Double {
    var dot = 0.0; var na = 0.0; var nb = 0.0
    for (i in a.indices) { dot += a[i].toDouble() * b[i]; na += a[i].toDouble() * a[i]; nb += b[i].toDouble() * b[i] }
    val d = sqrt(na) * sqrt(nb)
    return if (d > 0) dot / d else 0.0
}
