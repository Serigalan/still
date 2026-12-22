package com.kongeskog.still.ui

import android.content.res.Resources
import android.icu.text.DisplayContext
import android.icu.text.LocaleDisplayNames
import android.icu.util.ULocale
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.serigalan.kompakt.kit.ChoiceRow
import com.serigalan.kompakt.kit.PagedRows
import com.serigalan.kompakt.kit.Paper
import com.serigalan.kompakt.kit.SearchHeader
import com.serigalan.kompakt.kit.rememberRowPagerState
import java.text.Collator
import java.util.Locale

/** A country or territory with its calling code, such as "DE" and "49". */
data class Country(
    val region: String,
    val code: String,
    /** What numbers begin with at home and lose behind the calling code, such as the "0" of "0151". */
    private val trunks: List<String> = emptyList(),
) {
    /** The country in the words of [locale]. */
    fun name(locale: Locale = Locale.getDefault()): String =
        if (region in SHORT_NAMES) LocaleDisplayNames.getInstance(ULocale.forLocale(locale), DisplayContext.LENGTH_SHORT).regionDisplayName(region)
        else Locale("", region).getDisplayCountry(locale)

    /** [digits] as dialled in this country, without what goes behind the calling code. */
    internal fun national(digits: String): String = trunks.firstOrNull(digits::startsWith)?.let(digits::removePrefix) ?: digits
}

/** Hong Kong and Macao, which are otherwise named and sorted as special administrative regions. */
private val SHORT_NAMES = setOf("HK", "MO")

/**
 * Every country and territory with a calling code of its own, from the metadata of Google's
 * libphonenumber 9.0.36: the region, its calling code, and after a colon what a national number
 * loses behind it. Where several share a code, the one it is mostly used for comes first.
 */
private const val CALLING_CODES = """
    US1:1 AG1:1 AI1:1 AS1:1 BB1:1 BM1:1 BS1:1 CA1:1 DM1:1 DO1:1 GD1:1 GU1:1 JM1:1 KN1:1 KY1:1 LC1:1 MP1:1 MS1:1
    PR1:1 SX1:1 TC1:1 TT1:1 VC1:1 VG1:1 VI1:1 RU7:8 KZ7:8 EG20:0 ZA27:0 GR30 NL31:0 BE32:0 FR33:0 ES34 HU36:06
    IT39 VA39 RO40:0 CH41:0 AT43:0 GB44:0 GG44:0 IM44:0 JE44:0 DK45 SE46:0 NO47 SJ47 PL48 DE49:0 PE51:0 MX52
    CU53:0 AR54:0 BR55:0 CL56 CO57:0 VE58:0 MY60:0 AU61:0 CC61:0 CX61:0 ID62:0 PH63:0 NZ64:0 SG65 TH66:0 JP81:0
    KR82:0 VN84:0 CN86:0 TR90:0 IN91:0 PK92:0 AF93:0 LK94:0 MM95:0 IR98:0 SS211:0 MA212:0 EH212:0 DZ213:0 TN216
    LY218:0 GM220 SN221 MR222 ML223 GN224 CI225 BF226 NE227 TG228 BJ229 MU230 LR231:0 SL232:0 GH233:0 NG234:0
    TD235 CF236 CM237 CV238 ST239 GQ240 GA241:0 CG242 CD243:0 AO244 GW245 IO246 AC247 SC248 SD249:0 RW250:0
    ET251:0 SO252:0 DJ253 KE254:0 TZ255:0 UG256:0 BI257 MZ258 ZM260:0 MG261:0 RE262:0 YT262:0 ZW263:0 NA264:0
    MW265:0 LS266 BW267 SZ268 KM269 SH290 TA290 ER291:0 AW297 FO298 GL299 GI350 PT351 LU352 IE353:0 IS354
    AL355:0 MT356 CY357 FI358:0 AX358:0 BG359:0 LT370:0/8 LV371 EE372 MD373:0 AM374:0 BY375:80/0 AD376 MC377:0
    SM378 UA380:0 RS381:0 ME382:0 XK383:0 HR385:0 SI386:0 BA387:0 MK389:0 CZ420 SK421:0 LI423:0 FK500 BZ501
    GT502 SV503 HN504 NI505 CR506 PA507 PM508:0 HT509 GP590:0 BL590:0 MF590:0 BO591:0 GY592 EC593:0 GF594:0
    PY595:0 MQ596:0 SR597 UY598:0 CW599 BQ599 TL670 NF672 BN673 NR674 PG675 TO676 SB677 VU678 FJ679 PW680 WF681
    CK682 NU683 WS685 KI686:0 NC687 TV688 PF689 TK690 FM691 MH692 KP850:0 HK852 MO853 KH855:0 LA856:0 BD880:0
    TW886:0 MV960 LB961:0 JO962:0 SY963:0 IQ964:0 KW965 SA966:0 YE967:0 OM968 PS970:0 AE971:0 IL972:0 BH973
    QA974 BT975 MN976:0 NP977:0 TJ992 TM993:8 AZ994:0 GE995:0 KG996:0 UZ998
"""

