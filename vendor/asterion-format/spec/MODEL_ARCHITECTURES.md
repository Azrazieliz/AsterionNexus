# Portable transformer and vision graph operators

This document extends the existing version-1 `model:graph` reference profile
with `layerNorm`, `gelu`, and `conv2d`. They are reusable typed graph operations,
available to the native CPU executor, ONNX export and the optional PyTorch
autograd adapter. Neutral package storage and unsupported-object preservation
remain independent of this executable profile.

The qualification below establishes actual transformer and vision **block**
execution and reproducible optimizer continuation. It does not establish a
pretrained foundation model, diffusion pipeline, owner-approved artistic model,
or the fidelity of a character, theme or style knowledge package. Those require
their own source, model and behavioral evidence.

## Explicit operator contracts

Every edge uses the existing checked row-major tensor shape and FP32 graph value
contract. Parameters may use any supported verified stored encoding; the native
executor decodes them before applying graph operations. Trainable master tensors
retain the checkpoint profile's FP32 requirement. All attributes below are
explicit, and they participate in graph hashes and activation-cache keys.

| Operator | Inputs | Required attributes | Output and validation |
| --- | --- | --- | --- |
| `layerNorm` | Value, scale, optional bias | `axis`; positive rational `epsilon` with exactly `numerator` and `denominator` | Same shape as value. Normalize the entire suffix beginning at `axis`. Scale and optional bias must each have exactly that suffix shape. Negative axes count from the last dimension. Scalar values, out-of-range axes, zero/negative epsilon and broadcast-only affine shapes are rejected. |
| `gelu` | Value | `approximate`: `none` or `tanh` | Same shape. `none` selects the Gaussian error-function definition. `tanh` selects the published cubic tanh approximation. An omitted or unknown mode is rejected. |
| `conv2d` | Value, weight, optional bias | `groups`; two positive `strides`; two positive `dilations`; four nonnegative `pads` in top, left, bottom, right order | NCHW value; OIHW weight `[Cout, Cin/groups, Kh, Kw]`; optional bias `[Cout]`. Both input and output channel counts must divide into the stated groups. Zero-size outputs and malformed spatial extents are rejected. |

Integer attributes and rational parts must fit the existing positive safe-integer
range. Zero is also allowed for padding. All tensor dimensions are positive;
structural multiplication checks the existing exact element-count limit.
Convolution uses cross-correlation, as standard neural-network convolution
operators do: the kernel is not spatially reversed. Each output spatial dimension
is

```
floor((input + pad_begin + pad_end - (dilation * (kernel - 1) + 1)) / stride) + 1
```

There is no implicit padding policy, layout conversion, framework default
epsilon, or inferred group count. Depthwise convolution is the explicit case
`groups == Cin` with a compatible output channel count.

### Numerical precision

Native LayerNorm computes the population variance with Welford accumulation in
FP64, normalizes with the authored epsilon, applies scale and optional bias, then
converts each result to FP32. It avoids subtracting two large nearly equal second
moments. A constant normalized row produces zero before its optional affine bias.
GELU uses the established `libm` error function for `none`; its approximation mode
is never substituted silently. Convolution accumulates products and bias in FP64
and converts each output to FP32, matching the native matmul reference convention.

PyTorch uses its established LayerNorm, GELU and Conv2d implementations with the
same authored parameters. Asymmetric padding is explicitly applied before
PyTorch Conv2d. ONNX exports standard LayerNormalization version 17, Conv, and a
GELU decomposition into opset-17 arithmetic plus Erf or Tanh. Export includes the
native-validated graph hash and revision metadata. LayerNormalization uses ONNX
`stash_type=1`, so its internal statistics are FP32. Backend floating-point
rounding and fusion can differ; semantic equivalence is qualified with stated
tolerances, and is not a universal bitwise guarantee for every finite input.

