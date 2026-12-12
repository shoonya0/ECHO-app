# Increment log

Newest first. Started 2026-11-21: increments closed before that date are recorded only in
`_docs/current-state.md` and in the PR list.

## 2026-12-08 - recheck #29: duplicate REST calls gone (device + server log)

- **Problem:** #29 (from the 2026-11-20 server log) had each contact endpoint 3x after login,
  `GET /profile/` 2x, and chat open 2x `POST /chats/direct` + 3x `GET messages`. PRs #37 and
  #48 fixed the causes; the counts were never re-read from a live log.
- **Recheck:** debug build on `Pixel_5-userA` against the local Go backend (Mongo + Redis in
  Docker). Raw requests: [29-2026-12-08-server-requests.txt](../evidence/29-2026-12-08-server-requests.txt);
  screens: [login](../evidence/29-2026-12-08-login-contacts.png),
  [chat list](../evidence/29-2026-12-08-chat-list.png).
  After login: five contact endpoints once each. Settings: `GET /profile/` once; a Contacts
  tab switch made no requests. Pull-to-refresh: five once each. Chats tab: one
  `POST /chats/direct/<contact>` + one `GET messages` per contact. Opening a chat: one
  `GET messages`. "Send Message" from a profile (`new:`): one `POST` + one `GET`.
- **Result:** every count in #29 is 1; issue closed 2026-12-08. By design, not duplicates:
  the chat list costs one `POST` + one `GET` per contact on each Chats-tab resume (known
  issue 3, open decision 1).
- **Tests:** `ContactsViewModelTest` 25, `SettingsViewModelTest` 9,
  `ChatDetailViewModelTest` 43, `ChatListViewModelTest` 11 - 88 tests, 0 failures.

## 2026-12-06 - one collector for chat-list events (#49)

- **Problem:** `ChatListScreen` and `HomeScreen` both collected `ChatListViewModel.events`.
  A `NavigateToChat` (emitted after `createDirectChat`) was therefore handled twice: the
  screen called `onChatClicked` and `HomeScreen` called `rootNavController.navigate`, so one
  event opened the chat twice. Dormant in practice because no chat-list tap produced a
  `new:` id yet.
- **Change:** removed the screen's collector; `HomeScreen` owns navigation and the snackbar
  host, so it is the single collector. Taps on a chat item still go through `onChatClicked`.
- **Tests:** a new Compose test, `ChatListEventOwnershipTest`, renders the screen next to a
  second collector standing in for `HomeScreen` and asserts the host handles the event and
  the screen does not. Verified to fail before the change (`expected:<0> but was:<1>`).
  278 unit tests, 0 failures.
- **Evidence:** `node scripts/verify.mjs --full` passed (8 steps: docs-check, architecture,
  ktlint on changed files, compile + unit tests, Android lint, UI-test compile, debug APK,
  and 19 device UI tests on the Pixel_5 AVD, 0 failed). The new test failed first on the
  unfixed code and passed after the fix.
