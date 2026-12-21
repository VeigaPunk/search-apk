package com.searchapk.app.ui.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.searchapk.app.AppContainer
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Focus
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.Session
import com.searchapk.app.core.ThemeMode
import com.searchapk.app.ui.components.AppWordmark
import com.searchapk.app.ui.components.AskBar
import com.searchapk.app.ui.components.ErrorNotice
import com.searchapk.app.ui.components.providerStatuses
import com.searchapk.app.ui.theme.AppTheme
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(
    container: AppContainer,
    onOpenThread: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onAddProvider: (Provider) -> Unit,
) {
    val viewModel = viewModel { HomeViewModel(container.engine, container.settings, createSavedStateHandle()) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val auth by container.auth.state.collectAsStateWithLifecycle()
    // A fresh hand on each new visit, but the same order after configuration changes.
    val suggestions = rememberSaveable { HomeSuggestions.shuffled().map { it.text } }
        .mapNotNull { text -> HomeSuggestions.firstOrNull { it.text == text } }
    var choosingProvider by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    val openThread by rememberUpdatedState(onOpenThread)
    LaunchedEffect(viewModel) { viewModel.openThread.collect { openThread(it) } }
    LaunchedEffect(viewModel) {
        container.sharedQuestion.filterNotNull().collect { question ->
            viewModel.addShared(question)
            container.sharedQuestion.compareAndSet(question, null)
        }
    }

    Box(Modifier.fillMaxSize()) {
        HomeContent(
            state = state,
            query = viewModel.query,
            auth = auth,
            suggestions = suggestions,
            onQueryChange = viewModel::onQueryChange,
            onSubmit = viewModel::submit,
            onSuggestion = viewModel::submitSuggestion,
            onModeChange = viewModel::onModeChange,
            onFocusChange = viewModel::onFocusChange,
            onProviders = { choosingProvider = true },
            onAccount = onOpenSettings,
        )
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).imePadding().padding(horizontal = 12.dp, vertical = 8.dp))
    }

    val signedIn = auth as? AuthState.SignedIn
    if (choosingProvider && signedIn != null) {
        ProviderSheet(
            providers = providerStatuses(signedIn),
            onSwitch = { provider ->
                choosingProvider = false
                if (provider != signedIn.session.provider) {
                    scope.launch { switchProvider(container.auth, provider)?.let { snackbar.showSnackbar(it) } }
                }
            },
            onSignIn = { provider ->
                choosingProvider = false
                onAddProvider(provider)
            },
            onDismiss = { choosingProvider = false },
        )
    }
}

private const val TAGLINE = "Answers from the live web, with sources."

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeContent(
    state: HomeUiState,
    query: String,
    auth: AuthState,
    suggestions: List<Suggestion>,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onSuggestion: (String) -> Unit,
    onModeChange: (SearchMode) -> Unit,
    onFocusChange: (Focus) -> Unit,
    onProviders: () -> Unit,
    onAccount: () -> Unit,
    imeVisible: Boolean = WindowInsets.isImeVisible,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Height of the tab's content area before the keyboard takes its share.
        val suggestionCount = if (maxHeight < 560.dp) 3 else 4
        Column(Modifier.fillMaxSize().imePadding()) {
            // Header, hero and suggestions share what the ask bar leaves, so a short window (landscape,
            // a large font, the keyboard) squeezes them out instead of the ask bar's controls.
            Column(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                // The pill gives way (its label is cut short) so the account button always fits whole.
                Row(
                    Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val session = (auth as? AuthState.SignedIn)?.session
                    Box(Modifier.weight(1f).padding(end = 8.dp)) {
                        if (session != null) ProviderPill(session.provider, onClick = onProviders)
                    }
                    AccountButton(auth, onClick = onAccount)
                }

                HomeHero(Modifier.weight(1f).fillMaxWidth())

                AnimatedVisibility(
                    visible = query.isEmpty() && !imeVisible,
                    enter = fadeIn(tween(200)) + expandVertically(tween(220)),
                    exit = fadeOut(tween(120)) + shrinkVertically(tween(180)),
                ) {
                    SuggestionList(
                        suggestions = suggestions.take(suggestionCount),
                        enabled = !state.submitting,
                        onSuggestion = onSuggestion,
                    )
                }
            }

            state.error?.let { message ->
                ErrorNotice(
                    message,
                    Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp),
                    actionLabel = "Retry",
                    onAction = onSubmit,
                )
            }

            AskBar(
                value = query,
                onValueChange = onQueryChange,
                onSubmit = onSubmit,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 12.dp),
                mode = state.mode,
                onModeChange = onModeChange,
                focus = state.focus,
                onFocusChange = onFocusChange,
            )
        }
    }
}

