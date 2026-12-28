package com.alforjadigital.ultimatemaps.core.data

import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.geo.io.PathKind
import com.alforjadigital.ultimatemaps.core.geo.io.TrackPoint

/** [color] is ARGB; [icon] is a symbolic name resolved by the UI. Both are optional. */
data class Place(
    val id: Long,
    val name: String,
    val point: LatLon,
    val notes: String? = null,
    val icon: String? = null,
    val color: Int? = null,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
)

data class PlaceList(
    val id: Long,
    val name: String,
    val color: Int? = null,
    val icon: String? = null,
    val notes: String? = null,
    val placeCount: Int = 0,
)

data class TrackInfo(
    val id: Long,
    val name: String,
    val kind: PathKind,
    val notes: String? = null,
    val color: Int? = null,
    val pointCount: Int = 0,
    val createdAt: Long = 0,
)

class Track(val info: TrackInfo, val segments: List<List<TrackPoint>>)

/** Result of [PlacesRepository.addPlaceIfNew]. */
data class AddResult(val id: Long, val created: Boolean)

/** Fixed personal places that are not part of any list: the user's Home and Work and the parked car. */
enum class SpecialSlot { HOME, WORK, PARKING }

/** The place stored in a [SpecialSlot]. [savedAt] is epoch milliseconds. */
data class SpecialPlace(val slot: SpecialSlot, val name: String, val point: LatLon, val savedAt: Long = 0)
