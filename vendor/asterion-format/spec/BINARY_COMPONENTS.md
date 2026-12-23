# Native typed binary components

This is an additive reusable computational interface. All four file profiles
share it; no artistic schema is imposed on an ordinary file. Existing
`wasm/i32-v1` and `wasm/packed-json-v1` components remain supported.

## Immutable binary objects

A `core:binary` object has an ordinary address, authority, revision and typed
relationships. Its value has the following fields:

| Field | Contract |
| --- | --- |
| `version` | `1` |
| `resource` | Local immutable resource identity |
| `offset` | Byte offset, default zero |
| `byteLength` | Exact span extent |
| `sha256` | SHA-256 of exactly that span |
| `interface` | Nonempty semantic interface identifier |
| `contract` | Structured contract preserved without textual flattening |

`binaryDescribe` resolves a qualified address through the root's declared
imports. It validates the descriptor and resource bounds without executing code
or asserting that the complete span digest has been verified. `binaryVerify`
streams the span, verifies every underlying resource chunk and its complete
declared digest. The public Rust `BinarySpan` offers the same pinned descriptor,
streamed `range`, and `verify` operations to compatible hosts and components.

The optional recognized contract
`{"schema":"array/1","dtype":"f32le","shape":[131072,3],"layout":"row-major"}`
has checked dimensions, multiplication, alignment and exact byte length.
Supported encodings are signed/unsigned 8-, 16-, 32- and 64-bit integers,
FP16/BF16/FP32/FP64, little endian where applicable. Empty arrays are representable.
This checks storage layout, not whether arbitrary floating-point values are
valid for a particular numerical algorithm. Other structured contracts remain
opaque and are explicitly identified as such. Matching their contract exactly
does not establish their scientific or artistic validity.

## `wasm/buffers-v1`

The ordinary `component:wasm` declaration pins its resource, SHA-256, compatible
backend, export, input/output types, `compute.wasm` capability, memory and fuel.
The binary ABI additionally declares maps `binaryInputs` and `binaryOutputs`.
Each named port has an `interface` and complete `contract`; an optional
`maxBytes` bounds a variable-size opaque port. A binary input is also declared
as a record input. Other inputs retain the canonical core value types.

The trusted host explicitly binds a binary input as
`{"binary":"Character/Positions"}`. The selected root must have direct access
to that exact independent source. This passes only the chosen verified span;
the component receives no package handle, path, arbitrary lookup operation or
transitive import authority. Its own code resource retains its independent
package revision. Interface and structured-contract mismatches fail before the
component's production export is called.

The module exports one linear memory named `memory`, an allocator
`asterion_alloc(i32 byteLength) -> i32 offset`, and the declared production
export `(i32 requestOffset, i32 requestLength) -> i64`. Every allocator call
consumes the same cancellable fuel grant as the production call. The host checks
allocation bounds and rejects overlapping live input or request allocations.
There are no imports, WASI functions or module start routine.

Input payloads are copied into sandbox memory in verified chunks. Request
metadata is canonical JSON with this shape:

```json
{
  "version": 1,
  "values": {"strength": 50},
  "buffers": {
    "positions": {
      "offset": 65536,
      "byteLength": 1572864,
      "interface": "geometry.position/f32-v1",
      "contract": {
        "schema": "array/1",
        "dtype": "f32le",
        "shape": [131072, 3],
        "layout": "row-major"
      }
    }
  }
}
```

The formatted example is explanatory; actual metadata uses the normal canonical
encoding. The binary payload is never encoded as JSON numbers, hex or base64.
The returned i64 packs the response metadata offset in its upper 32 bits and
length in its lower 32 bits. The canonical response has exactly `version`,
`value`, and `buffers`. `value` obeys the declared output type. Every buffer
repeats the declared interface and complete contract plus its memory `offset`
and `byteLength`. Unknown/missing output ports, invalid extents, budget failures,
or output overlap with another output or its metadata are rejected. An output
may reuse a copied input allocation for an in-place operation; the immutable
source package is unaffected. Actual outputs are copied in bounded windows
before the sandbox is released.

Nonempty legacy expression `requires`/`ensures` declarations are explicitly
unsupported by this ABI and fail closed. Use separately pinned applicable
evaluators through the knowledge composition contract; no condition is silently
ignored. A successful component receipt proves the recorded execution and
integrity checks, not the correctness or quality of arbitrary authored code.

## Materialization and independent inspection

`componentMaterialize` is a host request with `expected`, a new result `id`,
component `address`, `inputs`, and optional `executionBudget`. It requires both
a writable current root and an explicit `compute.wasm` grant. It cannot be
invoked as an ambient privileged operation by a component or expression.

After computation, the runtime creates fixed `core:binary` objects named
`Id.Output.Port` with new immutable resources and a fixed `component:result`.
One SQLite compare-and-swap transaction commits all outputs and the receipt.
The receipt records exact code/object/source revision pins, verified input
digests and contracts, computed output digests and contracts, fuel, transport,
selected budgets and the original root revision. Corruption, invalid output,
cancellation, collisions or stale revisions leave the current head unchanged.
Reopening uses the normal package reader and does not require the original
external source paths. Independent source files and their authority are retained.

`componentDescribe` inspects ABI/backend support, declared requirements, the
host grant and exceeded budgets without loading code or implying code-integrity
verification, execution, reconstruction or visual qualification.

## Host resource budgets

`executionBudget` may be supplied by a trusted host to core `run` and binary
materialization. It is not a document self-grant. Unknown fields and values
outside the supported host profile fail closed.

| Field | Default | Supported host ceiling |
| --- | ---: | ---: |
| `maxSteps` | 10,000 | 10,000,000 |
| `maxValueBytes` | 8 MiB cumulative canonical intermediate bytes | 256 MiB |
| `maxDepth` | 96 | 192 |
| `wasm.memoryBytes` | 64 MiB | 256 MiB |
| `wasm.moduleBytes` | 4 MiB | 64 MiB |
| `wasm.fuel` | 10,000,000 | 1,000,000,000 |
| `wasm.metadataBytes` | 1 MiB | 32 MiB |
| `wasm.inputBytes` | 32 MiB total | 256 MiB |
| `wasm.outputBytes` | 32 MiB total | 256 MiB |

Declared component memory/fuel must fit the host grant. The storage envelope may
contain assets larger than these execution bounds and remains inspectable.
Sandbox memory, compiled-module overhead, copied outputs and transfer buffers
are separate allocations: these figures are logical limits, not a measured
physical-RSS guarantee or process-isolation certification. This ABI uses one
bounded materialization per invocation; it does not claim arbitrary out-of-core
algorithm execution or a GPU backend.

`Environment::run_export_budget` enables explicit invocation of a directly
imported exported evaluator with a host-selected core budget. The defining
package retains its own scoped reads/calls. Root-only `run` stays root-only;
an undeclared imported helper does not become an externally callable evaluator.

## Verified regression scope

`cargo test --locked --manifest-path native/Cargo.toml --test binary_components
--test native` executes a 1,572,864-byte FP32 vertex-attribute operation in the
actual native Wasm interpreter, verifies every computed output byte against an
independent calculation, persists/reopens the result, and checks source
preservation. It also exercises malformed extents/shape overflow/alignment,
allocator aliasing, output overlap, corrupted input digests, absent grants,
host budgets, stale revisions, cancellation and scoped exported evaluators.
The preexisting scalar/JSON component and native regression suite is retained.
These are functional transport and computational tests. They do not qualify
character identity, a style, a theme, Mutation intelligence or visual quality.
