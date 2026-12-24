# E05 Sound: implementation and qualification record (2026-12-24)

Independent of prior E04 operational qualification. Development branch: `dot/nexus-e03-autonomous-20261224`. Asterion Files source is included directly under `vendor/asterion-format`.

## Recoverable source checkpoints

- `6346eab43f1d1c3a1d50c818220ab1dc90bbc54d` (tree `67160e088c4400a4ae8a882992edc88e42bcfa62`): native six-role acoustic training source, original audio preparation and automatic Library Train.
- `6e1e1b448183f251bf2b02d0380dba1c8c6c1ab8` (tree `97c1b4dde86db7ad298e183cdadeb37d0f1b7cd5`): exact E05 objective, source closure retains the signed clock and topology, independently reviewed candidate reopening.
- `8d0d05513d40a22c6c2da7df8731158385980be3` (tree `40ac3ab4f3c4c779580ae5f9c6811d8f6e91f5ce`): structural Sound admission checks without enabling computation; retained original sample clock and observed metadata; exact original AAC interval editing within the Library. The latter preserves selected packets and relative timestamps, verifies the registered result, keeps the original and uses the existing cloud publication path. It follows existing packet boundaries, not arbitrary sample-level trimming of compressed data.

- Current continuation: deterministic traversal through actual original windows (no repetitions within a full traversal), followed by successive source subwindows, and coarse measured spectral bands/centroid alongside actual relative timing and envelope. Retained descriptors are observed, not a reconstruction of a musical score. The initial four passes are not proof that an entire long recording has been traversed.

## Verified engineering evidence

- Full Android Kotlin/Java source compile at the first E05 checkpoint: passed in 5m 20s. Later changed Kotlin integration classes were also compiled against the complete Android source classpath.
- Three focused native tests passed: actual nine recovered acoustic heads and all six enrolled graph roles; real signed source construction with verified closure and no publication as a learned model; exact mono source projection, explicit missing-sample mask and rejection of false observation. The source topology is stereo 48 kHz with 16,384-frame learned windows and retained 4,096-frame prefix. No original audio was generated in these tests.
- Exact Android ARM64 native cargo check passed at the current native source in 42.72 seconds.
- 17 focused JVM checks passed (including the original-audio interval parser) for acquired-head identity, publication requirements, source selection, account/capture identity and private materialization routing.

## Remaining executable acceptance

1. The actual owner Library and licensed complete Android runtime must be available to run training, verify genuine optimization and repeated incremental learning, and evaluate a trained edition on withheld originals. Source and topology admission are not sound-quality proof.
2. The current ordinary creation route still uses an approved K05 task. Complete the intended simple Knowledge-directed workflow and validate actual long and short sound production, independent effects/ambience and hybrid soundscapes, stems, editing and direct Library reopening. Do not equate section-grid support with unrestricted duration or artistic competence.
3. E06 actual vocal performance and E04 sound integration retain their independent obligations. No claim has been made that E05 can generate at the user's reference quality level.
4. Install only through the consolidated authorized release process; no interim APK was produced.

## 21:01 UTC continuation — ordinary workflow and real existing-media handling

The following source advances are additional to the 48 kHz acquisition work above:

| Source checkpoint | Implemented capability |
|---|---|
| `4e3366d7e276541733f7925f5b0883ae76ac47a2` | Indexed Library recording workspace, frame-exact integer PCM trim, level adjustment, existing-channel export, separate verified Library WAV. |
| `c52ca5bfc41efbbfc352b977ed19ce3c7a5cae83` | Native elapsed-time Sound grid and independently computed cumulative Android sample clock; effects/ambience need no artificial tempo. Supported compressed originals use the existing actual decoder. Reusable owner-authored directions can be saved and reopened without manually preparing a task document. |
| `9488df78e256c6543b8397aef30edc5f5dc1b3f3` | Direct independent K05 selection in the ordinary E05 workspace; the native Artist studio opens with the exact current Sound edition selected. Complete ordinary native WAV results are separately registered in Library and use the existing cloud publication scope. |
| `e5a196b14202b7133bf43bb6e919205b7b67fb92` | Existing Sound, Voice and selected audio can be aligned at explicit times, adjusted in level and mixed in 24-bit stereo at the highest source sample rate. The established E04 16-bit movie mix remains unchanged. |
| `9ce89a61e1139f880f624574f618f6ccb2dee0ad` | Before a sealed ordinary E05 result becomes visible, persist its pending Library delivery. Reconcile unresolved markers after startup result recovery; verify and reuse exact existing originals rather than duplicate or reindex the Library. |
| `a644b5f7084db748c7e2744540d599288d575014` | Retain actual independently emitted native master, WAV stems and FLAC artifacts as named audio files; per-artifact exact delivery recovery and playback. Reopened elapsed-time results preserve their actual clock in preview and Control asset metadata. |

