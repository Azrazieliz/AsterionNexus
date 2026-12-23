# Checkpoint 19 continuation: WP02

Entry source `1d7ac7c466d3b03d137258216600a643f2a3b22b`. Owner authorized WP02 after the Character-roster clarification. Strictly code-only; Nexus stays read-only and no product, build, test, migration, corpus or device work ran.

## ASRC-010: scoped private edit and publication memory

The private staged-edit path now reserves the actual before/candidate contexts and planned writer metadata separately. Its nested record materialization, indexing, verification, signer and closure check no longer receive the full ambient budget while that state is live. Once the writer is released, native reader/scope memory is charged separately. The shared writer uses the caller's free budget instead of accounting for the same snapshot a second time. Publication restores the caller's ceiling on failure and returns the writer allowance before subsequent reopen/coordinator work. Work, read, output and shared-meter counters are not refunded when a memory phase exits. A nested failure fixture was authored only. This is a bounded ASRC-010 slice, not aggregate accounting closure.

## Next connected work

- `native/src/native_wire.rs`, `native/src/native_memory.rs`, `native/src/neutral/container.rs`: trace simultaneously retained request/FFI copies, parser/codec work, seek/storage history and closure lifetimes under the shared grant. Test source should model cancellation and retry without refunds.
- `native/src/native_session.rs::publish_reserved`, `native/src/native_transactions.rs`, `native/src/operative/transactions.rs`: distinguish a durably committed revision needing reopen from a precommit failure; preserve exact common-vector fences and reconcile authority/interruption before extending the next fault fixture.
- ASRC-010 and ASRC-011 remain open; the source-only phase cannot qualify any runtime behavior.

## ASRC-011: distinguish durable publication from session recovery

After the existing signed append returns, an ordinary edit no longer reports a precommit error if the committed revision cannot be reopened, decoded, or admitted under the remaining inspection memory. It returns the exact committed revision and requires reopening the session. For an edit whose authority is the common publication vector, a retained package candidate alone is not a commit: the successful decision must name the exact transaction, candidate revision and a later epoch. If the common outcome is unconfirmed, preserve the candidate revision and deterministic transaction ID for journal recovery, do not report either commit or abort, and do not retry an uncertain write. A future source fixture checks the confirmation predicate against retained, unrelated and mismatched vectors. Interrupted journal roll-forward, revocation and multi-authority recovery still need end-to-end fault fixtures; ASRC-011 remains open.

## ASRC-010: registration live overlap

Constructed-file registration now reserves the extra request JSON before opening and pins the actual target memory while observing its signed closure. It moves only the closure observation into the reply and drops the rest, then admits the simultaneous retained target, closure, existing/merged trust sets, and registration policy before granting the lease. Signing and verification work are charged before activation; scoped memory release does not refund work or reads. A future test source covers aggregate rejection and arithmetic overflow. The change does not certify FFI, full storage history, or every native stage.

## ASRC-010: overlapping staged input and witness projections

The real private edit validator reserves the cloned before/candidate input before each mechanism call and accounts for the actually returned invocation plus every retained prior witness. It limits canonical record and witness hashing to the remaining workspace, precharges two streamed encoding passes, and moves the final proofs rather than copying all of them again. Memory reservations unwind on failure. Exact failed-child fuel/work propagation is a separate connected obligation; the authored aggregate-workspace fixture was not run.

## ASRC-011: retained prepares and exact historical vectors

Retention now precedes the durable prepare vote. Interrupted older prepares require authorized revalidation before voting. Current-pointer replacement uses fresh temporary intents so roll-forward preserves disjoint advances; exact transaction identity, not equal revision text, establishes an already-visible commit. Record the exact historical vector before a later transaction can replace it. Source-only crash fixtures cover missing retention, stale intent and missing completion markers; none were run.

## ASRC-011: replay locally signed delivery after the common decision

The local path retains its exact signed participant receipt before exposing a common decision. Restart revalidates the actual coordinator and full vote/transaction binding before delivering that receipt. Missing, revoked or mismatched grants do not roll forward. A remote common decision without the authentic participant receipt remains pending. Authenticated interruption and revocation fixture source was authored, not run.

## ASRC-010: overlapping native history and container bounds

