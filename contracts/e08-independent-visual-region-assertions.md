# E08 independent named visual region evidence

A publisher may attach a signed envelope to its selected structured ImageObject's `subjectOf`, in the ordinary existing image publication path. This is data, never an acquisition instruction. A source must already be owned, its exact verified original and publication binding available in Nexus. No claim inferred from source tags, filename, display-name similarity, ownership, or a model prediction is evidence.

The envelope has exactly `signed`, `publicKey` (32-byte lowercase hex Ed25519), and `signature` (64-byte lowercase hex Ed25519). The signed object fields are:

- `schema`: `asterion.independent-visual-region-assertion/1`
- `issuer`: existing independently owner-enrolled E08 evaluator namespace UUID; `epoch`: nonnegative integer (current minimum epoch respected)
- `annotation`: absolute HTTPS publisher annotation URI within the actual publisher family
- `concept`: absolute HTTPS semantic identity URI, not a display label; `name`, `definition`: exact source text
- `scope`: `subject`; `observation`: `direct-independent-region-annotation`
- `originalSha256`, `originalBytes`, `extent` = [oriented height, oriented width], `bounds` = [left, top, width, height] in the exact original pixel coordinate system (specific region, not entire image)
- `positive`: explicitly asserted Boolean; false means an actual observed negative for this exact concept on this exact region. A missing assertion is not a negative.

Signing bytes are UTF-8 `asterion.independent-visual-region-assertion/1`, a single zero byte, then canonical JSON of `signed` (the existing Nexus sorted-object-key canonical encoding). A signer must already be in the independent E08 evaluator trust, not the general producer trust or canonical writer. Current source and retained publication envelopes must agree. Revoked keys, changed source, contradictory definitions, unresolved original proofs, and insufficient distinct positive/negative controls cause abstention. Trust enrollment is not performed by any source.

The native study operates on actual acquired spatial fields and the exact declared original-pixel regions. Study and held cohorts have disjoint reviewed-source groups, attributed works, decoded rasters, publishers and annotator keys across partitions, with at least two actual groups of each observed polarity in each partition. Publisher partition is fixed before model fitting; the original field may have been used by the earlier raw encoder, so this is not end-to-end unseen-encoder qualification. The acquired spatial contrast must beat its same-model whole-image control without deterioration on either held polarity, and exceed majority-chance agreement on each held polarity. When a current prior exists, its actual held regions survive; the challenger must improve at least one of the held comparisons and regress none on the same actual source regions.

Ordinary E08 outputs only named, independently sourced Review-region hypotheses outside the signed closed K07 term set. No source semantic identifier is inferred from spatial recurrence alone. No automatic filing, external preference evidence, canonical label, family membership, semantic segmentation or independent professional competence is claimed. K07 remains the canonical index; an external concept still requires an actual separately grounded family/alias/canonical association rather than a guessed family. No attestation from a publisher is a grant to fetch or delete anything else.
