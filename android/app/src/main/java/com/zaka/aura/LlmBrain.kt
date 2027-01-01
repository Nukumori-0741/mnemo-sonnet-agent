package com.zaka.aura

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** 模型吐出来的四个字段 */
class BrainResult {
    @JvmField var kind: String = ""
    @JvmField var title: String = ""
    @JvmField var timePhrase: String = ""
    @JvmField var priority: String = ""
    @JvmField var raw: String = ""
}

interface BrainCallback {
    fun onDone(ok: Boolean, result: BrainResult?)
}

interface LoadCallback {
    fun onLoaded(ok: Boolean)
}

interface ProgressCallback {
    fun onProgress(percent: Int, downloaded: Long, total: Long)
}

interface DownloadCallback {
    fun onDone(ok: Boolean, message: String)
}

/**
 * 本地大模型：Gemma 3 1B（Google 开源模型）的 LiteRT-LM 版本，
 * 由 Google LiteRT-LM 在手机上直接跑，不联网推理。
 */
object LlmBrain {

    const val MODEL_NAME = "Gemma 3 1B"
    const val MODEL_FILE = "gemma3-1b-it-int4.litertlm"
    const val MODEL_URL =
        "https://huggingface.co/lotapa/gemma3-1b-it-int4.litertlm/resolve/main/gemma3-1b-it-int4.litertlm"
    const val MODEL_URL_BACKUP =
        "https://huggingface.co/cuesetac/gemma-3-1b-it-litertlm/resolve/main/Gemma3-1B-IT_multi-prefill-seq_q4_ekv4096.litertlm"
    const val MODEL_BYTES = 584417280L
    const val MODEL_SHA256 = "1325ae366d31950f137c9c357b9fa89448b176d76998180c08ceaca78bba98be"

    private const val SYSTEM_PROMPT =
        "你是 Aura 的本地解析引擎。把用户说的中文一句话，整理成一条个人事项。\n" +
            "严格按下面四行输出，不要解释，不要多余的字，不要 markdown：\n" +
            "类型: 日程 或 待办 或 提醒 或 笔记\n" +
            "标题: 不超过 18 个字的关键内容（去掉时间词）\n" +
            "时间: 原话里的时间短语（例如 明天下午3点 / 下周三 / 30分钟后）。没有就写 无\n" +
            "优先级: 高 或 普通 或 低"

    private var engine: Engine? = null
    @Volatile private var ready = false
    @Volatile private var loading = false
    private val main = Handler(Looper.getMainLooper())

    @JvmStatic
    fun isReady(): Boolean = ready

    @JvmStatic
    fun isLoading(): Boolean = loading

    @JvmStatic
    fun modelFile(ctx: Context): File = File(ctx.filesDir, MODEL_FILE)

    @JvmStatic
    fun hasModel(ctx: Context): Boolean {
        val f = File(ctx.filesDir, MODEL_FILE)
        return f.exists() && f.length() > MODEL_BYTES * 95 / 100
    }

    /** 把已经下载好的模型加载进内存 */
    @JvmStatic
    fun load(ctx: Context, cb: LoadCallback?) {
        if (ready) {
            cb?.onLoaded(true)
            return
        }
        if (loading) return
        val f = File(ctx.filesDir, MODEL_FILE)
        if (!f.exists() || f.length() < MODEL_BYTES * 95 / 100) {
            cb?.onLoaded(false)
            return
        }
        loading = true
        val appCtx = ctx.applicationContext
        thread(name = "aura-llm-load") {
            var ok = false
            try {
                Engine.setNativeMinLogSeverity(LogSeverity.ERROR)
                val cfg = EngineConfig(
                    modelPath = f.absolutePath,
                    backend = Backend.CPU(),
                    cacheDir = appCtx.cacheDir.absolutePath
                )
                val e = Engine(cfg)
                e.initialize()
                engine = e
                ok = true
            } catch (t: Throwable) {
                engine = null
                ok = false
            } finally {
                ready = ok
                loading = false
            }
            main.post { cb?.onLoaded(ok) }
        }
    }

    /** 让模型把一句话解析成结构化事项 */
    @JvmStatic
    fun parse(ctx: Context, text: String, cb: BrainCallback) {
        val e = engine
        if (e == null || !ready) {
            cb.onDone(false, null)
            return
        }
        thread(name = "aura-llm-parse") {
            var res: BrainResult? = null
            try {
                val convCfg = ConversationConfig(
                    systemInstruction = Contents.of(SYSTEM_PROMPT),
                    samplerConfig = SamplerConfig(topK = 20, topP = 0.9, temperature = 0.2, seed = 0),
                    thinkingConfig = ThinkingConfig(enableThinking = false)
                )
                val conv = e.createConversation(convCfg)
                try {
                    val msg = conv.sendMessage(text)
                    res = parseReply(textOf(msg))
                } finally {
                    conv.close()
                }
            } catch (t: Throwable) {
                res = null
            }
            val out = res
            main.post { cb.onDone(out != null, out) }
        }
    }


