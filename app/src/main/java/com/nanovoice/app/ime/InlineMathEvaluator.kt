package com.nanovoice.app.ime

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

enum class MathTriggerMode {
    LEADING_EQUALS,
    TRAILING_EQUALS
}

data class MathEvaluation(
    val rawToken: String,
    val expression: String,
    val formattedResult: String,
    val chipLabel: String,
    val triggerMode: MathTriggerMode
)

/**
 * Pure-Kotlin safe recursive-descent arithmetic evaluator for inline keyboard quick-math.
 *
 * Triggers when the active token before the cursor:
 * - starts with `=` (e.g. `=2450*1.18`, `=2450+18%`, `=(12+8)*3`, `=12x4`, `=12×4`)
 * - OR ends with `=` (e.g. `1850/3=`, `1000-20%=`)
 *
 * Uses [BigDecimal] with bounded precision and strict safety guards:
 * - Zero IEEE-754 decimal drift (`0.1+0.2` -> `0.3`, `2450*1.18` -> `2891`)
 * - Safe division-by-zero rejection (returns `null`, never throws)
 * - Bounded expression length, operand digits, parenthesis depth, and result magnitude (overflow-safe)
 * - Requires at least one actual arithmetic operator (`+`, `-`, `*`, `/`, `x`, `×`, `÷`, `%`, or
 *   implicit multiplication like `2(3+4)`) so bare `=5` or `1=` never pops up unwanted chips.
 */
object InlineMathEvaluator {

    private const val MAX_TOKEN_LENGTH = 64
    private const val MAX_PAREN_DEPTH = 16
    private const val MAX_NUMBER_LITERAL_LEN = 18
    private val MATH_CTX = MathContext(16, RoundingMode.HALF_UP)
    private val HUNDRED = BigDecimal(100)
    private val MAX_MAGNITUDE = BigDecimal("1000000000000000") // 1e15

    /**
     * Inspects the trailing non-whitespace token before the cursor and evaluates it if it is a
     * valid `=expr` or `expr=` calculation. Returns `null` for non-math, incomplete, or unsafe input.
     */
    fun evaluateBeforeCursor(textBeforeCursor: CharSequence?): MathEvaluation? {
        if (textBeforeCursor.isNullOrEmpty()) return null
        var start = textBeforeCursor.length
        while (start > 0 && !textBeforeCursor[start - 1].isWhitespace()) {
            start--
        }
        if (start == textBeforeCursor.length) return null
        val rawToken = textBeforeCursor.subSequence(start, textBeforeCursor.length).toString()
        return evaluateToken(rawToken)
    }

    /**
     * Evaluates a single token starting with `=` (e.g. `=2450*1.18`) or ending with `=` (`1850/3=`).
     */
    fun evaluateToken(rawToken: String): MathEvaluation? {
        if (rawToken.length < 2 || rawToken.length > MAX_TOKEN_LENGTH) return null

        val startsEq = rawToken.startsWith('=')
        val endsEq = rawToken.endsWith('=')
        if (!startsEq && !endsEq) return null

        val mode: MathTriggerMode
        val expr: String
        when {
            startsEq && endsEq -> {
                if (rawToken.length < 3) return null
                mode = MathTriggerMode.TRAILING_EQUALS
                expr = rawToken.substring(1, rawToken.length - 1)
            }
            startsEq -> {
                mode = MathTriggerMode.LEADING_EQUALS
                expr = rawToken.substring(1)
            }
            else -> {
                mode = MathTriggerMode.TRAILING_EQUALS
                expr = rawToken.substring(0, rawToken.length - 1)
            }
        }

        if (expr.isEmpty() || expr.contains('=')) return null
        val value = evaluateExpression(expr) ?: return null
        val formatted = formatResult(value) ?: return null
        return MathEvaluation(
            rawToken = rawToken,
            expression = expr,
            formattedResult = formatted,
            chipLabel = "= $formatted",
            triggerMode = mode
        )
    }

    /**
     * Evaluates a pure arithmetic expression string (without leading/trailing `=`).
     * Returns `null` on invalid syntax, division by zero, overflow, or trivial single-number input.
     */
    fun evaluateExpression(expression: String): BigDecimal? {
        if (expression.isEmpty() || expression.length > MAX_TOKEN_LENGTH) return null
        val parser = Parser(expression)
        val result = parser.parse() ?: return null
        if (!parser.performedCalculation) return null
        if (result.abs() > MAX_MAGNITUDE) return null
        return result
    }

    internal fun formatResult(value: BigDecimal): String? {
        if (value.abs() > MAX_MAGNITUDE) return null
        if (value.compareTo(BigDecimal.ZERO) == 0) return "0"

        val stripped = value.stripTrailingZeros()
        if (stripped.scale() <= 0) {
            return stripped.setScale(0, RoundingMode.HALF_UP).toPlainString()
        }

        var rounded = value.setScale(4, RoundingMode.HALF_UP).stripTrailingZeros()
        if (rounded.compareTo(BigDecimal.ZERO) == 0) {
            rounded = value.setScale(6, RoundingMode.HALF_UP).stripTrailingZeros()
            if (rounded.compareTo(BigDecimal.ZERO) == 0) {
                return "0"
            }
        }
        return if (rounded.scale() <= 0) {
            rounded.setScale(0, RoundingMode.HALF_UP).toPlainString()
        } else {
            rounded.toPlainString()
        }
    }

