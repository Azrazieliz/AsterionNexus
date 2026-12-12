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
