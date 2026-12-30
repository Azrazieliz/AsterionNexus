# Nexus Library access for signed Asterion Control

`asterion.control.library/1` is separate from the embedded Nexus-only
`.corpus` authority and the existing diagnostic/queue bridge. Its authority
is `content://com.asterion.nexus.control-library`. An accepted caller is the
standalone installed Control package with the same exact owner certificate
already pinned by the existing Control bridge. Package identity by name alone
or another active package sharing a UID is not sufficient. No package,
root, account, credential, provider URI or query is supplied by the caller.

## Owner selection and read

1. Control launches the explicit Nexus
   `com.asterion.nexus.NexusControlLibraryConsentActivity` by
   `startActivityForResult`, action `asterion.control.library.v1.request_read`.
   Extras cannot select any file or grant any right.
2. Nexus displays exact retained signed K01 Character revisions. The owner
   selects one and may additionally select one exact registered Library
   original to pair to it. Native verification happens before grant creation.
   A successful result returns `contract`, `authority`, `scope` and
   `expires_at_ms`. The UI grants 15 minutes; the token is not a bearer grant
   for another package or signer. No model is copied into a second Library.
3. Call `asterion.control.library.v1.list` on the versioned authority with
   null arg and Bundle `scope`. The `result_json` contains only the approved
   descriptors: item ID, exact revision, type, MIME, byte extent and SHA-256.
   An original additionally identifies its explicitly selected Character
   parent. Discovery describes the approved selection; it is not an
   assertion that the source has stayed readable.
4. Open mode `r` at
   `/v1/read/<scope>/<itemId>/<revision>`. Independently verify the returned
   extent, SHA-256 and relevant signed native revision before rendering.
   Nexus rechecks the exact stored original and privileges on the individual
   read, including on an already-open descriptor. It never switches to a
   different same-looking original, location or account. An inaccessible or
   moved source can fail even though it remains in the approved selection.

### Retained K01 revisions produced by Creator

The same read action offers **Choose a Library revision from Creator**.
This is owner-side indexed discovery, including retained revisions that
are no longer active. A caller cannot search, name a revision, or trigger
preparation from extras. The owner selects a precise K01 and approves a
temporary local portable projection. Nexus validates the registered E09
producer, trust, signed manifest, retained bytes, complete closure, actual
correspondence operation and K01 structural admission. Private drafts,
voice samples/realization, visual-study extensions, foreign dependencies
and incomplete provenance are not accepted by this scope.

Files projects only the same signed revision with reachable replay evidence.
No old physical commits, Library path, signing key or optional source
selector travels. The portable SHA-256 can differ from the local container
SHA-256: **use the descriptor's digest**. Both reopenings must agree on
closure, manifest, namespace, identity and logical revision. A second
owner approval covers the shown exact projected file, including embedded
depictions and evidence. No pairing with a registered original is allowed
on this path. The signed document remains a K01 item. The project, active
selection, canonical identity, learning and quality status are not changed.
Revocation and expiry retire the disposable private copy and never delete
the source. Interrupted preparations are not grants.

Only the owning Nexus UI can enumerate its approvals. In **Asterion data →
Control Library access**, revoke a scope without losing the underlying files.
Control can also close its own still-active read token using
`asterion.control.library.v1.close`. Revocation prevents new or further reads
and cannot recall bytes already received by an authorized client. The
owner screen identifies the approved revisions, project, expiry and whether
the single creation was used. Nexus frees its source handle and read slot
even when the peer leaves a proxy idle. A source that finishes opening after
revocation is closed rather than handed out. The process-local timeout frees
idle handles; it never replaces the persisted grant and signer checks.

## Separate create-only approval

Use action `asterion.control.library.v1.request_write` on the same explicit
consent activity. The owner chooses the dedicated Control project ID and the
public signing trust and separately confirms one new Knowledge artifact.
The create-only scope cannot discover or read, and a read scope cannot write.

Call `asterion.control.library.v1.create` with null arg and Bundle fields
`scope`, `request_json` and `source` (an exact, bounded, read-only regular
file descriptor). The JSON accepts only `operationId`, `profile`,
`namespace`, `revision`, `bytes` and `sha256`. The grant, never the
request, supplies the project. Nexus validates the exact received file with
owner-selected native public trust, refuses replacement, and returns a
committed receipt only after independently reopening the result. The
`asterion.control.library.v1.receipt` call accepts the same scope and request
JSON without a source descriptor and returns only the exact committed
receipt. It does not expose a document read.

For both signed-file inspections, Nexus verifies the exact local byte extent
and SHA-256 before deriving any additional native verification work. Above
12,500,000 bytes the host allows up to eight work units per byte (at most
one billion) and bounded repeat reads (64 to 512 MiB). The explicit session
uses at most 128 MiB of native memory and 16 MiB of output; the shared native
process admission still applies. These are inspection ceilings, not a promise
that every file fits. A failure grants no access. No caller budget, additional
source, account, model, execution or edit right is accepted.

The default diagnostic bridge, existing original exchange, Library browsing,
provider credentials and Nexus corpus authorization are unchanged. This
contract is only Nexus-side source until the signed Control client exercises
selection, native rendering, revocation and dedicated collection creation
through the real Binder boundary. No owner media or live provider action is
required for the isolated neutral acceptance fixture.

## Animation collaboration extension (Nexus side; source only)

No new provider or Control/NoWorld changes. Use the same explicit consent
activity, verified package/signing identity and start-for-result lifecycle.
Never pass a file path, engine credential, repository token, model, or a read
or write grant as the brief. The brief signing key supplements the installed
Control signer. It cannot grant access. The owner maps the Control project to
one existing named Astra workspace, with a pinned signing key and target.
An engine/version/scope/key change is not silently accepted as the old project.

