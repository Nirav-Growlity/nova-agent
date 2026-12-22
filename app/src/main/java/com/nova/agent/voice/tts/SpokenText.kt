package com.nova.agent.voice.tts

/**
 * Writes out what the downloaded voice misreads as digits. Measured on Supertonic 3: "250" and
 * "7:30" are fine, but "₹250", "1,250" and "4.2" come out wrong, and phone numbers are garbled.
 * Android's voice handles these itself. Large numbers use lakh and crore. Pure and unit-tested.
 */
object SpokenText {
    private const val AMOUNT = "\\d+(?:,\\d{2,3})*(?:\\.\\d+)?"
    private val money = Regex("(₹|\\bRs\\.?|\\bINR|\\$|€|£)\\s*($AMOUNT)(?:\\s*(lakhs?|crores?|million|billion)\\b)?", RegexOption.IGNORE_CASE)
    private val phone = Regex("(?<![\\d.,:])\\+?\\d(?:[ -]?\\d){9,14}(?![\\d.,:]\\d|\\d)")
    private val units = Regex("(?<=\\d)\\s*(km/h|kmph|km|kg|°C|mins?|hrs?)(?![\\p{L}/])")
    private val grouped = Regex("(?<![\\d.,])\\d{1,3}(?:,\\d{2,3})+(?:\\.\\d+)?(?![\\d]|[.,]\\d)")
    private val decimal = Regex("(?<![\\d.,:])\\d+\\.\\d+(?![\\d]|[.,:]\\d)")

    private val currencies = mapOf("₹" to ("rupee" to "paise"), "$" to ("dollar" to "cents"), "€" to ("euro" to "cents"), "£" to ("pound" to "pence"))
    private val unitNames = mapOf(
        "km/h" to "kilometres an hour", "kmph" to "kilometres an hour", "km" to "kilometres", "kg" to "kilograms",
        "°C" to "degrees Celsius", "min" to "minutes", "mins" to "minutes", "hr" to "hours", "hrs" to "hours",
    )

    fun of(text: String): String = text
        .replace(money) { m ->
            val (unit, small) = currencies[m.groupValues[1]] ?: ("rupee" to "paise")
            amount(m.groupValues[2], m.groupValues[3], unit, small)
        }
        .replace(phone) { m -> digitByDigit(m.value.filter(Char::isDigit)) }
        .replace(units) { m -> " " + unitNames.getValue(m.groupValues[1]) }
        .replace(grouped) { m -> number(m.value) }
        .replace(decimal) { m -> number(m.value) }

    private fun amount(digits: String, scale: String, unit: String, small: String): String {
        if (scale.isNotEmpty()) return "${number(digits)} $scale ${unit}s"
        val whole = digits.substringBefore('.').replace(",", "")
        val cents = digits.substringAfter('.', "").padEnd(2, '0').take(2).toInt()
        val main = "${words(whole)} $unit" + if (whole.trimStart('0') == "1") "" else "s"
        return if (cents == 0) main else "$main and ${words(cents.toString())} $small"
    }

    /** Fives from the end, as Indian mobile numbers are said: "nine one, nine eight seven six five, …". */
    private fun digitByDigit(digits: String): String {
        val lead = digits.length % 5
        val groups = listOf(digits.take(lead)).filter(String::isNotEmpty) + digits.drop(lead).chunked(5)
        return groups.joinToString(", ") { g -> g.map { ONES[it - '0'] }.joinToString(" ") }
    }

    /** "1,250.5" → "one thousand two hundred and fifty point five". */
    private fun number(digits: String): String {
        val whole = words(digits.substringBefore('.').replace(",", ""))
        val fraction = digits.substringAfter('.', "")
        return if (fraction.isEmpty()) whole else "$whole point " + fraction.map { ONES[it - '0'] }.joinToString(" ")
    }

    private fun words(digits: String): String {
        val n = digits.toLongOrNull()?.takeIf { it < 1_000_000_000_000 } ?: return digitByDigit(digits)
        return words(n)
    }

    private fun words(n: Long): String = when {
        n < 20 -> ONES[n.toInt()]
        n < 100 -> TENS[(n / 10).toInt()] + if (n % 10 == 0L) "" else " " + ONES[(n % 10).toInt()]
        n < 1_000 -> scaled(n, 100, "hundred", " and ")
        n < 100_000 -> scaled(n, 1_000, "thousand")
        n < 10_000_000 -> scaled(n, 100_000, "lakh")
        else -> scaled(n, 10_000_000, "crore")
    }

    private fun scaled(n: Long, by: Long, name: String, join: String = " ") =
        "${words(n / by)} $name" + if (n % by == 0L) "" else join + words(n % by)

    private val ONES = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
        "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    )
    private val TENS = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
}
