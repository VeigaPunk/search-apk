package com.searchapk.app.ui.discover

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Newspaper
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import com.searchapk.app.AppContainer
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Session
import com.searchapk.app.core.DiscoverItem
import com.searchapk.app.core.DiscoverTopic
import com.searchapk.app.core.ThemeMode
import com.searchapk.app.core.Provider
import com.searchapk.app.ui.components.ErrorNotice
import com.searchapk.app.ui.components.Favicon
import com.searchapk.app.ui.components.Skeleton
import com.searchapk.app.ui.home.AccountButton
import com.searchapk.app.ui.home.publishedLabel
import com.searchapk.app.ui.theme.AppColors
import com.searchapk.app.ui.theme.AppTheme
import com.searchapk.app.ui.thread.openLink
import kotlinx.coroutines.delay

@Composable
fun DiscoverScreen(container: AppContainer, onOpenThread: (String) -> Unit, onOpenSettings: () -> Unit) {
    val auth by container.auth.state.collectAsStateWithLifecycle()
    val viewModel = viewModel {
        DiscoverViewModel(container.backend, container.engine, container.settings, container.auth.state, createSavedStateHandle())
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val colors = AppTheme.colors

    val openThread by rememberUpdatedState(onOpenThread)
    LaunchedEffect(viewModel) { viewModel.openThread.collect { openThread(it) } }
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            nowMillis = System.currentTimeMillis()
        }
    }

    DiscoverContent(
        state = state,
        onSelectTopic = viewModel::selectTopic,
        onRefresh = viewModel::refresh,
        onOpenStory = viewModel::openStory,
        onOpenArticle = { url ->
            if (!openArticle(context, url, colors)) viewModel.showActionError("No app on this device can open web links.")
        },
        onDismissError = viewModel::dismissActionError,
        nowMillis = nowMillis,
        auth = auth,
        onAccount = onOpenSettings,
    )
}