1. Action `asterion.control.library.v1.request_animation`; one String extra
   `brief_json`. The user sees the signed brief and its requested resources.
   Only an explicit confirmation saves a private plan. Result: `contract`,
   `brief` (SHA-256 of canonical body) and `state=private-plan-retained`.
   No token, local path, model, generation grant, or read/write access.
   The owner directs the exact plan in Animation and chooses Generate or
   resume. Saved completed windows survive cancellation. Edits made *outside*
   the signed brief are private revisions, not candidate responses to it.
2. Action `asterion.control.library.v1.request_animation_result`; same signed
   brief. Only the exact retained revision qualifies. The user can play the
   actual sequence, inspect the output digest and grant 15-minute read-only
   access. Call list/open/close exactly as in the read contract above.
   Two items: `E04.edit` (JSON timeline + signed receipt) and `E04.apng`.
   Both are pinned to one plan revision, with stable per-project/sequence
   item IDs. Verify both extents and digests, the timeline signature,
   the original brief, plan, exact dependencies, and matching APNG hash.
   Store the returned receipt digest, not a scope token, for a future edit.
   Repeating an approved request reuses the plan/response; a fresh read
   scope always needs consent. A cancellation or failure returns no rights.
3. For targeted correction send a new signed brief as in step 1 with
   `action=revise-shot` and the feedback below. Multiple branches may descend
   from the same immutable parent. Neither feedback nor a delivery is
   training evidence, evaluation, engine acceptance or a write permission.

### Exact signed payload

A maximum 96 KiB of canonical UTF-8 JSON (Android
`NexusCorpusProtocol.canonical`: sorted object keys, no whitespace between
tokens, Android JSONObject.quote/numberToString). No optional unknown fields.
The envelope is `{body,publicKey,signature}`; publicKey = lowercase hex X.509
SubjectPublicKeyInfo P-256, signature = lowercase hex SHA256withECDSA DER over
UTF-8 `asterion.control.library.v1.animation.brief` then one LF byte then
canonical body. Permission strings, names and prose are nonblank single-line
text without control/format characters. All SHA-256 values are lowercase hex.
Required body:

- `schema=asterion.control.library.e04-brief/1`, `owner=com.asterion.control`,
  `signer` = installed Control certificate SHA-256, `project` matches
  `[A-Za-z0-9][A-Za-z0-9_-]{0,63}`; `scope`, `engine`, `engineVersion`,
  `target`, `usage`, `name`, `acceptance`, `seed` strings.
  `authorization=prepare-private-plan-only`. `sequence` and `request` are
  lowercase UUIDs. Never reuse a request ID for different instructions.
- `action=create`, `revision=1` for a new sequence. `fps` integer 1..65535,
  `recall` number 0..1. Ordered nonempty `shots` array: each object has
  `id` (unique lowercase UUID), `instruction`, positive integer `frames`,
  `ease` boolean, `from`, `to` = [eyeX,eyeY,distance,aimX,aimY,roll,FOV].
  Eye Z = -distance, aim Z = 0, distance positive. Vertical FOV strictly
  between 0 and 180 degrees. A one-frame shot needs equal poses. Neutral
  pose [0,0,1,0,0,0,90]. Total frames fit a positive signed 32-bit counter.
- `knowledge` array (empty allowed); each authorized exact source, including
  dependencies, requires `profile` (one each of K01/K02/K03/K04/K06 as
  applicable), `namespace` UUID, `revision`, `sha256`, `manifestChunk`
  SHA-256, `scope=condition-this-sequence-only`, `license`, `provenance`.
  Only already available Nexus Knowledge is used. A claim is not a license.
- `constraints` must exactly equal the following object (canonicalize to sign):

```json
{"format":"image/apng","editable":"nexus.e04-shot-list/1","grid":"learned-native","clock":"1/fps","audio":"none","projection":"perspective-z0-plane/1","axes":"x-right:y-down:z-forward","units":"half-image-height","angles":"degrees","color":"unprofiled-rgba8-straight","playCount":1,"performance":"measure-in-engine"}
```

For revision replace action with `revise-shot`, increment its parent's revision,
and include the full revised shot list plus `feedback`: `parent` = parent brief
digest, `delivery` = exact E04.edit byte digest, `asset` = E04.apng digest,
`integration` = integrated engine revision SHA-256, `shot` UUID, and strings
`diagnostics`, `observed`, `violated`, `correction`. Preserve the timeline,
authorization and usage, signed Knowledge and unrelated cuts. Nexus verifies
the predecessor, copies protected frames with exact decoded hashes and uses
the same acquired E04 edition for the correction. No source originals leave.

The E04.edit envelope uses the same canonical scheme with domain
`asterion.control.library.v1.animation.receipt` then LF and canonical body.
Pin the Nexus operator public key via authenticated Nexus delivery; reject an
unexpected key. The `asterion.control.library.e04-delivery/1` body contains
the entire original editable `brief`, `plan` and optional `parentPlan`,
project/issuer fingerprints, producer identity and revision, dependencies,
`sha256` and `bytes` for the APNG, dimensions, fps, frame count, ordered
RGBA and per-shot evidence, coverage gaps and limitations. Require the exact
APNG profile: full unprofiled straight RGBA8 pictures, SOURCE, no disposal,
1/fps per picture, one play, no audio. Do not silently substitute a static PNG.
This is a Nexus editing list, not a new .asterion serialization, an engine
scene file or a geometry/voice contract. Claims about actual visual quality,
physical imports, unsupported formats and performance remain unverified.

## Explicit specialist export (Nexus-side project results)

Use `asterion.control.library.v1.request_asset` on the same explicit
consent activity. This route is for **already retained results**; it
never starts production, silently chooses a source, issues a write scope,
or grants discovery of an entire workspace. The owner maps a project and
chooses the precise result in its Library. The receipt and source bytes
are rechecked at consent and sealed again on scoped open. Legacy unassigned
results are not projected into a project at export. Each item must fit the
existing read grant limit (512 MiB); no file is truncated to fit it.

