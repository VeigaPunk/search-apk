package com.searchapk.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.BrightnessAuto
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.TextAutoSize
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.searchapk.app.AppContainer
import com.searchapk.app.core.AppSettings
import com.searchapk.app.core.AuthRepository
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.Session
import com.searchapk.app.core.SettingsRepository
import com.searchapk.app.core.ThemeMode
import com.searchapk.app.core.ThreadRepository
import com.searchapk.app.core.savesHistory
import com.searchapk.app.BuildConfig
import com.searchapk.app.ui.components.ProviderMark
import com.searchapk.app.ui.components.ProviderStatus
import com.searchapk.app.ui.components.icon
import com.searchapk.app.ui.components.providerStatuses
import com.searchapk.app.ui.theme.AppTheme
import kotlinx.coroutines.CancellationException
import com.searchapk.app.ui.theme.JetBrainsMono
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val STOP_SAVING_KEY = "stop_saving"

internal class SettingsViewModel(
    private val auth: AuthRepository,
    private val settingsRepo: SettingsRepository,
    private val threads: ThreadRepository,
    /** Keeps an open "Stop saving" question across process death. */
    private val savedState: SavedStateHandle,
) : ViewModel() {
    val authState: StateFlow<AuthState> = auth.state
    val settings: StateFlow<AppSettings> = settingsRepo.settings
    /** Null until the stored threads have been read, so the count never claims an empty history early. */
    val threadCount: StateFlow<Int?> = combine(threads.threads, threads.loaded) { all, ready -> if (ready) all.size else null }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            if (threads.loaded.value) threads.threads.value.size else null,
        )

    /** Every provider, signed in or not, with the active one marked. */
    val providers: StateFlow<List<ProviderStatus>> = auth.state.map(::providerStatuses)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), providerStatuses(auth.state.value))

    /** The provider being signed out of; one sign-out runs at a time. */
    var signingOut by mutableStateOf<Provider?>(null)
        private set

    fun setTheme(theme: ThemeMode) {
        viewModelScope.launch { settingsRepo.update { it.copy(theme = theme) } }
    }

    /**
     * The provider whose "Save history" switch was turned off and waits for the user to confirm.
     * State, not a one-off event: a rotation or a recreated process asks the same question again
     * until it is answered, and once answered it is never asked again by itself.
     */
    var stopSavingAsked by mutableStateOf(
        savedState.get<String>(STOP_SAVING_KEY)?.let { name -> Provider.entries.firstOrNull { it.name == name } },
    )
        private set

    /** Turning saving on keeps [provider]'s answers from now on, at once; turning it off asks first. */
    fun setSavesHistory(provider: Provider, save: Boolean) {
        if (save) {
            viewModelScope.launch { settingsRepo.update { it.copy(unsavedProviders = it.unsavedProviders - provider) } }
        } else {
            askStopSaving(provider)
        }
    }

    /** Stops keeping the asked provider's answers; those already stored leave the Library. */
    fun confirmStopSaving() {
        val provider = stopSavingAsked ?: return
        askStopSaving(null)
        viewModelScope.launch { settingsRepo.update { it.copy(unsavedProviders = it.unsavedProviders + provider) } }
    }

    fun cancelStopSaving() = askStopSaving(null)

    private fun askStopSaving(provider: Provider?) {
        stopSavingAsked = provider
        savedState[STOP_SAVING_KEY] = provider?.name
    }

    fun setDefaultMode(mode: SearchMode) {
        viewModelScope.launch { settingsRepo.update { it.copy(defaultMode = mode) } }
    }

    private val noticeChannel = Channel<String>(Channel.BUFFERED)

    /** One-off messages for the snackbar; each is delivered once, so a rotation does not repeat it. */
    val notices: Flow<String> = noticeChannel.receiveAsFlow()

    fun clearHistory() {
        viewModelScope.launch {
            val message = try {
                threads.clear()
                "History cleared"
            } catch (e: CancellationException) {
                throw e
            } catch (e: SearchException) {
                e.message
            }
            message?.let(noticeChannel::trySend)
        }
    }

    /** Makes [provider] the one new questions and Discover go to. */
    fun switchTo(provider: Provider) {
        viewModelScope.launch {
            try {
                auth.switchTo(provider)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SearchException) {
                e.message?.let(noticeChannel::trySend)
            }
        }
    }

    /**
     * Signs out of [provider] only. When it was the active one and another provider stays signed
     * in, the notice names the provider that answers from now on. Signing out of the last one
     * needs no notice: the app goes back to the sign-in screen.
     */
    fun signOut(provider: Provider) {
        if (signingOut != null) return
        signingOut = provider
        viewModelScope.launch {
            try {
                val wasActive = (auth.state.value as? AuthState.SignedIn)?.session?.provider == provider
                auth.signOut(provider)
                val next = (auth.state.value as? AuthState.SignedIn)?.session?.provider
                if (wasActive && next != null) {
                    noticeChannel.trySend("Signed out of ${provider.label}. Now searching with ${next.label}.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SearchException) {
                e.message?.let(noticeChannel::trySend)
            } finally {
                signingOut = null
            }
        }
    }
}

/**
 * Providers, the active provider's answer route, appearance, default search mode, history and about.
 * Edge-to-edge: the top bar takes the status bar, the list scrolls under the navigation bar.
 */
@Composable
fun SettingsScreen(container: AppContainer, onBack: () -> Unit, onAddProvider: (Provider) -> Unit) {
    val vm = viewModel { SettingsViewModel(container.auth, container.settings, container.threads, createSavedStateHandle()) }
    val auth by vm.authState.collectAsStateWithLifecycle()
    val providers by vm.providers.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val threadCount by vm.threadCount.collectAsStateWithLifecycle()
    val version = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(vm) {
        vm.notices.collect { snackbar.showSnackbar(it) }
    }

    SettingsContent(
        providers = providers,
        active = (auth as? AuthState.SignedIn)?.session,
        settings = settings,
        threadCount = threadCount,
        version = version,
        signingOut = vm.signingOut,
        stopSavingAsked = vm.stopSavingAsked,
        snackbar = snackbar,
        onBack = onBack,
        onTheme = vm::setTheme,
        onDefaultMode = vm::setDefaultMode,
        onClearHistory = vm::clearHistory,
        onSwitch = vm::switchTo,
        onSignOut = vm::signOut,
        onAddProvider = onAddProvider,
        onSaveHistory = vm::setSavesHistory,
        onConfirmStopSaving = vm::confirmStopSaving,
        onCancelStopSaving = vm::cancelStopSaving,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsContent(
    providers: List<ProviderStatus>,
    /** The active provider's session; its answer route is described. */
    active: Session?,
    settings: AppSettings,
    /** Null while the stored threads are still being read. */
    threadCount: Int?,
    version: String,
    /** The provider being signed out of, if any. */
    signingOut: Provider?,
    /** The provider whose "Save history" switch was turned off and waits for confirmation, if any. */
    stopSavingAsked: Provider?,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onTheme: (ThemeMode) -> Unit,
    onDefaultMode: (SearchMode) -> Unit,
    onClearHistory: () -> Unit,
    onSwitch: (Provider) -> Unit,
    onSignOut: (Provider) -> Unit,
    onAddProvider: (Provider) -> Unit,
    onSaveHistory: (Provider, save: Boolean) -> Unit,
    onConfirmStopSaving: () -> Unit,
    onCancelStopSaving: () -> Unit,
) {
    val colors = AppTheme.colors
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    // The provider's name (not a secret), looked up again when the dialog shows.
    var confirmSignOut by rememberSaveable { mutableStateOf<String?>(null) }
    var showLicenses by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        containerColor = colors.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("Settings", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() }) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = colors.background,
                    scrolledContainerColor = colors.background,
                    titleContentColor = colors.textPrimary,
                    navigationIconContentColor = colors.textPrimary,
                ),
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(horizontal = 16.dp)
                .padding(top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            Section("Providers") {
                providers.forEachIndexed { index, status ->
                    if (index > 0) RowDivider()
                    ProviderRow(
                        status = status,
                        signingOut = signingOut == status.provider,
                        signOutEnabled = signingOut == null,
                        onSelect = { onSwitch(status.provider) },
                        onSignOut = { confirmSignOut = status.provider.name },
                        onSignIn = { onAddProvider(status.provider) },
                    )
                    SaveHistoryRow(
                        provider = status.provider,
                        saved = settings.savesHistory(status.provider),
                        onChange = { save -> onSaveHistory(status.provider, save) },
                    )
                }
            }

            if (active != null) {
                Section("Answers") { AnswersRow(active) }
            }

            Section("Appearance") {
                ThemeSelector(settings.theme, onTheme, Modifier.padding(16.dp))
            }

            Section("Default search mode") {
                SearchMode.entries.forEachIndexed { index, mode ->
                    if (index > 0) RowDivider()
                    SettingRow(
                        icon = mode.icon,
                        title = mode.label,
                        subtitle = mode.description,
                        selected = mode == settings.defaultMode,
                        role = Role.RadioButton,
                        onClick = { onDefaultMode(mode) },
                        trailing = {
                            if (mode == settings.defaultMode) {
                                Icon(Icons.Outlined.Check, contentDescription = null, tint = colors.accent, modifier = Modifier.size(20.dp))
                            }
                        },
                    )
                }
            }

            Section("History") {
                SettingRow(
                    icon = Icons.Outlined.DeleteOutline,
                    title = "Clear history",
                    subtitle = when (threadCount) {
                        null -> "Delete all threads on this device"
                        0 -> "No threads on this device"
                        1 -> "Delete the 1 thread on this device"
                        else -> "Delete all $threadCount threads on this device"
                    },
                    // Unknown (still loading) is not empty: clearing waits for the load.
                    enabled = threadCount != 0,
                    onClick = { confirmClear = true },
                )
            }

            Section("About") {
                // Like ErrorNotice: when the row is narrow for the font scale, the value goes under the
                // label instead of squeezing it until words break.
                BoxWithConstraints {
                    val stacked = maxWidth < 300.dp * LocalDensity.current.fontScale
                    SettingRow(
                        icon = Icons.Outlined.Info,
                        title = "Version",
                        subtitle = version.takeIf { stacked },
                        trailing = { if (!stacked) Text(version, style = MaterialTheme.typography.bodyMedium, color = colors.textMuted) },
                    )
                }
                RowDivider()
                SettingRow(
                    icon = Icons.Outlined.Description,
                    title = "Open-source licences",
                    onClick = { showLicenses = true },
                    trailing = {
                        Icon(
                            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                            contentDescription = null,
                            tint = colors.textSubtle,
                            modifier = Modifier.size(20.dp),
                        )
                    },
                )
            }
        }
    }

    if (confirmClear) {
        ConfirmDialog(
            title = "Clear history?",
            text = "Every thread on this device will be deleted. This can't be undone.",
            confirmLabel = "Clear history",
            onConfirm = {
                confirmClear = false
                onClearHistory()
            },
            onDismiss = { confirmClear = false },
        )
    }
    val signOutOf = confirmSignOut?.let { name -> providers.firstOrNull { it.provider.name == name && it.session != null } }
    if (signOutOf != null) {
        ConfirmDialog(
            title = "Sign out of ${signOutOf.provider.label}?",
            text = signOutText(signOutOf.session),
            confirmLabel = "Sign out",
            onConfirm = {
                confirmSignOut = null
                onSignOut(signOutOf.provider)
            },
            onDismiss = { confirmSignOut = null },
        )
    }
    if (stopSavingAsked != null) {
        ConfirmDialog(
            title = "Stop saving ${stopSavingAsked.label} answers?",
            text = "Answers from ${stopSavingAsked.label} already saved on this device will be removed from the Library. " +
                "They stay on screen until you close the app.",
            confirmLabel = "Stop saving",
            onConfirm = onConfirmStopSaving,
            onDismiss = onCancelStopSaving,
        )
    }
    if (showLicenses) LicensesSheet(onDismiss = { showLicenses = false })
}

