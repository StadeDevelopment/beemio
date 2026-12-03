package dev.stade.beemio.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

private const val BEEMIO_SHIELD_PATH =
    "M46 2.29 L8 24 V45 C8 68 26 86 50 100 C74 86 92 68 92 45 V24 L54 2.29 V66.69 L70 50.69 L75.66 56.34 " +
        "L50 82 L24.34 56.34 L30 50.69 L46 66.69 Z"

private const val STADE_SHIELD_PATH =
    "M49.86,0.00L92.29,24.49L92.20,42.06L91.36,49.16L50.14,25.33L39.58,31.31L88.74,59.91L87.15,64.30" +
        "L84.16,70.00L80.23,75.70L76.12,80.47L71.07,85.33L64.44,90.65L50.14,99.91L43.04,95.89L33.69,89.44" +
        "L27.06,83.93L21.07,77.76L16.59,71.78L13.32,65.98L10.42,58.60L8.83,51.68L50.33,75.70L54.25,72.99" +
        "L58.46,68.22L7.62,38.60L7.90,24.21L49.86,0.00Z"

private fun markOf(name: String, pathData: String, viewport: Float): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = viewport,
        viewportHeight = viewport
    ).addPath(
        pathData = PathParser().parsePathString(pathData).toNodes(),
        fill = SolidColor(Color.Black)
    ).build()

val BeemioMark: ImageVector by lazy { markOf("BeemioMark", BEEMIO_SHIELD_PATH, 100f) }

val StadeMark: ImageVector by lazy { markOf("StadeMark", STADE_SHIELD_PATH, 100f) }
