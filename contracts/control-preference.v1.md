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
  Calibration defaults to unsolicited offers. A dismissed or skipped session
  also suppresses its exact member questions in individual offers for the same
  authority and normalized scope. Presentation alone is not dismissal.
  To reopen questions voluntarily, the authenticated Control peer may send
  `voluntary: true`, `ownerConfirmed: true` and `expectedAuthority` on
  `calibration` only, following an actual owner request. The reply is a
  read-only candidate consultation with `voluntary: true` and no session
  offer; it does not erase receipts or create evidence.
- `statement`: `domain`, optional `context`, `eventId` (canonical UUID allocated
  once by the owner-event origin), `ownerConfirmed: true`,
  `facet: {role,key,value}`, `score` (integer, 0–100), original `observedAt`
  epoch milliseconds, `expectedRevision` (revision known when the owner
  correction was issued). Keep an offline correction queued in Control until
  the reply acknowledges that same `eventId`. No automatic observations are
  admitted here. Successful reply has `revision` and `eventId`. Stable replay
  returns without counting another observation; conflict requires resolving the
  actual overlapping scope, not retrying with a guessed newer revision.
- `proposition`: `domain`, optional scoped `context`, `eventId`,
  `facet: {role,key,value}`, `affirmed` (Boolean), `ownerConfirmed: true`,
  original `observedAt`, `expectedAuthority`, and `expectedRevision`.
  This is a confirmed nonnumerical owner stance or its explicit denial,
  not a taste score or an execution instruction. For recipient-, task- or
  project-specific preferences, preserve those dimensions in `context`;
  never reinterpret a temporary assistant brief as a permanent workflow
  preference. A narrower scope can override a broader one only where it
  applies. Contradictory incomparable scopes return uncertainty rather than
  an arbitrarily selected assertion. Reply includes `kind: "proposition"`,
  `eventId`, `revision`, `knowledgeAuthority`, and `affirmed`.
- `creative_ambition`: `eventId`, independently allocated `occasionId` (a
  canonical UUID for a genuinely distinct owner deliberation, not another
  record of the same exchange), `profile` E01–E07, exact owner-confirmed
  `direction`, `affirmed` Boolean, optional exact existing `project` UUID,
  `context: {recipient: "nexus", purpose: "creation", horizon: "ongoing"}`,
  `ownerConfirmed: true`, original `observedAt`, `expectedAuthority`, and
  `expectedRevision`. This records a qualitative ongoing creative interest,
  not an explicit job, rating, requested interval, acquisition, or a
  statement about a temporary assistant. Keep the same direction/project
  identity for the same interest; reuse an occasion ID for a correction of
  that occasion, never for a new independent confirmation. Exact replay
  returns the existing event; another record on the same occasion does not
  add support. `retract` withdraws a prior owner report. Generic statements,
  copied quotations, agent suggestions, taste scores and hypothetical goals
  do not satisfy this contract. The reply acknowledges `eventId`, `revision`,
  `knowledgeAuthority`, `kind: "creative-ambition-confirmation"`, exact
  `ambition` identity and `affirmed`; no producer operation occurs on Binder.
  The ordinary creative worker may establish an inferred `ongoing-interest`
  objective only on at least two active, distinct confirmed occasions in
  this exact scope. Applicable active denials prevent autonomous pursuit;
  explicit active/same-direction owner objectives take precedence. One
  independently originated interpretation progresses under ordinary exact
  producer and verified-retention/publication fences. After a successful
  generation this interest is dormant (`waiting-evidence`), with no inferred
  interval or production quota. A later genuinely distinct active owner
  confirmation observed after that completion may justify the next
  generation; completing work or changing unrelated preferences never does.
  Manual pause/cancellation, authority replacement and withdrawn support
  cannot silently reactivate the interest. This is separate from spontaneous
  creative initiative and from an explicit `objective_mutate` request.
- `consumption_purpose`: `domain`, optional scoped `context`, `eventId`,
  exact registered original `sha256`, `action` (`read`, `replay`, `return`,
  `choose`, or `finish`), `purpose` (`personal-appreciation`, `inspection`,
  `translation`, `reference`, `work-task`, or `other`), optional short `reason`,
  `ownerConfirmed: true`, original `observedAt`, `expectedAuthority`, and
  `expectedRevision`. Only a voluntary owner-confirmed report of this
  deliberate action and its reason is admissible. A playback marker, a
  reader offset, an external bookmark, mere ownership, or an agent's
  own activity is not a report. Nexus independently resolves the retained
  original descriptor; the source receipt establishes that identity, not
  independently verified consumption. Existing reader and playback offsets
  cannot prove intention or replay and may be copied to revised editions.
  Reply has `kind: "consumption-purpose"`, `eventId`, `revision`,
  `knowledgeAuthority`, `purpose`, `score: null` and
  `corroboration: "owner-testimony-only"`. No purported device verification
  or score is accepted in the request. A later correction in the same scope
  supersedes the prior purpose; `retract` withdraws a prior Control-origin
  report. `evidence` exposes scoped action, purpose, original reason and
  source receipt. Only actual later independent owner ratings may qualify a
  small positive adjustment to an otherwise supported forecast after a
  confirmed appreciation report. Other purposes, repeat/copy counts and
  absent ratings never become numeric labels or acquisition authority.
