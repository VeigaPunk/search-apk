# Architecture and design

This describes the source layout, navigation, provider routing, local persistence and
visual design for contributors and code-reading agents; user instructions are in the
[README](../README.md).

## Source layout

```
app/src/main/java/com/searchapk/app/
  SearchApp.kt, MainActivity.kt, AppContainer.kt   app entry, manual DI
  AskActivity.kt                                "Ask Search" in other apps' share and selection menus
  core/Models.kt, core/Contracts.kt             Provider, Session, Credential,
                                                AuthRepository, SearchBackend, SearchException
  ui/theme/                                     AppTheme, AppTheme.colors, JetBrains Mono typography
  ui/components/                                AppWordmark, AppMark, ProviderMark, AskBar,
                                                Favicon, ErrorNotice, Skeleton
  ui/nav/                                       AppNavHost (auth gating, tabs, routes), LocalAppContainer
  data/RoutingBackend.kt                        routes a call to its turn's or active provider
  data/ProviderHistory.kt                       filters answers out of cross-provider history
  data/ProviderHttp.kt                          cancellable calls, SSE and JSON helpers of the backends
  data/language/                                the answer-language resolver and directive,
                                                LanguageReader, LanguageGuardBackend
  data/PublishedInstant.kt                      publication-date parsing
  data/exa/api/                                 Exa API key: ApiExaBackend (api.exa.ai)
  data/exa/mcp/                                 Exa account: McpExaBackend (mcp.exa.ai)
  data/parallel/                                Parallel: ParallelBackend, ParallelCitations
  data/brave/                                   Brave Search: BraveBackend, AnswerStreamParser
  data/auth/, data/settings/,
  ui/auth/, ui/settings/                        OAuth + API key sign-in, settings
  data/threads/, ui/thread/                     thread storage, answer engine, thread screen
  ui/home/, ui/discover/, ui/library/           Home, Discover, Library tabs
app/src/test/java/com/searchapk/app/               unit tests, same sub-paths as main
app/src/{debug,release,fixture}/                  per-build-type BuildHooks; the fixture manifest
app/src/{standard,fdroid}/                        per-flavor Flavor: standard binds ML Kit
                                                  (MlKitLanguageDetector, its notice, R8 rules
                                                  and manifest), fdroid binds no detector
tools/fixture-server/                             the Bun fixture server
fastlane/metadata/android/                        store listing and per-version changelogs
docs/                                           maintainer reference and screenshots
```

`SearchBackend` is the single data-layer interface; every backend failure is a
`SearchException` with a user-presentable message. `RoutingBackend` sends a question to
the provider recorded on its `Turn` (the active provider when its request was created).
Discover uses the active provider. Exa chooses `ApiExaBackend` for an API key and
`McpExaBackend` for an OAuth bearer token; the other providers have one backend each.
Switching the active provider affects the next question and Discover; an answer already
running uses the credential for the provider recorded on its request and keeps that
provider.

## Sign-ins

`AuthRecord` stores a map of provider to `StoredSession` (one session per provider, an
API key or OAuth tokens), the active provider, dynamically registered OAuth clients,
and at most one pending authorisation. Signing in replaces only that provider's session
and makes it active; other sessions remain. `AuthRecordSerializer` migrates the single
top-level session persisted by 0.4.0 and older into the map and makes it active.
Registered clients survive sign-out so each install registers once per provider.

`KeystoreAuthStore` encrypts the entire record with AES-256-GCM using an Android
Keystore key and writes it atomically in `noBackupFilesDir`. The record is neither
readable by other apps nor included in backups. `AuthRepository.credential(provider)`
resolves a credential for a request's provider whether it is active or not; Exa tokens
refresh as needed. Refresh attempts are serialised per provider, with independent
refreshes across providers. A failed token refresh signs out that provider only.

`AuthState.SignedIn` contains the list of sessions in `Provider` order plus the active
session. Home's provider pill opens a `Search with` sheet listing all providers;
Settings exposes the same list and per-provider sign-out. Signing out of the active
provider activates the first remaining signed-in provider in `Provider` order. Signing
out of the last session returns to `SignedOut`. Exa revocation is best-effort;
Parallel's token is an API key without refresh or revocation, so deleting it from the
device does not invalidate it at Parallel.

## Answer language

`ThreadEngineImpl` resolves the answer language once per ask, before the request is
built, through an `AnswerLanguageResolver` constructor function that `AppContainer`
backs with `LanguageReader(Flavor.languageDetector())` and the adjusted default locale
list. `AskRequest.language` and `languageRetry` carry the result to every backend, and
`requests.LanguageDirective` produces the wording each one inserts. The detector's
failure (an exception or a missing native library) reads as "cannot tell", so detection
never fails a question. The `standard` flavor detects with ML Kit. The `fdroid` flavor
has no detector: every question reads as "cannot tell", so the answer comes in the
thread's or the device's language and the guard never re-asks.

`AppContainer` wraps `RoutingBackend` in `LanguageGuardBackend`, so every provider's
answers pass the same check whichever route is chosen. The guard holds the first 120
prose letters, re-asks once through the same request with `languageRetry = true` when
the opening is clearly in a language outside `AnswerLanguage.accepted`, drops
wrong-language follow-up questions, and passes `TextDelta.appWritten` straight through.
A re-ask repeats the provider's work; the turn's progress line replaces the discarded
answer before the second attempt streams.

