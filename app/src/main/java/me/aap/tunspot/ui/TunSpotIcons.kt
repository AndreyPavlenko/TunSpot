package me.aap.tunspot.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Consistent 24dp / 2dp-stroke vector icons to avoid unicode glyphs and icon-pack bloat. */
object TunSpotIcons {
    val ArrowUp: ImageVector by lazy {
        strokeIcon("ArrowUp") {
            moveTo(12f, 19f); verticalLineTo(5f)
            moveTo(6f, 11f); lineTo(12f, 5f); lineTo(18f, 11f)
        }
    }

    val ArrowDown: ImageVector by lazy {
        strokeIcon("ArrowDown") {
            moveTo(12f, 5f); verticalLineTo(19f)
            moveTo(6f, 13f); lineTo(12f, 19f); lineTo(18f, 13f)
        }
    }

    val OpenInNew: ImageVector by lazy {
        strokeIcon("OpenInNew") {
            moveTo(14f, 5f); horizontalLineTo(19f); verticalLineTo(10f)
            moveTo(10f, 14f); lineTo(19f, 5f)
            moveTo(19f, 14f); verticalLineTo(18f)
            curveTo(19f, 18.55f, 18.55f, 19f, 18f, 19f)
            horizontalLineTo(6f)
            curveTo(5.45f, 19f, 5f, 18.55f, 5f, 18f)
            verticalLineTo(6f)
            curveTo(5f, 5.45f, 5.45f, 5f, 6f, 5f)
            horizontalLineTo(10f)
        }
    }

    val Terminal: ImageVector by lazy {
        strokeIcon("Terminal") {
            moveTo(4f, 6f); horizontalLineTo(20f); verticalLineTo(18f); horizontalLineTo(4f); close()
            moveTo(8f, 10f); lineTo(11f, 12.5f); lineTo(8f, 15f)
            moveTo(13f, 15f); horizontalLineTo(16.5f)
        }
    }

    val Diagnostics: ImageVector by lazy {
        strokeIcon("Diagnostics") {
            moveTo(4f, 12f); horizontalLineTo(8f); lineTo(10.5f, 6.5f); lineTo(13.5f, 17.5f)
            lineTo(16f, 12f); horizontalLineTo(20f)
        }
    }

    val Copy: ImageVector by lazy {
        strokeIcon("Copy") {
            moveTo(9f, 9f); horizontalLineTo(19f); verticalLineTo(19f); horizontalLineTo(9f); close()
            moveTo(15f, 9f); verticalLineTo(6f); horizontalLineTo(5f); verticalLineTo(16f); horizontalLineTo(9f)
        }
    }

    val Share: ImageVector by lazy {
        strokeIcon("Share") {
            moveTo(12f, 15f); verticalLineTo(4f)
            moveTo(8f, 8f); lineTo(12f, 4f); lineTo(16f, 8f)
            moveTo(5f, 14f); verticalLineTo(19f); horizontalLineTo(19f); verticalLineTo(14f)
        }
    }

    val Clear: ImageVector by lazy {
        strokeIcon("Clear") {
            moveTo(5f, 7f); horizontalLineTo(19f)
            moveTo(9f, 7f); verticalLineTo(5f); horizontalLineTo(15f); verticalLineTo(7f)
            moveTo(7f, 7f); lineTo(8f, 19f); horizontalLineTo(16f); lineTo(17f, 7f)
        }
    }

    val Warning: ImageVector by lazy {
        strokeIcon("Warning") {
            moveTo(12f, 4f); lineTo(21f, 19f); horizontalLineTo(3f); close()
            moveTo(12f, 10f); verticalLineTo(13.5f)
            moveTo(12f, 16.5f); verticalLineTo(16.8f)
        }
    }

    val Play: ImageVector by lazy {
        ImageVector.Builder(
            name = "Play",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).path(fill = SolidColor(Color.Black)) {
            moveTo(7f, 5f); lineTo(19f, 12f); lineTo(7f, 19f); close()
        }.build()
    }

    val Stop: ImageVector by lazy {
        ImageVector.Builder(
            name = "Stop",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).path(fill = SolidColor(Color.Black)) {
            moveTo(6f, 6f); horizontalLineTo(18f); verticalLineTo(18f); horizontalLineTo(6f); close()
        }.build()
    }

    val Key: ImageVector by lazy {
        strokeIcon("Key") {
            moveTo(8.5f, 15.5f)
            arcTo(3.5f, 3.5f, 0f, true, true, 8.5f, 8.5f)
            arcTo(3.5f, 3.5f, 0f, true, true, 8.5f, 15.5f)
            moveTo(12f, 12f); horizontalLineTo(20f)
            moveTo(17f, 12f); verticalLineTo(15f)
            moveTo(20f, 12f); verticalLineTo(14.5f)
        }
    }

    val ChevronUp: ImageVector by lazy {
        strokeIcon("ChevronUp") {
            moveTo(6f, 15f); lineTo(12f, 9f); lineTo(18f, 15f)
        }
    }

    private fun strokeIcon(name: String, builder: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = builder,
        ).build()
}