    private data class TermValue(
        val value: BigDecimal,
        val isBarePercent: Boolean
    )

    private class Parser(private val s: String) {
        private var pos = 0
        private var depth = 0
        var performedCalculation: Boolean = false
            private set

        fun parse(): BigDecimal? {
            val expr = parseAddSub() ?: return null
            if (pos != s.length) return null
            return expr.value
        }

        private fun parseAddSub(): TermValue? {
            var left = parseMulDiv() ?: return null
            while (pos < s.length) {
                val op = s[pos]
                if (op != '+' && op != '-' && op != '\u2212') break
                pos++
                val right = parseMulDiv() ?: return null
                performedCalculation = true

                // Calculator-style percentage addition/subtraction: 2450 + 18% -> 2450 + (2450 * 0.18)
                val delta = if (!left.isBarePercent && right.isBarePercent) {
                    safeMul(left.value, right.value) ?: return null
                } else {
                    right.value
                }

                val next = if (op == '+') {
                    left.value.add(delta, MATH_CTX)
                } else {
                    left.value.subtract(delta, MATH_CTX)
                }
                if (!withinBounds(next)) return null
                left = TermValue(next, isBarePercent = false)
            }
            return left
        }

        private fun parseMulDiv(): TermValue? {
            var left = parseUnary() ?: return null
            while (pos < s.length) {
                val ch = s[pos]
                when {
                    ch == '*' || ch == '\u00D7' || ch == 'x' || ch == 'X' -> {
                        pos++
                        val right = parseUnary() ?: return null
                        performedCalculation = true
                        val prod = safeMul(left.value, right.value) ?: return null
                        left = TermValue(prod, isBarePercent = false)
                    }
                    ch == '/' || ch == '\u00F7' -> {
                        pos++
                        val right = parseUnary() ?: return null
                        if (right.value.compareTo(BigDecimal.ZERO) == 0) return null
                        performedCalculation = true
                        val quot = try {
                            left.value.divide(right.value, MATH_CTX)
                        } catch (_: ArithmeticException) {
                            return null
                        }
                        if (!withinBounds(quot)) return null
                        left = TermValue(quot, isBarePercent = false)
                    }
                    // Implicit multiplication before '(' (e.g. 2(3+4) or (2+3)(4+5))
                    ch == '(' -> {
                        val right = parseUnary() ?: return null
                        performedCalculation = true
                        val prod = safeMul(left.value, right.value) ?: return null
                        left = TermValue(prod, isBarePercent = false)
                    }
                    else -> break
                }
            }
            return left
        }

        private fun parseUnary(): TermValue? {
            if (pos >= s.length) return null
            return when (s[pos]) {
                '+' -> {
                    pos++
                    parseUnary()
                }
                '-', '\u2212' -> {
                    pos++
                    val inner = parseUnary() ?: return null
                    TermValue(inner.value.negate(), isBarePercent = inner.isBarePercent)
                }
                else -> parsePostfix()
            }
        }

        private fun parsePostfix(): TermValue? {
            var base = parsePrimary() ?: return null
            var pctApplied = false
            while (pos < s.length && s[pos] == '%') {
                pos++
                performedCalculation = true
                val scaled = try {
                    base.divide(HUNDRED, MATH_CTX)
                } catch (_: ArithmeticException) {
                    return null
                }
                if (!withinBounds(scaled)) return null
                base = scaled
                pctApplied = true
            }
            return TermValue(base, isBarePercent = pctApplied)
        }

        private fun parsePrimary(): BigDecimal? {
            if (pos >= s.length) return null
            if (s[pos] == '(') {
                if (depth >= MAX_PAREN_DEPTH) return null
                pos++
                depth++
                val inner = parseAddSub() ?: return null
                depth--
                if (pos >= s.length || s[pos] != ')') return null
                pos++
                return inner.value
            }
            return parseNumber()
        }

        private fun parseNumber(): BigDecimal? {
            val start = pos
            var sawDigit = false
            var sawDot = false
            while (pos < s.length) {
                val ch = s[pos]
                if (ch.isDigit()) {
                    sawDigit = true
                    pos++
                } else if (ch == '.' && !sawDot) {
                    sawDot = true
                    pos++
                } else {
                    break
                }
            }
            if (!sawDigit) return null
            val len = pos - start
            if (len > MAX_NUMBER_LITERAL_LEN) return null
            // Reject stray second decimal point directly attached (e.g. 1.2.3)
            if (pos < s.length && s[pos] == '.') return null
            val token = s.substring(start, pos)
            val bd = try {
                BigDecimal(token)
            } catch (_: NumberFormatException) {
                return null
            }
            return if (withinBounds(bd)) bd else null
        }

        private fun safeMul(a: BigDecimal, b: BigDecimal): BigDecimal? {
            val prod = a.multiply(b, MATH_CTX)
            return if (withinBounds(prod)) prod else null
        }

        private fun withinBounds(v: BigDecimal): Boolean = v.abs() <= MAX_MAGNITUDE
    }
}