**Optional private production.** Before a result is fixed, the owner can
select a local project and open the existing specialist workspace with a
private reference to the signed request. This is a local choice, not a
Control operation. Reopening checks the project, full brief, signing key
and current general edition. A measured-only producer is never substituted.
The note cannot select project materials, start a run, approve learning,
claim a slot or appoint a new caller. Voice lines, sound arrangements and
stereo references still need local input. A replacement resolves the prior
signed delivery and rechecks the actual output and dependency record.
The owner may edit its exact PNG, open its Director revision, or reopen
its signed Writing plan if retained with that edition, not an unrelated
latest draft. Prior results remain immutable. Returning refreshes the
candidate list, not the grant. Selection, rights review and final scoped
delivery remain separate; no delivery asserts that the correction worked.

Pass `brief_json` as above, using the same canonical envelope but domains
`asterion.control.library.v1.asset.brief` and
`asterion.control.library.v1.asset.receipt`, each followed by one LF.
Required body keys:
`schema=asterion.control.library.asset-brief/1`;
`owner`, `signer`, `project`, `scope`, `engine`, `engineVersion`, `target`,
`request`, `usage`, `acceptance` as in the animation route; `slot` a stable
lowercase UUID, `profile` a code below, `direction`, `license`, `provenance`
single-line strings, `name` a logical token matching
`[A-Za-z0-9][A-Za-z0-9_-]{0,95}` (not a path), `action=deliver`,
`revision=1`, `authorization=request-owner-selected-export-only` and
`constraints` with the exact fields below. Numbers are JSON integers.

- E01/E02 progressive canvas: format `image/png`, width, height,
  color `unprofiled-rgba8`, scale `native-pixels`. Only the inventoried
  canvas profile without ancillary metadata passes the CRC, stream and
  full decompressed raster checks. No claimed ICC space or automatic UI size.
- E03 rectified observed surface: format `model/gltf-binary`, version
  `2.0`, unit `meter`, axes `RH +X right +Y up -Z view`, topology
  `triangles`, lod 0, skin false, morph false, collision false, textureWidth,
  textureHeight, uv `TEXCOORD_0`, material `baked-display-baseColor`, color
  `unprofiled-rgba8`. A single static primitive. The embedded PNG covers
  the full left display image (including backgrounds); the consent screen
  calls this out. No metadata, calibration values or original identities
  are projected from the private extras. A vetted replacement JSON chunk
  preserves the binary layout. Each read is sealed on the projected bytes.
  The signed receipt supplies observed bounds, triangle and vertex counts,
  digests of the interleaved vertices, index stream and texture. Preserve
  winding and UVs. These are open observed patches, not guaranteed solids,
  canonical Characters, independent materials, skeletons or collision hulls.
- E03 direct pivot rig: the same `model/gltf-binary` 2.0, unit, axes,
  topology, lod, UV, texture dimensions, morph false and collision false,
  but **skin true**, material `metallic-roughness+baseColor`, color
  `sRGB-rgba8`, rig `e03.pivot-skin/1`, `joints` (positive integer),
  `weightSets` (ceil(joints/4)), `retarget: "preserve-palette"`. Neither
  profile may satisfy the other. The owner explicitly prepares a project
  rig with direct Geometry and chooses the saved model separately on the
  consent screen. A request by itself neither creates nor shares an asset.
  The general producer cannot select a measured edition. The separate
  reviewed operation preserves its exact permit, input contract and seed.
  Files observes actual GLB bytes including one open learned triangle
  strip, normalized normals, ordered pivot hierarchy, translation binds,
  every JOINTS_n/WEIGHTS_n set, material values and embedded PNG. No
  foreign extras, URI, prompt or animation track is accepted. The private
  attestation requires local, export **and** share at production, including
  any narrower earlier retained grant. The full texture and complete rig
  still require owner review and a fresh scoped read. The signed public
  receipt identifies the producer, Knowledge revisions, operation digest,
  exact offsets and stream hashes. The read returns the original validated
  GLB, not a stereo projection. Do not discard influence sets, assume
  anatomical roles for `pivot-{ordinal}`, infer a solid volume, or claim a
  compatible engine import, correct scale or quality without observation.
- E04 timed Director output: format `video/quicktime`, width, height, fps,
  codec `png+sowt`, channels 2 and sampleRate. Choose the retained picture
  belonging to the timed movie. The output is the actual multiplexed movie
  plus signed cut poses, cue positions, dependency digests, sample hashes
  and timing. Original drawings, WAVs and generation prompts remain private.
  If the owner explicitly staged a layer, the signed cut includes its
  stable ID, role, owner-annotated origin, redacted producer and artwork
  pins, normalized matte points, blend (`over` or `screen`), ease flag and
  path of [zero-based shot frame, x, y, z, height, roll degrees, opacity].
  Positions and height are in half-backdrop heights, +X right, +Y down,
  +Z toward the background at z=0. The last pose holds; closer layers
  occlude farther ones and later entries win depth ties. Visibility is a
  sample count, not semantic diagnosis. Artwork pixels remain visible in
  the movie as composed; separate originals and local IDs are not granted.
  This does not extend remote animation briefs to request private assets.
- E04 local pivot motion: same complete skinned E03 technical fields, plus
  `motion=e04.local-pivots/1`, `interpolation=STEP`, `clock=binary32-seconds`,
  `loop=false`, `frames` (2 or greater), `fps` (1–65535), `shot` (the existing
  shot UUID), `sourceDelivery` (digest of the earlier signed E03 receipt),
  `sourceSha256` (that exact GLB) and `paletteSha256` (its signed
  dependencies.surface.paletteSha256). This representation delivers
  **only** a prepared shot-local animated rig, not the picture. To include a
  sculpted target set `morph=true` on the motion request only, with exactly
  `targetCount=1`, `targetAttributes=POSITION+NORMAL`, and
  `shape=e04.rest-sculpt/1`. The signed E03 source remains morph-free.
  A clip with a different target requirement is not interchangeable.
  To request its sound response also include `shapeTiming=e04.cue-energy/1`,
  `cue` (exact cue UUID), `cueDelivery` (signed E05/E06 delivery digest)
  and `cueSourceSha256` (exact PCM WAV digest). Both source receipts must
  match the project, issuer, scope, target, use and license. A separate
  read is still required for any sound file; the clip contains no audio.
