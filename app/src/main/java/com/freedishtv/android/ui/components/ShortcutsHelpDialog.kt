package com.freedishtv.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.freedishtv.android.ui.theme.FreeDishThemeDefaults

private data class HelpEntry(
    val badges: List<String>,
    val description: String,
)

private val TOUCH_GESTURES = listOf(
    HelpEntry(listOf("Tap Video"), "Play / pause in portrait, or toggle controls in fullscreen"),
    HelpEntry(listOf("Double-Tap L/R"), "Seek backward or forward 10 seconds on VOD streams"),
    HelpEntry(listOf("Rotate / Fullscreen"), "Expand to edge-to-edge landscape playback"),
    HelpEntry(listOf("Home / PiP"), "Continue watching in Picture-in-Picture while playing"),
)

private val KEYBOARD_SHORTCUTS = listOf(
    HelpEntry(listOf("/"), "Focus real-time channel search"),
    HelpEntry(listOf("Space", "K"), "Play or pause stream"),
    HelpEntry(listOf("M"), "Mute or unmute audio"),
    HelpEntry(listOf("F"), "Toggle fullscreen mode"),
    HelpEntry(listOf("C"), "Toggle captions / subtitles"),
    HelpEntry(listOf("S"), "Save or remove current channel from favorites"),
    HelpEntry(listOf("[", "]"), "Previous or next channel"),
)

@Composable
fun ShortcutsHelpDialog(
    open: Boolean,
    onDismiss: () -> Unit,
) {
    if (!open) return

    val tokens = FreeDishThemeDefaults.tokens

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(tokens.radiusLg),
            color = tokens.bgSurface,
            tonalElevation = 0.dp,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, tokens.borderSubtle, RoundedCornerShape(tokens.radiusLg)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Controls & Shortcuts",
                        style = MaterialTheme.typography.titleMedium,
                        color = tokens.textPrimary,
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Close shortcuts dialog",
                            tint = tokens.textSecondary,
                        )
                    }
                }

                HorizontalDivider(thickness = 1.dp, color = tokens.borderHairline)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Touch Gestures",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.textSecondary,
                    )
                    for (item in TOUCH_GESTURES) {
                        ShortcutEntryRow(entry = item)
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    HorizontalDivider(thickness = 1.dp, color = tokens.borderHairline)
                    Spacer(modifier = Modifier.height(2.dp))

                    Text(
                        text = "Hardware Keyboard",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.textSecondary,
                    )
                    for (item in KEYBOARD_SHORTCUTS) {
                        ShortcutEntryRow(entry = item)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(tokens.radiusSm),
                    ) {
                        Text("Close", color = tokens.textPrimary)
                    }
                }
            }
        }
    }
}

@Composable
private fun ShortcutEntryRow(entry: HelpEntry) {
    val tokens = FreeDishThemeDefaults.tokens
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (badge in entry.badges) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(tokens.radiusXs))
                        .background(tokens.bgSurfaceElevated)
                        .border(1.dp, tokens.borderControl, RoundedCornerShape(tokens.radiusXs))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = badge,
                        style = tokens.monoStyle,
                        color = tokens.textPrimary,
                    )
                }
            }
        }
        Text(
            text = entry.description,
            style = MaterialTheme.typography.bodySmall,
            color = tokens.textSecondary,
            modifier = Modifier.weight(1f),
        )
    }
}
