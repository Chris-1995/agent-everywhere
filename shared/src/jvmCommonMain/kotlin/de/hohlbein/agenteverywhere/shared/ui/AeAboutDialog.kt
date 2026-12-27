package de.hohlbein.agenteverywhere.shared.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.AppVersionInfo
import de.hohlbein.agenteverywhere.shared.DesignTokens

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AeAboutDialog(
    versionInfo: AppVersionInfo,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    BasicAlertDialog(onDismissRequest = onDismiss) {
        Box(modifier = Modifier.padding(horizontal = AeDeleteDialogStyle.horizontalInset)) {
            Surface(
                modifier = Modifier
                    .widthIn(max = AeDeleteDialogStyle.maxWidth)
                    .fillMaxWidth()
                    .testTag("about_dialog"),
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
                        "About",
                        modifier = Modifier.fillMaxWidth().testTag("about_title"),
                        style = AeTheme.type.title,
                        color = AeTheme.colors.ink,
                    )
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("about_version")
                            .clickable(role = Role.Button) {
                                clipboard.setText(AnnotatedString(versionInfo.versionLine))
                                copied = true
                            },
                        shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
                        color = AeTheme.colors.surfaceSunken,
                        contentColor = AeTheme.colors.ink,
                    ) {
                        Text(
                            versionInfo.versionLine,
                            modifier = Modifier.padding(
                                horizontal = DesignTokens.Spacing.Space3.dp,
                                vertical = DesignTokens.Spacing.Space2.dp,
                            ),
                            style = AeTheme.type.mono,
                            color = AeTheme.colors.ink,
                        )
                    }
                    Text(
                        "Version name ${versionInfo.versionName}",
                        modifier = Modifier.fillMaxWidth().testTag("about_version_name"),
                        style = AeTheme.type.body,
                        color = AeTheme.colors.inkMuted,
                    )
                    Text(
                        if (copied) "Copied" else "Tap the version line to copy it",
                        modifier = Modifier.fillMaxWidth().testTag("about_copy_hint"),
                        style = AeTheme.type.caption,
                        color = AeTheme.colors.inkMuted,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("about_close"),
                        ) {
                            Text("Close", style = AeTheme.type.label)
                        }
                    }
                }
            }
        }
    }
}
