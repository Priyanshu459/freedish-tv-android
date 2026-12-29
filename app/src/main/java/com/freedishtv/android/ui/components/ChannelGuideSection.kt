package com.freedishtv.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.freedishtv.android.domain.catalog.CatalogFilter
import com.freedishtv.android.domain.model.CatalogFacets
import com.freedishtv.android.domain.model.CatalogFilterState
import com.freedishtv.android.domain.model.CatalogMeta
import com.freedishtv.android.domain.model.CatalogSourceStatus
import com.freedishtv.android.domain.model.Channel
import com.freedishtv.android.domain.model.ScopeTab
import com.freedishtv.android.domain.model.StreamHealthStatus
import com.freedishtv.android.ui.theme.FreeDishThemeDefaults

private const val BATCH_SIZE = 80

private enum class ActiveFacetPicker {
    CATEGORY,
    COUNTRY,
    LANGUAGE,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChannelGuideSection(
    channels: List<Channel>,
    recommendedChannels: List<Channel>,
    activeChannelId: String?,
    favoriteIds: Set<String>,
    pinFavorites: Boolean,
    streamHealthByUrl: Map<String, StreamHealthStatus>,
    filter: CatalogFilterState,
    facets: CatalogFacets,
    catalogMeta: CatalogMeta?,
    isLoadingCatalog: Boolean,
    catalogError: String?,
    onSelectChannel: (Channel) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onTogglePinFavorites: () -> Unit,
    onCategorySelected: (String) -> Unit,
    onCountrySelected: (String) -> Unit,
    onLanguageSelected: (String) -> Unit,
    onScopeSelected: (ScopeTab) -> Unit,
    onResetFilters: () -> Unit,
    onOpenImport: () -> Unit,
    onRetryCatalog: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = FreeDishThemeDefaults.tokens
    var visibleCount by remember { mutableIntStateOf(BATCH_SIZE) }
    var activePicker by remember { mutableStateOf<ActiveFacetPicker?>(null) }
    val listState = rememberLazyListState()

    // Reset progressive batch window whenever filter criteria change
    LaunchedEffect(
        filter.query,
        filter.scope,
        filter.category,
        filter.country,
        filter.language,
    ) {
        visibleCount = BATCH_SIZE
    }

    val hasMore = visibleCount < channels.size
    val visibleChannels = remember(channels, visibleCount) {
        if (visibleCount < channels.size) channels.take(visibleCount) else channels
    }

    // Auto-load next 80 items as the user approaches the bottom of the visible batch
    val shouldLoadMore by remember(hasMore, visibleChannels.size) {
        derivedStateOf {
            if (!hasMore) {
                false
            } else {
                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisible >= (visibleChannels.size - 6).coerceAtLeast(0)
            }
        }
    }

    LaunchedEffect(shouldLoadMore, channels.size) {
        if (shouldLoadMore) {
            visibleCount = (visibleCount + BATCH_SIZE).coerceAtMost(channels.size)
        }
    }

    val hasAnyFilter = filter.category != "ALL" ||
        filter.country != "ALL" ||
        filter.language != "ALL" ||
        filter.query.isNotBlank() ||
        filter.scope != ScopeTab.ALL

    val hasQueryOrFacet = filter.query.isNotBlank() ||
        filter.category != "ALL" ||
        filter.country != "ALL" ||
        filter.language != "ALL"

    val trimmedQuery = filter.query.trim()

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(tokens.bgCanvas),
    ) {
        // Guide Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Channels",
                    style = MaterialTheme.typography.titleMedium,
                    color = tokens.textPrimary,
                )
                Text(
                    text = CatalogFilter.formatChannelCount(channels.size),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textSecondary,
                )
                if (catalogMeta != null) {
                    val statusLabel = when {
                        catalogError != null -> "Offline"
                        catalogMeta.usedFallback -> "Fallback"
                        catalogMeta.sources.any { it.status == CatalogSourceStatus.LIVE } -> "Live Feed"
                        else -> "Cached"
                    }
                    val dotColor = when {
                        catalogError != null -> tokens.accentLive
                        catalogMeta.usedFallback -> tokens.accentFreeDish
                        else -> tokens.accentPrimary
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.textMuted,
                        )
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (catalogError != null || catalogMeta?.usedFallback == true) {
                    TextButton(
                        onClick = onRetryCatalog,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        modifier = Modifier.height(34.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = "Retry catalog",
                            tint = tokens.textPrimary,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Retry",
                            style = MaterialTheme.typography.labelMedium,
                            color = tokens.textPrimary,
                        )
                    }
                }

                // Pin favorites toggle
                val pinShape = RoundedCornerShape(tokens.radiusSm)
                Row(
                    modifier = Modifier
                        .height(34.dp)
                        .clip(pinShape)
                        .background(if (pinFavorites) tokens.bgSurfaceElevated else tokens.bgSurfaceInset)
                        .border(
                            1.dp,
                            if (pinFavorites) tokens.borderStrong else tokens.borderSubtle,
                            pinShape,
                        )
                        .clickable { onTogglePinFavorites() }
                        .semantics { selected = pinFavorites }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = if (pinFavorites) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                        contentDescription = null,
                        tint = if (pinFavorites) tokens.accentFreeDish else tokens.textSecondary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "Pin favorites",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (pinFavorites) tokens.textPrimary else tokens.textSecondary,
                    )
                }
            }
        }

        // Horizontal Facet Filter Chips + Reset
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FacetFilterChip(
                label = if (filter.category == "ALL") "Category" else filter.category,
                active = filter.category != "ALL",
                onClick = { activePicker = ActiveFacetPicker.CATEGORY },
            )
            FacetFilterChip(
                label = if (filter.country == "ALL") "Country" else filter.country,
                active = filter.country != "ALL",
                onClick = { activePicker = ActiveFacetPicker.COUNTRY },
            )
            FacetFilterChip(
                label = if (filter.language == "ALL") "Language" else filter.language,
                active = filter.language != "ALL",
                onClick = { activePicker = ActiveFacetPicker.LANGUAGE },
            )
            if (hasAnyFilter) {
                TextButton(
                    onClick = onResetFilters,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    Text(
                        text = "Reset",
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.accentPrimary,
                    )
                }
            }
        }

        HorizontalDivider(thickness = 1.dp, color = tokens.borderHairline)

        if (isLoadingCatalog && channels.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                repeat(5) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                            .clip(RoundedCornerShape(tokens.radiusSm))
                            .background(tokens.bgSurface),
                    )
                }
            }
        } else if (channels.isEmpty()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                item(key = "empty_state", contentType = "empty_state") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        when {
                            filter.scope == ScopeTab.IMPORTED && !hasQueryOrFacet -> {
                                Text(
                                    text = "No imported playlists yet",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = tokens.textPrimary,
                                    textAlign = TextAlign.Center,
                                )
                                Text(
                                    text = "Add a playlist URL, pick an M3U file, or paste stream entries to watch custom channels.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.textSecondary,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Button(
                                    onClick = onOpenImport,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = tokens.accentPrimary,
                                        contentColor = tokens.accentPrimaryInk,
                                    ),
                                    shape = RoundedCornerShape(tokens.radiusSm),
                                ) {
                                    Text("Import M3U Playlist")
                                }
                            }
                            filter.scope == ScopeTab.FAVORITES && !hasQueryOrFacet -> {
                                Text(
                                    text = "No saved channels yet",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = tokens.textPrimary,
                                    textAlign = TextAlign.Center,
                                )
                                Text(
                                    text = "Tap the star beside any channel to keep it close here.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.textSecondary,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                OutlinedButton(
                                    onClick = { onScopeSelected(ScopeTab.ALL) },
                                    shape = RoundedCornerShape(tokens.radiusSm),
                                ) {
                                    Text("Browse All Channels", color = tokens.textPrimary)
                                }
                            }
                            else -> {
                                Text(
                                    text = "No channels match",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = tokens.textPrimary,
                                    textAlign = TextAlign.Center,
                                )
                                Text(
                                    text = "Try a different search term or clear the active filters.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.textSecondary,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                OutlinedButton(
                                    onClick = onResetFilters,
                                    shape = RoundedCornerShape(tokens.radiusSm),
                                ) {
                                    Text("Reset Filters", color = tokens.textPrimary)
                                }
                            }
                        }
                    }
                }

                if (trimmedQuery.isNotEmpty() && recommendedChannels.isNotEmpty()) {
                    item(key = "rec_header_empty", contentType = "rec_header") {
                        RelatedHeaderRow(query = trimmedQuery, count = recommendedChannels.size)
                    }
                    items(
                        items = recommendedChannels,
                        key = { "rec_empty_${it.id}" },
                        contentType = { "channel_row" },
                    ) { recChannel ->
                        ChannelRow(
                            channel = recChannel,
                            isActive = recChannel.id == activeChannelId,
                            isFavorite = recChannel.id in favoriteIds,
                            healthStatus = streamHealthByUrl[recChannel.url],
                            highlightQuery = filter.query,
                            onSelect = onSelectChannel,
                            onToggleFavorite = onToggleFavorite,
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                items(
                    items = visibleChannels,
                    key = { it.id },
                    contentType = { "channel_row" },
                ) { ch ->
                    ChannelRow(
                        channel = ch,
                        isActive = ch.id == activeChannelId,
                        isFavorite = ch.id in favoriteIds,
                        healthStatus = streamHealthByUrl[ch.url],
                        highlightQuery = filter.query,
                        onSelect = onSelectChannel,
                        onToggleFavorite = onToggleFavorite,
                    )
                }

                if (hasMore) {
                    item(key = "show_more_btn", contentType = "show_more") {
                        val remaining = channels.size - visibleCount
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            OutlinedButton(
                                onClick = {
                                    visibleCount = (visibleCount + BATCH_SIZE).coerceAtMost(channels.size)
                                },
                                shape = RoundedCornerShape(tokens.radiusSm),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "Show more (${CatalogFilter.formatChannelCount(remaining)} remaining)",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = tokens.textPrimary,
                                )
                            }
                        }
                    }
                }

                if (trimmedQuery.isNotEmpty() && recommendedChannels.isNotEmpty()) {
                    item(key = "rec_header", contentType = "rec_header") {
                        RelatedHeaderRow(query = trimmedQuery, count = recommendedChannels.size)
                    }
                    items(
                        items = recommendedChannels,
                        key = { "rec_${it.id}" },
                        contentType = { "channel_row" },
                    ) { recChannel ->
                        ChannelRow(
                            channel = recChannel,
                            isActive = recChannel.id == activeChannelId,
                            isFavorite = recChannel.id in favoriteIds,
                            healthStatus = streamHealthByUrl[recChannel.url],
                            highlightQuery = filter.query,
                            onSelect = onSelectChannel,
                            onToggleFavorite = onToggleFavorite,
                        )
                    }
                }
            }
        }
    }

    // Dark ModalBottomSheet for Category / Country / Language selection
    activePicker?.let { picker ->
        val (title, allLabel, options, currentSelection) = when (picker) {
            ActiveFacetPicker.CATEGORY -> Quad("Category", "All Categories", facets.categories, filter.category)
            ActiveFacetPicker.COUNTRY -> Quad("Country", "All Countries", facets.countries, filter.country)
            ActiveFacetPicker.LANGUAGE -> Quad("Language", "All Languages", facets.languages, filter.language)
        }
        FacetPickerBottomSheet(
            title = title,
            allOptionLabel = allLabel,
            options = options,
            selectedValue = currentSelection,
            onSelect = { selected ->
                when (picker) {
                    ActiveFacetPicker.CATEGORY -> onCategorySelected(selected)
                    ActiveFacetPicker.COUNTRY -> onCountrySelected(selected)
                    ActiveFacetPicker.LANGUAGE -> onLanguageSelected(selected)
                }
                activePicker = null
            },
            onDismiss = { activePicker = null },
        )
    }
}

