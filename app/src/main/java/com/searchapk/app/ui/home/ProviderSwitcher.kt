package com.searchapk.app.ui.home

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.searchapk.app.core.AuthRepository
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Session
import com.searchapk.app.core.ThemeMode
import com.searchapk.app.ui.components.ProviderMark
import com.searchapk.app.ui.components.ProviderStatus
import com.searchapk.app.ui.components.providerStatuses
import com.searchapk.app.ui.settings.sessionLine
import com.searchapk.app.ui.theme.AppTheme

/**
 * Makes [provider] active. Returns the one message to show only when that failed and the active
 * provider is still unchanged; a sheet built before a sign-out then reflects the real state.
 */
internal suspend fun switchProvider(auth: AuthRepository, provider: Provider): String? {
    val before = (auth.state.value as? AuthState.SignedIn)?.session?.provider
    return try {
        auth.switchTo(provider)
        null
    } catch (e: SearchException) {
        val after = (auth.state.value as? AuthState.SignedIn)?.session?.provider
        when {
            after != before -> null
            e.kind == SearchException.Kind.UNAUTHORIZED -> "${provider.label} is no longer signed in."
            else -> e.message ?: "Couldn't switch to ${provider.label}. Try again."
        }
    }
}

/**
 * The active provider in Home's header: its mark, its label (cut short rather than pushing the
 * account button out) and a chevron. Opens the provider sheet.
 */
@Composable
internal fun ProviderPill(provider: Provider, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    Row(
        modifier
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            .border(1.dp, colors.border, CircleShape)
            .clickable(role = Role.Button, onClickLabel = "Choose provider", onClick = onClick)
            .semantics { contentDescription = "Searching with ${provider.label}" }
            .heightIn(min = 36.dp)
            .padding(start = 6.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProviderMark(provider, size = 24.dp)
        Spacer(Modifier.width(8.dp))
        Text(
            provider.label,
            style = MaterialTheme.typography.labelLarge,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).clearAndSetSemantics {},
        )
        Spacer(Modifier.width(2.dp))
        Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null, tint = colors.textMuted, modifier = Modifier.size(18.dp))
    }
}

/**
 * "Search with": every provider, signed in or not. A signed-in one becomes active on a tap; one
 * that is not signed in opens its sign-in. Scrolls when the window is short.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProviderSheet(
    providers: List<ProviderStatus>,
    onSwitch: (Provider) -> Unit,
    onSignIn: (Provider) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = AppTheme.colors.surfaceRaised,
    ) {
        ProviderSheetContent(providers, onSwitch, onSignIn)
    }
}

@Composable
private fun ProviderSheetContent(providers: List<ProviderStatus>, onSwitch: (Provider) -> Unit, onSignIn: (Provider) -> Unit) {
    val colors = AppTheme.colors
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        Text(
            "Search with",
            style = MaterialTheme.typography.titleLarge,
            color = colors.textPrimary,
            modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp).semantics { heading() },
        )
        providers.forEach { status ->
            ProviderSheetRow(
                status,
                onClick = { if (status.session != null) onSwitch(status.provider) else onSignIn(status.provider) },
            )
        }
    }
}

@Composable
private fun ProviderSheetRow(status: ProviderStatus, onClick: () -> Unit) {
    val colors = AppTheme.colors
    val session = status.session
    val active = status.active
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(
                if (session != null) {
                    Modifier.selectable(selected = active, role = Role.RadioButton, onClick = onClick)
                } else {
                    Modifier.clickable(role = Role.Button, onClickLabel = "Sign in to ${status.provider.label}", onClick = onClick)
                },
            )
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProviderMark(
            status.provider,
            size = 32.dp,
            container = if (active) colors.accent else colors.surfaceSunken,
            content = if (active) colors.onAccent else colors.textMuted,
        )
        Spacer(Modifier.width(14.dp))
        FlowRow(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(status.provider.label, style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
                Text(
                    session?.let(::sessionLine) ?: "Not signed in",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            when {
                active -> Icon(Icons.Outlined.Check, contentDescription = null, tint = colors.accent, modifier = Modifier.size(20.dp))
                session == null -> Text("Sign in", style = MaterialTheme.typography.labelLarge, color = colors.accent)
            }
        }
    }
}

@Preview(name = "Provider pill and sheet", widthDp = 320)
@Composable
private fun ProviderSwitcherPreview() {
    val exa = Session.Account(Provider.EXA, "Ada Lovelace", "ada@example.com", null)
    val brave = Session.ApiKey(Provider.BRAVE, "••••3b2a")
    val providers = providerStatuses(AuthState.SignedIn(exa, listOf(exa, brave)))
    Column {
        listOf(ThemeMode.LIGHT, ThemeMode.DARK).forEach { theme ->
            AppTheme(theme) {
                Surface(color = AppTheme.colors.surfaceRaised) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ProviderPill(Provider.BRAVE, onClick = {}, modifier = Modifier.padding(8.dp))
                        ProviderSheetContent(providers, onSwitch = {}, onSignIn = {})
                    }
                }
            }
        }
    }
}
