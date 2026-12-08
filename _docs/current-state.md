# ECHO Android: current state (snapshot 2026-11-21)

Snapshot taken at `f125211` ("Merge pull request #52") on `main`, after the 2026-11-20/21
review round merged (13 PRs; #41 and #42 were rebase-merged, so they have no merge commit).
One page. Claims are **VERIFIED** (run or read in the code) or **ASSUMED**.

## Active work

<!-- Read by the SessionStart hook (session-context.mjs): keep this section first, short,
and with a link to exactly one feature state.md. Updated by /close-increment and
/feature-docs update. -->

- **Feature:** none · merged 2026-11-20: #13 (PR #16), #2 (#17), #11 (#18), #4 (#19), #3 item 1 banned/inactive (#20), #1 one socket + no reconnect on 4401/4403 (#23). `verify.mjs` on `main`: 256 unit tests, 0 failures. **Checked on the emulator 2026-11-20** against the local backend (two accounts, server logs read by the backend session): #17 header name, #16 no stuck banner, #23 one socket + no reconnect after 4403/4401/logout, #14 one `mark_read` per message → `readSeqs`, #20 REST 403 → "Your account is not active" on Login, #19 `Authorization: ██` in logs (`_docs/evidence/device-2026-11-20-*.png`). #18 not reproduced (needs a slow history load)
- **Merged 2026-11-20/21, no PRs open (checked 2026-11-23):** WebSocket #25 #26 #30 (PRs #32 #34 #38); session end #27, 4403 reason #41, #22 (#40 #41 #42); login #21 (#35); chat #28, #29, #31 (#33 #48 #36 #39); contacts/profile #29, paged contacts (#37 #43); tooling #52 (`local-testing/`, see [README](../local-testing/README.md)). All passed `verify.mjs`. Only #21 has device evidence of an app fix: on 2026-11-20 (after its merge) a banned account, a deactivated account and a normal login showed the new messages and reached Contacts (`_docs/evidence/21-login-{banned,inactive,active-success}.png`). The rest are not run on a device yet.
- **Merged 2026-11-23:** [#54](https://github.com/shoonya0/ECHO-app/pull/54) commits the local-testing kit's two-emulator screenshots as device evidence (both instances signed in against the local backend, same contact list; linked from the increment log); [#55](https://github.com/shoonya0/ECHO-app/pull/55) ignores Android Studio's local `.idea/.name` and `.idea/codeStyles/`. Both passed `verify.mjs`.
- **Merged 2026-11-24 (merge commit `0b87db3`):** PR [#57](https://github.com/shoonya0/ECHO-app/pull/57), branch `fix/44-shared-contacts-viewmodel`: [#44](https://github.com/shoonya0/ECHO-app/issues/44) - the profile and requests screens now share Home's `ContactsViewModel`, so opening them reloads no contact lists and a resume refreshes only the three lists that can change server-side (contacts and the two request lists). 261 unit tests, 0 failures; `verify.mjs --full` passed. Not run on a device.
- **Merged 2026-11-26 (merge commit `0ff990d`):** PR [#58](https://github.com/shoonya0/ECHO-app/pull/58), branch `fix/45-clear-account-data-on-session-end`: [#45](https://github.com/shoonya0/ECHO-app/issues/45) - `SessionManager.expire()` now clears every `PerAccountCache` on every session end (not only `ACCOUNT_NOT_FOUND`), so the next login in the same process can't see the previous account's chats. 261 unit tests, 0 failures; `verify.mjs` passed; not run on a device.
- **Merged 2026-11-29 (merge commit `1ba053c`):** PR [#59](https://github.com/shoonya0/ECHO-app/pull/59), branch `fix/46-ws-backoff-welcome`: [#46](https://github.com/shoonya0/ECHO-app/issues/46) - a handshake `429` and close `1008` now reconnect after a fixed 30 s instead of the 1 s ramp, and `CONNECTED` now waits for the server's welcome frame instead of the upgrade (only from the socket the client owns) and `connect()` waits for a live session's scheduled retry instead of racing it; [#47](https://github.com/shoonya0/ECHO-app/issues/47) - `ReconnectManager.reset()` is synchronized like its neighbours. 272 unit tests, 0 failures; `verify.mjs` passed; not run on a device.
- **Merged 2026-12-03 (merge commit `ad1b34d`):** PR [#60](https://github.com/shoonya0/ECHO-app/pull/60), branch `fix/50-typing-indicator-timeout`: [#50](https://github.com/shoonya0/ECHO-app/issues/50) - the chat detail now clears another user's "Typing…" indicator after 5 s without a refreshed `typing` event (the sender refreshes every 3 s), so a lost `typing false` no longer leaves it up until the chat is reopened; each user has their own timer and `typing false` still clears at once. 276 unit tests, 0 failures; `verify.mjs` passed; not run on a device.
- **Merged 2026-12-06 (merge commit `2b40970`):** PR [#61](https://github.com/shoonya0/ECHO-app/pull/61), branch `fix/51-leave-chat-on-close`: [#51](https://github.com/shoonya0/ECHO-app/issues/51) - `onCleared()` now sends `leave_chat` directly (the use case is no longer `suspend`) instead of launching it in the already-cancelled `viewModelScope`, so closing a chat no longer leaves the user joined until the socket closes; a blank or unresolved `new:<userId>` id is skipped. 278 unit tests, 0 failures; `verify.mjs` passed; not run on a device.
- **Merged 2026-12-06 (merge commit `58448df`):** PR [#62](https://github.com/shoonya0/ECHO-app/pull/62), branch `fix/49-chat-list-event-collector`: [#49](https://github.com/shoonya0/ECHO-app/issues/49) - `ChatListScreen` no longer collects `ChatListViewModel.events`; `HomeScreen` is the single collector, so a `NavigateToChat` no longer opens the chat twice. A new `ChatListEventOwnershipTest` pins it (failed before the fix). 278 unit tests, 0 failures; `verify.mjs --full` passed (8 steps, 19 device UI tests, 0 failed).
- **#29 rechecked on a device 2026-12-08 (local backend, Pixel_5-userA):** [#29](https://github.com/shoonya0/ECHO-app/issues/29) is fixed - after login each of the five contact endpoints runs once (was 3x), `GET /profile/` once on Settings (was 2x), the Chats tab loads one `POST chats/direct/<contact>` + one `GET messages` per contact, opening a chat fetches history once, and "Send Message" from a profile creates the chat once and fetches once (was 2x/3x). Raw requests: [evidence/29-2026-12-08-server-requests.txt](evidence/29-2026-12-08-server-requests.txt); issue closed.
- **Next step:** no open issues. Candidates: a device retest of the merged fixes that still lack one, or open decision 1 (chat-list N+1) / decision 2 (groups).
- **Updated:** 2026-12-08, after the #29 device recheck

## What a user can do today

VERIFIED by reading the screens, ViewModels and API services. On the emulator (no backend
running) only the login screen and the switch to the signup form were checked
(`_docs/evidence/setup-smoke-login.png`, `setup-smoke-signup.png`). With the local backend
running, two emulator instances were signed in on 2026-11-21 and both showed the same
contacts (`_docs/evidence/multi-emu-5554-contacts.png`, `multi-emu-5556-contacts.png`).

- Sign up, log in, log out; the session ends (back to Login) on any `401` with a token.
- Contacts: list, incoming and sent requests (accept, decline), favourites, block and
  unblock, remove, suggestions, view a user's profile.
- Chats: a list of **direct** chats with each contact's last message; open a chat, load
  history (paged), send messages, typing indicator, read receipts, reactions, presence,
  all live over the WebSocket.
- Settings: view and edit profile, delete account, dark/light theme.
- **Not built:** groups and invite codes (plan phase 6), push notifications, offline
  storage (nothing is persisted except the token and the theme).

## How to build, run, test

- Needs: Android Studio's JBR as `JAVA_HOME` (Gradle picks its JDK 21 daemon toolchain),
  Android SDK (`local.properties` → `sdk.dir`), Node 20+ for the scripts.
- **Fast check, run before saying done: `node scripts/verify.mjs`** · full: `node scripts/verify.mjs --full`
- Single test class: `./gradlew :app:testDebugUnitTest --tests "com.shoonya.echo.chat.ChatDetailViewModelTest"`
- Build and install the debug app: `./gradlew :app:installDebug` (emulator `Pixel_5`).
  Debug builds call `http://10.0.2.2:8080`, so run the backend locally first
  ([backend.md](./backend.md)). `main` still carries the `https://echo.example.com`
  placeholder; the real release URL is unmerged on the local branch `fix/release-server-url`.
- Instrumented UI tests: `./gradlew :app:connectedDebugAndroidTest` (needs a running emulator).
  With two devices attached, pin one: `$env:ANDROID_SERIAL = 'emulator-5556'`, then
  `./gradlew --stop` (the daemon keeps the environment it started with).
- Two users on two emulators: `.\local-testing\emulators.ps1 -Install -Launch`
  ([local-testing/README.md](../local-testing/README.md)).

## Test baseline (last full run 2026-11-18 at `201396e`)

Run 2026-11-18 on Windows 11, JBR 25 + Gradle daemon JDK 21, Gradle 9.5.0, AGP 9.3.1.
The unit suite has grown since: at `f125211` `node scripts/verify.mjs` reported
**256 unit tests, 0 failures (40 classes)**. The table below is the last *full* run.

| Command | Duration | Result | Known failures (by name) |
|---|---|---|---|
| `./gradlew :app:testDebugUnitTest` | 254 s (cold daemon, first compile) | ✅ 113/113, 0 skipped, 28 classes | none |
| `./gradlew :app:lintDebug` | 91 s | ✅ 0 errors, 55 warnings (25 `UnusedResources`, 10 `NewerVersionAvailable`, 5 `GradleDependency`, 5 `UseKtx`, 3 `ModifierParameter`, 7 others) | none |
| `./gradlew :app:assembleDebug` | 83 s | ✅ `app-debug.apk` built | none |
| `./gradlew :app:connectedDebugAndroidTest` | 146 s | ✅ 10/10 (4 classes) on the Pixel_5 AVD, Android 17 / API 37 | none |

Compare new runs against this list **by test name**.

## Open decisions

| # | Decision needed | Options | Owner | Blocking? |
|---|---|---|---|---|
| 1 | How the chat list finds chats | keep "create direct chat per contact" · ask the server for a "my chats" endpoint | user + backend | No |
| 2 | Groups (plan phase 6) | build next · later | user | No |

## Known issues and risks

VERIFIED = read in the code on 2026-11-18. None is reproduced on a device yet. Each one is a
candidate GitHub issue; filed ones link to it.

1. **Two WebSocket connections at once** ([#1](https://github.com/shoonya0/ECHO-app/issues/1); VERIFIED in code, effect ASSUMED):
   `EchoWebSocketClient.connect()` (`features/chat/data/remote/EchoWebSocketClient.kt:38`)
   opens a new socket without closing an open one, and both `ChatListViewModel` and
   `ChatDetailViewModel` call it. Likely result: duplicate incoming events and a leaked socket.
2. **Chat header without a name when opened from the list** ([#2](https://github.com/shoonya0/ECHO-app/issues/2); VERIFIED in code):
   `getChatList` stores only the id (`ChatRepositoryImpl.kt:37`, `addChat`), so
   `getChat()` fails for those chats and `loadChatMetadata` only logs the error.
3. **Chat list is N+1 and writes** (VERIFIED): for each contact it calls
   `POST chats/direct/{id}` (creates the chat if missing) and one message fetch
   (`ChatRepositoryImpl.kt:32-34`). Slow with many contacts; group chats never appear.
4. **Server changes not handled yet** (close codes: [#1](https://github.com/shoonya0/ECHO-app/issues/1); the rest: [#3](https://github.com/shoonya0/ECHO-app/issues/3); VERIFIED by grep; list in the backend's
   [`08_SERVER_CHANGES`](https://github.com/shoonya0/ECHO/blob/main/Android/_docs/08_SERVER_CHANGES/README.md)):
   - WebSocket close codes `4401`/`4403`: **handled** - they end the session instead of
     reconnecting (PR #23; checked on the emulator 2026-11-20).
   - `403 ACCOUNT_BANNED` / `ACCOUNT_INACTIVE`: **handled** - Login shows "Your account is
     not active" (PRs #20, #35; checked on the emulator 2026-11-20). Only `401` ends the
     session. (`503 AUTH_UNAVAILABLE` correctly keeps the session.)
   - `RATE_LIMITED` errors: **handled** - `set_typing` is throttled (one `true`, then at most one per 3 s; one `false` at the end) and `mark_read` is batched, one request in flight, retried after 2 s on `RATE_LIMITED` or a timeout (PRs #36, #39; #3 item 2).
   - Contact lists come in pages: **handled** - every page is loaded (PR #43).
   - Message history: the server rejects `offset` with `400`, so history never loaded
     ([#7](https://github.com/shoonya0/ECHO-app/issues/7), fixed in PR #8).
   - Read state (backend #42): handled in PR #9 ("read by" from `readSeqs` and
     `delivery.readUpToSeq`); the backend can stop writing `readBy`.
   - The app never sent `mark_read` ([#10](https://github.com/shoonya0/ECHO-app/issues/10)):
     fixed in PR #14 (one request in flight until this user's `delivery` confirms it).
   - Messages that arrive while history loads disappear
     ([#11](https://github.com/shoonya0/ECHO-app/issues/11)).
   - Missed messages (backend #43): messages keep their `seq` (used for read state), but the
     app never catches up with `afterSeq` after a reconnect or a skipped number.
   - Live `message` events carry `data.sender` (backend #50); the app still uses only the
     frame's `username`.
   - Group invites (backend #5): the server will soon refuse history and send to pending
     members. The app has no groups yet, so it needs an invite screen
     (`GET groups/pending`, accept/decline) before the server switches that on.
5. **Auto-backup of the encrypted prefs** ([#4](https://github.com/shoonya0/ECHO-app/issues/4); ASSUMED, known Android behaviour):
   `android:allowBackup="true"` with the default `backup_rules.xml` backs up
   `echo_secure_prefs` but not its Keystore key; after a restore to a new device,
   opening the prefs can throw at start-up.
6. **JWT in debug logs** ([#4](https://github.com/shoonya0/ECHO-app/issues/4); VERIFIED): `HttpLoggingInterceptor.Level.BODY`
   (`NetworkModule.kt:47`) logs the `Authorization` header in debug builds.
7. Minor, seen on the emulator (VERIFIED by screenshot, cause ASSUMED): in the dark theme the
   status-bar icons are dark on the dark background (`setup-smoke-login.png`); the app's
   theme and the edge-to-edge system-bar style probably disagree (`MainActivity.kt`).
8. **Chat screen's connection status never updates** ([#13](https://github.com/shoonya0/ECHO-app/issues/13); VERIFIED in code):
   `ChatDetailViewModel.connectAndJoin()` calls `collectWsEvents()`, which never returns, before
   `collectConnectionStatus()`, so the state stays `CONNECTING` and the banner likely never clears.
9. Minor: `ChatCache` uses unsynchronised collections from IO coroutines
   (`ChatCache.kt:9-10`); `ChatRepositoryImpl.sendMessage` is dead code with a stale
   "Phase 5" message (`:97`); `HomePlaceholder.kt` is unused; the WebSocket and data layers
   have no unit tests.

## Next task

1. **Safety net for the WebSocket layer** (chosen at setup instead of characterization
   tests now): give `EchoWebSocketClient` an interface (or use OkHttp `MockWebServer`),
   then pin today's behaviour of `WebSocketRepositoryImpl` and `ReconnectManager` with
   tests, including issue 1. Then fix issues 1, 2 and 4 one branch each.