/** Opens [url] with the same browser fallback used by source links. */
private fun openArticle(context: Context, url: String, colors: AppColors): Boolean =
    openLink(context, url, colors)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DiscoverContent(
    state: DiscoverUiState,
    onSelectTopic: (DiscoverTopic) -> Unit,
    onRefresh: () -> Unit,
    onOpenStory: (DiscoverItem) -> Unit,
    onOpenArticle: (String) -> Unit,
    onDismissError: () -> Unit,
    nowMillis: Long,
    auth: AuthState,
    onAccount: () -> Unit,
) {
    val colors = AppTheme.colors
    val feed = state.feed
    // One position per topic, saved with LazyListState's own saver across rotation and process death.
    val listStates = rememberSaveable(
        saver = mapSaver(
            save = { states -> states.mapKeys { (topic, _) -> topic.name }.mapValues { (_, state) -> with(LazyListState.Saver) { save(state) } } },
            restore = { saved ->
                mutableStateMapOf<DiscoverTopic, LazyListState>().apply {
                    saved.forEach { (topic, value) ->
                        @Suppress("UNCHECKED_CAST")
                        val restored = value?.let { (LazyListState.Saver as Saver<LazyListState, Any>).restore(it) } ?: return@forEach
                        put(DiscoverTopic.valueOf(topic), restored)
                    }
                }
            },
        ),
    ) { mutableStateMapOf<DiscoverTopic, LazyListState>() }
    val listState = listStates.getOrPut(state.topic) { LazyListState() }
    // The short skeleton would clamp a position restored after process death; it gets its own state.
    val skeletonState = remember { LazyListState() }
    val pullState = rememberPullToRefreshState()

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Discover",
                style = MaterialTheme.typography.headlineMedium,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            AccountButton(auth, onClick = onAccount)
        }
        TopicChips(selected = state.topic, onSelect = onSelectTopic)
        // Pinned above the feed so it is seen however far the list is scrolled.
        state.actionError?.let { message ->
            ErrorNotice(
                message,
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                actionLabel = "Dismiss",
                onAction = onDismissError,
            )
        }
        PullToRefreshBox(
            isRefreshing = feed.refreshing,
            onRefresh = onRefresh,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            state = pullState,
            indicator = {
                PullToRefreshDefaults.Indicator(
                    state = pullState,
                    isRefreshing = feed.refreshing,
                    modifier = Modifier.align(Alignment.TopCenter),
                    containerColor = colors.surfaceRaised,
                    color = colors.accent,
                )
            },
        ) {
            key(state.topic) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = if (feed.items != null) listState else skeletonState,
                    contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
                    userScrollEnabled = feed.items != null || feed.error != null,
                ) {
                    val items = feed.items
                    when {
                        items == null && feed.error != null -> item(key = "load-error", contentType = "error") {
                            ErrorNotice(feed.error, Modifier.padding(16.dp), actionLabel = "Retry", onAction = onRefresh)
                        }
                        items == null -> skeletonFeed()
                        else -> {
                            feed.error?.let { message ->
                                item(key = "refresh-error", contentType = "error") {
                                    ErrorNotice(
                                        message,
                                        Modifier.animateItem().padding(horizontal = 16.dp, vertical = 8.dp),
                                        actionLabel = "Retry",
                                        onAction = onRefresh,
                                    )
                                }
                            }
                            if (items.isEmpty()) {
                                item(key = "empty", contentType = "empty") { EmptyFeed(state.topic, onRefresh) }
                            }
                            itemsIndexed(items, key = { _, item -> item.url }, contentType = { i, _ -> if (i == 0) "hero" else "story" }) { index, item ->
                                val time = remember(item.publishedDate, nowMillis) { publishedLabel(item.publishedDate, nowMillis) }
                                val opening = state.openingUrl == item.url
                                if (index == 0) {
                                    HeroStory(item, time, opening, onOpen = { onOpenStory(item) }, onOpenArticle = { onOpenArticle(item.url) })
                                } else {
                                    if (index > 1) {
                                        HorizontalDivider(Modifier.padding(horizontal = 16.dp), thickness = Dp.Hairline, color = colors.border)
                                    }
                                    CompactStory(item, time, opening, onOpen = { onOpenStory(item) }, onOpenArticle = { onOpenArticle(item.url) })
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
private fun TopicChips(selected: DiscoverTopic, onSelect: (DiscoverTopic) -> Unit) {
    val colors = AppTheme.colors
    LazyRow(
        Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(DiscoverTopic.entries, key = { it.name }) { topic ->
            val isSelected = topic == selected
            Box(
                Modifier
                    .heightIn(min = 48.dp)
                    .clip(CircleShape)
                    .semantics { this.selected = isSelected }
                    .clickable(role = Role.Tab) { onSelect(topic) }
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .heightIn(min = 36.dp)
                        .clip(CircleShape)
                        .background(if (isSelected) colors.accentSoft else colors.background)
                        .border(1.dp, if (isSelected) colors.accentSoft else colors.border, CircleShape)
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        topic.label,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isSelected) colors.accent else colors.textMuted,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun HeroStory(item: DiscoverItem, time: String?, opening: Boolean, onOpen: () -> Unit, onOpenArticle: () -> Unit) {
    val colors = AppTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(MaterialTheme.shapes.large)
            .clickable(enabled = !opening, onClickLabel = "Ask about this story", role = Role.Button, onClick = onOpen)
            .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        if (item.image != null) {
            StoryImage(item, Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(MaterialTheme.shapes.medium), fallbackIconSize = 40.dp)
            Spacer(Modifier.height(14.dp))
        }
        Text(
            item.title,
            style = MaterialTheme.typography.headlineSmall,
            color = colors.textPrimary,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        item.summary?.takeIf { it.isNotBlank() }?.let { summary ->
            Spacer(Modifier.height(8.dp))
            Text(summary, style = MaterialTheme.typography.bodyMedium, color = colors.textMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(6.dp))
        StoryMeta(item, time, opening, onOpenArticle)
    }
}

@Composable
private fun CompactStory(item: DiscoverItem, time: String?, opening: Boolean, onOpen: () -> Unit, onOpenArticle: () -> Unit) {
    val colors = AppTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = !opening, onClickLabel = "Ask about this story", role = Role.Button, onClick = onOpen)
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
    ) {
        Row {
            Text(
                item.title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (item.image != null) {
                Spacer(Modifier.width(14.dp))
                StoryImage(item, Modifier.size(76.dp).clip(MaterialTheme.shapes.small), fallbackIconSize = 22.dp)
            }
        }
        item.summary?.takeIf { it.isNotBlank() }?.let { summary ->
            Spacer(Modifier.height(6.dp))
            Text(summary, style = MaterialTheme.typography.bodyMedium, color = colors.textMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(2.dp))
        StoryMeta(item, time, opening, onOpenArticle)
    }
}

/** Story image over a quiet fallback (the site's favicon on a sunken panel) that shows while loading or on failure. */
@Composable
private fun StoryImage(item: DiscoverItem, modifier: Modifier, fallbackIconSize: Dp) {
    Box(modifier.background(AppTheme.colors.surfaceSunken), contentAlignment = Alignment.Center) {
        Favicon(item.favicon, item.domain, size = fallbackIconSize)
        AsyncImage(
            model = item.image,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize(),
        )
    }
}

@Composable
private fun StoryMeta(item: DiscoverItem, time: String?, opening: Boolean, onOpenArticle: () -> Unit) {
    val colors = AppTheme.colors
    val style = MaterialTheme.typography.labelMedium
    Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Favicon(item.favicon, item.domain, size = 16.dp)
        Spacer(Modifier.width(8.dp))
        // Domain and time share the free width so the open-article button always sits at the end.
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(
                item.domain,
                style = style,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (time != null) {
                Text("  ·  $time", style = style, color = colors.textSubtle, maxLines = 1)
            }
        }
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            if (opening) {
                CircularProgressIndicator(Modifier.size(18.dp), color = colors.accent, strokeWidth = 2.dp)
            } else {
                IconButton(onClick = onOpenArticle) {
                    Icon(
                        Icons.AutoMirrored.Outlined.OpenInNew,
                        contentDescription = "Open article on ${item.domain}",
                        tint = colors.textSubtle,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

private fun LazyListScope.skeletonFeed() {
    item(key = "skeleton-hero", contentType = "skeleton-hero") {
        Column(Modifier.padding(16.dp)) {
            Skeleton(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(MaterialTheme.shapes.medium))
            Spacer(Modifier.height(16.dp))
            Skeleton(Modifier.fillMaxWidth(0.92f).height(22.dp))
            Spacer(Modifier.height(8.dp))
            Skeleton(Modifier.fillMaxWidth(0.6f).height(22.dp))
            Spacer(Modifier.height(14.dp))
            Skeleton(Modifier.fillMaxWidth().height(14.dp))
            Spacer(Modifier.height(8.dp))
            Skeleton(Modifier.fillMaxWidth(0.4f).height(12.dp))
        }
    }
    items(4, key = { "skeleton-$it" }, contentType = { "skeleton-story" }) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Column(Modifier.weight(1f)) {
                Skeleton(Modifier.fillMaxWidth().height(16.dp))
                Spacer(Modifier.height(8.dp))
                Skeleton(Modifier.fillMaxWidth(0.7f).height(16.dp))
                Spacer(Modifier.height(14.dp))
                Skeleton(Modifier.fillMaxWidth(0.35f).height(12.dp))
            }
            Spacer(Modifier.width(14.dp))
            Skeleton(Modifier.size(76.dp).clip(MaterialTheme.shapes.small))
        }
    }
}

@Composable
private fun EmptyFeed(topic: DiscoverTopic, onRefresh: () -> Unit) {
    val colors = AppTheme.colors
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 64.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Outlined.Newspaper, contentDescription = null, tint = colors.textSubtle, modifier = Modifier.size(28.dp))
        Spacer(Modifier.height(12.dp))
        Text(
            "No ${topic.label} stories right now",
            style = MaterialTheme.typography.titleMedium,
            color = colors.textPrimary,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(4.dp))
        TextButton(onClick = onRefresh) {
            Text("Refresh", style = MaterialTheme.typography.labelLarge, color = colors.accent)
        }
    }
}

private const val PREVIEW_NOW = 1_763_740_800_000L // 2025-11-21T16:00:00Z

private val PreviewStories = listOf(
    DiscoverItem(
        title = "Astronomers map the largest known structure in the early universe",
        url = "https://www.nature.com/articles/early-universe-structure",
        summary = "A survey of 1.2 million galaxies reveals a filament stretching 1.4 billion light-years, challenging models of how quickly matter clumped together.",
        image = "https://media.nature.com/early-universe.jpg",
        publishedDate = "2025-11-21T09:30:00.000Z",
    ),
    DiscoverItem(
        title = "EU agrees on common charger rules for laptops from 2026 | The Verge",
        url = "https://www.theverge.com/eu-usb-c-laptops",
        summary = "Manufacturers will have to ship laptops with USB-C charging and offer them without a charger in the box.",
        image = "https://cdn.theverge.com/usb-c.jpg",
        publishedDate = "2025-11-20T00:00:00.000Z",
    ),
    DiscoverItem(
        title = "Central banks signal a slower pace of rate cuts as inflation proves sticky",
        url = "https://www.reuters.com/markets/rates-outlook",
        summary = "Policy makers in the US and Europe said they want more evidence that price growth is cooling before easing further.",
        publishedDate = "2025-11-21T13:05:00.000Z",
    ),
    DiscoverItem(
        title = "The quiet comeback of the paper notebook",
        url = "https://www.theatlantic.com/culture/paper-notebooks",
        summary = "Sales of notebooks and fountain pens are rising among people who spend their working day on screens.",
        image = "https://cdn.theatlantic.com/notebook.jpg",
        publishedDate = "2025-11-17",
    ),
)

@Composable
private fun DiscoverPreview(theme: ThemeMode, state: DiscoverUiState) {
    AppTheme(theme) {
        Surface(color = MaterialTheme.colorScheme.background) {
            DiscoverContent(
                state = state,
                onSelectTopic = {},
                onRefresh = {},
                onOpenStory = {},
                onOpenArticle = {},
                onDismissError = {},
                nowMillis = PREVIEW_NOW,
                auth = AuthState.SignedIn(Session.ApiKey(Provider.EXA, "…9f2c")),
                onAccount = {},
            )
        }
    }
}

@Preview(name = "Discover · light", widthDp = 390, heightDp = 860)
@Composable
private fun DiscoverLightPreview() = DiscoverPreview(
    ThemeMode.LIGHT,
    DiscoverUiState(feeds = mapOf(DiscoverTopic.TOP to TopicFeed(items = PreviewStories))),
)

@Preview(name = "Discover · dark, opening a story", widthDp = 390, heightDp = 860)
@Composable
private fun DiscoverDarkPreview() = DiscoverPreview(
    ThemeMode.DARK,
    DiscoverUiState(
        topic = DiscoverTopic.TECH,
        feeds = mapOf(DiscoverTopic.TECH to TopicFeed(items = PreviewStories)),
        openingUrl = PreviewStories[2].url,
    ),
)

@Preview(name = "Discover · loading", widthDp = 390, heightDp = 760)
@Composable
private fun DiscoverLoadingPreview() = DiscoverPreview(ThemeMode.LIGHT, DiscoverUiState())

@Preview(name = "Discover · failed", widthDp = 390, heightDp = 480)
@Composable
private fun DiscoverErrorPreview() = DiscoverPreview(
    ThemeMode.DARK,
    DiscoverUiState(
        feeds = mapOf(DiscoverTopic.TOP to TopicFeed(error = "Too many requests right now. Try again in a minute.")),
    ),
)