    /** 通用生成（ReAct Agent 用）：任意 prompt 进、原文出。回调在主线程。 */
    @JvmStatic
    fun generateRaw(ctx: Context, prompt: String, cb: (String?) -> Unit) {
        val e = engine
        if (e == null || !ready) { cb(null); return }
        thread(name = "aura-llm-raw") {
            var out: String? = null
            try {
                val convCfg = ConversationConfig(
                    samplerConfig = SamplerConfig(topK = 20, topP = 0.9, temperature = 0.2, seed = 0),
                    thinkingConfig = ThinkingConfig(enableThinking = false)
                )
                val conv = e.createConversation(convCfg)
                try {
                    out = textOf(conv.sendMessage(prompt))
                } finally {
                    conv.close()
                }
            } catch (t: Throwable) {
                out = null
            }
            val result = out
            main.post { cb(result) }
        }
    }

    private fun textOf(msg: Message?): String {
        if (msg == null) return ""
        val sb = StringBuilder()
        val list = msg.contents?.contents ?: return ""
        for (c in list) {
            if (c is Content.Text) sb.append(c.text)
        }
        return sb.toString()
    }

    private fun parseReply(raw: String): BrainResult? {
        val r = BrainResult()
        r.raw = raw
        var got = 0
        for (line in raw.split('\n')) {
            val s = line.trim().replace("**", "").replace("：", ":").removePrefix("- ").trim()
            when {
                s.startsWith("类型") -> { r.kind = after(s); got++ }
                s.startsWith("标题") -> { r.title = after(s); got++ }
                s.startsWith("时间") -> { r.timePhrase = after(s); got++ }
                s.startsWith("优先级") -> { r.priority = after(s); got++ }
            }
        }
        if (got < 2) return null
        return r
    }

    private fun after(s: String): String {
        val i = s.indexOf(':')
        return if (i >= 0) s.substring(i + 1).trim() else ""
    }

    /** 下载模型文件到应用私有目录 */
    @JvmStatic
    fun download(ctx: Context, progress: ProgressCallback?, done: DownloadCallback?) {
        val appCtx = ctx.applicationContext
        val target = File(appCtx.filesDir, MODEL_FILE)
        if (target.exists() && target.length() > MODEL_BYTES * 95 / 100) {
            done?.onDone(true, "模型已存在")
            return
        }
        thread(name = "aura-llm-download") {
            var ok = false
            var msg = ""
            val part = File(appCtx.filesDir, "$MODEL_FILE.part")
            val urls = arrayOf(MODEL_URL, MODEL_URL_BACKUP)
            for (u in urls) {
                try {
                    part.delete()
                    val conn = URL(u).openConnection() as HttpURLConnection
                    conn.connectTimeout = 20000
                    conn.readTimeout = 60000
                    conn.instanceFollowRedirects = true
                    conn.setRequestProperty("User-Agent", "Aura/1.0 (Android)")
                    conn.connect()
                    val code = conn.responseCode
                    if (code !in 200..299) throw RuntimeException("HTTP $code")
                    val total = if (conn.contentLengthLong > 0) conn.contentLengthLong else MODEL_BYTES
                    conn.inputStream.use { input ->
                        FileOutputStream(part).use { out ->
                            val buf = ByteArray(256 * 1024)
                            var got = 0L
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                got += n
                                val pct = ((got * 100) / total).toInt()
                                main.post { progress?.onProgress(pct, got, total) }
                            }
                        }
                    }
                    if (part.length() < MODEL_BYTES * 95 / 100) throw RuntimeException("下载不完整")
                    if (!MODEL_SHA256.equals(sha256(part), ignoreCase = true)) throw RuntimeException("文件校验不通过")
                    if (target.exists()) target.delete()
                    if (!part.renameTo(target)) throw RuntimeException("写文件失败")
                    ok = true
                    break
                } catch (t: Throwable) {
                    msg = t.message ?: "下载失败"
                    part.delete()
                }
            }
            main.post { done?.onDone(ok, msg) }
        }
    }

    private fun sha256(f: File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        val out = StringBuilder()
        for (b in md.digest()) out.append(String.format("%02x", b))
        return out.toString()
    }
}
