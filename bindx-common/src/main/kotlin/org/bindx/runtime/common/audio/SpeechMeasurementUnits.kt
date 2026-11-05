package org.bindx.runtime.common.audio

/** Measurement-unit expansion and singular / plural agreement for speech (split from SpeechTextSanitizer, Sprint 26). */
internal object SpeechMeasurementUnits {
    internal fun expandMeasurementUnits(text: String): String {
        var s = text

        // 1. Height & Length: Feet & Inches (e.g. 6'2", 6', 10", 6 ft, 10 in)
        s = s.replace(Regex("""(?<=\d)\s*['′]\s*(\d+)\s*["″](?!\w)"""), " feet $1 inches")
        s = s.replace(Regex("""(?<=\d)\s*['′](?!\w)"""), " feet")
        s = s.replace(Regex("""(?<=\d)\s*ft\b"""), " feet")
        s = s.replace(Regex("""(?<=\d)\s*["″](?!\w)"""), " inches")

        // 2. Temperature & Angles
        s = s.replace(Regex("""(?<=\d)\s*°\s*[cC]\b"""), " degrees Celsius")
        s = s.replace(Regex("""(?<=\d)\s*°\s*[fF]\b"""), " degrees Fahrenheit")
        s = s.replace(Regex("""(?<=\d)\s+K\b"""), " kelvin")
        s = s.replace(Regex("""(?<=\d)\s*°(?!\w)"""), " degrees")
        s = s.replace(Regex("""(?<=\d)\s*deg\b"""), " degrees")
        s = s.replace(Regex("""(?<=\d)\s*rad\b"""), " radians")
        s = s.replace(Regex("""(?<=\d)\s*mrad\b"""), " milli-radians")

        // 3. Speed & Acceleration
        s = s.replace(Regex("""(?<=\d)\s*(?:km/h|kph)\b"""), " kilometers per hour")
        s = s.replace(Regex("""(?<=\d)\s*mph\b"""), " miles per hour")
        s = s.replace(Regex("""(?<=\d)\s*(?:m/s\^2|m/s²)\b"""), " meters per second squared")
        s = s.replace(Regex("""(?<=\d)\s*m/s\b"""), " meters per second")
        s = s.replace(Regex("""(?<=\d)\s*knots\b"""), " knots")

        // 4. Acoustic & Decibels
        s = s.replace(Regex("""(?<=\d)\s*dBA\b"""), " A-weighted decibels")
        s = s.replace(Regex("""(?<=\d)\s*dBFS\b"""), " decibels full scale")
        s = s.replace(Regex("""(?<=\d)\s*dBm\b"""), " decibel-milliwatts")
        s = s.replace(Regex("""(?<=\d)\s*dB\b"""), " decibels")

        // 5. Frequency
        s = s.replace(Regex("""(?<=\d)\s*THz\b"""), " tera-hertz")
        s = s.replace(Regex("""(?<=\d)\s*GHz\b"""), " giga-hertz")
        s = s.replace(Regex("""(?<=\d)\s*MHz\b"""), " mega-hertz")
        s = s.replace(Regex("""(?<=\d)\s*kHz\b"""), " kilo-hertz")
        s = s.replace(Regex("""(?<=\d)\s*Hz\b"""), " hertz")

        // 6. Electrical: R, L, C, V, I, Q, Magnetic, Energy, Power
        s = s.replace(Regex("""(?<=\d)\s*(?:kΩ|kohm|kohms)\b"""), " kilo-ohms")
        s = s.replace(Regex("""(?<=\d)\s*(?:MΩ|Mohm|Mohms)\b"""), " mega-ohms")
        s = s.replace(Regex("""(?<=\d)\s*(?:mΩ|mohm|mohms)\b"""), " milli-ohms")
        s = s.replace(Regex("""(?<=\d)\s*(?:Ω|ohm|ohms)\b"""), " ohms")

        s = s.replace(Regex("""(?<=\d)\s*pF\b"""), " pico-farads")
        s = s.replace(Regex("""(?<=\d)\s*nF\b"""), " nano-farads")
        s = s.replace(Regex("""(?<=\d)\s*(?:μF|uF)\b"""), " micro-farads")
        s = s.replace(Regex("""(?<=\d)\s*mF\b"""), " milli-farads")
        s = s.replace(Regex("""(?<=\d)\s*F\b"""), " farads")

        s = s.replace(Regex("""(?<=\d)\s*(?:μH|uH)\b"""), " micro-henries")
        s = s.replace(Regex("""(?<=\d)\s*mH\b"""), " milli-henries")
        s = s.replace(Regex("""(?<=\d)\s*H\b"""), " henries")

        s = s.replace(Regex("""(?<=\d)\s*kV\b"""), " kilo-volts")
        s = s.replace(Regex("""(?<=\d)\s*(?:μV|uV)\b"""), " micro-volts")
        s = s.replace(Regex("""(?<=\d)\s*mV\b"""), " milli-volts")
        s = s.replace(Regex("""(?<=\d)\s*V\b"""), " volts")

        s = s.replace(Regex("""(?<=\d)\s*kA\b"""), " kilo-amps")
        s = s.replace(Regex("""(?<=\d)\s*(?:μA|uA)\b"""), " micro-amps")
        s = s.replace(Regex("""(?<=\d)\s*mA\b"""), " milli-amps")
        s = s.replace(Regex("""(?<=\d)\s*A\b"""), " amps")

        s = s.replace(Regex("""(?<=\d)\s*mAh\b"""), " milliamp-hours")
        s = s.replace(Regex("""(?<=\d)\s*Ah\b"""), " amp-hours")

        s = s.replace(Regex("""(?<=\d)\s*mT\b"""), " milli-teslas")
        s = s.replace(Regex("""(?<=\d)\s*(?:μT|uT)\b"""), " micro-teslas")
        s = s.replace(Regex("""(?<=\d)\s*T\b"""), " tesla")
        s = s.replace(Regex("""(?<=\d)\s*gauss\b"""), " gauss")
        s = s.replace(Regex("""(?<=\d)\s*Wb\b"""), " webers")

        s = s.replace(Regex("""(?<=\d)\s*MWh\b"""), " megawatt-hours")
        s = s.replace(Regex("""(?<=\d)\s*kWh\b"""), " kilowatt-hours")
        s = s.replace(Regex("""(?<=\d)\s*Wh\b"""), " watt-hours")
        s = s.replace(Regex("""(?<=\d)\s*GW\b"""), " giga-watts")
        s = s.replace(Regex("""(?<=\d)\s*MW\b"""), " mega-watts")
        s = s.replace(Regex("""(?<=\d)\s*kW\b"""), " kilo-watts")
        s = s.replace(Regex("""(?<=\d)\s*(?:μW|uW)\b"""), " micro-watts")
        s = s.replace(Regex("""(?<=\d)\s*mW\b"""), " milli-watts")
        s = s.replace(Regex("""(?<=\d)\s*W\b"""), " watts")
        s = s.replace(Regex("""(?<=\d)\s*hp\b"""), " horsepower")

        s = s.replace(Regex("""(?<=\d)\s*GeV\b"""), " gigaelectron-volts")
        s = s.replace(Regex("""(?<=\d)\s*MeV\b"""), " megaelectron-volts")
        s = s.replace(Regex("""(?<=\d)\s*keV\b"""), " kiloelectron-volts")
        s = s.replace(Regex("""(?<=\d)\s*eV\b"""), " electron-volts")
        s = s.replace(Regex("""(?<=\d)\s*GJ\b"""), " giga-joules")
        s = s.replace(Regex("""(?<=\d)\s*MJ\b"""), " mega-joules")
        s = s.replace(Regex("""(?<=\d)\s*kJ\b"""), " kilo-joules")
        s = s.replace(Regex("""(?<=\d)\s*mJ\b"""), " milli-joules")
        s = s.replace(Regex("""(?<=\d)\s*J\b"""), " joules")
        s = s.replace(Regex("""(?<=\d)\s*kcal\b"""), " kilo-calories")

        s = s.replace(Regex("""(?<=\d)\s*BTU\b"""), " B-T-U")

        // 7. Pressure
        s = s.replace(Regex("""(?<=\d)\s*GPa\b"""), " giga-pascals")
        s = s.replace(Regex("""(?<=\d)\s*MPa\b"""), " mega-pascals")
        s = s.replace(Regex("""(?<=\d)\s*kPa\b"""), " kilo-pascals")
        s = s.replace(Regex("""(?<=\d)\s*hPa\b"""), " hecto-pascals")
        s = s.replace(Regex("""(?<=\d)\s*Pa\b"""), " pascals")
        s = s.replace(Regex("""(?<=\d)\s*mbar\b"""), " milli-bars")

        s = s.replace(Regex("""(?<=\d)\s*psi\b"""), " psi")

        s = s.replace(Regex("""(?<=\d)\s*mmHg\b"""), " milli-meters of mercury")
        s = s.replace(Regex("""(?<=\d)\s*Torr\b"""), " torr")

        // 8. Distance & Mass
        s = s.replace(Regex("""(?<=\d)\s*km\b"""), " kilo-meters")
        s = s.replace(Regex("""(?<=\d)\s*dm\b"""), " deci-meters")
        s = s.replace(Regex("""(?<=\d)\s*cm\b"""), " centi-meters")
        s = s.replace(Regex("""(?<=\d)\s*mm\b"""), " milli-meters")
        s = s.replace(Regex("""(?<=\d)\s*(?:μm|um)\b"""), " micro-meters")
        s = s.replace(Regex("""(?<=\d)\s*nm\b"""), " nano-meters")
        s = s.replace(Regex("""(?<=\d)\s*pm\b"""), " pico-meters")
        s = s.replace(Regex("""(?<=\d)\s*Å\b"""), " angstroms")
        s = s.replace(Regex("""(?<=\d)\s*mi\b"""), " miles")
        s = s.replace(Regex("""(?<=\d)\s*yd\b"""), " yards")
        s = s.replace(Regex("""(?<=\d)\s+m\b(?![a-zA-Z/])"""), " meters")
        s = s.replace(Regex("""(?<=\d)\s*kg\b"""), " kilo-grams")
        s = s.replace(Regex("""(?<=\d)\s*dg\b"""), " deci-grams")
        s = s.replace(Regex("""(?<=\d)\s*cg\b"""), " centi-grams")
        s = s.replace(Regex("""(?<=\d)\s*(?:mg/dL|mg/dl)\b"""), " milli-grams per deci-liter")
        s = s.replace(Regex("""(?<=\d)\s*mg\b(?![/])"""), " milli-grams")
        s = s.replace(Regex("""(?<=\d)\s*(?:μg|ug)\b"""), " micro-grams")
        s = s.replace(Regex("""(?<=\d)\s*ng\b"""), " nano-grams")
        s = s.replace(Regex("""(?<=\d)\s*(?:tonne|tonnes)\b"""), " metric tons")
        s = s.replace(Regex("""(?<=\d)\s*(?:lbs|lb)\b"""), " pounds")
        s = s.replace(Regex("""(?<=\d)\s*oz\b"""), " ounces")
        s = s.replace(Regex("""(?<=\d)\s+g\b(?![a-zA-Z/])"""), " grams")

        // 9. Time units
        s = s.replace(Regex("""(?<=\d)\s*ms\b"""), " milli-seconds")
        s = s.replace(Regex("""(?<=\d)\s*(?:μs|us)\b"""), " micro-seconds")
        s = s.replace(Regex("""(?<=\d)\s*ns\b"""), " nano-seconds")
        s = s.replace(Regex("""(?<=\d)\s*ps\b"""), " pico-seconds")

        // 9. Volume
        s = s.replace(Regex("""(?<=\d)\s*(?:mL|ml)\b"""), " milli-liters")
        s = s.replace(Regex("""(?<=\d)\s*(?:μL|uL)\b"""), " micro-liters")
        s = s.replace(Regex("""(?<=\d)\s*(?:dL|dl)\b"""), " deci-liters")
        s = s.replace(Regex("""(?<=\d)\s*(?:cL|cl)\b"""), " centi-liters")
        s = s.replace(Regex("""(?<=\d)\s*(?:m\^3|m³)\b"""), " cubic meters")
        s = s.replace(Regex("""(?<=\d)\s*(?:cm\^3|cm³|cc)\b"""), " cubic centimeters")
        s = s.replace(Regex("""(?<=\d)\s*L\b"""), " liters")
        s = s.replace(Regex("""(?<=\d)\s*(?:gal|gallon|gallons)\b"""), " gallons")
        s = s.replace(Regex("""(?<=\d)\s*(?:qt|quarts)\b"""), " quarts")
        s = s.replace(Regex("""(?<=\d)\s*(?:pint|pints)\b"""), " pints")
        s = s.replace(Regex("""(?<=\d)\s*(?:fl\s*oz|fl\.\s*oz\.)\b"""), " fluid ounces")

        // 10. Data & Computing
        s = s.replace(Regex("""(?<=\d)\s*PB\b"""), " petabytes")
        s = s.replace(Regex("""(?<=\d)\s*TB\b"""), " terabytes")
        s = s.replace(Regex("""(?<=\d)\s*GB\b"""), " gigabytes")
        s = s.replace(Regex("""(?<=\d)\s*(?:MB|mb)\b"""), " megabytes")
        s = s.replace(Regex("""(?<=\d)\s*(?:KB|kB|kb)\b"""), " kilobytes")
        s = s.replace(Regex("""(?<=\d)\s*(?:Gbps|gbps)\b"""), " gigabits per second")
        s = s.replace(Regex("""(?<=\d)\s*(?:Mbps|mbps)\b"""), " megabits per second")
        s = s.replace(Regex("""(?<=\d)\s*(?:Kbps|kbps)\b"""), " kilobits per second")

        s = s.replace(Regex("""(?<=\d)\s*(?:t/s|tokens/s)\b"""), " tokens per second")
        s = s.replace(Regex("""(?<=\d)\s*IOPS\b"""), " I-O-P-S")

        // 11. Force & Torque
        s = s.replace(Regex("""(?<=\d)\s*kN\b"""), " kilo-newtons")
        s = s.replace(Regex("""(?<=\d)\s*MN\b"""), " mega-newtons")
        s = s.replace(Regex("""(?<=\d)\s+N\b(?![a-zA-Z/])"""), " newtons")
        s = s.replace(Regex("""(?<=\d)\s*(?:Nm|N·m|N-m)\b"""), " newton-meters")
        s = s.replace(Regex("""(?<=\d)\s*lbf\b"""), " pound-force")
        s = s.replace(Regex("""(?<=\d)\s*(?:ft-lb|ft-lbs)\b"""), " foot-pounds")

        // 12. Chemistry & Radiation
        s = s.replace(Regex("""(?<=\d)\s*mmol\b"""), " milli-moles")
        s = s.replace(Regex("""(?<=\d)\s*(?:μmol|umol)\b"""), " micro-moles")
        s = s.replace(Regex("""(?<=\d)\s*mol\b"""), " moles")
        s = s.replace(Regex("""(?<=\d)\s*Bq\b"""), " becquerels")
        s = s.replace(Regex("""(?<=\d)\s*cGy\b"""), " centi-grays")
        s = s.replace(Regex("""(?<=\d)\s*Gy\b"""), " grays")
        s = s.replace(Regex("""(?<=\d)\s*mSv\b"""), " milli-sieverts")
        s = s.replace(Regex("""(?<=\d)\s*(?:μSv|uSv)\b"""), " micro-sieverts")
        s = s.replace(Regex("""(?<=\d)\s*Sv\b"""), " sieverts")

        // 13. Parts per & Ratios
        s = s.replace(Regex("""(?<=\d)\s*ppm\b"""), " parts per million")
        s = s.replace(Regex("""(?<=\d)\s*ppb\b"""), " parts per billion")
        s = s.replace(Regex("""(?<=\d)\s*%\b"""), " percent")
        s = s.replace(Regex("""(?<=\d)\s*‰\b"""), " per mille")

        // 14. Universal Hyphenation for SI and Scientific prefixes (milli, micro, nano, pico, centi, deci, kilo, mega, giga, tera, hecto)
        val prefixHyphenator = Regex(
            """\b(milli|micro|nano|pico|centi|deci|kilo|mega|giga|tera|hecto)(henries|henry|farads|farad|volts|volt|amps|amp|ohms|ohm|teslas|tesla|watts|watt|joules|joule|meters|meter|grams|gram|seconds|second|liters|liter|moles|mole|sieverts|sievert|bars|bar|pascals|pascal|grays|gray|radians|radian|newtons|newton|calories|calorie|hertz|electron-volts)\b""",
            RegexOption.IGNORE_CASE,
        )
        s = prefixHyphenator.replace(s) { m ->
            "${m.groupValues[1]}-${m.groupValues[2]}"
        }
        return agreeUnitNumber(s)
    }

