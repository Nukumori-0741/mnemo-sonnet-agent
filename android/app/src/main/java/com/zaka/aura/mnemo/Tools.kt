package com.zaka.aura.mnemo

import java.io.File

/**
 * sea/agent/tools.py 重写：工具注册表，参数白名单，输出消毒。
 * 差异（明说）：python_exec 改 expr_exec（受限表达式，无任意代码执行）；
 * file_read/write 限定在 App 私有工作区目录内，越界拒绝。
 */
class ToolRegistry(private val workspaceRoot: File, private val memory: MemoryEngine?) {

    data class Tool(val name: String, val description: String, val args: Map<String, String>,
                    val fn: (Map<String, Any?>) -> String)

    private val registry = LinkedHashMap<String, Tool>()

    init {
        workspaceRoot.mkdirs()
        register("calculator", "计算算术表达式，如 (12+8)*3/5", mapOf("expression" to "算术表达式")) { a ->
            try { Expr.format(Expr.safeEval(a["expression"].toString())) }
            catch (e: Exception) { "[计算失败] ${e.message}" }
        }
        register("expr_exec", "【只有用户直接给表达式时才用】受限表达式求值（非 Python，无文件/网络）",
            mapOf("code" to "表达式")) { a ->
            try { Expr.format(Expr.run(a["code"].toString())) }
            catch (e: Exception) { "[执行失败] ${e.message}" }
        }
        register("file_write", "把内容写入工作区文件", mapOf("path" to "相对路径", "content" to "文件内容")) { a ->
            fileWrite(a["path"].toString(), a["content"]?.toString())
        }
        register("file_read", "读取工作区文件内容", mapOf("path" to "相对路径")) { a ->
            fileRead(a["path"].toString())
        }
        register("search", "【查外部世界】查百科知识、技术文档、概念含义",
            mapOf("query" to "检索词")) { a -> searchKb(a["query"].toString()) }
        register("memory_search", "【回忆自己】检索过去的记忆与经验", mapOf("query" to "检索词")) { a ->
            val m = memory ?: return@register "[错误] 未绑定记忆"
            val hits = m.recall(a["query"].toString(), 5)
            if (hits.isEmpty()) "未检索到相关记忆"
            else hits.joinToString("\n") { "- [${it.item.kind}] ${it.item.text}" }
        }
        register("memory_remember", "把一条事实写入长期记忆", mapOf("text" to "要记住的内容")) { a ->
            val m = memory ?: return@register "[错误] 未绑定记忆"
            val it = m.remember(a["text"].toString(), MemoryLayer.SEMANTIC, "note", 0.7)
            "已记住 (${it.id})"
        }
    }

    fun register(name: String, description: String, args: Map<String, String>, fn: (Map<String, Any?>) -> String) {
        registry[name] = Tool(name, description, args, fn)
    }

    fun listTools(): List<Tool> = registry.values.toList()

    fun toolsPrompt(): String = registry.values.joinToString("\n") {
        "- ${it.name}(${it.args.keys.joinToString(", ")}): ${it.description}"
    }

    /** 参数白名单：白名单外参数整单拒绝、不执行；输出过消毒。 */
    fun runTool(name: String, kwargs: Map<String, Any?>): String {
        val tool = registry[name]
            ?: return "[错误] 未知工具 $name。可用工具: ${registry.keys.joinToString(", ")}"
        val extra = kwargs.keys - tool.args.keys
        if (extra.isNotEmpty()) {
            return "[错误] 工具 $name 不允许参数: ${extra.sorted().joinToString(", ")}" +
                "（允许: ${tool.args.keys.sorted().joinToString(", ").ifEmpty { "无" }}）"
        }
        return try {
            sanitizeToolOutput(tool.fn(kwargs))
        } catch (e: Exception) {
            "[工具异常] ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    private fun resolvePath(path: String): File {
        require(path.isNotBlank()) { "路径不能为空" }
        require(!path.contains('\u0000')) { "路径含非法字符" }
        val base = workspaceRoot.canonicalFile
        val candidate = File(base, path.trim().replace('\\', '/')).canonicalFile
        require(candidate != base) { "路径指向工作区根目录本身，不是文件" }
        require(candidate.path.startsWith(base.path + File.separator)) {
            "路径越界: $path 不在工作区内，已拒绝"
        }
        return candidate
    }

    private fun fileWrite(path: String, content: String?): String {
        val full = try { resolvePath(path) } catch (e: Exception) { return "[错误] ${e.message}" }
        val body = content ?: "# ${full.name}\n\n（由 Agent 创建，内容待补充）\n"
        if (body.length > 1_000_000) return "[错误] 内容过长（${body.length} 字符，上限 1000000）"
        if (full.isDirectory) return "[错误] ${full.name} 是目录，不能写入"
        return try {
            full.parentFile?.mkdirs()
            full.writeText(body, Charsets.UTF_8)
            "已写入 ${full.name}（${body.length} 字符）"
        } catch (e: Exception) { "[错误] 写入失败 ${full.name}: ${e.message}" }
    }

    private fun fileRead(path: String): String {
        val full = try { resolvePath(path) } catch (e: Exception) { return "[错误] ${e.message}" }
        if (!full.exists()) return "[错误] 文件不存在: ${full.name}"
        if (!full.isFile) return "[错误] ${full.name} 不是普通文件"
        val maxBytes = 256 * 1024
        val bytes = full.readBytes()
        var text = String(bytes.copyOf(minOf(bytes.size, maxBytes)), Charsets.UTF_8)
        if (bytes.size > maxBytes) text += "\n[文件过大已截断: 共 ${bytes.size} 字节，只显示前 $maxBytes 字节]"
        return text
    }

    private val kb = mapOf(
        "transformer" to "Transformer 由 Vaswani 等人在 2017 年提出，核心是自注意力机制。",
        "lora" to "LoRA 通过低秩矩阵分解微调，只训练 A/B 两个小矩阵。",
        "react" to "ReAct 让模型交替输出思考(Thought)与行动(Action)。",
        "reflexion" to "Reflexion 让 Agent 对失败轨迹做语言反思，不改动模型权重。",
        "mem0" to "mem0 是面向 Agent 的记忆层，提供跨会话的事实抽取与检索。",
        "graphiti" to "Graphiti 构建带双时序边的知识图谱。",
        "voyager" to "Voyager 用可执行技能库积累能力。"
    )

    private fun searchKb(query: String): String {
        val q = query.lowercase()
        var hits = kb.filter { (k, _) -> q.contains(k) || query.contains(k) }.values.toList()
        if (hits.isEmpty()) hits = kb.values.filter { v -> q.split(" ").take(3).any { it.isNotEmpty() && v.contains(it) } }
        return if (hits.isNotEmpty()) hits.joinToString("\n") { "- $it" } else "未检索到相关内容"
    }
}
