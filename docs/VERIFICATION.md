# Verification record

This records exactly what was checked on devices and against live providers for users
assessing coverage and maintainers preparing a release; it does not imply untested
routes work.

## 0.6.0

Checked on 2026-12-06 on the Android 16 (API 36) emulator, against the fixture
server: 598 unit tests (3 live tests skipped), Android lint, the release build and
the fixture build, all from one clean run.

- **The answer-language fix on the R8 build.** The fixture build (the release
  build's shrinking plus the fixture interceptor) was signed in with the fixture
  keys for Parallel and Brave Search. A Portuguese question ("Como faco para
  instalar o aplicativo no meu telefone?") was detected on the device as Portuguese
  (ML Kit: pt 0.96, gl 0.03) and every provider was told to answer in Portuguese.
  The fixture answers in fixed English, so the guard discarded the opening of each
  answer and asked once more: the captured request bodies show Parallel's second
  `instructions` opening "Important: write the entire answer in Portuguese
  (português, pt)…", and Brave's server log shows two
  `brave-answer:fixture:slow:streaming:language=pt` chat requests whose second
  message opens with the same "Important:" line. The UI showed "Asking again in
  Portuguese · …" with the discarded answer's text withheld. An English question
  ("What is the tallest building in Europe?") passed on the first attempt:
  one chat request with `language=en` on Brave, and one answer request with English
  instructions on Parallel. This proves the detector runs after R8, because the
  prompt language comes from its verdict.
- **ML Kit and R8.** The first fixture run silently read every answer language as
  "cannot tell": R8 had stripped the no-argument constructors of ML Kit's
  component registrars, which ML Kit loads by name from its manifest metadata
  (`ComponentDiscovery: NoSuchMethodException` in logcat). `app/proguard-rules.pro`
  now keeps those three registrar classes; the run above is on the build with the
  rules.
- **Release APK.** `assemblyRelease` produced `app-release.apk`, 8,448,565 bytes
  (0.5.0: 2,965,381), signed with certificate SHA-256
  `15e8f8b1bdc371e479333347733b96319352445f78958aa7675196f9729ed252`.

Not checked: any live provider. The language wording in every request shape, the
guard's re-ask and the detector were exercised only against the fixture server and
emulator unit calibration; no live answer has been seen to comply.

## 0.5.0

Checked on 2026-11-28 on the same two emulators as 0.4.0: Android 16 (API 36) and
Android 8.0 (API 26, with Firefox). Automated checks: 522 unit tests (3 live tests
skipped unless enabled), Android lint, and the release and fixture builds, locally and
in CI.

- `fixture` build, API 36: the four answer routes (Exa account with deep research, Exa
  API key with its 429 and 402 errors, Parallel device sign-in then API key, Brave with
  an Answers key and with a Search-only key), each with a streamed answer, a
  follow-up, an error with Retry, and a kill and relaunch; a wrong key on every key
  sheet. Three providers signed in together: the Home pill and **Search with**, a
  switch during a running answer, a thread with answers from two providers and its
  notice, per-provider Sign out and the add-provider screen. Save history: Brave
  answers marked **Not saved** and gone after a relaunch, the export sheet's left-out
  count, Markdown and PDF export and Share thread without the unsaved answers, turning
  Exa's switch off and on. Discover, Library, the thread menu, licences (eight
  entries), themes, font scales 1.3 and 2.0, 320dp width, landscape, rotation and
  process death during an answer.
- Upgrade, API 36: the published 0.4.0 APK, signed in with a real Search-only Brave
  key and holding one thread, was updated in place with the release-signed 0.5.0
  build; the sign-in and the thread were kept.
- Live, API 36, release-signed build: with that Brave key, two follow-ups in a digest
  thread stayed on the thread's subject, the plan notice appeared once, and every
  result carried its own citation number. Exa's and Parallel's real sign-in pages
  opened and a wrong key on each provider showed its rejection without signing Brave
  out.
- `fixture` build, API 26: sign-in with keys for all three providers and the Exa
  account through Firefox, switching, a Brave answer marked not saved, Settings in the
  dark theme, licences, Markdown export through the older file picker, kill and
  relaunch. The release-signed build installed and showed Brave's live rejection of a
  wrong key.

Three changes were made after those walks. The AI-and-provider line on shared text
and the wording of the missing-thread screen were then seen on API 36 in a short
re-run on the released bytes, which also repeated a Brave digest with a follow-up.
Decoding of HTML entities in Brave results is covered by unit tests only: the fixture
sends none.

Not checked: TalkBack navigation, a physical phone, a provider switch that fails from
an already open sheet, and on a device that a follow-up to another provider leaves
out the earlier provider's answers (the fixture server does not record request
bodies; unit tests cover it).

## Live Brave Search, 2026-11-28

The published 0.4.0 APK ran on an Android 16 emulator with a real Brave Search key on
a Search-only plan. Sign-in, the web-search fallback digest, Discover, Markdown
export and sign-out worked. The direct digest and Discover requests returned ten web
results and twenty news stories respectively.

Brave's Answers endpoint answered that key with HTTP 400 `OPTION_NOT_IN_PLAN`, and a
wrong key with 422 `SUBSCRIPTION_TOKEN_INVALID`: the two error codes the app expects.
A valid key used outside its plan was not reported as an invalid key.

Discover's Brave request covers the current UTC date and three calendar dates before
it; it is not a rolling 72-hour window. One story observed in this run was 76 hours 22
minutes old while still inside the requested date range. Tapping a Discover card asks
`Tell me about: <title>` and spends a request; the open icon opens the publisher.

This run found two defects which were subsequently corrected in the source: the Brave
fallback did not include earlier questions in a follow-up, and bracketed footnote text
in a Brave snippet could be rendered as the wrong citation. The fallback now carries
earlier questions and sanitises snippet citation-like text; the 0.5.0 section above
records the live re-check.

The live run did not exercise successful streamed Brave Answers. Every authenticated
Exa and Parallel request, and successful streamed Brave Answers, have been run only
against the local fixture server.

## 0.4.0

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
- CI (GitHub Actions) runs the unit tests and lint of both flavors, `assembleRelease`
  and `assembleFixture` on every push to `main` and every pull request.

Not checked on a device: TalkBack navigation (the emulator images do not route injected
gestures through it; labels, roles and touch-target sizes were checked in accessibility
dumps), Android 12+ device-to-device transfer, and a physical phone.

Screenshots in `docs/screenshots/`: the five in the README and `discover-brave` were
retaken on 0.5.0; `brave-search-digest` and `thread-exa-account` on 0.4.0. The others
were captured on 0.3.0 or 0.4.0 and predate the provider line under each answer.

Not run against the live services initially, because it needs a real account or key:
an approved Parallel device sign-in (the token response after approval, and what
Parallel's device page shows after login); a completed Exa login; any authenticated
request to Exa or Parallel (Exa's `agent_run`, streamed `/answer` and `/search`;
Parallel's Responses stream and `/v1/search`), and successful streamed Brave Answers.
Their request and response shapes come from the providers' documentation. The separate
live Brave run above subsequently checked its sign-in key check, web and news search
and the plan-refusal response, all successfully. The wrong-key rejection and plan
refusal are therefore observed live, not inferred from third-party reports.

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