    // A measure in front of a singular noun takes the singular unit: 10" tablet → "10 inch tablet".
    // Standing alone, or in front of a plural, it stays plural: 123" → "123 inches".
    private val unitFollowers = setOf(
        "tall", "wide", "long", "high", "deep", "thick", "heavy", "old",
        "away", "apart", "across", "above", "below", "ago", "more", "less",
    )

    private val unitFunctionWords = setOf(
        "of", "per", "a", "an", "the", "and", "or", "to", "in", "on", "at",
        "for", "from", "with", "by", "into", "over", "under", "than", "as",
        "but", "nor", "via", "vs", "versus", "out", "up", "down", "off",
    )

    // End in s and are already singular.
    private val uninflectedEndingInS = setOf(
        "bus",
        "gas",
        "lens",
        "series",
        "species",
        "news",
    )

    private val unitAgreement = Regex(
        """\b(\d+(?:\.\d+)?)(\s+)([A-Za-z]+(?:-[A-Za-z]+)*)\b(?:\s+([A-Za-z][A-Za-z'-]*))?""",
    )

    private fun agreeUnitNumber(text: String): String = unitAgreement.replace(text) { m ->
        val number = m.groupValues[1]
        val word = m.groupValues[3]
        val next = m.groupValues[4].ifBlank { null }
        if (!isPluralUnit(word) || !unitIsSingular(number, next)) return@replace m.value
        val tail = if (next != null) " $next" else ""
        "$number${m.groupValues[2]}${singularUnit(word)}$tail"
    }

