package com.searchapk.app.ui.thread

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.searchapk.app.core.AppSettings
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.Source
import com.searchapk.app.core.savesHistory
import com.searchapk.app.ui.components.AppMark
import com.searchapk.app.ui.components.Favicon
import com.searchapk.app.ui.components.ProviderMark
import com.searchapk.app.ui.components.Skeleton
import com.searchapk.app.ui.components.icon
import com.searchapk.app.ui.theme.AppTheme

/** Horizontal page margin shared by every section of a turn. */
internal val PageMargin: Dp = 20.dp

/** Most source cards shown inline; beyond this the last card becomes "+N more". */
private const val MAX_SOURCE_CARDS = 4

/** The question, set as the page title. */
@Composable
internal fun QuestionTitle(query: String, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    Column(modifier.fillMaxWidth().padding(horizontal = PageMargin).padding(top = 8.dp)) {
        SelectionContainer {
            Text(
                query,
                style = MaterialTheme.typography.headlineMedium,
                color = colors.textPrimary,
                modifier = Modifier.semantics { heading() },
            )
        }
    }
}

/** "Searching the web…" with a spinner and a highlight sweeping across the words. */
@Composable
internal fun ProgressLine(message: String?, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    Row(
        modifier.fillMaxWidth().padding(horizontal = PageMargin).padding(top = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(14.dp),
            color = colors.accent,
            trackColor = colors.accentSoft,
            strokeWidth = 2.dp,
            strokeCap = StrokeCap.Round,
        )
        AnimatedContent(
            targetState = message?.takeIf { it.isNotBlank() } ?: "Searching",
            transitionSpec = {
                (fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 2 }) togetherWith
                    (fadeOut(tween(160)) + slideOutVertically(tween(160)) { -it / 2 })
            },
            label = "progress-message",
        ) { text ->
            ShimmerText(text)
        }
    }
}

@Composable
private fun ShimmerText(text: String) {
    val colors = AppTheme.colors
    val sweep = rememberInfiniteTransition(label = "progress-shimmer").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1_600, easing = LinearEasing)),
        label = "progress-sweep",
    )
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = colors.textMuted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val band = size.width * 0.45f
                val x = -band + (size.width + 2 * band) * sweep.value
                drawRect(
                    Brush.horizontalGradient(
                        listOf(Color.Transparent, colors.textPrimary, Color.Transparent),
                        startX = x - band / 2,
                        endX = x + band / 2,
                    ),
                    blendMode = BlendMode.SrcAtop,
                )
            },
    )
}

/** Placeholder lines where the answer will appear. */
@Composable
internal fun AnswerSkeleton(modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = PageMargin),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AnswerHeader()
        Skeleton(Modifier.fillMaxWidth().height(14.dp))
        Skeleton(Modifier.fillMaxWidth(0.94f).height(14.dp))
        Skeleton(Modifier.fillMaxWidth(0.86f).height(14.dp))
        Skeleton(Modifier.fillMaxWidth(0.58f).height(14.dp))
    }
}

