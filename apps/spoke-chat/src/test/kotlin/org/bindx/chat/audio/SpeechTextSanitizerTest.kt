package org.bindx.chat.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTextSanitizerTest {
    @Test
    fun stripsMarkdownButKeepsProse() {
        val raw = "## Hello\nThis is **bold** and a [link](https://x)."
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertTrue(clean.contains("Hello"))
        assertTrue(clean.contains("bold"))
        assertTrue(clean.contains("link"))
        assertFalse(clean.contains("**"))
        assertFalse(clean.contains("https://"))
        assertFalse(clean.contains("#"))
    }

    @Test
    fun splitKeepsSentencePunctuation() {
        val parts = SpeechTextSanitizer.splitSentences("One. Two? Three!")
        assertEquals(listOf("One.", "Two?", "Three!"), parts)
    }

    @Test
    fun sanitizeDoesNotEmptyNormalProse() {
        val clean = SpeechTextSanitizer.sanitizeForSpeech("The cat sat on the mat.")
        assertFalse(clean.isEmpty())
        assertEquals("The cat sat on the mat.", clean)
    }

    @Test
    fun stripsAssistantPrefixAndLeadingQuestionMark() {
        val clean = SpeechTextSanitizer.sanitizeForSpeech("? Assistant: The Volga is the largest river in Europe.")
        assertEquals("The Volga is the largest river in Europe.", clean)
        assertFalse(clean.startsWith("?"))
        assertFalse(clean.contains("Assistant"))
    }

    @Test
    fun stripsBonsaiThinkBlocks() {
        val raw = "<think>reasoning here</think> The answer is forty-two."
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertTrue(clean.contains("forty-two"))
        assertFalse(clean.contains("reasoning"))
        assertFalse(clean.contains("think"))
    }

    @Test
    fun preservesItalicsAndBoldWordsWithoutAsterisks() {
        val raw = "Here is *italic text*, **bold text**, and ***bold italic***."
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertEquals("Here is italic text, bold text, and bold italic.", clean)
        assertFalse(clean.contains("*"))

        val underscores = "Here is _italic_ and __bold__."
        val cleanUnderscores = SpeechTextSanitizer.sanitizeForSpeech(underscores)
        assertEquals("Here is italic and bold.", cleanUnderscores)
        assertFalse(cleanUnderscores.contains("_"))
    }

    @Test
    fun unwrapsLatexTextAndFormulas() {
        val raw = "The constant is \$c\$ and formula is \$\\text{energy} = mc^2\$."
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertEquals("The constant is c and formula is energy = mc squared.", clean)
        assertFalse(clean.contains("\$"))
        assertFalse(clean.contains("\\text"))
    }

    @Test
    fun unwrapsFractionsAndSquareRoots() {
        val raw = "Velocity is \$\\frac{d}{t}\$ and hypotenuse is \$\\sqrt{a^2 + b^2}\$."
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertEquals("Velocity is d over t and hypotenuse is square root of a squared + b squared.", clean)
        assertFalse(clean.contains("\\frac"))
        assertFalse(clean.contains("\\sqrt"))
    }

    @Test
    fun translatesMathOperatorsAndSymbolsToWords() {
        val raw = "x \\approx 3.14, a \\neq b, y \\leq 10, z \\geq 0, 5 \\pm 1, 3 \\times 4, temp is 25°C with 80% humidity."
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertTrue(clean.contains("approximately"))
        assertTrue(clean.contains("is not equal to"))
        assertTrue(clean.contains("is less than or equal to"))
        assertTrue(clean.contains("is greater than or equal to"))
        assertTrue(clean.contains("plus or minus"))
        assertTrue(clean.contains("times"))
        assertTrue(clean.contains("25 degrees C"))
        assertTrue(clean.contains("80 percent"))
        assertFalse(clean.contains("\\approx"))
        assertFalse(clean.contains("°"))
        assertFalse(clean.contains("%"))
    }

    @Test
    fun translatesArrowsToSpokenTransitions() {
        val raw = "Input -> Process --> Output => Result"
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertEquals("Input to Process to Output implies Result", clean)
        assertFalse(clean.contains("->"))
        assertFalse(clean.contains("=>"))
    }

    @Test
    fun stripsHtmlCommentsAndDataUris() {
        val raw = "<!-- bindx:image_prompt=sunset -->\n![preview](data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=)"
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertEquals("", clean)
    }

    @Test
    fun speakableTranscriptTextInChatMessageItemPreservesWords() {
        val raw = "*Italic statement* and **bold point**"
        val clean = org.bindx.chat.ui.components.speakableTranscriptText(raw)
        assertEquals("Italic statement and bold point", clean)
    }

    @Test
    fun expandsParenthesizedAndStandaloneAcronyms() {
        val raw = "In General Relativity (GR) and Quantum Mechanics (QM), we compare QFT with GR."
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertEquals("In General Relativity GR and Quantum Mechanics QM, we compare QFT with GR.", clean)
    }

    @Test
    fun expandsParenthesizedAlphanumericAcronyms() {
        val raw = "Protocols include Internet Protocol version 4 (IPv4) and version 6 (IPv6) with audio (MP3) in (4K) and (3D)."
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertEquals("Protocols include Internet Protocol version 4 IPv4 and version 6 IPv6 with audio MP3 in 4K and 3D.", clean)
    }

    @Test
    fun expandsKnownTechAcronymsAndUnits() {
        val raw = "LLM with 15dB isolation and 200ms latency on NPU using AI."
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertEquals("LLM with 15 decibels isolation and 200 milliseconds latency on NPU using AI.", clean)
    }

    @Test
    fun normalizesScientificNotationWithNegativeExponentsAndSuperscripts() {
        val latex = "The Planck length is approx \$10^{-35}\$ meters."
        val cleanLatex = SpeechTextSanitizer.sanitizeForSpeech(latex)
        assertEquals("The Planck length is approx ten to the negative thirty-five meters.", cleanLatex)

        val unicodeSuperscript = "The scale is 10⁻³⁵ meters."
        val cleanUnicode = SpeechTextSanitizer.sanitizeForSpeech(unicodeSuperscript)
        assertEquals("The scale is ten to the negative thirty-five meters.", cleanUnicode)

        val coefficient = "Charge is 1.6 \\times 10^{-19} C."
        val cleanCoeff = SpeechTextSanitizer.sanitizeForSpeech(coefficient)
        assertEquals("Charge is one point six times ten to the negative nineteen C.", cleanCoeff)
    }

    @Test
    fun normalizesScientificNotationMultiplicationAndPowersWithoutSquaredCollision() {
        // "5.3 x10^22" and "5.3 x 10^-22"
        val raw1 = "5.3 x10^22"
        val clean1 = SpeechTextSanitizer.sanitizeForSpeech(raw1)
        assertEquals("five point three times ten to the twenty-two", clean1)
        assertFalse(clean1.contains("squared 2"))
        assertFalse(clean1.contains("squared"))

        val raw2 = "5.3 x 10^-22"
        val clean2 = SpeechTextSanitizer.sanitizeForSpeech(raw2)
        assertEquals("five point three times ten to the negative twenty-two", clean2)

        val raw3 = "The value is 10^22 meters."
        val clean3 = SpeechTextSanitizer.sanitizeForSpeech(raw3)
        assertEquals("The value is ten to the twenty-two meters.", clean3)
        assertFalse(clean3.contains("squared"))
    }

    @Test
    fun normalizesLargeNumbersWithScaleWords() {
        val withCommas = "100,000,000,000,000"
        assertEquals("one hundred trillion", SpeechTextSanitizer.sanitizeForSpeech(withCommas))

        val sextillionWithCommas = "1,000,000,000,000,000,000,000"
        assertEquals("one sextillion", SpeechTextSanitizer.sanitizeForSpeech(sextillionWithCommas))

        val billionWithCommas = "5,000,000,000"
        assertEquals("five billion", SpeechTextSanitizer.sanitizeForSpeech(billionWithCommas))

        // Less than 1 billion without commas is spoken as a large number
        val underOneBillion = "500000000"
        assertEquals("five hundred million", SpeechTextSanitizer.sanitizeForSpeech(underOneBillion))

        // Over 1 billion without commas is spoken digit-by-digit
        val overOneBillion = "100000000000000"
        assertEquals("one zero zero zero zero zero zero zero zero zero zero zero zero zero zero", SpeechTextSanitizer.sanitizeForSpeech(overOneBillion))

        val creditCard = "4000123456789010"
        assertEquals("four zero zero zero one two three four five six seven eight nine zero one zero", SpeechTextSanitizer.sanitizeForSpeech(creditCard))
    }

    @Test
    fun normalizesPhoneNumbersAndIpAddresses() {
        val phoneHyphen = "Call 123-456-7890 today."
        assertEquals("Call one two three, four five six, seven eight nine zero today.", SpeechTextSanitizer.sanitizeForSpeech(phoneHyphen))

        val phoneDot = "Call 123.456.7890 today."
        assertEquals("Call one two three, four five six, seven eight nine zero today.", SpeechTextSanitizer.sanitizeForSpeech(phoneDot))

        val phoneTollFree = "Support at 1-800-555-0199."
        assertEquals("Support at one, eight zero zero, five five five, zero one nine nine.", SpeechTextSanitizer.sanitizeForSpeech(phoneTollFree))

        val ipv4 = "Server is 192.168.1.1."
        assertEquals("Server is one nine two point one six eight point one point one.", SpeechTextSanitizer.sanitizeForSpeech(ipv4))

        val phoneThenIp = "Sample Phone Number: (555) 123-4567\nSample IP Address: 192.168.1.1"
        assertEquals(
            "Sample Phone Number: five five five, one two three, four five six seven. Sample IP Address: one nine two point one six eight point one point one",
            SpeechTextSanitizer.sanitizeForSpeech(phoneThenIp),
        )

        val version = "Release 2.4.1."
        assertEquals("Release two dot four dot one.", SpeechTextSanitizer.sanitizeForSpeech(version))
    }

    @Test
    fun normalizesDecimalsToSpokenWords() {
        assertEquals("five point three", SpeechTextSanitizer.sanitizeForSpeech("5.3"))
        assertEquals("zero point zero five", SpeechTextSanitizer.sanitizeForSpeech("0.05"))
        assertEquals("negative five point three", SpeechTextSanitizer.sanitizeForSpeech("-5.3"))
    }

    @Test
    fun treatsLinebreaksAsPauseBoundariesSoSequentialLinesDoNotCollide() {
        val multiline = "5.3 x10^22\n5.3 x 10^-22"
        val clean = SpeechTextSanitizer.sanitizeForSpeech(multiline)
        val sentences = SpeechTextSanitizer.splitSentences(clean)
        assertEquals(2, sentences.size)
        assertEquals("five point three times ten to the twenty-two.", sentences[0])
        assertEquals("five point three times ten to the negative twenty-two", sentences[1])
    }

    @Test
    fun normalizesGeneralNegativePowers() {
        val raw = "The decay rate is x^{-2} and temperature factor is e^{-5}."
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertEquals("The decay rate is x to the power of negative two and temperature factor is e to the power of negative five.", clean)
    }

    @Test
    fun convertsNumbersToWordsCorrectly() {
        assertEquals("zero", SpeechTextSanitizer.numberToWords(0))
        assertEquals("five", SpeechTextSanitizer.numberToWords(5))
        assertEquals("nineteen", SpeechTextSanitizer.numberToWords(19))
        assertEquals("thirty-five", SpeechTextSanitizer.numberToWords(35))
        assertEquals("negative thirty-five", SpeechTextSanitizer.numberToWords(-35))
        assertEquals("one hundred twenty-three", SpeechTextSanitizer.numberToWords(123))
    }

    @Test
    fun segmentsMixedRussianInEnglishSentencesAtScriptBoundaries() {
        val sentence = "The Russian word for peace is мир, which also means world."
        val segments = SpeechTextSanitizer.segmentByScript(sentence)
        assertEquals(3, segments.size)
        assertEquals("The Russian word for peace is", segments[0])
        assertEquals("мир,", segments[1])
        assertEquals("which also means world.", segments[2])
    }

    @Test
    fun pureLatinAndPureCyrillicAreNotSegmented() {
        val english = "This is a purely English sentence without foreign words."
        val englishSegments = SpeechTextSanitizer.segmentByScript(english)
        assertEquals(listOf(english), englishSegments)

        val russian = "Это полностью русское предложение без иностранных слов."
        val russianSegments = SpeechTextSanitizer.segmentByScript(russian)
        assertEquals(listOf(russian), russianSegments)
    }

    @Test
    fun multipleCyrillicWordsAreGroupedInSingleSegment() {
        val mixed = "In Moscow they say доброе утро to greet people in the morning."
        val segments = SpeechTextSanitizer.segmentByScript(mixed)
        assertEquals(3, segments.size)
        assertEquals("In Moscow they say", segments[0])
        assertEquals("доброе утро", segments[1])
        assertEquals("to greet people in the morning.", segments[2])
    }

    @Test
    fun parenthesizedForeignWordsAreSegmentedCleanly() {
        val text = "General Relativity (GR) and peace (мир) are concepts."
        val segments = SpeechTextSanitizer.segmentByScript(text)
        assertEquals(3, segments.size)
        assertEquals("General Relativity (GR) and peace", segments[0])
        assertEquals("(мир)", segments[1])
        assertEquals("are concepts.", segments[2])
    }

    @Test
    fun isPiperSupportedDetectsNonLatinScripts() {
        assertTrue(SpeechTextSanitizer.isPiperSupported("Hello world"))
        assertTrue(SpeechTextSanitizer.isPiperSupported("100% pure Latin, with numbers 123!"))
        assertFalse(SpeechTextSanitizer.isPiperSupported("мир"))
        assertFalse(SpeechTextSanitizer.isPiperSupported("English with мир"))
        assertFalse(SpeechTextSanitizer.isPiperSupported("猫"))
        assertFalse(SpeechTextSanitizer.isPiperSupported("مرحبا"))
    }

    @Test
    fun detectLanguageLocaleDetectsRussianCjkArabicAndEnglish() {
        assertEquals("ru", SpeechTextSanitizer.detectLanguageLocale("мир,").language)
        assertEquals("ru", SpeechTextSanitizer.detectLanguageLocale("да").language)
        assertEquals("zh", SpeechTextSanitizer.detectLanguageLocale("猫").language)
        assertEquals("ja", SpeechTextSanitizer.detectLanguageLocale("ねこ").language)
        assertEquals("ko", SpeechTextSanitizer.detectLanguageLocale("안녕").language)
        assertEquals("ar", SpeechTextSanitizer.detectLanguageLocale("مرحبا").language)
        assertEquals("en", SpeechTextSanitizer.detectLanguageLocale("Hello world!").language)
    }

    @Test
    fun splitSentencesAndScriptsHandlesParagraphWithMixedSentences() {
        val text = "Hello there. The word for peace is мир, which means world. Спасибо."
        val chunks = SpeechTextSanitizer.splitSentencesAndScripts(text)
        assertEquals(5, chunks.size)
        assertEquals("Hello there.", chunks[0])
        assertEquals("The word for peace is", chunks[1])
        assertEquals("мир,", chunks[2])
        assertEquals("which means world.", chunks[3])
        assertEquals("Спасибо.", chunks[4])
    }

    @Test
    fun formatsMarkdownTableRowsRowByRowWithCommasAndPeriods() {
        val raw =
            """
            | Col A | Col B |
            |---|---|
            | Row 1 Val A | Row 1 Val B |
            """.trimIndent()
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertEquals("Col A, Col B. Row 1 Val A, Row 1 Val B.", clean)

        val sentences = SpeechTextSanitizer.splitSentences(clean)
        assertEquals(2, sentences.size)
        assertEquals("Col A, Col B.", sentences[0])
        assertEquals("Row 1 Val A, Row 1 Val B.", sentences[1])
    }

    @Test
    fun handlesTablesWithAlignedDelimitersFormattingAndEscapedPipes() {
        val raw =
            """
            Here is the comparison:
            | Feature | **Status** | Formula |
            | :--- | :---: | ---: |
            | Audio | Supported | a \| b |
            | Video | In Progress | $10^{22}$ |
            """.trimIndent()
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertTrue(clean.startsWith("Here is the comparison:"))
        assertTrue(clean.contains("Feature, Status, Formula."))
        assertTrue(clean.contains("Audio, Supported, a b."))
        assertTrue(clean.contains("Video, In Progress, ten to the twenty-two."))
        assertFalse(clean.contains("---"))
        assertFalse(clean.contains(":---"))
    }

    @Test
    fun sanitizesMarkdownHeadingsAndNumberedLists() {
        val markdown = """
            ### Key Concepts:
            1. **Change in Speed:** Light travels at different speeds.
            2. **Bending:** Ray bends at the point.

            ### Simple Example:
            When you look at a straw.
        """.trimIndent()

        val clean = SpeechTextSanitizer.sanitizeForSpeech(markdown)
        assertTrue(clean.contains("Key Concepts: One, Change in Speed: Light travels at different speeds."))
        assertTrue(clean.contains("Two, Bending: Ray bends at the point."))
        assertTrue(clean.contains("Simple Example: When you look at a straw."))

        val chunks = SpeechTextSanitizer.splitSentences(clean)
        assertEquals(3, chunks.size)
        assertEquals("Key Concepts: One, Change in Speed: Light travels at different speeds.", chunks[0])
        assertEquals("Two, Bending: Ray bends at the point.", chunks[1])
        assertEquals("Simple Example: When you look at a straw.", chunks[2])
    }

    @Test
    fun regressionTestParenthesesBeforePeriodAndPunctuationCollision() {
        val markdown = """
            Refraction is the phenomenon where light **bends or changes direction** when it passes from one medium to another (for example, from air into water, or glass).

            ### Key Concepts:
            1. **Change in Speed:** Light travels at different speeds through different materials (media). When light enters a new medium, its speed changes, causing it to slow down or speed up.
            2. **Bending:** Because the speed of light is different in each layer, the path of the light ray bends at the point where it enters and exits a new medium.

            ### Simple Example:
            When you look at a straw in a glass of water, the straw appears bent or "broken" because light rays bend as they travel from the water into the air.

            **In summary:** Refraction is essentially a change in direction of light caused by its interaction with different materials.
        """.trimIndent()

        val clean = SpeechTextSanitizer.sanitizeForSpeech(markdown)
        assertTrue(clean.contains("materials. Media."))
        assertFalse(clean.contains("materials, media."))
        assertFalse(clean.contains(", media,."))
        assertFalse(clean.contains("media, ."))
        assertFalse(clean.contains(",."))
        assertFalse(clean.contains(", ."))
        assertFalse(clean.contains(".."))

        val sentences = SpeechTextSanitizer.splitSentences(clean)
        val grouped = TtsPlayback.groupChunksForSynthesis(sentences)
        assertTrue(grouped.isNotEmpty())
    }

    @Test
    fun testDottedIdentifierNormalization() {
        val raw = "Use java.lang.reflect.Method to inspect the runtime class."
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertEquals("Use java dot lang dot reflect dot Method to inspect the runtime class.", clean)

        val codeRaw = "Inspect `java.lang.reflect.Method` and `android.os.Bundle`."
        val codeClean = SpeechTextSanitizer.sanitizeForSpeech(codeRaw)
        assertEquals("Inspect java dot lang dot reflect dot Method and android dot os dot Bundle.", codeClean)
    }

    @Test
    fun testLatinAbbreviationsNormalization() {
        val raw = "Pass parameters, e.g. int and String, i.e. primitives and objects."
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertEquals("Pass parameters, for example int and String, that is primitives and objects.", clean)
    }

    @Test
    fun testDeveloperPresetNormalization() {
        val devOptions = org.bindx.runtime.common.ui.TtsRuleOptions.fromPreset("Developer")
        val clean = SpeechTextSanitizer.sanitizeForSpeech("Call java.lang.reflect.Method now.", devOptions)
        assertEquals("Call java dot lang dot reflect dot Method now.", clean)

        val noneOptions = org.bindx.runtime.common.ui.TtsRuleOptions.fromPreset("None")
        val cleanNone = SpeechTextSanitizer.sanitizeForSpeech("Call java.lang.reflect.Method now.", noneOptions)
        assertEquals("Call java.lang.reflect.Method now.", cleanNone)
    }

    @Test
    fun testCamelCaseAndSnakeCaseSplitting() {
        // Snake case splitting
        assertEquals("get user id", SpeechTextSanitizer.sanitizeForSpeech("get_user_id"))
        assertEquals("MAX BUFFER SIZE", SpeechTextSanitizer.sanitizeForSpeech("MAX_BUFFER_SIZE"))

        // CamelCase & PascalCase splitting
        assertEquals("parse Token String", SpeechTextSanitizer.sanitizeForSpeech("parseTokenString"))

        // CamelCase & PascalCase pure regex splitting
        assertEquals("Tts Playback", SpeechTextSanitizer.sanitizeForSpeech("TtsPlayback"))
        assertEquals("Sherpa Stt Engine", SpeechTextSanitizer.sanitizeForSpeech("SherpaSttEngine"))
        assertEquals("Voip Session Manager", SpeechTextSanitizer.sanitizeForSpeech("VoipSessionManager"))

        // Package + Class pure regex splitting
        assertEquals(
            "org dot bindx dot chat dot Tts Playback",
            SpeechTextSanitizer.sanitizeForSpeech("org.bindx.chat.TtsPlayback")
        )

        // Multiple acronyms in prose
        assertEquals(
            "Use AIDL and IPC for communication.",
            SpeechTextSanitizer.sanitizeForSpeech("Use AIDL and IPC for communication.")
        )
    }
@Test
    fun parenthesesConvertToPeriodsWithoutDoubleDots() {
        val midSentence = SpeechTextSanitizer.sanitizeForSpeech("The model (especially the 40m version) sounds great.")
        assertEquals("The model. Especially the 40m version. Sounds great.", midSentence)
        assertFalse(midSentence.contains(".."))

        val endSentencePeriodAfter = SpeechTextSanitizer.sanitizeForSpeech("The model sounds great (especially the 40m version).")
        assertEquals("The model sounds great. Especially the 40m version.", endSentencePeriodAfter)
        assertFalse(endSentencePeriodAfter.contains(".."))

        val endSentencePeriodInside = SpeechTextSanitizer.sanitizeForSpeech("The model sounds great (especially the 40m version.)")
        assertEquals("The model sounds great. Especially the 40m version.", endSentencePeriodInside)
        assertFalse(endSentencePeriodInside.contains(".."))

        val startSentence = SpeechTextSanitizer.sanitizeForSpeech("(For example) this is a test.")
        assertEquals("For example. This is a test.", startSentence)
        assertFalse(startSentence.contains(".."))

        val acronym = SpeechTextSanitizer.sanitizeForSpeech("Central Processing Unit (CPU) is fast.")
        assertEquals("Central Processing Unit CPU is fast.", acronym)
        assertFalse(acronym.contains(".."))

        val withEllipses = SpeechTextSanitizer.sanitizeForSpeech("Wait... (really?) yes.")
        assertEquals("Wait. Really? Yes.", withEllipses)
        assertFalse(withEllipses.contains(".."))
    }
}

