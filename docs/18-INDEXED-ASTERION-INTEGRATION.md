# Indexed Asterion packages in Nexus

Nexus uses the shared native Android workspace pinned at `.asterion` revision `ef4d350f87ed89ec4398055b79c9cc019daed04a`, the revision selected by Astra's reader branch. Import validates the staged file before moving it into the original registry. An indexed package opens with read authority on the selected URI. The native workspace owns local document creation, verified snapshot export, editing copies, and explicitly invoked computation. The v0.1 reader remains available for existing files.

A package digest identifies a revision. Publisher authentication also requires a trusted key pinned independently of the delivered file. The native runtime supports Ed25519 verification, exact dependency pins, bounded execution, checked updates and rollback. Nexus opens packages without a component-compute grant. A package's filename, contents or self-declared key grant no authority over the Nexus catalogue, accounts or queues.

## Comparative evidence

`python3 scripts/benchmark_asterion_nexus.py` uses the pinned Python implementation of the same v2 store and checks equal outputs before timing. Numbers below are one Linux x86-64 run on Python 3.12.16. Time is the median of 120 to 2,000 warm repetitions. Peak allocation measures Python allocations during one operation. Android native time, total RSS, energy and model inference are outside this measurement.

| Workload | Existing representation | Indexed package | Result |
| --- | --- | --- | --- |
| Open an adaptive procedure with current and previous versions | 201 bytes, 5.4 µs, 4,739 peak bytes | 16,384 bytes, 163.6 µs, 6,723 peak bytes | Both return the same procedure. The indexed version preserves an independently readable descendant after rollback. Use the existing store for individual runtime recipes. |
| Verify and decode the shipped record set of 1,623 series | 271,471 raw bytes, 40,601 bytes deflated, 1.92 ms, 1,527,266 peak bytes | 57,344 bytes, 2.66 ms, 1,527,506 peak bytes | The package is smaller than the standalone uncompressed resource. The existing compressed asset is smaller still. Preserve the active catalogue and use packages when a portable pinned revision is needed. |
| Eight identical validation decisions | 0.33 µs, 112 peak bytes | 669.50 µs, 16,360 peak bytes | The interpreter checks signatures and produces receipts. Keep this kind of predicate in the native execution path. |

## Component boundaries

| Candidate | Compatible package role | Implementation decision and qualification |
| --- | --- | --- |
| Automation workflow and checkpoints | A signed revision can express deterministic policy and typed inputs. Host effects require independently granted capabilities. | WorkManager still owns durable execution, interruption, recovery, storage changes and Android quotas. The measured pure decisions do not justify substituting an interpreter for per-image dispatch. |
| Provider discovery and adaptation | A future knowledge profile can carry typed procedure data, tests and revision ancestry. | Existing discovery validates source-specific requests and originals and retains its previous procedure. Validate candidate files on the same origin before activation and measure network requests and coverage with changed publishers. The current storage comparison supports keeping the existing hot path. |
| Recognition, classification and Fusion | The model profile supports declared tensors, graph bindings and pinned intermediate evidence for its supported operations. | Keep the trained WD-ViT classifier, deployed ONNX contracts and native evidence handling. Neither the bounded graph nor the pure decision benchmark establishes equivalent inference accuracy, memory use or accelerator access. |
| Taxonomy, semantic mappings and organization | Pinned knowledge objects and relations can express stable taxonomy IDs, source revisions and mapping decisions. | Preserve authoritative Fusion SQLite data, ratings and reviewed mappings. The record-set comparison supports portable archives and compact revision exchange. Applying an imported mapping still requires the existing owner's review and authority. |
| Search, matching and indexing | A signed policy may carry deterministic ranking expressions and vocabulary. | Maintain native SQLite indexes and source-scoped network queries. The package schema has no equivalent of the live library search index. Embedding and ranking quality require separate measurements on the owner's catalogue. |
| Model processing configuration | Typed model metadata and resource ranges can package compatible inputs, shapes and model-specific conditioning. | Keep current installed artifact and backend declarations. A production-size model comparison needs the same verified weights, held-out samples and measured device backend. |
| Review and decisions | A pinned document can present evidence and explicitly invoke a pure checker. | Keep the existing review inbox and durable corrections in Nexus. Opening evidence carries no permission to alter an existing review event. |
| Media processing and assembly | A package can retain a proposed timeline, source pins and deterministic checks alongside its evidence. | Keep the native media parser, muxer, encoder, WorkManager ledger and readback. Full cut parity requires representative episodes with known boundaries. |
| Shared and independently updated capabilities | The shared runtime opens and executes explicitly selected, compatible packages independently of the APK's release. | Nexus and Astra reuse the same pinned runtime. Authorizing an independently distributed Nexus automation component still needs an owner-approved publisher key, exact package dependencies and equivalent results on current Android. |

The Android acceptance test imports an official v2 package through the original registry, opens it through the scoped content URI, verifies that component compute is disabled by default, and invokes an exported deterministic operator through the native runtime. [Shared runtime qualification](https://github.com/Azrazieliz/.asterion/actions/runs/47343438767)
