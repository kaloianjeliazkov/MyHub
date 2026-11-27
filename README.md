# MyHub

A personal Android app that will do multiple things. Feature #1 is an **Enable Banking** integration
with a **home-screen widget** showing your balance.

Kotlin · Jetpack Compose · Glance (widget) · WorkManager · OkHttp · DataStore. minSdk 26 (Android 8).

## 1. Set up Enable Banking (one-time, ~10 min)

1. Create an account at <https://enablebanking.com> and open the Control Panel.
2. **Register a new application** → environment **Production**.
   - Let it generate the key in the browser. You'll download a `.pem` private key file. Keep it safe.
   - Under **Redirect URLs**, add: `myhub://enablebanking/callback`
     - If the panel won't accept a custom scheme, add `https://localhost/callback` instead. Then put the
       same value in the app's "Redirect URL" field. After the bank login you'll land on an error page:
       copy that page's address and paste it into the app ("Didn't come back automatically?").
3. **Activate by linking accounts**: link your own bank account(s). This puts the app in *restricted mode*,
   which is free for personal, non-commercial use, and only your linked accounts can be accessed.
4. Copy the **application ID** (a UUID). It's used as the JWT `kid`.

## Updates via GitHub (no PC needed)

Every push to `main` builds the app on GitHub Actions and publishes it as a release (`v0.4.<n>`, APK attached).
On the phone, **Obtainium** watches this repo and offers each new release as an update.

One-time setup:
- Repo secret **`MYHUB_KEYSTORE_B64`**: the PC's Android debug keystore (`%USERPROFILE%\.android\debug.keystore`), base64-encoded.
  GitHub builds are signed with it, so they install over the app you already have (bank connections are kept).
- The Enable Banking `.pem` is **not** in the repo (`*.pem` is git-ignored). Builds from here rely on the key the
  app already stored on your phone; a fresh install asks you to import it in Bank balance → Enable Banking setup.

## 2. Build & install (locally)

1. Open the `MyHub` folder in **Android Studio** (any recent version). Let Gradle sync.
   Accept any "upgrade AGP/dependencies" prompts if you like. The pinned versions are known-good together.
2. Plug in your phone (USB debugging on) → **Run ▶**.
   Or: *Build → Build APK(s)* and sideload `app/build/outputs/apk/debug/app-debug.apk`.

## 3. Connect in the app

1. Copy the `.pem` to your phone (e.g. Downloads).
2. MyHub → **Bank balance** → paste the Application ID, check the country (default `BG`) → **Save**.
3. **Import private key (.pem)** → pick the file. It's encrypted with an Android Keystore key and stored
   in app-private storage.
4. **Load banks** → tap your bank → log in → you're sent back and balances load.
5. Long-press the home screen → **Widgets** → **MyHub** → **Bank balance**.
   Choose in the app whether the widget shows the total or one account, and whether to hide amounts.

## How it behaves

- **Refresh**: automatic every 6 h, plus the ↻ button on the widget or in the app. Under PSD2, banks
  only have to allow about 4 background refreshes per day per account, so more frequent polling tends to get HTTP 429.
- **Balance shown**: the most "spendable" balance the bank reports
  (`ITAV` → `CLAV` → `XPCD` → `ITBD` → `CLBD` → …).
- **Consent expiry**: banks give 90–180 days. When it runs out, the widget shows ⚠ and the app tells you
  to reconnect.

## Project layout

```
app/src/main/java/dev/myhub/
├── MyHubApp.kt            app entry + tiny service locator (AppGraph)
├── MainActivity.kt        home screen listing features + navigation + deep-link handling
├── core/Feature.kt        feature registry: add new "things" here
├── banking/
│   ├── EnableBankingApi.kt   REST client (aspsps, auth, sessions, balances)
│   ├── KeyVault.kt           encrypted .pem storage + RS256 JWT signing
│   ├── BankingRepository.kt  state, auth flow, refresh logic (DataStore)
│   ├── BalanceRefreshWorker.kt
│   ├── Models.kt / Formatting.kt
│   └── ui/                   Compose screen + ViewModel
└── widget/BalanceWidget.kt  Glance widget, refresh action, receiver
```

### Adding the next feature
1. Create `dev/myhub/<feature>/…`.
2. Add a `Feature(...)` entry in `core/Feature.kt`.
3. Add `composable("<route>") { … }` in `MainActivity`'s `NavHost`.
4. Shared services go in `AppGraph`.

When it grows, split each feature into its own Gradle module (`:feature:banking`, …). The package
boundaries already match.

## Security notes
- The Enable Banking private key lives only on your phone, encrypted at rest. Anyone with that key and your
  app ID could call the API as your app. In restricted mode that only reaches your own linked accounts, but
  still don't share the APK's data or the `.pem`.
- `allowBackup="false"`, so the key and balances aren't copied into cloud backups.
- Read-only: the app only requests account information (no payments).
