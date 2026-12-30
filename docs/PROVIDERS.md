# Provider reference

This is the request-level and policy reference for users who want to understand an
integration and maintainers changing provider code. Interface names below live under
`app/src/main/java/com/searchapk/app/`.

## Sign-in and routing

The sign-in screen shows three provider tiles. Account routes open the provider's
sign-in page in a Chrome Custom Tab, or the default browser when no Custom Tabs
provider is installed; no WebView is used because Google blocks OAuth inside WebViews.
The API-key route opens a sheet that validates the pasted key, links to the provider's
key page and stores the key encrypted on the device.

Several providers may be signed in at once, with one session per provider. Re-signing
in to a provider replaces only that session and makes it active. An answer request is
routed to the provider recorded on its turn; Discover is routed to the active provider.
Switching providers affects subsequent questions, not running answers.

Each pasted key is checked with the provider's low-cost authenticated read:

| Provider | Sign-in route | Credential and endpoints |
| --- | --- | --- |
| Exa account | Continue with Google / Continue with email | OAuth access token, scope `mcp:tools`; authorization code + PKCE at `https://auth.exa.ai`, MCP requests to `https://mcp.exa.ai/mcp` with `Authorization: Bearer` |
| Exa API key | Use an Exa API key | `x-api-key` at `https://api.exa.ai`; key check `GET /websets/v0/teams/me`, rejecting 401 or 403 |
| Parallel account | Continue with Parallel | Device authorization grant, scope `key:read`, at `https://platform.parallel.ai/getKeys/`; the returned token is the user's API key |
| Parallel API key | Use a Parallel API key | `x-api-key` at `https://api.parallel.ai`; key check `GET /v1/monitors/stats`, rejecting 401 |
| Brave Search | Use a Brave Search API key | `X-Subscription-Token` at `https://api.search.brave.com`; key check `GET /res/v1/web/search?q=brave&count=1`, rejecting `SUBSCRIPTION_TOKEN_INVALID` |

A key check accepts any response other than the provider's explicit invalid-key
answer: keys are plan-scoped, and an endpoint outside the key's plan may refuse an
otherwise valid key. The exception is an HTTP redirect, which fails the check. Provider
API and OAuth clients do not follow redirects so a redirect cannot carry a credential
to another host.

Every backend maps provider errors to `SearchException` with a user-facing message.
401 responses request the same provider's credential again and retry once only when it
changed (for example through token refresh); an unchanged API key is not resent. Rate
limits (429), exhausted credits (402), server failures and network failures have
separate categories. A redirecting key check fails rather than accepting unverified
credentials.

### Exa account: OAuth and MCP

Exa's two account buttons both open `auth.exa.ai`, where the user chooses Google or
email (and can create an account). The app dynamically registers a public client and
runs authorization code + PKCE S256 with scope `mcp:tools` and resource indicator
`https://mcp.exa.ai/mcp`. Endpoint discovery uses
`GET https://auth.exa.ai/.well-known/oauth-authorization-server`. Its fallback paths
are `POST /api/oauth/register`, `GET /oauth/authorize`, `POST /api/oauth/token` and
`POST /api/oauth/revoke`. The redirect `com.searchapk.app:/oauth2redirect` is received
by `data/auth/OAuthRedirectActivity`. Refresh and token revocation are supported.

`POST https://mcp.exa.ai/mcp` speaks MCP over streamable HTTP with
`Authorization: Bearer`. The answer pipeline first calls `web_search_exa` for early
sources, then `agent_run` for the written answer, sources and three related questions.
Modes choose 6 / 8 / 10 / 12 early results for Fast / Search / Pro / Research. Agent
effort preferences are Fast `minimal` then `low`, Search `low`, Pro `medium`, Research
`xhigh` then `high`, subject to the server's advertised enum. Focus is a source-
preference prompt. Agent calls advertise an `outputSchema` when supported; it carries
Markdown answer, sources and related questions.

Discover uses `web_search_advanced_exa` with `category: "news"` when the server lists
it, and falls back to a dated `web_search_exa` query otherwise. The advanced request
uses the current date minus two calendar days and asks for up to 30 results. Stop
sends MCP `notifications/cancelled` when a request is awaiting a response; there is no
separate Agent-run cancellation API, so the run may continue on Exa's side. Waiting on
an Agent run fails after 30 minutes.

### Parallel account: device sign-in

`Continue with Parallel` dynamically registers a client at
`POST https://platform.parallel.ai/getKeys/register`, requests a device code at
`POST /getKeys/device/code`, opens the approval page and polls `POST /getKeys/token`.
The scope is `key:read`; the access token is itself the user's API key and goes in
`x-api-key` for API calls. There is no refresh or revocation endpoint: sign-out removes
the local key, which remains valid at Parallel until the user deletes it there.

Registration supplies the loopback redirect URI `http://127.0.0.1`, required by the
registration endpoint but unused by the device grant. Discovery is deliberately off:
the metadata at the issuer root describes `/getServiceKeys/` and account-management
scopes, not `/getKeys/`. The `/getKeys/` server publishes no metadata of its own. The
app stores pending device authorisation so an approval can be collected after process
death, and polls again when the browser returns because Android may stop a background
app's network while the browser is in front.

