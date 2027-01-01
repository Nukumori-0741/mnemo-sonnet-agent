package com.zaka.aura.mnemo

import kotlin.math.*

/**
 * 受限表达式/语句解释器 —— 安卓上技能代码执行的实现边界（明说）：
 * 不是 Python，不能跑任意 Python。支持的技能 DSL：
 *  - 表达式：数字/字符串/布尔、+ - * / // % **、比较、and/or/not、括号、三元 a if cond else b
 *  - 变量：入参名（如 x）与赋值语句 `y = x * 2`
 *  - return 语句；无 return 时取最后一条表达式的值
 *  - assert 语句（技能 tests 用）
 *  - 内置函数：abs min max round floor ceil sqrt len str int float upper lower contains
 * 不支持：import、文件/网络、循环、函数定义、属性访问、列表推导。越界直接抛错记 failure。
 * 对应原版 sea/util.py safe_eval 的算术子集 + run_isolated 的隔离语义（无 IO 能力即隔离）。
 */
object Expr {

    class ExprError(msg: String) : RuntimeException(msg)

    /** 执行技能代码：vars 为入参，返回结果（Double/String/Boolean）。 */
    fun run(code: String, vars: Map<String, Any?> = emptyMap()): Any? {
        val env = HashMap<String, Any?>(vars)
        var last: Any? = null
        for (stmt in splitStatements(code)) {
            val s = stmt.trim()
            if (s.isEmpty()) continue
            when {
                s.startsWith("return ") -> return eval(s.removePrefix("return ").trim(), env)
                s == "return" -> return null
                s.startsWith("assert ") -> {
                    val v = eval(s.removePrefix("assert ").trim(), env)
                    if (!truthy(v)) throw ExprError("断言失败: ${s.removePrefix("assert ").trim()}")
                    last = true
                }
                else -> {
                    val assign = Regex("^([A-Za-z_]\\w*)\\s*=(?!=)\\s*(.+)$", RegexOption.DOT_MATCHES_ALL).matchEntire(s)
                    if (assign != null) {
                        last = eval(assign.groupValues[2], env)
                        env[assign.groupValues[1]] = last
                    } else last = eval(s, env)
                }
            }
        }
        return last
    }

    /** calculator 工具同款：纯算术表达式求值。 */
    fun safeEval(expression: String): Any? = eval(expression.trim(), emptyMap())

