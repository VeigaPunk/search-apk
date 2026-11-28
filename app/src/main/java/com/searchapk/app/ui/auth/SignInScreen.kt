package com.searchapk.app.ui.auth

import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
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
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.searchapk.app.AppContainer
import com.searchapk.app.R
import com.searchapk.app.core.AuthRepository
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.ThemeMode
import com.searchapk.app.data.auth.AuthRepositoryImpl
import com.searchapk.app.data.auth.DeviceSignIn
import com.searchapk.app.data.auth.RedirectState
import com.searchapk.app.data.auth.openInBrowser
import com.searchapk.app.ui.components.AppWordmark
import com.searchapk.app.ui.components.ErrorNotice
import com.searchapk.app.ui.components.ProviderMark
import com.searchapk.app.ui.components.apiKeysHost
import com.searchapk.app.ui.components.withArticle
import com.searchapk.app.ui.theme.AppTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

private const val PROVIDER_KEY = "provider"

/** Providers signed in when the screen first opened; saved so a restarted process can compare. */
private const val SIGNED_IN_BEFORE_KEY = "signed_in_before"

/** Which sign-in is running; drives the spinner placement and disables the other routes. */
internal enum class SignInMethod { GOOGLE, EMAIL, ACCOUNT, API_KEY }

/**
 * Account buttons for [provider], the first one filled. Exa's page offers Google and e-mail, so
 * it gets a button for each (both open the same page); any other provider with account sign-in
 * gets one "Continue with …" button.
 */
internal fun accountMethods(provider: Provider): List<SignInMethod> = when {
    !provider.supportsAccountSignIn -> emptyList()
    provider == Provider.EXA -> listOf(SignInMethod.GOOGLE, SignInMethod.EMAIL)
    else -> listOf(SignInMethod.ACCOUNT)
}

/** The quiet line under a provider's routes: what its account button does, or why there is none. */
private fun signInNote(provider: Provider): String = when (provider) {
    Provider.EXA -> "Both open Exa's sign-in page, where you can also create a free account."
    Provider.PARALLEL -> "Opens Parallel's page, where you sign in and give this app an API key."
    Provider.BRAVE -> "Brave Search offers no account sign-in, only API keys."
}

/** Where a pasted key's answers come from, shown in the key sheet. */
private fun keySheetBlurb(provider: Provider): String = when (provider) {
    Provider.EXA -> "Answers stream from api.exa.ai and use this key's credits."
    Provider.PARALLEL -> "Answers stream from Parallel's Responses API at api.parallel.ai and use this key's credits."
    Provider.BRAVE ->
        "Answers come from api.search.brave.com: written answers when the key's plan includes Answers, otherwise the top search results."
} + " The key is stored encrypted on this device."

