package com.nanovoice.app.keyboard.clipboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OtpCodeExtractorTest {

    @Test
    fun `extracts exact HSBC stacked notification OTP and ignores amounts card digits and phone numbers`() {
        val stackedHsbcNotification = """
            OTP 925041 for INR 1412.00 at SPRINTPRO on HSBC Credit Card ending with 4167 (Ref YOHY). Valid 5 mins. Don't share. Call 18002673456 if not you.
            HSBC Credit Card xx4167 used at RAZ*SPRINTPRO for INR 1412.00 on 14/12/26. Avl limit INR 581789.54; due INR 18210.46. Call +914065118002 to report fraud.
        """.trimIndent()

        assertEquals("925041", OtpCodeExtractor.extract(stackedHsbcNotification))
    }

    @Test
    fun `extracts HSBC OTP even when stacked after a non-OTP card spend alert`() {
        val reversed = """
            HSBC Credit Card xx4167 used at RAZ*SPRINTPRO for INR 1412.00 on 14/12/26. Avl limit INR 581789.54; due INR 18210.46. Call +914065118002 to report fraud.
            OTP 925041 for INR 1412.00 at SPRINTPRO on HSBC Credit Card ending with 4167 (Ref YOHY). Valid 5 mins. Don't share. Call 18002673456 if not you.
        """.trimIndent()

        assertEquals("925041", OtpCodeExtractor.extract(reversed))
    }

    @Test
    fun `rejects non-OTP card spend alert with amounts dates card last-4 and phone number`() {
        val spendAlertOnly =
            "HSBC Credit Card xx4167 used at RAZ*SPRINTPRO for INR 1412.00 on 14/12/26. Avl limit INR 581789.54; due INR 18210.46. Call +914065118002 to report fraud."

        assertNull(OtpCodeExtractor.extract(spendAlertOnly))
    }

    @Test
    fun `extracts OTP across diverse Indian and global bank and app formats`() {
        assertEquals(
            "925041",
            OtpCodeExtractor.extract("Your OTP for transaction of INR 1412.00 on card ending 4167 is 925041. Valid 5 mins.")
        )
        assertEquals(
            "847291",
            OtpCodeExtractor.extract("G-847291 is your Google verification code.")
        )
        assertEquals(
            "482910",
            OtpCodeExtractor.extract("Use 482-910 to verify your GitHub login.")
        )
        assertEquals(
            "7319",
            OtpCodeExtractor.extract("7319 is your HDFC Bank OTP. Do not share with anyone.")
        )
        assertEquals(
            "551234",
            OtpCodeExtractor.extract("Your one-time passcode: 551234. Expires in 10 minutes.")
        )
        assertEquals(
            "609412",
            OtpCodeExtractor.extract("Enter security code \"609412\" to sign in.")
        )
    }

    @Test
    fun `picks newest OTP from stacked messaging style list and ignores Android 15 redacted text`() {
        assertNull(OtpCodeExtractor.extract("Sensitive notification content hidden"))

        val newestFirst = listOf(
            "HSBC Credit Card xx4167 used at RAZ*SPRINTPRO for INR 1412.00 on 14/12/26.",
            "OTP 925041 for INR 1412.00 at SPRINTPRO on HSBC Credit Card ending with 4167.",
            "OTP 111222 for INR 500.00 at OLDMERCHANT on HSBC Credit Card ending with 4167."
        )
        assertEquals("925041", OtpCodeExtractor.extractFromMessagesNewestFirst(newestFirst))
    }

    @Test
    fun `extracts OTP from Google Messages quick-copy action chip titles`() {
        assertEquals("925041", OtpCodeExtractor.extractFromActionTitle("Copy \"925041\""))
        assertEquals("925041", OtpCodeExtractor.extractFromActionTitle("Copy 925041"))
        assertEquals("482910", OtpCodeExtractor.extractFromActionTitle("Copy code 482-910"))
        assertEquals("925041", OtpCodeExtractor.extractFromActionTitle("925041"))
        assertNull(OtpCodeExtractor.extractFromActionTitle("Mark as read"))
        assertNull(OtpCodeExtractor.extractFromActionTitle("Reply"))
        assertNull(OtpCodeExtractor.extractFromActionTitle("Call 18002673456"))

        assertEquals(
            "925041",
            OtpCodeExtractor.extractFromActionTitles(listOf("Mark as read", "Copy \"925041\"", "Reply"))
        )
    }
}