/**
 * One provider. Signed in: its session line, selectable to make it the active one, and Sign out.
 * Not signed in: the whole row opens its sign-in.
 */
@Composable
private fun ProviderRow(
    status: ProviderStatus,
    signingOut: Boolean,
    signOutEnabled: Boolean,
    onSelect: () -> Unit,
    onSignOut: () -> Unit,
    onSignIn: () -> Unit,
) {
    val colors = AppTheme.colors
    val session = status.session
    val active = status.active
    // Selection is one node and Sign out its sibling, never a button nested inside a clickable row.
    val selection: @Composable (Modifier) -> Unit = { modifier ->
        Row(
            modifier
                .heightIn(min = 56.dp)
                .then(
                    if (session != null) {
                        Modifier.selectable(selected = active, role = Role.RadioButton, onClick = onSelect)
                    } else {
                        Modifier.clickable(role = Role.Button, onClickLabel = "Sign in to ${status.provider.label}", onClick = onSignIn)
                    },
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProviderMark(
                status.provider,
                size = 32.dp,
                container = if (active) colors.accent else colors.surfaceSunken,
                content = if (active) colors.onAccent else colors.textMuted,
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        status.provider.label,
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (active) {
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Outlined.Check, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
                    }
                }
                Text(
                    session?.let(::sessionLine) ?: "Not signed in",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (session == null) {
                    Text(
                        "Sign in",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.accent,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
    val signOut: @Composable (Modifier) -> Unit = { modifier ->
        TextButton(
            onClick = onSignOut,
            enabled = signOutEnabled,
            modifier = modifier.semantics { contentDescription = "Sign out of ${status.provider.label}" },
        ) {
            if (signingOut) {
                CircularProgressIndicator(Modifier.size(16.dp), color = colors.textMuted, strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text(
                "Sign out",
                style = MaterialTheme.typography.labelLarge,
                color = colors.danger.copy(alpha = if (signOutEnabled) 1f else 0.45f),
            )
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)) {
        // Like the version row: when the row is narrow for the font scale, Sign out goes under the
        // provider instead of squeezing its name until words break.
        val stacked = maxWidth < 300.dp * LocalDensity.current.fontScale
        if (stacked) {
            Column(Modifier.fillMaxWidth()) {
                selection(Modifier.fillMaxWidth())
                if (session != null) signOut(Modifier.padding(start = 34.dp))
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                selection(Modifier.weight(1f))
                if (session != null) signOut(Modifier)
            }
        }
    }
}

/**
 * A provider's "Save history" switch, indented under its name. The whole row toggles; like the
 * provider row, when it is narrow for the font scale the switch goes under the text.
 */
@Composable
private fun SaveHistoryRow(provider: Provider, saved: Boolean, onChange: (save: Boolean) -> Unit) {
    val colors = AppTheme.colors
    BoxWithConstraints {
        val stacked = maxWidth < 300.dp * LocalDensity.current.fontScale
        // The row carries the role and the state; the switch only draws them.
        val switch: @Composable () -> Unit = { Switch(checked = saved, onCheckedChange = null) }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(value = saved, role = Role.Switch, onValueChange = onChange)
                .semantics { stateDescription = if (saved) "On" else "Off" }
                .padding(start = 62.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Save history",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textPrimary,
                    modifier = Modifier.semantics { contentDescription = "Save ${provider.label} history" },
                )
                Text(
                    if (saved) "Answers are kept in the Library" else "Answers are shown but not kept",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
                if (provider == Provider.BRAVE) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "Brave's API terms allow keeping results only on a plan with storage rights.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSubtle,
                    )
                }
                if (stacked) {
                    Spacer(Modifier.height(8.dp))
                    switch()
                }
            }
            if (!stacked) {
                Spacer(Modifier.width(12.dp))
                switch()
            }
        }
    }
}

/** Where the active provider sends questions. */
@Composable
private fun AnswersRow(session: Session) {
    val colors = AppTheme.colors
    val route = answerRoute(session)
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
        Icon(route.icon, contentDescription = null, tint = colors.accent, modifier = Modifier.padding(top = 2.dp).size(20.dp))
        Spacer(Modifier.width(14.dp))
        Column {
            Text(route.title, style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
            Spacer(Modifier.height(4.dp))
            Text(route.explanation, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
        }
    }
}

private class AnswerRoute(val icon: ImageVector, val title: String, val explanation: String)

/** Where questions go for this provider and credential type. Parallel's account sign-in yields an API key, so both routes match. */
private fun answerRoute(session: Session): AnswerRoute = when (session.provider) {
    Provider.EXA -> when (session) {
        is Session.Account -> AnswerRoute(
            Icons.Outlined.Hub,
            "Exa Agent over MCP",
            "Questions go to Exa's agent at mcp.exa.ai, which searches, reads sources and writes the answer on your account's plan.",
        )
        is Session.ApiKey -> AnswerRoute(
            Icons.Outlined.Bolt,
            "Streamed /answer",
            "Answers stream from api.exa.ai/answer with citations as they arrive. Each question uses this key's credits.",
        )
    }
    Provider.PARALLEL -> AnswerRoute(
        Icons.Outlined.Bolt,
        "Parallel Responses API",
        "Questions go to Parallel's Responses API at api.parallel.ai, which searches the web and streams an answer " +
            "with citations. Each question uses " +
            (if (session is Session.Account) "the credits of the key your account issued." else "this key's credits."),
    )
    Provider.BRAVE -> AnswerRoute(
        Icons.Outlined.Language,
        "Brave Search API",
        "Questions go to api.search.brave.com. When this key's plan includes Answers, Brave writes a cited answer; " +
            "otherwise you get the top search results. Each question counts toward the plan's usage.",
    )
}

@Composable
private fun ThemeSelector(selected: ThemeMode, onSelect: (ThemeMode) -> Unit, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    val options = listOf(
        Triple(ThemeMode.SYSTEM, "System", Icons.Outlined.BrightnessAuto),
        Triple(ThemeMode.LIGHT, "Light", Icons.Outlined.LightMode),
        Triple(ThemeMode.DARK, "Dark", Icons.Outlined.DarkMode),
    )
    val labelStyle = MaterialTheme.typography.labelLarge
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // An icon only when it leaves room for the widest label at full size (segment minus padding,
        // borders, the 18dp icon and its 8dp gap); otherwise the words keep the room and the padding narrows.
        val widestLabel = remember(labelStyle, density) {
            options.maxOf { (_, label, _) -> measurer.measure(label, labelStyle, maxLines = 1).size.width }
        }
        val segment = maxWidth / options.size
        val withIcons = with(density) { widestLabel.toDp() } + 26.dp <= segment - 26.dp
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { index, (mode, label, icon) ->
                SegmentedButton(
                    selected = mode == selected,
                    onClick = { onSelect(mode) },
                    shape = SegmentedButtonDefaults.itemShape(index, options.size),
                    icon = { if (withIcons) Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    contentPadding = if (withIcons) SegmentedButtonDefaults.ContentPadding else PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = colors.accentSoft,
                        activeContentColor = colors.accent,
                        activeBorderColor = colors.borderStrong,
                        inactiveContainerColor = Color.Transparent,
                        inactiveContentColor = colors.textMuted,
                        inactiveBorderColor = colors.borderStrong,
                    ),
                ) {
                    // Monospace labels are wide: shrink rather than wrap "System" inside its segment.
                    Text(
                        label,
                        style = labelStyle,
                        maxLines = 1,
                        autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = labelStyle.fontSize),
                    )
                }
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        Text(
            title,
            style = MaterialTheme.typography.labelMedium,
            color = AppTheme.colors.textMuted,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp).semantics { heading() },
        )
        Card(content = content)
    }
}

@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) {
    val colors = AppTheme.colors
    val shape = MaterialTheme.shapes.medium
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceRaised)
            .border(1.dp, colors.border, shape),
        content = content,
    )
}

@Composable
private fun RowDivider() {
    HorizontalDivider(Modifier.padding(start = 16.dp), thickness = Dp.Hairline, color = AppTheme.colors.border)
}

@Composable
private fun SettingRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    tint: Color = AppTheme.colors.textPrimary,
    enabled: Boolean = true,
    selected: Boolean = false,
    role: Role = Role.Button,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
) {
    val colors = AppTheme.colors
    val alpha = if (enabled) 1f else 0.45f
    val interaction = if (onClick == null) {
        Modifier
    } else if (role == Role.RadioButton) {
        Modifier.selectable(selected = selected, enabled = enabled, role = role, onClick = onClick)
    } else {
        Modifier.clickable(enabled = enabled, role = role, onClick = onClick)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(interaction)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = (if (selected) colors.accent else if (tint == colors.textPrimary) colors.textMuted else tint).copy(alpha = alpha),
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = tint.copy(alpha = alpha))
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.textMuted.copy(alpha = alpha))
            }
        }
        Spacer(Modifier.width(12.dp))
        trailing()
    }
}

