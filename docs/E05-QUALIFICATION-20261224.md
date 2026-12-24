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
