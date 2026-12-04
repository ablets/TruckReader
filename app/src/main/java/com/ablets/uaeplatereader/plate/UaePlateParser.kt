package com.ablets.uaeplatereader.plate

import java.util.Locale

data class UaePlateResult(
    val emirate: String,
    val code: String,
    val number: String,
    val formatted: String,
    val confidence: Float,
    val rawText: String
)

object UaePlateParser {

    private val emiratePatterns = listOf(
        "Abu Dhabi" to listOf("ABU DHABI", "ABUDHABI", "A.D", "AD"),
        "Dubai" to listOf("DUBAI", "DXB"),
        "Sharjah" to listOf("SHARJAH", "SHJ"),
        "Ajman" to listOf("AJMAN", "AJM"),
        "Umm Al Quwain" to listOf("UMM AL QUWAIN", "UMM AL QAIWAIN", "UAQ", "QUWAIN"),
        "Ras Al Khaimah" to listOf("RAS AL KHAIMAH", "RAK", "KHAIMAH"),
        "Fujairah" to listOf("FUJAIRAH", "FUJ")
    )

    private val noiseWords = setOf(
        "UAE", "U.A.E", "UNITED", "ARAB", "EMIRATES",
        "ABU", "DHABI", "ABUDHABI", "DUBAI", "DXB",
        "SHARJAH", "SHJ", "AJMAN", "AJM",
        "UMM", "AL", "QUWAIN", "QAIWAIN", "UAQ",
        "RAS", "KHAIMAH", "RAK", "FUJAIRAH", "FUJ"
    )

    fun parse(rawText: String): UaePlateResult? {
        if (rawText.isBlank()) return null

        val normalized = normalizeArabicDigits(rawText)
            .uppercase(Locale.US)
            .replace("\n", " ")
            .replace(Regex("[^A-Z0-9.\\s-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        val emirate = detectEmirate(normalized) ?: "UAE"

        // Remove known emirate/noise tokens before extracting code + number
        val tokens = normalized.split(" ", "-")
            .map { it.trim('.') }
            .filter { it.isNotEmpty() && it !in noiseWords }

        if (tokens.isEmpty()) return null

        val joined = tokens.joinToString(" ")

        // Pattern 1: Letter code (1-2 letters) + 1-5 digits (e.g., "A 12345", "BB 4521", "K12345")
        val letterCodeRegex = Regex("\\b([A-Z]{1,2})\\s*([0-9OQDLIZSBG]{1,5})\\b")
        // Pattern 2: Numeric code (1-2 digits, e.g. Abu Dhabi 1..50) + 1-5 digits (e.g., "5 12345", "11 9876")
        val numericCodeRegex = Regex("\\b([0-9OQDLIZSBG]{1,2})\\s+([0-9OQDLIZSBG]{3,5})\\b")
        // Pattern 3: Standalone 4-5 digit number when code is missed or single-line
        val standaloneNumberRegex = Regex("\\b([0-9OQDLIZSBG]{3,5})\\b")

        letterCodeRegex.find(joined)?.let { match ->
            val code = match.groupValues[1]
            val rawNumber = match.groupValues[2]
            if (rawNumber.any { it.isDigit() }) {
                val number = fixDigits(rawNumber)
                if (number.length in 1..5 && number.all { it.isDigit() }) {
                    val conf = if (emirate != "UAE") 0.95f else 0.80f
                    return UaePlateResult(
                        emirate = emirate,
                        code = code,
                        number = number,
                        formatted = formatPlate(emirate, code, number),
                        confidence = conf,
                        rawText = rawText
                    )
                }
            }
        }

        numericCodeRegex.find(joined)?.let { match ->
            val code = fixDigits(match.groupValues[1])
            val number = fixDigits(match.groupValues[2])
            if (code.all { it.isDigit() } && number.all { it.isDigit() }) {
                val conf = if (emirate == "Abu Dhabi") 0.92f else 0.78f
                return UaePlateResult(
                    emirate = emirate,
                    code = code,
                    number = number,
                    formatted = formatPlate(emirate, code, number),
                    confidence = conf,
                    rawText = rawText
                )
            }
        }

        standaloneNumberRegex.find(joined)?.let { match ->
            val number = fixDigits(match.groupValues[1])
            if (number.all { it.isDigit() } && emirate != "UAE") {
                // Check if there is a separate 1-2 letter code token elsewhere in the plate text
                val separateCode = tokens.firstOrNull { token ->
                    token.length in 1..2 && token.all { it in 'A'..'Z' }
                } ?: ""
                val conf = if (separateCode.isNotEmpty()) 0.88f else 0.65f
                return UaePlateResult(
                    emirate = emirate,
                    code = separateCode,
                    number = number,
                    formatted = formatPlate(emirate, separateCode, number),
                    confidence = conf,
                    rawText = rawText
                )
            }
        }

        return null
    }

    private fun detectEmirate(text: String): String? {
        for ((emirate, patterns) in emiratePatterns) {
            for (pattern in patterns) {
                if (Regex("\\b${Regex.escape(pattern)}\\b").containsMatchIn(text)) {
                    return emirate
                }
            }
        }
        return null
    }

    private fun normalizeArabicDigits(input: String): String {
        val arabicZero = '\u0660'
        val sb = StringBuilder(input.length)
        for (ch in input) {
            if (ch in '\u0660'..'\u0669') {
                sb.append(('0'.code + (ch.code - arabicZero.code)).toChar())
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun fixDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            sb.append(
                when (ch) {
                    'O', 'Q', 'D' -> '0'
                    'I', 'L' -> '1'
                    'Z' -> '2'
                    'S' -> '5'
                    'G' -> '6'
                    'B' -> '8'
                    else -> ch
                }
            )
        }
        return sb.toString()
    }

    private fun formatPlate(emirate: String, code: String, number: String): String {
        return if (code.isNotEmpty()) "$emirate $code $number" else "$emirate $number"
    }
}

/**
 * Sliding-window consensus stabilizer for live camera frames.
 * Reduces single-frame OCR flicker by requiring repeated agreement.
 */
class PlateStabilizer(
    private val windowSize: Int = 8,
    private val minConsensus: Int = 3
) {
    private val history = ArrayDeque<UaePlateResult>()

    fun add(result: UaePlateResult): UaePlateResult? {
        history.addLast(result)
        if (history.size > windowSize) {
            history.removeFirst()
        }
        val grouped = history.groupBy { it.formatted }
        val best = grouped.maxByOrNull { it.value.size } ?: return null
        return if (best.value.size >= minConsensus) {
            best.value.maxByOrNull { it.confidence }
        } else {
            null
        }
    }

    fun reset() {
        history.clear()
    }
}
