package com.freedishtv.android.ui.components

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import com.freedishtv.android.domain.catalog.CatalogFilter
import com.freedishtv.android.domain.model.Channel
import com.freedishtv.android.domain.model.ChannelSourceType
import com.freedishtv.android.domain.model.StreamHealthStatus
import com.freedishtv.android.security.SafeLogoUrl
import com.freedishtv.android.ui.theme.FreeDishThemeDefaults
import com.freedishtv.android.ui.theme.monogramToneForId

private val NON_ALNUM_REGEX = Regex("[^a-zA-Z0-9\\s]")
private val WHITESPACE_REGEX = Regex("\\s+")

internal fun computeMonogram(name: String): String {
    val words = name
        .replace(NON_ALNUM_REGEX, " ")
        .trim()
        .split(WHITESPACE_REGEX)
        .filter { it.isNotEmpty() }
    return when {
        words.size >= 2 -> "${words[0][0]}${words[1][0]}".uppercase()
        words.size == 1 -> words[0].take(2).uppercase()
        else -> "TV"
    }
}

internal fun buildHighlightedText(
    text: String,
    query: String,
    highlightBg: Color,
    highlightInk: Color,
): AnnotatedString {
    val segments = CatalogFilter.splitMatchSegments(text, query)
    return buildAnnotatedString {
        for (seg in segments) {
            if (seg.match) {
                withStyle(
                    SpanStyle(
                        background = highlightBg,
                        color = highlightInk,
                        fontWeight = FontWeight.SemiBold,
                    ),
                ) {
                    append(seg.text)
                }
            } else {
                append(seg.text)
            }
        }
    }
}

@Composable
internal fun ChannelAvatar(
    channelId: String,
    channelName: String,
    logoUrl: String?,
    size: Dp = 42.dp,
    modifier: Modifier = Modifier,
) {
    val tokens = FreeDishThemeDefaults.tokens
    val safeUrl = remember(logoUrl) {
        logoUrl?.takeIf { SafeLogoUrl.isSafePublicLogoUrl(it) }
    }
    var logoVerified by remember(safeUrl) { mutableStateOf(false) }
    var logoFailed by remember(safeUrl) { mutableStateOf(false) }

    val monogram = remember(channelName) { computeMonogram(channelName) }
    val toneColor = remember(channelId) { monogramToneForId(channelId) }
    val shape = RoundedCornerShape(tokens.radiusSm)

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(if (logoVerified) tokens.logoMatteTile else toneColor)
            .border(1.dp, tokens.borderHairline, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (!logoVerified) {
            Text(
                text = monogram,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.4.sp,
                ),
                color = tokens.textPrimary,
                maxLines = 1,
            )
        }

        if (safeUrl != null && !logoFailed) {
            val context = LocalContext.current
            val sizePx = with(LocalDensity.current) { size.roundToPx().coerceAtLeast(32) }
            val imageRequest = remember(context, safeUrl, sizePx) {
                ImageRequest.Builder(context)
                    .data(safeUrl)
                    .size(sizePx, sizePx)
                    .precision(Precision.INEXACT)
                    .bitmapConfig(Bitmap.Config.RGB_565)
                    .crossfade(false)
                    .build()
            }
            AsyncImage(
                model = imageRequest,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(4.dp),
                onSuccess = { result ->
                    val drawable = result.result.drawable
                    val (w, h) = if (drawable is BitmapDrawable) {
                        drawable.bitmap.width to drawable.bitmap.height
                    } else {
                        drawable.intrinsicWidth to drawable.intrinsicHeight
                    }
                    if (SafeLogoUrl.isValidLogoDimensions(w, h)) {
                        logoVerified = true
                    } else {
                        logoFailed = true
                        logoVerified = false
                    }
                },
                onError = {
                    logoFailed = true
                    logoVerified = false
                },
            )
        }
    }
}

