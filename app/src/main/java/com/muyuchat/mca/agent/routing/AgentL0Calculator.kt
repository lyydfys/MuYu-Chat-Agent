package com.muyuchat.mca.agent.routing

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * Deterministic L0 arithmetic evaluator (no `ScriptEngine`, no `eval`, zero LLM calls).
 *
 * Accepts strictly pure, single-clause arithmetic expressions such as `123 * 45`,
 * `(12 + 34) / 2`, `计算 18 × 6`, or `what is 100 - 37.5?`. Compound sentences,
 * variables, units, dates, or anything outside safe bounds return `null` so the
 * request proceeds through normal L1/L2/L3 routing.
 */
internal object AgentL0Calculator {

    private const val MAX_INPUT_CHARS = 120
    private const val MAX_EXPR_CHARS = 96
    private const val MAX_DEPTH = 16
    private const val MAX_DIGITS_PER_NUMBER = 24
    private const val MAX_OPS = 32
    private val MATH_CONTEXT = MathContext(18, RoundingMode.HALF_UP)
    private val MAX_ABS_VALUE = BigDecimal("1E18")

    private val ZH_PREFIXES = listOf(
        "请帮我计算", "帮我计算", "请帮我算一下", "帮我算一下", "帮我算下", "帮我算",
        "请计算一下", "计算一下", "计算下", "请计算", "计算",
        "请算一下", "算一下", "算下", "算一算", "请问"
    )

    private val EN_PREFIXES = listOf(
        "please calculate ", "calculate ", "compute ", "evaluate ",
        "what is ", "what's ", "whats "
    )

    private val ZH_SUFFIXES = listOf(
        "等于多少", "等于几", "是多少", "结果是多少", "的值", "等于"
    )

    /** Evaluates [rawGoal] when it is an unambiguous pure arithmetic expression, else null. */
    fun evaluate(rawGoal: String): String? {
        val trimmed = rawGoal.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_INPUT_CHARS) return null
        val expr = extractExpression(trimmed) ?: return null
        if (expr.isEmpty() || expr.length > MAX_EXPR_CHARS) return null
        // Require at least one binary arithmetic operator so bare numbers ("42") never hijack.
        if (!expr.any { it == '+' || it == '-' || it == '*' || it == '/' || it == '%' }) return null
        if (!expr.any { it in '0'..'9' }) return null

        val parser = Parser(expr)
        val value = parser.parseExpression(depth = 0) ?: return null
        if (!parser.isAtEnd() || parser.opCount == 0) return null
        if (value.abs() > MAX_ABS_VALUE) return null
        return formatDecimal(value)
    }

    /** True when [rawGoal] is a pure arithmetic expression accepted by [evaluate]. */
    fun matches(rawGoal: String): Boolean = evaluate(rawGoal) != null

    private fun extractExpression(raw: String): String? {
        var s = raw
            .replace('×', '*')
            .replace('÷', '/')
            .replace('−', '-')
            .replace('－', '-')
            .replace('＋', '+')
            .replace('（', '(')
            .replace('）', ')')
            .replace('＝', '=')
            .replace('＊', '*')
            .replace('／', '/')
            .trim()
        // Strip trailing question/period/equals punctuation only at the end.
        s = s.trimEnd { it == '?' || it == '？' || it == '=' || it == '.' || it == '。' || it.isWhitespace() }
        val lower = s.lowercase()
        for (prefix in EN_PREFIXES) {
            if (lower.startsWith(prefix)) {
                s = s.substring(prefix.length).trim()
                break
            }
        }
        for (prefix in ZH_PREFIXES) {
            if (s.startsWith(prefix)) {
                s = s.removePrefix(prefix).trim()
                break
            }
        }
        s = s.trimEnd { it == '?' || it == '？' || it == '=' || it.isWhitespace() }
        for (suffix in ZH_SUFFIXES) {
            if (s.endsWith(suffix)) {
                s = s.removeSuffix(suffix).trim()
                break
            }
        }
        s = s.trimEnd { it == '?' || it == '？' || it == '=' || it.isWhitespace() }
        // Every remaining character must belong strictly to the arithmetic alphabet.
        if (s.isEmpty()) return null
        if (!s.all { it in '0'..'9' || it in "+-*/%(). " }) return null
        return s.filterNot { it == ' ' }
    }

    private fun formatDecimal(value: BigDecimal): String {
        val normalized = value.stripTrailingZeros()
        val plain = if (normalized.compareTo(BigDecimal.ZERO) == 0) {
            "0"
        } else if (normalized.scale() <= 0) {
            normalized.toBigIntegerExact().toString()
        } else {
            normalized.toPlainString()
        }
        return plain
    }

    private class Parser(private val src: String) {
        private var pos = 0
        var opCount = 0

        fun isAtEnd(): Boolean = pos >= src.length

        fun parseExpression(depth: Int): BigDecimal? {
            if (depth > MAX_DEPTH) return null
            var left = parseTerm(depth) ?: return null
            while (pos < src.length) {
                val op = src[pos]
                if (op != '+' && op != '-') break
                pos += 1
                if (++opCount > MAX_OPS) return null
                val right = parseTerm(depth) ?: return null
                left = if (op == '+') left.add(right, MATH_CONTEXT) else left.subtract(right, MATH_CONTEXT)
                if (left.abs() > MAX_ABS_VALUE) return null
            }
            return left
        }

        private fun parseTerm(depth: Int): BigDecimal? {
            if (depth > MAX_DEPTH) return null
            var left = parseUnary(depth) ?: return null
            while (pos < src.length) {
                val op = src[pos]
                if (op != '*' && op != '/' && op != '%') break
                pos += 1
                if (++opCount > MAX_OPS) return null
                val right = parseUnary(depth) ?: return null
                left = when (op) {
                    '*' -> left.multiply(right, MATH_CONTEXT)
                    '/' -> {
                        if (right.compareTo(BigDecimal.ZERO) == 0) return null
                        left.divide(right, MATH_CONTEXT)
                    }
                    '%' -> {
                        if (right.compareTo(BigDecimal.ZERO) == 0) return null
                        left.remainder(right, MATH_CONTEXT)
                    }
                    else -> return null
                }
                if (left.abs() > MAX_ABS_VALUE) return null
            }
            return left
        }

        private fun parseUnary(depth: Int): BigDecimal? {
            if (depth > MAX_DEPTH || pos >= src.length) return null
            return when (src[pos]) {
                '+' -> {
                    pos += 1
                    parseUnary(depth + 1)
                }
                '-' -> {
                    pos += 1
                    parseUnary(depth + 1)?.negate(MATH_CONTEXT)
                }
                else -> parsePrimary(depth)
            }
        }

        private fun parsePrimary(depth: Int): BigDecimal? {
            if (depth > MAX_DEPTH || pos >= src.length) return null
            if (src[pos] == '(') {
                pos += 1
                val inner = parseExpression(depth + 1) ?: return null
                if (pos >= src.length || src[pos] != ')') return null
                pos += 1
                return inner
            }
            val start = pos
            var sawDot = false
            var digits = 0
            while (pos < src.length) {
                val ch = src[pos]
                when {
                    ch in '0'..'9' -> {
                        digits += 1
                        if (digits > MAX_DIGITS_PER_NUMBER) return null
                        pos += 1
                    }
                    ch == '.' && !sawDot -> {
                        sawDot = true
                        pos += 1
                    }
                    else -> break
                }
            }
            if (digits == 0 || pos == start) return null
            val token = src.substring(start, pos)
            if (token.startsWith('.') || token.endsWith('.')) return null
            return runCatching { BigDecimal(token) }.getOrNull()
        }
    }
}
