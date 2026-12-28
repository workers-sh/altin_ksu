package dev.local.altinvpn

import java.util.Locale

private val FlagEmoji = Regex("[\\x{1F1E6}-\\x{1F1FF}]{2}")

private val Aliases = mapOf(
    "usa" to "US", "сша" to "US", "uk" to "GB", "england" to "GB", "англия" to "GB",
    "uae" to "AE", "оаэ" to "AE", "holland" to "NL", "голландия" to "NL", "türkiye" to "TR",
)

/** Codes providers put in front of a name ("NL-1"); a full ISO list would turn words like "AI" into countries. */
private val CommonCodes = (
    "US GB DE NL FI FR SE NO DK PL CH AT BE IT ES PT IE LV LT EE CZ SK HU RO BG RS GR TR UA MD " +
        "RU KZ AM GE IL AE IN JP KR SG HK TW CA BR AU"
    ).split(" ").toSet()

/** Longest names first, so "Nigeria" is never read as a shorter country. */
private val Countries: List<Pair<String, String>> by lazy {
    val languages = listOf(Locale.ENGLISH, Locale.forLanguageTag("ru"))
    val names = Locale.getISOCountries().flatMap { code ->
        val country = Locale.Builder().setRegion(code).build()
        languages.map { words(country.getDisplayCountry(it)) to code }
    }
    (names + Aliases.toList()).sortedByDescending { it.first.length }
}

/** Flag for a profile: the emoji in its name, otherwise the country the name mentions. */
fun countryFlag(profile: String): String? {
    FlagEmoji.find(profile)?.let { return it.value }
    val text = " ${words(profile)} "
    val code = Countries.firstOrNull { (name, _) -> " $name " in text }?.second
        ?: profile.trim().takeWhile(Char::isLetter).takeIf { it in CommonCodes }
        ?: return null
    return code.map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("")
}

/** The profile name without the flag, which is drawn separately. */
fun profileTitle(profile: String): String =
    profile.replace(FlagEmoji, "").trim(' ', '|', '-', '·').ifEmpty { profile }

private fun words(text: String) = text.lowercase(Locale.ROOT).split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }.joinToString(" ")
