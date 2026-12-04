# Remote corpus interface — issue #9 (initial implementation)

This is a portable Nexus read-only HTTPS gateway, not an Android ContentProvider,
not an Astra application, and not a deployment. It uses the already implemented
FgTeraboxClient authenticated list/filemetas/original read protocol. Provider
credentials stay in the trusted service process. No original media is stored,
uploaded, shared publicly or copied to an additional provider by this service.

## Provisioning (owner-authorized host only)

Use an existing trusted Linux/Unix machine or authorized training environment;
no paid hosting required. Python 3.11+ standard library only. Keep configuration,
credentials, TLS key and cursor secret outside Git, with owner-only permissions.
Use an existing private network/VPN and a trusted TLS certificate. Do not expose
this service directly on the public Internet. The default listen address is
127.0.0.1. Provision the provider's legitimate authorized session in a private
file, not through GitHub, CI, chat, shell history, URL, or CLI parameters.
Do not place actual credentials or library data in the repository. The account
scope is the **existing** Nexus namespace, not a new random account identity.
Verify actual canonical folder paths on the authorized host before granting them.

Create the local bearer and cursor secrets using the host's secure secret
management. Only the bearer SHA-256 belongs in the private grant configuration;
the client receives its own bearer via an authorized secure channel. Each grant
has an explicit expiration epoch and independently scoped roots, or an explicit owner-authorized account read scope. To revoke,
atomically replace the private configuration with the grant removed/revoked.
The service rereads it on requests and before releasing each original range.
Do not use the example placeholders as credentials or grant paths.

Configuration keys:
- accounts: map of existing UUID -> {credential_file, media_hosts, cookie_hosts}.
  media_hosts is an explicit operator-approved list of HTTPS origin/CDN hostnames;
  unknown hosts fail closed. cookie_hosts defaults to www.terabox.com and is
  independently limited to the existing provider's credential hosts.
- grants: [{token_sha256, expires_at, revoked, taxonomy, roots:
  [{account, path, permissions:["read","knowledge"]}]}]. Omit knowledge when
  original-only access is required. An explicit local authorize-account-read operation may extend an existing verified grant to an account-wide read scope. Ordinary root grants still cannot use "/".
- cursor_key_file: owner-only random binary secret of at least 32 bytes.
- knowledge (optional): {snapshot_id, catalogue, registry, fusion}, paths to
  the existing consistent owner-authorized read-only SQLite database set.
  Do not point at a live concurrently modified DB set and claim snapshot isolation.

Run from repository root on the authorized host:

    python3 -m remote_corpus.service --config /private/nexus-corpus.json \
      --cert /private/service.crt --key /private/service.key

The TLS client must verify the server certificate. Use POST JSON to /v1/scopes,
 /v1/list, /v1/asset, /v1/manifest, /v1/original, /v1/taxonomy. Send Authorization:
Bearer <client-specific secret> through the client secret store, not an argument
visible to unrelated processes. No provider cookie is returned. See
spec/remote-corpus.v1.json for the contract.

## Example operations (synthetic placeholders, not actual owner paths or IDs)

List approved roots with an empty JSON object. Then list with account, root,
recursive=true, media=image, limit=50. Continue with the same parameters and
next_cursor. Live mode checks the current provider page fingerprint on resume;
it does not assert global immutable provider snapshots. Indexed mode uses the
existing catalogue generation and file-set revision; rows are historical
metadata and do not prove the live original remains at that path. Unindexed
media remains accessible using live enumeration.

Fetch an asset with account and path plus the returned asset_id; an ID alone can
resolve through a unique existing registry/index binding. For unindexed assets,
retain the path hint in the selected-asset manifest. A rename may require a new
live listing/path hint; identity is account + fs_id, not filename. For reading
supply account, asset_id, path (or uniquely resolvable ID), revision, offset and
length (1 to 8 MiB). Each successful response is HTTP 206 with exact range,
revision ETag and chunk SHA-256. Resume at the next byte offset under the same
revision. Verify complete assembled content with provider MD5 and existing
verified SHA-256 when available. Missing checksum is not fabricated. A metadata
revision without checksum is not a content-verified immutable training sample.

Knowledge joins require the same account, object ID, size, checksum and (for
Fusion) modified timestamp. Existing verified remote SHA-256 is only returned
from the actual proof table. Core manual ratings require precision_overall_set,
so legacy zero defaults are not treated as explicit zero. Separate actual
ratings from raw model observations. Conflicting owner values are reviewable;
no rating or taxonomy is written by this service. Unknown fields remain null.