internal class SignInViewModel(
    private val auth: AuthRepository,
    private val saved: SavedStateHandle,
) : ViewModel() {
    /** The provider whose routes are shown. Saved, so a sign-in that outlives the process returns to the same choice. */
    var provider by mutableStateOf(
        saved.get<String>(PROVIDER_KEY)?.let { name -> Provider.entries.firstOrNull { it.name == name } }
            ?: Provider.entries.first(),
    )
        private set
    var busy by mutableStateOf<SignInMethod?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var keyError by mutableStateOf<String?>(null)
        private set
    var keySheetOpen by mutableStateOf(false)
        private set

    /**
     * The key typed in the sheet. Held here so it outlives rotation, and deliberately not in
     * saved instance state: a secret must not be written to the Bundle. Process death clears it.
     */
    var key by mutableStateOf("")
        private set

    /** Progress of a sign-in finishing with no sign-in call waiting (app restarted mid sign-in). */
    val redirect: StateFlow<RedirectState> =
        (auth as? AuthRepositoryImpl)?.redirectState ?: MutableStateFlow(RedirectState.Idle)

    /** The device sign-in waiting for the user on the provider's page, while the account sign-in waits on it. */
    val device: StateFlow<DeviceSignIn?> =
        (auth as? AuthRepositoryImpl)?.deviceSignIn ?: MutableStateFlow(null)

    private var accountSignIn: Job? = null

    private val completed = Channel<Provider>(Channel.BUFFERED)

    /** Names of the providers signed in when this screen first opened (not secrets). */
    private val signedInBefore: Set<String> = saved.get<ArrayList<String>>(SIGNED_IN_BEFORE_KEY)?.toSet()
        ?: signedInProviders(auth.state.value).also { saved[SIGNED_IN_BEFORE_KEY] = ArrayList(it) }

    /**
     * The provider of each sign-in that succeeded while this screen was open: one started here, or
     * one the repository finished after the process was killed with its page open (a provider
     * signed in now that was not when the screen first opened). The add-provider screen leaves on
     * it; the signed-out screen needs nothing, the app's sign-in replaces it.
     */
    val signedIn: Flow<Provider> = merge(
        completed.receiveAsFlow(),
        auth.state.mapNotNull { state ->
            (state as? AuthState.SignedIn)?.sessions?.firstOrNull { it.provider.name !in signedInBefore }?.provider
        },
    )

    /** Switches the shown provider; a message about the previous one no longer applies. Ignored while a sign-in runs. */
    fun chooseProvider(choice: Provider) {
        if (busy != null || choice == provider) return
        provider = choice
        saved[PROVIDER_KEY] = choice.name
        dismissError()
    }

    /**
     * Shows [redirected], the provider of a sign-in finishing after the app restarted mid sign-in.
     * Unlike [chooseProvider] it keeps the message about that sign-in.
     */
    fun followRedirect(redirected: Provider) {
        provider = redirected
        saved[PROVIDER_KEY] = redirected.name
    }

    fun signInWithAccount(activity: Activity, method: SignInMethod) {
        if (busy != null || method !in accountMethods(provider)) return
        val provider = provider
        busy = method
        error = null
        (auth as? AuthRepositoryImpl)?.dismissRedirectFailure()
        accountSignIn = viewModelScope.launch {
            try {
                auth.signInWithAccount(provider, activity)
                completed.trySend(provider)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SearchException) {
                if (e.kind != SearchException.Kind.CANCELLED) error = e.message
            } finally {
                busy = null
            }
        }
    }

    /** Stops the running account sign-in without a message, like backing out of the provider's page. */
    fun cancelAccountSignIn() {
        accountSignIn?.cancel()
    }

    fun openKeySheet() {
        keyError = null
        keySheetOpen = true
    }

    fun closeKeySheet() {
        if (busy == SignInMethod.API_KEY) return
        keySheetOpen = false
        key = ""
    }

    fun onKeyChange(value: String) {
        key = value
        keyError = null
    }

    fun signInWithKey() {
        if (busy != null) return
        val provider = provider
        val key = key
        if (key.isBlank()) {
            keyError = "Enter your ${provider.label} API key."
            return
        }
        busy = SignInMethod.API_KEY
        keyError = null
        // A failed account sign-in's message no longer applies once a key is being used.
        dismissError()
        viewModelScope.launch {
            try {
                auth.signInWithApiKey(provider, key)
                keySheetOpen = false
                this@SignInViewModel.key = ""
                completed.trySend(provider)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SearchException) {
                keyError = e.message
            } finally {
                busy = null
            }
        }
    }

    fun dismissError() {
        error = null
        (auth as? AuthRepositoryImpl)?.dismissRedirectFailure()
    }
}

private fun signedInProviders(state: AuthState): Set<String> =
    (state as? AuthState.SignedIn)?.sessions?.mapTo(HashSet()) { it.provider.name }.orEmpty()

/**
 * The first screen a new user sees: the app's wordmark and value line, a choice of provider, then
 * that provider's routes: account buttons that open its sign-in page in a Custom Tab (when it has
 * account sign-in) and the API-key route in a bottom sheet. While a device sign-in waits for the
 * user, its code stands in for that provider's routes. Edge-to-edge; scrolls on small screens.
 */
@Composable
fun SignInScreen(container: AppContainer) {
    val vm = viewModel { SignInViewModel(container.auth, createSavedStateHandle()) }
    SignInFlow(vm, onBack = null)
}

/**
 * The same sign-in for one more provider while signed in: a back arrow over the same choice and
 * routes, the provider from the route argument preselected. Leaves through [onSignedIn] once a
 * sign-in started here succeeds, including one finished after the process restarted; the app
 * stays signed in, so nothing else would take it away.
 */
