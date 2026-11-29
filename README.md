# Jubudu

Jubudu is an offline SMS app for Android with rule-based sorting, verification-code
handling and a finance view. It is being extended for Persian and Iranian use. The
planned work (not yet available) is:

- Shamsi (Solar Hijri) dates
- Persian spam and verification-code detection
- Iranian bank messages
- backup compatible with SMS Backup & Restore

## Status

Early development, version 0.1.0.

## Building

Requirements: JDK 17 and the Android SDK (compileSdk 35).

```bash
./gradlew assembleDebug
```

Details are in [docs/building.md](docs/building.md); release signing is in
[docs/release-signing.md](docs/release-signing.md).

## Checks

```bash
./gradlew ktlintCheck lintDebug testDebugUnitTest
```

See [CONTRIBUTING.md](CONTRIBUTING.md). Categorization rules are JSON files under
[`rules/`](rules/); [docs/adding-rules.md](docs/adding-rules.md) describes them.

## Privacy

The app requests no INTERNET permission: no servers, telemetry or analytics.
Retrieving and sending picture messages is done by the Android system's MMS
service over the carrier network.

## Licence

[Apache License 2.0](LICENSE). See also [NOTICE](NOTICE).

## Based on ClearSMS

Jubudu is based on [ClearSMS](https://github.com/itsluminous/ClearSMS) 0.26.0
(commit dbfaf72) by the Clear SMS contributors, licensed under the Apache License 2.0.

Jubudu is not affiliated with or endorsed by the ClearSMS project.
