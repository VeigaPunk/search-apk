# Security policy

## Supported versions

Only the latest [release](https://github.com/VeigaPunk/search-apk/releases/latest) gets
fixes. Builds 0.3.1 and older were debug-signed and debuggable; replace them with the
current release.

## Reporting a vulnerability

Report it privately: open
<https://github.com/VeigaPunk/search-apk/security/advisories/new> (the repository's
**Security** tab, **Report a vulnerability**). Please do not open a public issue for a
vulnerability, and never put a real API key or token in a report.

Useful details: the app version (Settings), the Android version, the sign-in route
(Exa account, Exa API key, Parallel account, Parallel API key or Brave Search API key)
and the steps to reproduce.

## Scope

The Android app in this repository. You can sign in to several providers at once. Each
credentialed request goes straight from your device to the provider assigned to that
question; the app has no server of its own, no analytics and no ads. A follow-up to
another provider carries your earlier questions but never the other provider's
answers.

Your signed-in keys and tokens are stored encrypted on the device, never backed up or
transferred. A per-provider **Save history** switch controls whether that provider's
answers are kept on the device or exported. Source favicons and article images are
fetched from the sites or image servers that host them; for Brave results that is
Brave's image proxy, not the original site. Exported and shared text goes to the
destination you choose. Text that another app hands to **Ask Search** only fills Home's ask
field; it reaches a provider when you send it.

Problems in Exa, Parallel or Brave Search themselves belong with those providers.
Their own terms govern storage and sharing of results, and you are responsible for the
terms of your plan. `tools/fixture-server` is a local test tool and is not meant to be
reachable from a network.

## Checking a download

Release APKs from 0.7.0 are signed with the certificate whose SHA-256 is
`3ed110b0286a96add09b83271d31473c0aaa72637b9bc69f48505898af024907`;
0.4.0 to 0.6.0 used
`15e8f8b1bdc371e479333347733b96319352445f78958aa7675196f9729ed252`:

```sh
apksigner verify --print-certs search-apk.apk
```
