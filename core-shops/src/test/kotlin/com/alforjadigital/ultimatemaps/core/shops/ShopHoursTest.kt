package com.alforjadigital.ultimatemaps.core.shops

import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.search.HoursSource
import com.alforjadigital.ultimatemaps.core.search.PlaceExtras
import com.alforjadigital.ultimatemaps.core.search.SearchResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** `sample.bin` is written by scripts/build-shops.py: two Dia one kilometre apart and a Mercadona next to the first. */
class ShopHoursTest {
    private fun sample() = javaClass.getResourceAsStream("/shops/sample.bin")!!.readBytes()
    private val data = ShopFile.parse(sample())
    private fun hours(today: Long = 20_800) = ShopHours({ data }, { today })
    private fun place(name: String, lat: Double = 40.0003, osm: String? = null) =
        SearchResult(name, LatLon(lat, -3.7), extras = PlaceExtras(phone = "123456", openingHours = osm))

    @Test fun `reads what the converter writes`() {
        assertEquals(3, data.size)
        assertEquals(listOf("Dia", "Mercadona"), data.brands)
        assertEquals(1_797_000_000L, data.generatedAtEpochSeconds)
    }

    @Test fun `a damaged or cut file is rejected`() {
        val bytes = sample()
        assertFailsWith<ShopFileException> { ShopFile.parse(bytes.copyOf(bytes.size - 5)) }
        assertFailsWith<ShopFileException> { ShopFile.parse(bytes.also { it[20] = (it[20] + 1).toByte() }) }
    }

    @Test fun `the nearest shop of the chain gives its hours and says where they come from`() {
        val r = hours().enrich(place("Supermercado DÍA", osm = "Mo-Su 10:00-22:00"))
        assertEquals("Mo-Sa 09:00-21:30; Su 09:00-15:00", r.extras!!.openingHours)
        assertEquals(HoursSource("Dia", 20_799), r.extras!!.hoursSource)
        assertEquals("123456", r.extras!!.phone, "the rest of the place is kept")
    }

    @Test fun `far from every shop of the chain the map keeps the word`() {
        val r = hours().enrich(place("Dia", lat = 40.005, osm = "24/7"))
        assertEquals("24/7", r.extras!!.openingHours)
        assertNull(r.extras!!.hoursSource)
    }

    @Test fun `old hours of the chain only fill a gap`() {
        val later = 20_799L + ShopHours.FRESH_DAYS + 1
        assertEquals("24/7", hours(later).enrich(place("Mercadona", osm = "24/7")).extras!!.openingHours)
        assertEquals("Mo-Sa 09:00-21:30", hours(later).enrich(place("Mercadona")).extras!!.openingHours)
    }

    @Test fun `only the shop itself takes the name of the chain`() {
        val brands = listOf("Ahorramas", "Dia", "Lidl")
        fun brand(name: String) = ShopHours.brandOf(name, brands).let { if (it < 0) null else brands[it] }
        for (n in listOf("DIA", "Día", "Dia Market", "La Plaza de DIA", "Supermercados Dia", "Dia & Go", "Maxi Dia")) assertEquals("Dia", brand(n), n)
        for (n in listOf("Lidl", "LIDL Getafe", "Supermercado Lidl")) assertEquals("Lidl", brand(n), n)
        for (n in listOf("Ahorramas", "Ahorramás", "Ahorra Más")) assertEquals("Ahorramas", brand(n), n)
        for (n in listOf("Bar del Día", "Farmacia 24h día", "Parking Lidl", "Centro de Día", "", "Supermercado")) assertNull(brand(n), n)
    }
}