private enum class HeroSize { FULL, COMPACT, HIDDEN }

/** Wordmark and tagline centred in whatever height is left; steps down as the keyboard takes room. */
@Composable
private fun HomeHero(modifier: Modifier) {
    val colors = AppTheme.colors
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val size = when {
            maxHeight >= 132.dp -> HeroSize.FULL
            maxHeight >= 52.dp -> HeroSize.COMPACT
            else -> HeroSize.HIDDEN
        }
        AnimatedContent(
            targetState = size,
            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
            contentAlignment = Alignment.Center,
            label = "home-hero",
        ) { target ->
            when (target) {
                HeroSize.FULL -> Column(
                    Modifier.padding(horizontal = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AppWordmark(height = 44.dp)
                    Spacer(Modifier.height(14.dp))
                    Text(
                        TAGLINE,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textMuted,
                        textAlign = TextAlign.Center,
                    )
                }
                HeroSize.COMPACT -> AppWordmark(height = 28.dp)
                HeroSize.HIDDEN -> Spacer(Modifier)
            }
        }
    }
}

/**
 * "Try asking" and as many whole suggestions as fit the height it is given; rows that do not fit
 * are left out rather than cut, and the heading goes too when not even one row fits.
 */
@Composable
private fun SuggestionList(suggestions: List<Suggestion>, enabled: Boolean, onSuggestion: (String) -> Unit) {
    val colors = AppTheme.colors
    Layout(
        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
        content = {
            Text(
                "Try asking",
                style = MaterialTheme.typography.labelMedium,
                color = colors.textSubtle,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 4.dp),
            )
            suggestions.forEach { suggestion ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        // A single-line suggestion would be 45dp tall; 48dp is the minimum touch target.
                        .heightIn(min = 48.dp)
                        .clickable(enabled = enabled, role = Role.Button, onClickLabel = "Ask") { onSuggestion(suggestion.text) }
                        .padding(horizontal = 24.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(suggestion.icon, contentDescription = null, tint = colors.textSubtle, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(14.dp))
                    Text(
                        suggestion.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
        val placeables = measurables.map { it.measure(loose) }
        var shown = 0
        var height = placeables.first().height
        while (shown + 1 < placeables.size && height + placeables[shown + 1].height <= constraints.maxHeight) {
            shown++
            height += placeables[shown].height
        }
        val visible = if (shown == 0) emptyList() else placeables.take(shown + 1)
        layout(constraints.maxWidth, visible.sumOf { it.height }) {
            var y = 0
            visible.forEach {
                it.placeRelative(0, y)
                y += it.height
            }
        }
    }
}

@Composable
private fun HomePreview(
    theme: ThemeMode,
    state: HomeUiState = HomeUiState(mode = SearchMode.SEARCH),
    query: String = "",
    auth: AuthState = AuthState.SignedIn(Session.Account(Provider.EXA, "Ada Lovelace", "ada@example.com", null)),
    imeVisible: Boolean = false,
) {
    AppTheme(theme) {
        Surface(color = MaterialTheme.colorScheme.background) {
            HomeContent(
                state = state,
                query = query,
                auth = auth,
                suggestions = HomeSuggestions,
                onQueryChange = {},
                onSubmit = {},
                onSuggestion = {},
                onModeChange = {},
                onFocusChange = {},
                onProviders = {},
                onAccount = {},
                imeVisible = imeVisible,
            )
        }
    }
}

@Preview(name = "Home · light", widthDp = 390, heightDp = 720)
@Composable
private fun HomeLightPreview() = HomePreview(ThemeMode.LIGHT)

@Preview(name = "Home · dark, API key", widthDp = 390, heightDp = 720)
@Composable
private fun HomeDarkPreview() = HomePreview(ThemeMode.DARK, auth = AuthState.SignedIn(Session.ApiKey(Provider.EXA, "…9f2c")))

@Preview(name = "Home · narrow, large font", widthDp = 320, heightDp = 640, fontScale = 2f)
@Composable
private fun HomeNarrowPreview() = HomePreview(
    ThemeMode.LIGHT,
    auth = AuthState.SignedIn(Session.ApiKey(Provider.BRAVE, "…9f2c")),
)

@Preview(name = "Home · failed ask", widthDp = 390, heightDp = 720)
@Composable
private fun HomeErrorPreview() = HomePreview(
    ThemeMode.LIGHT,
    state = HomeUiState(mode = SearchMode.PRO, error = "This key is out of credits. Add credits to keep searching."),
    query = "How do large language models actually work?",
)

@Preview(name = "Home · small screen, keyboard open", widthDp = 360, heightDp = 300)
@Composable
private fun HomeKeyboardPreview() = HomePreview(ThemeMode.DARK, query = "Best hikes near", imeVisible = true)
