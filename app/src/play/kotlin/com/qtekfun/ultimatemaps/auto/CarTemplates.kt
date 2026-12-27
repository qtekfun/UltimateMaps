package com.qtekfun.ultimatemaps.auto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.car.app.model.Alert
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarText
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.LaneDirection as CarLaneDirection
import androidx.car.app.navigation.model.Lane as CarLane
import androidx.car.app.navigation.model.Maneuver as CarManeuver
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import com.qtekfun.ultimatemaps.R
import com.qtekfun.ultimatemaps.cameras.cameraAlertTitle
import com.qtekfun.ultimatemaps.core.cameras.AlertBannerState
import com.qtekfun.ultimatemaps.core.routing.Lane
import com.qtekfun.ultimatemaps.core.routing.LaneDirection
import com.qtekfun.ultimatemaps.core.routing.Maneuver
import com.qtekfun.ultimatemaps.core.routing.TurnType
import com.qtekfun.ultimatemaps.core.voice.DistanceUnits
import com.qtekfun.ultimatemaps.nav.NavTexts
import com.qtekfun.ultimatemaps.route.RouteFormat
import com.qtekfun.ultimatemaps.ui.NavIcons
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** Turns [CarGuidance] into the pieces of the car library. The glyphs are the phone's own ([NavIcons]). */
class CarTemplates(private val context: Context, private val zone: () -> ZoneId = ZoneId::systemDefault) {
    private val turnIcons = HashMap<TurnType, CarIcon>()

    fun navigationInfo(g: CarGuidance): NavigationTemplate.NavigationInfo {
        noticeText(g.notice)?.let { return MessageInfo.Builder(context.getString(it)).build() }
        val step = g.maneuver
        val distance = g.toManeuver
        if (step == null || distance == null) return RoutingInfo.Builder().setLoading(true).build()
        val info = RoutingInfo.Builder().setCurrentStep(step(step, g.lanes), distance.toCar())
        g.following?.let { info.setNextStep(step(it, emptyList())) }
        return info.build()
    }

    fun travelEstimate(g: CarGuidance): TravelEstimate? {
        val remaining = g.remaining ?: return null
        if (g.arrivalMinute <= 0 || g.notice == CarNotice.ARRIVED) return null
        return estimate(remaining, g.arrivalMinute, g.remainingMinutes)
    }

    /** What the car may show elsewhere (instrument cluster, head-up display). */
    fun trip(g: CarGuidance): Trip {
        val step = g.maneuver
        val distance = g.toManeuver
        if (g.notice != null || step == null || distance == null || g.arrivalMinute <= 0) return Trip.Builder().setLoading(true).build()
        // The time to the maneuver itself is not known, so the estimate of the step carries only its distance.
        val toStep = TravelEstimate.Builder(distance.toCar(), at(g.arrivalMinute)).setRemainingTimeSeconds(TravelEstimate.REMAINING_TIME_UNKNOWN).build()
        return Trip.Builder().addStep(step(step, g.lanes), toStep).build()
    }

    fun noticeText(notice: CarNotice?): Int? = when (notice) {
        null -> null
        CarNotice.ARRIVED -> R.string.nav_arrived
        CarNotice.RECALCULATING -> R.string.nav_recalculating
        CarNotice.NO_SIGNAL -> R.string.nav_waiting_gps
        CarNotice.LOCATION_OFF -> R.string.nav_problem_gps_off
        CarNotice.NO_PERMISSION -> R.string.nav_problem_permission
    }

    /** A camera ahead: what it is, how far and its limit. */
    fun alert(id: Int, a: AlertBannerState, units: DistanceUnits): Alert {
        val text = listOfNotNull(RouteFormat.distance(a.distanceMeters.toDouble(), Locale.getDefault(), units), a.limitKmh?.let { "$it km/h" }).joinToString(" · ")
        return Alert.Builder(id, CarText.create(context.getString(cameraAlertTitle(a.category))), ALERT_MILLIS).setSubtitle(CarText.create(text)).build()
    }

