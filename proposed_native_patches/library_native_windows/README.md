# Library learning, native implementation proposal

This proposal targets `Azrazieliz/.asterion` at `d6c1a8a137ec8083833874dce36d94831122c11f`. It is stored for review in Nexus; it is not applied to the Files repository or vendor pin, compiled, or shipped.

## Patch 01: bounded parameter evidence in the existing optimizer

The existing authenticated optimizer already supports one long, immutable acquisition recipe, one stable sample-bank identity, bounded windows, real weights, and exact AdamW moments. But each parameter retained an explicit array of every original it learned from. Reusing the window API unchanged would still grow the checkpoint in proportion to originals times parameters.

This patch adds a private, opt-in mode to the existing native acquisition slice. The usual routes keep the explicit arrays and prior wire behavior. For an authenticated Library slice, every actual parameter update folds the corresponding original digest, objective, parameter identity, update count, and previous commitment into a constant-size chain. The scope digest is separate from original evidence. The mode cannot receive inherited weights, focus overrides, response transfer, or paired experiments, and cannot resume under another scope or downgrade to the usual lineage path. The exact ordered original and sample identities still belong to the independently authenticated consumed-page record; the compact parameter commitment is not an evidence list, qualification, or grant.

An unrun regression exercises 4,097 distinct original digests, exact batch-boundary independence, steady receipt size, and rejection of changed scope, parameter, or update count.

## Adapter boundary

The next tranche must verify the owner-signed immutable roster, exact Merkle membership for each original, the app-signed prepared byte digest and length, the exact previous receipt (or a witnessed genesis), and the storage allowance. Only then may it construct this private slice, pass the next contiguous ordinals to `acquire_windowed`, and verify and return the actual native optimizer/consumption receipt. Staged native spans do not mark progress; the application must revalidate current authorization and witness the exact receipt atomically. Until then this patch does not expose a Java/JNI API or enable Library learning.