- `work_assessment`: required `domain`, `workSha256s` (1–8 distinct
  exact registered original digests per call), `expectedAuthority` and
  `expectedRevision`, optional scoped `context`. Returns
  `nexus.owner-work-assessment/1` with that current revision, calibration
  revision and per-work personal assessment. An explicit rating (including
  zero) prevails over a separate supported suggestion; unknown/cleared,
  confidence, model family, reasons and exact evidence references remain
  distinguishable. A removed/unregistered or out-of-domain work is
  `unavailable-in-scope`. No source bytes are opened, actual availability
  and reference suitability are not promised, and this read authorizes
  neither acquisition nor a change of the owner's judgement. A pending
  rating correction, changed source descriptor or revision conflict must
  be retried from the current authority; use ordinary Library access
  separately to obtain an available reference.
- `work_comparison`: `domain`, optional scoped `context`, `eventId`,
  `preferredSha256`, `otherSha256`, `judgement: "personal-appreciation"`,
  `ownerConfirmed: true`, original `observedAt`, `expectedAuthority`, and
  `expectedRevision`. This is a genuine explicitly chosen comparison of two
  independently verified existing Library originals, including unrated works.
  Nexus resolves the exact source descriptors itself and stores ordinal evidence,
  never a fabricated score. It rejects automatic choices and technical-suitability
  comparisons; replay preserves the event even after descriptor corrections.
- `work_feature_rating`: `domain`, optional scoped `context`, `eventId`,
  exact registered original `sha256`, `facet: {role,key,value}`,
  `featureSource` (`verified-facet` or `owner-described`),
  `judgement: "personal-appreciation"`, `ownerConfirmed: true`,
  `score` (integer 0–100 or explicit null to withdraw that scoped judgement),
  original `observedAt`, `expectedAuthority`, and `expectedRevision`.
  Nexus resolves the current exact source descriptor and requires a genuine
  owner judgement. An owner-described feature is evidence of appreciation
  in the stated scope, not an independently verified classifier attribute.
  Zero is not withdrawal; neither this operation nor its replay changes the
  whole-work rating, supplies a calibration answer, or authorizes acquisition.
  An explicit character-identity feature judgement remains distinct from
  appreciation of a particular depiction. Current Core-reviewed exact
  subject/series receipts can support same-subject observed depiction
  contrasts or strictly matched relative comparisons. These are retained
  under `contextualAlternatives` with independent original/owner evidence,
  event-time scope and no causal or numeric identity claim. A poor overall
  rating, unreviewed publisher alias, repeated copy or changed depiction
  does not become a negative character feature score. Explicit owner
  feature/statement judgement remains authoritative; whole-work prediction
  and contextual relative observations are separate.
  A changed or withdrawn verified attribution cannot continue teaching the
  obsolete feature. Successful reply includes `kind: "exact-work-feature-rating"`,
  `eventId`, `revision`, `knowledgeAuthority`, and the submitted `score`.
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

Authoritative `snapshot`/`evidence`/`calibration` reads include `knowledgeAuthority`, `knowledgeSchema`
(as currently selected, including signed unnumbered native
`asterion.owner-conclusions.native/1` when available), evidence `revision`,
and nullable `nativeKnowledgeRevision`. The same evidence authority survives
legacy-to-native conclusion migration. A native package issue is selected only
under its current evidence/dependency fence and authenticated readback. The
separate evidence store retains exact observations, not duplicated in the native
conclusion package. Numeric forecasts, ordinal ranking, and report calibration
are derivative decisions, not changes to owner ratings. Do not equate native
storage activation or a qualified model implementation with demonstrated
personal prediction accuracy on a particular device. An implementation-generation
change refreshes retained suggestion indexes without changing the owner evidence
revision or asking the owner to rate originals again.

Successful calls return `ok: true` and `result_json`; failures have `ok: false`
and `reason` (`INVALID_REQUEST`, `OUT_OF_SCOPE`, `REVISION_CONFLICT`,
`PAGE_TOO_LARGE`, `UNREADABLE`; unverified caller rejected before access).
Control must keep operation and question IDs across reconnects; Nexus performs
ordinary activity independently. This is the Nexus endpoint contract, not evidence
that the separate Control implementation has integrated or exercised it.

## Persistent semantic objectives

The same authenticated provider adds two scoped methods, with no arbitrary tool
or external-action permissions:

