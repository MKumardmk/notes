# Phase 1 — Requirements, Scope, and Architecture

## 1. Scope & Non-Goals

This application is a personal-use Android utility in Kotlin that backs up **existing** call/audio recordings and exports **permitted** call-log metadata to the user's own Google Drive and Google Sheets.

### Explicit Boundaries & Platform Assumptions
- **No universal cellular-recording assumption:** Standard Android apps cannot reliably record both sides of cellular calls across OEMs and Android versions. The app never attempts to record calls itself; it only processes audio files already created by the device's dialer or recorder.
- **No universal recording-folder assumption:** Recording paths vary by OEM and Android version. The app uses Android's Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE`) so the user explicitly selects and grants persistent access to their folder.
- **Destructive actions require verification + consent:** Local deletion of recordings is **OFF by default**, requires explicit user opt-in, and is only permitted after the file has been uploaded to Google Drive and verified remotely (file ID, size/checksum).
- **Transparent data access:** Every permission (`READ_CALL_LOG`, optional `POST_NOTIFICATIONS`, SAF folder access, and Google account OAuth scopes) is explained to the user before requesting.

---

## 2. Functional Requirements

### A. Recording Backup
1. User selects a local folder via SAF (`ACTION_OPEN_DOCUMENT_TREE`) with persisted URI permissions.
2. Recursively scan accessible audio files within the selected tree.
3. Upload queued files to the explicitly selected Google account and Drive folder.
4. Maintain a persistent, retryable upload queue (surviving app restarts and transient network failures).
5. Verify remote upload (Drive file ID + remote metadata/size check) before marking a recording as `VERIFIED`.
6. Optional local deletion: OFF by default; only eligible when `state == VERIFIED` and user has explicitly enabled auto-delete (or confirmed deletion).

### B. Call History Export
1. Explain why `READ_CALL_LOG` is needed and request it at runtime.
2. Read call-log entries (`INCOMING`, `OUTGOING`, `MISSED`, `REJECTED`, `BLOCKED`, plus `UNKNOWN` fallback) where exposed by Android.
3. Capture phone number, cached contact name, call type, timestamp, and duration.
4. Generate a deterministic `stableKey` per call entry to prevent duplicate exports across sync runs.

### C. Cloud Organization
1. User selects or creates a target Google Drive folder for audio backups.
2. User selects or creates one Google Spreadsheet for call-log exports.
3. Within that spreadsheet, maintain:
   - Monthly tabs named `YYYY-MM` (e.g., `2026-12`) for call entries.
   - Yearly summary tab named `YYYY Summary` (e.g., `2026 Summary`).

---

## 3. Key Architectural Decisions

| Decision | Chosen Default / Policy | Rationale |
|---|---|---|
| **Local deletion after backup** | **OFF** by default | Prevents accidental data loss; requires explicit opt-in and `VERIFIED` upload state. |
| **Number masking policy** | **Configurable (`NONE`, `LAST_4`, `MASK_MIDDLE`) — default `NONE`** (personal backup) with masking option for shared/privacy-sensitive sheets | Personal-use backup needs full numbers by default, while offering a built-in masking policy before export. |
| **Sync frequency** | **Manual + Periodic every 6 hours** (configurable: Manual, 1h, 6h, 12h, 24h) | Balances timely backup with battery life under WorkManager constraints. |
| **Network constraint** | **Wi-Fi only ON** by default for audio uploads; **Any connected network** allowed for lightweight call-log metadata (configurable) | Audio files can be large; avoids unexpected cellular data usage. |
| **Drive folder behavior** | **User-selected folder** (created or picked via Drive API/picker) | Avoids cluttering Drive root and respects user organization. |
| **Spreadsheet behavior** | **Single spreadsheet** with `YYYY-MM` tabs + `YYYY Summary` tab | Keeps all call history searchable in one place with clean monthly partitioning. |

---

## 4. Layered Architecture (`com.d.notes`)

```text
app/src/main/java/com/d/notes/
├── ui/            # Jetpack Compose screens: onboarding, permissions, folder/account selection, dashboard, settings
├── domain/        # Pure Kotlin models, repository interfaces, and use cases (scan, upload, call-log export, summary)
├── data/
│   ├── local/     # Room entities/DAOs, DataStore preferences, SAF DocumentFile repository, CallLog reader
│   └── cloud/     # Google Identity auth, Drive API client, Sheets API client
├── worker/        # WorkManager workers for periodic/on-demand recording backup and call-log sync
└── security/      # Phone number masking, consent/deletion guardrails, redaction helpers
```

---

## 5. Core Data Models

### `Recording`
- `id`: local primary key / `localUri` (SAF document URI string)
- `name`: display filename
- `mimeType`: audio MIME type
- `sizeBytes`: file size in bytes
- `modifiedAtEpochMs`: last modified timestamp
- `contentHash`: SHA-256 hash (computed before upload for deduplication & verification)
- `state`: `DISCOVERED`, `QUEUED`, `UPLOADING`, `UPLOADED_UNVERIFIED`, `VERIFIED`, `FAILED`, `DELETED_LOCALLY`
- `driveFileId`: remote Google Drive file ID (nullable)
- `lastError`: last failure reason (nullable)

### `CallEntry`
- `stableKey`: deterministic key (hash of normalized number + callType + timestampMs + durationSec) to prevent duplicate exports
- `number`: raw or masked phone number
- `contactName`: cached contact name from `CallLog.Calls.CACHED_NAME` (nullable)
- `callType`: `INCOMING`, `OUTGOING`, `MISSED`, `REJECTED`, `BLOCKED`, `UNKNOWN`
- `timestampEpochMs`: call start timestamp
- `durationSeconds`: call duration in seconds
- `exportState`: `PENDING`, `EXPORTED`, `FAILED`