Historical reopening no longer retains the previous manifest and locator while decoding the next. Branch append admits both simultaneously needed maps and manifests, with prospective growth and one shared opening-read reservation. Footer recovery does not mistake a valid latest footer denied for resource reasons for corruption and silently fall back. Large unselected payloads stay lazy; bounds apply when selected. The short-read, branch overlap and valid-footer refusal fixtures were authored, not run.

## ASRC-010: parser, JNI and C ABI reply lifetimes

Request parsing, copy/flatten work and output transfer share one request ceiling. JNI checks string extent and heap copies before converting a request. C and JNI responses retain their host memory charge through Java copying or exact ast_free, including refusal to release on a mismatched free. Source fixtures were authored, not run. Numeric frame and raw range surfaces are tracked separately.

## ASRC-011: revocation and newly signed rollback lineage

The first durable commit rechecks live owner authority, closure, independently granted witnesses and obligations. Historical content may be restored only as a newly signed child of the current head; an older signed file is not itself a rollback decision. Future fault fixtures cover owner revocation while coordinator trust remains and old versus newly signed rollback.

## ASRC-010: journal mutation and retry storage

Signed journal mutation checks retained Value and encoding workspace, charges physical canonical bytes before I/O, and stream-compares immutable retry records rather than allocating and charging them as new storage. Interrupted reads keep their debit. Future fixtures were authored, not run.

## ASRC-010: simultaneous manifests and publication codecs

The neutral writer meters guarded closure reads and the codec/hash work for verifying staged or deduplicated manifests, including retry. The explicit scratch API treats the writer locator as separately reserved and avoids retaining signed bytes through locator assembly. Future interruption and pre-admission fault fixtures were not run.

## ASRC-010: raw range and frame response lifetimes

Raw C frames, object bytes and ranges stay charged until their matching ABI free. JNI counts both sides of frame/range transfer and copies in bounded blocks. Failed or cancelled Java frame copying cannot promote stale or partial accessibility interaction state. The deferred copy-failure fixture was authored only.

## ASRC-010: observed work after native traps and callback failure

Portable traps expose actual consumed fuel and host work. Native, symbolic and wire callback paths preserve measured failure deltas; only an unobserved callback failure conservatively retains the full admitted reservation. Staged edit validators settle through the same path instead of charging only successful receipts, and share the parent read meter where present. Raw return and contract decode overlap also share a cap. Future trap and cancellation fixture source was not run.

## ASRC-010: evaluator lease settlement

The native semantic conformance path now settles measured evaluator work and reads before reporting a failure or a revocation that prevents promotion. Dependency and evaluation authority remain unchanged. No conformance execution ran.

## ASRC-010: signing, staged codec and portable materialization workspace

The native storage path bounds manifest/signature normalization before signing and verification, distinguishes a pre-reserved writer locator from fresh scratch, and uses the metered neutral publication API. Materialization admits root inventory, accurate physical reads, the live writer locator and decoded copy separately. The staged writer streams table traversal and charges physical reads. An oversized-signing fixture was authored only.

## ASRC-010: standalone C request ceilings

Standalone construction, staging and publication use their existing metered engines under the remaining parser/operation/encoding grant. Task, evolution and transaction adapters receive only the remaining resources; conventional JSON response encoding uses a pre-counted exact extent. Oversized reply fixture source was authored, not run; a generic compact receipt for every standalone durable effect is not implied.

## ASRC-010: selected-record reads and connected materialization

The common selected Reader API meters attempted physical bytes and codec/hash work with the same debit, including cancellation and malformed content. Native closure planning, portable copy and transaction closure validation now use it rather than an unmetered selected decode. A validated unsupported codec is distinguished from payload corruption and cannot silently force an older head. Signed edit digests now use the same normalized-work preflight. Deferred fault fixtures were not run.

## ASRC-010/011: interrupted durable task usage

Ordinary durable task execution retains observed work, read, produced bytes and timing if cancellation or journal promotion interrupts a step. Exact known reservation, not invented usage, survives orphan recovery. Source restoration and mechanism invocation share a single read grant; failed prefixes remain charged. Deferred reopen/resume fixture source was authored only.

## ASRC-010/011: bounded roll-forward reporting

Recovery counts retained paths, the accumulating response and raw-to-typed transition representations against one workspace. If full reporting no longer fits after a durable finish, retain exact historical completion and emit a small deferred-report notice instead of retrying or claiming rollback. The future fixture exercises exact finite reporting budget and replay.