- E05 arrangement / E06 phrases: format `audio/wav`, sampleRate, channels
  (1 or 2), encoding `pcm24le`, loop false. The receipt includes the actual
  section or phrase sample intervals. No private transcript, script, model,
  style weights or reference voice is separately offered.
- E07 retained plain writing: format `text/plain`, encoding `UTF-8`,
  locale `unverified`, markup `plain`. The owner shares the text itself,
  not the prompt or a new assertion of translation accuracy.

For a correction use `action=replace`, increment the prior revision and
include `feedback` with the same parent brief, delivery receipt, asset,
integration hashes, diagnostics, observed, violated and correction fields
as the shot route, **without** a shot selector. The affected scope is this
asset slot only. Deliver a separately produced corrected asset. A change to
the project key, slot, profile, usage, license or name is not a patch.
The original receipt and all other slots remain available. A retry must
use the same signed request and result and needs fresh owner approval.

Use the same list/open/close sequence; the two item types are
`asset.receipt` and `asset.<profile>` (or `asset.E04.motion` for a pivot
clip, never the timed movie). Verify the signed
`asterion.control.library.asset-delivery/1` response against the pinned
Nexus operator, original brief, slot, output digest and technical constraints.
Revisions are the digest of the response **body**. The feedback delivery
digest is the SHA-256 of the complete signed receipt bytes. These are
portable content formats, not an engine-native scene, reusable training
corpus or a claim that a particular consumer has imported them successfully.

### E04 rigid observed surfaces in timed movie receipts

A prepared direct E03 rig also fits the existing Director surface slot.
In the signed /2 `surface` placement, set `skin` alongside the object
transform. Its exact fields are `schema: "e04.pivot-poses/1"`, `joints`,
`paletteSha256` from the signed E03 surface receipt, Boolean `smooth` and
`keys`: a flat list of [joint ordinal, shot frame, X°, Y°, Z°] in strictly
increasing (ordinal, frame) order. Ordinals and frames are zero-based.
Projection is `perspective-pivot-skin/1` for a sequence containing any
such placement. The same project, control key, issuer, usage and actual GLB
SHA must agree; a Stereo approval cannot be reused for a rig or vice versa.

An optional zero-based integer `followVertex` on that same surface,
not inside `skin`, selects a **single** camera subject instead of 2D
`focus`. The owner can choose it from three rest views or by ordinal.
The original vertex's exact position, UV and full weights must occur in
a submitted face. The camera follows the point after the blend shape,
all pivot weights, object motion and planting. Eye, roll and lens
retain their meaning; the two aim coordinates become lead in backdrop
half-heights (zero centers the point). A point behind the eye or beyond
the backdrop fails rather than inventing a direction. Occlusion does
not stop tracking and does not establish that the point is visible.
Depth pages and final layer/background projection use the exact same
observed trajectory. Only the ordinal, count and SHA-256 of all ordered
world XYZ triples (little-endian binary64, shot order) enter the public
tracking receipt. No world path or camera is baked into a joint GLB.

E04 rotates around actual glTF pivots, in local X→Y→Z order, then applies
the parent pose. The weighted vertex uses every retained set and exact
inverse bind **before** the object transform. A curve starts at rest unless
keyed at frame zero, holds after its last sample and optionally uses
smoothstep between keys. An optional plant follows the selected rest
vertex through the deformation; the support check still uses every posed
triangle even off-camera. The projection uses a grid-sized, double-sided,
unlit display of the base texture and linear color factor, with ordered
4×4 coverage for BLEND, not a PBR/engine render. The signed cut carries
the GLB identity, stream and rest-palette digests, an observed pose-window
digest and the exact motion curves. It does not grant the GLB, credentials
or learned state; no retargeting, acting quality or contact between sampled
instants is inferred.

### Local rest-space blend shape

A staged, previously approved direct rig may use `e04.pivot-poses/2`
instead of `/1` with one additional `morph` field. Set its exact fields:
`schema=e04.rest-sculpt/1`, `vertex` (zero-based original rest vertex),
`radius` (fraction strictly between 0 and 1), `offset` (three signed
components with Euclidean norm < 0.5 and greater than zero), `keys`
(ordered unique pairs of shot frame and weight 0–1). The existing joint
easing applies. It starts at zero without an opening key and holds the
last weight. The controls never contain the source position stream.

The actual center is resolved from signed vertex bytes, reach is radius
times the largest absolute axis distance from it to a signed bound, and
displacement is reach × offset, tapered by max(0,1−r²)³ at normalized
radial distance r. E04 applies the sampled weight in rest space *before*
skinning, the planted point, support and every camera projection. The
signed pose witness includes shape and sample state. At least one far
point is untouched. The no-fold condition on the continuous brush does
not certify individual triangles, contact, anatomy or a facial expression.

### Direct rig sound response

For an opt-in driven shape use `e04.pivot-poses/3` with the same target
and one additional `response` field inside `morph`. Its fields:
`schema=e04.cue-energy/1`, `channel=shape`, `cue`, `amount` (1–100)
and `reference` (1–1000). This must resolve to an actual overlapping
approved E05 or E06 stem in this project. Use the same quantized stereo
RMS level L and global mix sample boundaries as a layer. Multiply each
keyed weight by 1 − (1 − L) × amount/100, including the opening pose used
for support. In a silent draft only playback is muted. A changed envelope
or edit invalidates the exact depth window. No viseme, acting, transcript
or voice-identity inference is implied.

The `shapeSound` evidence names the source and producer revisions, cue,
timing digest, first frame, FPS and mix rate. Its `start` is the SHA-256
of that canonical object without start, frames or weightDigest. From
those 32 raw digest bytes, hash the previous digest followed by each
shot-local u32 frame index and that frame's actual f32 shape weight, both
little endian. The final SHA-256 is `weightDigest`. The GLB writer checks
this against the stored STEP values, excluding only the terminal hold.
This does not share a recording or approve subsequent learning.

