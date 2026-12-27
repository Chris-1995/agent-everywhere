package de.hohlbein.agenteverywhere.shared.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.DesignTokens

object AeDeleteDialogStyle {
    val shape: RoundedCornerShape = RoundedCornerShape(DesignTokens.Radius.Large.dp)
    val buttonShape: RoundedCornerShape = RoundedCornerShape(DesignTokens.Radius.Small.dp)
    val maxWidth: Dp = 480.dp
    val horizontalInset: Dp = DesignTokens.Spacing.Space4.dp
    val padding: Dp = DesignTokens.Spacing.Space6.dp
    val buttonSpacing: Dp = DesignTokens.Spacing.Space3.dp
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AeDeleteSessionDialog(
    sessionTitle: String,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    BasicAlertDialog(onDismissRequest = onCancel) {
        Box(modifier = Modifier.padding(horizontal = AeDeleteDialogStyle.horizontalInset)) {
            Surface(
                modifier = Modifier
                    .widthIn(max = AeDeleteDialogStyle.maxWidth)
                    .fillMaxWidth()
                    .testTag("delete_dialog"),
                shape = AeDeleteDialogStyle.shape,
                color = AeTheme.colors.surfaceRaised,
                contentColor = AeTheme.colors.ink,
                tonalElevation = 0.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(AeDeleteDialogStyle.padding),
                    verticalArrangement = Arrangement.spacedBy(
                        DesignTokens.Spacing.Space3.dp,
                    ),
                ) {
                    Text(
                        "Remove from list?",
                        modifier = Modifier.fillMaxWidth().testTag("delete_title"),
                        style = AeTheme.type.title,
                        color = AeTheme.colors.ink,
                    )
                    Text(
                        if (sessionTitle.isBlank()) {
                            "This chat will be removed from this device's list. The session stays on the server."
                        } else {
                            "\"$sessionTitle\" will be removed from this device's list. The session stays on the server."
                        },
                        modifier = Modifier.fillMaxWidth().testTag("delete_body"),
                        style = AeTheme.type.body,
                        color = AeTheme.colors.inkMuted,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(
                            AeDeleteDialogStyle.buttonSpacing,
                        ),
                    ) {
                        OutlinedButton(
                            onClick = onCancel,
                            modifier = Modifier.weight(1f).testTag("delete_cancel"),
                            shape = AeDeleteDialogStyle.buttonShape,
                            contentPadding = PaddingValues(
                                horizontal = DesignTokens.Spacing.Space4.dp,
                                vertical = DesignTokens.Spacing.Space2.dp,
                            ),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = AeTheme.colors.ink,
                            ),
                        ) {
                            Text("Cancel", style = AeTheme.type.label)
                        }
                        Button(
                            onClick = onConfirm,
                            modifier = Modifier.weight(1f).testTag("delete_confirm"),
                            shape = AeDeleteDialogStyle.buttonShape,
                            contentPadding = PaddingValues(
                                horizontal = DesignTokens.Spacing.Space4.dp,
                                vertical = DesignTokens.Spacing.Space2.dp,
                            ),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AeTheme.colors.dangerSoft,
                                contentColor = AeTheme.colors.danger,
                            ),
                        ) {
                            Text("Remove", style = AeTheme.type.label)
                        }
                    }
                }
            }
        }
    }
}
