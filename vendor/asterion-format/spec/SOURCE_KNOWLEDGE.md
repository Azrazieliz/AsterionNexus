# Source-preserving knowledge qualification

`native/qa/build_source_knowledge.py` builds native knowledge and asset files
from an explicitly supplied local manifest. The repository contains the generic
builder and original synthetic tests. Private source bytes, annotations,
subject names, owner ratings, and scenario manifests remain outside it.

This workflow qualifies exact storage and the operational semantics actually
implemented. It does not infer a character model, style-transfer system, theme
renderer, artistic quality score, or owner acceptance from metadata or a
successful computation. Each package includes a `core:gap`, separate A–G gate
records, and the original source authority.

## Native package contents

Every knowledge subject is independent. Its original resources are placed in
an associated `.asta` file with `core:binary` descriptors containing byte
length, SHA-256, MIME type, source label, and supplied provenance. The `.astk`
embeds that exact asset revision, so ordinary opening does not require the
private input directory or an optional model backend.

Each `knowledge:contract` declares required facets for the subject's structured
knowledge, provenance, explicit unresolved requirements, and every original
resource. Resource validation uses native span digest verification. A native
lookup returns the complete selected value. Source annotations remain
distinguishable from the original visual or textual authority.

Authored native workspaces provide the original source, structured relations,
and qualification boundaries. Image nodes use their actual source aspect ratio;
the complete original pixels remain stored. A C ABI harness records actual
native desktop and phone frames without constructing a separate browser UI.
Qualification uses separate readable gate cards. Long taxonomy contracts have
an authored page control over a lossless string projection; concatenating all
pages reproduces the complete structured contract. Pagination does not replace
or truncate the authoritative object or original source bytes.

## Full taxonomy import

The optional importer accepts an original Markdown taxonomy, an explicitly
authored overlay, and specialist registries. It preserves every complete
original leaf section, including its nested headings and constraints. The
overlay and specialist registries are retained in full with their original
source status. Internal materialization mechanisms and interaction topologies
are accessible separately and remain nonselectable.

Identity lookup and branch selection are different operations:

| Operation | Behavior |
| --- | --- |
| Exact identity | Returns the complete fixed contract, including an independently fixed legacy variant. |
| Population/name | Resolves a name within its explicitly named population. |
| Bare name | Uses the declared Character default when present; otherwise requires a unique specialist name. Ambiguous specialist homonyms require a namespace or identity. |
| Branch or alias | Resolves the source graph, applies its explicit active-identity mappings, and deduplicates the selection population. |
| Candidate sampling | Uses native seeded `random32`, integer rejection sampling, and independent draws with replacement. Each result retains its candidate correspondence. |

The builder rejects missing original-contract coverage, identity collisions,
source-name mismatch, cycles, unreachable branches, invalid active identities,
and ambiguous branch aliases. It retains the full resolution policy as a
required facet; it does not silently migrate a fixed historical contract.

These are semantic storage and selection operations. They do not establish
visual admission, realization, differentiation across artwork, or a complete
artistic methodology.

## Independent composition and replay

`native/qa/qualify_source_composition.py` consumes a separate private scenario.
It builds an independent method package, an independent evaluator package,
and a root document whose `knowledge:composition` binds every required facet.
The scenario supplies the actual relational functions, inputs, assertions,
negative cases, and authored presentation. Optional separately compiled helper
functions keep complex programs within the current parser's host limits.

The harness checks all of the following against the actual native runtime:

- Temporary application is deterministic and leaves the root unchanged.
- Required facets are retained and authoritative bindings cannot be replaced
  by ordinary application inputs.
- Independent result checks run over the actual result, and scenario-declared
  negative cases fail without committing a revision.
- The ordinary workspace's `compute.knowledge` tool returns the same complete
  execution receipt as a direct invocation with the same default seed and
  host budget.
- A persistent application creates a fixed `knowledge:result` receipt.
- A portable duplicate opens with no external source paths and passes
  `knowledgeReplay` without changing its head. The replay grant is chosen by
  harness policy, independently of any budget stored in the imported receipt.
- Independent source file revisions and complete file hashes remain unchanged.

Workspace tools currently use the ordinary host's default seed, zero. A
separately seeded direct application may legitimately produce different branch
draws; the harness compares like-for-like invocations and records both receipts.

An independent evaluator means a separately pinned executable package. It does
not imply an independent human reviewer or owner artistic approval.

## Running with private inputs

Run from the repository root with a built native executable and C ABI library:

```sh
PYTHONPATH=. python native/qa/build_source_knowledge.py \
  /absolute/private/knowledge-manifest.json /absolute/private/output \
  --runtime /absolute/runtime/asterion-store \
  --library /absolute/runtime/libasterion_store.so

PYTHONPATH=. python native/qa/qualify_source_composition.py \
  /absolute/private/scenario.json /absolute/private/output \
  --runtime /absolute/runtime/asterion-store \
  --library /absolute/runtime/libasterion_store.so

PYTHONPATH=. python -m unittest tests.test_source_knowledge -v
```

The manifest supplies `packages`. Each package supplies `id`, `title`, `domain`,
`interface`, `knowledge`, `records`, `summary`, `boundary`,
`annotationAuthority`, and `sources`. Every source supplies its local `path`,
expected `sha256`, `mime`, `label`, `role`, and provenance. The optional taxonomy
entry supplies `original`, `overlay`, and `specialists` paths. Its default
identity query is explicit.

The scenario supplies `members`, parameter names/types, a native expression,
optional helper declarations, an independent evaluator, inputs, seed, checks,
assertions, negative cases, and authored workspace objects. No source-specific
program or approval label is built into the generic harness.

Use a new output directory. Original inputs are read; generated files are
separate artifacts. The scripts reject Python `-O` because qualification checks
must run. Receipts identify the actual executable/library and Python source
hashes; they do not invent a clean release revision for a local build.

## Qualification boundaries

| Gate | Evidence this workflow can establish | Further evidence required |
| --- | --- | --- |
| A: Storage | Exact resource bytes, complete source declarations, accessible embedded revisions | Sources that were never recovered remain unresolved |
| B: Operational knowledge | Tested full-value lookup, taxonomy selection, source-specific relations and constraints | Perceptual competence and the rest of the represented knowledge |
| C: Reconstruction | Only a separately implemented and tested reconstruction mechanism | Source-faithful visual reconstruction |
| D: Generalization | Only explicitly exercised materially different applications | Held-out artistic transfer with preserved identity/style/theme |
| E: Modification | Authorized root revisions, unchanged independent sources, fixed receipts | Visual modification that preserves unrelated defining properties |
| F: Composition | Required facet retention, independent checks, explicit conflicts, replay | High-fidelity rendered fusion of the independent knowledge |
| G: Quality | Actual presentation and computational evidence, accurately scoped | Appropriate artistic sophistication and owner evaluation |

Retaining a conflict is useful operational behavior. It does not resolve the
conflict artistically, authorize weakening either source, or satisfy the
remaining reconstruction and quality gates.
