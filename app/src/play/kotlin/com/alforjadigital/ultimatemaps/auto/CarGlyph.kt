package com.alforjadigital.ultimatemaps.auto

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** The icons of the car's own buttons, in the same 48-unit stroke style as the phone's maneuvers. */
enum class CarGlyph(private vararg val paths: String) {
    SEARCH("M21 9a12 12 0 1 0 0 24a12 12 0 1 0 0-24Z", "M30 30L40 40"),
    ZOOM_IN("M24 10V38", "M10 24H38"),
    ZOOM_OUT("M10 24H38"),
    RECENTER("M24 14a10 10 0 1 0 0 20a10 10 0 1 0 0-20Z", "M24 6V14", "M24 34V42", "M6 24H14", "M34 24H42"),
    ;

    val vector: ImageVector by lazy {
        val b = ImageVector.Builder("car_${name.lowercase()}", 48.dp, 48.dp, 48f, 48f)
        paths.forEach {
            b.addPath(
                pathData = PathParser().parsePathString(it).toNodes(),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 4.5f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
        b.build()
    }
}