@Composable
fun AddProviderScreen(container: AppContainer, onBack: () -> Unit, onSignedIn: () -> Unit) {
    // The navigation entry's arguments seed the saved state, so its "provider" preselects the tile.
    val vm = viewModel { SignInViewModel(container.auth, createSavedStateHandle()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val signedIn by rememberUpdatedState(onSignedIn)
    // Collected only while resumed: a sign-in that finishes behind the Custom Tab is delivered when
    // the app is in front again, where a pop guarded against a non-resumed entry can run.
    LaunchedEffect(vm, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            vm.signedIn.collect { signedIn() }
        }
    }
    SignInFlow(vm, onBack = onBack)
}

@Composable
private fun SignInFlow(vm: SignInViewModel, onBack: (() -> Unit)?) {
    val activity = LocalActivity.current
    val redirect by vm.redirect.collectAsStateWithLifecycle()
    val device by vm.device.collectAsStateWithLifecycle()

    val redirectProvider = when (val shown = redirect) {
        is RedirectState.InProgress -> shown.provider
        is RedirectState.Failed -> shown.provider
        RedirectState.Idle -> null
    }
    LaunchedEffect(redirectProvider) { redirectProvider?.let(vm::followRedirect) }

    val finishing = redirect is RedirectState.InProgress
    SignInContent(
        provider = vm.provider,
        busy = vm.busy,
        finishingSignIn = finishing,
        error = vm.error ?: (redirect as? RedirectState.Failed)?.message,
        waiting = device,
        onProvider = vm::chooseProvider,
        onAccount = { method -> activity?.let { vm.signInWithAccount(it, method) } },
        onApiKey = vm::openKeySheet,
        onDismissError = vm::dismissError,
        onCancelWaiting = vm::cancelAccountSignIn,
        onBack = onBack,
    )

    if (vm.keySheetOpen) {
        ApiKeySheet(
            provider = vm.provider,
            key = vm.key,
            busy = vm.busy == SignInMethod.API_KEY,
            error = vm.keyError,
            onKeyChange = vm::onKeyChange,
            onSubmit = vm::signInWithKey,
            onDismiss = vm::closeKeySheet,
        )
    }
}

@Composable
internal fun SignInContent(
    provider: Provider,
    busy: SignInMethod?,
    finishingSignIn: Boolean,
    error: String?,
    /** The device sign-in waiting for the user; its provider shows [DeviceWaitingPanel] instead of its routes. */
    waiting: DeviceSignIn?,
    onProvider: (Provider) -> Unit,
    onAccount: (SignInMethod) -> Unit,
    onApiKey: () -> Unit,
    onDismissError: () -> Unit,
    onCancelWaiting: () -> Unit,
    /** Non-null on the add-provider screen: a top bar with a back arrow replaces the app's hero. */
    onBack: (() -> Unit)? = null,
) {
    val colors = AppTheme.colors
    val enabled = busy == null && !finishingSignIn
    // Keep the last message on screen while the notice fades out.
    var shownError by remember { mutableStateOf(error) }
    if (error != null) shownError = error
    // Insets outside the scroll, so scrolled content stops at the status bar instead of passing under it.
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        if (onBack != null) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
                }
                Text(
                    "Add a provider",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.textPrimary,
                    modifier = Modifier.padding(start = 4.dp).semantics { heading() },
                )
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = maxHeight)
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Spacer(Modifier.height(24.dp))

                if (onBack == null) {
                    Column(
                        Modifier.padding(vertical = 40.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        AppWordmark(Modifier.semantics { heading() }, height = 52.dp)
                        Spacer(Modifier.height(20.dp))
                        Text(
                            "Ask anything. Get answers built from the best of the web.",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textMuted,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.widthIn(max = 300.dp),
                        )
                    }
                } else {
                    Text(
                        "You stay signed in to the others. Switch between them from Home or Settings.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textMuted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.widthIn(max = 320.dp).padding(bottom = 24.dp),
                    )
                }

                Column(
                    Modifier
                        .widthIn(max = 440.dp)
                        .fillMaxWidth()
                        .padding(bottom = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AnimatedVisibility(visible = error != null, enter = fadeIn(), exit = fadeOut()) {
                        ErrorNotice(
                            message = shownError.orEmpty(),
                            modifier = Modifier.padding(bottom = 16.dp),
                            actionLabel = "Dismiss",
                            onAction = onDismissError,
                        )
                    }

                    Text(
                        "Search with",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textMuted,
                        modifier = Modifier.padding(bottom = 10.dp),
                    )
                    ProviderPicker(selected = provider, enabled = enabled, onSelect = onProvider)
                    Spacer(Modifier.height(24.dp))

                    RoutesSlot(selected = provider) { shown ->
                        if (waiting?.provider == shown) {
                            DeviceWaitingPanel(waiting = waiting, onCancel = onCancelWaiting)
                        } else {
                            ProviderRoutes(
                                provider = shown,
                                busy = busy,
                                enabled = enabled,
                                finishingSignIn = finishingSignIn,
                                onAccount = onAccount,
                                onApiKey = onApiKey,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Measures every provider's routes but places only [selected]'s, top-aligned, in a block as tall
 * as the tallest: switching providers never moves the picker (or the hero) under the user's finger.
 * Unplaced routes draw nothing and take no input; their semantics are cleared as well.
 */
@Composable
private fun RoutesSlot(selected: Provider, routes: @Composable (Provider) -> Unit) {
    Layout(
        content = {
            Provider.entries.forEach { provider ->
                Box(if (provider == selected) Modifier else Modifier.clearAndSetSemantics {}) { routes(provider) }
            }
        },
    ) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minHeight = 0)) }
        val shown = placeables[selected.ordinal]
        layout(placeables.maxOf { it.width }, placeables.maxOf { it.height }) { shown.place(0, 0) }
    }
}

/** One option per [Provider], side by side; a new provider takes an equal share of the row. */
@Composable
private fun ProviderPicker(selected: Provider, enabled: Boolean, onSelect: (Provider) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Provider.entries.forEach { provider ->
            ProviderOption(
                provider = provider,
                selected = provider == selected,
                enabled = enabled,
                onClick = { onSelect(provider) },
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun ProviderOption(
    provider: Provider,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val colors = AppTheme.colors
    val shape = MaterialTheme.shapes.medium
    Column(
        modifier
            .clip(shape)
            .background(if (selected) colors.surfaceRaised else Color.Transparent)
            .border(if (selected) 1.5.dp else 1.dp, if (selected) colors.accent else colors.border, shape)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            // A layer that stays in place: dropping an alpha(0.5f) layer when a Custom Tab sign-in ends
            // left this card drawn without its border.
            .graphicsLayer { alpha = if (enabled || selected) 1f else 0.5f }
            .padding(horizontal = 6.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        ProviderMark(
            provider,
            size = 32.dp,
            container = if (selected) colors.accent else colors.surfaceSunken,
            content = if (selected) colors.onAccent else colors.textMuted,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            provider.label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) colors.textPrimary else colors.textMuted,
            textAlign = TextAlign.Center,
            // A single word never splits ("Parall/el"): it shrinks to fit instead. Two words may wrap.
            // The 7sp floor lets "Parallel" fit a 320dp-wide screen at font scale 2.0 (7sp is 14dp there).
            maxLines = if (' ' in provider.label) 2 else 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 7.sp, maxFontSize = MaterialTheme.typography.labelLarge.fontSize),
        )
    }
}

/** [provider]'s account buttons (if any), its note, and its API-key route. */
@Composable
private fun ProviderRoutes(
    provider: Provider,
    busy: SignInMethod?,
    enabled: Boolean,
    finishingSignIn: Boolean,
    onAccount: (SignInMethod) -> Unit,
    onApiKey: () -> Unit,
) {
    val colors = AppTheme.colors
    val methods = accountMethods(provider)
    val keyLabel = "Use ${provider.withArticle} API key"
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        methods.forEachIndexed { index, method ->
            if (index > 0) Spacer(Modifier.height(12.dp))
            AccountButton(
                provider = provider,
                method = method,
                filled = index == 0,
                enabled = enabled,
                loading = busy == method,
                onClick = { onAccount(method) },
            )
        }
        // Without account sign-in the key is the only route, so it takes the primary button.
        if (methods.isEmpty()) {
            PillButton(
                label = keyLabel,
                onClick = onApiKey,
                enabled = enabled,
                loading = busy == SignInMethod.API_KEY,
                filled = true,
                leading = { Icon(Icons.Outlined.Key, contentDescription = null, Modifier.size(20.dp)) },
            )
        }

        Spacer(Modifier.height(14.dp))
        if (finishingSignIn) {
            Row(
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(Modifier.size(14.dp), color = colors.textMuted, strokeWidth = 2.dp)
                Text("Finishing sign-in…", style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
            }
        } else {
            Text(
                signInNote(provider),
                // Balanced lines: a centred two-line note never ends on a lone word.
                style = MaterialTheme.typography.bodySmall.copy(lineBreak = LineBreak.Heading),
                color = colors.textSubtle,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
        }

        if (methods.isNotEmpty()) {
            Row(
                Modifier.padding(vertical = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HorizontalDivider(Modifier.weight(1f), thickness = Dp.Hairline, color = colors.border)
                Text(
                    "or",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.textSubtle,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
                HorizontalDivider(Modifier.weight(1f), thickness = Dp.Hairline, color = colors.border)
            }

            TextButton(
                onClick = onApiKey,
                enabled = enabled,
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            ) {
                if (busy == SignInMethod.API_KEY) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = colors.textPrimary, strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Outlined.Key, contentDescription = null, Modifier.size(18.dp), tint = colors.textPrimary)
                }
                Spacer(Modifier.size(8.dp))
                Text(
                    keyLabel,
                    style = MaterialTheme.typography.labelLarge.copy(lineBreak = LineBreak.Heading),
                    color = colors.textPrimary,
                )
            }
        }
    }
}

/**
 * Stands in for [DeviceSignIn.provider]'s routes while its page waits for the user: what to do
 * there, the code that page may ask for (large and selectable), a way back to the page, and Cancel.
 */
@Composable
private fun DeviceWaitingPanel(waiting: DeviceSignIn, onCancel: () -> Unit) {
    val colors = AppTheme.colors
    val context = LocalContext.current
    val label = waiting.provider.label
    val shape = MaterialTheme.shapes.medium
    var linkError by remember(waiting) { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CircularProgressIndicator(Modifier.size(16.dp), color = colors.textMuted, strokeWidth = 2.dp)
            Text("Finish signing in on $label's page.", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
        }
        Spacer(Modifier.height(16.dp))
        SelectionContainer(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surfaceRaised)
                .border(1.dp, colors.border, shape)
                .padding(horizontal = 16.dp, vertical = 18.dp),
        ) {
            Text(
                waiting.userCode,
                // Tabular figures and open tracking keep a code easy to copy by eye.
                style = MaterialTheme.typography.headlineLarge.copy(fontFeatureSettings = "tnum", letterSpacing = 0.08.em),
                color = colors.textPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    // Read out one character at a time, not as a word.
                    .semantics { contentDescription = "Code " + waiting.userCode.filter { it.isLetterOrDigit() }.toList().joinToString(" ") },
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "Enter this code if $label asks for it.",
            style = MaterialTheme.typography.bodySmall.copy(lineBreak = LineBreak.Heading),
            color = colors.textSubtle,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        Spacer(Modifier.height(20.dp))
        PillButton(
            label = "Open $label's page again",
            onClick = {
                linkError = if (openInBrowser(context, waiting.pageUrl)) null else "No browser is available to open $label's page."
            },
            enabled = true,
            loading = false,
            filled = false,
            leading = { Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, Modifier.size(20.dp)) },
        )
        linkError?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = colors.danger, modifier = Modifier.padding(top = 8.dp))
        }
        Spacer(Modifier.height(8.dp))
        TextButton(
            onClick = onCancel,
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text("Cancel", style = MaterialTheme.typography.labelLarge, color = colors.textPrimary)
        }
    }
}

@Composable
private fun AccountButton(
    provider: Provider,
    method: SignInMethod,
    filled: Boolean,
    enabled: Boolean,
    loading: Boolean,
    onClick: () -> Unit,
) {
    val colors = AppTheme.colors
    PillButton(
        label = when (method) {
            SignInMethod.GOOGLE -> "Continue with Google"
            SignInMethod.EMAIL -> "Continue with email"
            else -> "Continue with ${provider.label}"
        },
        onClick = onClick,
        enabled = enabled,
        loading = loading,
        filled = filled,
        leading = {
            when (method) {
                SignInMethod.GOOGLE ->
                    Image(painterResource(R.drawable.auth_google_g), contentDescription = null, Modifier.size(20.dp))
                SignInMethod.EMAIL ->
                    Icon(Icons.Outlined.MailOutline, contentDescription = null, Modifier.size(20.dp))
                else -> ProviderMark(
                    provider,
                    size = 20.dp,
                    container = if (filled) colors.background else colors.accentSoft,
                    content = if (filled) colors.textPrimary else colors.accent,
                )
            }
        },
    )
}

/** Full-width 52dp pill: [filled] is the inverse (text-colour) primary, otherwise a quiet outlined secondary. */
@Composable
private fun PillButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean,
    loading: Boolean,
    filled: Boolean,
    leading: @Composable () -> Unit,
) {
    val colors = AppTheme.colors
    val content: @Composable () -> Unit = {
        Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
            if (loading) {
                CircularProgressIndicator(
                    Modifier.size(18.dp),
                    color = if (filled) colors.background else colors.textPrimary,
                    strokeWidth = 2.dp,
                )
            } else {
                leading()
            }
        }
        Spacer(Modifier.size(12.dp))
        // Balanced lines: a wrapped label never leaves one word ("key") alone on its last line.
        Text(label, style = MaterialTheme.typography.titleSmall.copy(lineBreak = LineBreak.Heading))
    }
    // At least 52dp; grows rather than clipping when a large font scale wraps the label.
    val modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
    if (filled) {
        Button(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.textPrimary,
                contentColor = colors.background,
                // Keep the button legible while another route runs; only the alpha drops.
                disabledContainerColor = colors.textPrimary.copy(alpha = 0.55f),
                disabledContentColor = colors.background,
            ),
        ) { content() }
    } else {
        OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier,
            shape = CircleShape,
            border = BorderStroke(1.dp, colors.borderStrong),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = colors.surfaceRaised,
                contentColor = colors.textPrimary,
                disabledContainerColor = colors.surfaceRaised,
                disabledContentColor = colors.textMuted,
            ),
        ) { content() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ApiKeySheet(
    provider: Provider,
    key: String,
    busy: Boolean,
    error: String?,
    onKeyChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit,
) {
    val currentBusy by rememberUpdatedState(busy)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        // The key check cannot be abandoned half-way; the sheet stays until it finishes.
        confirmValueChange = { it != SheetValue.Hidden || !currentBusy },
    )
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = AppTheme.colors.surfaceRaised,
        sheetGesturesEnabled = !busy,
    ) {
        ApiKeySheetContent(
            provider = provider,
            key = key,
            busy = busy,
            error = error,
            onKeyChange = onKeyChange,
            onSubmit = onSubmit,
            autoFocus = true,
        )
    }
}