@Composable
internal fun AnswerSection(
    answer: String,
    sources: List<Source>,
    streaming: Boolean,
    onOpenLink: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = PageMargin)) {
        AnswerHeader()
        SelectionContainer {
            AnswerMarkdown(answer, sources, streaming, onOpenLink, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun AnswerHeader() {
    SectionHeader(
        label = "Answer",
        icon = { AppMark(size = 18.dp) },
        modifier = Modifier.padding(top = 20.dp, bottom = 4.dp),
    )
}

/** Small icon + label above a section ("Sources", "Answer", "Related"). */
@Composable
internal fun SectionHeader(
    label: String,
    icon: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = AppTheme.colors
    Row(
        modifier.fillMaxWidth().heightIn(min = 32.dp).semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) { icon() }
        Spacer(Modifier.width(10.dp))
        Text(label, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

@Composable
private fun SectionIcon(icon: ImageVector) {
    Icon(icon, contentDescription = null, tint = AppTheme.colors.textPrimary, modifier = Modifier.size(18.dp))
}

/** "Sources" header and a horizontal row of compact cards; the last card opens the full list when there are many. */
@Composable
internal fun SourcesSection(
    sources: List<Source>,
    onOpenSource: (Source) -> Unit,
    onShowAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AppTheme.colors
    val inline = if (sources.size > MAX_SOURCE_CARDS) sources.take(MAX_SOURCE_CARDS - 1) else sources
    val hidden = sources.size - inline.size
    Column(modifier.fillMaxWidth()) {
        SectionHeader(
            label = "Sources",
            icon = { SectionIcon(Icons.AutoMirrored.Outlined.LibraryBooks) },
            modifier = Modifier
                .padding(top = 12.dp)
                .clickable(role = Role.Button, onClickLabel = "Show all sources", onClick = onShowAll)
                .heightIn(min = 48.dp)
                .padding(horizontal = PageMargin),
            trailing = {
                Text("${sources.size}", style = MaterialTheme.typography.labelMedium, color = colors.textSubtle)
            },
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = PageMargin),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(inline.size, key = { inline[it].url + "#" + it }) { index ->
                SourceCard(inline[index], number = index + 1, onClick = { onOpenSource(inline[index]) })
            }
            if (hidden > 0) {
                item(key = "more") {
                    MoreSourcesCard(sources.drop(inline.size), onClick = onShowAll)
                }
            }
        }
    }
}

private val CardWidth = 164.dp
private val CardHeight = 88.dp
/** [CardHeight] minus the frame's vertical padding. */
private val CardContentHeight = 68.dp

/**
 * The content height every card in the row gets: [CardContentHeight], or three title lines when a
 * large font scale needs more, which covers a source card (two title lines and its domain row) and
 * the "more" card (its favicon stack and one label line), so the row stays one height.
 */
@Composable
private fun cardContentHeight(): Dp =
    maxOf(CardContentHeight, with(LocalDensity.current) { (MaterialTheme.typography.labelLarge.lineHeight * 3).toDp() })

@Composable
private fun CardFrame(onClick: () -> Unit, description: String, content: @Composable () -> Unit) {
    val colors = AppTheme.colors
    val shape = MaterialTheme.shapes.medium
    Box(
        Modifier
            .width(CardWidth)
            .heightIn(min = CardHeight)
            .clip(shape)
            .background(colors.surfaceRaised)
            .border(1.dp, colors.border, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        content()
    }
}

@Composable
private fun SourceCard(source: Source, number: Int, onClick: () -> Unit) {
    val colors = AppTheme.colors
    val title = source.title.ifBlank { source.domain }
    CardFrame(onClick, description = "Source $number: $title, ${source.domain}") {
        // No weights: the frame only has a minimum height, so a weighted title would collapse to nothing.
        Column(Modifier.heightIn(min = cardContentHeight()), verticalArrangement = Arrangement.SpaceBetween) {
            Text(
                title,
                style = MaterialTheme.typography.labelLarge,
                color = colors.textPrimary,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Favicon(source.favicon, source.domain, size = 16.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    source.domain,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(6.dp))
                Text("$number", style = MaterialTheme.typography.labelSmall, color = colors.textSubtle)
            }
        }
    }
}

@Composable
private fun MoreSourcesCard(rest: List<Source>, onClick: () -> Unit) {
    val colors = AppTheme.colors
    CardFrame(onClick, description = "Show ${rest.size} more sources") {
        Column(Modifier.heightIn(min = cardContentHeight()), verticalArrangement = Arrangement.SpaceBetween) {
            Box {
                // Overlapping favicons, each ringed in the card colour so they read as a stack.
                rest.distinctBy { it.domain }.take(4).forEachIndexed { index, source ->
                    Favicon(
                        source.favicon,
                        source.domain,
                        size = 20.dp,
                        modifier = Modifier
                            .offset(x = (index * 14).dp)
                            .border(2.dp, colors.surfaceRaised, CircleShape),
                    )
                }
            }
            Text("+${rest.size} more", style = MaterialTheme.typography.labelLarge, color = colors.textMuted)
        }
    }
}

/** Thumbnails from sources that carry an image; tapping one opens its source. Images that fail to load are left out. */
@Composable
internal fun ImageStrip(sources: List<Source>, onOpenSource: (Source) -> Unit, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    val shape = MaterialTheme.shapes.medium
    var broken by rememberSaveable(sources) { mutableStateOf(emptyList<Int>()) }
    val shown = sources.withIndex().filter { it.index !in broken }
    if (shown.isEmpty()) return
    LazyRow(
        modifier.fillMaxWidth().padding(top = 16.dp),
        contentPadding = PaddingValues(horizontal = PageMargin),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(shown, key = { (index, source) -> source.url + "#" + index }) { (index, source) ->
            AsyncImage(
                model = source.image,
                contentDescription = source.title.ifBlank { source.domain },
                contentScale = ContentScale.Crop,
                onError = { if (index !in broken) broken = broken + index },
                modifier = Modifier
                    .size(width = 148.dp, height = 104.dp)
                    .clip(shape)
                    .background(colors.surfaceSunken)
                    .clickable(role = Role.Image) { onOpenSource(source) },
            )
        }
    }
}

/** One row while the attribution and actions fit; the attribution otherwise moves to its own line below. */
@Composable
internal fun TurnActions(
    mode: SearchMode,
    provider: Provider?,
    saved: Boolean,
    canRewrite: Boolean,
    showRewrite: Boolean = true,
    /** The providers Rewrite offers in a menu; empty when it asks the active one at once. */
    rewriteWith: List<Provider>,
    settings: AppSettings,
    onShare: () -> Unit,
    onRewrite: (Provider?) -> Unit,
    onCopy: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AppTheme.colors
    FlowRow(
        modifier.fillMaxWidth().padding(start = PageMargin - 12.dp, end = PageMargin - 8.dp, top = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            QuietIconButton(Icons.Outlined.IosShare, "Share answer", onShare)
            if (showRewrite) {
                var choosing by remember { mutableStateOf(false) }
                Box {
                    QuietIconButton(
                        Icons.Outlined.Autorenew,
                        "Rewrite answer",
                        onClick = { if (rewriteWith.isEmpty()) onRewrite(null) else choosing = true },
                        enabled = canRewrite,
                    )
                    ProviderMenu("Rewrite with", rewriteWith, settings, choosing, onPick = onRewrite, onDismiss = { choosing = false })
                }
            }
            QuietIconButton(Icons.Outlined.ContentCopy, "Copy answer", onCopy)
        }
        Row(
            Modifier.heightIn(min = 48.dp).semantics(mergeDescendants = true) {
                contentDescription = answeredDescription(mode, provider, saved)
            },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(mode.icon, contentDescription = null, tint = colors.textSubtle, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text(
                answeredLabel(mode, provider, saved),
                style = MaterialTheme.typography.labelMedium,
                color = colors.textSubtle,
                textAlign = TextAlign.End,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Under a failed answer: asks another signed-in provider the same question, picked from a menu when there are several. */
@Composable
internal fun TryAnotherProvider(providers: List<Provider>, settings: AppSettings, onPick: (Provider) -> Unit, modifier: Modifier = Modifier) {
    var choosing by remember { mutableStateOf(false) }
    val only = providers.singleOrNull()
    Box(modifier) {
        TextButton(onClick = { if (only != null) onPick(only) else choosing = true }) {
            Text(
                if (only != null) "Try ${only.label}" else "Try another provider",
                style = MaterialTheme.typography.labelLarge,
                color = AppTheme.colors.accent,
            )
        }
        ProviderMenu("Answer with", providers, settings, choosing, onPick = onPick, onDismiss = { choosing = false })
    }
}

/** Picks who answers one question; the active provider stays as it is. Says whose answers are not kept. */
@Composable
private fun ProviderMenu(
    title: String,
    providers: List<Provider>,
    settings: AppSettings,
    expanded: Boolean,
    onPick: (Provider) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AppTheme.colors
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceRaised,
        shape = MaterialTheme.shapes.medium,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.labelMedium,
            color = colors.textMuted,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).semantics { heading() },
        )
        providers.forEach { provider ->
            DropdownMenuItem(
                text = {
                    Column {
                        Text(provider.label, color = colors.textPrimary)
                        if (!settings.savesHistory(provider)) {
                            Text("Not saved", style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                        }
                    }
                },
                leadingIcon = { ProviderMark(provider, size = 24.dp) },
                onClick = {
                    onDismiss()
                    onPick(provider)
                },
            )
        }
    }
}

@Composable
private fun QuietIconButton(icon: ImageVector, description: String, onClick: () -> Unit, enabled: Boolean = true) {
    val colors = AppTheme.colors
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(
            icon,
            contentDescription = description,
            tint = if (enabled) colors.textMuted else colors.textSubtle.copy(alpha = 0.5f),
            modifier = Modifier.size(20.dp),
        )
    }
}

/** Shown under a turn the user stopped; the partial answer stays above it. */
@Composable
internal fun StoppedNote(onRetry: () -> Unit, canRetry: Boolean, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    Row(
        modifier.fillMaxWidth().padding(start = PageMargin, end = PageMargin - 12.dp, top = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.StopCircle, contentDescription = null, tint = colors.textSubtle, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text("Stopped", style = MaterialTheme.typography.bodyMedium, color = colors.textMuted, modifier = Modifier.weight(1f))
        TextButton(onClick = onRetry, enabled = canRetry) {
            Text("Retry", style = MaterialTheme.typography.labelLarge, color = if (canRetry) colors.accent else colors.textSubtle)
        }
    }
}

/** Suggested follow-ups: full-width rows between hairlines, each asking in this thread. */
@Composable
internal fun RelatedSection(questions: List<String>, onAsk: (String) -> Unit, enabled: Boolean, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    Column(modifier.fillMaxWidth().padding(top = 28.dp)) {
        SectionHeader(
            label = "Related",
            icon = { SectionIcon(Icons.Outlined.Layers) },
            modifier = Modifier.padding(horizontal = PageMargin).padding(bottom = 6.dp),
        )
        questions.forEach { question ->
            HorizontalDivider(Modifier.padding(horizontal = PageMargin), thickness = Dp.Hairline, color = colors.border)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(enabled = enabled, role = Role.Button, onClickLabel = "Ask", onClick = { onAsk(question) })
                    .padding(horizontal = PageMargin, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    question,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (enabled) colors.textPrimary else colors.textSubtle,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(16.dp))
                Icon(Icons.Outlined.Add, contentDescription = null, tint = if (enabled) colors.accent else colors.textSubtle, modifier = Modifier.size(20.dp))
            }
        }
    }
}