    private fun splitStatements(code: String): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var quote: Char? = null
        for (c in code) {
            when {
                quote != null -> { sb.append(c); if (c == quote) quote = null }
                c == '"' || c == '\'' -> { quote = c; sb.append(c) }
                c == '\n' || c == ';' -> { out.add(sb.toString()); sb.setLength(0) }
                else -> sb.append(c)
            }
        }
        out.add(sb.toString())
        return out
    }

    fun truthy(v: Any?): Boolean = when (v) {
        null -> false; is Boolean -> v; is Number -> v.toDouble() != 0.0
        is String -> v.isNotEmpty(); else -> true
    }

    private fun num(v: Any?): Double = when (v) {
        is Number -> v.toDouble()
        is Boolean -> if (v) 1.0 else 0.0
        is String -> v.toDoubleOrNull() ?: throw ExprError("不是数字: $v")
        else -> throw ExprError("不是数字: $v")
    }

    fun format(v: Any?): String = when (v) {
        null -> "None"
        is Double -> if (v == v.toLong().toDouble() && abs(v) < 1e15) v.toLong().toString() else v.toString()
        is Float -> format(v.toDouble())
        else -> v.toString()
    }

    // ---- 递归下降解析 ----
    private class Parser(val s: String, val env: Map<String, Any?>) {
        var pos = 0
        fun peek(): Char? = if (pos < s.length) s[pos] else null
        fun skipWs() { while (pos < s.length && s[pos].isWhitespace()) pos++ }
        fun eat(tok: String): Boolean {
            skipWs()
            if (s.startsWith(tok, pos)) {
                // 词边界：and/or/not/if/else 后不能跟字母数字下划线
                if (tok.last().isLetter()) {
                    val after = pos + tok.length
                    if (after < s.length && (s[after].isLetterOrDigit() || s[after] == '_')) return false
                }
                pos += tok.length; return true
            }
            return false
        }
        fun expect(tok: String) { if (!eat(tok)) throw ExprError("期望 '$tok'，位置 $pos: $s") }

        fun parseExpr(): Any? { // 三元
            val v = parseOr()
            if (eat("if")) {
                val cond = parseOr()
                expect("else")
                val other = parseExpr()
                return if (truthy(cond)) v else other
            }
            return v
        }
        fun parseOr(): Any? {
            var v = parseAnd()
            while (eat("or")) { val r = parseAnd(); v = truthy(v) || truthy(r) }
            return v
        }
        fun parseAnd(): Any? {
            var v = parseNot()
            while (eat("and")) { val r = parseNot(); v = truthy(v) && truthy(r) }
            return v
        }
        fun parseNot(): Any? = if (eat("not")) !truthy(parseNot()) else parseCompare()
        fun parseCompare(): Any? {
            var v = parseAdd()
            while (true) {
                v = when {
                    eat("==") -> eq(v, parseAdd())
                    eat("!=") -> !eq(v, parseAdd())
                    eat("<=") -> num(v) <= num(parseAdd())
                    eat(">=") -> num(v) >= num(parseAdd())
                    eat("<") -> num(v) < num(parseAdd())
                    eat(">") -> num(v) > num(parseAdd())
                    else -> return v
                }
            }
        }
        private fun eq(a: Any?, b: Any?): Boolean =
            if (a is Number && b is Number) a.toDouble() == b.toDouble() else a == b ||
                (a != null && b != null && format(a) == format(b) && (a is String || b is String))

        fun parseAdd(): Any? {
            var v = parseMul()
            while (true) {
                v = when {
                    eat("+") -> {
                        val r = parseMul()
                        if (v is String || r is String) format(v) + format(r) else num(v) + num(r)
                    }
                    eat("-") -> num(v) - num(parseMul())
                    else -> return v
                }
            }
        }
        fun parseMul(): Any? {
            var v = parsePow()
            while (true) {
                v = when {
                    eat("//") -> floor(num(v) / num(parsePow()))
                    eat("*") -> {
                        val r = parsePow()
                        if (v is String && r is Number) v.repeat(max(0, r.toInt()))
                        else num(v) * num(r)
                    }
                    eat("/") -> {
                        val r = num(parsePow())
                        if (r == 0.0) throw ExprError("除以零")
                        num(v) / r
                    }
                    eat("%") -> num(v) % num(parsePow())
                    else -> return v
                }
            }
        }
        fun parsePow(): Any? {
            val base = parseUnary()
            if (eat("**")) {
                val exp = num(parsePow())
                if (abs(exp) > 1000) throw ExprError("指数过大")
                val r = num(base).pow(exp)
                if (!r.isFinite()) throw ExprError("幂运算结果非有限")
                return r
            }
            return base
        }
        fun parseUnary(): Any? = when {
            eat("-") -> -num(parseUnary())
            eat("+") -> num(parseUnary())
            else -> parseAtom()
        }
        fun parseAtom(): Any? {
            skipWs()
            val c = peek() ?: throw ExprError("表达式意外结束: $s")
            return when {
                c == '(' -> { pos++; val v = parseExpr(); expect(")"); v }
                c == '"' || c == '\'' -> {
                    pos++; val start = pos
                    while (pos < s.length && s[pos] != c) pos++
                    if (pos >= s.length) throw ExprError("字符串未闭合: $s")
                    val str = s.substring(start, pos); pos++; str
                }
                c.isDigit() || (c == '.' && pos + 1 < s.length && s[pos + 1].isDigit()) -> {
                    val start = pos
                    while (pos < s.length && (s[pos].isDigit() || s[pos] == '.' || s[pos] == ',')) pos++
                    s.substring(start, pos).replace(",", "").toDoubleOrNull()
                        ?: throw ExprError("数字不合法: ${s.substring(start, pos)}")
                }
                c.isLetter() || c == '_' -> {
                    val start = pos
                    while (pos < s.length && (s[pos].isLetterOrDigit() || s[pos] == '_')) pos++
                    val name = s.substring(start, pos)
                    skipWs()
                    if (peek() == '(') { // 函数调用，只允许内置
                        pos++
                        val args = mutableListOf<Any?>()
                        skipWs()
                        if (peek() != ')') {
                            while (true) {
                                args.add(parseExpr())
                                if (!eat(",")) break
                            }
                        }
                        expect(")")
                        callBuiltin(name, args)
                    } else when (name) {
                        "True", "true" -> true
                        "False", "false" -> false
                        "None", "null" -> null
                        else -> if (env.containsKey(name)) env[name]
                            else throw ExprError("未知变量: $name")
                    }
                }
                else -> throw ExprError("无法解析字符 '$c'，位置 $pos: $s")
            }
        }
        private fun callBuiltin(name: String, args: List<Any?>): Any? = when (name) {
            "abs" -> abs(num(args.getOrNull(0)))
            "min" -> args.minOf { num(it) }
            "max" -> args.maxOf { num(it) }
            "round" -> round(num(args.getOrNull(0)))
            "floor" -> floor(num(args.getOrNull(0)))
            "ceil" -> ceil(num(args.getOrNull(0)))
            "sqrt" -> sqrt(num(args.getOrNull(0)))
            "len" -> format(args.getOrNull(0)).length.toDouble()
            "str" -> format(args.getOrNull(0))
            "int" -> num(args.getOrNull(0)).toLong().toDouble()
            "float" -> num(args.getOrNull(0))
            "upper" -> format(args.getOrNull(0)).uppercase()
            "lower" -> format(args.getOrNull(0)).lowercase()
            "contains" -> format(args.getOrNull(0)).contains(format(args.getOrNull(1)))
            else -> throw ExprError("不支持的函数: $name（受限解释器只有内置函数）")
        }
    }

    private fun eval(s: String, env: Map<String, Any?>): Any? {
        if (s.isEmpty()) throw ExprError("空表达式")
        if (s.length > 4000) throw ExprError("表达式过长")
        val p = Parser(s, env)
        val v = p.parseExpr()
        p.skipWs()
        if (p.pos < s.length) throw ExprError("表达式尾部无法解析: ${s.substring(p.pos)}")
        return v
    }
}