    fun voiceIcon(on: Boolean): CarIcon = icon(NavIcons.speaker(muted = !on))

    fun glyph(glyph: CarGlyph): CarIcon = icon(glyph.vector)

    private fun estimate(distance: CarDistance, arrivalMinute: Long, minutes: Long) =
        TravelEstimate.Builder(distance.toCar(), at(arrivalMinute)).setRemainingTimeSeconds(minutes * 60).build()

    private fun at(epochMinute: Long) = Instant.ofEpochSecond(epochMinute * 60).atZone(zone())

    private fun step(m: Maneuver, lanes: List<Lane>): Step {
        val step = Step.Builder(NavTexts.instruction(context.resources, m)).setManeuver(maneuver(m))
        m.streetName?.takeIf { it.isNotBlank() }?.let(step::setRoad)
        if (lanes.isNotEmpty()) {
            lanes.forEach { step.addLane(lane(it)) }
            step.setLanesImage(CarIcon.Builder(IconCompat.createWithBitmap(lanesBitmap(lanes))).build())
        }
        return step.build()
    }

    private fun maneuver(m: Maneuver): CarManeuver {
        val exit = m.roundaboutExit?.takeIf { it > 0 && m.type == TurnType.ROUNDABOUT_ENTER }
        val b = CarManeuver.Builder(maneuverType(m.type, exit != null)).setIcon(turnIcons.getOrPut(m.type) { icon(NavIcons.turn(m.type)) })
        exit?.let(b::setRoundaboutExitNumber)
        return b.build()
    }

    private fun lane(lane: Lane): CarLane {
        val b = CarLane.Builder()
        lane.directions.forEach { b.addDirection(CarLaneDirection.create(laneShape(it), lane.recommended)) }
        return b.build()
    }