@Composable
fun ChannelRow(
    channel: Channel,
    isActive: Boolean,
    isFavorite: Boolean,
    healthStatus: StreamHealthStatus?,
    highlightQuery: String,
    onSelect: (Channel) -> Unit,
    onToggleFavorite: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = FreeDishThemeDefaults.tokens
    val primaryCategory = channel.categories.firstOrNull() ?: "General"
    val isHd = channel.qualityBadge?.let { badge ->
        badge.equals("1080p", ignoreCase = true) ||
            badge.equals("720p", ignoreCase = true) ||
            badge.equals("1440p", ignoreCase = true) ||
            badge.equals("2160p", ignoreCase = true)
    } == true

    val metaPrefix = remember(channel) {
        listOfNotNull(
            channel.country.takeIf { it.isNotEmpty() },
            channel.language.takeIf { it.isNotEmpty() },
            channel.qualityBadge,
            if (channel.sourceType == ChannelSourceType.IMPORTED) "Imported" else null,
        ).joinToString(" · ")
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(if (isActive) tokens.bgSurfaceElevated else Color.Transparent)
            .semantics { selected = isActive },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onSelect(channel) }
                .padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChannelAvatar(
                channelId = channel.id,
                channelName = channel.name,
                logoUrl = channel.logo,
                size = 42.dp,
            )

            Spacer(modifier = Modifier.width(12.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (isActive) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(tokens.accentLive),
                        )
                    }

                    val nameAnnotated = remember(channel.name, highlightQuery, tokens.searchHighlightBg, tokens.textPrimary) {
                        buildHighlightedText(
                            text = channel.name,
                            query = highlightQuery,
                            highlightBg = tokens.searchHighlightBg,
                            highlightInk = tokens.textPrimary,
                        )
                    }
                    Text(
                        text = nameAnnotated,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = tokens.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )

                    if (isHd) {
                        QuietRowBadge(
                            label = "HD",
                            textColor = tokens.textSecondary,
                            bgColor = tokens.bgSurfaceInset,
                            borderColor = tokens.borderSubtle,
                        )
                    }

                    when (healthStatus) {
                        StreamHealthStatus.DEAD,
                        StreamHealthStatus.TIMEOUT,
                        StreamHealthStatus.INVALID,
                        StreamHealthStatus.BLOCKED -> {
                            QuietRowBadge(
                                label = "Offline",
                                textColor = tokens.accentLive,
                                bgColor = tokens.accentLiveSoft,
                                borderColor = tokens.accentLiveBorder,
                            )
                        }
                        StreamHealthStatus.HEVC_ONLY -> {
                            QuietRowBadge(
                                label = "HEVC",
                                textColor = tokens.accentFreeDish,
                                bgColor = tokens.accentFreeDishSoft,
                                borderColor = tokens.accentFreeDish.copy(alpha = 0.4f),
                            )
                        }
                        else -> Unit
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val fullMeta = remember(
                        metaPrefix,
                        channel.isFreeDishHighlight,
                        primaryCategory,
                        tokens.textSecondary,
                        tokens.accentFreeDish,
                    ) {
                        buildAnnotatedString {
                            withStyle(SpanStyle(color = tokens.textSecondary)) {
                                append(metaPrefix)
                            }
                            if (channel.isFreeDishHighlight) {
                                withStyle(SpanStyle(color = tokens.accentFreeDish, fontWeight = FontWeight.Medium)) {
                                    append(" · Free Dish")
                                }
                            } else {
                                withStyle(SpanStyle(color = tokens.textSecondary)) {
                                    append(" · ")
                                    append(primaryCategory)
                                }
                            }
                        }
                    }
                    Text(
                        text = fullMeta,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            IconButton(
                onClick = { onToggleFavorite(channel.id) },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = if (isFavorite) Icons.Filled.Star else Icons.Outlined.StarOutline,
                    contentDescription = if (isFavorite) {
                        "Remove ${channel.name} from favorites"
                    } else {
                        "Add ${channel.name} to favorites"
                    },
                    tint = if (isFavorite) tokens.accentFreeDish else tokens.textMuted,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        HorizontalDivider(
            thickness = 1.dp,
            color = tokens.borderHairline,
            modifier = Modifier.padding(start = 70.dp),
        )
    }
}

@Composable
private fun QuietRowBadge(
    label: String,
    textColor: Color,
    bgColor: Color,
    borderColor: Color,
) {
    val tokens = FreeDishThemeDefaults.tokens
    Box(
        modifier = Modifier
            .height(18.dp)
            .clip(RoundedCornerShape(tokens.radiusXs))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(tokens.radiusXs))
            .padding(horizontal = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            color = textColor,
            maxLines = 1,
        )
    }
}