## Acceptance status and boundaries

The service is source implementation with synthetic tests. Real phone-off
acceptance remains **blocked** until an approved reachable host, securely
provisioned authorized provider session, exact canonical corpus roots, approved
CDN destinations and existing knowledge database set are available. The tool
session cannot provision those or verify the actual owner's files. Trusted-host publication of already available SQLite stores is implemented below;
phone-to-host knowledge replication and a live provider event journal remain incomplete. Selected knowledge and taxonomy
snapshot deltas are available as described below. Full population filters, all
metadata relations and some model/version adapters remain follow-up work. Taxonomy mapping and future Character Sheet schemas are
compatibility contracts, not writable synchronization engines. No Astra code
is changed. Do not mark RC01–RC08 complete from synthetic fixtures or a metadata
snapshot. Physical-device rejection issues #6 and #8 remain open.

## Rate limits and interruption recovery

HTTP 429 is an explicit provider constraint, not proof of missing media. The
gateway shares a conservative request-spacing/concurrency gate across provider
accounts and media hosts in a single process. It honors Retry-After (seconds
or HTTP date) and a bounded exponential fallback; it never switches accounts
or hosts to evade throttling. Deploy one gateway process per trusted host;
do not shard this gate across parallel gateways. A restart does not guarantee
provider readiness; the client retains the retry deadline separately.

Live enumeration returns already processed items and the exact continuation
cursor with state=rate_limited and retry_after_seconds if the provider
throttles during recursion. Persist the returned items and cursor together,
then wait before resuming. Never advance a cursor past an unreturned page.
Original-range requests return HTTP 429 with Retry-After and do not release
unverified bytes. Resume at the last verified offset, with the same asset ID
and revision. A fresh exact metadata lookup supplies the initial original
link; the gateway independently checks identity after each bounded read.
Neither listing nor original reads require a working metadata index.

An 8 MiB maximum range reduces request overhead for selected original media,
without server-side whole-file storage. Client-side streaming and checkpoint
helpers are described below. Synthetic tests validate the protocol, not the
owner's actual provider quota or live files.

### Training-side client

The Nexus repository includes a standard-library client, not an Astra change.
Use a private bearer file and the gateway's trusted TLS CA/certificate. Example
operations (paths are synthetic placeholders):

    python3 -m remote_corpus.client --origin https://nexus.private.example:9443 --token-file /private/client.token --ca-file /private/ca.pem scopes
    python3 -m remote_corpus.client --origin https://nexus.private.example:9443 --token-file /private/client.token --ca-file /private/ca.pem get --manifest-file /private/selected-asset.json --output /private/selected-original.png

The selected-asset JSON is an actual /v1/asset or /v1/manifest item. The Python
Client.iter_original method yields original byte chunks without retaining a
whole file or library. Client.range validates the range, length, revision
ETag and chunk SHA-256. retrieve() is optional selected-file materialization:
it writes private .nexus-part and .nexus-resume.json files, flushes each
verified prefix, saves a provider-imposed retry deadline, and resumes only
the exact same asset/revision after checking the stored prefix hash. It
does not overwrite existing output. Final provider MD5 and verified
registry SHA-256 are checked when present; a computed local SHA-256 alone
does not prove provider-side content identity. Use the same command after
an interruption, and honor the saved retry deadline. No secret is included
in the checkpoint. An existing unowned partial is preserved, not deleted.

For enumeration, persist each returned live page and its next_cursor together;
a rate-limited page may still contain useful results. Reissue page after its
retry_after_seconds with the returned cursor. Cursor expiration or changed
provider page requires explicit reconciliation, not silent skipping.

### Durable selected corpus enumeration

On the private training host, use the same command after interruption or rate
limiting (account, root, media, page limit and output must remain identical):

    python3 -m remote_corpus.enumerate --origin https://nexus.private.example:9443 --token-file /private/client.token --ca-file /private/ca.pem --account EXISTING_ACCOUNT_UUID --root AUTHORIZED_CANONICAL_ROOT --media image --output /private/selected.jsonl --max-pages 100

