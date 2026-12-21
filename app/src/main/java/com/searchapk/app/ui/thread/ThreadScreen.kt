package com.searchapk.app.ui.thread

import android.content.ClipData
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.searchapk.app.AppContainer
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.SearchThread
import com.searchapk.app.ui.theme.AppTheme
import kotlinx.coroutines.launch

/**
 * The answer page for one thread. Edge-to-edge: handles status-bar, navigation-bar and IME
 * insets itself. [onOpenThread] opens another thread; the navigation host passes it to every
 * screen, but this page continues its own thread, so it does not call it.
 */
@Composable
fun ThreadScreen(container: AppContainer, threadId: String, onBack: () -> Unit, onOpenThread: (String) -> Unit) {
    val viewModel = viewModel {
        ThreadViewModel(threadId, container.threads, container.engine, container.appScope, createSavedStateHandle())
    }
    val load by viewModel.thread.collectAsStateWithLifecycle()
    val auth by container.auth.state.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    // A thread is not tied to a provider: a follow-up goes to the active one.
    val activeProvider = (auth as? AuthState.SignedIn)?.session?.provider
    val signedIn = remember(auth) { (auth as? AuthState.SignedIn)?.sessions?.map { it.provider }.orEmpty() }
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val colors = AppTheme.colors
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var deleting by remember { mutableStateOf(false) }
    // Last thread shown, kept on screen while the page animates out after "Delete thread".
    val lastShown = remember { LastShown() }

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { snackbar.showSnackbar(it) }
    }

    fun share(subject: String, text: String) {
        if (!shareText(context, subject, text)) viewModel.showMessage("This is too long to share. Export the thread instead.")
    }
    val callbacks = remember(viewModel, context, colors, onBack) {
        ThreadCallbacks(
            onBack = onBack,
            onAsk = viewModel::ask,
            onDraftChange = viewModel::onDraftChange,
            onSubmitDraft = viewModel::submitDraft,
            onStop = viewModel::stop,
            onRetry = viewModel::retry,
            onOpenLink = { url ->
                if (!openLink(context, url, colors)) {
                    viewModel.showMessage(
                        if (isWebLink(url)) "No app on this device can open this link." else "The app only opens web links.",
                    )
                }
            },
            onCopy = { turn ->
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Answer", turn.copyableText())))
                    // Android 13+ confirms copies with its own clipboard overlay.
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) snackbar.showSnackbar("Copied to clipboard")
                }
            },
            onShare = { turn -> share(subject = turn.query, text = turn.shareableText()) },
            onShareThread = {
                lastShown.thread?.let { thread ->
                    val shared = exportedThread(thread, container.settings.settings.value)
                    share(subject = shared.title, text = shared.shareableText())
                }
            },
            onDelete = {
                deleting = true
                viewModel.delete()
                onBack()
            },
        )
    }

    when (val state = load) {
        ThreadLoad.Loading -> ThreadLoading(onBack)
        ThreadLoad.Missing -> {
            val retained = lastShown.thread
            if (deleting && retained != null) {
                ThreadPage(retained, viewModel.draft, callbacks, snackbar, activeProvider, signedIn, settings)
            } else {
                ThreadNotFound(onBack)
            }
        }
        is ThreadLoad.Loaded -> {
            lastShown.thread = state.thread
            ThreadPage(state.thread, viewModel.draft, callbacks, snackbar, activeProvider, signedIn, settings)
        }
    }
}

@Composable
private fun ThreadLoading(onBack: () -> Unit) {
    val colors = AppTheme.colors
    Column(Modifier.fillMaxSize().background(colors.background)) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().height(56.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
            }
        }
        AnswerSkeleton()
    }
}

/** Plain holder (not snapshot state): written during composition, read only after a later recomposition. */
private class LastShown {
    var thread: SearchThread? = null
}

@Composable
private fun ThreadNotFound(onBack: () -> Unit) {
    val colors = AppTheme.colors
    Column(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
            }
        }
        Column(
            Modifier.fillMaxWidth().weight(1f).padding(horizontal = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Outlined.SearchOff, contentDescription = null, tint = colors.textSubtle, modifier = Modifier.size(40.dp))
            Spacer(Modifier.height(16.dp))
            Text("Thread not found", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary)
            Spacer(Modifier.height(6.dp))
            Text(
                "It may have been deleted, or its answers were not saved.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textMuted,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            OutlinedButton(onClick = onBack) {
                Text("Go back", style = MaterialTheme.typography.labelLarge, color = colors.textPrimary)
            }
            // Optical centring: sit slightly above the middle.
            Spacer(Modifier.height(56.dp))
        }
    }
}
