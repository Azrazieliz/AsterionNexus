# Nexus preference reference exchange (v1)

Nexus is authoritative. Control uses the installed, existing signer/UID-verified
`${applicationId}.control-library` provider; existing Library read/write grants,
asset paths and scopes are unchanged. Only the authenticated Control package may
invoke these preference calls. No raw media, transcript, file descriptor or
execution endpoint is exposed. Control owns Elysium presentation and confirms
that a correction is the owner's own judgement, not a quotation, hypothetical,
automated recommendation or agent-produced inference.

Every call uses `ContentResolver.call(uri, method, null, extras)`, with only
`request_json` in extras and `schema: "asterion.control.preference/1"` in the
JSON request. Methods have prefix `asterion.control.preference.v1.`.

- `snapshot`, `evidence`, `calibration`: required `domain`, optional scoped
  `context` string map, `offset` (0), `limit` (20, max 50). Retains the model's
  own result schema/keys and authoritative `revision`; follow nullable
  `nextOffset`. A filtered page can be empty before the end. Use a smaller page
  after `PAGE_TOO_LARGE`; do not fetch all domains/history by default. For
  `evidence` prefer `evidenceIds` (1–50 exact references from a conclusion or
  calibration candidate) instead of `offset`/`limit` when consulting particular
  observations. Domain and context still constrain every reference.
- `statement`: `domain`, optional `context`, `eventId` (canonical UUID allocated
  once by the owner-event origin), `ownerConfirmed: true`,
  `facet: {role,key,value}`, `score` (integer, 0–100), original `observedAt`
  epoch milliseconds, `expectedRevision` (revision known when the owner
  correction was issued). Keep an offline correction queued in Control until
  the reply acknowledges that same `eventId`. No automatic observations are
  admitted here. Successful reply has `revision` and `eventId`. Stable replay
  returns without counting another observation; conflict requires resolving the
  actual overlapping scope, not retrying with a guessed newer revision.
- `retract`: `eventId`, `ownerConfirmed: true`, `expectedRevision`. Refers to a
  prior Control-origin explicit correction, never an arbitrary Nexus-local
  rating. Successful reply contains `revision` and `eventId`.
- `calibration_receipt`: `candidateId`, `domain`, optional `context`, `revision`
  from a returned calibration page, disposition `presented`, `dismissed` or
  `skipped`. Recheck that the question remains current before presenting it;
  then acknowledge the actual outcome. Receipt records presentation only,
  survives reconnect and is not opinion evidence. An unrelated later revision
  does not erase a completed presentation. The actual owner answer is submitted
  independently as a `statement`. A successful receipt returns `candidateId`
  and the current `revision`.

Successful calls return `ok: true` and `result_json`; failures have `ok: false`
and `reason` (`INVALID_REQUEST`, `OUT_OF_SCOPE`, `REVISION_CONFLICT`,
`PAGE_TOO_LARGE`, `UNREADABLE`; unverified caller rejected before access).
Control must keep operation and question IDs across reconnects; Nexus performs
ordinary activity independently. This is the Nexus endpoint contract, not evidence
that the separate Control implementation has integrated or exercised it.
