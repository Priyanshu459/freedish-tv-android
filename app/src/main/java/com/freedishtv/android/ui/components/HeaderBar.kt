package com.freedishtv.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.freedishtv.android.domain.catalog.CatalogFilter
import com.freedishtv.android.domain.model.Channel
import com.freedishtv.android.domain.model.ScopeTab
import com.freedishtv.android.ui.theme.FreeDishThemeDefaults

private data class ScopeTabDef(
    val tab: ScopeTab,
    val label: String,
)

private val SCOPE_TABS = listOf(
    ScopeTabDef(ScopeTab.ALL, "All"),
    ScopeTabDef(ScopeTab.FREEDISH, "Indian Free Dish"),
    ScopeTabDef(ScopeTab.INTERNATIONAL, "International"),
    ScopeTabDef(ScopeTab.FAVORITES, "Favorites"),
    ScopeTabDef(ScopeTab.IMPORTED, "Imported"),
)

private data class SuggestionEntry(
    val channel: Channel,
    val isRelated: Boolean,
)

@Composable
fun HeaderBar(
    scope: ScopeTab,
    onScopeChange: (ScopeTab) -> Unit,
    query: String,
    onQueryChange: (String) -> Unit,
    onPlayFirstMatch: () -> Unit,
    matchSuggestions: List<Channel>,
    recommendedSuggestions: List<Channel>,
    favoriteIds: Set<String>,
    onSelectChannel: (Channel) -> Unit,
    onToggleFavorite: (String) -> Unit,
    counts: Map<ScopeTab, Int>,
    onOpenImport: () -> Unit,
    onOpenShortcuts: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    searchFocusRequester: FocusRequester = remember { FocusRequester() },
    onSearchFocusChanged: (Boolean) -> Unit = {},
) {
    val tokens = FreeDishThemeDefaults.tokens
    val focusManager = LocalFocusManager.current
    var searchFocused by remember { mutableStateOf(false) }
    var dropdownOpen by remember { mutableStateOf(false) }

    val suggestions = remember(query, matchSuggestions, recommendedSuggestions) {
        if (query.isBlank()) {
            emptyList()
        } else {
            val out = mutableListOf<SuggestionEntry>()
            val seen = HashSet<String>()
            for (ch in matchSuggestions.take(4)) {
                if (seen.add(ch.id)) {
                    out.add(SuggestionEntry(ch, isRelated = false))
                }
            }
            for (ch in recommendedSuggestions.take(6)) {
                if (seen.add(ch.id)) {
                    out.add(SuggestionEntry(ch, isRelated = true))
                }
            }
            out
        }
    }

    val showSuggestions = dropdownOpen && searchFocused && query.isNotBlank() && suggestions.isNotEmpty()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(tokens.bgSurface),
    ) {
        // Top Brand + Import CTA + Shortcuts row
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stackSubtitle = maxWidth < 430.dp
            val rowVerticalPad = if (stackSubtitle) 2.dp else 4.dp
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (stackSubtitle) 12.dp else 16.dp, vertical = rowVerticalPad),
                verticalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (stackSubtitle) 8.dp else 10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        DishBrandMark(
                            tint = tokens.textPrimary,
                            modifier = Modifier.size(if (compact) 22.dp else 24.dp),
                        )
                        if (stackSubtitle) {
                            Text(
                                text = "FreeDish TV",
                                style = MaterialTheme.typography.titleMedium,
                                color = tokens.textPrimary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "FreeDish TV",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = tokens.textPrimary,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(tokens.radiusXs))
                                        .background(tokens.bgSurfaceElevated)
                                        .border(1.dp, tokens.borderSubtle, RoundedCornerShape(tokens.radiusXs))
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = "Live World & FTA",
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                        color = tokens.textSecondary,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Button(
                            onClick = onOpenImport,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = tokens.accentPrimary,
                                contentColor = tokens.accentPrimaryInk,
                            ),
                            shape = RoundedCornerShape(tokens.radiusSm),
                            contentPadding = PaddingValues(horizontal = if (stackSubtitle) 10.dp else 12.dp, vertical = 0.dp),
                            modifier = Modifier.height(if (compact) 32.dp else 36.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.PlaylistAdd,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Import M3U",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                            )
                        }

                        IconButton(
                            onClick = onOpenShortcuts,
                            modifier = Modifier.size(if (compact) 34.dp else 38.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Keyboard,
                                contentDescription = "Shortcuts & help",
                                tint = tokens.textSecondary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }

                if (stackSubtitle) {
                    Text(
                        text = "Live World & FTA",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 12.sp),
                        color = tokens.textSecondary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 32.dp),
                    )
                }
            }
        }

        // Inline Real-Time Search Field
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 4.dp),
        ) {
            val searchShape = RoundedCornerShape(tokens.radiusSm)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(36.dp)
                    .clip(searchShape)
                    .background(tokens.bgSurfaceElevated)
                    .border(
                        width = 1.dp,
                        color = if (searchFocused) tokens.borderStrong else tokens.borderSubtle,
                        shape = searchShape,
                    )
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Search,
                    contentDescription = null,
                    tint = tokens.textMuted,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (query.isEmpty()) {
                        Text(
                            text = "Search channels…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.textMuted,
                            maxLines = 1,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { next ->
                            onQueryChange(next)
                            dropdownOpen = next.isNotBlank()
                        },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = tokens.textPrimary),
                        cursorBrush = SolidColor(tokens.accentPrimary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = {
                                dropdownOpen = false
                                focusManager.clearFocus()
                                onPlayFirstMatch()
                            },
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(searchFocusRequester)
                            .onFocusChanged { focusState ->
                                searchFocused = focusState.isFocused
                                onSearchFocusChanged(focusState.isFocused)
                                if (focusState.isFocused && query.isNotBlank()) {
                                    dropdownOpen = true
                                }
                            },
                    )
                }
                if (query.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            onQueryChange("")
                            dropdownOpen = false
                        },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Clear search",
                            tint = tokens.textSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            if (showSuggestions) {
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    shape = RoundedCornerShape(tokens.radiusMd),
                    color = tokens.bgSurfaceElevated,
                    tonalElevation = 0.dp,
                    shadowElevation = 6.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, tokens.borderSubtle, RoundedCornerShape(tokens.radiusMd)),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        suggestions.forEachIndexed { idx, entry ->
                            val ch = entry.channel
                            val isFav = ch.id in favoriteIds
                            val metaText = remember(ch) {
                                listOfNotNull(
                                    ch.country.takeIf { it.isNotEmpty() },
                                    ch.language.takeIf { it.isNotEmpty() },
                                    ch.qualityBadge ?: ch.categories.firstOrNull(),
                                ).joinToString(" · ")
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        dropdownOpen = false
                                        focusManager.clearFocus()
                                        onSelectChannel(ch)
                                    }
                                    .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(RoundedCornerShape(tokens.radiusXs))
                                        .background(tokens.bgSurfaceInset)
                                        .border(1.dp, tokens.borderHairline, RoundedCornerShape(tokens.radiusXs)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = computeMonogram(ch.name),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = tokens.textPrimary,
                                    )
                                }

                                Spacer(modifier = Modifier.width(10.dp))

                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = buildHighlightedText(
                                                text = ch.name,
                                                query = query,
                                                highlightBg = tokens.searchHighlightBg,
                                                highlightInk = tokens.textPrimary,
                                            ),
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                            color = tokens.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (entry.isRelated) {
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(tokens.radiusXs))
                                                    .background(tokens.bgSurfaceInset)
                                                    .border(1.dp, tokens.borderSubtle, RoundedCornerShape(tokens.radiusXs))
                                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                                            ) {
                                                Text(
                                                    text = "Related",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                                    color = tokens.textSecondary,
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = metaText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = tokens.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }

                                IconButton(
                                    onClick = { onToggleFavorite(ch.id) },
                                    modifier = Modifier.size(44.dp),
                                ) {
                                    Icon(
                                        imageVector = if (isFav) Icons.Filled.Star else Icons.Outlined.StarOutline,
                                        contentDescription = if (isFav) {
                                            "Remove ${ch.name} from favorites"
                                        } else {
                                            "Add ${ch.name} to favorites"
                                        },
                                        tint = if (isFav) tokens.accentFreeDish else tokens.textMuted,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                            if (idx < suggestions.lastIndex) {
                                HorizontalDivider(thickness = 1.dp, color = tokens.borderHairline)
                            }
                        }
                    }
                }
            }
        }

        // 5 Scope Tabs with Formatted Counts & Warm Ivory Underline
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for (tabDef in SCOPE_TABS) {
                val isSelected = scope == tabDef.tab
                val count = counts[tabDef.tab] ?: 0
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                        .clickable { onScopeChange(tabDef.tab) }
                        .semantics { selected = isSelected }
                        .padding(horizontal = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(
                        modifier = Modifier.padding(vertical = if (compact) 4.dp else 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = tabDef.label,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = if (isSelected) tokens.textPrimary else tokens.textSecondary,
                            maxLines = 1,
                        )
                        if (count > 0 || tabDef.tab == ScopeTab.ALL) {
                            Text(
                                text = CatalogFilter.formatChannelCount(count),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isSelected) tokens.textSecondary else tokens.textMuted,
                                maxLines = 1,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .height(2.dp)
                            .width(42.dp)
                            .background(if (isSelected) tokens.accentPrimary else tokens.bgSurface),
                    )
                }
            }
        }

        HorizontalDivider(thickness = 1.dp, color = tokens.borderHairline)
    }
}

@Composable
private fun DishBrandMark(
    tint: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.drawWithCache {
            val strokeWidth = size.minDimension * 0.085f
            val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val cornerRadius = CornerRadius(size.minDimension * 0.11f)
            val rectTopLeft = Offset(size.width * 0.125f, size.height * 0.25f)
            val rectSize = Size(size.width * 0.75f, size.height * 0.54f)
            val antenna = Path().apply {
                moveTo(size.width * 0.35f, size.height * 0.14f)
                lineTo(size.width * 0.50f, size.height * 0.25f)
                lineTo(size.width * 0.65f, size.height * 0.14f)
            }
            val dotRadius = size.minDimension * 0.095f
            val dotCenter = Offset(size.width * 0.50f, size.height * 0.52f)
            onDrawBehind {
                drawRoundRect(
                    color = tint,
                    topLeft = rectTopLeft,
                    size = rectSize,
                    cornerRadius = cornerRadius,
                    style = stroke,
                )
                drawPath(path = antenna, color = tint, style = stroke)
                drawCircle(
                    color = tint,
                    radius = dotRadius,
                    center = dotCenter,
                )
            }
        },
    )
}
