# Native Asterion corpus interoperability — partial source producer

**Status:** source implementation; not qualified. This is the actual producer
contract, not the desired final capability list. No other repository was
modified. The consumer was inspected read-only at
[`9692ff08`](https://github.com/Azrazieliz/.asterion/commit/9692ff0837343d355d1460063b1cec0bcd6eb305)
including its previous `f5a66222` corpus contract. The original selected
`asterion.asset-action.v1` contract stays available.

The machine-readable request/reply, identity, permission, error and recovery
surface is [spec/nexus-corpus-contract.v1.json](../spec/nexus-corpus-contract.v1.json).
It describes methods actually implemented on the corrective branch, including
explicitly named Nexus extensions. These extensions are **not** claimed to be
implemented in the Asterion consumer.

## Authority and operation

Use the installed Nexus package's `.corpus` content provider, pinned by the
actual package and signing certificate. Approve the specialist in the
existing partner pane, then use Collection permissions to select the exact
registry collection or TeraBox account and folder, purposes, and separately
canonical read permission. Scope is never account-wide. The content provider
authenticates actual Binder UID and installed signature on every request.
No provider credentials or original bytes are returned through JSON.

For registered byte-verified assets, request collections and begin with an
explicit `collectionId`, `verifiedOnly:true` and approved purposes. A
durable OS worker prepares immutable metadata from the existing registry and
Fusion DB read transactions, then publishes a snapshot. Page the asset and
taxonomy records. Open exact original proxy file descriptors for native
streaming, renew the retained lease, and release it. This is a materialized
metadata snapshot, not an independently editable library. The registry and
Fusion read transactions are separate existing database authorities; no
cross-database atomic capture is claimed.

For discovery before SHA-256 verification, use inventoryBegin, inventoryStatus,
inventoryPage and inventoryVerify. The existing TeraBox client recursively
lists actual directories; a page and its checkpoint commit together. Directory
enumeration is a retained observation of the provider, **not an atomic provider
snapshot**. Repeated entries, invalid scope and provider-page drift fail closed.
Transient failures can resume. Every unknown SHA stays null. Verification
rechecks the pinned original provider identity and uses the existing streaming
SHA-256/MD5 verifier without retaining an extra full original. It registers
verified originals in the existing library. A new verified snapshot exposes
them. No false SHA is supplied to satisfy the consumer schema.

For incremental changes, explicitly begin a new same-query snapshot with the
previous retained snapshot's ID as baselineSnapshotId. The changes method
streams the actual ordered asset/canonical diff. A tombstone means an entry
is absent in the new query, not that Nexus deleted its file. Current coverage
does not include a global permission-revocation history.

## Canonical writeback

A separate owner-issued, 24-hour signer-bound grant enables only additions
within existing Fusion tag families, tag renames and append-only aliases.
The existing Fusion taxonomy editor executes these effects within the same
SQLite transaction as exact revision CAS, an idempotency receipt and sanitized
approved-request provenance. Repeated identical keys return the retained
receipt. Reusing a key for different effects conflicts. Unsupported semantic
fields, ambiguous names, stale revisions and unsupported entity kinds are
not silently transformed or dropped.

Current Nexus/Core/Fusion canonical IDs and original owner records remain
authoritative. The new interface does not implement .asterion semantics,
File Creator, Knowledge execution or intelligence. Existing Fusion is retained.

## Required reconciliation

The latest inspected Asterion consumer requires full immutable corpus
capabilities, complete canonical namespace definitions and
`asterion.canonical-taxonomy-semantics/1`, strict CH identity grammar and
complete transactional canonical effects. The producer currently projects
installed records and real family order, but lacks these full namespace
definitions and semantics. Historical canonical suffixes must not be changed
to fit a consumer parser. The full capability gate intentionally remains
false: the specialist must not interpret this implementation as complete.

Remaining work includes local/SAF inventory beyond registered collections,
provider-wide stable collection revisions, complete Fusion rating/evidence
reconciliation, full character/series/entity/association/observation canonical
writeback, authority migration only after owner-approved qualification, batch
verification and durable byte-prefix resume. The earlier Nexus defects remain
independently open. There has been no Android build, live corpus access,
APK delivery or physical/cross-application acceptance in this source-only pass.

## Acceptance

The existing Android instrumentation runner now includes isolated real-SQLite
tests for cursor scope, canonical revision CAS, duplicate receipt, changed
idempotency key conflict, unsupported-operation rollback and caller isolation.
These cases are authored, not executed. Required later tests also include
actual installed two-signer authorization, revocation during open descriptors,
real TeraBox folder enumeration and range integrity, restart and interrupted
retrieval, hundreds-of-thousands-of-record paging, complete knowledge export and
all canonical effects against the actual owner-authorized device. The owner
build hold remains in force.