Parallel's public documentation describes an authorization-code route on `/getKeys/`
and a device grant on `/getServiceKeys/`; it does not describe the dynamic registration
and device grant on `/getKeys/` that this app uses. Those endpoints work today, but the
combination is not covered by that public documentation:
[OAuth provider](https://docs.parallel.ai/integrations/oauth-provider) and
[Account API](https://docs.parallel.ai/integrations/account-api).

## Answer language

A question's answer language is fixed once per ask, before any backend is called:
`data/language/AnswerLanguageResolver` reads the question with Google's ML Kit language
identification (on device, bundled model, no Google Play services or network), and
falls back to the thread's earlier questions and then the device language when the
question is too short or ambiguous to tell. The `fdroid` build has no detector, so its
questions always read as "cannot tell". The result travels on `AskRequest.language`
so every backend names the same language in its prompt.

Each backend states the language first and last, where its request layout allows it,
and the wording yields to a question that names a language explicitly:

- Exa API: `systemPrompt` opens and closes with the language; the `query`, which Exa
  also searches with, carries no language text. The related-questions call gets its own
  `systemPrompt` and schema descriptions naming the language.
- Parallel: `instructions` opens and closes with the language, a reminder closes the
  last `input` message, and the related-questions call has its own `instructions` and
  schema descriptions.
- Exa MCP: with `systemPrompt` the Agent prompt opens and closes with the language;
  without it the query opens with the full rule and closes with the reminder. The
  follow-up `web_search_exa` query sends the latest question alone and the `objective`
  prefers pages in the language; the answer schema describes the language too.
- Brave: the chat message opens with a lead line (second attempt only) and closes with
  a short reminder; a `language` field is sent when Brave lists the code and the
  question names no language, falling back to one retry without the field on a 422.
  The web-search fallback adds `search_lang`, and the Knowledge-gaps heading and the
  plan-fallback sentences are translated for the languages the app ships.

`LanguageGuardBackend` wraps the routing backend: it holds an answer's first 120 prose
letters, and when they are clearly in a language outside the accepted set (the target,
the device languages and the question's plausible ones) it discards the answer, shows
a progress line and asks once more with `languageRetry`. Follow-up questions in a
wrong language are dropped; text the app composed itself (`appWritten`) is never
checked because asking again would not change it.

## Exa API-key backend

All requests use `x-api-key` at `https://api.exa.ai`:

- `POST /answer` with `stream: true`, parsed as SSE. Modes select models `exa-fast`,
  `exa`, `exa-pro` and `exa-research`. Focus and the answer-language instruction go in
  `systemPrompt`; citation metadata arrives separately from the Markdown text. A second,
  non-streaming `/answer` request with an `outputSchema` asks for related questions.
- `POST /search` with `category: "news"`, `numResults: 20` and
  `startPublishedDate` three 24-hour days before the current instant for Discover.

A follow-up's query opens with the latest question and replays at most three earlier
turns after it with an explanatory header, so the retrieval side sees the question's
own words first; see [History across providers](#history-across-providers). In-stream
`ERROR` chunks and
HTTP errors map 401 to invalid credentials, 402 to depleted credits, 429 to rate
limiting and 5xx to server failure. Other error text is capped before display.

## Parallel (both credential routes)

All API calls use `x-api-key` at `https://api.parallel.ai`; an account token and a
pasted API key therefore share `ParallelBackend`.

Answers use `POST /v1/responses` streamed over SSE with model `parallel` and
`stream: true`. Reasoning effort is Fast `low`, Search `medium`, Pro `high` and Research
`high`; Research appends in-depth report instructions. Every non-Web focus adds a
source-preference hint. Academic and Social additionally set the `web_search` tool's
`filters.allowed_domains` to the domain lists in `ParallelBackend.kt`; News and Code
remain prompt-only. `web_search_call.search` actions become progress lines and
`open_page` actions add sources. `url_citation` annotations become `[n]` markers at
citation ends, numbered in text order, with uncited read pages appended to sources.

The last `user` message always ends with a one-line reminder of the answer language,
after any replayed answers that may be in another language. Once the answer stream is
accepted, one extra low-effort Responses request asks for three follow-up questions
using a JSON schema whose descriptions name that language. That request is already spent if the
answer is stopped or fails; failure of this optional call does not erase the answer.
Parallel sends answer text as one large delta before citations rather than streaming
word by word, so a stopped turn has no partial text.

Discover uses `POST /v1/search` with a topic objective, search queries, `max_results:
20` and `source_policy.after_date` three calendar days before today (UTC); the same
objective asks for articles published in the last three days. Results are sorted newest
first.

HTTP and stream errors recognise authentication failures (401 / `invalid_api_key`),
402 / credit or quota terms as depleted credits, 429 / rate-limit terms as rate
limiting and 408 / 5xx as server failures.

## Brave Search

Brave offers no account OAuth route. Every request sends `X-Subscription-Token` to
`https://api.search.brave.com`:

- `POST /res/v1/chat/completions`, model `brave`, `stream: true`, one `user` message.
  Fast, Search and Pro set `enable_citations: true` and
  `web_search_options.search_context_size` to `low`, `medium` and `high`. Research
  instead sets `enable_research: true`. Focus adds a source-preference paragraph to
  the user message; no system message or separate related-question call is used. The
  message opens with a lead line on a second attempt and always closes with a one-line
  reminder naming the answer language. A `language` field is sent when the code is in
  Brave's search-language set and the question names no language; a 422 `UNKNOWN`
  failure on a request that carried it is retried once without the field.
- `GET /res/v1/web/search`, used for key validation and the ten-result Search-only
  fallback digest, with `text_decorations=false` and `result_filter=web` for the digest
  and `search_lang` mapped from the answer language when the question names none
  (Portuguese and Chinese in the device's regional form, Norwegian as `nb`, only for
  codes in Brave's enum).
- `GET /res/v1/news/search` for Discover with `count=20`, `spellcheck=false` and
  `freshness=<UTC today minus three calendar days>to<today>`. This is a calendar-date
  range, not a rolling 72-hour window: a story can be a little older than 72 hours.
  Results are sorted newest first.

The answer stream's `<citation>` tags supply URL, favicon and snippet and become `[n]`
chips in first-appearance order. `<queries>`, `<analyzing>`, `<thinking>` and
`<progress>` become progress lines; `<blindspots>` is appended under **Knowledge
gaps**, with the heading and the fallback digest's sentences in the answer's language
where the app ships a translation and in English otherwise. Related questions are not
requested.

When Answers refuses the key's plan (`OPTION_NOT_IN_PLAN` or
`RESOURCE_NOT_ALLOWED`) before answer text, the key is remembered for the process and
the question falls back to one web-search request and a digest of up to ten results.
A follow-up on this path carries only the thread's earlier questions, never earlier
answers, and repeats the plan notice only once per thread. If the plan also lacks web
search, the app gives an explanatory error. A plan refusal after answer text fails the
partial turn rather than appending a digest.

Brave error codes override unreliable status meanings: `SUBSCRIPTION_TOKEN_INVALID`
is invalid authentication, `OPTION_NOT_IN_PLAN` and `RESOURCE_NOT_ALLOWED` are plan
refusals, `QUOTA_LIMITED` is depleted credits and `RATE_LIMITED` is rate limiting. A
wrong-key response can be retried once only if replacing the sign-in supplied a
different key. A live Brave Search-only key on 2026-11-28 returned HTTP 400
`OPTION_NOT_IN_PLAN`; a wrong key returned 422 `SUBSCRIPTION_TOKEN_INVALID`.

## History across providers

`Turn.provider` is fixed when the turn is created; older stored turns have `null` and
count as an unknown provider. `AskRequest.historyFor(provider)` keeps the user's
question on every legacy or cross-provider turn, but empties its answer, sources,
related questions, progress and errors. Turns belonging to the receiving provider are
retained. Consequently a follow-up to another provider carries earlier questions only,
never the other provider's answers. The thread shows this in one line before sending.

The four answer pipelines use that filtered history: Exa API and Brave compose a
bounded `Q:` / `A:` conversation; Parallel maps it to `user` / `assistant` messages;
Exa MCP uses `User:` / `Assistant:` in the Agent query. Brave's web-search fallback
never includes any answer, even Brave's: it combines only earlier questions to resolve
context. Discover requests are separate from thread history and go to the active
provider.

## Provider terms and storage

Each provider's own agreement governs what its key holder may do with search results
and generated answers, including storing, exporting, sharing or submitting them to
another service. It also determines the provider's processing of your account,
credentials, questions and conversation context. You, not the app, are responsible for
the terms of your plan and any publisher rights in source content; this documentation
is not legal advice and the app cannot make an otherwise prohibited use compliant.

- [Brave Search API Terms of Use](https://api-dashboard.search.brave.com/terms-of-service)
  permit only transient storage of results on its standard plans unless storage rights
  are separately granted; its [help page](https://api-dashboard.search.brave.com/documentation/resources/help-feedback)
  explains plan differences. The app's Brave **Save history** switch is therefore off
  by default: answers last only until the app closes and are omitted from exports.
  Turn it on only when your plan grants the necessary rights.
- [Exa's Terms of Service](https://exa.ai/terms) govern information obtained through
  its API and include limits on copying and transmitting it. Check the terms applying
  to your own account or negotiated agreement before persisting or sharing results.
- [Parallel's Customer Terms](https://parallel.ai/customer-terms) address the use and
  sharing of Customer Output, including limits involving other end customers and third
  parties. Keep private history or share results only as your own agreement permits.

The default setting is a conservative product choice, not a determination of your
entitlements. Provider privacy policies: [Exa](https://exa.ai/privacy-policy),
[Parallel](https://parallel.ai/privacy-policy),
[Brave](https://api-dashboard.search.brave.com/privacy-policy).

For deterministic examples of each route, use [FIXTURE.md](FIXTURE.md).
