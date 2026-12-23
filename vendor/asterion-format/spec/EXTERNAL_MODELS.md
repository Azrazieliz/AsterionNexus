# Optional opaque model contracts

An existing production architecture may exceed the reference tensor graph's
operator set. `model:external` version 1 preserves it as an exact binary resource
with typed conditioning instead of silently substituting a small projection or
requiring every document to install its backend. Native inspection remains
offline and does not execute the model.

The first optional contract has `backend:onnxruntime/onnx-v1`, a `model` address
pointing to a `core:binary` with interface `onnx/model-v1` and structured contract
`{schema:onnx/1}`, and named `inputs`/`outputs`. Each port has its actual ONNX
name, semantic `interface`, `dtype` and shape. Dimensions are positive integers
or explicit symbolic identities; the adapter binds symbols consistently across
all actual input/output tensors. Model and object revisions, exact byte span and
SHA-256 are retained. The principal package convention is `.astmodel`; ordinary
containers may contain this object without installing ONNX Runtime.

`externalModelDescribe` returns the checked native descriptor and exact model
span, explicitly reporting that native reference execution is unavailable.
`verifyResources:true` streams the entire span. A portable wrapper embeds its
original unchanged model bytes. Linked execution may resolve the same exact
independent package through existing dependencies.

`binaryExport` is a host-only operation over any supported binary span. It
requires address, exact package revision (`expected`), exact SHA-256, explicit
`maxBytes` and a host-selected new local path. It verifies the complete span,
streams verified chunks into a private sibling file, synchronizes it, then
publishes without overwriting existing files. Stale pins, invalid lengths,
corruption and cancellation do not replace a destination. Documents and Wasm
components cannot grant filesystem access through this API.

## Explicit CPU adapter

`asterion.external_onnx.ExternalONNX` is an optional host adapter. It uses the
native SDK to describe and export the pinned model, independently checks the
digest, validates the real ONNX model, and compares actual ONNX Runtime port
names, shapes and precision to the native contract. The initial adapter
explicitly uses `CPUExecutionProvider` and disables fallback. No model or
provider is downloaded. Arbitrary external tensor file paths, custom operator
domains and unimplemented local functions are rejected before execution.

Conditioning must carry the exact declared semantic interface, shape and dtype,
and actual NumPy arrays of that precision. The adapter does not invent image
preprocessing, cast precision silently or normalize model outputs implicitly.
Output signatures and finite values are checked. Receipts contain source
architecture/binary pins, actual provider and version, input/output byte hashes,
timings and the classification `observed-external-backend-execution`.

All output dimensions must resolve from the actual input dimensions. After
checking the combined I/O byte grant, the adapter allocates concrete typed CPU
buffers and binds those exact shapes and addresses with ONNX Runtime I/O binding.
A data-dependent operator cannot replace a declared small output with a larger
runtime allocation before the adapter notices the mismatch. The observed output
shape, precision and buffer identity are checked again. Scalar rank is preserved
for both inputs and outputs. Receipts include the actual combined I/O bytes and
the selected model-byte, I/O-byte and thread limits.

The host sets model byte, input/output byte and CPU-thread budgets. These are
not a claim that arbitrary ONNX internal allocations are bounded. Untrusted
heavyweight external models need the host's appropriately isolated worker;
this adapter does not certify ORT as an in-process sandbox. Native ordinary
documents retain their independent execution and security contracts.

## Evidence boundaries

`native/tests/external_models.rs` qualifies native opaque-contract inspection,
large verified export, conflict/byte-budget rejection and source preservation.
`native/qa/external_onnx_qualification.py` executes a small actual standard ONNX
graph through the entire native-package/export/ORT path and checks signature,
precision and external-file rejection. It also reproduces a real
`ConstantOfShape` counterexample: symbolic metadata declares one float while
the input requests 100,000 floats. The ordinary unbound API produces 400,000
bytes; this adapter's 16-byte I/O grant binds a one-float output and rejects the
incompatible extent at the ORT output-buffer boundary. A following valid run,
rank-zero tensors and reversed output declaration order are checked as well.
These are interoperability and contract regressions, not internal-memory
isolation certification.

The separately recorded existing MobileCLIP2 vision model is a real pretrained
559-node architecture with a pinned original source file on the authorized PC.
Its direct observed ORT execution and the package-backed qualification have
separate receipts. Neither approves the model as Astra inventory, demonstrates
artistic reconstruction, nor establishes style/character conditioning fidelity.
Actual preprocessing and raw-versus-normalized output semantics must be pinned
from that model's source authority, independently from the model interface name.

Primary backend contracts: [ONNX Runtime Python API](https://onnxruntime.ai/docs/api/python/api_summary.html)
and [ONNX external data](https://onnx.ai/onnx/repo-docs/ExternalData.html).
