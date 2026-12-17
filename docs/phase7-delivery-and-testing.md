# Phase 7 — End-to-End Testing, Privacy, and Delivery

## 1. Security & Privacy Verification
- **HTTPS-only transport:** `GoogleDriveClient` and `GoogleSheetsClient` communicate exclusively over `https://www.googleapis.com/...`.
- **No secrets in source:** OAuth client secrets are never embedded in the APK. Tokens are supplied at runtime via `AccessTokenProvider` and never logged.
- **Minimum scopes:**
  - Drive: `https://www.googleapis.com/auth/drive.file` (app-created / user-selected files only)
  - Sheets: `https://www.googleapis.com/auth/spreadsheets`
- **No sensitive logs / analytics:** No third-party analytics SDKs; `NotificationTextSanitizer` redacts phone-like patterns from status messages.
- **Account disconnect & local-data clearing:** Available in Settings (`Disconnect & Clear Local Data`), releasing persisted SAF URI permissions and resetting local preferences without touching remote Drive/Sheets data.

---

## 2. Google Cloud OAuth Setup (Personal Sideload Build)
1. Create a Google Cloud project and enable **Google Drive API** and **Google Sheets API**.
2. Configure the OAuth consent screen (External / Testing, add your personal Google account as a Test User).
3. Create an **Android OAuth 2.0 Client ID**:
   - Package name: `com.d.notes`
   - Signing-certificate SHA-1: obtain from `./gradlew signingReport` (debug keystore for personal sideload, or your release keystore).
4. Keep any downloaded `credentials.json`, keystores (`*.jks`, `*.keystore`), and `local.properties` out of version control.

---

## 3. Physical Device Test Matrix
Do not claim universal compatibility without testing on representative OEM devices:

| OEM / Skin | Model | Android Version | Dialer / Recorder | SAF Folder Accessible? | `READ_CALL_LOG` Behavior | Background Sync / Battery Saver Notes |
|---|---|---|---|---|---|---|
| Samsung One UI | | | | | | |
| Xiaomi / Redmi / POCO | | | | | | |
| Vivo / iQOO | | | | | | |
| OPPO / Realme | | | | | | |
| OnePlus | | | | | | |
| Motorola | | | | | | |
| Google Pixel | | | | | | |

---

## 4. Known Limitations
- **No universal cellular call recording:** Third-party Android apps cannot reliably record both sides of carrier calls. The app only backs up existing audio files from a user-selected SAF folder.
- **OEM protected folders:** Some OEM dialers store recordings in protected directories that Android's `ACTION_OPEN_DOCUMENT_TREE` picker may block.
- **Best-effort background jobs:** WorkManager respects Android Doze and OEM battery savers; periodic intervals have a 15-minute minimum and are not exact timers.

---

## 5. Release Checklist
- [ ] OAuth sign-in, token expiry, and revocation handling verified on device
- [ ] Drive resumable upload and remote size/SHA-256 verification tested
- [ ] Safe deletion opt-in (`OFF` by default) and verification gate verified
- [ ] Permission-gated, deduplicated call-log collection verified
- [ ] Monthly `YYYY-MM` tabs and `YYYY Summary` recomputation verified
- [ ] Background WorkManager retry, constraints, and Dashboard status UI verified
- [ ] Physical device matrix completed for target OEMs
- [ ] Privacy disclosure, number masking/omission, and local-data reset verified
