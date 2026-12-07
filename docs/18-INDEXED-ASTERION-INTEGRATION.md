# Shared Asterion runtime in Nexus

**Current owner architecture (2026-12-07):** Asterion computational files and
their shared native runtime are embedded directly inside Nexus. Nexus performs
actual operations and grants resource access; Asterion performs intelligence.
Native signed Asterion Knowledge is the eventual canonical taxonomy authority,
preserving and extending the existing IDs. Legacy Fusion is a transition
source until actual migration and qualification. The existing selected-original
peer bridge is optional, not a dependency of the embedded runtime.

The Nexus gitlink pins the inspected Checkpoint 19 revision
`9692ff0837343d355d1460063b1cec0bcd6eb305`. Neutral headers dispatch to the
shared native reader with untrusted inspection separated from compute authority.
Legacy v0.1 and indexed v2 compatibility paths remain available. Neither a
self-declared publisher nor a filename grants authority over Nexus accounts,
catalogue, or jobs. The actual accelerator prerequisites include the licensed
QAIRT SDK and target-specific HTP libraries; the new pin is not a qualified APK.
The latest inspected upstream head `02654709` retains a strict remote-style
canonical contract, tracked in [issue #2](https://github.com/Azrazieliz/.asterion/issues/2).
See [current embedded corpus and migration contract](23-NATIVE-ASTERION-CORPUS-INTEROP.md).

## Historical comparative evidence (old indexed v2 pin, not Checkpoint 19)

`python3 scripts/benchmark_asterion_nexus.py` uses the pinned Python implementation of the same v2 store and checks equal outputs before timing. Numbers below are one Linux x86-64 run on Python 3.12.16. Time is the median of 120 to 2,000 warm repetitions. Peak allocation measures Python allocations during one operation. Android native time, total RSS, energy and model inference are outside this measurement.

| Workload | Existing representation | Indexed package | Result |
| --- | --- | --- | --- |
| Open an adaptive procedure with current and previous versions | 201 bytes, 5.4 µs, 4,739 peak bytes | 16,384 bytes, 163.6 µs, 6,723 peak bytes | Both return the same procedure. The indexed version preserves an independently readable descendant after rollback. Historical comparison only. |
| Verify and decode the shipped record set of 1,623 series | 271,471 raw bytes, 40,601 bytes deflated, 1.92 ms, 1,527,266 peak bytes | 57,344 bytes, 2.66 ms, 1,527,506 peak bytes | The package is smaller than the standalone uncompressed resource. The existing compressed asset is smaller still. Historical comparison only. |
| Eight identical validation decisions | 0.33 µs, 112 peak bytes | 669.50 µs, 16,360 peak bytes | The interpreter checks signatures and produces receipts. Historical comparison only. |

## Final component boundaries

| Responsibility | Final authority |
| --- | --- |
| Canonical taxonomy, knowledge, recognition, reasoning, classification and intelligent organization | Native Asterion files; exact legacy migration and native cutover required |
| Intelligent provider adaptation, workflow decisions, semantic search and computational processing | Native Asterion files |
| Actual provider requests, byte streams, media catalogue, storage, indexing of operational records, execution of authorized effects | Nexus |
| Android job lifecycle, interruption, recovery, controls and permissions | Nexus hosting the shared Asterion runtime |
| Native file-specific interfaces | Shared runtime integrated into Nexus |

The historical measurements and older shared-runtime acceptance do not establish
Checkpoint 19 equivalence or phone performance. No build or native qualification
of the current Nexus candidate has been performed.
