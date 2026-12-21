package de.hohlbein.agenteverywhere.car

import android.content.Context
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.Header
import androidx.car.app.model.Row
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.StatusKind
import de.hohlbein.agenteverywhere.shared.StatusTone
import de.hohlbein.agenteverywhere.shared.statusIconRes
import de.hohlbein.agenteverywhere.shared.statusTone

fun statusTint(kind: StatusKind, status: ConnectionStatus): CarColor =
    when (statusTone(kind, status)) {
        StatusTone.SUCCESS -> CarTheme.success
        StatusTone.WARNING -> CarTheme.warning
        StatusTone.DANGER -> CarTheme.danger
    }

// Header end actions in the car host do not carry two labelled indicators; offline text
// goes into a status row at the top of the list instead.
fun statusHeader(
    title: String,
    status: ConnectionStatus,
    context: Context?,
    canGoBack: Boolean = false,
): Header {
    val builder = Header.Builder()
    if (title.isNotBlank()) {
        builder.setTitle(title)
    }
    if (title.isBlank() || canGoBack) {
        // Header needs a title or a start action; a blank session title keeps both the
        // header title and the placeholder empty. The host adds no start action on its
        // own, so a pushed screen sets BACK explicitly to keep the button visible.
        builder.setStartHeaderAction(Action.BACK)
    }
    if (context != null) {
        StatusKind.entries.forEach { kind ->
            builder.addEndHeaderAction(
                Action.Builder()
                    .setIcon(CarTheme.icon(context, statusIconRes(kind, status), statusTint(kind, status)))
                    .build(),
            )
        }
    }
    return builder.build()
}

fun statusRows(status: ConnectionStatus): List<Row> =
    status.offlineLabels.map { Row.Builder().setTitle(it).build() }