All paths and the account above are placeholders. The output is an opt-in
experiment manifest with exact selected source identity, path, size, revision
and known checksum, not a second recognition index. No originals are retrieved
by enumeration. The sibling private checkpoint records the committed byte
length/hash, item count, cursor and retry deadline. Each page is flushed before
its checkpoint advances. Reissuing the same command verifies the committed
prefix, discards only an uncommitted crash suffix and resumes without re-reading
committed pages. A return with done=false is not a complete manifest. Respect
retry_not_before. A changed/expired provider cursor requires reconciliation;
the client never silently starts again. No global provider snapshot is claimed.

### Selected knowledge/rating deltas

POST /v1/knowledge/changes under an existing read AND knowledge grant.
Send account and assets (up to 100 records), each with asset_id and exact source
revision from the manifest, optionally the last returned knowledge_etag.
Pin the returned knowledge_revision across a multi-batch synchronization.
This route reads the existing active catalogue and existing Fusion/registry
stores, not TeraBox; it does not consume provider requests. It returns changed
data or an unchanged receipt. A rating edit, manual clear, changed tag or
provenance change changes the per-asset fingerprint. A new snapshot alone does
not. A source_revision_changed response never substitutes media. Missing,
conflicting or out-of-scope bindings are not_available_in_authorized_snapshot;
this is not evidence that a provider file was deleted. Live original access
remains independent of this route and of indexing completeness. Snapshot
publication is still an operator provisioning requirement.

Precision owner scores are read from the persisted precision_overall_score
when precision_overall_set is true, not the legacy star field. Explicit zero,
explicit clear, automatic aesthetic stars, classifier ratings, native subject
regions and stored native tagger evidence remain separate. An unavailable
model version remains unknown; do not infer it from the model ID.

### Taxonomy deltas

POST /v1/taxonomy/changes with from_knowledge_revision, limit and the returned
next_cursor, under a separate taxonomy grant. The operator can optionally
configure previous_knowledge (up to 32 entries in the same format as knowledge)
pointing to already retained, immutable approved database sets. The service
compares canonical IDs, parent relationships, names and aliases; emits upsert
and remove records; pins both snapshot revisions in each cursor. A page may
contain zero changes but have a continuation cursor. A removed tag is a
synchronization tombstone, not permission to delete or overwrite Astra's
taxonomy. A missing historical revision returns a conflict requiring explicit
reconciliation. No duplicate recognition index or new private-media host is
introduced. Semantic mapping review is implemented below; actual approved mappings are still incomplete; trusted-host snapshot publication is described below.

### Population queries and snapshot-to-snapshot changes

POST /v1/population with account, approved root, recursive (default true),
media (all/image/video), filters and limit (up to 50). Both read and knowledge
permission must cover the entire root. Use the same filter values and the
returned next_cursor until it is null; optionally pin knowledge_revision.
The bounded scan reads up to 128 catalogue rows per page using the existing
path primary key, then applies real persisted knowledge filters. It can
return an empty page with a continuation cursor. Unknown data never matches
a positive numeric or identity filter; excluded_unknown reports missing
information encountered. Canonical IDs, not name guesses, drive tag, character,
creator and series filters. Owner rating filters use only the reconciled
actual 0–100 score, including zero; rating_status can explicitly select
unrated, unknown or conflicts. Width, height, size, duration and Fusion
indexing status are also supported when known. No provider request, original
download, or recognition index rebuild occurs.

POST /v1/population/changes with account, root, from_knowledge_revision,
recursive, media and limit. Compare the current and retained previous
approved immutable publications; both revisions are pinned in the cursor.
The feed includes changed knowledge (including rating clears), new catalogue
locations and location_removed_from_snapshot tombstones. Moves appear as a
location removal plus an upsert with the same stable asset ID when the provider
ID is unchanged. Apply changes to the location membership of the selected
snapshot, not as permission to delete media or erase previously known evidence.
An unavailable historical publication requires reconciliation. An empty page
may have a cursor. The feed compares the existing snapshot rows in bounded
pages; it is not a provider event journal and never infers live file deletion.
Live listing and original access remain independent of catalogue completeness.

### Independent semantic mapping review

An optional private mapping_store SQLite file is an append-only mapping ledger,
not a new recognition index. A trusted host operator initializes it using:

    python3 -m remote_corpus.mapping --config /private/nexus-corpus.json init

The configured database must live in an owner-only directory. Local propose
and review commands accept --request-file pointing to a private JSON request.
A proposal contains record (nexus_id/nexus_kind, astra_id/astra_kind, both
taxonomy revisions, relation, optional supersedes {mapping_id,mapping_revision})
and review_provenance {actor,reason}. Unmapped concepts have one null endpoint
and its kind null. Broader/narrower describe the Nexus concept relative to
the Astra concept. The review request contains mapping_id, expected_revision,
review_state (approved/rejected, or superseded for an existing approval),
and review_provenance. No proposal is automatically an approval.

