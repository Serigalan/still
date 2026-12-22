package com.kongeskog.still.ui

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CountriesTest {
    private fun country(region: String) = COUNTRIES.first { it.region == region }

    @Test
    fun theListIsWholeAndNamed() {
        assertEquals(245, COUNTRIES.size)
        assertEquals(COUNTRIES.size, COUNTRIES.map { it.region }.toSet().size)
        assertTrue(COUNTRIES.all { it.code.length in 1..3 && it.code.all(Char::isDigit) })
        // The names of Hong Kong and Macao come from Android itself.
        COUNTRIES.filter { it.region !in setOf("HK", "MO") }.forEach { assertTrue(it.region, it.name(Locale.GERMAN).length > 2) }
        assertEquals("Deutschland", country("DE").name(Locale.GERMAN))
        assertEquals("49", country("DE").code)
        // No code begins another, so the code of a number is certain.
        val codes = COUNTRIES.map { it.code }.toSet()
        codes.forEach { a -> assertTrue(a, codes.none { b -> b != a && b.startsWith(a) }) }
    }

    @Test
    fun aNationalNumberTakesTheCodeOfTheCountry() {
        assertEquals("+491512345678", internationalNumber("0151 2345678", country("DE")))
        assertEquals("+491512345678", internationalNumber("151/234-5678", country("DE")))
        assertEquals("+436641234567", internationalNumber("0664 1234567", country("AT")))
        // Italy keeps its 0, Hungary drops 06, Russia 8, Belarus 80, the United States 1.
        assertEquals("+390612345678", internationalNumber("06 1234 5678", country("IT")))
        assertEquals("+36201234567", internationalNumber("06 20 123 4567", country("HU")))
        assertEquals("+79123456789", internationalNumber("8 (912) 345-67-89", country("RU")))
        assertEquals("+375291234567", internationalNumber("8 029 123-45-67", country("BY")))
        assertEquals("+15551234567", internationalNumber("1 555 123 4567", country("US")))
        assertEquals("+15551234567", internationalNumber("(555) 123-4567", country("US")))
    }

    @Test
    fun aNumberWithItsCodeKeepsIt() {
        val germany = country("DE")
        assertEquals("+436641234567", internationalNumber("+43 664 1234567", germany))
        assertEquals("+436641234567", internationalNumber("0043 664 1234567", germany))
        assertEquals("+491512345678", internationalNumber("+49 (0)151 2345678", germany))
        assertEquals("AT", countryOf("+43 664", germany)?.region)
        assertEquals("CA", countryOf("+1 416", country("CA"))?.region)
        assertEquals("US", countryOf("+1 416", germany)?.region)
        assertNull(countryOf("0151", germany))
        assertNull(countryOf("+", germany))
        // Another country picked takes the place of the code typed.
        assertEquals("6641234567", withoutCallingCode("+43 664 1234567"))
        assertEquals("0151 234", withoutCallingCode("0151 234"))
        assertEquals("ada", internationalNumber("ada", germany))
    }
}
