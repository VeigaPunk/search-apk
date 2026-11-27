# searchapk

> [!IMPORTANT]
> ## [Download the APK: search-apk.apk](https://github.com/VeigaPunk/search-apk/releases/latest/download/search-apk.apk)
>
> Always the latest release (now **v0.4.0**). Needs Android 8.0 or newer. Open the
> downloaded file and allow "install unknown apps" for your browser or file manager
> when Android asks. If 0.3.1 or an older build is installed, uninstall it first: those
> were signed with a debug key and Android will not install this one over them.
> Release notes and checksums: [all releases](https://github.com/VeigaPunk/search-apk/releases).

A Perplexity-like Android app with three search and answer providers:
[Exa](https://exa.ai), [Parallel](https://parallel.ai) and
[Brave Search](https://brave.com/search/api/). You sign in with your own account or
API key for one provider at a time; the app talks to that provider directly and has
no server of its own. Source favicons and article images load directly from the sites
that host them.

<p>
  <img src="docs/screenshots/sign-in-parallel.png" alt="Sign-in screen with the provider picker" width="24%">
  <img src="docs/screenshots/thread-parallel.png" alt="An answer with numbered citations and sources" width="24%">
  <img src="docs/screenshots/thread-brave-dark.png" alt="An answer in the dark theme" width="24%">
  <img src="docs/screenshots/discover-brave.png" alt="The Discover news feed" width="24%">
</p>

This is an independent project. It is not affiliated with, endorsed by or sponsored by
Exa, Parallel, Brave or Perplexity; their names are used only to say which services the
app can connect to. Use of each service is subject to that provider's own terms and
pricing.

- Package / applicationId: `com.searchapk.app`, app label **Search**.
- Kotlin + Jetpack Compose (Material 3), single activity, Navigation Compose,
  manual DI through `AppContainer`. minSdk 26, targetSdk 36, compileSdk 36, JDK 21.

What it does: answers with numbered `[n]` citations and a source list, follow-up
turns in one thread, Fast / Search / Pro / Research modes and a source focus,
related questions where the provider supplies them, a Discover news feed, a
searchable Library with swipe-to-delete and Undo, and **Export** of a thread from its
overflow menu as Markdown, PDF (A4, selectable text) or plain text through the
system file picker (disabled while a turn is still answering). Every provider is
told to **answer in the language of the user's latest question**, whatever the
language of the sources, the earlier turns or the app's own English prompt, unless
the user asks for another language (`data/AnswerLanguage.kt`). The whole UI is set in
**JetBrains Mono**.

## Signing in

The sign-in screen opens with the app wordmark and a row of three provider tiles:
Exa, Parallel and Brave Search. Each tile is a plain letter monogram; choosing one
shows that provider's routes. An account button opens the provider's sign-in page
in a Chrome Custom Tab (or the default browser when no Custom Tabs provider is
installed). A WebView is never used: Google blocks OAuth inside WebViews. The API
key route opens a bottom sheet that checks the pasted key, links to the provider's
key page, and stores the key encrypted on the device.

| Route | Button | Credential | Requests go to | Answer pipeline |
| --- | --- | --- | --- | --- |
| Exa account (OAuth) | "Continue with Google", "Continue with email" | Exa OAuth access token (scope `mcp:tools`), authorization code + PKCE, refresh and revoke | `https://mcp.exa.ai/mcp` (MCP over streamable HTTP, `Authorization: Bearer`) | `web_search_exa` for early sources, `agent_run` for the written answer |
| Exa API key | "Use an Exa API key" | Exa API key | `https://api.exa.ai` (`x-api-key`) | `POST /answer` streamed over SSE; `POST /search` for Discover |
| Parallel account (OAuth) | "Continue with Parallel" | Parallel OAuth access token (scope `key:read`, device authorization grant), which is itself the user's Parallel API key; no refresh, no revocation | `https://api.parallel.ai` (`x-api-key`) | `POST /v1/responses` streamed; one extra low-effort call for follow-up questions; `POST /v1/search` for Discover |
| Parallel API key | "Use a Parallel API key" | Parallel API key | `https://api.parallel.ai` (`x-api-key`) | Same as the Parallel account route |
| Brave Search API key | "Use a Brave Search API key" | Brave Search API key | `https://api.search.brave.com` (`X-Subscription-Token`) | `POST /res/v1/chat/completions` streamed; a key without the Answers plan falls back to a digest of `GET /res/v1/web/search` results; `GET /res/v1/news/search` for Discover |

Exa's two account buttons open the same page at `auth.exa.ai`, where the user
continues with Google or email (the page also creates accounts). Exa uses the
authorization code flow with PKCE; its redirect `com.searchapk.app:/oauth2redirect`
is received by `data/auth/OAuthRedirectActivity`. Brave Search offers no OAuth, so
it is API key only; with no account route, the key button is its only and therefore
primary route.

Parallel uses the OAuth device authorization grant (RFC 8628) on
`platform.parallel.ai` under `/getKeys/`, with scope `key:read`. The app calls those
endpoints directly: the metadata document at Parallel's issuer root describes a
different authorization server (`/getServiceKeys/`, account-management scopes) that
refuses `key:read`, and `/getKeys/` publishes no document of its own. Its authorization
code flow is not usable from a phone: registration accepts a custom-scheme redirect
URI, but after login Parallel refuses it ("redirect must be https"). The device flow
needs no redirect. The app requests a device code, opens Parallel's page for it in
the Custom Tab, and polls the token endpoint. Android stops a background app's
network a few seconds after the browser comes to the front, so an approval is
usually picked up when the user returns to the app. Returning before approving does
not cancel: the sign-in screen shows the code, a link to reopen the page, and
Cancel. The app registers its client once, with the loopback redirect URI
`http://127.0.0.1` that Parallel's registration requires and that is never used.

Parallel's access token is itself an API key, returned by the token endpoint once
the user approves. There is no refresh grant or revocation endpoint, so signing out
only forgets the key on the device; the key stays valid at Parallel until the user
deletes it there.

Every pasted key is checked with the cheapest authenticated read each provider
offers: `GET /websets/v0/teams/me` for Exa, `GET /v1/monitors/stats` for Parallel,
and one `GET /res/v1/web/search` (one result) for Brave Search. A key is rejected
only on that provider's own invalid-key answer: 401 or 403 for Exa, 401 for
Parallel, and the `SUBSCRIPTION_TOKEN_INVALID` error code for Brave Search. Any
other answer is accepted, because Brave Search keys are plan-scoped and an
endpoint outside the key's plan refuses an otherwise valid key. The one exception
is a redirect: provider API and OAuth requests never follow HTTP redirects (a
redirect to another host would carry the key with it), so a redirected key check
fails with "… redirected the key check. Try again later." instead of accepting the key.

`RoutingBackend` chooses the backend per request from the stored credential's
provider (and, for Exa, whether the credential is a key or a bearer token), so a
new sign-in takes effect on the next question. Each backend also refuses a
credential that belongs to another provider, so a request still running across a
provider switch stops instead of sending the new provider's key to the old one.

## Providers

Exa's two routes are described in the table above. Parallel and Brave Search have
one backend each:

**Parallel.** Answers use the Responses API: `POST /v1/responses` streamed over
SSE, plus `POST /v1/search` for the Discover feed, both at `api.parallel.ai` with
`x-api-key`. The search mode sets the reasoning effort: Fast `low`, Search
`medium`, Pro `high`, Research `high`. Research also appends instructions for an
in-depth report; a focus adds a prompt hint, and Academic and Social additionally
restrict the `web_search` tool to their domain lists. Progress comes from
`web_search_call` actions: a search action names its query, and `open_page`
actions add sources as pages are read. The answer's `url_citation` annotations
become `[n]` markers: each marker is inserted at the annotation's end, numbering
follows first appearance in the text, and read pages that were never cited are
appended to the source list. Once the answer stream is accepted, one extra
low-effort Responses call with a JSON schema asks for three follow-up questions;
if that call fails, the answer simply has none. Discover asks for up to 20 results
published in the last three days and sorts them newest first.

**Brave Search.** Answers use `POST /res/v1/chat/completions` streamed over SSE;
`GET /res/v1/web/search` supplies the fallback digest and `GET /res/v1/news/search`
supplies Discover, all at `api.search.brave.com` with `X-Subscription-Token`.
Fast, Search and Pro send `enable_citations` with
`web_search_options.search_context_size` set to `low`, `medium` and `high`;
Research sends `enable_research`. The stream carries `<citation>` tags with a URL,
favicon and snippet, which become sources; the app inserts `[n]` at the tag's
position, numbering by first appearance. `<queries>`, `<analyzing>`, `<thinking>`
and `<progress>` become progress lines, and `<blindspots>` is appended under
"Knowledge gaps". No follow-up questions are requested. Keys are plan-scoped:
when the Answers endpoint refuses the key's plan (`OPTION_NOT_IN_PLAN` or
`RESOURCE_NOT_ALLOWED`; the app remembers that key), the question falls back to
one `GET /res/v1/web/search` and a digest of the top 10 results with numbered
links, or an explanatory error when the plan lacks web search too. Discover
requests up to 20 news stories from the last three days and sorts them newest
first.

## Build and install

```sh
export ANDROID_HOME=$HOME/Android/Sdk      # platform android-36, build-tools 36.0.0
export PATH=$ANDROID_HOME/platform-tools:$ANDROID_HOME/build-tools/36.0.0:$PATH   # adb, apksigner
./gradlew :app:assembleDebug               # → app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease             # → app/build/outputs/apk/release/ (R8-shrunk)
./gradlew :app:testDebugUnitTest           # JVM unit tests
./gradlew :app:lintDebug                   # Android lint; errors fail the build
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

`assembleRelease` signs the APK when `keystore.properties` exists in the project root
(git-ignored; keys `storeFile`, `storePassword`, `keyAlias`, `keyPassword`) and writes
`app-release.apk`. Without that file it writes `app-release-unsigned.apk`, which has
to be signed before Android installs it.

Three of the unit tests call the live `mcp.exa.ai` and are skipped unless `EXA_LIVE=1`
is set.

`local.properties` is git-ignored; use the `ANDROID_HOME` environment variable.
`gradle.properties` keeps each build small (2.5 GB heap, in-process Kotlin compiler,
2-minute daemon idle timeout) so several builds can run on one machine at once.

Toolchain: Gradle 9.6.1 (wrapper), AGP 9.5.2 with built-in Kotlin, Kotlin 2.4.21.

### Releases

Release-signed APKs are on the
[releases page](https://github.com/VeigaPunk/search-apk/releases). Every release
carries its APK under the same asset name, `search-apk.apk`, so
<https://github.com/VeigaPunk/search-apk/releases/latest/download/search-apk.apk>
always resolves to the latest one. To cut a release:

1. Bump `versionCode` and `versionName` in `app/build.gradle.kts` (the MCP client
   version and the Settings version row both read them) and add
   `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`.
2. `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease :app:assembleFixture`,
   then walk the fixture APK on an emulator: it is the release build pointed at the
   fixture server, so it shows what R8 broke.
3. Check the signer: `apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk`
   must show certificate SHA-256
   `15e8f8b1bdc371e479333347733b96319352445f78958aa7675196f9729ed252`. An APK signed
   with any other key cannot update an installed copy.
4. Commit, tag and push, then copy the APK to `search-apk.apk` and run
   `gh release create v<versionName> search-apk.apk --target main`.

The signing key is not in this repository. Losing it means no further updates to
installed copies.

Releases 0.3.1 and older were signed with a debug key, so Android will not install a
release-signed build over them: uninstall the old app first. Threads are stored only on
the device and are removed with it; export the ones you want to keep.

### Why some libraries are not the newest release

compileSdk is held at 36 on purpose (android-37 is not installed on the build host).
These newer releases declare `minCompileSdk=37` in their AAR metadata and fail
`checkDebugAarMetadata` against android-36, so the catalog pins the newest release
that still builds against 36:

| Library | Pinned | First release that needs compileSdk 37 |
| --- | --- | --- |
| Compose BOM | 2026.06.01 (Compose 1.11.4, Material 3 1.4.0) | 2026.08.00 (Compose 1.12.0) |
| navigation-compose | 2.9.8 | 2.10.0 |
| androidx.core | 1.18.0 | 1.19.x |
| lifecycle (compose) | 2.10.0 | 2.11.0 |
| OkHttp / okhttp-sse / mockwebserver3 | 5.4.0 | 5.5.0 |
| Coil 3 | 3.5.0 | 3.6.x |
| multiplatform-markdown-renderer | 0.41.0 | 0.42.0 |

Moving to the newest releases is one deliberate step: install `platforms;android-37.x`,
set `compileSdk = 37` in `app/build.gradle.kts` (targetSdk can stay 36), and bump
the versions above in `gradle/libs.versions.toml`.

## Fixture build

There are no provider credentials on the build host, so a separate `fixture` build
type exercises the real app against deterministic, spec-shaped responses from all
three providers. `./gradlew :app:assembleFixture` produces
`app/build/outputs/apk/fixture/app-fixture.apk`: the release build (same R8 shrinking,
not debuggable) with the changes below, under the same `applicationId`. It is signed
with the debug key, so it installs over a debug APK, but a release-signed install has
to be uninstalled first.

What the variant changes:

- `app/src/fixture/java/com/searchapk/app/BuildHooks.kt` installs an OkHttp interceptor
  that rewrites requests by host, preserving method, headers, query and body:
  `api.exa.ai` → `http://10.0.2.2:8787/api`, `mcp.exa.ai` → `…/mcp-host`,
  `auth.exa.ai` → `…/auth`, `api.parallel.ai` → `…/parallel-api`,
  `platform.parallel.ai` → `…/parallel-auth`, `api.search.brave.com` → `…/brave-api`.
  `10.0.2.2` is the emulator's alias for the host machine. Every other host passes
  through untouched. The port is compiled in from the Gradle property `fixturePort`
  (default 8787).
- `app/src/fixture/AndroidManifest.xml` sets `android:usesCleartextTraffic="true"`
  (the fixture server is plain HTTP on the host loopback).

The `debug` and `release` builds contain neither the interceptor nor the cleartext
flag: `app/src/debug` and `app/src/release` provide a no-op `BuildHooks.configure`.

> [!WARNING]
> Because the fixture APK replaces a debug install and shares its data, it also
> inherits a credential stored by that install and would send it to the fixture server
> over plain HTTP. Sign out, or run `adb shell pm clear com.searchapk.app`, before
> installing the fixture build over a debug build that is signed in with a real account
> or key. (A release-signed install cannot be replaced by it; uninstalling that one
> deletes its data, credential included.)

Start the fixture server on the host (Bun, no dependencies):

```sh
bun tools/fixture-server/server.ts              # binds 0.0.0.0:8787; public base http://10.0.2.2:8787
bun tools/fixture-server/server.ts --access-ttl 65   # short-lived tokens, to watch a refresh
```

`--port` defaults to 8787, `--public-base` to `http://10.0.2.2:8787` (the
absolute host used in browser and OAuth URLs), and `--access-ttl` to 3600
seconds for Exa's access tokens.

To use another port, build the APK for it and start the server on it; the three
values have to agree:

```sh
./gradlew :app:assembleFixture -PfixturePort=8899
bun tools/fixture-server/server.ts --port 8899 --public-base http://10.0.2.2:8899
```

### Exa API

Every `/api` route requires the API key `fixture-key` (`x-api-key` or
`Authorization: Bearer`), so the "Use an Exa API key" sign-in accepts it. A wrong or
missing key returns `401 INVALID_API_KEY` on any method. The app's credit-free key
check is `GET /api/websets/v0/teams/me`, which returns a fixture team for
`fixture-key` and the usual 401 otherwise. `/api/answer` scenarios are selected by
text in the query:

| Query contains | Behaviour |
| --- | --- |
| `fixture:error` | a few deltas, then an in-stream `ERROR` chunk (500, "Upstream model failed") |
| `fixture:429` | HTTP 429 `RATE_LIMITED` |
| `fixture:402` | HTTP 402 `OUT_OF_CREDITS` |
| `fixture:slow` | 300 ms between deltas, for testing Stop |
| `fixture:short` | a one-sentence answer with 2 citations and no markers |
| `fixture:links` | a one-sentence answer with an https link, a `file:` link and an `intent:` link; the app opens only the https one |

`POST /answer` with `"stream": true` replays a long Markdown answer (headings, list,
table, fenced code, inline citations) as OpenAI-style delta chunks with 25–40 ms
gaps, then a citations chunk with 8 sources, then a cost chunk. Sending
`"model": "exa-research"` delays the first chunk by 4 s. Without `stream`, a request
with `outputSchema` returns `answer.questions`, and one without returns the full
answer string plus citations. `POST /search` returns 20 news-like results whose
content changes with the query topic. `GET` and unknown `/api` paths return the
`{"requestId","error","tag"}` envelope with 404.

### Exa account (OAuth + MCP)

The fixture also stands in for `auth.exa.ai` and `mcp.exa.ai`:

- `GET /auth/.well-known/oauth-authorization-server` returns metadata whose
  endpoints are absolute `<public-base>/auth/...` URLs. The app does not inspect
  `issuer`, and it takes an endpoint from the document only when it is https; the
  fixture build also accepts these plain-http endpoints on the fixture server's own
  origin.
- `POST /auth/api/oauth/register` returns a `client_id` like `mcp_fx…`. Any id
  with that prefix is accepted again after a server restart (the app caches its
  client id).
- `GET /auth/oauth/authorize` validates the client, redirect URI,
  `response_type=code`, `state` and an S256 `code_challenge`, then redirects to a
  small mobile-friendly **Exa Login (fixture)** page. Its "Continue with Google"
  link opens `com.searchapk.app:/oauth2redirect?code=…&state=…`; "Deny" returns
  `access_denied`. No real Google sign-in or Android account is involved.
- `POST /auth/api/oauth/token` validates the one-time code, redirect URI, client
  id and PKCE verifier (`S256`), and returns a JWT-shaped access token whose
  payload carries `Ada Fixture` / `ada@example.com`. `refresh_token` rotates the
  refresh token; reusing the old one fails with `invalid_grant`.
  `POST /auth/api/oauth/revoke` accepts any token. An unknown client gets a 200
  error page, which makes the app register a new client and retry.
- `POST /mcp-host/mcp` speaks MCP over SSE (`event: message` / `data:`). It
  requires `Authorization: Bearer <a current fixture access token>`; anything
  else is a 401 with `WWW-Authenticate`. It implements `initialize`,
  `notifications/initialized`, `tools/list` and `tools/call` for
  `web_search_exa`, `web_fetch_exa`, `web_search_advanced_exa` (listed by
  `tools/list` only when requested with `?tools=…`) and `agent_run`. A
  `notifications/cancelled` is answered with 202 and logged as
  `mcp:cancelled:request=<id>`.

`web_search_exa` returns 8 sources in the live text format. The advanced tool
with `category: "news"` returns 20 dated items for Discover. `agent_run` returns
`status: "running"` after about 2 s, then zero to two more running replies
depending on `effort`, then the completed package with a structured Markdown
`answer` (heading, list, table, code block and `[n]` citations), `sources` and
`relatedQuestions`. Its scenarios are separate from `/api/answer`:

| Run query contains | Behaviour |
| --- | --- |
| `fixture:error` | the run fails (`isError`, "Upstream model failed") |
| `fixture:slow` | keeps reporting running for 30 s, then completes |
| `fixture:plain` | completes with plain `output.text` and grounding only, no structured answer |

### Parallel (device flow + Responses API)

`/parallel-api` stands in for `api.parallel.ai`: `POST /v1/responses` (streamed or
as one JSON response), `POST /v1/search`, and the credit-free key check
`GET /v1/monitors/stats`, which returns zeroed monitor counts. Valid keys are
`fixture-key` and any key issued by the token endpoint:
`par_fx_<24 base64url characters>_<12-hex checksum>`, where the checksum recomputes, so issued keys keep
working after a server restart. A missing or unknown key gets Parallel's 401
(`code: 16`) before routing. Answer scenarios are selected by text in the
question:

| Question contains | Behaviour |
| --- | --- |
| `fixture:error` | three deltas, then `response.failed` (500, "The research run failed. Please retry.") |
| `fixture:429` | HTTP 429 rate-limit error |
| `fixture:402` | HTTP 402 insufficient-credits error |
| `fixture:slow` | 300 ms between stream events |
| `fixture:short` | a two-sentence answer with a shorter source list |

`POST /v1/search` honours `fixture:429` and `fixture:402` in the search objective
and otherwise returns up to 20 dated results for the Discover profile that matches
the query.

`/parallel-auth` stands in for `platform.parallel.ai`: metadata at
`/.well-known/oauth-authorization-server` (which the app does not read), registration at
`POST /getKeys/register`, device codes at `POST /getKeys/device/code`, and token
polling at `POST /getKeys/token`. Registration returns client ids of the form
`fxpar-<slug>-<8 hex>`. The device code endpoint returns a `XXXX-XXXX` user code and
a `verification_uri_complete` on the public base, valid for 600 seconds with a
2-second polling interval. That page, **Parallel (fixture)**, shows the code with
**Approve** and **Deny** links. Until one is chosen the token endpoint answers
`authorization_pending`; after Deny, `access_denied`; after expiry, `expired_token`;
after Approve it returns a freshly minted `par_fx_…` API key once, with scope
`key:read`, no expiry field and no refresh token.

### Brave Search

`/brave-api` stands in for `api.search.brave.com`. The subscription token is
checked before routing: a missing token gets a `422 VALIDATION` body and an
unknown token gets `422 SUBSCRIPTION_TOKEN_INVALID`. `fixture-key` has the Answers
plan; `fixture-key-search` has the Search plan, so the chat endpoint refuses it
with `400 OPTION_NOT_IN_PLAN` and exercises the app's fallback to a web-search
digest. Both keys work on the search endpoints.

The fixture serves `POST /res/v1/chat/completions` (streamed or blocking),
`GET /res/v1/web/search` (1–20 results, default 20) and `GET /res/v1/news/search`
(`count` 1–50 accepted, at most 20 returned, default 20, with publisher, favicon, image and a date within the
last three days; every sixth result omits its image so the UI fallback is
exercised). Answer scenarios are selected by text in the question:

| Question contains | Behaviour |
| --- | --- |
| `fixture:error` | three text deltas, then an in-stream 500 `INTERNAL_ERROR` |
| `fixture:429` | HTTP 429 `RATE_LIMITED` |
| `fixture:402` | HTTP 402 `QUOTA_LIMITED` |
| `fixture:slow` | 300 ms between deltas |
| `fixture:short` | a short answer: a heading and two sentences |

Research questions first stream `<queries>`, `<analyzing>`, `<thinking>` and
`<progress>` stages, then the answer, then a `<blindspots>` tag. Web and news
searches honour `fixture:429` and `fixture:402` in `q`.

The server logs one line per request, including the JSON-RPC method or tool call.

## Verification status

Checked for 0.4.0 on 2026-11-27, on two emulators: Android 16 (API 36, Google APIs
image, gesture navigation) and Android 8.0 (API 26, AOSP image, 3-button navigation,
with Firefox installed because that image has no working browser). No provider
credentials were available, so every signed-in flow ran against the fixture server.

- `fixture` build (the R8-shrunk release build pointed at the fixture server), API 36:
  every sign-in route (a wrong key on each provider; the Exa account with Deny and
  Continue; the Parallel account with Deny, Cancel and Approve; the Parallel and Brave
  keys). On each of the four answer routes (Exa API key, Exa account, Parallel, Brave):
  a full Markdown answer with citations, a citation opened in a Custom Tab, a
  follow-up, the sources sheet, related questions where the route has them, Stop, an
  in-stream error and Retry, Copy, Share and Rewrite, and the rate-limit and
  out-of-credits notices (except on the Exa account route, for which the fixture has no
  such scenario). Brave's Research mode and the digest for a key without the Answers
  plan. Discover, Library (search, swipe-delete with Undo and with expiry, row menu,
  Clear history), Settings for every sign-in type, the licences sheet, export to
  Markdown, PDF and plain text, sign-out and switching provider. Logcat was clean on
  every route.
- Same build, API 36, state: Home's draft, mode and focus, Library's search and
  Discover's topic and scroll position across rotation and process death; Library's
  Undo and row menu across rotation; an answer killed mid-stream comes back as Stopped
  with Retry.
- Same build, API 36, layout: Home in landscape at font scales 1.0, 1.3 and 2.0 and
  with the keyboard open; the mode and focus sheets in landscape at 1.3 and 2.0;
  sign-in, Home, a thread and Settings at 320dp width and font scale 2.0, in light and
  dark. Each was compared with a screenshot of the same condition on 0.3.1. Two cuts
  remain at 320dp with font scale 2.0: a long host name in Settings breaks inside the
  name, and the mode chip is shortened to "Sea…".
- Exa account route, API 36: Stop sent MCP `notifications/cancelled` every time a
  request was awaiting its reply (3 of 3) and never between polls (0 of 4).
- Same build, API 26: the keyboard stays closed on Home until the ask bar is tapped
  (cold start, Back from a thread, rotation, font-scale change, process death with a
  draft); the navigation buttons stay legible over scrolled content on Settings in
  both themes; the Exa API key, Exa account, Parallel account and Brave routes each
  with a Markdown answer, a follow-up, the sources sheet, Stop, and an in-stream error
  and Retry; Discover, Library, Settings, the licences sheet, a PDF export, rotation,
  font scale 1.3 and sign-out. Logcat was clean on every route. Seen there and not
  fixed: mid-scroll, the Sources sheet's rows show through the navigation buttons; and
  with a hardware keyboard, Tab and Enter type into the ask bar, so Send cannot be
  reached from the keys.
- Release-signed APK (`release` build), API 36 and API 26, against the live services
  without credentials: it installs and starts, and `run-as` is refused (not
  debuggable). A wrong API key is rejected by `api.exa.ai`, `api.parallel.ai` and
  `api.search.brave.com`. "Continue with Google" for Exa opens the real `auth.exa.ai`
  page. "Continue with Parallel" registers a client, gets a device code from
  `platform.parallel.ai` and opens Parallel's sign-in page; closing the tab shows the
  waiting panel with the code, and Cancel returns to the options.
- Only in unit tests (384 JVM tests, 3 of them the opt-in live ones): Keystore read
  failures, which OAuth endpoints are trusted, redirects not being followed, a late
  401 and short-lived tokens, each backend refusing another provider's credential, a
  failed settings read, a failed thread save and an unreadable thread file, racing
  asks, an Agent run without sources, page text posing as a search result, an
  unreadable Discover reply, Brave's plan refusal after text, the MCP cursor guard and
  the 30-minute limit, citation markers without a source, the answer-language rule in
  each provider's request, and the export file contents.
- CI (GitHub Actions) runs the unit tests, lint, `assembleRelease` and
  `assembleFixture` on every push to `main` and every pull request.

Not checked on a device: TalkBack navigation (the emulator images do not route injected
gestures through it; labels, roles and touch-target sizes were checked in accessibility
dumps), Android 12+ device-to-device transfer, and a physical phone.

Screenshots in `docs/screenshots/`: the four above, both Settings images,
`brave-search-digest` and `thread-exa-account` were retaken on 0.4.0. The others were
captured on 0.3.0 and show screens whose layout has not changed since.

Not run against the live services, because it needs a real account or key: an
approved Parallel device sign-in (the token response after approval, and what
Parallel's device page shows after login); a completed Exa login; any authenticated
request to any provider (Exa's `agent_run`, streamed `/answer` and `/search`;
Parallel's Responses stream and `/v1/search`; Brave Answers, web and news search).
Their request and response shapes come from the providers' documentation. In
particular, Brave's plan refusal (`OPTION_NOT_IN_PLAN`) and quota answer are not in
Brave's own docs and come from third-party write-ups; if Brave answers a valid key
used outside its plan with `SUBSCRIPTION_TOKEN_INVALID`, the key check would reject
that key.

Known behaviour: a Parallel answer appears when it is complete rather than word by
word, because Parallel streams the text as one delta followed by its citations, so a
stopped Parallel turn has no partial text. Parallel's follow-up-question call
(one low-effort request) is sent when the answer stream is accepted, so it is spent
even if the answer then fails or is stopped.

Answer streams have no idle timeout. If a provider stops sending without closing the
connection, the turn stays "streaming" until you press Stop; nothing fails it
automatically. The one bound is on the Exa account route: waiting on an Agent run
fails after 30 minutes. Stopping an answer on that route sends MCP
`notifications/cancelled`; whether Exa then stops the run, and its billing, is up to
Exa's server.

## Layout

```
app/src/main/java/com/searchapk/app/
  SearchApp.kt, MainActivity.kt, AppContainer.kt   app entry, manual DI
  core/Models.kt, core/Contracts.kt             Provider, Session, Credential,
                                                AuthRepository, SearchBackend, SearchException
  ui/theme/                                     AppTheme, AppTheme.colors, JetBrains Mono typography
  ui/components/                                AppWordmark, AppMark, ProviderMark, AskBar,
                                                Favicon, ErrorNotice, Skeleton
  ui/nav/                                       AppNavHost (auth gating, tabs, routes), LocalAppContainer
  data/RoutingBackend.kt                        picks the backend from the stored credential's provider
  data/AnswerLanguage.kt, data/PublishedInstant.kt   answer-language rule, publication-date parsing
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
tools/fixture-server/                             the Bun fixture server
fastlane/metadata/android/                        store listing and per-version changelogs
docs/screenshots/                                 screenshots from fixture runs
```

`SearchBackend` is the single data-layer interface; every backend failure is a
`SearchException` with a user-presentable message. `RoutingBackend` selects per
call, so signing in differently applies to the next question.

Navigation: `AuthState.Loading` shows the splash, `SignedOut` shows the sign-in
screen, `SignedIn` shows the bottom-bar shell (Home / Discover / Library) with
`thread/{id}` and `settings` pushed over it without the bottom bar.

## Design

Perplexity-like: near-black dark theme and off-white light theme, hairline borders,
large radii, one accent colour (blue `#1F40ED`, lifted to `#91A4FF` in dark, with
near-black text on it for 4.5:1 contrast), and
a large query-as-title type scale. Screens read extra tokens from `AppTheme.colors`
instead of hard-coding colours.

Typeface: [JetBrains Mono](https://github.com/JetBrains/JetBrainsMono), using the
no-ligature build (JetBrains Mono NL) as patched by Nerd Fonts (Mono, 3.5.1; no icon
glyphs are kept) in four static weights (400/500/600/700). The bundled
TTFs retain Latin, Greek, Cyrillic, punctuation, arrows, maths, box-drawing and
currency glyphs. Licence: SIL Open Font License 1.1, shipped in
`app/src/main/assets/licenses/JetBrainsMono-OFL.txt`.

The launcher icon is an original lens mark (a ring with a short handle, round-capped
strokes) on the accent blue; it does not reuse Exa's, Parallel's, Brave's or
Perplexity's logo artwork. `ui/components/AppWordmark.kt` pairs the same lens mark
with "search" in lowercase JetBrains Mono, and provider tiles use plain letter monograms
rather than provider logos. The launcher, monochrome and splash drawables under
`app/src/main/res/drawable/` share the mark's geometry.

## Licence

The app's own code is released under the [MIT License](LICENSE).

The APK bundles third-party work under its own terms, shown in the app under
Settings → Open-source licences: JetBrains Mono (SIL Open Font License 1.1,
`app/src/main/assets/licenses/JetBrainsMono-OFL.txt`), the Kotlin, kotlinx, AndroidX
and Jetpack Compose, OkHttp, Okio, Coil and Markdown renderer libraries (Apache License
2.0, `app/src/main/assets/licenses/Apache-2.0.txt`), and the Protocol Buffers runtime
shipped inside AndroidX DataStore (BSD 3-Clause License, Copyright 2008 Google Inc.,
`app/src/main/assets/licenses/protobuf-BSD-3-Clause.txt`).
