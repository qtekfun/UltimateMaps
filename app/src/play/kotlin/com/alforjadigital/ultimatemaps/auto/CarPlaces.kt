package com.alforjadigital.ultimatemaps.auto

import com.alforjadigital.ultimatemaps.core.data.SpecialSlot
import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.places.PlacesService

/** A place the driver can go to with one tap. [slot] is Home or Work; null for a saved place. */
data class CarPlace(val name: String, val point: LatLon, val slot: SpecialSlot? = null)

object CarPlaces {
    /** Home and Work first, then the saved places (the nearest first when the position is known), at most [limit]. Blocking. */
    fun load(service: PlacesService, near: LatLon?, limit: Int): List<CarPlace> {
        val special = listOf(SpecialSlot.HOME, SpecialSlot.WORK).mapNotNull { slot ->
            service.special(slot)?.let { CarPlace(it.name, it.point, slot) }
        }
        val saved = service.rows(listId = null, query = null, near = near, byDistance = near != null).map { CarPlace(it.place.name, it.place.point) }
        return (special + saved).distinctBy { it.point }.take(limit.coerceAtLeast(0))
    }
}