@Composable
internal fun ApiKeySheetContent(
    provider: Provider,
    key: String,
    busy: Boolean,
    error: String?,
    onKeyChange: (String) -> Unit,
    onSubmit: () -> Unit,
    autoFocus: Boolean,
) {
    val colors = AppTheme.colors
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    var visible by rememberSaveable { mutableStateOf(false) }
    var linkError by remember { mutableStateOf<String?>(null) }

    if (autoFocus) LaunchedEffect(Unit) { focus.requestFocus() }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ProviderMark(provider, size = 28.dp)
            Spacer(Modifier.size(12.dp))
            Text(
                "Use ${provider.withArticle} API key",
                style = MaterialTheme.typography.titleLarge,
                color = colors.textPrimary,
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            keySheetBlurb(provider),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textMuted,
        )
        Spacer(Modifier.height(20.dp))

        OutlinedTextField(
            value = key,
            onValueChange = onKeyChange,
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
            enabled = !busy,
            label = { Text("API key") },
            placeholder = { Text("Paste your key") },
            singleLine = true,
            isError = error != null,
            supportingText = error?.let { { Text(it) } },
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { onSubmit() }),
            shape = MaterialTheme.shapes.medium,
            colors = OutlinedTextFieldDefaults.colors(
                unfocusedBorderColor = colors.borderStrong,
                focusedBorderColor = colors.accent,
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
            ),
            trailingIcon = {
                Row {
                    if (key.isEmpty()) {
                        IconButton(
                            onClick = {
                                scope.launch {
                                    val pasted = clipboard.getClipEntry()?.clipData
                                        ?.takeIf { it.itemCount > 0 }
                                        ?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
                                    if (!pasted.isNullOrEmpty()) onKeyChange(pasted)
                                }
                            },
                            enabled = !busy,
                        ) {
                            Icon(Icons.Outlined.ContentPaste, contentDescription = "Paste", tint = colors.textMuted)
                        }
                    }
                    IconButton(onClick = { visible = !visible }) {
                        Icon(
                            if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = if (visible) "Hide key" else "Show key",
                            tint = colors.textMuted,
                        )
                    }
                }
            },
        )

        TextButton(
            onClick = {
                linkError = if (openInBrowser(context, provider.apiKeysUrl)) {
                    null
                } else {
                    "No browser is available to open ${provider.apiKeysHost}."
                }
            },
            contentPadding = PaddingValues(horizontal = 4.dp),
        ) {
            // The host never splits mid-word: at large font scales it moves to its own line and shrinks to fit.
            Text(
                "Get a key at ${provider.apiKeysHost}",
                style = MaterialTheme.typography.labelLarge.copy(lineBreak = LineBreak.Simple),
                color = colors.accent,
                maxLines = 2,
                autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = MaterialTheme.typography.labelLarge.fontSize),
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.size(6.dp))
            Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, Modifier.size(16.dp), tint = colors.accent)
        }
        linkError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.danger) }

        Spacer(Modifier.height(12.dp))
        Button(
            onClick = onSubmit,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = CircleShape,
        ) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(18.dp), color = colors.onAccent, strokeWidth = 2.dp)
                Spacer(Modifier.size(10.dp))
                Text("Checking key…", style = MaterialTheme.typography.titleSmall)
            } else {
                Text("Continue", style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}

@Composable
private fun SignInPreview(
    theme: ThemeMode,
    provider: Provider,
    busy: SignInMethod? = null,
    finishingSignIn: Boolean = false,
    error: String? = null,
    waiting: DeviceSignIn? = null,
    onBack: (() -> Unit)? = null,
) {
    AppTheme(theme) {
        Surface(color = MaterialTheme.colorScheme.background) {
            SignInContent(
                provider = provider,
                busy = busy,
                finishingSignIn = finishingSignIn,
                error = error,
                waiting = waiting,
                onProvider = {},
                onAccount = {},
                onApiKey = {},
                onDismissError = {},
                onCancelWaiting = {},
                onBack = onBack,
            )
        }
    }
}

@Preview(name = "Sign in · Exa, light", widthDp = 393, heightDp = 852)
@Composable
private fun SignInExaPreview() = SignInPreview(ThemeMode.LIGHT, Provider.EXA)

@Preview(name = "Add a provider · Brave Search, dark, landscape", widthDp = 852, heightDp = 393)
@Composable
private fun AddProviderPreview() = SignInPreview(ThemeMode.DARK, Provider.BRAVE, onBack = {})

@Preview(name = "Sign in · Parallel, dark, in flight", widthDp = 393, heightDp = 852)
@Composable
private fun SignInParallelPreview() = SignInPreview(ThemeMode.DARK, Provider.PARALLEL, busy = SignInMethod.ACCOUNT)

@Preview(name = "Sign in · Parallel, light, waiting for approval", widthDp = 393, heightDp = 852)
@Composable
private fun SignInParallelWaitingPreview() = SignInPreview(
    ThemeMode.LIGHT,
    Provider.PARALLEL,
    busy = SignInMethod.ACCOUNT,
    waiting = DeviceSignIn(
        provider = Provider.PARALLEL,
        userCode = "YKKG-BQXQ",
        pageUrl = "https://platform.parallel.ai/getKeys/device?user_code=YKKG-BQXQ",
        expiresAt = 0L,
    ),
)

@Preview(name = "Sign in · Brave Search, finishing", widthDp = 393, heightDp = 852)
@Composable
private fun SignInBravePreview() = SignInPreview(ThemeMode.LIGHT, Provider.BRAVE, finishingSignIn = true)

@Preview(name = "Sign in · small, error", widthDp = 320, heightDp = 568)
@Composable
private fun SignInSmallPreview() = SignInPreview(
    ThemeMode.LIGHT,
    Provider.EXA,
    error = "Couldn't reach the sign-in page. Check your connection and try again.",
)

@Preview(name = "API key sheet · Brave Search, dark", widthDp = 393)
@Composable
private fun ApiKeySheetPreview() {
    AppTheme(ThemeMode.DARK) {
        Surface(color = AppTheme.colors.surfaceRaised) {
            ApiKeySheetContent(
                provider = Provider.BRAVE,
                key = "demo-key",
                busy = false,
                error = "Brave Search didn't accept that API key.",
                onKeyChange = {},
                onSubmit = {},
                autoFocus = false,
            )
        }
    }
}
