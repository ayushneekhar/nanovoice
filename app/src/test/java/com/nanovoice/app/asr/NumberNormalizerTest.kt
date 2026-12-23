package com.nanovoice.app.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class NumberNormalizerTest {

    private fun n(text: String) = NumberNormalizer.normalize(text)

    @Test
    fun `digit by digit sequences become digits`() {
        assertEquals("2082", n("two zero eight two"))
        assertEquals("9351", n("nine three five one"))
        assertEquals("My PIN is 4417", n("My PIN is four four one seven"))
        assertEquals("12", n("one two"))
    }

    @Test
    fun `oh is zero only inside a digit sequence`() {
        assertEquals("2082", n("two oh eight two"))
        assertEquals("504", n("five oh four"))
        assertEquals("9001", n("nine oh oh one"))
        assertEquals("Oh, that is great", n("Oh, that is great"))
        assertEquals("oh no", n("oh no"))
        assertEquals("Oh my god", n("Oh my god"))
    }

    @Test
    fun `double and triple repeat the next digit`() {
        assertEquals("9981", n("double nine eight one"))
        assertEquals("000", n("triple zero"))
        assertEquals("2333", n("two triple three"))
        assertEquals("007", n("double oh seven"))
        assertEquals("Let me double check", n("Let me double check"))
        assertEquals("a triple shot", n("a triple shot"))
    }

    @Test
    fun `punctuation and casing are preserved around digit sequences`() {
        assertEquals("2082.", n("Two zero eight two."))
        assertEquals("Call 9351, please!", n("Call nine three five one, please!"))
        assertEquals("(2082)", n("(two zero eight two)"))
        assertEquals("Codes 12, 34.", n("Codes one two, three four."))
    }

    @Test
    fun `required card examples`() {
        assertEquals(
            "the one ending with 2082",
            n("the one ending with two zero eight two")
        )
        assertEquals(
            "Does this mean the 9351 card is still active?",
            n("Does this mean the nine three five one card is still active?")
        )
    }

    @Test
    fun `compound cardinals`() {
        assertEquals("25", n("twenty five"))
        assertEquals("25", n("twenty-five"))
        assertEquals("100", n("one hundred"))
        assertEquals("250", n("two hundred and fifty"))
        assertEquals("3500", n("three thousand five hundred"))
        assertEquals("2025", n("two thousand twenty five"))
        assertEquals("1999", n("nineteen hundred ninety nine"))
        assertEquals("200000", n("two hundred thousand"))
        assertEquals("1200000", n("one million two hundred thousand"))
        assertEquals("We need 42 chairs", n("We need forty two chairs"))
        assertEquals("a 42-year-old man", n("a forty-two-year-old man"))
    }

    @Test
    fun `and outside a cardinal stays prose`() {
        assertEquals("100 and counting", n("one hundred and counting"))
        assertEquals("one and only", n("one and only"))
    }

    @Test
    fun `multi digit standalone words convert`() {
        assertEquals("11", n("eleven"))
        assertEquals("Top 12 list", n("Top twelve list"))
        assertEquals("15", n("fifteen"))
        assertEquals("I am 20", n("I am twenty"))
        assertEquals("30", n("thirty"))
        assertEquals("50", n("fifty"))
    }

    @Test
    fun `bare hundred stays prose unless it is a percent or price`() {
        assertEquals("hundreds of people", n("hundreds of people"))
        assertEquals("a hundred people", n("a hundred people"))
        assertEquals("I am 100% sure", n("I am hundred percent sure"))
        assertEquals("a thousand thanks", n("a thousand thanks"))
    }

    @Test
    fun `indian scale words keep the scale word readable`() {
        assertEquals("5 lakh", n("five lakh"))
        assertEquals("2 crore", n("two crore"))
        assertEquals("25 lakh rupees", n("twenty five lakh rupees"))
        assertEquals("1 lakh", n("one lakh"))
    }

    @Test
    fun `decimals`() {
        assertEquals("1.5", n("one point five"))
        assertEquals("3.14", n("three point one four"))
        assertEquals("0.5", n("zero point five"))
        assertEquals("version 2.0", n("version two point zero"))
        assertEquals("3.0", n("three point oh"))
        assertEquals("the one point I want to make", n("the one point I want to make"))
    }

    @Test
    fun `percentages`() {
        assertEquals("50%", n("fifty percent"))
        assertEquals("10.5%", n("ten point five percent"))
        assertEquals("5% off", n("five per cent off"))
        assertEquals("1%", n("one percent"))
    }

    @Test
    fun `rupees become the rupee sign`() {
        assertEquals("₹500", n("five hundred rupees"))
        assertEquals("₹500", n("rupees five hundred"))
        assertEquals("Pay ₹250 now.", n("Pay rupees two hundred and fifty now."))
        assertEquals("₹5", n("five rupees"))
        assertEquals("₹99.5", n("ninety nine point five rupees"))
        assertEquals("Indian rupees are", n("Indian rupees are"))
    }

    @Test
    fun `idiomatic one stays prose`() {
        assertEquals("one more thing", n("one more thing"))
        assertEquals("One more thing.", n("One more thing."))
        assertEquals("someone said hi", n("someone said hi"))
        assertEquals("anyone there", n("anyone there"))
        assertEquals("everyone is here", n("everyone is here"))
        assertEquals("no one came", n("no one came"))
        assertEquals("one of the best", n("one of the best"))
        assertEquals("One day I will go", n("One day I will go"))
        assertEquals("wait one minute", n("wait one minute"))
        assertEquals("one-on-one meeting", n("one-on-one meeting"))
        assertEquals("one's own", n("one's own"))
    }

    @Test
    fun `single small digits convert with units or number context`() {
        assertEquals("5 minutes", n("five minutes"))
        assertEquals("3 items", n("three items"))
        assertEquals("2 days", n("two days"))
        assertEquals("4 pm", n("four pm"))
        assertEquals("1 pm", n("one pm"))
        assertEquals("a 2-day trip", n("a two-day trip"))
        assertEquals("I have 2 kids", n("I have two kids"))
        assertEquals("page 3", n("page three"))
        assertEquals("step 1", n("step one"))
        assertEquals("5 o'clock", n("five o'clock"))
    }

    @Test
    fun `single small digits without context stay prose`() {
        assertEquals("I have five", n("I have five"))
        assertEquals("the two of us", n("the two of us"))
        assertEquals("two is company", n("two is company"))
        assertEquals("two to three", n("two to three"))
        assertEquals("three's a crowd", n("three's a crowd"))
        assertEquals("zero", n("zero"))
    }

    @Test
    fun `non-number prose words are untouched`() {
        assertEquals("a couple of times", n("a couple of times"))
        assertEquals("I went there once", n("I went there once"))
        assertEquals("first come first served", n("first come first served"))
        assertEquals("often, tonight, phone, gone", n("often, tonight, phone, gone"))
        assertEquals("", n(""))
    }

    @Test
    fun `text with no number words returns the same instance`() {
        val input = "Connect Tailscale and open Jellyfin."
        assertSame(input, n(input))
    }

    @Test
    fun `clock times with am or pm`() {
        assertEquals("Meet at 5:30 pm", n("Meet at five thirty pm"))
        assertEquals("10:05 am", n("ten oh five am"))
        assertEquals("11:45 pm", n("eleven forty five pm"))
        assertEquals("7:15 am.", n("seven fifteen am."))
    }

    @Test
    fun `adjacent number words do not leave half converted output`() {
        assertEquals("5 30", n("five thirty"))
    }

    @Test
    fun `mixed sentence`() {
        assertEquals(
            "Transfer ₹500 to the account ending 2082 in 5 minutes, it is 50% done.",
            n("Transfer five hundred rupees to the account ending two zero eight two in five minutes, it is fifty percent done.")
        )
    }

    @Test
    fun `normalization is idempotent`() {
        val once = n("The nine three five one card costs rupees five hundred, twenty five percent off.")
        assertEquals("The 9351 card costs ₹500, 25% off.", once)
        assertEquals(once, n(once))
    }
}
