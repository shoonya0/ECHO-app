# ECHO Android

The Android client of **ECHO**, a real-time chat app. Users sign up or log in, manage
contacts (requests, favourites, blocking, suggestions), open direct chats and message in
real time over a WebSocket, and edit their profile and theme.

The server is a separate Go repo: [`shoonya0/ECHO`](https://github.com/shoonya0/ECHO).

## Stack

- Kotlin 2.2, Jetpack Compose (Material 3)
- Hilt for dependency injection
- Retrofit + OkHttp (REST) and an OkHttp WebSocket client (real-time)
- kotlinx.serialization, coroutines and Flow
- Gradle 9.5 (Kotlin DSL), AGP 9.3, one module: `:app`
- minSdk 34, targetSdk 36

## Project layout

```text
app/src/main/java/com/shoonya/echo/
├── EchoApplication.kt, MainActivity.kt, MainNavigation.kt
├── core/       data, di, domain, presentation, theme, util
└── features/   auth, chat, contacts, home, settings
```

Layers: presentation → domain ← data; `domain/` is plain Kotlin. The rules and the main
flows are in [`_docs/architecture-overview.md`](_docs/architecture-overview.md).

## Getting started

Requirements: Android Studio with the Android SDK (it writes `local.properties`), JDK 17+,
and the ECHO backend running on port 8080 for anything beyond the login screen.

```powershell
# Build and run unit tests (PowerShell; use ./gradlew in bash)
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest
```

Backend URLs come from `BuildConfig` in `app/build.gradle.kts`:

| Build | API | WebSocket |
| --- | --- | --- |
| debug | `http://10.0.2.2:8080` (your machine's localhost from the emulator) | `ws://10.0.2.2:8080` |
| release | `https://echo.example.com` (placeholder in `app/build.gradle.kts`; set your server) | `wss://echo.example.com` |

## Checks

```bash
node scripts/verify.mjs          # fast: docs, architecture, ktlint, compile, unit tests
node scripts/verify.mjs --full   # adds Android lint, UI-test compile, debug APK, device UI tests
./gradlew spotlessApply          # fix formatting
```

## Try it with two users

Chat, presence and unread counts need two users online at once.
[`local-testing/`](local-testing/README.md) starts two emulators against your local
backend so you can be user A and user B side by side.

## Documentation

| Need | Read |
| --- | --- |
| Where the app stands, active work, known issues | [`_docs/current-state.md`](_docs/current-state.md) |
| All docs and per-feature docs | [`_docs/README.md`](_docs/README.md) |
| Architecture, layers, main flows | [`_docs/architecture-overview.md`](_docs/architecture-overview.md) |
| API contract and server changes | [`_docs/backend.md`](_docs/backend.md) |
| Workflow for contributors and AI agents | [`_docs/ai-workflow/README.md`](_docs/ai-workflow/README.md), [`CLAUDE.md`](CLAUDE.md) |

## Contributing

Branch from an up-to-date `main` (`feature/<name>`, `fix/<issue#>-<name>`, `docs/<name>`),
use Conventional Commits, run `node scripts/verify.mjs` before opening a PR, and open the
PR against `main`.

Secrets (tokens) live only in `EncryptedSharedPreferences`; never log or commit them.