## ASRC-010/011: common-decision reader workspace

A common-version read admits the signed decision's canonical hash/signature and retained proposal map before processing participants. Previous response and comparison vectors reduce the next participant's workspace; the stable second collect uses the remaining grant. Concurrent head movement still requires resolving a new decision. This does not claim remote delivery or all allocator/codec memory complete.

### Still open

ASRC-010: account for remaining helper/accelerator and third-party codec scratch, exact live retained bytes in the less-used direct paths, and standalone output availability after a known-durable mutation. ASRC-011: finish authenticated remote multi-authority delivery and recovery faults, broader replay and revocation boundary reconciliation, and independent cross-owner fault fixture coverage. Source fixtures are unexecuted by instruction; physical memory, storage, crash-restart and acceptance behavior remain deferred. WP03 has not started.

## ASRC-011: authorized remote decision replay

A coordinator durably stages its exact signed participant receipts before exposing the common decision. A recipient verifies both signatures, its address, the full vote set, exact local prepare and its retention before persisting a replayable decision packet. Local recovery checks current admission and never claims all participants are current. Two-store future fixtures cover different recipient, partial visibility, offline recovery and idempotent replay.

## ASRC-011: independent durable prepare votes

The native transaction API creates and retains the actual independently owner-signed prepare vote. Remote outbox admission checks the entire explicit participant-to-owner mapping, current trust and exact voted proposal; an alternate signature cannot impersonate another owner. Replay and common reads recheck the signed vote set. The substituted-owner future fixture was authored only.

## ASRC-011: exact historical common reads

The historical common reader pins the exact signed decision and verifies each participant's actual retained completion vector, prepared proposal and materialized dependencies. After a scope changes, historical reads stay distinct from current coherence. A future cross-owner rollback fixture checks both paths and preservation of the live head.

## ASRC-010/011: attempted neutral physical writes

The neutral writer charges prefix, payload and footer write attempts separately under the absolute storage extent, keeps accepted debits under short writes and cancellation, and distinguishes denied promotion from an interrupted footer attempt whose outcome needs inspection. Future exact-prefix, retry and torn-footer fixtures were not executed.

## ASRC-010: connect actual storage write accounting

The real native write path charges physical record and footer attempts before each submission, and separately meters deduplication verification. Materialization sends the absolute maximum through each stage and bills its initial header only after opening the fresh target. It no longer reserves speculative locator bytes and refunds on success. A deferred fixture uses the exact independently generated physical extent.

## ASRC-010: retained selective-read results

The selected-reader path preflights its complete result map and raw extent, charges prior retained buffer capacity before the next decode, and leaves unselected payloads lazy. The public raw-byte semantics are retained and a caller can provide one physical read/work meter. Deferred combined-result/physical-read fixture source was authored only.

## ASRC-010/011: compact standalone durable ABI outcome

The standalone host admits a compact completion envelope and wire room before mutation. If the rich reply exceeds its grant or is interrupted after a proven durable effect, return exact revision/transaction identifiers and a bounded status instead of reporting a precommit failure. Actual engine errors and unconfirmed effects are not reclassified. Future fault fixture source was authored, not run.

## ASRC-010/011: durable outcome through engine publication tails

Connected construction/staging/publication and task/evolution request tails admit bounded completion space before effects and use exact compact results when richer reporting fails after durable promotion. Fallible candidate profile inspection happens before replacing its target. The source fixture models output cancellation after the effect without refunding resource charges.

## ASRC-010: C/JNI native opening grant

The actual C and JNI open paths account for initial conversion, bounded format probing and typed NativeSession opening under one request. Temporary copies narrow actual opening capacity without permanently reducing the requested session ceiling. A deferred low-work fixture rejects before probing I/O; no build or runtime work ran.

## ASRC-010: embedded Library transfer accounting

The native embedded Library caller budgets its encoded/normalized request plus admitted response before Binder dispatch. Returned transport bytes and work are settled before cancellation; decoding and canonical observation hashing then spend the remaining workspace. A future canceled-reply fixture checks exact transport debit and no promoted observation.

## ASRC-010: accelerator live buffers and dispatched work

The actual native drivers track simultaneous client buffers and imported cache residency across Vulkan and HTP, including callback-owned work surviving cancellation. Submitted work and transfer observations settle even when results are revoked. The native kernel wrapper forwards failed numerical work and physical parameter reads through the existing budget. Opaque SDK and vendor-private allocations remain a separately bounded qualification concern.