The corresponding primary specifications are
[ONNX LayerNormalization](https://onnx.ai/onnx/operators/onnx__LayerNormalization.html),
[ONNX Conv](https://onnx.ai/onnx/operators/onnx__Conv.html), and
[PyTorch GELU](https://docs.pytorch.org/docs/2.15/generated/torch.nn.GELU.html).
The independent transformer reference uses
[PyTorch scaled dot-product attention](https://docs.pytorch.org/docs/2.15/generated/torch.nn.functional.scaled_dot_product_attention.html).
The numerical evidence identifies the actual installed engine versions;
documentation availability does not imply execution of another version.

### Bounds, memory and cancellation

These operations use the existing native graph preflight and host-selected
execution grants. Structural inspection does not allocate activations. Spatial
extent and index arithmetic uses wide unsigned values, including when a large
stride or padding coexists with a small tensor. Native Conv2d directly evaluates
the required kernel samples without an im2col buffer or padded input allocation.
LayerNorm retains scalar statistics, and GELU retains no auxiliary activation.
The existing liveness calculation therefore accounts for their tensor values
without an undisclosed full-size intermediate.

LayerNorm charges 12 work units per input element and GELU charges 14. These are
explicit conservative reference-profile weights, not hardware FLOP counts or
latency predictions. Conv2d charges one work unit for each output-element kernel
and input-channel sample, plus one per output element when bias is present;
padding does not reduce its preflight charge. Cancellable loops poll between
rows and at bounded intervals within long normalization/kernel loops.

The optional PyTorch adapter separately refuses a padded convolution allocation
above 256 MiB. This is an external adapter budget, not a package-format or native
convolution limit. External engine allocator overhead, training activations,
kernel workspaces and device memory remain outside the native logical liveness
receipt. CUDA execution and physical mobile execution of these new operators
are separate qualification gates.

## Executed architecture qualification

`native/qa/architecture_backend_interop.py` creates original deterministic
numerical inputs and weights locally. No external dataset, private owner corpus,
pretrained weight download or inferred approval label is used.

### Causal transformer block

The fixture has 26 actual graph nodes and 2,357 stored parameter values:

- Six positions, width 16, four attention heads, and explicit position values.
- Pre-attention LayerNorm, independent Q/K/V projections and head reshaping.
- Scaled dot-product attention with an explicit causal mask and softmax.
- Joined heads, output projection and a residual path.
- A second LayerNorm, width-32 GELU feedforward network and second residual path.

The native executor, graph-driven PyTorch adapter, ONNX Runtime CPU and an
independent PyTorch implementation using fused scaled-dot-product attention
produce equivalent outputs on three distinct generated inputs. The test checks
attention normalization and exact masked zeros. Perturbing only the last token
leaves every earlier native output unchanged, while changing that final output.

### Convolutional vision block

The fixture has 11 graph nodes and 312 stored parameter values. It executes a
strided, dilated, asymmetrically padded grouped stem; exact GELU; a dilated
depthwise convolution; tanh GELU; pointwise channel mixing; a residual path;
channel-wise LayerNorm; and spatial mean pooling. The batch contains two
four-channel 9-by-10 inputs. Both dense features and pooled embeddings are
checked against ONNX Runtime, the graph-driven PyTorch adapter and an independent
direct PyTorch implementation on three generated inputs.

### Actual training and saved-state continuation

All 16 trainable transformer parameter tensors are optimized with Adam. Position
values, attention scale and causal mask remain frozen. Four generated training
conditionings and two different held-out conditionings are pinned by digest;
targets are generated from a perturbed teacher using the independent mature
implementation. The teacher changes query, value and feedforward projection
weights as well as channel-specific biases. An explicit check verifies that its
required output change varies across inputs (maximum measured standard deviation
0.09266), so a constant output shift cannot satisfy the task. The native checkpoint independently computes both training and
holdout loss before committing each proposed checkpoint.

Twelve uninterrupted steps are compared with six steps, complete process closure,
reopening, restored Adam first/second moments and step, then six further steps.
Every trained parameter and optimizer slot matches exactly: 48 tensors. All 16
trainable tensors change, and the frozen tensors retain their exact values. A
freshly reopened trained graph is exported again and compared across all three
executors plus the independent reference, establishing post-checkpoint execution
as well as byte preservation.

## Recorded results and reproduction

The 2026-12-04 Linux CPU execution used PyTorch 2.9.1+cpu, ONNX 1.19.1, ONNX Runtime
1.23.2 and NumPy 2.2.6. Before training, the maximum absolute discrepancy across
the tested transformer outputs was 2.39e-7; across vision outputs it was 8.95e-7.
The tests allow relative error 4e-5 and absolute error 3e-6. Native independent
MSE, in millionths, improved as follows:

| Checkpoint | Training MSE | Holdout MSE |
| --- | ---: | ---: |
| Initial | 13,863 | 11,557 |
| Step 6 | 3,977 | 7,593 |
| Step 12 | 1,525 | 6,068 |

These numbers are a deterministic synthetic training qualification, not an
artistic score or evidence of useful pretrained knowledge. The machine-readable
receipt [MODEL_ARCHITECTURE_20261204.json](../evidence/MODEL_ARCHITECTURE_20261204.json)
records actual runtime/source digests, graph/data/experiment pins,
versions, tolerances and numerical discrepancies. CI regenerates that receipt.

```sh
cargo test --locked --manifest-path native/Cargo.toml --test model_architecture_ops
cargo build --locked --manifest-path native/Cargo.toml --bin asterion-store
python -m pip install numpy==2.2.6 onnx==1.19.1 onnxruntime==1.23.2
python -m pip install torch==2.9.1+cpu --index-url https://download.pytorch.org/whl/cpu
PYTHONPATH=. python native/qa/architecture_backend_interop.py \
  native/target/debug/asterion-store --report model-architectures.json
```

The native integration test additionally checks independently tabulated GELU
values, normalization across multiple suffix axes and constant rows, a
hand-computed grouped convolution with dilation/asymmetric padding, operator
attribute cache separation, malformed shape/attribute rejection, and inspection
of a graph whose convolution work exceeds the execution grant. Rejection leaves
the original package revision intact.
