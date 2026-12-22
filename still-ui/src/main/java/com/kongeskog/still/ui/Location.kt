package com.kongeskog.still.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.Glyphs
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.SecondaryButton
import java.util.Locale

/** A place on the earth, in degrees. */
data class GeoPoint(val lat: Double, val lon: Double)

private const val NUMBER = """(-?\d{1,3}(?:\.\d+)?)"""
private const val COMMA = """\s*(?:,|%2C|%2c)\s*"""

/** Map links as Signal apps and map sites write them, each with latitude before longitude. */
private val LOCATION_PATTERNS = listOf(
    // geo:52.52,13.40 and geo:0,0?q=52.52,13.40
    Regex("""geo:0,0\?q=$NUMBER$COMMA$NUMBER"""),
    Regex("""geo:$NUMBER$COMMA$NUMBER"""),
    // OpenStreetMap: ?mlat=..&mlon=.. or #map=zoom/lat/lon
    Regex("""openstreetmap\.org/\S*?mlat=$NUMBER&(?:amp;)?mlon=$NUMBER"""),
    Regex("""openstreetmap\.org/\S*?#map=\d+/$NUMBER/$NUMBER"""),
    // Google Maps, as Signal for Android sends a place: maps?q=lat,lon, also /maps/@lat,lon and ?ll=
    Regex("""google\.[a-z.]+/maps\S*?[?&](?:q|ll|query)=$NUMBER$COMMA$NUMBER"""),
    Regex("""google\.[a-z.]+/maps/(?:place/[^/\s]+/)?@$NUMBER,$NUMBER"""),
    // Apple Maps
    Regex("""maps\.apple\.com/\S*?[?&](?:ll|q|sll)=$NUMBER$COMMA$NUMBER"""),
    // OsmAnd and Organic Maps share links
    Regex("""osmand\.net/\S*?lat=$NUMBER&(?:amp;)?lon=$NUMBER"""),
)

/** The place a message's text links to, if it holds a map link with coordinates. */
fun findLocation(text: String): GeoPoint? {
    for (pattern in LOCATION_PATTERNS) {
        val match = pattern.find(text) ?: continue
        val lat = match.groupValues[1].toDoubleOrNull() ?: continue
        val lon = match.groupValues[2].toDoubleOrNull() ?: continue
        if (lat in -90.0..90.0 && lon in -180.0..180.0 && !(lat == 0.0 && lon == 0.0)) return GeoPoint(lat, lon)
    }
    return null
}

/** A link to [point] on OpenStreetMap, which any phone or computer can open. */
fun locationLink(point: GeoPoint): String {
    val lat = "%.5f".format(Locale.ROOT, point.lat)
    val lon = "%.5f".format(Locale.ROOT, point.lon)
    return "https://www.openstreetmap.org/?mlat=$lat&mlon=$lon#map=17/$lat/$lon"
}

/** A `geo:` address for [point], which map apps on the phone open, also without the internet. */
fun geoUri(point: GeoPoint): String {
    val lat = "%.6f".format(Locale.ROOT, point.lat)
    val lon = "%.6f".format(Locale.ROOT, point.lon)
    return "geo:$lat,$lon?q=$lat,$lon"
}

/** Where finding this phone's place has got. */
sealed interface LocationUi {
    /** Waiting for a fix; [seconds] since the search began. */
    data class Searching(val seconds: Int) : LocationUi
    /** Found, within [accuracy] metres; [refining] while better fixes may still come. */
    data class Found(val point: GeoPoint, val accuracy: Int?, val refining: Boolean = false) : LocationUi
    /** Location is turned off on the phone. */
    data object Off : LocationUi
    /** Still may not use the location. */
    data object Denied : LocationUi
    /** No fix came in time. */
    data object NotFound : LocationUi
}

/** Finds this phone's place and offers to send it. A full screen, as every choice on this display. */
@Composable
fun LocationScreen(
    state: LocationUi,
    onBack: () -> Unit,
    onSend: (GeoPoint) -> Unit,
    onRetry: () -> Unit,
    onSettings: () -> Unit,
) {
    val again = stringResource(R.string.location_again)
    Screen(stringResource(R.string.send_location), onBack) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (state) {
                is LocationUi.Searching -> {
                    TextMMD(stringResource(R.string.location_searching), style = KitType.Name)
                    TextMMD(stringResource(R.string.location_searching_hint, state.seconds), style = KitType.Body)
                }
                is LocationUi.Found -> {
                    TextMMD(stringResource(R.string.location_found), style = KitType.Name)
                    TextMMD("%.5f, %.5f".format(Locale.ROOT, state.point.lat, state.point.lon), style = KitType.Body)
                    state.accuracy?.let { TextMMD(stringResource(R.string.location_accuracy, it), style = KitType.Body) }
                    if (state.refining) TextMMD(stringResource(R.string.location_refining), style = KitType.BodySmall)
                    TextMMD(stringResource(R.string.location_send_hint), style = KitType.BodySmall)
                    PrimaryButton(stringResource(R.string.send), { onSend(state.point) }, Modifier.fillMaxWidth())
                    SecondaryButton(again, onRetry, Modifier.fillMaxWidth())
                }
                LocationUi.Off -> {
                    TextMMD(stringResource(R.string.location_off), style = KitType.Body)
                    PrimaryButton(stringResource(R.string.location_settings), onSettings, Modifier.fillMaxWidth())
                    SecondaryButton(again, onRetry, Modifier.fillMaxWidth())
                }
                LocationUi.Denied -> {
                    TextMMD(stringResource(R.string.location_denied), style = KitType.Body)
                    PrimaryButton(again, onRetry, Modifier.fillMaxWidth())
                }
                LocationUi.NotFound -> {
                    TextMMD(stringResource(R.string.location_not_found), style = KitType.Body)
                    PrimaryButton(again, onRetry, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

/** Below a message that links to a place: opens it in a map app on the phone. */
@Composable
fun MapButton(onClick: () -> Unit) =
    InlineButton(stringResource(R.string.show_on_map), onClick, Modifier.padding(top = 8.dp).widthIn(min = 200.dp), Glyphs.Place)
