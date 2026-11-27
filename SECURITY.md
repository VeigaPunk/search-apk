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

The Android app in this repository. It keeps your provider API key or OAuth tokens
encrypted on the device and sends requests only to the provider you signed in to.
Problems in Exa, Parallel or Brave Search themselves belong with those providers.
`tools/fixture-server` is a local test tool and is not meant to be reachable from a
network.

## Checking a download

Release APKs are signed with the certificate whose SHA-256 is
`15e8f8b1bdc371e479333347733b96319352445f78958aa7675196f9729ed252`:

```sh
apksigner verify --print-certs search-apk.apk
```