    private fun icon(vector: ImageVector): CarIcon {
        val bitmap = createBitmap(ICON_PX, ICON_PX)
        draw(vector, Canvas(bitmap), 0f, ICON_PX / vector.viewportWidth, OPAQUE)
        return CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).setTint(CarColor.DEFAULT).build()
    }

    /** One arrow (or fork) per lane, left to right; the lanes that do not lead into the route are faint. */
    private fun lanesBitmap(lanes: List<Lane>): Bitmap {
        val bitmap = createBitmap(lanes.size * LANE_PX, LANE_PX)
        val canvas = Canvas(bitmap)
        lanes.forEachIndexed { i, lane ->
            for (d in lane.directions) {
                val glyph = NavIcons.lane(d)
                draw(glyph, canvas, i * LANE_PX.toFloat(), LANE_PX / glyph.viewportWidth, if (lane.recommended) OPAQUE else FAINT)
            }
        }
        return bitmap
    }

    private fun draw(vector: ImageVector, canvas: Canvas, left: Float, scale: Float, alpha: Int) {
        canvas.save()
        canvas.translate(left, 0f)
        canvas.scale(scale, scale)
        drawGroup(vector.root, canvas, alpha)
        canvas.restore()
    }

    private fun drawGroup(group: VectorGroup, canvas: Canvas, alpha: Int) {
        canvas.save()
        canvas.scale(group.scaleX, group.scaleY, group.pivotX, group.pivotY) // the left glyphs are the right ones mirrored
        for (node in group) {
            when (node) {
                is VectorGroup -> drawGroup(node, canvas, alpha)
                is VectorPath -> {
                    val path = node.pathData.toPath().asAndroidPath()
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        this.alpha = alpha
                        strokeWidth = node.strokeLineWidth
                        strokeCap = Paint.Cap.ROUND
                        strokeJoin = Paint.Join.ROUND
                        style = if (node.fill != null) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
                    }
                    canvas.drawPath(path, paint)
                }
            }
        }
        canvas.restore()
    }

    companion object {
        /** What the car library recommends for a navigation alert. */
        private const val ALERT_MILLIS = 10_000L
        private const val ICON_PX = 128
        private const val LANE_PX = 88
        private const val OPAQUE = 255
        private const val FAINT = 90

        /**
         * The kind the car's own displays use; the main screen shows our icon. Roundabouts are the counter-clockwise ones of
         * right-hand traffic, like the glyphs of the phone.
         */
        fun maneuverType(type: TurnType, hasExit: Boolean = false): Int = when (type) {
            TurnType.DEPART -> CarManeuver.TYPE_DEPART
            TurnType.STRAIGHT -> CarManeuver.TYPE_STRAIGHT
            TurnType.SLIGHT_RIGHT -> CarManeuver.TYPE_TURN_SLIGHT_RIGHT
            TurnType.RIGHT -> CarManeuver.TYPE_TURN_NORMAL_RIGHT
            TurnType.SHARP_RIGHT -> CarManeuver.TYPE_TURN_SHARP_RIGHT
            TurnType.SLIGHT_LEFT -> CarManeuver.TYPE_TURN_SLIGHT_LEFT
            TurnType.LEFT -> CarManeuver.TYPE_TURN_NORMAL_LEFT
            TurnType.SHARP_LEFT -> CarManeuver.TYPE_TURN_SHARP_LEFT
            TurnType.U_TURN_LEFT -> CarManeuver.TYPE_U_TURN_LEFT
            TurnType.U_TURN_RIGHT -> CarManeuver.TYPE_U_TURN_RIGHT
            TurnType.ROUNDABOUT_ENTER ->
                if (hasExit) CarManeuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW else CarManeuver.TYPE_ROUNDABOUT_ENTER_CCW
            TurnType.ROUNDABOUT_LEAVE -> CarManeuver.TYPE_ROUNDABOUT_EXIT_CCW
            TurnType.EXIT_LEFT -> CarManeuver.TYPE_OFF_RAMP_SLIGHT_LEFT
            TurnType.EXIT_RIGHT -> CarManeuver.TYPE_OFF_RAMP_SLIGHT_RIGHT
            TurnType.MERGE -> CarManeuver.TYPE_MERGE_SIDE_UNSPECIFIED
            TurnType.ARRIVE -> CarManeuver.TYPE_DESTINATION
            TurnType.ARRIVE_LEFT -> CarManeuver.TYPE_DESTINATION_LEFT
            TurnType.ARRIVE_RIGHT -> CarManeuver.TYPE_DESTINATION_RIGHT
        }

        fun laneShape(d: LaneDirection): Int = when (d) {
            LaneDirection.LEFT -> CarLaneDirection.SHAPE_NORMAL_LEFT
            LaneDirection.SLIGHT_LEFT, LaneDirection.MERGE_LEFT -> CarLaneDirection.SHAPE_SLIGHT_LEFT
            LaneDirection.SHARP_LEFT -> CarLaneDirection.SHAPE_SHARP_LEFT
            LaneDirection.THROUGH -> CarLaneDirection.SHAPE_STRAIGHT
            LaneDirection.RIGHT -> CarLaneDirection.SHAPE_NORMAL_RIGHT
            LaneDirection.SLIGHT_RIGHT, LaneDirection.MERGE_RIGHT -> CarLaneDirection.SHAPE_SLIGHT_RIGHT
            LaneDirection.SHARP_RIGHT -> CarLaneDirection.SHAPE_SHARP_RIGHT
            LaneDirection.U_TURN -> CarLaneDirection.SHAPE_U_TURN_LEFT
        }
    }
}

fun CarDistance.toCar(): Distance = Distance.create(
    value,
    when (unit) {
        CarUnit.METERS -> Distance.UNIT_METERS
        CarUnit.KILOMETERS -> Distance.UNIT_KILOMETERS
        CarUnit.KILOMETERS_P1 -> Distance.UNIT_KILOMETERS_P1
        CarUnit.FEET -> Distance.UNIT_FEET
        CarUnit.MILES -> Distance.UNIT_MILES
        CarUnit.MILES_P1 -> Distance.UNIT_MILES_P1
    },
)