### Local animated GLB derivative

On a completed whole shot with changing pivot or shape keys the owner can prepare
a separate `model/gltf-binary` 2.0 clip. This is not a world-space scene
or a re-synthesis. It preserves the source rig's complete embedded binary
prefix, hierarchy, materials and skin semantics. A single STEP animation
adds local glTF XYZW rotation channels for the keyed pivots. Each input is
binary32 seconds at or just before the corresponding frame, strictly less
than half a sample early. A terminal hold preserves duration. Unsupported
clock precision, all tracks stationary, incomplete source, mismatched
revision, partial repair, unprepared rig or changed consent fails closed.
Do **not** apply camera, stage placement or the support-plane correction
as joint motion. Preserve source axes, all influences, names, clip rate
and STEP interpolation when importing. No retarget, engine playback,
contact fidelity at arbitrary times or commercial suitability is asserted.

If the shot contains a sculpted rest target, preserve mesh target 0 and
the node's STEP weight track. The single weight defaults to zero in the
mesh. Sample it even for a clip without a changing rotation track. Apply
both POSITION and NORMAL deltas before skinning. Normal deltas encode
the inverse-transpose endpoint of the soft brush, not an engine relight.
Normalize after blending and after skinning. The clip receipt includes
the track offsets and endpoint delta. Check actual vertex extrema and
directions. The original mesh BIN stays unchanged.

The existing Files GLB serializer frames the document, rereads typed
channels and checks quaternion basis error. Nexus preserves the original
binary while streaming native curves, resumes at signed byte and sample
boundaries, reads back every time and unit quaternion, signs the exact
derivative and checks the chosen new Android document by digest. No
controller, private plan or learning permission travels inside the GLB.

An optional `request_asset` for that single cut uses the E04 motion shape
above. Use a new slot; reuse the E03 delivery's identity, signing key,
scope, project, engine, version, target, usage and license. The previously
issued read is **not** renewed. The owner prepares a joint clip in Director
and selects the original retained sequence. Nexus resolves the signed
E03 source and its underlying result, reopens the cut, checks the exact
model, palette, shot, clock, key evidence and completed clip, and displays
the full embedded texture for separate approval before the new paired
15-minute grant. The signed receipt includes the local curves, binary
and clock offsets, targets, pose proof digest and producing editions.
Keep these with the earlier signed source receipt. Corrections preserve
the exact technical shape and source; a new rig, timing or shot needs
a separate slot. No picture, prompts, scene, or outside assets are granted.

### Stereo depth evidence

Only the owner can select a same-project retained E03 Stereo surface in Director.
The E04 camera projects its actual observed triangles. This is separate from
moving an image matte: perspective division, UV interpolation and per-pixel
world-space depth decide which parts of the mesh and staged artwork are visible.
One rigid surface per shot. The original GLB is not embedded in a movie grant.
There is no inference of the back, collision, skin, skeleton, articulation,
canonical character, relighting or importer success.

An affected cut has projection `perspective-rigid-surface/1` and a `surface`
object. To join to a separately authorized E03 GLB receipt, match **all** of
`vertexSha256`, `indexSha256`, `pngSha256` and the exact E03 producer revision.
The private retained GLB digest and the projected GLB digest differ intentionally;
do not use one to authenticate the other. Local result IDs and filenames are
not returned. `texturePlate` is the digest of the E04 grid sample, not the PNG.
`depthWindowsDigest` commits to the ordered lowercase ASCII SHA-256 strings of
the rendered depth windows. `sampled` and `unblocked` count projected samples,
not tracking accuracy or independent visual acceptance.

Placement starts at the midpoint of the measured source bounding box, maps
(X,Y,Z) to (X,-Y,-Z), scales its diagonal to the authored span, rotates about
X, Y, Z in order, then translates to the keyed center. Endpoints on each cut are
`from` and `to` tuples [center X, center Y, center Z, span, pitch, yaw, roll].
Angles are degrees; the clock uses frame index / (shot frames - 1), or zero
for a still. Ease uses t²(3−2t), independently from the camera. With both
layers and surface present, layer order resolves ties among flat layers while
the surface depth clips farther samples. The E04 custom draft remains
unqualified, even with a previously camera-qualified edition.

### Staged E04 brief and feedback extension (v2)

Same consent actions, signature domains, canonical envelope and bounded IPC
size as the original E04 exchange. Version 1 remains available as specified.
Use `schema=asterion.control.library.e04-brief/2` for a staged take. The only
additional body fields are `assets` and `placements` arrays, both non-empty
except when a keyed camera or an explicit Motion clock uses no assets
(both empty). The
owner must previously have shared each asset through `request_asset` under
the same Control principal, project, project key, scope, engine/version,
target and usage. No project transfer, raw Content URI, local filename,
source recording, weight file, automatic read renewal or training right.
An owner must approve this use separately, then choose to produce the draft
in Director, then independently approve the delivery.

Each asset is exactly `{delivery,sha256,profile,slot,revision,license,provenance,scope}`.
Use the digest of the signed **asset envelope** for delivery, and of the
delivered file for sha256. The slot UUID, positive asset revision, profile,
license and provenance are verbatim from that asset's signed brief.
Scope is `condition-this-sequence-only`. Each delivery must appear exactly once
in assets and at least once in placements. The app joins to the signed
receipt, public response, private claim, exact producer and original output;
the E03 public SHA intentionally differs from the unredacted GLB's SHA.

Each placement has `delivery` and `kind`. Only these extra fields are allowed:

* `reference` (E01/E02): none. One global appearance reference.
* `opening` or `closing` (E01/E02): `shot` UUID. Closing requires opening.
* `drawing` (E01/E02): `shot`, `parameters={frame}`. Requires opening.
  Interior drawings appear in chronological order in placements; use each
  local zero-based frame strictly between the endpoints at most once.
  E04 uses the adjacent drawings to guide the same temporal model and
  verifies each emitted drawing **before** camera and staging. A drawing
  appears only once on the clock; the discarded tail of a shortened
  prediction never seeds a later segment. The editable receipt reports
  the source and sampled plate digests without a private filename.
* `layer` (E01/E02): `shot`, `parameters={id,role,origin,blend,ease,path,matte}`.
  UUID identity persists across cuts; roles subject/prop/environment/effect,
  origins invented/inferred/observed, blend over/screen, ease boolean. Ordered
  keys are [frame,x,y,z,height,rollDegrees,opacity] beginning at local frame 0.
  Matte is empty or an outline of normalized source [u,v] pairs.
  Optional `joint={parent,socket,pivot,bindHeight}` attaches one staged
  layer to another. Parent is its layer UUID in the same cut. Socket and
  pivot are [u,v] in the **original** parent and child art respectively,
  with [0,0] at upper left. BindHeight is the positive reference height
  of the parent; retain it through cuts. At each frame E04 solves in
  parent-first order, positioning the child's pivot at the parent's socket
  with the same depth and inheriting roll. Child height is multiplied by
  parent world height / bindHeight. Its own roll is relative, opacity is
  independent, and its free translation and depth are parked until detach.
  Stack order still decides ties. Cycles, missing parents or a tracking
  ancestry inconsistent with the placed art fail. Evidence for each hinge
  records frame count, first and last world socket and peak positional
  rounding residual, including hidden samples, before any repair mask.
  This is a planar cutout rig, not inferred anatomy, skin weights or support.

  A prop may instead carry a timed `hold={schema:"e04.planar-hold/1",
  a,b,start,end,factor}` when the signed constraints explicitly include
  `planarHold:"e04.planar-hold/1"`. Omit this constraint if no hold is
  requested. Each endpoint `a` or `b` is `{source,socket,grip}`: a distinct
  holder layer UUID in this shot, a [u,v] on its art and a [u,v] on the
  prop's art, all normalized before fitting. The inclusive zero-based
  interval solves one orientation-preserving similarity in world space
  after both holders' hinge, cue and swing motion. Two separate points at
  equal depth must be reachable at height H within [Hkey/factor,Hkey*factor],
  factor >= 1. No stretching along one axis, no perspective guess. Outside
  the interval the original free pose applies. Held props are leaves and
  cannot be camera targets. Hold evidence includes ordered source IDs,
  interval, constrained frame count, peak size factor and peak residual
  relative to span. First/last samples are [Ax,Ay,Bx,By,Z,H,cos,sin] in
  world coordinates, before occlusion or protected-frame correction.

  An optional `swing` **within the joint** adds editable follow-through.
  Its exact fields are `schema:"e04.swing/1"`, `mass:[u,v]` on the original
  child art (distinct from pivot), positive integer `periodMs`, integer
  `damping` in thousandths of critical damping (0..1000), and integer
  `limit` in degrees (1..180). The mass marker is a point chosen by the
  artist, not an anatomical or physical measurement. Each cut starts at
  rest. Socket acceleration changes angular velocity around the pivot.
  The current roll, parent and optional cue define the new equilibrium;
  a damped torsion spring advances one exact frame period with that target
  held fixed. Stops limit excursion. Hinges work in parent-first order
  even when fully hidden. Camera and compositor must agree on the entire
  tracked chain, including across depth pages. The public swing record
  carries settings, fps, frame count, peak excursion, frames reaching a
  stop and the motion digest. No private continuation state is an input
  to a signed brief or included in a public receipt. This is not mesh
  deformation, cloth collision or an assertion of physical realism.
  An optional layer `pulse={schema:"e04.cue-energy/1",cue,channel,amount,reference}`
  links one overlapping timed cue by UUID. The channel `hinge` adds a
  signed integer turn in degrees (−180..180 except zero) to the linked
  part's local roll. The channel `opacity` dims the keyed alpha in silence
  by an integer percentage (1..100). The integer `reference` (1..1000)
  is the stereo RMS in thousandths of full scale giving maximum response.
  The cue is rendered in isolation at the movie mix rate with the same
  trim, resampling, gain, optional fades and PCM16 quantization. For displayed
  sequence frame f and mix rate R, measure the half-open interval
  [ceil(fR/fps), ceil((f+1)R/fps)); samples outside the cue contribute zero.
  Response is clamp(RMS × 1000 / reference, 0..1). E04 applies this before
  the parent transform, camera tracking, depth and occlusion. Its receipt
  records active frames, peak response and SHA-256 over one unsigned
  big-endian 64-bit sum of squared stereo samples per frame, in order,
  including silence. No acoustic samples, transcript, phoneme alignment,
  acting judgement or unseen detail are supplied in those fields. A silent
  draft still computes the same drive from the exact approved cue.
* `writing` (E07): `shot`, `parameters={section}` with the one-based
  section from a **sectioned** Writing receipt. Older text-only deliveries
  are still readable but cannot be used as passage selectors. Use a new
  authorized asset slot to obtain dependency fields `writing.plan`,
  `writing.source` and `writing.sections`, including exact UTF-8 byte
  offsets, lengths, digests and completion after the approved correction.
  For shot section n the material is 1, n−1 (if positive), n with duplicates
  removed in order. The owner’s explicit shot direction still applies.
* `surface` (E03): `shot`, `parameters={id,from,to,ease}` using the rigid
  convention above. One per shot. Never select a private GLB from the client.
  Optional `keys` are ordered interior {frame,pose} pairs. Positive flags
  `plantLowPoint=true` fix the lowest measured vertex at its initial world
  position; `checkSupport=true` additionally rejects any observed triangle
  below that plane on any frame, including outside the camera. Not a rig.