Approval checks the actual Nexus Fusion taxonomy revision and canonical ID
and the private astra_taxonomy_manifest supplied by the actual Astra
deployment (namespace astra.art, revision, concepts [{id,kind,...}]).
The manifest is supplied externally; no Astro/Astra source or taxonomy
is changed. An unresolved proposal can be retained; it cannot be approved
without canonical evidence. Conflicting exact mappings require explicit
supersession/review. Many-to-many broader/narrower/related mappings are
supported. Superseding an approval and approving its successor is one
transaction; earlier events stay available, and reversal is a new reviewed
proposal. Provenance records the trusted host operator, not an inferred
owner decision. No mappings are fabricated or seeded from names.

POST /v1/taxonomy/mappings requires taxonomy and taxonomy_mappings grants.
Read append-only events after since_revision, with an optional cursor and
limit. A high-water revision is pinned across pages even while new proposals
are created. Apply events in ascending revision order; only latest approved
records for the intended taxonomy revisions are active. No mapping writes
are exposed remotely. No actual Astra manifest or approvals are currently
provisioned in the source repository.

### Consistent knowledge publication on an approved existing host

If the real catalogue, registry and Fusion SQLite stores are already available
on an approved private host, configure source_knowledge (the existing DB paths),
snapshot_directory (owner-only directory), knowledge_publication_file (private
pointer path), and retain_publications (0–32, default 8). Do not point at a
second recognition index. Run on that host:

    python3 -m remote_corpus.publication --config /private/nexus-corpus.json

The publisher takes SQLite read snapshots from the already consistent source
set, creates verified read-only-generation backups in the same private host
directory, checks SQLite integrity and content receipts, rejects detected
source changes, and atomically publishes a pointer to current/retained prior
generations. It does not modify the grant configuration, recognition databases,
or originals, nor delete historical snapshot files. Existing local host
scheduling can invoke the same command unattended when its data is ready.
The gateway reads that pointer at request start and pins its revisions.
A missing pointer never blocks direct live original access, but knowledge
queries truthfully report unavailable data. The publisher does not establish
a phone-to-host synchronization mechanism or guarantee cross-database logical
consistency for independently changing source stores; supply an already
consistent set. No source path, database copy or receipt is uploaded to GitHub.

### Unattended machine grant lifecycle

The trusted host can initialize and renew a persistent scoped machine grant
without approving each training run. Run the local admin CLI with a private
request file, not credential values on the command line:

    python3 -m remote_corpus.grants --config /private/nexus-corpus.json create --request-file /private/grant-request.json

The request supplies token_file, roots [{account,path,permissions}],
optional taxonomy/taxonomy_mappings booleans and expires_in_seconds
(1 hour–90 days, default 30 days). Each root is explicitly selected by the
authorized operator and verified through the existing authenticated provider
directory metadata endpoint. The actual canonical directory ID is recorded.
Account-wide or implicit root selection is refused. The command writes a
private bearer file and stores only its hash, expiry and scope; bearer
plaintext is not printed. The initial authorized provider session is still
required, and actual owner roots are not guessed.

The same local administrator can run rotate with a private request containing
grant_id, token_file, expires_in_seconds and optional grace_seconds (0–3600).
A stable machine grant preserves cursor authorization across a credential
rotation with unchanged scope. Both the client and provider credential files
are re-read on use. A short old-token grace permits delivery of the new token;
revoke immediately disables the entire grant, including grace credentials.
Use the local host's existing secure secret distribution if the client is
on another machine, and existing scheduling for renewal. The CLI has no
remote write endpoint and never adds new folder grants during rotation.
Use this CLI rather than editing grant configuration concurrently.

The provider's ndus session is not the Nexus machine credential. The
existing provider implementation has no demonstrated unattended renewal of
an expired ndus session; a legitimately refreshed provider credential can be
installed in its private file by the existing authorized infrastructure.
An expired provider session fails explicitly. Do not bypass it. The source
repository contains no actual provider session, host or owner corpus paths.

### Canonical concept populations, original ID lookup and stored visual evidence