@Composable
private fun ConfirmDialog(title: String, text: String, confirmLabel: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val colors = AppTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceRaised,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textMuted,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = { Text(text, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(confirmLabel, style = MaterialTheme.typography.labelLarge, color = colors.danger)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", style = MaterialTheme.typography.labelLarge, color = colors.textPrimary)
            }
        },
    )
}

/**
 * Every licence text the APK bundles, as one scrolling list. Each entry opens its text in place,
 * so later entries stay reachable without scrolling through an earlier licence first.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LicensesSheet(onDismiss: () -> Unit) {
    val colors = AppTheme.colors
    var expanded by rememberSaveable { mutableStateOf(listOf<String>()) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surfaceRaised,
    ) {
        LazyColumn(
            Modifier.fillMaxWidth().statusBarsPadding(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "title") {
                Text(
                    "Open-source licences",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.textPrimary,
                    modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp).semantics { heading() },
                )
            }
            items(LicenseEntries, key = { it.asset }) { entry ->
                val open = entry.asset in expanded
                LicenseRow(
                    entry = entry,
                    open = open,
                    onToggle = { expanded = if (open) expanded - entry.asset else expanded + entry.asset },
                )
            }
        }
    }
}

@Composable
private fun LicenseRow(entry: LicenseEntry, open: Boolean, onToggle: () -> Unit) {
    val colors = AppTheme.colors
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(role = Role.Button, onClickLabel = if (open) "Hide licence" else "Show licence", onClick = onToggle)
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                .padding(horizontal = 24.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(entry.title, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary, modifier = Modifier.semantics { heading() })
                Text(entry.summary, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
            }
            Spacer(Modifier.width(12.dp))
            Icon(
                Icons.Outlined.KeyboardArrowDown,
                contentDescription = null,
                tint = colors.textSubtle,
                modifier = Modifier.size(20.dp).rotate(if (open) 180f else 0f),
            )
        }
        if (open) {
            val context = LocalContext.current
            val text by produceState<String?>(null, entry.asset) {
                value = withContext(Dispatchers.IO) {
                    context.assets.open(entry.asset).bufferedReader().use { reflowLicenseText(it.readText()) }
                }
            }
            Text(
                text.orEmpty(),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMono),
                color = colors.textMuted,
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 12.dp)
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .background(colors.surfaceSunken)
                    .padding(14.dp),
            )
        }
    }
}

@Composable
private fun SettingsPreview(theme: ThemeMode, auth: AuthState.SignedIn, threadCount: Int = 12, signingOut: Provider? = null) {
    AppTheme(theme) {
        Surface(color = MaterialTheme.colorScheme.background) {
            SettingsContent(
                providers = providerStatuses(auth),
                active = auth.session,
                settings = AppSettings(theme = theme, defaultMode = SearchMode.PRO),
                threadCount = threadCount,
                version = "0.1.0 (1)",
                signingOut = signingOut,
                stopSavingAsked = null,
                snackbar = remember { SnackbarHostState() },
                onBack = {},
                onTheme = {},
                onDefaultMode = {},
                onClearHistory = {},
                onSwitch = {},
                onSignOut = {},
                onAddProvider = {},
                onSaveHistory = { _, _ -> },
                onConfirmStopSaving = {},
                onCancelStopSaving = {},
            )
        }
    }
}

private val PreviewExa = Session.Account(Provider.EXA, displayName = "Ada Lovelace", email = "ada@example.com", avatarUrl = null)
private val PreviewParallel = Session.Account(Provider.PARALLEL, displayName = null, email = null, avatarUrl = null)
private val PreviewBrave = Session.ApiKey(Provider.BRAVE, keyPreview = "••••3b2a")

@Preview(name = "Settings · Exa account only, light", widthDp = 393, heightDp = 1200)
@Composable
private fun SettingsExaAccountPreview() = SettingsPreview(ThemeMode.LIGHT, AuthState.SignedIn(PreviewExa))

@Preview(name = "Settings · three providers, Parallel active, dark", widthDp = 393, heightDp = 1200)
@Composable
private fun SettingsParallelAccountPreview() = SettingsPreview(
    ThemeMode.DARK,
    AuthState.SignedIn(PreviewParallel, listOf(PreviewExa, PreviewParallel, PreviewBrave)),
)

@Preview(name = "Settings · signing out of Brave Search, small, large font", widthDp = 320, heightDp = 1400, fontScale = 2f)
@Composable
private fun SettingsBraveKeyPreview() = SettingsPreview(
    ThemeMode.DARK,
    AuthState.SignedIn(PreviewBrave, listOf(PreviewExa, PreviewBrave)),
    threadCount = 0,
    signingOut = Provider.BRAVE,
)
