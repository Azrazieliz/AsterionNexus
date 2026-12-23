# Asterion Format v0.1.0 — normative draft

**Historical v0.1 checkpoint.** Current wire profiles and implemented execution semantics are in [V2.md](V2.md). The current [capability ledger](../evidence/CAPABILITIES.md) supersedes the status statements below.

Normative words MUST, MUST NOT, SHOULD and MAY have their ordinary requirements meaning. The v0.1 core is intentionally narrower than the full platform contract. A reader must not label unsupported capabilities implemented.

## 1. Scope and profiles

Asterion is a portable computational object format. Profiles (filename convention only; manifest is authoritative): intelligence `.asterion`, knowledge `.astk`, asset `.asta`, model `.astmodel`, state `.aststate`. These names are provisional, not registered MIME types. Any profile may contain objects of any type. Pages and rich visual environments are equally legitimate; 3D is not required in irrelevant domains. No AI is required to parse, query or run supported deterministic components. Optional AI may add capabilities; it is not the core runtime. A package may hold a database, metadata/card, neural weights, executable theory, methodology, asset, or a combination.

## 2. Physical bytes (core v0.1)

All offsets are byte offsets, unsigned. Exactly:
* bytes 0–7: ASCII ASTERION
* bytes 8–11: 00 01 00 00 (major, minor, patch, flags)
* bytes 12–15: big-endian unsigned 32-bit manifest byte length N
* bytes 16..16+N-1: canonical ASCII JSON manifest
* remaining bytes: concatenated raw blocks indexed by manifest, no padding, compression or trailing bytes.

The manifest is independently readable, followed by block ranges. Production readers MUST support range access and lazy verification; the reference implementation holds a private byte copy in memory and verifies blocks on access, so it is not the large-package implementation. Raw blocks permit arbitrary bytes; zero-length blocks are allowed. Index entries are strictly ordered by lowercase SHA-256 digest; offsets must be contiguous starting at zero relative to payload. Each block hash is SHA-256 over exact raw bytes. Identical block content is deduplicated. No orphan blocks; no overlapping nonempty ranges. Package hash is SHA-256 over entire file, not a mutable path or display name. Integrity hashes are not signatures or proof of trust.

Canonical JSON: null, booleans, strings, arrays, objects and safe integers only (±(2^53−1)). No floats, negative zero encoding, NaN or Infinity. Object keys ordered by UTF-16 code units; array order retained unless a schema specifies sorting. No whitespace. Standard JSON escaping, with every code unit U+007F..U+FFFF escaped as lowercase four-digit \\uXXXX (surrogate pairs preserved); ASCII JSON string escaping is as emitted by ECMAScript JSON.stringify. UTF-8 ASCII subset only. A decoder MUST reject bytes that do not round-trip canonically, including duplicate keys. Large numerical arrays and decimals use typed binary/custom representations until a native numeric profile is defined.

## 3. Manifest

Required fields:
```json
{"id":"Example","profile":"knowledge","dependencies":[],"objects":[],"resources":[],"blocks":[],"metadata":{},"entrypoints":[],"revision":null}
```
* id: stable namespace, regex [A-Za-z][A-Za-z0-9._-]{0,127}; names are case-sensitive. No path semantics.
* profile: intelligence | knowledge | asset | model | state.
* dependencies: sorted [{id,hash}], exact whole-package digest; no self-dependency or duplicate package identity.
* objects: sorted [{id,type,hash}], local ID, type and content-block hash.
* resources: sorted [{id,hash}], resource ID and block hash.
* blocks: sorted [{hash,offset,length}].
* metadata: open canonical object, application namespaces supported.
* entrypoints: sorted local IDs of core:operator objects.
* revision: null or {parent:<whole-package SHA-256>,reason:<nonempty string>}. A revision link is provenance, not proof of authorized evolution.
Indexes are sorted by ID or digest as appropriate. Reject unknown manifest fields in this version. No mandatory unused sections. The reference caps manifest at 8 MiB, each index at 100,000 elements and JSON nesting at 96; production resource budgets shall be explicit.

## 4. Objects and authority

Each indexed object is a canonical JSON block:
```json
{"id":"Crystal","type":"core:data","value":{"scale":3},"refs":[]}
```
Type is a namespaced lower-case identifier (namespace:name). A globally addressed identity is package-id/local-id. Stable identity and immutable revision digest are separate. A typed edge is {relation,target,type}; target is a qualified ID; expected type must exactly match. Relations are directional. Higher-arity relationships are representable as addressable relationship objects with typed role edges; full n-ary ontology and type subtyping are planned. Unknown non-core types may be preserved and inspected; they MUST NOT acquire executable semantics by accident. Unknown core types fail. Core types: data, operator, gap, representation (opaque descriptor in v0.1). Application metadata and custom objects are not code.

## 5. Composition

Select one root and supply a finite set of packages. Resolve only its transitive exact dependencies. Duplicate identities, absent/mismatched hashes, cycles, unresolved typed references or type mismatch block composition. Each object may access its own package and its explicitly declared direct imports only; transitive packages do not silently become direct authorities. Root entrypoints alone are callable by external run. Source packages are immutable. Namespace collisions fail, not last-write-wins. No implicit priority, silent replacement, global flattening, model prompt or source rewriting.

Import exposes declared knowledge. Binding links typed inputs; execution constructs outputs. Semantic fusion is a domain-defined operation producing genuinely new relationships. Specialization/overlay/physical bundling are separate future operations, not aliases for import. Domain policies must preserve ownership and scope (e.g. taxonomy selection vs expression scores vs theme vs character identity). Full authority graph and conflict solvers are later capability profiles; core exact-match conflicts are hard failures.

## 6. Interoperability and persistence

A conforming package may embed arbitrary original media, SQLite, tensor formats, compiled components or application-specific metadata, but bytes alone do not confer executable compatibility. Use typed descriptors for codecs, schema, ABI, model family, expected tensor dimensions, asset semantics, provenance and capability version. Application readers preserve unknown supported data, and declare unsupported functionality. A portable standalone package embeds required dependencies; linked packages resolve verified references; hybrid packages may use both. No credentials in packages. External resources are never fetched implicitly. Core run returns a structured receipt; no writeback. Later transaction/evolution profiles MUST create new immutable revisions with explicit authorization and validation.

## 7. Conformance tiers

Core 0.1: parse/pack, canonical index, integrity, typed relation validation, pinned composition and language subset. Full runtime target (see ARCHITECTURE.md) additionally requires rich interactive representations, motion, multimedia, extensible sandboxed computation, machine parity, revision/evolution, streaming and explicit capability discovery. A core-only implementation is not full conformance. Future incompatible header versions must fail closed; compatible extension rules require explicit version negotiation. Test fixtures must include corrupted bytes, mismatched pins, conflicts, gaps, noncanonical data and repeatable execution.