## ASRC-010: direct symbolic numerical failure settlement

All direct symbolic-to-numerical evaluator call sites share the observed child work and overlapping workspace settlement. Cancellation never erases those charges or promotes an otherwise late successful result. Fixture source was authored only.

## ASRC-010: ordinary native resource and illustration reads

The common native resource read path, used by illustrations and scene textures, meters actual submitted bytes and prior codec work instead of charging logical slices and rehashing afterward. Empty ranges do not touch native data. A future signed fixture covers the physical read and failure-prefix receipts.

## ASRC-010: illustration and media decoder failure work

Native illustration validators and viewers retain admitted per-layer paint, conversion and decoder work when cancellation or a layer fails. Existing formats/drawing are unchanged; PNG/JPEG decode is pre-admitted. A future cancellation fixture verifies consumed work and absence of an output image.

## ASRC-010: scene raster work on failure

The native scene kernel settles admitted geometry, texture/decoder work and actually visited fragments even if a dependency or later triangle fails. No partial scene is promoted. Deferred fixtures cover a canceled texture source and triangle work denied after previously visited pixels.

## ASRC-010: actual Android cache-transfer workspace

The connected Android cache path serializes actual transfers and separately bounds Java/Rust/backend overlap, existing cache files and pending replacements. It preflights independent JNI qualification input conversion rather than allocating all three strings before admission. This is host-only disposable cache accounting, separate from vendor-private workspace and empirical acceptance. No device or fixture ran.

## ASRC-010: GLB and pose work on interrupted render

Existing GLB cold loads debit actual and admitted syntax/typed construction, codec and geometry work, while frame work retains admitted posing, selected animation sampling and visited fragments. Failed loading or rendering does not enter the cache. No viewing, codec execution or fault fixture was run.

## ASRC-010: GLB rig construction workspace

Rig loading pre-admits jointly live hierarchy, weights, skin palettes and inverse matrices, track metadata and per-accessor clocks/outputs against already retained scene state. Denied later stages retain earlier admitted work. The exact-six-sample and denied-output fixture source was authored only.

## ASRC-010: ordinary still and Ugoira decoder admission

Ordinary live viewer callers now pre-admit header inspection and exact decode tariffs through the same bounded decoder as illustration work. Ugoira charges each submitted bounded decompression window before calling the ZIP codec and checks exact EOF. A future cancellation fixture covers retained decode work and revoked output.

## ASRC-010: failed symbolic copies and scope work

Live-memory rejection does not charge a reserve that never occurred; admitted copy work is settled even when a nested operation, rewrite, final encoder or cancellation returns an error. Observed work is not double-debited. A future fixture covers three admitted units followed by a denied copy and cancellation.

## ASRC-010/011: owned Android metadata rollback storage

The Asterion-owned Android metadata database uses an exact file lease, checks existing recovery files before opening, sets a pager cap before schema initialization and writes, and admits compatible DELETE/no-spill rollback storage together with the main file and journal. Durable journal unlink uses synchronous EXTRA. Future storage/reopen/concurrent ownership fixtures remain unexecuted. Android VFS filesystem blocks/opaque temporary memory and foreign non-cooperating writers are outside this logical store grant.

## ASRC-010: authored native timeline accounting

The existing native scene stages now meter hierarchy and influences, rational clock keys/copies, channel vectors, cloth frames, exact coordinate blocks/intervals and binding work. Denial or cancellation of a later stage preserves the earlier prefix. A malformed-key future exact-work fixture was authored only.

## ASRC-010: explicit shared C/JNI process memory grant

The C ABI and NativePackage host may configure a real process memory grant before the first open. Admission covers ingress scratch, each live NativeSession ceiling, in-flight Host references after close, JNI copies and C results through exact ast_free. Configured mode rejects legacy packages that cannot participate. Unconfigured and direct Rust APIs do not claim a shared process budget. Future fixtures were authored only.

## ASRC-010: stateless calls use the same configured host ledger

The six actual standalone C entrypoints for construction, staging, publication, transactions, evolution and tasks now reserve from the same optional explicit process grant as live handles. Denied explicit ceilings fail before effect; implicit defaults use admitted remaining space. Successful or admitted diagnostic results retain their actual buffer allowance until ast_free. Registered calls are not double-charged. Direct Rust and unconfigured legacy paths remain separate.