private data class Quad(
    val title: String,
    val allLabel: String,
    val options: List<String>,
    val currentSelection: String,
)

@Composable
private fun FacetFilterChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val tokens = FreeDishThemeDefaults.tokens
    val shape = RoundedCornerShape(tokens.radiusSm)
    Row(
        modifier = Modifier
            .sizeIn(minHeight = 36.dp)
            .clip(shape)
            .background(if (active) tokens.bgSurfaceElevated else tokens.bgSurface)
            .border(
                width = 1.dp,
                color = if (active) tokens.borderStrong else tokens.borderSubtle,
                shape = shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (active) tokens.textPrimary else tokens.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(
            imageVector = Icons.Outlined.ExpandMore,
            contentDescription = null,
            tint = tokens.textMuted,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun RelatedHeaderRow(
    query: String,
    count: Int,
) {
    val tokens = FreeDishThemeDefaults.tokens
    Column(modifier = Modifier.fillMaxWidth()) {
        HorizontalDivider(thickness = 1.dp, color = tokens.borderSubtle)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(tokens.bgSurfaceInset)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Related to \"$query\"",
                style = MaterialTheme.typography.titleSmall,
                color = tokens.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = CatalogFilter.formatChannelCount(count),
                style = MaterialTheme.typography.labelMedium,
                color = tokens.textSecondary,
            )
        }
        HorizontalDivider(thickness = 1.dp, color = tokens.borderHairline)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FacetPickerBottomSheet(
    title: String,
    allOptionLabel: String,
    options: List<String>,
    selectedValue: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = FreeDishThemeDefaults.tokens
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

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
                .padding(bottom = 16.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = tokens.textPrimary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            HorizontalDivider(thickness = 1.dp, color = tokens.borderHairline)

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp),
            ) {
                item(key = "ALL") {
                    FacetPickerItem(
                        label = allOptionLabel,
                        isSelected = selectedValue == "ALL",
                        onClick = { onSelect("ALL") },
                    )
                }
                items(options, key = { it }) { opt ->
                    FacetPickerItem(
                        label = opt,
                        isSelected = selectedValue == opt,
                        onClick = { onSelect(opt) },
                    )
                }
            }
        }
    }
}

@Composable
private fun FacetPickerItem(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val tokens = FreeDishThemeDefaults.tokens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .background(if (isSelected) tokens.bgSurfaceElevated else tokens.bgSurface)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = if (isSelected) tokens.textPrimary else tokens.textSecondary,
        )
        if (isSelected) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = "Selected",
                tint = tokens.accentPrimary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
