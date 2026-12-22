# Building, testing and releasing

This is the build, dependency and release reference for maintainers and advanced users
building the app from source.

## Build and install

You need JDK 21 and Android SDK platform 36 with Build Tools 36.0.0. Set
`ANDROID_HOME`; `local.properties` is git-ignored.

The app has two product flavors. `standard` is the GitHub release and Google Play
build. `fdroid` is the same app, same `applicationId` and `versionCode`, without
Google's non-free ML Kit language identification, for F-Droid's main repository: the
answer language then comes from the thread's earlier questions or the device
language, and answers are never re-asked for their language.

```sh
export ANDROID_HOME=$HOME/Android/Sdk      # platform android-36, build-tools 36.0.0
export PATH=$ANDROID_HOME/platform-tools:$ANDROID_HOME/build-tools/36.0.0:$PATH   # adb, apksigner
./gradlew :app:assembleStandardDebug       # → app/build/outputs/apk/standard/debug/app-standard-debug.apk
./gradlew :app:assembleStandardRelease     # → app/build/outputs/apk/standard/release/ (R8-shrunk)
./gradlew :app:assembleFdroidRelease       # → app/build/outputs/apk/fdroid/release/ (no ML Kit)
./gradlew :app:testStandardDebugUnitTest :app:testFdroidDebugUnitTest   # JVM unit tests
./gradlew :app:lintStandardDebug :app:lintFdroidDebug                   # Android lint; errors fail the build
adb install -r app/build/outputs/apk/standard/debug/app-standard-debug.apk
```

`assembleStandardRelease` signs the APK when `keystore.properties` exists in the project
root (git-ignored; keys `storeFile`, `storePassword`, `keyAlias`, `keyPassword`) and
writes `app-standard-release.apk`; `assembleFdroidRelease` signs `app-fdroid-release.apk`
the same way. Without that file they write `app-<flavor>-release-unsigned.apk`, which
has to be signed before Android installs it. The signing key is not in the repository;
losing it means no further updates to installed copies.

Three unit tests call the live `mcp.exa.ai` without credentials and are skipped unless
`EXA_LIVE=1` is set:

```sh
EXA_LIVE=1 ./gradlew :app:testStandardDebugUnitTest
```

`gradle.properties` keeps each build small (2.5 GB heap, in-process Kotlin compiler,
2-minute daemon idle timeout) so several builds can run on one machine at once.

Toolchain: Gradle 9.6.1 (wrapper), Android Gradle Plugin 9.5.2 with built-in Kotlin,
Kotlin 2.4.21. Android `minSdk` 26 (Android 8.0), `targetSdk` 36 and `compileSdk` 36.
The app is Kotlin and Jetpack Compose (Material 3), with one activity, Navigation
Compose and manual dependency injection through `AppContainer`.

## Releases

The current release-signed APK is `search-apk.apk` on the
[`downloads` branch](https://github.com/VeigaPunk/search-apk/tree/downloads), so
<https://github.com/VeigaPunk/search-apk/raw/downloads/search-apk.apk>
always opens the latest one; replace it there with every release. Notes are on the
[releases page](https://github.com/VeigaPunk/search-apk/releases). To cut a release:

1. Bump `versionCode` and `versionName` in `app/build.gradle.kts` (the MCP client
   version and the Settings version row both read them) and add
   `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`.
2. `./gradlew :app:testStandardDebugUnitTest :app:testFdroidDebugUnitTest :app:lintStandardDebug :app:lintFdroidDebug :app:assembleRelease :app:assembleStandardFixture`,
   then walk the fixture APK (`app/build/outputs/apk/standard/fixture/`) on an
   emulator: it is the release build pointed at the fixture server, so it shows what
   R8 broke.
3. Check the signer: `apksigner verify --print-certs app/build/outputs/apk/standard/release/app-standard-release.apk`
   must show certificate SHA-256
   `3ed110b0286a96add09b83271d31473c0aaa72637b9bc69f48505898af024907` (0.6.0 and older: `15e8f8b1bdc371e479333347733b96319352445f78958aa7675196f9729ed252`). An APK signed
   with any other key cannot update an installed copy.
4. Commit, tag (`v<versionName>`) and push, then copy the standard APK to `search-apk.apk`
   and run `gh release create v<versionName> search-apk.apk --target main`. The tag
   is what F-Droid's update check reads: it builds the `fdroid` flavor of every new
   `v*` tag itself and signs it with F-Droid's key.

Releases 0.3.1 and older were signed with a debug key, so Android will not install a
release-signed build over them: uninstall the old app first. Threads are stored only on
the device and are removed with it; export the kept answers you want to retain. A
provider whose **Save history** switch is off has no stored answers to export.

## Why some libraries are not the newest release

`compileSdk` is held at 36 on purpose (android-37 is not installed on the build host).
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
set `compileSdk = 37` in `app/build.gradle.kts` (`targetSdk` can stay 36), and bump
the versions above in `gradle/libs.versions.toml`.

See [FIXTURE.md](FIXTURE.md) for the fixture build and test server, and
[VERIFICATION.md](VERIFICATION.md) for the release test record.