- `objective_query`: `kind` (`creative` or `character`), optional `objectiveId`
  UUID, `offset`, `limit`. Returns `nexus.semantic-objectives/1` with owner
  revision, producer generation, origin, mode, desired state, phase and exact
  observed receipts. A specific objective also exposes bounded outcome history.
- `unknown_subject_query`: optional `limit` (default 10, max 50). Returns
  bounded local hypotheses of recurring unresolved subjects with exact source
  receipts, measured similarities and incomplete-search status. Neither a
  canonical identity, owner acceptance nor authorization to acquire new media
  follows from this read-only result. Elysium can use relevant source evidence
  for a targeted clarification without interrupting unrelated maintenance.
- `maintenance_query`: exact canonical `series`, `character`; reads the
  existing autonomous Knowledge task directly with `origin: maintenance`.
  This is the ordinary independent maintenance objective, not another queue or
  an inferred-taste goal. It does not create, prioritize or withdraw anything.
- `objective_mutate`: `objectiveId`, independent stable `eventId` (UUID),
  `expectedRevision` (0 only for creation), `ownerConfirmed: true`, `action`
  (`create`, `correct`, `pause`, `resume`, `cancel`). Creation and correction
  require `definition: {kind, mode, scope, intervalMs?}`. Other actions never
  accept a replacement definition. An exact replay is acknowledged without
  renewing work; another revision conflict requires resolving the owner's actual
  intention. Resume of a held inferred direction is explicit owner adoption,
  not new inferred taste evidence.
- Creative scope: `profile` E01–E07, exact original `brief`, optional existing
  `project` UUID, optional E07 `writingKind` (`light-novel`, `lyrics`,
  `game-script`). `mode` is `once` or `recurring`; recurring requires the
  owner's positive `intervalMs`, measured after verified output delivery.
  A one-off E03 Geometry or E04 Animation objective can bind an exact
  `requiredOriginal: {work, member, sha256, bytes}` (catalogue identifiers
  and digest, not a URL). An E01/E02 objective can instead bind the explicit
  `role: "composition-theme"` and a distinct `supportingOriginal` of that
  same exact four-field shape. Supporting bytes must already be owned;
  they cannot initiate acquisition. Only the exact missing target can be
  acquired if current and necessary, with both acquired producer and Creator
  admissions, actual independent K03 source layout, and selected downstream
  native composition registration verified. There is no arbitrary raw
  appearance/style role, recurring authorization, or new taste label.

- Character scope: exact K07 `series`, `character`, `imageIds` of current Core
  originals, or omit `imageIds` when the signed K07 roster already establishes
  the exact identity and relationship. `mode` is `once` or `maintenance`. An objective supplies a reason
  to study the existing verified originals, never authority to acquire unseen
  references or fabricate Character acceptance. Ordinary independent Knowledge
  maintenance survives withdrawal of this particular request.

A creative objective completes only after the actual producer retained a
readable result and permanent cloud publication is verified. Its artistic
quality and owner approval remain separate. Character completion requires exact
current selected independently admitted revision and real downstream witness. Pause preserves the
producer checkpoint; correction replaces the generation and retires only that
specific prior activity, leaving existing outputs/history. The producer checks
objective generation and desired state before execution. Native capability
failures remain incomplete. Inferred objectives derive from scoped supporting
owner observations and are optional exploratory directions, not owner-authored
briefs or speculative acquisition authority. They suspend when evidence no
longer supports them. Elysium can consult or correct them through this contract;
Nexus continues independently without Control.

## Ordinal owner comparisons and failure-directed improvement

- `comparison`: `domain`, optional scoped `context`, `eventId` (canonical UUID),
  `preferredEventId`, `otherEventId` (distinct exact active owner evidence
  references returned by Nexus for actual different verified works),
  `ownerConfirmed: true`, original `observedAt`, `expectedRevision`. Nexus
  resolves and rechecks both exact works under the current authority; this is
  an ordinal comparison, not a feature rating or a synthetic 0–100 score.
  Stable replay does not add another opinion; an explicit later reversal
  supersedes the same scoped pair. The existing retract route applies.
- `improvement_query`: `profile` E01–E09, optional `offset`, `limit`. Returns
  `nexus.specialist-improvement/1`, repeated specific issues from actual
  retained independent diagnosis or ordinary typed native outcomes, distinct
  tested work/candidate and producer counts, exact receipt references and
  previously selected qualified intervention where applicable. These are
  historical observed outcomes, not newly executed comparison runs. Distinct
  outcomes are not assumed independent sample groups or proof of the same
  cause. Unreadable retained receipts count separately. Operational blockers,
  unverified exact criteria, no meaningful gain, true measured regression and
  unsupported software operations remain distinct. A Control/Elysium
  investigation proposal never grants software-change or fresh training
  authority. The ordinary signed campaign may continue its own already
  authorized selected intervention; no other training is started here.
