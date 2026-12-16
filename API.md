# Answers Client API Contract (`answers.pestit.eu`)

Base URL (configurable in app, default): `https://answers.pestit.eu`

This document defines the HTTP/JSON contract consumed by the **cClient4Phone** Kotlin Android client (OnePlus 12 / OxygenOS / ColorOS 16–17).

---

## 1. Conventions & Routing

- **Transport:** HTTPS (`TLS 1.2+`), UTF-8 JSON (`Content-Type: application/json; charset=utf-8`).
- **Group path segment:** `v{groupNumber}` (e.g., group `1` -> `v1`, group `2` -> `v2`).
- **User path segment:** `u{userNumber}` (e.g., user `1` -> `u1`, user `2` -> `u2`).
- **Endpoint selection:**
  - **Single-user test** (`multi_user: false` in `/info`, or user selector disabled):
    `GET /{group}` -> e.g. `GET https://answers.pestit.eu/v1`
  - **Multi-user test** (`multi_user: true` in `/info`, or a specific user `u{N}` is configured):
    `GET /{group}/{user}` -> e.g. `GET https://answers.pestit.eu/v1/u1`
- **Timestamps:** ISO-8601 UTC strings (e.g. `2026-12-16T09:30:00Z`).
- **Caching / Conditional Polling:**
  - Server SHOULD return `ETag` and `Cache-Control: no-store`.
  - Client sends `If-None-Match: <etag>` on poll requests; server SHOULD return `304 Not Modified` with an empty body when nothing changed.

---

## 2. Endpoints

### 2.1 `GET /info`

Returns metadata about the active test, available groups (`v1`, `v2`, ...), available user slots (`u1`, `u2`, ...), and recommended polling cadence.

#### Request
```http
GET /info HTTP/1.1
Host: answers.pestit.eu
Accept: application/json
```

#### Response `200 OK`
```json
{
  "test_id": "exam-2026-12-16",
  "title": "Midterm Test",
  "active": true,
  "multi_user": true,
  "groups": [
    { "id": "v1", "number": 1, "label": "Group 1 (Variant A)" },
    { "id": "v2", "number": 2, "label": "Group 2 (Variant B)" }
  ],
  "users": [
    { "id": "u1", "number": 1, "label": "User 1" },
    { "id": "u2", "number": 2, "label": "User 2" }
  ],
  "poll_interval_ms": 2000,
  "updated_at": "2026-12-16T09:25:00Z",
  "server_version": "1.0.0"
}
```

#### Field Reference
| Field | Type | Required | Description |
|---|---|---|---|
| `test_id` | `string` | Yes | Identifier for the current test session. |
| `title` | `string` | Yes | Human-readable test name. |
| `active` | `boolean` | Yes | `true` while answers are being published/updated. |
| `multi_user` | `boolean` | Yes | When `true`, client uses `/{group}/{user}` (e.g. `/v1/u1`). When `false`, `/{group}` may be used. |
| `groups` | `GroupInfo[]` | Yes | Available test groups (`v1`, `v2`, ...). |
| `users` | `UserInfo[]` | No | Available user slots (`u1`, `u2`, ...). May be empty when `multi_user` is `false`. |
| `poll_interval_ms` | `integer` | No | Recommended client poll interval in ms (default `2000`, clamped to `>= 500`). |
| `updated_at` | `string` | Yes | ISO-8601 UTC timestamp of last metadata update. |
| `server_version` | `string` | No | Backend API version string. |

---

### 2.2 `GET /{group}` and `GET /{group}/{user}`

Returns the answers feed for the configured test group (and configured user in multi-user mode).

Examples:
- `GET /v1` (group 1, single-user)
- `GET /v2` (group 2, single-user)
- `GET /v1/u1` (group 1, user 1)
- `GET /v2/u3` (group 2, user 3)

#### Optional Query Parameters
| Parameter | Type | Description |
|---|---|---|
| `after_seq` | `integer` | Only return answers with `seq > after_seq`. Omit for full snapshot. |

#### Request
```http
GET /v1/u1 HTTP/1.1
Host: answers.pestit.eu
Accept: application/json
If-None-Match: "seq-14"
```

