# searchapk

An independent Android app for asking [Exa](https://exa.ai),
[Parallel](https://parallel.ai) and [Brave Search](https://brave.com/search/api/)
questions and getting cited answers from live web results. You bring your own account
or API key, follow up in the same thread, browse Discover, and choose what is kept or
exported. The Android package is `com.searchapk.app`; its launcher label is **Search**.

Answers come **in the language of the question**. The app works that language out on
the device before it asks (Google's ML Kit language identification, bundled and
offline, no Google Play services needed): from the question itself when it is a clear
sentence, otherwise from the thread's earlier questions, otherwise from the device
language. Every provider is told that language by name, whatever the language of the
sources, the earlier turns or the app's own English prompt; a language the question
explicitly asks for still wins. An answer that clearly comes back in another language
is discarded before any of it is shown and asked for once more, with a progress line
that says so; follow-up questions in another language are left out. A question that
names a language ("answer in Spanish", a translation) is not checked, and neither is
the second attempt. ML Kit is a non-open-source Google dependency: see
[the licence notices](docs/LICENCES.md) for its terms, size and the permission it adds.
The `fdroid` build leaves ML Kit out: its answers come in the thread's or the device's
language, and it never re-asks for a language.

<p>
  <img src="docs/screenshots/sign-in-parallel.png" alt="Sign-in screen with the provider picker" width="19%">
  <img src="docs/screenshots/thread-parallel.png" alt="An answer with numbered citations and sources" width="19%">
  <img src="docs/screenshots/providers-switch.png" alt="Switching between signed-in providers on Home" width="19%">
  <img src="docs/screenshots/thread-brave-dark.png" alt="An answer in the dark theme, marked not saved" width="19%">
  <img src="docs/screenshots/settings-providers.png" alt="Settings with a Save history switch for each provider" width="19%">
</p>

## Get the app

> [!IMPORTANT]
> **[Download search-apk.apk](https://github.com/VeigaPunk/search-apk/raw/downloads/search-apk.apk)**.
> Always the latest version; Android 8.0 or newer. Open the download and allow
> "install unknown apps" when Android asks. Uninstall 0.3.1 or older first: its debug
> signature cannot be updated by this release.
> [Release notes](https://github.com/VeigaPunk/search-apk/releases) · [checksums](https://github.com/VeigaPunk/search-apk/tree/downloads).

## What you need

You need your own account or API key for at least one provider. Account sign-in opens
the provider's page in your browser; an API key is checked, then stored encrypted on
the device. Provider use and any charges are governed by your account or plan.

| Provider | How you sign in | Where to get a key | What you get |
| --- | --- | --- | --- |
| Exa | Exa account (Google or email), or API key | [API keys](https://dashboard.exa.ai/api-keys) | Written answers with citations |
| Parallel | Parallel account, or API key | [API keys](https://platform.parallel.ai) | Written answers with citations |
| Brave Search | API key only | [API keys](https://api-dashboard.search.brave.com/app/keys) | Written answers with citations; a Search-only key gives a digest of search results |

## Use it

1. **Sign in.** Choose a provider tile, then its account or API-key route. Signing in
   again replaces that provider's sign-in without signing out the others.
2. **Ask.** Type a question on Home. **Fast** gives quick answers, **Search** a
   balanced sourced answer, **Pro** more sources and reasoning, and **Research** an
   in-depth report. **Focus** steers sources towards Web, Academic, News, Social or
   Code. Answers are written in the language of your question. In other apps, share text
   or a link to **Ask Search**, or select text and pick **Ask Search** from the selection
   menu: it lands in Home's ask field, below any draft, and is sent only when you send it.
3. **Follow up.** Ask again inside a thread and choose a suggested question when one
   is available. Stop keeps any partial text and offers Retry; Copy, Share and Rewrite
   sit under a finished answer. Each answer names its provider and mode. Signed in to
   several providers, **Rewrite** lets you pick which one answers again, and a failed
   answer offers the others beside Retry. The new answer replaces the old one, and the
   active provider stays as it is.
4. **Discover.** Pick a news topic and pull to refresh. Tapping a story asks
   `Tell me about: <title>` with News focus, which spends a provider request; the
   small open icon opens the publisher's page.
5. **Library.** Search threads by title, question or answer, swipe to delete with Undo,
   or use the row menu. A session-only thread is marked **Not saved**.
6. **Export.** A thread's overflow menu exports kept answers as Markdown, PDF (A4)
   or plain text through the system file picker; **Share thread** shares the same kept
   answers. Each exported answer ends with an AI-and-provider line.
7. **Switch or add providers.** Home's provider pill opens **Search with**. Settings
   lists every provider under **Providers**; a new sign-in becomes active. An answer
   already running keeps its provider. A follow-up to another provider carries your
   earlier questions, never its answers; the thread tells you before you send.
8. **Choose what is saved.** Each provider has a **Save history** switch. It is on by
   default for Exa and Parallel, off for Brave Search because Brave's standard terms
   allow only transient storage unless the key's plan grants storage rights. With it
   off, that provider's answers stay visible until the app closes and are left out of
   saved history and exports. Turning it off removes that provider's already saved
   answers at the next history save, not instantly. Threads saved by 0.4.0 or earlier
   have no provider record and stay as they are.
9. **Sign out.** Settings has a **Sign out** for each provider. Signing out of the
   active one chooses the next signed-in provider; signing out of the last returns to
   the sign-in screen. Saved history stays unless its Save history switch is off.

The [provider reference](docs/PROVIDERS.md) documents the routes and limits of each API.

## Privacy: what leaves and stays on your phone

Credentialed sign-in and API requests go straight from your phone to the provider you
chose for that question. A follow-up also sends its permitted thread context, as
described above. The app has **no server of its own, no analytics and no ads**.

Source favicons and article images are fetched from the sites or image servers that
host them; for Brave results that is Brave's image proxy, not the original site.
Opening a source or publisher page is a separate browser request. Exported and shared
text goes only to the destination you choose.

Your signed-in keys and tokens are stored encrypted on the device, never backed up or
transferred. Kept thread history is in app-private storage and is not backed up;
deleting the app deletes its stored history, but not files you already exported.

Each provider's terms govern what you, as its key holder, may store, export or share,
and how it processes your requests. You are responsible for the terms of your plan and
for checking that saving or sharing your results is permitted; the app does not make a
particular use compliant. See [privacy details](SECURITY.md) and
[links to the provider terms](docs/PROVIDERS.md#provider-terms-and-storage).

## Check a download

With Android SDK Build Tools installed, check that the signer reports release
certificate SHA-256
`3ed110b0286a96add09b83271d31473c0aaa72637b9bc69f48505898af024907` for 0.7.0 and later, or
`15e8f8b1bdc371e479333347733b96319352445f78958aa7675196f9729ed252` for 0.4.0 to 0.6.0:

```sh
apksigner verify --print-certs search-apk.apk
```

Android only updates an installed copy with an APK that has the same fingerprint. To move
from 0.6.0 or older to 0.7.0, export the threads you want to keep, uninstall the old app,
then install the new one.

## Build from source

You need JDK 21 and the Android SDK (platform 36 and Build Tools 36.0.0). From the
repository root:

```sh
export ANDROID_HOME=$HOME/Android/Sdk
./gradlew :app:assembleStandardDebug
./gradlew :app:assembleStandardRelease
./gradlew :app:testStandardDebugUnitTest :app:lintStandardDebug
```

The debug APK is `app/build/outputs/apk/standard/debug/app-standard-debug.apk`. Release
signing is optional: `app-standard-release-unsigned.apk` needs signing before
installation. The `fdroid` flavor (`./gradlew :app:assembleFdroidRelease`) is the same
app without Google's ML Kit. Build, dependency, live-test and release details are in
[docs/RELEASING.md](docs/RELEASING.md); structure and design are in
[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Known limits

- Answer streams have no idle timeout: a provider that stops sending without closing
  the connection leaves the turn streaming until you press Stop. The Exa account
  route alone bounds a waiting Agent run to 30 minutes. Stopping that route sends an
  MCP cancellation, but the run and its billing may continue on Exa's side.
- A stopped Parallel answer has no partial text (Parallel supplies one large delta).
  Its low-effort follow-up-questions request is spent as soon as the answer stream is
  accepted, even when you stop the answer or it fails.
- With a real Search-only Brave key, on Android 16 emulators: 0.4.0 updated in place
  to 0.5.0 keeping its sign-in and thread, and sign-in, the web-search digest with
  follow-ups, Discover (on 0.4.0), export and sign-out worked. Brave returned the
  expected `OPTION_NOT_IN_PLAN` for Answers and `SUBSCRIPTION_TOKEN_INVALID` for a
  wrong key.
- Streamed Brave Answers and all authenticated Exa and Parallel requests have only
  run against the fixture server. TalkBack and a physical phone were not checked. See
  [the verification record](docs/VERIFICATION.md) for what was run.
- The answer-language check and every provider's new language wording were only
  observed against the fixture server, never against a live provider: no live answer
  has yet been seen to comply. A re-ask after a wrong-language answer repeats the
  provider's work and so doubles the wait, which is minutes in Research mode, and
  only the start of an answer (its first 120 prose letters) is checked.
- A thread whose first answer is not kept but which holds a later kept answer is
  still stored with its title, which is your first question.

## Licence and independence

The app is released under the [MIT License](LICENSE). Third-party notices are in the
app under **Settings → Open-source licences** and listed in
[docs/LICENCES.md](docs/LICENCES.md).

This independent project is not affiliated with, endorsed by or sponsored by Exa,
Parallel or Brave; their names identify the services the app can connect to. For
F-Droid: it depends on non-free network services, namely those three providers' APIs;
the `fdroid` flavor bundles no non-free code.

## Documentation

- [Providers](docs/PROVIDERS.md): sign-in, requests, routing, errors and terms; for
  users who want API details and maintainers changing integrations.
- [Fixture server](docs/FIXTURE.md): deterministic provider builds, routes and test
  scenarios; for contributors and testers.
- [Verification](docs/VERIFICATION.md): what was and was not exercised, live and on
  emulators; for readers assessing confidence and release testers.
- [Releasing](docs/RELEASING.md): toolchain, signing, pins and release steps; for
  maintainers and people building from source.
- [Architecture](docs/ARCHITECTURE.md): code layout, navigation, storage and design;
  for contributors and code-reading agents.
- [Third-party licences](docs/LICENCES.md): every notice bundled in the APK; for users,
  distributors and maintainers.
