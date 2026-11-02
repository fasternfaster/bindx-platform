package org.bindx.runtime.common.audio

/**
 * English number words shared by [SpeechTextSanitizer] and the service G2P (Sprint 26 D10).
 */
object NumberWords {
    /** Short-scale names; index i is 10^(3i). */
    val SCALES = arrayOf(
        "",
        "thousand",
        "million",
        "billion",
        "trillion",
        "quadrillion",
        "quintillion",
        "sextillion",
        "septillion",
        "octillion",
        "nonillion",
        "decillion",
        "undecillion",
        "duodecillion",
        "tredecillion",
        "quattuordecillion",
        "quindecillion",
        "sexdecillion",
        "septendecillion",
        "octodecillion",
        "novemdecillion",
        "vigintillion",
    )

    private val UNITS = arrayOf(
        "", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
        "seventeen", "eighteen", "nineteen",
    )

    private val TENS = arrayOf(
        "", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety",
    )

    /** Words for 0..999 ("" for 0), e.g. 342 -> "three hundred forty-two". */
    fun triadToWords(n: Int): String {
        if (n == 0) return ""
        val h = n / 100
        val rem = n % 100
        val parts = mutableListOf<String>()
        if (h > 0) {
            parts.add("${UNITS[h]} hundred")
        }
        if (rem > 0) {
            if (rem < 20) {
                parts.add(UNITS[rem])
            } else {
                val t = rem / 10
                val u = rem % 10
                parts.add(if (u > 0) "${TENS[t]}-${UNITS[u]}" else TENS[t])
            }
        }
        return parts.joinToString(" ")
    }
}
