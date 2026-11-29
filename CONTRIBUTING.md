# Contributing to Jubudu

## Build

JDK 17 and the Android SDK (compileSdk 35):

```bash
./gradlew assembleDebug
```

See [docs/building.md](docs/building.md).

## Checks

All of these must pass (`./gradlew ktlintFormat` fixes formatting):

```bash
./gradlew ktlintCheck lintDebug testDebugUnitTest
```

## Rules

- Offline only: no network calls, analytics or proprietary dependencies.
- Invented test data only: never a real message, phone number, account number,
  balance or name in code, rules, tests or pull request text.
- Do not copy GPL or AGPL material.

Categorization rules are JSON files under `rules/`; see
[docs/adding-rules.md](docs/adding-rules.md).

## Strings

Jubudu ships English only; do not add `values-<language>` folders or
translations. Each feature puts its strings in its own file,
`app/src/main/res/values/strings_<feature>.xml`. Product name and URLs stay
in `strings_notranslate.xml`.

## Licence

Contributions are licensed under the [Apache License 2.0](LICENSE).
