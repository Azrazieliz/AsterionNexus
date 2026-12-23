# Supplemental static reconciliation — 2026-12-08, 18:21 CET snapshot

Owner-authorized evidence update only. No product source modified, no dependency resolution, installation, product execution, tests, builds, migration, corpus access or training. No changes to the active implementation branches. The standalone probe evidence in this directory remains distinct from integrated product acceptance.

## Inspected heads
| Workstream | Commit |
|---|---|
| Shared | b8b7ff2f50d851f56fc0aaafa3aaecdc05037504 |
| WP03–05 production | 369daf0224bceacf3691ca0736147f456a804e54 |
| WP04 geometry/motion | 8adfaea31ac64e7354ed183e7dcec63c9dd2af96 |
| WP07 intelligence | ace0328908abcbba40f016ed3664ac08e603c5d2 |
| WP08 native completion | e69622b945d1930486b1977ac6427875a7f0fc81 |

These are immutable inspection snapshots, not current-head guarantees or WP closure determinations.

## Preserved source inventory
- [Native dependency snapshot](evidence/native-dependency-snapshot.json): all five observed Cargo.toml declaration sets, existing Cargo.lock package names, versions, registry sources, recorded checksums, dependency lists, root lock entries and missing root dependencies. Each lock contains 208 package records. This is a static inventory, not verified resolution, verified package contents, a license audit or a final lock.
- [Acceleration source reconciliation](evidence/acceleration-source-reconciliation.json): exact blob IDs and sizes of nine relevant native files at each of the five observed heads. Identical blob IDs establish identical content across heads, not functional equivalence of complete branches.

All five root lock dependency lists omit the same ten declared dependencies: zstd, unicode-normalization, unicode-segmentation, fs2, cpu-time, zip, serde, num-bigint, symphonia and flacenc. WP03–05 additionally declares moxcms, which is recorded in its root lock. Do not mistake packages present transitively in the lock for valid direct-dependency closure. The existing --locked build path must be reconciled after final source integration. No final registry or license resolution is represented here.

## Accelerator integration defects still present in inspected snapshots
- All five share AndroidManifest.xml blob babf4fd71312d97fa51b3687e3aad7a0ff69b6d5 without the public FastRPC native library declarations. The standalone APK's success demonstrates a viable supported packaging approach. Verify the actual merged application manifest, rather than only the AAR manifest.
- The two inspected versions of native/src/native_acceleration.rs (shared/WP04, and WP03–05/WP07/WP08) both reject QNN non-forward routes at line 49. The two versions of native/acceleration/qnn.cpp reject non-forward requests at lines 128 and 125 respectively. The observed standalone explicit FP16 dX and dW graphs provide evidence that selected adjoint operations can run on HTP. Preserve independent exact-boundary qualification and numerical semantics; changing a guard alone is not an implementation.
- All five share tensor.comp blob 1188999a07e5427ab4b65e17640e73ca23f28dc8 and Android build.sh blob f00ec5a650c854c403f5035ba3dcca0dbcfdcab9. Both inspected driver.cpp versions create an ordinary compute pipeline, with no cooperative-matrix references found in the inspected driver/shader. The demonstrated static-layout FP32 cooperative implementation remains standalone. It must not be credited to the integrated product.
- Shared and WP04 acceleration blobs differ from those common to WP03–05/WP07/WP08. Preserve and reconcile shared host allocation, budget, cancellation, buffer ownership and validation improvements; do not overwrite newer valid mechanisms with older branch variants.
- All five share owned_training.rs and native_acquisition_storage.rs blobs recorded in the machine-readable inventory. The previously documented FP32/FP64 memory accounting and streamed-checkpoint limitations remain relevant to those exact files; no claim that a final architecture/residency audit is complete.

## Private inputs and handoff
The full original controlling file Asterion_Master_Computational_Architecture_Checkpoint_19_Final.md was re-hashed locally: 42c47ae74ee097d78acc11ea1df98fc6637c768477fa0d8eccc6cf2e06e742b8 (match). Supply that exact original privately to the controller if not already available. No summary substitutes for Annex A and binding owner clarifications. The file is not republished here.

QAIRT archive is present on the phone at /sdcard/Download/v2.50.40.260831.zip; owner-observed SHA-256 e821833cff67b0c55a413c920658cf9132a92e06309b6c26900149fd1a8809da. Monitoring needs only the public SDK source, version, runtime evidence and identity hash. Final local execution needs permitted runtime components and headers; review LICENSE.pdf before packaging or redistribution. No SDK binary/header or signing material needs to be uploaded to a conversation. Keep keys local; only public certificate fingerprints are relevant to subsequent signer-continuity verification. No private device identifiers are needed.

All six local diagnostic script SHA-256 values were checked against PROVENANCE.md and matched; bash -n passed for each. This is syntax verification and evidence provenance only.

## Handoff conclusion
The remaining source reconciliation and implementation work belongs to the authorized integration agents. Source freeze, resolved dependency closure and license review, phone-native product build/packaging/signature verification, extended realistic thermals, NPU optimizer and INT8 backward qualification, shared-buffer/fenced scheduling, product accuracy/convergence and real corpus throughput remain open. No further generic hardware probes are necessary before integrated source is available unless the owner explicitly requests them. A single initial corpus pass is permitted as the owner's preferred starting strategy; specific later sources and training remain deferred.