## Navigation

`AuthState.Loading` shows the splash, `SignedOut` shows the sign-in screen, and
`SignedIn` shows the bottom-bar shell (Home / Discover / Library) with `thread/{id}`,
`settings` and `add-provider/{provider}` pushed over it without the bottom bar.
`AppNavHost`'s routes are `tabs`, `home`, `discover`, `library`, `settings`,
`thread/{id}` and `add-provider/{provider}`. An add-provider screen returns to the
previous route both when sign-in succeeds and when the user leaves it.

`AskActivity` puts text from another app's share sheet or selection menu in
`AppContainer.sharedQuestion` and opens `MainActivity`. `AppNavHost` then goes to Home,
whatever is open, and Home adds the text to its ask field; nothing is sent. While signed
out, or while an add-provider screen is open, the text waits.

`AppContainer` builds one dependency graph per process. `ThreadEngineImpl` runs answers
in application scope so navigation does not interrupt streaming. A new thread or
follow-up captures the active provider once; Retry captures the provider active at
retry time, unless the user picked one for that answer (Rewrite, or a failed answer's
other providers). A picked provider gets the same filtered history as a follow-up.

## Thread storage and history

All threads are held in memory as a `StateFlow`; each snapshot's kept turns are mirrored
to `filesDir/threads.json` (see the retention rule below). Writes are coalesced, fsynced
to a temporary file and renamed atomically. While answers stream, only the threads being
answered are written, to `filesDir/threads.live.json`; when they end, or anything else
changes (a deletion or a setting included), the whole library is written and that side
file is deleted. The side file follows the same retention rule, and names the `stamp` of
the library it completes: on load it is laid over exactly that library and dropped
otherwise, so it can never bring back a deleted thread or an older answer. A turn still marked `STREAMING` when the
process died is reloaded as `STOPPED`. A file that cannot be read is never overwritten
and is read again before each write; a file that is damaged is salvaged thread by
thread, with what cannot be decoded dropped and no raw copy kept. A failed write is
retried with delay, and every write uses the Save history setting committed at that
moment.

Each `Turn` records its `provider`; `null` denotes a thread saved before 0.5.0 and is
treated as an unknown provider, never as the active one. `AskRequest.historyFor`
preserves questions for every earlier turn, but an answer, its sources and generated
follow-up questions are forwarded only to the provider that produced them. A thread
can thus switch provider without sending one provider's output to another. The UI
shows a notice before such a follow-up is sent and labels each answer with its
provider and mode.

`AppSettings.unsavedProviders` defaults to Brave Search because its standard API terms
allow only transient storage unless the key's plan grants storage rights. Exa and
Parallel save by default. `AppSettings.savesHistory(null)` is true, preserving legacy
threads. When saving is off for a provider its answers remain in memory until the app
closes but are not included in disk snapshots or exports; a thread with no kept turns
is marked `Not saved` in Library. Changing the setting rewrites the store: turning it
off removes that provider's stored turns at the next successful save, and turning it
on stores its in-memory turns from then on. `ThreadRepositoryImpl` waits for settings
to load before writing, so the defaults cannot accidentally discard saved history.

A save and a change of the setting never interleave: the writer reads the committed
setting, takes the memory snapshot and replaces the file inside
`SettingsRepository.withStableSettings`, and `update` waits for the save under way.
What can still be on disk: while a save is in progress, a temporary file in app-private
storage holds the snapshot being written. A temporary or outdated side file may remain after an
interrupted save; the app retries cleanup while running or after the next launch, when
storage is available. If saving is turned back on and the app closes before the next
save, answers already removed from the file are not restored. A stalled storage
operation has no fixed time bound.

`exportedThread` filters a thread to kept turns before Markdown, PDF or plain text
export. `Share thread` applies the same retention filter. Each exported answer ends
with `Turn.answerCredit`, naming AI generation and the provider when known.

## Design

The palette is a near-black dark theme and off-white light theme, hairline borders,
large radii, one accent colour (blue `#1F40ED`, lifted to `#91A4FF` in dark, with
near-black text on it for 4.5:1 contrast), and a large query-as-title type scale.
Screens read extra tokens from `AppTheme.colors` instead of hard-coding colours, and
`Theme.kt` maps the tokens to Material 3 component roles.

Typeface: [JetBrains Mono](https://github.com/JetBrains/JetBrainsMono), using the
no-ligature build (JetBrains Mono NL) as patched by Nerd Fonts (Mono, 3.5.1; no icon
glyphs are kept) in four static weights (400/500/600/700). The bundled
TTFs retain Latin, Greek, Cyrillic, punctuation, arrows, maths, box-drawing and
currency glyphs. Licence: SIL Open Font License 1.1, shipped in
`app/src/main/assets/licenses/JetBrainsMono-OFL.txt`.

The launcher icon is an original lens mark (a ring with a short handle, round-capped
strokes) on the accent blue; it does not reuse Exa's, Parallel's or Brave's logo
artwork. `ui/components/AppWordmark.kt` pairs the same lens mark with "search" in
lowercase JetBrains Mono, and provider tiles use plain letter monograms rather than
provider logos. The launcher, monochrome and splash drawables under
`app/src/main/res/drawable/` share the mark's geometry.

See [PROVIDERS.md](PROVIDERS.md) for the backends' request-level contracts and
[FIXTURE.md](FIXTURE.md) for the provider fixture.
