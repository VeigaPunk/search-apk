package com.searchapk.app.ui.thread

import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.tooling.preview.Preview
import com.searchapk.app.core.AppSettings
import com.searchapk.app.core.Focus
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.SearchThread
import com.searchapk.app.core.Source
import com.searchapk.app.core.ThemeMode
import com.searchapk.app.core.Turn
import com.searchapk.app.core.TurnStatus
import com.searchapk.app.ui.theme.AppTheme

private val PreviewSources = listOf(
    Source(
        url = "https://www.nature.com/articles/d41586-025-00123-4",
        title = "Solid-state batteries edge closer to the mass market",
        publishedDate = "2025-02-11T00:00:00.000Z",
        snippet = "Several manufacturers report pilot lines producing cells with sulfide electrolytes at automotive scale.",
        image = "https://media.nature.com/lw767/magazine-assets/d41586-025-00123-4/battery.jpg",
    ),
    Source(
        url = "https://en.wikipedia.org/wiki/Solid-state_battery",
        title = "Solid-state battery - Wikipedia",
        snippet = "A solid-state battery uses solid electrodes and a solid electrolyte instead of liquid or polymer gel electrolytes.",
    ),
    Source(
        url = "https://www.reuters.com/business/autos-transportation/toyota-solid-state-2027/",
        title = "Toyota targets 2027 launch for solid-state battery EVs",
        publishedDate = "2025-01-30",
        image = "https://www.reuters.com/resizer/toyota-battery.jpg",
    ),
    Source(url = "https://arxiv.org/abs/2501.01234", title = "Interfacial stability of sulfide solid electrolytes"),
    Source(url = "https://www.theverge.com/2025/1/8/solid-state-ces", title = "The solid-state battery hype at CES, explained"),
    Source(url = "https://spectrum.ieee.org/solid-state-battery", title = "What's really holding solid-state batteries back"),
)

private val PreviewAnswer = """
Solid-state batteries replace the liquid electrolyte with a **solid** one, which promises higher energy density and better safety [1][2].

## Where things stand
- **Toyota** plans its first solid-state EVs for 2027–2028 [3].
- Sulfide electrolytes lead in conductivity but are sensitive to moisture [4, 5].
- Manufacturing at scale remains the main hurdle [6].

| Chemistry | Energy density | Status |
| --- | --- | --- |
| Li-ion (liquid) | ~270 Wh/kg | Mass market |
| Solid-state (sulfide) | 350–500 Wh/kg | Pilot lines |

Cell makers still need to solve `dendrite` growth at high charge rates; see the [IEEE overview](https://spectrum.ieee.org/solid-state-battery) for details.
""".trimIndent()

private fun previewTurn(
    status: TurnStatus,
    answer: String = PreviewAnswer,
    sources: List<Source> = PreviewSources,
    related: List<String> = emptyList(),
    statusMessage: String? = null,
    error: String? = null,
) = Turn(
    id = "turn-${status.name}",
    query = "How close are solid-state batteries to mass production?",
    mode = SearchMode.PRO,
    focus = Focus.WEB,
    createdAt = 0L,
    answer = answer,
    sources = sources,
    related = related,
    status = status,
    statusMessage = statusMessage,
    error = error,
    provider = Provider.EXA,
)

private fun previewThread(vararg turns: Turn) = SearchThread(
    id = "preview",
    title = turns.first().query,
    turns = turns.toList(),
    createdAt = 0L,
    updatedAt = 0L,
)

private val NoCallbacks = ThreadCallbacks(
    onBack = {}, onAsk = { _, _, _ -> true }, onDraftChange = {}, onSubmitDraft = { _, _ -> }, onStop = {}, onRetry = { _, _ -> }, onOpenLink = {},
    onCopy = {}, onShare = {}, onShareThread = {}, onDelete = {},
)

@Composable
private fun PreviewPage(theme: ThemeMode, thread: SearchThread, activeProvider: Provider = Provider.EXA) {
    AppTheme(theme) {
        Surface {
            ThreadPage(thread, "", NoCallbacks, remember { SnackbarHostState() }, activeProvider, Provider.entries, AppSettings())
        }
    }
}

@Preview(name = "Thread · streaming", widthDp = 390, heightDp = 844, showSystemUi = true)
@Composable
private fun ThreadStreamingPreview() {
    PreviewPage(
        ThemeMode.LIGHT,
        previewThread(
            previewTurn(
                TurnStatus.STREAMING,
                answer = "",
                sources = PreviewSources.take(5),
                statusMessage = "Reading 5 sources",
            ),
        ),
    )
}

@Preview(name = "Thread · complete, dark, next question to another provider", widthDp = 390, heightDp = 1400)
@Composable
private fun ThreadCompletePreview() {
    PreviewPage(
        ThemeMode.DARK,
        previewThread(
            previewTurn(
                TurnStatus.COMPLETE,
                related = listOf(
                    "Which companies are closest to shipping solid-state cells?",
                    "How do sulfide and oxide electrolytes compare?",
                    "Will solid-state batteries make EVs cheaper?",
                ),
            ),
        ),
        activeProvider = Provider.PARALLEL,
    )
}

@Preview(name = "Thread · failed follow-up", widthDp = 390, heightDp = 1400)
@Composable
private fun ThreadFailedPreview() {
    PreviewPage(
        ThemeMode.LIGHT,
        previewThread(
            previewTurn(TurnStatus.COMPLETE).copy(id = "first"),
            previewTurn(
                TurnStatus.FAILED,
                answer = "",
                sources = emptyList(),
                error = "This key is out of credits. Add credits to keep searching.",
            ).copy(query = "Which carmakers have announced solid-state models?"),
        ),
    )
}

@Preview(name = "Sources sheet", widthDp = 390)
@Composable
private fun SourcesListPreview() {
    AppTheme(ThemeMode.LIGHT) {
        Surface { SourcesList(PreviewSources, onOpenSource = {}) }
    }
}

@Preview(name = "Thread · Brave Search answer not saved, small, large font", widthDp = 320, heightDp = 1400, fontScale = 2f)
@Composable
private fun ThreadNotSavedPreview() {
    PreviewPage(
        ThemeMode.DARK,
        previewThread(
            previewTurn(TurnStatus.COMPLETE, sources = emptyList()).copy(id = "first"),
            previewTurn(TurnStatus.COMPLETE, sources = emptyList()).copy(query = "Which carmakers have announced solid-state models?", provider = Provider.BRAVE),
        ),
        activeProvider = Provider.BRAVE,
    )
}