- **Commit:** `f78623a` (PR #62)

## 2026-12-04 - send leave_chat when the chat screen closes (#51)

- **Problem:** `ChatDetailViewModel.onCleared()` launched `leaveChatUseCase` in
  `viewModelScope`, which the lifecycle has already cancelled by the time `onCleared` runs,
  so the command never reached the socket and the server kept the user joined until the
  socket closed.
- **Change:** `LeaveChatUseCase.invoke` is no longer `suspend` (it only calls the
  non-suspending `sendRaw`), so `onCleared` calls it directly and the send survives the
  teardown; a blank or unresolved `new:<userId>` id is skipped instead of sending a made-up
  one (the guard matters now that the command actually goes out).
- **Tests:** two `ChatDetailViewModelTest` cases close the ViewModel through a real
  `ViewModelStore.clear()`: one asserts the `LeaveChat` command is sent, one that a
  `new:` chat whose creation failed sends nothing. The first was verified to fail before
  the change. 278 unit tests, 0 failures (was 276).
- **Evidence:** `node scripts/verify.mjs` passed (4 steps: docs-check, architecture, ktlint
  on changed files, compile + unit tests). Not run on a device: confirming `leave_chat` in
  the server log needs the local backend.
- **Commit:** `ed0a867` (PR #61)

## 2026-12-02 - clear a stale typing indicator after 5 s (#50)

- **Problem:** the chat detail cleared another user's "Typing…" only on a `typing` event with
  `isTyping=false`. If that event was lost (the other app was killed, the socket dropped), the
  indicator stayed up until the chat was reopened. The server doc says to show typing only
  from `typing` events and clear it after a few seconds without a new one.
- **Change:** `ChatDetailViewModel` starts a per-user timer when a `typing true` arrives and
  removes that user after `TYPING_TIMEOUT_MS` (5 s) without a refreshed event. The sender
  refreshes every 3 s (#39), so a live typer stays shown; each `true` restarts that user's
  timer only, and `typing false` still clears at once and cancels the timer.
- **Tests:** four `ChatDetailViewModelTest` cases pin the timeout, the refresh keeping the
  indicator past the first event's deadline, the immediate clear on `false`, and independent
  timers for two users. The existing `ws TypingUpdate updates typingUserIds` now uses
  `runCurrent()` instead of `advanceUntilIdle()`, since advancing virtual time past the
  timeout would legitimately clear the state. Verified the three timeout tests fail before the
  change. 276 unit tests, 0 failures (40 classes; was 272).
- **Evidence:** `node scripts/verify.mjs` passed (4 steps: docs-check, architecture, ktlint on
  changed files, compile + unit tests). Not run on a device: the lost-`false` case needs a
  peer app to be killed mid-typing, which the unit test covers directly.
- **Commit:** `4e7ab3c`

## 2026-11-29 - WebSocket: slow backoff on 429/1008, ready on the welcome frame (#46, #47)

- **Problem:** the server refuses a handshake with `429` when the account already holds its
  five connections, and closes a competing socket with `1008`; the app retried both on the
  normal 1 s exponential ramp, racing the old socket the server may still be counting.
  Separately, `onOpen` reported `CONNECTED` before the server's welcome frame, and
  `ReconnectManager.reset()` took no lock while every neighbouring method did (#47).
- **Change:** `EchoWebSocketClient`'s upgrade event is now `Opened` (not "connected"), and a
  handshake `429` is reported as `ConnectionLimited` instead of a generic `Error`.
  `WebSocketRepositoryImpl` sets `CONNECTED` and resets the retry counter on the welcome
  frame (`isWelcomeFrame`, recognised since #38) instead of on the upgrade. Close `1008` and
  handshake `429` reconnect after a fixed 30 s
  (`ReconnectManager.CONNECTION_LIMIT_DELAY_MS`) instead of the 1 s ramp, still counted
  against the five-attempt budget; other failures are unchanged. `reset()` is now
  `@Synchronized` (#47). Because a frame can sit in a buffer while its socket is replaced,
  client frames now carry the id of the socket that produced them; the client's `connect()`
  returns the id it owns (a pending socket included), the repository pins that id while
  calling it, and a welcome counts only for the current socket under the lock that
  `connect()`/`disconnect()` use. An `Opened` event may only move the id forward (ids are
  monotonic), so a queued old one cannot re-arm its socket. `connect()` is ignored while a
  live session has a reconnect scheduled, so opening a chat screen no longer races a
  429/1008 backoff or burns a retry for it; a connect that starts a new session first drops
  the old session's retry. `connect()`, `disconnect()` and a server-ended session share a
  mutex, so a login waits for a logout instead of interleaving with it, and a retry is
  scheduled under that lock so a stale event can't schedule one across a logout.
- **Tests:** `EchoWebSocketClientTest` pins the `429` → `ConnectionLimited` mapping;
  `WebSocketRepositoryImplTest` pins "CONNECTING until the welcome frame", the longer delay
  for close `1008` and handshake `429` (no new socket at 5 s, one at 60 s), that a welcome
  resets the retry budget, that a welcome buffered before logout or from a replaced socket
  (even with its `Opened` still queued) stays unready, that a second `connect()` while the
  socket is still connecting keeps it ready, and that `connect()` during a scheduled retry
  opens no socket; `EchoWebSocketClientTest` pins the id `connect()` returns. Verified to
  fail with the 30 s delay set to 0, with the socket-id check removed, with the monotonic
  `Opened` gate removed, and with the pending-retry guard removed. 272 unit tests,
  0 failures (40 classes; was 261).
- **Evidence:** `node scripts/verify.mjs` passed (4 steps: docs-check, architecture, ktlint
  on changed files, compile + unit tests). Not run on a device or against the local backend:
  the 429/1008 cases need six sockets or two devices on one account, and the welcome frame
  is already covered by the suite. Device retest still pending.
- **Commit:** `9cef6ac`, `361e993`, `2b69d4b`, `8b50f5f`, `2761786`, `0516806`

## 2026-11-25 - clear account data on every session end (#45)

- **Problem:** `SessionManager.expire()` cleared the bound `PerAccountCache`s only for
  `ACCOUNT_NOT_FOUND`; an expired or revoked token, a ban or a deactivation cleared the
  tokens only. A different account logging in in the same process could therefore see the
  previous account's chats from `ChatCache` until the process died.
- **Change:** `expire()` now always clears the tokens and every `PerAccountCache` (#45);
  manual logout was already clearing `ChatCache` in `AuthRepositoryImpl.logout()`.
  `PerAccountCache`'s doc comment now states the invariant instead of naming
  `ACCOUNT_NOT_FOUND`.
- **Tests:** `SessionManagerTest`'s "other reasons keep the account's local data" pinned
  the buggy behaviour, so it was replaced by "every session end clears the account's local
  data": it expires for all four reasons and asserts four clears (the old test asserted
  zero). Verified to fail before the fix (one clear) and pass after. 261 unit tests,
  0 failures (40 classes).
- **Evidence:** `node scripts/verify.mjs` passed (4 steps: docs-check, architecture,
  ktlint on changed files, compile + unit tests). Not run on a device: the leak needs two
  logins in one process (or a readable `ChatCache`), which unit tests cover directly.
- **Commit:** `78386be`

## 2026-11-24 - one ContactsViewModel for Home, profile and requests (#44)

- **Problem:** opening a user profile or the contact-requests screen created a second
  `ContactsViewModel`, whose `init` reloaded all five contact lists; returning Home then
  reloaded all five again through its resume refresh. One visit cost up to 10 extra
  requests, and because those screens kept their own state, Home only saw an accepted
  request through that refresh.
- **Change:** `MainNavigation` now hands Home's `ContactsViewModel` (scoped to the `home`
  back stack entry) to `UserProfileScreen` and `ContactRequestsScreen`, so opening them
  loads only what they show (the profile: one `GET users/{id}`) and their actions update
  Home directly. `ContactsViewModel.ScreenResumed` refreshes only the lists that can change
  server-side: contacts (a peer accepts/removes/blocks; presence moves) and the two request
  lists; favorites and blocked users are not re-fetched and are kept from this ViewModel's
  own actions. Because the profile
  request now outlives the screen, `loadUserProfile` cancels the previous request and
  ignores a cancelled reply, so a late answer cannot replace the profile opened next; it
  also clears the previous user first, so a failed load cannot leave someone else's profile
  on screen.
- **Tests:** `ContactsViewModelTest` pins the new resume behaviour (renamed from "reloads
  contacts once"), plus a favorite-flag-kept-on-resume test, a failed-refresh test, a
  profile-load-does-not-reload-lists test, a stale-profile-cleared test and a late-reply
  race test (verified to fail with the cancellation guard removed);
  `FakeContactsRepository` now counts profile calls and can hold a profile reply open.
  `node scripts/verify.mjs`: 261 unit tests, 0 failures (was 256).
- **Evidence:** `node scripts/verify.mjs --full` passed (8 steps: docs-check, architecture,
  ktlint on changed files, compile + unit tests, Android lint, UI-test compile, debug APK;
  device UI tests skipped — no emulator attached). Not run on the emulator: no device and no
  local backend were up this session, so the request counts are proven by unit tests and
  code, not by a server log.
- **Commit:** `7053e16`

## 2026-11-21 - local two-user emulator kit

- **Problem:** chat, presence and contacts can only be verified with two accounts online,
  and driving a second emulator by hand kept failing: the second instance is invisible when
  started with `-no-window`, a bare `adb` command silently targets the first device, and two
  `-read-only` boots of the same AVD started together hang one of them before it opens its
  adb port.
- **Change:** `local-testing/emulators.ps1` starts 2-4 instances on fixed ports
  (`emulator-5554`, `emulator-5556`, ...), clones one AVD per user by default, reuses
  instances that are already online, waits for `sys.boot_completed` with a timeout, and
  installs and launches the debug APK on each. `local-testing/README.md` is the fresh-user
  guide: prerequisites, first run, the two-device traps, lighter-image tuning and a
  troubleshooting table. One row added to `_docs/ai-workflow/harness.md`. No app, Gradle or
  CI changes.
- **Tests:** none added (no app code touched); the script was exercised as recorded below.
- **Evidence:** cold start with `-Install -Launch` (userA `emulator-5554`, userB
  `emulator-5556`, both `topResumedActivity=com.Shoonya.Echo/...MainActivity`; both instances
  signed in against the local backend showed the same contacts
  (`_docs/evidence/multi-emu-5554-contacts.png`, `multi-emu-5556-contacts.png`)); a rerun
  reuses both instances instead of duplicating them; `-Mode ReadOnly` brings both online
  with `-read-only`; `-Stop` empties `adb devices` and force-kills a hung instance; an
  unknown `-TemplateAvd` exits 1 listing the available AVDs; a `cmd /c` screenshot is a
  valid PNG; `node scripts/verify.mjs` passed (4 steps).
- **Commit:** `368c6d7` (PR #52, merged in `f125211`)