POST /v1/resolve takes account, root, asset_id and optional cursor. It
traverses only the explicitly granted root, in bounded provider pages, with
no index prerequisite and no local recognition copy. A match is checked
again against live file metadata. The response distinguishes resolved,
searching, rate_limited and not_found_in_live_traversal; the last is not
proof of deletion because the provider offers no global immutable snapshot.
New machine grants pin the actual directory provider ID and live reads
reject a replaced directory at the same path.

POST /v1/taxonomy/concepts and /v1/taxonomy/concepts/changes expose tag,
character, series, franchise, creator, outfit and weapon domains under the
explicit taxonomy grant. Canonical IDs, recorded aliases, lineage and
series links are not collapsed or inferred. The native counter covers only
tags/aliases; other domains pin the immutable knowledge revision. Mapping
approval uses that same revision rule. Existing sheet references contain
IDs and recorded hashes, never local sheet paths. Bounded nested arrays
carry completeness fields.

POST /v1/features takes account, asset_id, exact revision, optional cursor
and limit. This exports already stored whole-image signed-int8 max-absolute
quantized descriptors and float32 little-endian cached vectors from the
existing Fusion visual index/cache (768 components, base64). Each vector
has the existing source fingerprint, encoder SHA-256 and update time.
Subject index -2 denotes quantized search vector, -1 cached whole image,
and nonnegative indices refer to native subject regions. Invalid/stale rows
are never synthesized. There is no new inference. No full cache download.
POST /v1/relations uses the same identity and knowledge grant plus kind
duplicate/source/derivative; it returns only existing proof-bound same-account
locations in the intersection of read and knowledge roots. These are stored
relationships, not live file availability or inferred duplicates.
The original asset response now includes existing character lineage, collection
membership, fingerprint and encoder availability; source provenance is
limited to the actual verified registry record. Unknown rights, frame timing,
model versions and unavailable source provenance are not guessed.

### Native Windows host support

The same standard-library gateway, client, publisher and grant administration
run on native Windows without WSL, Docker, pywin32 or a public forwarding
service. Private files are checked against the real process user SID and
a restrictive native DACL on the opened handle; LocalSystem is permitted,
other allow principals, reparse points and hard links are rejected. POSIX
permissions remain enforced on POSIX. Windows uses a nonblocking byte lock
and same-directory write-through MoveFileEx publication, rather than pretending
directory fsync or chmod has POSIX semantics on Windows.

Initialize a new owner-only private directory (do not reuse or re-ACL an
existing directory):

    python -m remote_corpus.bootstrap --directory D:\PrivateNexusCorpus

This command creates an empty private configuration, a random cursor key
and a private snapshots directory. It does NOT provision provider sessions,
authorize any folders, publish data, expose a network listener or acquire
TLS certificates. The owner/trusted operator must separately provide an
authorized independent provider credential and existing canonical account
namespace, approved root selections, private TLS material and authorized
knowledge stores. Do not extract Android Keystore secrets, browser cookies
or print any credential. The default listener remains loopback.

### One-time independent account enrollment and RC08 live acceptance

On the approved private host, use remote_corpus.bootstrap to initialize an
owner-only directory. Supply the actual existing Nexus account UUID, an
independently authorized TeraBox credential file obtained through the approved
provider authorization procedure, and the actual owner-confirmed folder
provider IDs. Do not extract Keystore secrets, browser credentials, or
send them through GitHub. No root path or provider directory identity is
guessed. Keep the enrollment request private. Its fields are account,
credential_file, token_file, roots [{path,provider_directory_id,permissions}],
optional exact media_hosts/cookie_hosts, taxonomy, taxonomy_mappings and
expires_in_seconds.

    python -m remote_corpus.enroll --config /private/nexus-corpus.json enroll --request-file /private/enroll.json

Each selected canonical directory must match the independently authenticated
provider metadata before account configuration and a new scoped machine grant
are committed. A legitimate provider session replacement uses refresh with
account and credential_file; all active pinned root IDs must still match.
This never renews an expired provider session by bypassing authorization,
changes grant scopes, or grants account-wide access.

Use the actual client environment and a dedicated expiring acceptance grant
with read/knowledge permission to the explicitly authorized Artwork and
Cosplay roots, plus taxonomy permission. Prepare a private acceptance request:
origin, token_file, ca_file (if required), grant_id, selected (exactly two
records {collection: artwork/cosplay, account, root, path, asset_id, revision}),
denied_root {account,path}, optional max_selected_image_bytes, and optional
phone_unavailable_attestation (an actual operator observation, never inferred
from architecture). Select existing originals from real provider metadata.
At least one must have actual recorded tags and an owner rating.

    python -m remote_corpus.acceptance verify --request-file /private/rc08.json --receipt-file /private/rc08-receipt.json