    private fun isPluralUnit(word: String): Boolean {
        val w = word.lowercase()
        if (w == "feet" || w.endsWith("-feet")) return true
        if (!w.endsWith("s") && !w.endsWith("es")) return false
        if (w.endsWith("ss") || w.endsWith("sis") || w.endsWith("us") || w.endsWith("is")) return false
        // Spelled letters (I-O-P-S) and vowelless abbreviations (fps).
        if (w.split('-').all { it.length == 1 }) return false
        if (!w.any { it in "aeiou" }) return false
        if (w.substringAfterLast('-') in uninflectedEndingInS) return false
        return true
    }

    private fun unitIsSingular(numberRaw: String, next: String?): Boolean {
        val quantity = numberRaw.toDoubleOrNull()
        if (quantity == 1.0) return true
        if (next.isNullOrBlank()) return false
        val follower = next.lowercase()
        if (follower in unitFunctionWords || follower in unitFollowers || looksPlural(follower)) return false
        // "5 participants finished" is a verb, not a thing being measured.
        if (follower.endsWith("ed") || follower.endsWith("ing")) return false
        return true
    }

    private fun looksPlural(word: String): Boolean {
        if (word in setOf("men", "women", "children", "people", "feet", "teeth", "mice", "geese")) return true
        if (word.endsWith("ss") || word.endsWith("sis") || word.endsWith("us") || word.endsWith("is")) return false
        return word.endsWith("s")
    }

    private fun singularUnit(plural: String): String {
        val lower = plural.lowercase()
        val mapped = when {
            lower.endsWith("inches") -> lower.dropLast(2)

            lower.endsWith("feet") -> lower.dropLast(4) + "foot"

            lower.endsWith("henries") -> lower.dropLast(3) + "y"

            // sibilant + es: inches is already handled; boxes → box. ounce+s stays "ounce".
            lower.endsWith("es") && run {
                val stem = lower.dropLast(2)
                stem.endsWith("ch") || stem.endsWith("sh") || (stem.lastOrNull() ?: ' ') in "sxz"
            } -> lower.dropLast(2)

            lower.endsWith("s") && !lower.endsWith("ss") -> lower.dropLast(1)

            else -> lower
        }
        return if (plural.any { it.isUpperCase() }) {
            mapped.replaceFirstChar { it.uppercaseChar() }
        } else {
            mapped
        }
    }
}
