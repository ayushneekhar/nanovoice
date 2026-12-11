package com.nanovoice.app.keyboard.dict

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.nanovoice.app.ime.FieldInputPolicy
import com.nanovoice.app.ime.WordComposer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream

class PersonalLearningTest {

    private fun assetFile(name: String): File {
        val candidates = listOf(
            File("src/main/assets/$name"),
            File("app/src/main/assets/$name")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate asset '$name' from ${File(".").absolutePath}")
    }

    private fun createLoadedEngine(): DictionaryEngine {
        val engine = DictionaryEngine()
        FileInputStream(assetFile("en_dict.txt")).use { en ->
            FileInputStream(assetFile("hinglish_dict.txt")).use { hi ->
                engine.loadFromAutoStreams(en, hi, enableHinglish = true)
            }
        }
        return engine
    }

    @Test
    fun `learns custom word immediately after single commit and ranks it in prediction slots`() {
        val engine = createLoadedEngine()
        val now = 1_750_000_000_000L

        // Single commit of an out-of-vocabulary proper noun / custom word
        engine.learnWord("koramangala", nowMs = now)

        // Immediately suggested on short prefix against the full English + Hinglish dictionary!
        val sugg = engine.suggestForComposing("kora", autocorrectEnabled = true, nowMs = now + 100L)
        assertEquals("Learned custom word must rank in center on prefix 'kora'", "koramangala", sugg.center)
        assertEquals("kora", sugg.left)

        // Verbatim spelling is strictly protected from autocorrect
        val exact = engine.suggestForComposing("koramangala", autocorrectEnabled = true, nowMs = now + 200L)
        assertEquals("koramangala", exact.center)
        assertFalse(exact.autoApplyCenter)

        // Protecting a user-corrected word also makes it immediately appear on prefix
        engine.protectWordFromAutocorrect("zephyria", nowMs = now + 300L)
        val zephSugg = engine.suggestForComposing("zeph", autocorrectEnabled = true, nowMs = now + 400L)
        assertTrue(
            "Expected protected custom word 'zephyria' in top prediction slots for 'zeph', got $zephSugg",
            "zephyria" in listOf(zephSugg.left, zephSugg.center, zephSugg.right)
        )
    }

    @Test
    fun `learns emails and surfaces full email on dotted and partial prefixes without auto-overwriting`() {
        val engine = createLoadedEngine()
        val now = 1_750_000_000_000L
        val email = "alex.morgan@example.com"

        assertTrue(DictionaryEngine.isLearnableToken(email))
        assertTrue(DictionaryEngine.isEmailToken(email))
        assertFalse("Accidental missing-space sentence must NOT be treated as email", DictionaryEngine.isEmailToken("hello.world"))

        engine.learnWord(email, nowMs = now)
        assertTrue(engine.isPersonalWord(email))
        assertTrue(engine.hasStructuredPersonalPrefix("alex."))
        assertTrue(engine.hasStructuredPersonalPrefix("alex.m"))
        assertFalse(engine.hasStructuredPersonalPrefix("hello."))

        // Typing "alex." or "alex.m" or "a." (for an "a.surname@..." email) surfaces the full learned email!
        val dotted = engine.suggestForComposing("alex.", autocorrectEnabled = true, nowMs = now + 100L)
        assertEquals(email, dotted.center)
        assertEquals("alex.", dotted.left)
        assertFalse("Email completion must be 1-tap, never auto-overwritten on Space", dotted.autoApplyCenter)

        val dottedInitial = engine.suggestForComposing("alex.m", autocorrectEnabled = true, nowMs = now + 200L)
        assertEquals(email, dottedInitial.center)
        assertFalse(dottedInitial.autoApplyCenter)

        // Also test single-letter initial + dot pattern ("j." / "j.d" -> "j.doe@domain.org")
        val initialEmail = "j.doe@domain.org"
        engine.learnWord(initialEmail, nowMs = now + 300L)
        val afterJDot = engine.suggestForComposing("j.", autocorrectEnabled = true, nowMs = now + 400L)
        assertEquals("Expected 'j.' to suggest learned email, not English 'a'/'at'", initialEmail, afterJDot.center)
        assertFalse(afterJDot.autoApplyCenter)

        val afterJD = engine.suggestForComposing("j.d", autocorrectEnabled = true, nowMs = now + 500L)
        assertEquals(initialEmail, afterJD.center)
        assertFalse(afterJD.autoApplyCenter)

        // In an email field, even a single starting letter surfaces the learned email
        val inEmailField = engine.suggestForComposing(
            rawInput = "j",
            autocorrectEnabled = false,
            nowMs = now + 600L,
            preferStructuredTokens = true
        )
        assertEquals(initialEmail, inEmailField.center)
        assertFalse(inEmailField.autoApplyCenter)

        // Structured tokens must not pollute alphabetic swipe templates
        val swipeWords = engine.topWordsForSwipe(limit = 5_000).map { it.word }
        assertFalse(swipeWords.contains(email))
        assertFalse(swipeWords.contains(initialEmail))
    }

    @Test
    fun `learns phone numbers and surfaces them on digit prefixes`() {
        val engine = createLoadedEngine()
        val now = 1_750_000_000_000L
        val phone = "9876543210"
        val intlPhone = "+919876543210"

        assertTrue(DictionaryEngine.isPhoneOrNumericToken(phone))
        assertTrue(DictionaryEngine.isPhoneOrNumericToken(intlPhone))
        assertTrue(DictionaryEngine.isPhoneOrNumericToken("560034")) // 6-digit pincode
        assertFalse("Short 5-digit number must not be learned as standalone phone token", DictionaryEngine.isPhoneOrNumericToken("12345"))

        engine.learnWord(phone, nowMs = now)
        engine.learnWord(intlPhone, nowMs = now + 100L)

        val onDigits = engine.suggestForComposing("9876", autocorrectEnabled = true, nowMs = now + 200L)
        assertEquals(phone, onDigits.center)
        assertEquals("9876", onDigits.left)
        assertFalse("Phone completion must not auto-replace on Space", onDigits.autoApplyCenter)

        val onIntl = engine.suggestForComposing("+9198", autocorrectEnabled = true, nowMs = now + 300L)
        assertEquals(intlPhone, onIntl.center)
        assertFalse(onIntl.autoApplyCenter)
    }

    @Test
    fun `learns multi-word address phrases with bigrams, trigrams, commas, and contextual prefix boost`() {
        val engine = createLoadedEngine()
        val now = 1_750_000_000_000L

        // Simulate typing an address with commas and house/sector numbers:
        // "42 MG Road, Koramangala, Bengaluru"
        val steps = listOf(
            "" to "42",
            "42 " to "MG",
            "42 MG " to "Road",
            "42 MG Road, " to "Koramangala",
            "42 MG Road, Koramangala, " to "Bengaluru"
        )
        for ((beforeText, word) in steps) {
            val (prev, prevPrev) = WordComposer.extractPreviousTokensBeforeCurrent(beforeText, skipChars = 0)
            engine.learnWord(word, previousWord = prev, nowMs = now, prevPrevWord = prevPrev)
        }

        // Next-word predictions chain cleanly through the entire address, including across commas!
        assertEquals("mg", engine.suggestNextWords("42", nowMs = now + 100L).center)
        assertEquals("road", engine.suggestNextWords("mg", nowMs = now + 100L, prevPrevWord = "42").center)

        val (prevAfterComma, prevPrevAfterComma) = WordComposer.extractPreviousTokensBeforeCurrent("42 MG Road, ")
        assertEquals("Road", prevAfterComma)
        assertEquals("MG", prevPrevAfterComma)
        assertEquals(
            "koramangala",
            engine.suggestNextWords(prevAfterComma, nowMs = now + 100L, prevPrevWord = prevPrevAfterComma).center
        )
        assertEquals(
            "bengaluru",
            engine.suggestNextWords("koramangala", nowMs = now + 100L, prevPrevWord = "road").center
        )

        // Sentence boundary MUST still reset context
        assertEquals(null to null, WordComposer.extractPreviousTokensBeforeCurrent("42 MG Road. "))

        // Contextual prefix boost: typing "Sector 62 n" ranks learned "noida" ahead of common English "not"/"no"
        engine.learnWord("sector", previousWord = null, nowMs = now + 200L)
        engine.learnWord("62", previousWord = "sector", nowMs = now + 210L)
        engine.learnWord("noida", previousWord = "62", nowMs = now + 220L, prevPrevWord = "sector")

        val after62 = engine.suggestNextWords("62", nowMs = now + 300L, prevPrevWord = "sector")
        assertEquals("noida", after62.center)
        val prefixN = engine.prefixCompletions(
            prefix = "n",
            limit = 3,
            nowMs = now + 300L,
            previousWord = "62",
            prevPrevWord = "sector"
        )
        assertEquals("noida", prefixN.first())
    }

    @Test
    fun `persists personal words, emails, phone numbers, bigrams, and merges cleanly across reloads`() {
        val engine1 = createLoadedEngine()
        val now = 1_750_000_000_000L

        engine1.learnWord("j.doe@domain.org", nowMs = now)
        engine1.learnWord("9876543210", nowMs = now + 10L)
        engine1.protectWordFromAutocorrect("zephyria", nowMs = now + 20L)
        engine1.learnWord("road", previousWord = "mg", nowMs = now + 30L)
        engine1.learnWord("koramangala", previousWord = "road", nowMs = now + 40L, prevPrevWord = "mg")

        // Simulate persistence reload into a fresh engine instance after IME restart
        val snapshot = engine1.exportPersonalData()
        val engine2 = createLoadedEngine()
        // Also simulate a word learned in memory before DB load finishes -> must be merged, not wiped!
        engine2.learnWord("earlybird", nowMs = now + 100L)
        engine2.loadPersonalData(snapshot.words, snapshot.bigrams, snapshot.blocked)

        assertTrue("Pre-load in-memory word must be preserved on merge", engine2.isPersonalWord("earlybird"))
        assertEquals("j.doe@domain.org", engine2.suggestForComposing("j.", nowMs = now + 200L).center)
        assertEquals("9876543210", engine2.suggestForComposing("9876", nowMs = now + 200L).center)
        assertEquals("koramangala", engine2.suggestNextWords("road", nowMs = now + 200L, prevPrevWord = "mg").center)
        assertFalse(engine2.suggestForComposing("zephyria", autocorrectEnabled = true, nowMs = now + 200L).autoApplyCenter)
    }

    @Test
    fun `WordComposer structured token continuation handles emails and phones without breaking sentence periods`() {
        val learnedEmails = setOf("j.doe@domain.org")
        val hasLearnedPrefix: (String) -> Boolean = { prefix ->
            learnedEmails.any { it.startsWith(prefix.lowercase()) && it.length > prefix.length }
        }

        // Regular prose field: period after "hello" splits sentence normally (not a learned email prefix)
        assertFalse(
            WordComposer.shouldContinueStructuredToken(
                currentBuffer = "hello",
                ch = '.',
                isEmailField = false,
                isPhoneOrNumberField = false,
                hasLearnedStructuredPrefix = hasLearnedPrefix
            )
        )

        // Regular prose field: period after "j" DOES continue because "j." matches learned email prefix!
        assertTrue(
            WordComposer.shouldContinueStructuredToken(
                currentBuffer = "j",
                ch = '.',
                isEmailField = false,
                isPhoneOrNumberField = false,
                hasLearnedStructuredPrefix = hasLearnedPrefix
            )
        )

        // Typing '@' after local-part continues email token in any field, and '.' after '@' stays in domain
        assertTrue(
            WordComposer.shouldContinueStructuredToken("j.doe", '@', false, false, hasLearnedPrefix)
        )
        assertTrue(
            WordComposer.shouldContinueStructuredToken("j.doe@domain", '.', false, false, hasLearnedPrefix)
        )

        // Email field always keeps email chars in token
        assertTrue(
            WordComposer.shouldContinueStructuredToken("newuser", '.', isEmailField = true, isPhoneOrNumberField = false, hasLearnedPrefix)
        )

        // Phone digits continue cleanly in both phone fields and regular fields
        assertTrue(
            WordComposer.shouldContinueStructuredToken("", '9', isEmailField = false, isPhoneOrNumberField = true, hasLearnedPrefix)
        )
        assertTrue(
            WordComposer.shouldContinueStructuredToken("", '+', isEmailField = false, isPhoneOrNumberField = false, hasLearnedPrefix)
        )
        assertTrue(
            WordComposer.shouldContinueStructuredToken("+91", '9', isEmailField = false, isPhoneOrNumberField = false, hasLearnedPrefix)
        )

        // Structured token extraction before cursor
        assertEquals("j.doe@domain.org", WordComposer.extractStructuredTokenBeforeCursor("Email: j.doe@domain.org"))
        assertEquals("9876543210", WordComposer.extractStructuredTokenBeforeCursor("Call 9876543210"))
    }

    @Test
    fun `FieldInputPolicy enables learning and predictions on email and phone fields while strictly blocking passwords`() {
        // Email fields (including ones with NO_SUGGESTIONS flag!)
        val emailPolicy = FieldInputPolicy.fromInputType(
            InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        )
        assertFalse(emailPolicy.isPasswordField)
        assertTrue(emailPolicy.isEmailField)
        assertTrue(emailPolicy.allowLearning)
        assertTrue(emailPolicy.allowPredictions)
        assertTrue(emailPolicy.allowComposing)
        assertFalse(emailPolicy.allowAutoApplyAutocorrect)
        assertFalse(emailPolicy.appendTrailingSpaceOnSuggestionTap)

        val webEmailPolicy = FieldInputPolicy.fromInputType(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
        )
        assertTrue(webEmailPolicy.isEmailField)
        assertTrue(webEmailPolicy.allowLearning)
        assertTrue(webEmailPolicy.allowPredictions)

        // Phone & numeric fields
        val phonePolicy = FieldInputPolicy.fromInputType(InputType.TYPE_CLASS_PHONE)
        assertFalse(phonePolicy.isPasswordField)
        assertTrue(phonePolicy.isPhoneOrNumberField)
        assertTrue(phonePolicy.allowLearning)
        assertTrue(phonePolicy.allowPredictions)
        assertTrue(phonePolicy.allowComposing)
        assertFalse(phonePolicy.useIcComposingSpan)
        assertFalse(phonePolicy.allowAutoApplyAutocorrect)
        assertFalse(phonePolicy.appendTrailingSpaceOnSuggestionTap)

        val numberPolicy = FieldInputPolicy.fromInputType(InputType.TYPE_CLASS_NUMBER)
        assertFalse(numberPolicy.isPasswordField)
        assertTrue(numberPolicy.isPhoneOrNumberField)
        assertTrue(numberPolicy.allowLearning)
        assertTrue(numberPolicy.allowPredictions)

        // STRICT PASSWORD EXCLUSION across all 4 Android password input types
        val passwordInputTypes = listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        )
        for (pwType in passwordInputTypes) {
            val policy = FieldInputPolicy.fromInputType(pwType)
            assertTrue("Expected isPasswordField=true for $pwType", policy.isPasswordField)
            assertFalse("Password field must NEVER learn ($pwType)", policy.allowLearning)
            assertFalse("Password field must NEVER show predictions ($pwType)", policy.allowPredictions)
            assertFalse("Password field must NEVER compose ($pwType)", policy.allowComposing)
            assertFalse("Password field must NEVER autocorrect ($pwType)", policy.allowAutoApplyAutocorrect)
        }

        // Incognito flag strictly disables learning
        val incognitoPolicy = FieldInputPolicy.fromInputType(
            inputType = InputType.TYPE_CLASS_TEXT,
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        )
        assertFalse(incognitoPolicy.isPasswordField)
        assertTrue(incognitoPolicy.isIncognitoField)
        assertFalse("Incognito field must NEVER persist learning", incognitoPolicy.allowLearning)
    }
}
