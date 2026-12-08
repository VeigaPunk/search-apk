# Fixture build and server

This is the complete fixture-build and fixture-server reference for contributors and
testers who need deterministic provider responses without real credentials.

There are no provider credentials on the build host, so a separate `fixture` build
type exercises the real app against deterministic, spec-shaped responses from all
three providers. `./gradlew :app:assembleStandardFixture` produces
`app/build/outputs/apk/standard/fixture/app-standard-fixture.apk` (`assembleFixture`
also builds the `fdroid` flavor's): the release build (same R8 shrinking,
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
./gradlew :app:assembleStandardFixture -PfixturePort=8899
bun tools/fixture-server/server.ts --port 8899 --public-base http://10.0.2.2:8899
```

## Exa API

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

## Exa account (OAuth + MCP)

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

## Parallel (device flow + Responses API)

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

## Brave Search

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

The server logs one line per request, including the JSON-RPC method or tool call. A
Brave Answers request's label also names the `language` field it carried
(`brave-answer:<scenario>:<mode>:language=pt`), and a question that asks for a
`search_lang` outside Brave's enum is refused with its 422, as the schema says.
