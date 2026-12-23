# Probe provenance

All six shell files were preserved byte-for-byte from conversation-generated local attachments; git blob IDs were compared against local git hash-object results, and bash -n passed. The owner compiled and executed the relevant versions on SM8850. Diagnostic runtime output was supplied by the owner as text; evidence/measurements.json is a selective, structured transcription, not a cryptographically signed raw device log.

| Script | Git blob | SHA-256 |
|---|---|---|
| asterion_phone_probe.sh | 17b80f84a5bc8de8b893b4447d5df584668fbe88 | 4e44a36a8c3c23ce70c9c1f8e632c6305c3315ff441e5d57f38da0896263d88a |
| asterion_cooperative_probe.sh | 8226c7cdd4840a882aa0db03e3341c11145966a2 | a74803f980a67641b1615823a1b52258c8f75743ceafcfb3f79dc464909fc02a |
| asterion_cooperative_probe_v2.sh | e77f7151e3fc3aa3f76e19cb437caf8c3a74e033 | fd9bb584ed76d7eb16a3d463f478e80f1c89b84b99d8e0f00be2ec408c10d1d8 |
| asterion_gpu_overlap_probe.sh | e8f9b1d9ac227741bdb31e84eefbafb483f34354 | a1db31d14398426ea4b0910873de5b5f17f2adc52d6f19ea6f81602535e80c70 |
| asterion_npu_probe_build.sh | f046ec63593163811d0c0a699a4ae3050bafccc3 | 872af513971eb985e685d893a6335e8ba8cf9d9ad9ba294abbc93abd2c82698b |
| asterion_npu_sustained_build.sh | 483afe4d71c84a4c94810f5256c1eaf272db5823 | be18fdea3e7cbfdb595239b2f9ba2e257924ffe894c09a295ecdfbb083529dac |

Geekbench AI 1.8.0 four sanitized exports contain all 30 workload records each, with their original per-workload runtime arrays, accuracy, scores, rates, adjustment and fallback. Their metadata identifies public benchmark URLs. Source originals remain in the conversation. These are user-observed diagnostic results, not product acceptance or an authorization to distribute proprietary SDK/owner data.

Device identifiers not needed for reproducibility, private filesystem/user IDs, diagnostic key material, SDK binaries/headers, original corpus, and full controlling specification were not republished. The controlling specification's hash is referenced; this branch is a qualification package, not the normative specification repository.