* `cue` (E05/E06): `parameters={id,role,frame,start,end,gain}`. Use a UUID,
  sequence-absolute zero-based frame, [start,end) sample frames of the
  delivered WAV and gain in (0,1]. Roles score/effect/ambience for E05,
  dialogue/singing for E06. No silent trim, auto-voice or inferred sync.
  Optional `fadeInSamples` and `fadeOutSamples` are counts of **source**
  sample frames, each at least two if present and together fitting the trim.

In version 2 a shot may add `cameraKeys`, a non-empty ordered list of
{frame,pose}, using the existing seven camera numbers. Frames are unique,
zero-based and strictly inside the cut. Eased camera paths use monotone
cubic interpolation through interior keys with no channel overshoot;
linear paths remain piecewise linear. Unkeyed paths are unchanged. A shot
may add `focus`, the UUID of one exact layer placement in the same cut.
Aim X/Y then describe lead from the intersection of the eye-to-layer-center
line with the backdrop. Zero lead centers the subject. Target motion stays
authored even through occlusion. The same trajectory and target keys are
bound to every depth page and final projection. This is authored direction,
not recognition, learned tracking, physics or a qualification claim.

A version 2 shot with approved opening and closing drawings and at least
one unpinned frame may request `transport={schema:"e04.reciprocal-latent/1",
strength:1..100}` (integer percent). Include
`constraints.drawingTransport="e04.reciprocal-latent/1"` iff at least
one shot opts in. This changes conditioning before E04 temporal synthesis.
Only reciprocal visible patch matches on the acquired artwork projection
can move features. Ambiguous regions use ordinary guidance. The receipt
records the grid [width,height,time,channels], window count, cumulative
paired and moving patch counts, number of changed conditioning values
and ordered window commitment. Zero changes are possible; counts do not
describe recognized subjects, rendered pixels or independent acceptance.

Version 2 may also add `motionClock="e04.shot/1"` to the body with at least
one explicit K06 revision. With it, multiple Motion studies are permitted
only under distinct namespaces and exact independently authorized pins.
Source FPS, interval count, loop policy and transfer strength must agree.
Overlapping observed cells must agree exactly. No extra inferred motion,
implicit parent, conflicting revision or learned quality is admitted.
Finite timing is sampled against the entire shot; exactly closed observations
use their period. E04 aligns the actually emitted frames after the seam and
before drawing constraints. One- and two-frame spans have no interior to
retime. Older takes without this binding retain their prior window timing.

Start with v1 constraints. Change editable to `nexus.e04-shot-list/2` and
projection to `perspective-rigid-surface/1` if any surface is present, else
`perspective-staged-planes/1` if any layer is present, else retain the plane.
With cues, omit playCount, set format to `video/quicktime`, audio to
`sowt-stereo-max-source-or-48000`, and add `pictures=full-rgba8-png`.
The sample rate is max(48000, all source rates). Unsupported combinations
fail before approval.

The signed `asterion.control.library.e04-delivery/2` is the editable item
`E04.edit`, paired with **either** `E04.apng` **or** `E04.mov`, never
another asset or a write grant. Its media digest and byte length describe
the actual returned file. For timed movies, audio.cueSamples records the
half-open mixed sample interval for each UUID. Picture, PCM and index
digests are from the retained timed file. Shot evidence excludes locators
and private E03 hashes. Resolve editable dependencies only from separately
authorized assets. Revision feedback binds that exact media digest and
delivery; preserve the asset list, source closure, soundtrack, other cuts
and global clock, changing only the targeted shot. The original remains.

#### Private picture drafts

General Director can render and extend the first N pictures of one cut,
at that edition's actual grid. This is not a resized final clip. The same
learned windows, prior emitted frames, exact authored drawings, full-cut
camera timebase, cut seed and opening-appearance dependency are used.
The owner can review a later shot without rendering unrelated cuts. If
there is no explicit appearance source, the first learned window of the
opening is required. Every extension and full run must recheck the longest
recorded prefix of each affected shot and reproduce its RGBA, frame clock,
appearance, edition, plan and Knowledge closure. A mismatch stops publication.
Changing direction creates a separate revision. Picture drafts have no
audio, result ID, Control grant, independent qualification or learning role.
Protected edits always use the complete parent check instead.

#### Writing continuity in Director

The shared E07 document remains an original literary artifact. Its references
are not a remotely executable instruction, a canonical fact or training data.
Director resolves only approved materials in the same project and verifies
the document and selected UTF-8 section bytes. The normal E04 context route
is unchanged without this input. With it, E04 uses the actual learned
encoder on complete scalar-aligned spans, pools their ordered bands with the
owner's direction as the query, and feeds its native-construction head
section positions, completion states, chronological links and window timing.
Only the signed E04 field and decoder produce frames. Attention pooling
compresses information; it does not establish comprehension or quality.

The editable result retains the source and selected passage digests, native
context commitment, counts and exact producing edition. It does not echo
the script, private result locator or learned features. Literal storage stays
in Writing. Replacing a section or reselecting a different document revision
requires an explicit new plan; unrelated protected cuts remain byte-exact.

#### Private E08 continuity diagnostics (not a Control grant)

In Results → Review the saved cuts, an owner of a named local take can
explicitly approve checking it with the current general Identification
edition and its exact approved project Character references, including a
pinned read-only taxonomy when present. A Control brief does **not** confer
this permission. A Control-bound plan, a mixed-project roster, unavailable
edition or incompatible input is not silently observed with another setup.
This is not a sealed reviewer, training signal or approval to activate a model.

Every final APNG frame is rewrapped as its complete lossless PNG with the
same pixels and observed through the existing E08 production route. E04
does not regenerate pictures. The diagnostic distinguishes across-cut
changes from within-cut changes. Positive-logit masks and query features
are uncalibrated. For consecutive frames, maximize the sum of mask IoU
times positive feature cosine under a one-to-one assignment, divide by the
larger number of nonempty masks and leave zero-benefit edges unlinked.
Two empty frames contribute no association score. A separate adjacent
three-frame measure uses the normalized absolute second difference of
premultiplied RGBA and resets at every cut. The owner may inspect the
original pictures around a change and open that exact shot in Director.
No such value identifies a character or establishes an animation defect.

