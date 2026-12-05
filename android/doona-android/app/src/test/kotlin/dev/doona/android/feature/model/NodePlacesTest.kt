package dev.doona.android.feature.model

import dev.doona.android.designsystem.rv.RvPlace
import dev.doona.android.feature.model.RvCity
import org.junit.Assert.assertEquals
import org.junit.Test

class NodePlacesTest {
    private val places = CoreNodePlaces

    @Test
    fun anUnknownNameIsOtherWithItsWholeNameAsTheShortOne() {
        for (name in listOf("anonymous", "my node", "高速节点", "", "🇦🇶 01", "Premium PM 8am to 5pm")) {
            assertEquals(name, NodePlace(RvPlace.Other, null, name), places.of(name))
            assertEquals(RvPlace.Other, places.placeOf(name))
        }
    }

    @Test
    fun everyPlaceMapsFromItsCodeAndEveryCityFromItsName() {
        for (place in RvPlace.entries.filter { it.mapped }) {
            assertEquals(place, places.of("${place.name} 01").place)
            assertEquals("${place.name} 01", places.of("${place.name}-01").short)
        }
        for (city in RvCity.entries) {
            val placed = places.of("${city.en} 03 IPLC")
            assertEquals(city.en, city, placed.city)
            assertEquals(city.place, placed.place)
            assertEquals("${city.place.name} 03", placed.short)
        }
    }

    @Test
    fun cityCodesNeedTheirContextAndAFlagThatComesFirstWins() {
        assertEquals(RvCity.Tokyo, places.of("Japan NRT").city)
        assertEquals(RvCity.Osaka, places.of("🇯🇵 osaka tokyo").city)
        assertEquals(RvCity.Melbourne, places.of("🇦🇺 MEL").city)
        assertEquals(RvCity.Dallas, places.of("US 🇩🇪 Dallas").city)
        assertEquals(RvPlace.US, places.of("🇺🇸 Japan").place)
        assertEquals(RvPlace.HK, places.of("🇭🇰🇺🇸").place)
        assertEquals(null, places.of("CN via Tokyo").city)
        assertEquals(RvPlace.CN, places.of("CN via Tokyo").place)
    }
}