## Current closure boundary

ASRC-011 is addressed in the authorized source scope: the existing owner-bound journal implements exact prepare retention, independent authenticated participant votes and addressed common decision delivery, replay after interruption, explicit current versus historical resolution, revocation checks before first commit, guarded rollback from the exact current revision, and independent future cross-owner fault fixtures. No signed transaction was actually executed in this code-only phase. Independent process-crash/restart and on-device qualification remain deferred.

ASRC-010 is not marked closed. The C/JNI entry can take a trusted process grant before first open; live handles and the standalone C operations then share it. The typed Rust host registry now shares that configured process ledger too; independent Rust NativeSession opening fails closed in configured mode. Unconfigured legacy handles have no common process ceiling. Vendor-private Vulkan/HTP heap and actual cycles are not exposed by the vendor APIs being used; Android SQLite VFS physical block usage and opaque decoder scratch must not be presented as measured by an estimate. Dedicated source fixtures remain unexecuted. The owner directed a hard stop before WP03; it has not started.

### Typed Rust opens share configured process admission

The public typed host registry now spends the same explicitly configured process grant before native opening. Direct independent Rust NativeSession construction cannot bypass that configured grant; nested internal views still use the parent's existing meter. The source fixture covers the configured/independent gate without choosing an arbitrary default or changing unconfigured legacy compatibility. Configuring the process grant is a trusted host decision before first open. No verification or product execution ran.

### Accelerator heap callbacks and retained process ownership

The Android Vulkan instance and every created child use the same admitted allocation/reallocation/free callbacks with exact backing extents, including alignment and temporary overlap during growth. Explicit Vulkan buffers, HTP shared client buffers, callback-retained graphs and imported cache bytes now debit the configured Rust process ceiling as well as dispatch workspace. Registration refuses pre-existing accelerator allocations rather than adopting an unaccounted state. Driver/kernel memory that does not use these callbacks is not described as measured. The deferred fixture exercises denied growth, lifetime releases and aggregate contention, without running a driver or test.

### Android foreign host cache and qualification calls

The actual Java cache importer/exporter holds a scoped shared-process credit before allocating its Java buffer and through JNI, digest, staging and cleanup. The separately retained driver cache owns its own exact credit. An unavailable or denied cache transfer no longer deletes intact persisted data. Independent qualification assembly admits the complete input/output workspace before conversion. These paths are source-only; pending JNI exceptions and pressure fixtures have not been executed.

### Durable task persistence live overlap

Persisting a task result now subtracts the actual live captured inputs, SQLite allowance, outcome tree and inline or streamed output ownership before calling admission and journal writers. An independent failure fixture checks exact observed work, restored outer limits and an unchanged historical checkpoint. Interrupted lease cleanup separately subtracts the retained lease/diagnostic; a task hash pass is charged before hashing. No fixture was executed.

### Aggregate durable stage execution and cleanup

The connected native task run and derivative action now share the caller's existing work/read/output ledger across claim, execution, validation and persistence. The actual engine receives the smaller remaining grant, including its task-local streamed-output catalogue. An error or cancellation settles observed execution work/read bytes; an unreadable receipt retains its admitted bound. Interruption cleanup spends a slice set aside before claim, not a fresh full grant, and never promotes output. The direct remembering path reconciles its stage's actual read consumption instead of refunding only the outer receipt while leaving its shared counter overcharged. Future fault-source assertions cover valid, out-of-grant and absent interrupted receipts.

### Compatibility metadata and codec workspace

The existing v1/v2 readers now preflight metadata parse amplification and compare original canonical bytes without rebuilding a recursive JSON string. Their historical UTF-16 ordering and exact digest stay unchanged. Legacy index and object admission include the still-live manifest; the v2 SQLite schema walk and returned fields are bounded, mapped cache is disabled, and zlib uses an admitted exact output extent plus EOF verification. This meters the addressed compatibility readers, not every operation in an unconfigured v2 host. The canonical-order/denial fixture was authored only.

### Nested reads spend the live ancestor before I/O

