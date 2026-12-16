package com.nanovoice.app.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class InlineMathEvaluatorTest {

    @Test
    fun `evaluates leading-equals arithmetic accurately without floating point drift`() {
        val gst = InlineMathEvaluator.evaluateBeforeCursor("Total =2450*1.18")
        assertNotNull(gst)
        assertEquals("=2450*1.18", gst!!.rawToken)
        assertEquals("2891", gst.formattedResult)
        assertEquals("= 2891", gst.chipLabel)
        assertEquals(MathTriggerMode.LEADING_EQUALS, gst.triggerMode)

        // Exact decimal arithmetic (0.1 + 0.2 == 0.3, never 0.30000000000000004)
        assertEquals("0.3", InlineMathEvaluator.evaluateToken("=0.1+0.2")?.formattedResult)
        assertEquals("0.1", InlineMathEvaluator.evaluateToken("=100.1-100")?.formattedResult)
        assertEquals("28.5", InlineMathEvaluator.evaluateToken("=(10+5)*2-3/2")?.formattedResult)
        assertEquals("-3", InlineMathEvaluator.evaluateToken("=-5+2")?.formattedResult)
        assertEquals("0", InlineMathEvaluator.evaluateToken("=100-100")?.formattedResult)
        assertEquals("1", InlineMathEvaluator.evaluateToken("=.5+.5")?.formattedResult)
        assertEquals("14", InlineMathEvaluator.evaluateToken("=2(3+4)")?.formattedResult)
    }

    @Test
    fun `evaluates trailing-equals expressions and multiplication-division unicode variants`() {
        val split = InlineMathEvaluator.evaluateBeforeCursor("Split 1850/3=")
        assertNotNull(split)
        assertEquals("1850/3=", split!!.rawToken)
        assertEquals("616.6667", split.formattedResult)
        assertEquals("= 616.6667", split.chipLabel)
        assertEquals(MathTriggerMode.TRAILING_EQUALS, split.triggerMode)

        // Supports x, X, ×, ÷, and Unicode minus −
        assertEquals("48", InlineMathEvaluator.evaluateToken("=12x4")?.formattedResult)
        assertEquals("48", InlineMathEvaluator.evaluateToken("=12X4")?.formattedResult)
        assertEquals("48", InlineMathEvaluator.evaluateToken("=12×4")?.formattedResult)
        assertEquals("25", InlineMathEvaluator.evaluateToken("100÷4=")?.formattedResult)
        assertEquals("7", InlineMathEvaluator.evaluateToken("=10\u22123")?.formattedResult)
    }

    @Test
    fun `supports intuitive percentage calculations for GST, discounts, and fractions`() {
        // Additive GST: 2450 + 18% == 2891
        assertEquals("2891", InlineMathEvaluator.evaluateToken("=2450+18%")?.formattedResult)
        // Subtractive discount: 1000 - 20% == 800
        assertEquals("800", InlineMathEvaluator.evaluateToken("1000-20%=")?.formattedResult)
        // Multiplicative percentage: 200 * 15% == 30
        assertEquals("30", InlineMathEvaluator.evaluateToken("=200*15%")?.formattedResult)
        // Standalone & combined percentages
        assertEquals("0.5", InlineMathEvaluator.evaluateToken("=50%")?.formattedResult)
        assertEquals("0.75", InlineMathEvaluator.evaluateToken("=50%+25%")?.formattedResult)
    }

    @Test
    fun `safely rejects divide-by-zero, overflow, deep nesting, malformed syntax, and non-math tokens`() {
        val invalidCases = listOf(
            // Divide by zero
            "=10/0",
            "10/0=",
            "=10/(5-5)",
            "=100/0.0",
            // Overflow / excessive magnitude / excessive literal digits
            "=99999999999999*99999999999999",
            "=1000000000000000+1",
            "=1234567890123456789+1",
            // Deep parenthesis nesting (> 16)
            "=" + "(".repeat(20) + "1+1" + ")".repeat(20),
            // Exceeds max length (> 64 chars)
            "=" + "1+".repeat(35) + "1",
            // Incomplete / malformed syntax
            "=",
            "==",
            "=2+",
            "=2+*3",
            "=((2+3)",
            "=2+3)",
            "=1.2.3+4",
            "=abc",
            "=1=2",
            "=( )",
            "=()",
            // Trivial single number without calculation operator
            "=5",
            "5=",
            "=-5",
            "=(42)",
            // Not triggered (equals in middle of token / URL / assignment)
            "cost=2450*1.18",
            "https://example.com?a=1+2",
            "total=100"
        )

        for (expr in invalidCases) {
            assertNull("Expected null for unsafe/invalid token: '$expr'", InlineMathEvaluator.evaluateToken(expr))
        }

        // Trailing whitespace means no active token
        assertNull(InlineMathEvaluator.evaluateBeforeCursor("=2+2 "))
        assertNull(InlineMathEvaluator.evaluateBeforeCursor(""))
    }
}
