package com.searchapk.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Provider
import com.searchapk.app.core.Session
import com.searchapk.app.core.ThemeMode
import com.searchapk.app.ui.components.ProviderMark
import com.searchapk.app.ui.components.withArticle
import com.searchapk.app.ui.theme.AppTheme

/**
 * Round account button for the tab headers. An account shows its avatar over an initial, or its
 * provider's mark when the provider shared no profile; an API-key session shows a key glyph;
 * anything else a generic person.
 */
@Composable
fun AccountButton(auth: AuthState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val session = (auth as? AuthState.SignedIn)?.session
    val label = when (session) {
        is Session.Account ->
            "Account and settings, ${session.displayName ?: session.email ?: "${session.provider.label} account"}"
        is Session.ApiKey -> "Settings, signed in with ${session.provider.withArticle} API key"
        null -> "Settings"
    }
    IconButton(onClick = onClick, modifier = modifier.semantics { contentDescription = label }) {
        AccountBadge(session, size = 32.dp)
    }
}

@Composable
private fun AccountBadge(session: Session?, size: Dp) {
    val colors = AppTheme.colors
    val account = session as? Session.Account
    val initial = account?.let { (it.displayName ?: it.email)?.firstOrNull { c -> c.isLetterOrDigit() }?.uppercaseChar() }
    val avatar = account?.avatarUrl?.takeIf { it.isNotBlank() }
    if (account != null && initial == null && avatar == null) {
        ProviderMark(account.provider, size)
        return
    }
    val filled = initial != null || avatar != null
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(if (filled) colors.accentSoft else colors.surfaceRaised)
            .border(1.dp, if (filled) colors.accentSoft else colors.border, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        when {
            session is Session.ApiKey ->
                Icon(Icons.Outlined.Key, contentDescription = null, tint = colors.textMuted, modifier = Modifier.size(size * 0.55f))
            initial != null ->
                Text(initial.toString(), color = colors.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            else ->
                Icon(Icons.Outlined.Person, contentDescription = null, tint = colors.textMuted, modifier = Modifier.size(size * 0.6f))
        }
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

@Preview(name = "Account button states")
@Composable
private fun AccountButtonPreview() {
    val states = listOf(
        AuthState.SignedIn(Session.Account(Provider.EXA, "Ada Lovelace", "ada@example.com", null)),
        AuthState.SignedIn(Session.Account(Provider.EXA, null, "grace@example.com", null)),
        AuthState.SignedIn(Session.Account(Provider.PARALLEL, null, null, null)),
        AuthState.SignedIn(Session.ApiKey(Provider.BRAVE, "…9f2c")),
        AuthState.SignedOut,
    )
    Column {
        listOf(ThemeMode.LIGHT, ThemeMode.DARK).forEach { theme ->
            AppTheme(theme) {
                Surface {
                    Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        states.forEach { AccountButton(it, onClick = {}) }
                    }
                }
            }
        }
    }
}