The actual task stage, native imports, postprocessing and direct remembered operations now use a bounded child read meter linked to any already-live ancestor at admission time. A denied ancestor debit rolls back only the locally attempted reservation before I/O. Reported totals mirror the exact child debit without double charging. This closes the race where a stale remaining-read snapshot could let a parallel path perform I/O before the ancestor accepted its final subtotal. A future fixture checks denial and exact settlement.

### Public typed Rust controls share configured process ownership

Construction, staging, publication, transactions, evolution and durable-task controls entered from public typed Rust now join the same configured host admission as C/JNI. Existing registered and C-forwarded invocations remain attached to their current scope and are not double reserved. Transaction and task authority/admission projections are withheld before creating journals or expanding source lists. Rust return ownership transfers to the external caller; C buffers still retain their lease through exact free. No acceptance fixture ran.

### Default aggregate admission on the actual Android entrypoints

Ordinary Android opens, typed and standalone ABI controls and registered native transfers now establish one shared ceiling even when the embedding app did not set a grant. The default is based on live OS availability and total memory at startup with conservative headroom; there is no model-name/benchmark shortcut. The host can still select an explicit neutral-only grant before first admitted activity. The historical v1/v2 compatibility path is preserved under the default with a full charged compatibility envelope, not claimed as per-object measured. Portable explicitly configured hosts continue to share the same ledger. A source fixture covers sizing policy only.

### HTP owned heap, backing sizes and Vulkan independent pressure gate

The actual QNN graph, key, backend wrapper and asynchronous callback/control blocks allocate through the shared tracked host allocator. Page-rounded client arena admission occurs before preparing the vendor graph; actual logical transfers remain distinct. A callback-retained graph and its reservation survive failed or cancelled publication until released. The optional Vulkan memory-budget extension checks the selected heap before explicit allocation and detects over-budget pressure before dispatch, without treating its estimate as a byte-exact heap census. The linked vendor documentation distinguishes context hints and observed pressure from a hard cap. No GPU/NPU dispatch or fixture ran.

### Failed FFI outcomes retain the same ownership discipline

Failed opens and stateful C calls now admit a bounded UTF-8 diagnostic before allocating a returned buffer and retain its shared process charge through exact `ast_free`. If no grant remains, the C caller gets a nonzero status with null data rather than a new unadmitted error allocation. JNI error conversion is bounded and does not implicitly consume the first configurable grant; an exhausted boundary reports a fixed emergency diagnostic. No boundary fixture ran.

### Live Android presentation buffers and URI transfer

The shared Android viewer now reserves the Java frame array and later retained Bitmap separately, before either is allocated. A queued frame cannot drop its credit when the JNI call returns; replaced/rendered Bitmaps are not recycled while a drawing reference can still use them. Audio independently retains loop/partial PCM and the admitted AudioTrack client buffer, and admits the actual PCM transfer/projection scratch before decoding. Already-held data remains reserved when the next frame/window is refused. URI spools hold their shared transfer workspace across the actual copy. Android compositor/private mixer memory is outside these observed client allocations. No view, audio or URI operation was executed.

### Closure expansion, DFS growth and retention results

Canonical closure descriptors now verify order directly in the decoded fields instead of producing another full canonical encoding next to the retained descriptor. Typed edge projection, signed-manifest dependency roots, Merkle projections and discovered references each admit their own live overlap. DFS growth reserves the old and new frontier together before reallocating. Reclamation counts the live inventory, root sets, verified closure and output candidates before growing them. Fixtures for denied edge growth and noncanonical typed order were authored only.

### Owned value grammar expansion and beam work

The shared constrained decoder now admits token/context projection, grammar state copies and candidate beam buffers before allocation. Stable online top-k retains the same score/token ordering without holding every vocabulary expansion simultaneously. Its surrounding scope releases temporary memory on failure or cancellation without refunding actual work. The native encoder path also admits byte/merge tables, tensor inputs, masks and returned projection. A deferred failure fixture checks exact restoration of the caller's live-byte slot and retention of actual work; no linguistic capability or product output was evaluated.

### Aggregate Android document/original stage storage

The existing nonseekable native-document route and explicit selected-original spool use one private owned staging pool. Its local filesystem writer lock binds inventory, aggregate capacity, bounded input windows, actual file length and atomic publication. Existing complete spools remain charged while their users or failed cleanup retain them; an interrupted unpublished `.pending` is eligible only when its originating OS lock is gone. EOF is checked with a one-byte sentinel, and cancellation cannot authorize additional bytes. The arithmetic fault fixture was authored only; no provider was accessed.

