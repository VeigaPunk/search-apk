package com.searchapk.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.BrightnessAuto
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Language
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.TextAutoSize
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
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
import com.searchapk.app.BuildConfig
import com.searchapk.app.ui.components.ProviderMark
import com.searchapk.app.ui.components.icon
import com.searchapk.app.ui.theme.AppTheme
import kotlinx.coroutines.CancellationException
import com.searchapk.app.ui.theme.JetBrainsMono
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val FONT_LICENSE_ASSET = "licenses/JetBrainsMono-OFL.txt"
private const val APACHE_LICENSE_ASSET = "licenses/Apache-2.0.txt"
private const val PROTOBUF_LICENSE_ASSET = "licenses/protobuf-BSD-3-Clause.txt"

internal class SettingsViewModel(
    private val auth: AuthRepository,
    private val settingsRepo: SettingsRepository,
    private val threads: ThreadRepository,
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

    var signingOut by mutableStateOf(false)
        private set

    fun setTheme(theme: ThemeMode) {
        viewModelScope.launch { settingsRepo.update { it.copy(theme = theme) } }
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

    fun signOut() {
        if (signingOut) return
        signingOut = true
        viewModelScope.launch {
            try {
                auth.signOut()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SearchException) {
                e.message?.let(noticeChannel::trySend)
            } finally {
                signingOut = false
            }
        }
    }
}

/**
 * Account, answer route, appearance, default search mode, history, sign-out and about.
 * Edge-to-edge: the top bar takes the status bar, the list scrolls under the navigation bar.
 */
@Composable
fun SettingsScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { SettingsViewModel(container.auth, container.settings, container.threads) }
    val auth by vm.authState.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val threadCount by vm.threadCount.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val version = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(vm) {
        vm.notices.collect { snackbar.showSnackbar(it) }
    }

    SettingsContent(
        session = (auth as? AuthState.SignedIn)?.session,
        settings = settings,
        threadCount = threadCount,
        version = version,
        signingOut = vm.signingOut,
        snackbar = snackbar,
        onBack = onBack,
        onTheme = vm::setTheme,
        onDefaultMode = vm::setDefaultMode,
        onClearHistory = vm::clearHistory,
        onSignOut = vm::signOut,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsContent(
    session: Session?,
    settings: AppSettings,
    /** Null while the stored threads are still being read. */
    threadCount: Int?,
    version: String,
    signingOut: Boolean,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onTheme: (ThemeMode) -> Unit,
    onDefaultMode: (SearchMode) -> Unit,
    onClearHistory: () -> Unit,
    onSignOut: () -> Unit,
) {
    val colors = AppTheme.colors
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var confirmSignOut by rememberSaveable { mutableStateOf(false) }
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
            if (session != null) AccountCard(session)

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

            Section("Account") {
                SettingRow(
                    icon = Icons.AutoMirrored.Outlined.Logout,
                    title = session?.let { "Sign out of ${it.provider.label}" } ?: "Sign out",
                    tint = colors.danger,
                    enabled = !signingOut,
                    onClick = { confirmSignOut = true },
                    trailing = {
                        if (signingOut) CircularProgressIndicator(Modifier.size(18.dp), color = colors.textMuted, strokeWidth = 2.dp)
                    },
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
    if (confirmSignOut) {
        ConfirmDialog(
            title = session?.let { "Sign out of ${it.provider.label}?" } ?: "Sign out?",
            text = signOutText(session),
            confirmLabel = "Sign out",
            onConfirm = {
                confirmSignOut = false
                onSignOut()
            },
            onDismiss = { confirmSignOut = false },
        )
    }
    if (showLicenses) LicensesSheet(onDismiss = { showLicenses = false })
}

/** Who is signed in, with which provider, and where that sends questions. */
@Composable
private fun AccountCard(session: Session) {
    val colors = AppTheme.colors
    Card {
        BoxWithConstraints {
            // Like ErrorNotice: when the card is narrow for the font scale, the key goes under the
            // provider name instead of squeezing it until words break.
            val stacked = maxWidth < 300.dp * LocalDensity.current.fontScale
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                when (session) {
                    is Session.Account -> AccountAvatar(session, 48.dp)
                    is Session.ApiKey -> Box(
                        Modifier.size(48.dp).clip(CircleShape).background(colors.accentSoft),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Outlined.Key, contentDescription = null, tint = colors.accent, modifier = Modifier.size(22.dp))
                    }
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    val headline = sessionHeadline(session)
                    // Provider names are long in a monospace face; wrap them rather than cut them at large font scales.
                    Text(headline.title, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(2.dp))
                    Text(headline.subtitle, style = MaterialTheme.typography.bodyMedium, color = colors.textMuted, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    if (session is Session.ApiKey && stacked) {
                        Spacer(Modifier.height(6.dp))
                        KeyPreview(session.keyPreview)
                    }
                }
                if (session is Session.ApiKey && !stacked) {
                    Spacer(Modifier.width(8.dp))
                    KeyPreview(session.keyPreview)
                }
            }
        }
        RowDivider()
        val route = answerRoute(session)
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
            Icon(route.icon, contentDescription = null, tint = colors.accent, modifier = Modifier.padding(top = 2.dp).size(20.dp))
            Spacer(Modifier.width(14.dp))
            Column {
                Text("Answers · ${route.title}", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                Spacer(Modifier.height(4.dp))
                Text(route.explanation, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
            }
        }
    }
}

@Composable
private fun KeyPreview(preview: String) {
    val colors = AppTheme.colors
    Text(
        preview,
        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMono),
        color = colors.textMuted,
        maxLines = 1,
        modifier = Modifier
            .clip(MaterialTheme.shapes.small)
            .background(colors.surfaceSunken)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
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

/**
 * Profile picture when the provider sent one, drawn over the initial so loading and failure show
 * the letter. With no profile at all (a Parallel account) the provider's mark stands in.
 */
@Composable
private fun AccountAvatar(session: Session.Account, size: Dp) {
    val colors = AppTheme.colors
    val initial = (session.displayName ?: session.email)?.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()
    val avatar = session.avatarUrl?.takeIf { it.isNotBlank() }
    if (initial == null && avatar == null) {
        ProviderMark(session.provider, size)
        return
    }
    Box(
        Modifier.size(size).clip(CircleShape).background(colors.accentSoft),
        contentAlignment = Alignment.Center,
    ) {
        Text((initial ?: session.provider.label.first()).toString(), style = MaterialTheme.typography.titleLarge, color = colors.accent)
        if (avatar != null) {
            AsyncImage(
                model = avatar,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(size).clip(CircleShape),
            )
        }
    }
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
 * Licence texts of what the APK bundles: the font (OFL 1.1), the Apache-2.0 libraries and the
 * Protocol Buffers runtime that AndroidX DataStore carries (BSD 3-Clause).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LicensesSheet(onDismiss: () -> Unit) {
    val colors = AppTheme.colors
    val context = LocalContext.current
    val texts by produceState<List<String>?>(null, context) {
        value = withContext(Dispatchers.IO) {
            listOf(FONT_LICENSE_ASSET, APACHE_LICENSE_ASSET, PROTOBUF_LICENSE_ASSET).map { path ->
                context.assets.open(path).bufferedReader().use { reflowLicenseText(it.readText()) }
            }
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surfaceRaised,
    ) {
        Column(Modifier.fillMaxWidth().statusBarsPadding()) {
            Text(
                "Open-source licences",
                style = MaterialTheme.typography.titleLarge,
                color = colors.textPrimary,
                modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 16.dp).semantics { heading() },
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 24.dp),
            ) {
                LicenseEntry("JetBrains Mono", "Patched by Nerd Fonts · SIL Open Font License 1.1", texts?.get(0))
                Spacer(Modifier.height(24.dp))
                LicenseEntry("Libraries", ApacheLibraries.joinToString(" · ") + " · Apache License 2.0", texts?.get(1))
                Spacer(Modifier.height(24.dp))
                LicenseEntry("Protocol Buffers", "Bundled in AndroidX DataStore · BSD 3-Clause License", texts?.get(2))
            }
        }
    }
}

@Composable
private fun LicenseEntry(title: String, summary: String, text: String?) {
    val colors = AppTheme.colors
    Text(title, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary, modifier = Modifier.semantics { heading() })
    Text(summary, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
    Spacer(Modifier.height(12.dp))
    Text(
        text.orEmpty(),
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMono),
        color = colors.textMuted,
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(colors.surfaceSunken)
            .padding(14.dp),
    )
}

@Composable
private fun SettingsPreview(theme: ThemeMode, session: Session, threadCount: Int = 12, signingOut: Boolean = false) {
    AppTheme(theme) {
        Surface(color = MaterialTheme.colorScheme.background) {
            SettingsContent(
                session = session,
                settings = AppSettings(theme = theme, defaultMode = SearchMode.PRO),
                threadCount = threadCount,
                version = "0.1.0 (1)",
                signingOut = signingOut,
                snackbar = remember { SnackbarHostState() },
                onBack = {},
                onTheme = {},
                onDefaultMode = {},
                onClearHistory = {},
                onSignOut = {},
            )
        }
    }
}

@Preview(name = "Settings · Exa account, light", widthDp = 393, heightDp = 1200)
@Composable
private fun SettingsExaAccountPreview() = SettingsPreview(
    ThemeMode.LIGHT,
    Session.Account(Provider.EXA, displayName = "Ada Lovelace", email = "ada@example.com", avatarUrl = null),
)

@Preview(name = "Settings · Parallel account (no profile), dark", widthDp = 393, heightDp = 1200)
@Composable
private fun SettingsParallelAccountPreview() = SettingsPreview(
    ThemeMode.DARK,
    Session.Account(Provider.PARALLEL, displayName = null, email = null, avatarUrl = null),
)

@Preview(name = "Settings · Brave Search key, dark, small", widthDp = 360, heightDp = 1200)
@Composable
private fun SettingsBraveKeyPreview() = SettingsPreview(
    ThemeMode.DARK,
    Session.ApiKey(Provider.BRAVE, keyPreview = "••••3b2a"),
    threadCount = 0,
    signingOut = true,
)

/** Every account card the app can show, for a side-by-side check of the copy. */
@Preview(name = "Account cards", widthDp = 393, heightDp = 1400)
@Composable
private fun AccountCardsPreview() {
    AppTheme(ThemeMode.LIGHT) {
        Surface(color = MaterialTheme.colorScheme.background) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                listOf(
                    Session.Account(Provider.EXA, "Ada Lovelace", "ada@example.com", null),
                    Session.ApiKey(Provider.EXA, "••••9f2c"),
                    Session.Account(Provider.PARALLEL, null, null, null),
                    Session.ApiKey(Provider.PARALLEL, "••••a41d"),
                    Session.ApiKey(Provider.BRAVE, "••••3b2a"),
                ).forEach { AccountCard(it) }
            }
        }
    }
}
