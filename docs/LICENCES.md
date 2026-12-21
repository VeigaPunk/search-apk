# Third-party licence notices

This lists the notices bundled in the APK for users and distributors, and the assets
maintainers must preserve when dependencies change.

The app's own code is released under the [MIT License](../LICENSE); the APK carries
the same text (`search-apk-MIT.txt`).

The APK also bundles third-party work under its own terms. The texts are shown in the
app under **Settings → Open-source licences** and kept in
`app/src/main/assets/licenses/`, except the ML Kit notice, which only the `standard`
flavor bundles (`app/src/standard/assets/licenses/`):

- JetBrains Mono, patched by Nerd Fonts: SIL Open Font License 1.1
  (`JetBrainsMono-OFL.txt`).
- The Kotlin standard library, kotlinx.coroutines, kotlinx.serialization,
  kotlinx-collections-immutable, AndroidX and Jetpack Compose, OkHttp, Okio, Coil,
  Accompanist Drawable Painter, multiplatform-markdown-renderer and JetBrains
  Markdown, and (`standard` flavor only) the Firebase Components and Google DataTransport
  libraries that ML Kit needs: Apache License 2.0 (`Apache-2.0.txt`), with the NOTICE attributions of
  Kotlin, kotlinx.coroutines and kotlinx.serialization (`Apache-2.0-NOTICE.txt`).
- The Protocol Buffers runtime inside AndroidX DataStore: BSD 3-Clause License,
  Copyright 2008 Google Inc. (`protobuf-BSD-3-Clause.txt`).
- The `kotlin.time` code of the Kotlin standard library, based on ThreeTen: BSD
  3-Clause License, Copyright (c) 2007-present, Stephen Colebourne & Michael
  Nascimento Santos (`ThreeTen-BSD-3-Clause.txt`).
- The Public Suffix List that OkHttp bundles: Mozilla Public License 2.0
  (`PublicSuffixList-MPL-2.0.txt`). Its source is
  [`public_suffix_list.dat` at commit bf32ba1](https://github.com/publicsuffix/list/blob/bf32ba1ae6228a185ebf297d636f1c6541149c45/public_suffix_list.dat).
- `standard` flavor only: Google's ML Kit language identification (`com.google.mlkit:language-id` 17.0.6), with
  the model bundled in the APK, and the Google Play services base, basement and tasks
  libraries it brings along (`MLKit-NOTICE.txt`). These are **not open source**: ML Kit
  is used under the [ML Kit Terms of Service](https://developers.google.com/ml-kit/terms)
  and the Play services base libraries under the
  [Android Software Development Kit License](https://developer.android.com/studio/terms).
  ML Kit runs offline without Google Play services. It adds 3.0 MB to the release APK (5.9 MB,
  against 2.9 MB for `fdroid`), of which 1.9 MB is native code for four processor types and
  0.3 MB the model, and the `ACCESS_NETWORK_STATE` permission (needed by its Play services base libraries);
  the usage metrics it would report to Google are removed in
  `app/src/standard/AndroidManifest.xml` by dropping the `TransportBackendDiscovery` service. The notice also names the
  open-source components inside ML Kit.
- The Unicode IDNA Mapping Table 15.1.0 that OkHttp compiles in: Unicode License v3
  (`IDNA-Unicode-3.0.txt`); its source is
  [Unicode's IDNA data](https://www.unicode.org/Public/idna/15.1.0/IdnaMappingTable.txt)
  and its terms are the [Unicode licence](https://www.unicode.org/license.txt).

The in-app licence sheet presents nine collapsed entries (eight in the `fdroid` flavor,
which has no Language detection entry and no Firebase or DataTransport in Libraries),
each opening in place, in this order:

| Title | Summary | Asset |
| --- | --- | --- |
| Search | This app · MIT License | `search-apk-MIT.txt` |
| JetBrains Mono | Patched by Nerd Fonts · SIL Open Font License 1.1 | `JetBrainsMono-OFL.txt` |
| Libraries | The Apache-licensed libraries listed above · Apache License 2.0 | `Apache-2.0.txt` |
| Apache NOTICE files | Kotlin · kotlinx.coroutines · kotlinx.serialization | `Apache-2.0-NOTICE.txt` |
| Language detection | Google ML Kit language identification · ML Kit Terms of Service · Google Play services base libraries · Android Software Development Kit License | `MLKit-NOTICE.txt` |
| Protocol Buffers | Bundled in AndroidX DataStore · BSD 3-Clause License | `protobuf-BSD-3-Clause.txt` |
| ThreeTen | `kotlin.time` in the Kotlin standard library · BSD 3-Clause License | `ThreeTen-BSD-3-Clause.txt` |
| Public Suffix List | Bundled in OkHttp · Mozilla Public License 2.0 | `PublicSuffixList-MPL-2.0.txt` |
| Unicode IDNA Mapping Table | Compiled into OkHttp · Unicode License v3 | `IDNA-Unicode-3.0.txt` |
