package de.hohlbein.agenteverywhere.shared.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.DesignTokens

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AeLinkChooserDialog(
    url: String,
    onDismiss: () -> Unit,
    onOpenInApp: () -> Unit,
    onOpenInBrowser: () -> Unit,
) {
    val shape = RoundedCornerShape(DesignTokens.Radius.Large.dp)
    val buttonShape = RoundedCornerShape(DesignTokens.Radius.Small.dp)
    BasicAlertDialog(onDismissRequest = onDismiss) {
        Box(modifier = Modifier.padding(horizontal = DesignTokens.Spacing.Space4.dp)) {
            Surface(
                modifier = Modifier
                    .widthIn(max = 480.dp)
                    .fillMaxWidth()
                    .testTag("link_chooser"),
                shape = shape,
                color = AeTheme.colors.surfaceRaised,
                contentColor = AeTheme.colors.ink,
                tonalElevation = 0.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(DesignTokens.Spacing.Space6.dp),
                    verticalArrangement = Arrangement.spacedBy(
                        DesignTokens.Spacing.Space3.dp,
                    ),
                ) {
                    Text(
                        "Open link",
                        style = AeTheme.type.title,
                        color = AeTheme.colors.ink,
                    )
                    Text(
                        url,
                        style = AeTheme.type.caption,
                        color = AeTheme.colors.inkMuted,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Button(
                        onClick = onOpenInBrowser,
                        modifier = Modifier.fillMaxWidth().testTag("link_chooser_browser"),
                        shape = buttonShape,
                        contentPadding = PaddingValues(
                            horizontal = DesignTokens.Spacing.Space4.dp,
                            vertical = DesignTokens.Spacing.Space2.dp,
                        ),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AeTheme.colors.primary,
                            contentColor = AeTheme.colors.onPrimary,
                        ),
                    ) {
                        Text("Open in browser", style = AeTheme.type.label)
                    }
                    OutlinedButton(
                        onClick = onOpenInApp,
                        modifier = Modifier.fillMaxWidth().testTag("link_chooser_in_app"),
                        shape = buttonShape,
                        contentPadding = PaddingValues(
                            horizontal = DesignTokens.Spacing.Space4.dp,
                            vertical = DesignTokens.Spacing.Space2.dp,
                        ),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = AeTheme.colors.ink,
                        ),
                    ) {
                        Text("Open in app", style = AeTheme.type.label)
                    }
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "Cancel",
                            style = AeTheme.type.label,
                            color = AeTheme.colors.inkMuted,
                        )
                    }
                }
            }
        }
    }
}
