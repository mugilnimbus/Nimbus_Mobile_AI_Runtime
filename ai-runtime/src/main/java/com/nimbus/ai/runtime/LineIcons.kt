package com.nimbus.ai.runtime

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** One set of thin line icons, drawn on a grid of 24. */
internal object LineIcons {
    val Text = line("M4.5 7.5V5h15v2.5M12 5v14M9 19h6")
    val Image = line("M6 4h12a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2zM4.5 17l5-5 7.5 7.5M13.5 16l2.5-2.5 3.5 3.5M15.5 8.5h.01")
    val Sound = line("M4 10.5v3M8 7.5v9M12 4v16M16 7.5v9M20 10.5v3")
    val Search = line("M10.5 4a6.5 6.5 0 1 0 0 13a6.5 6.5 0 1 0 0-13zM20 20l-4.8-4.8")
    val Chat = line("M6 5h12a2.5 2.5 0 0 1 2.5 2.5v6A2.5 2.5 0 0 1 18 16h-5.5L8 20v-4H6a2.5 2.5 0 0 1-2.5-2.5v-6A2.5 2.5 0 0 1 6 5z")
    val Home = line("M4 11l8-7 8 7v7.5a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 4 18.5zM9.5 20v-6h5v6")
    val Apps = line("M5 4h4a1 1 0 0 1 1 1v4a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1zM15 4h4a1 1 0 0 1 1 1v4a1 1 0 0 1-1 1h-4a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1zM5 14h4a1 1 0 0 1 1 1v4a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1v-4a1 1 0 0 1 1-1zM15 14h4a1 1 0 0 1 1 1v4a1 1 0 0 1-1 1h-4a1 1 0 0 1-1-1v-4a1 1 0 0 1 1-1z")
    val Models = line("M12 3.5l8.5 4.5-8.5 4.5L3.5 8zM3.5 12l8.5 4.5 8.5-4.5M3.5 16l8.5 4.5 8.5-4.5")
    val Settings = line("M4 7h9.5M18.5 7H20M13.5 7a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0zM4 17h1.5M10.5 17H20M5.5 17a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0z")
    val Power = line("M12 3.5V11M7 6.5a8 8 0 1 0 10 0")
    val Memory = line("M8 6.5h8A1.5 1.5 0 0 1 17.5 8v8a1.5 1.5 0 0 1-1.5 1.5H8A1.5 1.5 0 0 1 6.5 16V8A1.5 1.5 0 0 1 8 6.5zM10 3v3.5M14 3v3.5M10 17.5V21M14 17.5V21M3 10h3.5M3 14h3.5M17.5 10H21M17.5 14H21")
    val Heat = line("M10 14V5.5a2 2 0 0 1 4 0V14a4 4 0 1 1-4 0zM12 9.5V17")
    val Speed = line("M5 18.5a9 9 0 1 1 14 0M12 14l4-5")
    val Clock = line("M12 4a8 8 0 1 0 0 16a8 8 0 1 0 0-16zM12 8v4l3 2")
    val Length = line("M4 6h16M4 12h16M4 18h9")
    val Roll = line("M4.5 11a7.8 7.8 0 0 1 13.5-4l2 2M20 4.5V9h-4.5M19.5 13a7.8 7.8 0 0 1-13.5 4l-2-2M4 19.5V15h4.5")
    val Bolt = line("M13 3.5L5.5 13.5H11L10 20.5l8-10.5h-5.5z")
    val Moon = line("M20 14.5A8.5 8.5 0 1 1 9.5 4a7 7 0 0 0 10.5 10.5z")
    val Colour = line("M12 3.5s6 6 6 10.5a6 6 0 0 1-12 0c0-4.5 6-10.5 6-10.5z")
    val Bell = line("M6.5 10a5.5 5.5 0 0 1 11 0c0 5 2 6.5 2 6.5h-15s2-1.5 2-6.5zM10.5 20h3")
    val Shield = line("M12 3.5l7 2.8v5.2c0 4.3-2.8 7.5-7 9-4.2-1.5-7-4.7-7-9V6.3zM9 12l2.2 2.2L15.3 10")
    val Info = line("M12 4a8 8 0 1 0 0 16a8 8 0 1 0 0-16zM12 11.5V16M12 8.3h.01")
    val Check = line("M5 12.5l4.5 4.5L19 7.5")
    val Close = line("M6.5 6.5l11 11M17.5 6.5l-11 11")
    val Add = line("M12 5v14M5 12h14")
    val Back = line("M15 5l-7 7 7 7")
    val Next = line("M9.5 6l6 6-6 6")
    val Down = line("M6 9.5l6 6 6-6")
    val Up = line("M6 14.5l6-6 6 6")
    val Remove = line("M4.5 7h15M9 7V4.5h6V7M6.5 7l1 13h9l1-13M10.5 11v5M13.5 11v5")
    val Download = line("M12 4v11.5M7 10.5l5 5 5-5M5 20h14")
    val Alert = line("M12 4.5L3 19.5h18zM12 10v4M12 16.8h.01")
    val Restore = line("M4.5 4.5V9H9M4.7 9a8 8 0 1 1-.7 4")
    val Think = line("M12 3.5l2 6.5 6.5 2-6.5 2-2 6.5-2-6.5L3.5 12 10 10z")
    val Stop = line("M8 7h8a1 1 0 0 1 1 1v8a1 1 0 0 1-1 1H8a1 1 0 0 1-1-1V8a1 1 0 0 1 1-1z")
    val Send = line("M12 19V5.5M6 11.5l6-6 6 6")

    private fun line(path: String): ImageVector = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(addPathNodes(path), fill = null, stroke = SolidColor(Color.Black), strokeLineWidth = 1.5f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
        .build()
}
