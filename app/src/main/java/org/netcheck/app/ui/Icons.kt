package org.netcheck.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** Outline icons from docs/mockup, 24 x 24. */
object Icons {
    private fun icon(name: String, path: String, width: Float = 1.8f) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString(path).toNodes(), stroke = SolidColor(Color.Black), strokeLineWidth = width,
        strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
    ).build()

    val Menu by lazy { icon("Menu", "M4 7h16M4 12h16M4 17h16") }
    val Back by lazy { icon("Back", "M19 12H5M11 6l-6 6 6 6") }
    val Stop by lazy { icon("Stop", "M7 7h10v10H7z") }
    val More by lazy { icon("More", "M12 5.5v.01M12 12v.01M12 18.5v.01", 3f) }
    val Search by lazy { icon("Search", "M11 4a7 7 0 1 0 0 14a7 7 0 0 0 0-14M16.5 16.5L21 21") }
    val Alert by lazy { icon("Alert", "M12 4L2.8 20h18.4zM12 10v4.5M12 17.2v.01") }
    val Shield by lazy { icon("Shield", "M12 3l8 3v6c0 4.5-3.2 7.6-8 9c-4.8-1.4-8-4.5-8-9V6z") }
    val Globe by lazy { icon("Globe", "M12 3a9 9 0 1 0 0 18a9 9 0 0 0 0-18M3 12h18M12 3c5 5 5 13 0 18M12 3c-5 5-5 13 0 18") }
    val List by lazy { icon("List", "M4 6h16M4 12h16M4 18h10") }
    val Grid by lazy { icon("Grid", "M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4zM14 14h6v6h-6z") }
    val Tune by lazy { icon("Tune", "M4 7h9M17 7h3M15 5v4M4 17h3M11 17h9M9 15v4") }
    val Save by lazy { icon("Save", "M12 4v11M7 11l5 5 5-5M5 20h14") }
    val Unlocked by lazy { icon("Unlocked", "M6 11h12v9H6zM9 11V7a3.5 3.5 0 0 1 6.8-1") }
    val Locked by lazy { icon("Locked", "M6 11h12v9H6zM8.5 11V8a3.5 3.5 0 0 1 7 0v3") }
    private const val WIFI = "M3 9.5a13 13 0 0 1 18 0M6 13a8.5 8.5 0 0 1 12 0M9 16.5a4.2 4.2 0 0 1 6 0M12 20v.01"
    private const val MOBILE = "M5 19v-3M10 19v-7M15 19V8M20 19V4"
    private const val SLASH = "M4 3l17 18"
    val Wifi by lazy { icon("Wifi", WIFI) }
    val WifiOff by lazy { icon("WifiOff", WIFI + SLASH) }
    val Mobile by lazy { icon("Mobile", MOBILE) }
    val MobileOff by lazy { icon("MobileOff", MOBILE + SLASH) }
    val Home by lazy { icon("Home", "M4 11l8-7 8 7v9H4z") }
    val Chevron by lazy { icon("Chevron", "M9 6l6 6-6 6") }
    val Eye by lazy { icon("Eye", "M2 12c5-8 15-8 20 0c-5 8-15 8-20 0M12 9a3 3 0 1 0 0 6a3 3 0 0 0 0-6") }
    val Phone by lazy { icon("Phone", "M6 3h3l2 5-2.5 1.5a11 11 0 0 0 6 6L16 13l5 2v3a3 3 0 0 1-3 3C10 21 3 14 3 6a3 3 0 0 1 3-3z") }
    val Trash by lazy { icon("Trash", "M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13M10 11v5M14 11v5") }
    val Check by lazy { icon("Check", "M5 12.5l4.5 4.5L19 7.5") }
    val Play by lazy { icon("Play", "M8 5l11 7-11 7z") }
}