Focused evidence from this continuation: eight JVM tests directly executed against the PCM and sample-clock Java implementations; five Kotlin receipt/actual-artifact tests exercised the exact isolated parser code; one isolated Rust duration-grid test exercised cumulative rounding. The full actual Android ARM64 native Rust source check passed in 3m 09s. These are structural, byte, clock and edit checks, not a listening trial or proof of a trained model. No original musical composition or audio sample was generated by this qualification work.

The actual independent K05 Artist workflow uses the existing native studio and exact source-owner cooperation grants. A retained current grant can be restored; selecting an Artist does not create a new source-owner signature. The newly acquired waveform edition must be trained and assessed using the owner's actual authorized Library and the licensed complete Android runtime. Direct output publication only retains actual artifacts: the general owned E05 producer can emit independent stems and a FLAC master, but the acquired waveform continuation head has not demonstrated separate instrument-source synthesis or source separation. Existing-channel export and aligned mixing are not claimed as learned stem isolation. E06 remains an independent executable for actual vocal production; E05 now accepts already-existing Voice takes without fabricating a vocal performance.

No interim APK was produced. Complete the Android Kotlin/Java source verification on the exact pinned Asterion dependency, then the consolidated runtime, real training and independent listening qualification before claiming completion.

## Final source qualification of this continuation

- Exact code checkpoint: remote `6fb4a84614c21e7260fd06bf55f1d04cb0065770`, tree `5c27c02d5f2bcf67f91376d1cce4e2ad6c90227d`. The pinned Asterion dependency was restored at `27bf07f996cb5c5031080c47415a1351d7e838f0`.
- Complete app Kotlin and Java source verification passed (6m 03s for the final successful invocation) after moving compiler caches from RAM-backed scratch to disk and using an in-process compiler. Supporting module and resource checks passed. No APK was built or installed.
- Nineteen focused tests passed against the **actual compiled app classes**: PCM editing, sample-clock math, elapsed-duration layout, retained Sound/Voice alignment, exact ordinary/native artifact publication receipts, generated output format binding. These subsume the isolated JVM checks above.
- Full actual Android ARM64 native Rust source check passed; isolated native duration grid test passed. Native source was unchanged after that check.

The remaining required acceptance is not established by compilation: run the real incremental Library training on a compatible licensed runtime, independently assess representative genuine outputs, verify exact Artist cooperation on actual owned editions, and confirm the normal Library/ cloud delivery including recovery after an interrupted save. The newly acquired waveform model's autonomous isolated-stem generation or single-mixture source separation is not yet demonstrated. Current work did not produce or fetch musical recordings, fabricate E06 performances, or advance to E06.

## Final layered-production continuation

- Remote `5e2cadd46e25eefeb66a2343ed4eb79001c9c637` adds the ordinary E05 layered studio: select existing authored Sound directions together, retain the exact plan, render and publish each independent layer using the actual selected edition, and retain the aligned master through the existing verified Sound mixer. Interruption resumes the exact plan and previously verified artifacts. This is separate production, not extraction of independent instruments from a mixed recording.
- Remote `8370f87f33d721f3d75c776f7d8f66ca3ab0fe8e` (tree `2a7b7220bb710f3db14caef6a722c9726d375c7d`) checks the actual signed producer contract for the native musical-score semantic role before selecting it for Artist cooperation. Accepted earlier editions can be selected explicitly without switching the current edition. This is capability discovery, not a substitute for the existing native owner permission and independent conformance witness.
- Complete Android Kotlin/Java source verification passed for the layered-production checkpoint in 5m 38s. The subsequently changed Artist compatibility and layered classes were compiled against the actual resulting app classes, Android dependencies, native Java interface and Compose compiler. All 24 focused regression tests passed together. Native source and its prior successful ARM64 source check were unchanged. No APK, device installation, real music rendering, or new training run was performed.
- Actual output quality, isolated-source model competence, full owner-specific K05 cooperation and the live Library publication round trip remain unqualified. The user's actual Library and intended runtime are necessary for the real training and independent acceptance run; a source compile or retained plan does not establish those capabilities. No E06 implementation was begun in this continuation.