#### Response `200 OK`
```json
{
  "test_id": "exam-2026-12-16",
  "group": "v1",
  "user": "u1",
  "seq": 14,
  "updated_at": "2026-12-16T09:31:12Z",
  "answers": [
    {
      "id": "q1",
      "seq": 11,
      "question_number": 1,
      "question_label": "1",
      "question_text": "What is the time complexity of binary search?",
      "answer_text": "O(log n)",
      "tts_text": "Question 1. O of log n.",
      "group": "v1",
      "user": "u1",
      "confidence": 0.98,
      "status": "final",
      "created_at": "2026-12-16T09:28:00Z",
      "updated_at": "2026-12-16T09:28:05Z"
    },
    {
      "id": "q2",
      "seq": 14,
      "question_number": 2,
      "question_label": "2",
      "question_text": null,
      "answer_text": "B — CAP theorem guarantees at most two of Consistency, Availability, and Partition tolerance.",
      "tts_text": null,
      "group": "v1",
      "user": "u1",
      "confidence": 0.94,
      "status": "final",
      "created_at": "2026-12-16T09:31:10Z",
      "updated_at": "2026-12-16T09:31:12Z"
    }
  ]
}
```

#### Field Reference (`AnswersResponse`)
| Field | Type | Required | Description |
|---|---|---|---|
| `test_id` | `string` | Yes | Current test identifier. |
| `group` | `string` | Yes | Group segment for this response (e.g. `"v1"`). |
| `user` | `string \| null` | No | User segment for this response (e.g. `"u1"`), or `null` if single-user. |
| `seq` | `integer` | Yes | Monotonically increasing feed revision number. |
| `updated_at` | `string` | Yes | ISO-8601 UTC timestamp of latest feed change. |
| `answers` | `AnswerItem[]` | Yes | List of answers (ordered by `question_number` / `seq`). |

#### Field Reference (`AnswerItem`)
| Field | Type | Required | Description |
|---|---|---|---|
| `id` | `string` | Yes | Stable unique identifier for the answer item. |
| `seq` | `integer` | Yes | Monotonic sequence number assigned when this item was created or updated. |
| `question_number` | `integer` | Yes | 1-based question index for display ordering. |
| `question_label` | `string` | No | Display label (e.g. `"1a"`, `"Q2"`). Defaults to `question_number.toString()`. |
| `question_text` | `string \| null` | No | Optional question summary/prompt. |
| `answer_text` | `string` | Yes | Primary answer text displayed in the UI. |
| `tts_text` | `string \| null` | No | Optional TTS-optimized text. When `null`/blank, client speaks `"Question {label}. {answer_text}"`. |
| `group` | `string` | No | Group ID (`"v1"`, `"v2"`). If present, client verifies it matches the configured group. |
| `user` | `string \| null` | No | User ID (`"u1"`, `"u2"`). If present, client filters to show **only** the configured user. |
| `confidence` | `number \| null` | No | Optional confidence in `[0.0, 1.0]`. |
| `status` | `string` | No | `"pending"`, `"draft"`, or `"final"` (default `"final"`). |
| `created_at` | `string` | No | ISO-8601 UTC creation timestamp. |
| `updated_at` | `string` | No | ISO-8601 UTC last-modified timestamp. |

---

## 3. Error Format

For `4xx` / `5xx` responses:

```json
{
  "error": {
    "code": "USER_NOT_FOUND",
    "message": "User u4 is not registered for group v1."
  }
}
```

| HTTP Status | Meaning | Client Behavior |
|---|---|---|
| `304 Not Modified` | No changes since `If-None-Match` ETag | Keep current list, continue polling |
| `404 Not Found` | Group, user, or active test not published yet | Surface non-intrusive status banner, keep retrying on poll interval |
| `429 Too Many Requests` | Rate limited | Respect `Retry-After` or back off exponentially |
| `5xx` | Server error | Retry with bounded exponential backoff |

---

## 4. Client Isolation & TTS Rules

1. **Strict Ownership Filtering ("YOURS only"):**
   - The app requests only the configured endpoint (`/{group}/{user}` when multi-user or user is configured, or `/{group}` in single-user mode).
   - Additionally, on receipt, the client filters `answers` so:
     - If an item carries `group`, it must equal the configured group (case-insensitive, e.g. `v1`).
     - If an item carries `user` (non-null) and the client has a configured user (e.g. `u1`), it must equal the configured user.
   - Other users' answers are never stored in UI state or spoken via TTS.
2. **TTS & Playback Speed:**
   - When new `"final"` (or updated) answers arrive for the configured user, they are queued for speech synthesis if auto-speak is enabled (or played on tap).
   - Speech is synthesized at `1.0x` to WAV via Android `TextToSpeech.synthesizeToFile` and time-stretched with pitch preservation (Sonic WSOLA) to the configured speed (default **`0.60x`**, configurable `0.40x`–`1.50x`), then played through `AudioTrack` routed preferentially to connected headphones.
