package de.hohlbein.agenteverywhere.shared.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.BridgeStatus
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.SessionKind
import de.hohlbein.agenteverywhere.shared.StatusKind
import de.hohlbein.agenteverywhere.shared.VpnStatus

// Same paths as the vector drawables in shared/androidMain and design/agent-everywhere.
object AeIcons {
    private const val STROKE = 1.75f

    private fun icon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply(block).build()

    private fun ImageVector.Builder.stroke(data: String) {
        addPath(
            pathData = addPathNodes(data),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = STROKE,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }

    private fun ImageVector.Builder.fill(data: String) {
        addPath(
            pathData = addPathNodes(data),
            fill = SolidColor(Color.Black),
        )
    }

    val SessionGeneral: ImageVector by lazy {
        icon("SessionGeneral") {
            stroke("M4 6.5A2.5 2.5 0 0 1 6.5 4h11A2.5 2.5 0 0 1 20 6.5v6A2.5 2.5 0 0 1 17.5 15H11l-4.5 3.5V15h-.5A2 2 0 0 1 4 13z")
            fill("M8 9.5a1 1 0 1 0 2 0a1 1 0 1 0 -2 0z")
            fill("M11 9.5a1 1 0 1 0 2 0a1 1 0 1 0 -2 0z")
            fill("M14 9.5a1 1 0 1 0 2 0a1 1 0 1 0 -2 0z")
        }
    }

    val SessionDecision: ImageVector by lazy {
        icon("SessionDecision") {
            stroke("M12 21V4")
            stroke("M12 7h5l2 2-2 2h-5")
            stroke("M12 15H7l-2-2 2-2h5")
        }
    }

    val SessionWork: ImageVector by lazy {
        icon("SessionWork") {
            stroke("M6 7h12a2.5 2.5 0 0 1 2.5 2.5v7.5a2.5 2.5 0 0 1 -2.5 2.5h-12a2.5 2.5 0 0 1 -2.5 -2.5v-7.5a2.5 2.5 0 0 1 2.5 -2.5z")
            stroke("M9 7V5.5A1.5 1.5 0 0 1 10.5 4h3A1.5 1.5 0 0 1 15 5.5V7")
            stroke("M3.5 12.5h17")
            stroke("M12 11.5v2")
        }
    }

    val SessionFactory: ImageVector by lazy {
        icon("SessionFactory") {
            stroke("M2 20a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2V8l-7 5V8l-7 5V4a2 2 0 0 0 -2 -2H4a2 2 0 0 0 -2 2z")
            stroke("M17 8V3.5")
            fill("M15.8 3a1.2 1.2 0 1 0 2.4 0a1.2 1.2 0 1 0 -2.4 0z")
            fill("M7.9 17a1.1 1.1 0 1 0 2.2 0a1.1 1.1 0 1 0 -2.2 0z")
            fill("M12.9 17a1.1 1.1 0 1 0 2.2 0a1.1 1.1 0 1 0 -2.2 0z")
            stroke("M10.5 20h2.5")
        }
    }

    val Page: ImageVector by lazy {
        icon("Page") {
            stroke("M7 3h7l4 4v14H7z")
            stroke("M14 3v4h4")
            stroke("M10 12h5")
            stroke("M10 16h5")
        }
    }

    val Overflow: ImageVector by lazy {
        icon("Overflow") {
            fill("M10.5 6a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0 -3 0z")
            fill("M10.5 12a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0 -3 0z")
            fill("M10.5 18a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0 -3 0z")
        }
    }

    val Bridge: ImageVector by lazy {
        icon("Bridge") {
            stroke("M2.5,9H21.5M5,9C5,13.6 8,16 12,16S19,13.6 19,9M5,9V16.5M19,9V16.5")
        }
    }

    val BridgeChecking: ImageVector by lazy {
        icon("BridgeChecking") {
            stroke("M5,9C5,13.6 8,16 12,16S19,13.6 19,9M5,9V16.5M19,9V16.5M2.5,9H6M10,9H14M18,9H21.5")
        }
    }

    val BridgeOffline: ImageVector by lazy {
        icon("BridgeOffline") {
            stroke("M2.5,9H21.5M5,9C5,13.6 8,16 12,16S19,13.6 19,9M5,9V16.5M19,9V16.5M4.2,19.8L19.8,4.2")
        }
    }

    val Vpn: ImageVector by lazy {
        icon("Vpn") {
            stroke("M12,3.2L19,5.8V11.2C19,15.6 16,19 12,20.8C8,19 5,15.6 5,11.2V5.8Z")
        }
    }

    val VpnOffline: ImageVector by lazy {
        icon("VpnOffline") {
            stroke("M12,3.2L19,5.8V11.2C19,15.6 16,19 12,20.8C8,19 5,15.6 5,11.2V5.8ZM4.2,19.8L19.8,4.2")
        }
    }

    fun session(kind: SessionKind): ImageVector = when (kind) {
        SessionKind.GENERAL -> SessionGeneral
        SessionKind.DECISION -> SessionDecision
        SessionKind.WORK -> SessionWork
        SessionKind.FACTORY -> SessionFactory
    }

    fun status(kind: StatusKind, status: ConnectionStatus): ImageVector = when (kind) {
        StatusKind.BRIDGE -> when (status.bridge) {
            BridgeStatus.CONNECTED -> Bridge
            BridgeStatus.CHECKING -> BridgeChecking
            BridgeStatus.OFFLINE -> BridgeOffline
        }
        StatusKind.VPN -> when (status.vpn) {
            VpnStatus.CONNECTED -> Vpn
            VpnStatus.OFFLINE -> VpnOffline
        }
    }
}