The runner verifies distinct live pages, unindexed-capable stable-ID resolution,
original ranges, full selected-image checksum/size and actual encoded raster
dimensions, stored tag/rating provenance, unchanged knowledge delta, canonical
taxonomy revision and scope denial. It stores a private receipt only, not a
media mirror. A header parse is not a full image-decode test; unsupported
formats and inconsistent stored dimensions require review. Any provider
throttle/error is surfaced; no fabricated evidence.

For the dedicated acceptance grant only, the trusted host administrator uses
the existing grants revoke command with --receipt-file to create a private
revocation receipt. Add its local path as revocation_receipt_file to the
private acceptance request; use the same test credential before natural expiry:

    python -m remote_corpus.acceptance confirm-revocation --request-file /private/rc08.json --receipt-file /private/rc08-receipt.json

The result verifies actual denial after revocation, with the same credential
and origin. The RC08 receipt is complete only with the actual operator's
phone-unavailable attestation. A synthetic fixture, host initialization,
enrollment metadata check, or receipt for a different token is not live RC08
acceptance. The owner must supply the live authorized inputs; no provider
secrets, actual private paths, selected originals, or owner receipts are
committed to the source repository.

### Private inspection of selected originals

The private image inspector uses the existing gateway and read grant. Use a
local owner-private request containing `origin`, `token_file`, `grant_id`,
`account`, `asset_id`, `revision`, and optionally `ca_file` and the selected
asset's current `path` if it is unindexed. In a desktop client with Tk and
Pillow available, run:

    python -m remote_corpus.inspect_image --request-file /private/inspection.json

The viewer verifies the pinned original's range integrity and checksum before
decoding. Select **1:1** and drag to inspect full-resolution pixels. The image
stays in memory. **Tags and rating** reads the catalogue at the advertised
knowledge revision when the grant covers the selected path. The viewer reports
an unpublished snapshot and insufficient knowledge scope separately.

### Remote-original-first operational gate

The installed Nexus Android app may already have a valid TeraBox account,
while the independent Windows host has none. These are separate process and
device credential boundaries. The existing Control partner endpoint exposes
diagnostics and signed download requests, not account/session delegation.
Do not extract its Keystore data or route a credential through the command
repository. A supported provider authorization or explicit app-mediated
trusted-host delegation must provision the host once. It need not create
another TeraBox account. Padded ndus session values now match the existing
native account connector's syntax.

After the independent host account and a canonical read grant are actually
provisioned, run:

    python -m remote_corpus.first_read --config /private/nexus-corpus.json --token-file /private/machine.token --root /Art/Artworks

This gate intentionally needs no Fusion/index snapshot or ratings. It streams
one bounded checksum-bearing image from the existing provider, verifies
encoded dimensions and full checksum, and resumes at a nonzero offset.
The diagnostic emits no paths, IDs, credential or private image data.
It is a host-local provider test, not remote network/TLS or full RC08
acceptance. Repeat for the exact authorized Cosplay root only when known.

## Owner-approved account-wide original access (2026-12-03)

The owner explicitly supersedes the earlier folder-only limitation for the
already connected TeraBox account. Read/list/resolve/stream operations may cover
the entire connected account. The permission is **not** granted automatically
to every configured account, and no new provider account or public share is
created. The local trusted operator invokes authorize-account-read with the
existing grant_id, account namespace and authorization value
owner_explicit_account_read_only. Before changing the private grant, the
operation verifies login, its existing canonical account binding(s), and the
provider root listing. This does not read media or print directory contents.

The resulting account_read_scopes field is separate from folder roots.
A /v1/scopes entry with path "/" and account_wide_read=true allows live
enumeration from "/" or any folder in that same account. Read access no longer
depends on the initial folder remaining present. Explicit knowledge/taxonomy
grants do not expand. Existing credential expiry/revocation applies, and the
grant scope revision changes. Session replacement still verifies existing
canonical account bindings; if these no longer exist, independent account
verification is required.

No provider mutation is authorized by this read grant. Delete, move, rename,
overwrite, and sharing are denied. Add/upload and copy may only be implemented
and executed after a separate explicit owner approval of the concrete action;
these execution paths are currently unavailable. A client-supplied approval
flag cannot grant any write operation. No account data is modified by the
account-read extension.