Only one prior frame descriptor stays in the E08 session. The signed
private cursor preserves observation and source hashes, not latent tensors,
labels, original artwork or the temporary PNG. After an interruption the
reader rechecks the APNG and the last observed frame before extending the
same run. No complete report until whole-take checks finish. Nothing new
is included in an editable asset package or Control receipt.

#### Protected in-shot repairs

A staged /2 `revise-shot` request may additionally include a `repair` inside
`feedback` with exactly the following integer fields: width, height of the
previous delivered pixel grid, first, until (shot-local frame range), left,
top, right, bottom (output pixel bounds), and optionally threshold (1–255).
All intervals are zero-based, first inclusive and last exclusive. The
original delivery, asset and integration digests must match as usual.
Omitting this object retains the original whole-shot correction behavior.

Only the specified rectangle during that interval can change. If threshold
is present, the acquired E04 edit-localization head observes each exact
original frame under the new direction. Round sigmoid × 255 to nearest;
scores below the threshold are additionally protected. This can never
expand the owner's scope. All protected RGBA bytes are copied from the
parent and checked before lossless output readback. A stale parent, an
empty permitted set, zero protected pixels or a no-op correction is not
a new delivery. Keep the previous revision and narrow or change the brief.

The shot repair receipt commits to the pre-lock proposal, the binary edit
mask in row-major frame order (0 or 1 per pixel), ordered protected bytes,
the optional probability samples, and counts of editable, changed and
protected pixels. Projected visibility and gap statistics for such a cut
are **before** protection; use actual media for final visual judgement.
No automatic acceptance, requalification or learning follows.

### Targeted Voice correction and editable Sound reopening

The existing signed asset-brief replacement may include
`feedback.voiceEdit: {"phrase":2,"policy":"replace-one-keep-original-pauses/1"}`
for E06 only. The phrase ordinal is one-based in the exact prior delivery.
The owner opens the mapped private workspace, chooses an exact compatible
retained replacement recording and phrase, and keeps a separate local edit.
Nexus requires the original general edition, project, Knowledge and sample
layout. When the owner returns to select a result for disclosure, Nexus
verifies the prior delivery again and checks actual PCM intervals, including
all pauses and every unselected phrase. A different duration moves later
phrases without modifying their samples. A failed match grants no access.
The replacement recording remains private; the receipt and approved final
WAV use the existing temporary Control access decision. No training grant,
engine import, or independent acceptance flows from this request.

E05 private feedback can reopen the verified previous ordered score
alternatives and exact tempo/bar layout in an empty local draft. It does not
restore the prior private seed or implicitly select Knowledge; a new rendering
is not presumed to match unaffected audio. A targeted Sound edit with a
byte-preservation guarantee is not advertised by this route.

For E07 a replacement may instead specify
`feedback.writingEdit: {"section":2,"policy":"replace-one-keep-other-passages/1"}`.
Nexus opens the exact prior project's retained document and its original
general edition. It starts from the effective literal passages, including
earlier corrections, not a regenerated first draft. The owner may refine
the requested wording; the signed section ordinal is fixed and carrying
changes into other sections is not offered on this route. The output is a new
draft. Before granting access, Nexus verifies the exact prior delivery,
unchanged producer and Knowledge, and compares all unselected UTF-8 ranges
by bytes and per-section digests. The same split-by-section revision is
available to the local owner from an exact retained Writing result. It does
not transfer the previous draft's editorial acceptance or establish quality.

For E05, `feedback.soundEdit: {"section":2,"policy":"replace-one-keep-score-clock/1"}`
requests a single score-section correction. The owner can select two retained
general arrangements from the same project, producer, Knowledge, tempo and
bar layout. The chosen sections must have identical measured PCM counts;
different rounded boundaries are not silently stretched. Nexus copies the
selected donor interval, preserves the rest of the WAV and its clock, and
checks both unchanged byte ranges and the replacement's PCM digest before
disclosure. This is a hard splice. The owner should listen across the joins;
neither musical blending nor quality acceptance is claimed. The ordinary
Sound A/B comparison also exposes this private edit, without granting access
to Control.

E01 and E02 may include `feedback.imageEdit` with `policy` set to
`replace-rect-keep-outside-rgba/1` and integer `left`, `top`, `right`,
and `bottom` pixel edges (right and bottom exclusive). The private Canvas
opens the earlier image with those coordinates, leaving the revision text
editable. The approval screen independently reopens both retained PNGs and
requires a real pixel change inside the requested rectangle, exact straight
RGBA outside it, and native provenance naming the earlier encoded source.
An edited image that fails any check cannot be disclosed under that request.
This is edit-scope proof, not art review, engine qualification, or learning.

## Independently prepared personal-understanding proposals

Nexus prepares optional questions from actual contradictory rated examples and
actual repeated deliberate interactions even when Control is absent. The
existing signed preference provider exposes `asterion.control.preference.v1.calibration_agenda`
and `asterion.control.preference.v1.usage_agenda`. Use the usual
`asterion.control.preference/1` request schema; `limit` is a transport page,
not a preparation limit. Calibration returns scope-grouped proposals and an
optional `next` cursor (domain, term, context). A continuation must pin the
returned `knowledgeAuthority` and `revision` as `expectedAuthority` and
`expectedRevision`. An empty proposal page can still have a continuation.

Usage proposals identify the exact retained source SHA, scope, observed event
time, and measured engagement; no appreciation is established merely by a
proposal. Record actual presentation, dismissal or skip with
`asterion.control.preference.v1.usage_receipt` using the returned authority,
SHA, revision and observed time. Existing calibration receipts remain
separate. Neither receipt is an owner vote. Actual confirmed answers use the
existing consumption-purpose, comparison, feature-rating or proposition
commands with their exact scope, event and authority fencing. Nexus does
not initiate dialogue or require a reply to continue its own work.