val COUNTRIES: List<Country> = CALLING_CODES.trim().split(Regex("\\s+")).map { entry ->
    val (place, trunks) = entry.split(':').let { it[0] to it.getOrNull(1) }
    Country(place.take(2), place.drop(2), trunks?.split('/').orEmpty())
}

/** The digits of a number typed with "+" or "00" in front, so with its calling code; null for any other. */
private fun internationalDigits(typed: String): String? {
    // "+49 (0)151": the 0 in brackets is only for calls within the country.
    val number = typed.trim().replace("(0)", "")
    val digits = number.filter(Char::isDigit)
    return when {
        number.startsWith("+") -> digits
        digits.startsWith("00") -> digits.drop(2)
        else -> null
    }
}

/** The country of a number typed with its calling code: [picked] if it has that code too, or null if there is no code yet. */
internal fun countryOf(typed: String, picked: Country): Country? {
    val digits = internationalDigits(typed) ?: return null
    if (digits.startsWith(picked.code)) return picked
    // No calling code is the beginning of another.
    return COUNTRIES.firstOrNull { digits.startsWith(it.code) }
}

/**
 * [typed] in the form Signal knows, such as "+491512345678": with the calling code of [country],
 * unless it was typed with one. What cannot be a number is handed on as it is, to be turned down.
 */
internal fun internationalNumber(typed: String, country: Country): String {
    if (typed.any { !it.isDigit() && it !in " +-/()." }) return typed
    return "+" + (internationalDigits(typed) ?: (country.code + country.national(typed.filter(Char::isDigit))))
}

/** [typed] without the calling code it was typed with, if it was. */
internal fun withoutCallingCode(typed: String): String {
    val digits = internationalDigits(typed) ?: return typed
    return digits.removePrefix(COUNTRIES.firstOrNull { digits.startsWith(it.code) }?.code.orEmpty())
}

/** The country the phone's language is set to; for a language without one, where it is mostly spoken. */
internal fun systemCountry(): Country {
    val locale = Resources.getSystem().configuration.locales[0]
    fun find(region: String) = COUNTRIES.firstOrNull { it.region == region }
    return find(locale.country) ?: find(ULocale.addLikelySubtags(ULocale(locale.language)).country) ?: COUNTRIES.first()
}

/** "Germany (+49)". */
internal fun Country.label(): String = "${name()} (+$code)"

/** Every country with its calling code, narrowed by name or code as something is typed. */
@Composable
fun CountryScreen(selected: Country, onBack: () -> Unit, onPick: (Country) -> Unit) {
    var query by remember { mutableStateOf("") }
    val typed = query.trim()
    val locale = Locale.getDefault()
    val all = remember(locale) { COUNTRIES.sortedWith(compareBy(Collator.getInstance(locale)) { it.name(locale) }) }
    val code = typed.removePrefix("+")
    val shown = if (typed.isEmpty()) all else all.filter {
        it.name(locale).contains(typed, ignoreCase = true) || (code.isNotEmpty() && it.code.startsWith(code))
    }
    Column(Modifier.fillMaxSize().background(Paper)) {
        SearchHeader(query, { query = it }, stringResource(R.string.search_country), onBack)
        // It opens at the country chosen; what is found is shown from the start.
        key(typed) {
            val start = if (typed.isEmpty()) all.indexOfFirst { it.region == selected.region }.coerceAtLeast(0) else 0
            PagedRows(shown.size, Modifier.weight(1f), rowHeight = 60.dp, state = rememberRowPagerState(start), key = { shown[it].region }) { i ->
                val country = shown[i]
                ChoiceRow(country.name(locale), country.region == selected.region, { onPick(country) }, end = "+${country.code}")
            }
        }
    }
}
