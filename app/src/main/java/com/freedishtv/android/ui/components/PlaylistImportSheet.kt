package com.freedishtv.android.ui.components

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.freedishtv.android.data.storage.AppPreferencesStorage
import com.freedishtv.android.domain.model.ImportedPlaylist
import com.freedishtv.android.domain.model.PlaylistSourceKind
import com.freedishtv.android.ui.theme.FreeDishThemeDefaults
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

private enum class ImportSheetTab {
    URL,
    PASTE_OR_FILE,
}

private sealed interface UriReadResult {
    data class Success(val displayName: String?, val content: String) : UriReadResult
    data class Error(val message: String) : UriReadResult
}

private fun readUriBoundedUtf8(
    contentResolver: ContentResolver,
    uri: Uri,
    maxBytes: Int = AppPreferencesStorage.MAX_PLAYLIST_BYTES,
): UriReadResult {
    var displayName: String? = null
    runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    displayName = cursor.getString(idx)
                }
            }
        }
    }

    val input = try {
        contentResolver.openInputStream(uri)
    } catch (_: Exception) {
        null
    } ?: return UriReadResult.Error("Could not open the selected playlist file.")

    return input.use { stream ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read == -1) break
            if (read == 0) continue
            total += read
            if (total > maxBytes) {
                return@use UriReadResult.Error("Playlist file exceeds the 5 MB size limit.")
            }
            out.write(buffer, 0, read)
        }
        UriReadResult.Success(
            displayName = displayName,
            content = out.toByteArray().toString(Charsets.UTF_8),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PlaylistImportSheet(
    open: Boolean,
    playlists: List<ImportedPlaylist>,
    isSubmitting: Boolean,
    refreshingPlaylistId: String?,
    actionError: String?,
    onClearError: () -> Unit,
    onSetError: (String?) -> Unit,
    onImportUrl: (url: String, name: String?) -> Unit,
    onImportTextOrFile: (name: String?, content: String, kind: PlaylistSourceKind) -> Unit,
    onUpdatePlaylist: (playlistId: String, name: String, content: String) -> String?,
    onRefreshPlaylist: (ImportedPlaylist) -> Unit,
    onRemovePlaylist: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!open) return

    val tokens = FreeDishThemeDefaults.tokens
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var selectedTab by remember { mutableStateOf(ImportSheetTab.URL) }
    var urlName by remember { mutableStateOf("") }
    var urlValue by remember { mutableStateOf("") }

    var textName by remember { mutableStateOf("") }
    var textContent by remember { mutableStateOf("") }
    var textSourceKind by remember { mutableStateOf(PlaylistSourceKind.TEXT) }

    var editingId by remember { mutableStateOf<String?>(null) }
    var editName by remember { mutableStateOf("") }
    var editContent by remember { mutableStateOf("") }
    var editError by remember { mutableStateOf<String?>(null) }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            val result = withContext(Dispatchers.IO) {
                readUriBoundedUtf8(context.contentResolver, uri)
            }
            when (result) {
                is UriReadResult.Success -> {
                    textContent = result.content
                    textSourceKind = PlaylistSourceKind.FILE
                    if (textName.isBlank() && !result.displayName.isNullOrBlank()) {
                        textName = result.displayName
                            .replace(Regex("\\.(m3u8?|txt)$", RegexOption.IGNORE_CASE), "")
                            .trim()
                            .ifEmpty { "Uploaded Playlist" }
                    }
                    onClearError()
                }
                is UriReadResult.Error -> {
                    onSetError(result.message)
                }
            }
        }
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = tokens.borderStrong,
        unfocusedBorderColor = tokens.borderSubtle,
        focusedTextColor = tokens.textPrimary,
        unfocusedTextColor = tokens.textPrimary,
        focusedContainerColor = tokens.bgSurfaceElevated,
        unfocusedContainerColor = tokens.bgSurfaceElevated,
        cursorColor = tokens.accentPrimary,
        focusedLabelColor = tokens.textSecondary,
        unfocusedLabelColor = tokens.textMuted,
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = tokens.bgSurface,
        contentColor = tokens.textPrimary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Import & Manage M3U Playlists",
                    style = MaterialTheme.typography.titleMedium,
                    color = tokens.textPrimary,
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "Close import sheet",
                        tint = tokens.textSecondary,
                    )
                }
            }

            // Two Import Tabs
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ImportModeTabButton(
                    icon = Icons.Outlined.Link,
                    label = "Import URL",
                    selected = selectedTab == ImportSheetTab.URL,
                    onClick = {
                        selectedTab = ImportSheetTab.URL
                        onClearError()
                    },
                    modifier = Modifier.weight(1f),
                )
                ImportModeTabButton(
                    icon = Icons.Outlined.Description,
                    label = "Paste / File",
                    selected = selectedTab == ImportSheetTab.PASTE_OR_FILE,
                    onClick = {
                        selectedTab = ImportSheetTab.PASTE_OR_FILE
                        onClearError()
                    },
                    modifier = Modifier.weight(1f),
                )
            }

            if (!actionError.isNullOrBlank()) {
                SheetAlertBanner(message = actionError)
            }

            if (selectedTab == ImportSheetTab.URL) {
                OutlinedTextField(
                    value = urlName,
                    onValueChange = { urlName = it },
                    label = { Text("Playlist Name (optional)") },
                    placeholder = { Text("e.g. Regional News Feed", color = tokens.textMuted) },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = urlValue,
                    onValueChange = { urlValue = it },
                    label = { Text("M3U / M3U8 Playlist URL") },
                    placeholder = { Text("https://example.com/playlist.m3u8", color = tokens.textMuted) },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "Fetched on-device through SSRF-hardened validation (max 5 MB).",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textMuted,
                )
                Button(
                    onClick = { onImportUrl(urlValue, urlName.ifBlank { null }) },
                    enabled = !isSubmitting,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = tokens.accentPrimary,
                        contentColor = tokens.accentPrimaryInk,
                    ),
                    shape = RoundedCornerShape(tokens.radiusSm),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(
                            color = tokens.accentPrimaryInk,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Fetching Playlist…")
                    } else {
                        Text("Import Playlist URL", fontWeight = FontWeight.SemiBold)
                    }
                }
            } else {
                OutlinedTextField(
                    value = textName,
                    onValueChange = { textName = it },
                    label = { Text("Playlist Name (optional)") },
                    placeholder = { Text("e.g. My Custom Channels", color = tokens.textMuted) },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedButton(
                    onClick = { filePickerLauncher.launch(arrayOf("*/*")) },
                    shape = RoundedCornerShape(tokens.radiusSm),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.UploadFile,
                        contentDescription = null,
                        tint = tokens.textPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Choose .m3u or .m3u8 File", color = tokens.textPrimary)
                }

                OutlinedTextField(
                    value = textContent,
                    onValueChange = {
                        textContent = it
                        textSourceKind = PlaylistSourceKind.TEXT
                    },
                    label = { Text("M3U Playlist Content") },
                    placeholder = {
                        Text(
                            "#EXTM3U\n#EXTINF:-1 group-title=\"News\",Sample Stream\nhttps://example.com/live/master.m3u8",
                            color = tokens.textMuted,
                        )
                    },
                    colors = fieldColors,
                    minLines = 5,
                    maxLines = 9,
                    modifier = Modifier.fillMaxWidth(),
                )

                Button(
                    onClick = {
                        onImportTextOrFile(
                            textName.ifBlank { null },
                            textContent,
                            textSourceKind,
                        )
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = tokens.accentPrimary,
                        contentColor = tokens.accentPrimaryInk,
                    ),
                    shape = RoundedCornerShape(tokens.radiusSm),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                ) {
                    Text("Import M3U Content", fontWeight = FontWeight.SemiBold)
                }
            }

            HorizontalDivider(thickness = 1.dp, color = tokens.borderHairline)

            Text(
                text = "Saved Imported Playlists (${playlists.size}/${AppPreferencesStorage.MAX_SAVED_PLAYLISTS})",
                style = MaterialTheme.typography.titleSmall,
                color = tokens.textPrimary,
            )

            if (!editError.isNullOrBlank()) {
                SheetAlertBanner(message = editError!!)
            }

            if (playlists.isEmpty()) {
                Text(
                    text = "No custom playlists imported yet. Saved playlists persist locally on this device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textMuted,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (pl in playlists) {
                        val isEditing = editingId == pl.id
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(tokens.radiusMd))
                                .background(tokens.bgSurfaceElevated)
                                .border(1.dp, tokens.borderSubtle, RoundedCornerShape(tokens.radiusMd))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = pl.name,
                                style = MaterialTheme.typography.titleSmall,
                                color = tokens.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = buildString {
                                    append("${pl.channelCount} ")
                                    append(if (pl.channelCount == 1) "channel" else "channels")
                                    append(" · ${pl.sourceKind.name}")
                                    if (!pl.sourceUrl.isNullOrBlank()) {
                                        append(" · ${pl.sourceUrl}")
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.textSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (pl.sourceKind == PlaylistSourceKind.URL && !pl.sourceUrl.isNullOrBlank()) {
                                    OutlinedButton(
                                        onClick = { onRefreshPlaylist(pl) },
                                        enabled = refreshingPlaylistId != pl.id,
                                        shape = RoundedCornerShape(tokens.radiusSm),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    ) {
                                        Icon(Icons.Outlined.Refresh, null, tint = tokens.textPrimary, modifier = Modifier.size(14.dp))
                                        Spacer(modifier = Modifier.width(5.dp))
                                        Text(
                                            text = if (refreshingPlaylistId == pl.id) "Refreshing…" else "Refresh",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = tokens.textPrimary,
                                        )
                                    }
                                }

                                OutlinedButton(
                                    onClick = {
                                        if (isEditing) {
                                            editingId = null
                                            editError = null
                                        } else {
                                            editingId = pl.id
                                            editName = pl.name
                                            editContent = pl.rawContent
                                            editError = null
                                        }
                                    },
                                    shape = RoundedCornerShape(tokens.radiusSm),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Outlined.Edit, null, tint = tokens.textPrimary, modifier = Modifier.size(14.dp))
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = if (isEditing) "Cancel Edit" else "Edit",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = tokens.textPrimary,
                                    )
                                }

                                OutlinedButton(
                                    onClick = {
                                        if (editingId == pl.id) {
                                            editingId = null
                                            editError = null
                                        }
                                        onRemovePlaylist(pl.id)
                                    },
                                    shape = RoundedCornerShape(tokens.radiusSm),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Outlined.DeleteOutline, null, tint = tokens.accentLive, modifier = Modifier.size(14.dp))
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = "Remove",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = tokens.accentLive,
                                    )
                                }
                            }

                            if (isEditing) {
                                OutlinedTextField(
                                    value = editName,
                                    onValueChange = { editName = it },
                                    label = { Text("Playlist Name") },
                                    singleLine = true,
                                    colors = fieldColors,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = editContent,
                                    onValueChange = { editContent = it },
                                    label = { Text("M3U Content") },
                                    colors = fieldColors,
                                    minLines = 4,
                                    maxLines = 8,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = {
                                            val err = onUpdatePlaylist(pl.id, editName, editContent)
                                            if (err == null) {
                                                editingId = null
                                                editError = null
                                            } else {
                                                editError = err
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = tokens.accentPrimary,
                                            contentColor = tokens.accentPrimaryInk,
                                        ),
                                        shape = RoundedCornerShape(tokens.radiusSm),
                                    ) {
                                        Text("Save Changes")
                                    }
                                    TextButton(
                                        onClick = {
                                            editingId = null
                                            editError = null
                                        },
                                    ) {
                                        Text("Cancel", color = tokens.textSecondary)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImportModeTabButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = FreeDishThemeDefaults.tokens
    val shape = RoundedCornerShape(tokens.radiusSm)
    Row(
        modifier = modifier
            .height(40.dp)
            .clip(shape)
            .background(if (selected) tokens.bgSurfaceElevated else tokens.bgSurfaceInset)
            .border(
                width = 1.dp,
                color = if (selected) tokens.borderStrong else tokens.borderSubtle,
                shape = shape,
            )
            .clickable(onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) tokens.textPrimary else tokens.textSecondary,
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (selected) tokens.textPrimary else tokens.textSecondary,
            maxLines = 1,
        )
    }
}

@Composable
private fun SheetAlertBanner(message: String) {
    val tokens = FreeDishThemeDefaults.tokens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(tokens.radiusSm))
            .background(tokens.accentLiveSoft)
            .border(1.dp, tokens.accentLiveBorder, RoundedCornerShape(tokens.radiusSm))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.ErrorOutline,
            contentDescription = null,
            tint = tokens.accentLive,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = tokens.textPrimary,
        )
    }
}