### Compatibility resource slices and exact staged read debits

A selected range from the original monolithic format cannot read or promote even one byte until its required whole-resource authentication and simultaneous spool/output are admitted. The v2 compatibility reader bounds SQLite payload selection, retained manifest, compressed/decoded overlap and the actual resource projection. Modern native staged closure reads debit physical attempts and codec work through the actual writer reader rather than a synthetic combined tariff. A future independent fixture pins a tiny v1 slice, denied grant, and exact read/output debit, without executing the fixture.

### Hard admission for the bundled SQLite allocator

The configured/default shared grant carves out one bundled SQLite heap pool. Its hard allocator ceiling is negotiated and its actual memory accounting checked before the process grant is published. Failure restores the prior SQLite setting when driver setup does not complete. A durable task allocation refusal is distinguished from concurrent access or disk exhaustion. The Android framework's separate SQLite allocator and filesystem block overhead are not represented as measured by this pool. An isolated future fixture uses the real bundled allocator, but was not run.

### Legacy Save As uses admitted page slices

The compatibility host no longer invokes a whole VACUUM INTO behind a nominal copy cap. It pins the real source snapshot, admits its page extent and current destination headroom, and copies SQLite pages in bounded cancellable slices into a private disposable stage. Reopen, exact revision and extent checks precede non-overwriting publication. A denied copy no longer falls back to an unbounded provider stream; export and readback use its one exact extent. A future fixture covers denied publication and actual staged-byte accounting; it was not run.

### Android framework metadata workspace and compilation boundary

The Asterion-owned disposable metadata store reserves its platform pager/cursor workspace before opening and holds it through actual close. It constrains the statement cache and disables mapped pages, and admits indexed source JSON payloads before moving them into a Java cursor and allocating the projection. Android JNI modules are explicitly Android-only; portable native builds do not resolve target-gated JNI ledger functions. The implementation is in Asterion only, not the Nexus repository. No SQLite or Android operation was run.

### Collection child budgets and durable checkpoint reporting

A collection item now uses the live bounded child read meter before I/O, accounts simultaneous captured/source/worker state, and settles observed work and bytes even after revocation. Failed attempts retain their observed prefix in the journal and use only already available cleanup grants. Once a checkpoint actually commits, a failed index refresh or rich report returns its exact durable checkpoint and task IDs rather than implying the stage did not run. The ordinary C/JNI wire admits that reporting path before dispatch. No collection task ran.

### Compatibility authoring and history reuse the admitted walker

The legacy metadata writer now measures and encodes canonical bytes without recursively building full intermediate strings. Actual authoring and embedding share the bounded raw history walker instead of re-encoding verified objects. Append and publication debit resource ingress, retained chunk/catalog growth and SQLite staging work; legacy publication checks the destination rollback/pager profile and publishes its exact head only after ancestry validation. This is compatibility source work, not a migration or a Nexus repository modification.

## Source closure and phase boundary

WP02 is source-complete at this closure commit, based on the verified prior remote checkpoint 991bf3f85280527fc434aa59f717f486297039ca. ASRC-010 and ASRC-011 are recorded as addressed in source. WP01 remains source-closed. No other work package was started after the owner's stop instruction.

The Android-default or explicitly configured process grant now has actual monotonic observable admission counters. The independent device probe keeps its OS PSS/heap measurements separate from those counters and refuses inconsistent admission receipts. Exact host-owned bytes and actual attempted work are distinct from conservative external allowances and from unobservable implementation details. Vulkan uses its callback allocator and optional documented heap-pressure signal; QNN retains exact tracked client/callback ownership but does not publish private vendor heap or cycles as measured. Platform SQLite, codecs, compositor/mixer and filesystem allocation use the admitted source boundaries; unavailable physical observations are not silently treated as evidence. These distinctions apply equally across successful requests, cancellations, interruptions and retry.

Deferred: authorized exact-head builds and the already-authored independent accounting, FFI, closure, staging, fault, rollback and process-crash/recovery fixtures. On the owner device, independently compare native admission with physical pressure across multiple handles, callback-draining accelerators, codec workloads and storage recovery. No runtime, artifact acquisition/training, migration, device operation or Nexus repository change occurred in this phase. WP03 and later work packages are outside this closure.
