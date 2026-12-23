# SM8850 phone-native readiness qualification — 2026-12-08

**Pre-product diagnostics only.** Owner-operated Samsung SM-S948B, Qualcomm SM8850, Android 17/API 37; Adreno 840 + Hexagon V81. The user explicitly authorized publishing the qualification package. No Asterion/Nexus production build, training, migration, corpus read, product execution, external runner, or final acceptance is authorized by this package.

Controlling architecture: Asterion_Master_Computational_Architecture_Checkpoint_19_Final.md, SHA-256 42c47ae74ee097d78acc11ea1df98fc6637c768477fa0d8eccc6cf2e06e742b8; Annex A, O01–O08, subsequent phone-native owner clarifications. The normative source and decisions remain authoritative. This package is independent evidence and proposed integration work, not an amendment to the specification.

## Contents
- [Measured results](evidence/measurements.json): machine-readable transcription of owner-pasted Termux and diagnostic APK outputs, including timestamps, timing windows, numerical checks, failures and limitations; no invented raw logs.
- [Qualification findings and runtime integration requirements](INTEGRATION.md): source-grounded correction checklist and acceptance boundary.
- [Reproduction and dependencies](REPRODUCE.md): exact successful setup path, SDK versions, checksums, failed paths, commands and device-specific constraints.
- [Post-source operational preparation](POST_SOURCE.md): native dependency, memory, knowledge/competence, Nexus and staged qualification plan.
- [Probe provenance](PROVENANCE.md): exact preserved script Git blob IDs and SHA-256; successful and failed versions are intentionally kept.
- probes/: six byte-identical diagnostic scripts, including unsuccessful cooperative pipeline V1 and original NPU packaging script; the successful standalone path is documented.
- evidence/geekbench/: four sanitized exports with all 120 original workload records, timing arrays, rates, accuracy and fallback fields. Public Geekbench result links retained. Unique UUIDs, opaque original checksum, system metrics and absolute runtime clock removed because this repository is public; these are not byte-identical originals.

## Key results
| Diagnostic | Result |
|---|---|
| Phone-native Clang, Vulkan, Java 25, APK packaging | Passed for standalone probes |
| Ordinary Vulkan FP32 1024-square matrix forward/dX/dW + AdamW | Passed; 840 steps/60.06 s |
| Static-layout FP32 cooperative matrices + AdamW | Passed; 6721 steps/60.01 s (~8x complete synthetic step speedup) |
| Android-declared FastRPC, explicit QAIRT HTP-only FP16 matrix graphs | Passed 6/6 (256 and 1024 square; forward, dX, dW) |
| Sustained NPU independent FP16 graphs | 11985 cycles/90.007 s, 857.85 equivalent GFLOP/s |
| Sustained GPU independent FP32 graphs + optimizer | 6744 steps/60 s, ~724.13 equivalent matrix GFLOP/s |
| Concurrent NPU/GPU | 90.003 s overlap; ~909.21 + 702.2 = 1611.4 equivalent mixed-precision matrix GFLOP/s |
| Sampled numerical comparisons | All reported checks passed; GPU optimizer full-vector check passed |
| Multi-hour thermals, true product workload throughput, NPU optimizer, shared-buffer interoperability, full convergence | Unqualified |

A matrix cycle is NOT an image, an actual model training step, or a full acquisition pass. The NPU and GPU timed three separate matmul graphs each; the GPU also executed an AdamW dispatch. Their aggregate is a measure of overlapping independent computation, not a fused or dependency-connected training graph. Do not equate Geekbench score or synthetic TFLOP/s with training throughput.

## Repository snapshots
Shared base: b8b7ff2f50d851f56fc0aaafa3aaecdc05037504. Current workstream heads observed during handoff:
- WP03–05 production: 369daf0224bceacf3691ca0736147f456a804e54
- WP04 geometry/motion: 8e2fbb706efe483859ddbbd8c640124a7e01fd89
- WP07 intelligence: a853da20065d964d1fc837156758d0eb2d83e86d
- WP08 native completion: 45dd55285a1f2aaa826ff1aaf682ed3f8675efe4
- Nexus source review: Azrazieliz/AsterionNexus@d3be825e065941acfbf7b91d18f1d0afd3dc1469.

These are snapshots, not claims that the respective work packages are closed. Reconcile current heads after source completion. The qualification branch contains no changes to active workstream branches or product source. No licensed SDK libraries, APKs, keys, Nexus originals, credentials or user account identifiers are distributed.

## Owner decision
Initial acquisition may be one complete library pass, followed later by targeted learning using owner-provided sources. Multiple complete passes are optional, not a requirement. Selective acquisition must preserve the controlling specification's competence and evaluation obligations, and must not redefine them by convenience.
