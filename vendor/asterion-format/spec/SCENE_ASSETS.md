# Operational glTF assets and native scene projection

Status: implemented static surface profile `native-gltf-static/1`. This is a
materialization capability, not a specialist knowledge producer, a complete
glTF implementation, or an owner quality acceptance. The source asset remains
unchanged regardless of whether this renderer supports its features.

## Representation and authority

An ordinary revision-pinned `core:binary` object carries the original GLB:

```json
{
  "id": "GLB",
  "type": "core:binary",
  "authority": "fixed",
  "refs": [],
  "value": {
    "version": 1,
    "resource": "original-scene",
    "offset": 0,
    "byteLength": 9564264,
    "sha256": "a79458c4b02d695187a952f23a63b8bf278e7bc3d316a3c2a314f2d6974181f1",
    "interface": "model/gltf-binary/2",
    "contract": {"schema": "gltf/2"}
  }
}
```

The binary interface described in [BINARY_COMPONENTS.md](BINARY_COMPONENTS.md)
also carries geometry arrays, tensors, learned components and other resources.
The glTF renderer does not require those data to become scalar expressions,
integer coordinate lists, hexadecimal text, or a lossy substitute mesh.

A package can author a separate asset descriptor:

```json
{
  "id": "Scene",
  "type": "asset:gltf",
  "authority": "fixed",
  "refs": [],
  "value": {
    "version": 1,
    "binary": "Geometry/GLB",
    "semanticBindings": [
      {
        "node": 0,
        "target": "Meaning/Surface",
        "label": "Original authored surface"
      }
    ]
  }
}
```

The defining package must directly import `Geometry` at an exact revision. The
binary and each semantic target resolve under the descriptor package's scope.
An importing workspace does not acquire general access to the descriptor's
transitive dependencies. A semantic binding can select an entire node or add a
`primitive` index to select a mesh primitive. Its resolved result includes the
target's revision, object hash, type and authored authority. The runtime does
not invent concepts from geometry or replace existing knowledge with labels.

`scene` is an optional zero-based scene index. Without it, the declared default
scene is used; a sole scene is accepted without a default. Multiple scenes
without an explicit selection produce a definition diagnostic.

This structure supports a standalone `.asta` holding the original asset, an
independent `.astk` holding semantic authority and its asset binding, and an
`.asterion` composition embedding the pinned packages. The regression fixture
uses exactly that three-package arrangement and reopens it without external
dependency files. The package profiles continue to use the same container and
execution rules.

## Native workspace and machine interface

An independently authored workspace uses the installed runtime:

```json
{
  "id": "view",
  "type": "viewport",
  "title": "Authored asset",
  "projection": "gltf",
  "source": "Meaning/Scene",
  "minHeight": 520
}
```

This projection takes an asset descriptor address. It does not accept a generic
value path, `from` result, or `live` scalar operation. It renders actual indexed
geometry and exposes native orbit and surface selection. Existing `mesh`
projections, construction workspaces, rigs and timeline behavior are unchanged.

The same session provides:

| Request | Behavior |
| --- | --- |
| `sceneDescribe` with `address` | Resolves source authority, verifies the entire binary span digest, validates the GLB and reports scene/material/geometry/texture metadata, unsupported features and selected host budgets. Supported assets are decoded under those budgets and cached. This is bounded loading, not a lightweight declaration query. |
| `sceneBudget` with optional `budget` | Selects host limits and clears decoded caches. Omission resets defaults. Unknown fields and values above host ceilings fail. Source files are not changed. |
| `scenePick` | Renders or reuses the exact view and returns the visible depth-tested primitive, triangle, original vertex indices, material and matching authored semantic bindings. |
| `requirements` | Inspects direct `asset:gltf` declarations without decoding the resource. It reports `not-evaluated`, with integrity, feature evaluation, quality and owner acceptance explicitly unclaimed. |

A pick includes `address`, the exact current root `expected` revision,
`width`, `height`, integer `x` and `y`, and `view`, the eight-character
hexadecimal representation of the current yaw's FP32 bits. Native hit actions
provide those values. Stale revision/camera selections fail. Picking changes
only transient workspace state. It creates no semantic assertions and commits
no source revision.

Accessibility actions choose pixels that actually belong to visible
primitives. Their labels use authored bindings or authored node names. They do
not pick the center of a bounding rectangle that may belong to another object.
The existing 1,024-node accessible-frame bound applies; arbitrary visible
pixels remain selectable through native gestures and the machine interface.

For source-image knowledge workspaces, `image` nodes can also declare
`aspectRatio: [width,height]` and `maxHeight`. Width and height must be integers
from 1 through 65,536. The preferred height follows available inner width and
the aspect ratio, including the 51-pixel title/padding area. It is bounded by
`minHeight` (default 84) and `maxHeight` (default 900, allowed 84–1,000). Existing
nodes without `aspectRatio` retain their previous sizing. This avoids centering
a phone-sized source image in a large fixed desktop-height panel.

## Implemented surface behavior

Parsing uses `gltf` 1.4.1 with its validated schema and accessor readers;
bitmap decoding uses `image` 0.25.9 for embedded PNG and JPEG. Both are pinned
in Cargo.lock. The glTF import feature is disabled: no parser or renderer
resolves a filesystem path, data URI, HTTP URL or other ambient resource.

The renderer preserves and operationally uses:

- Indexed or unindexed triangles, triangle strips and triangle fans; actual
  floating-point positions; sparse accessor data; shared geometry; selected
  scene/node hierarchy and transforms.
- Authored normals, tangents, texture coordinate sets and vertex colors.
  Normal transforms use the inverse transpose. Missing normals receive flat
  face normals. Missing tangents for a normal map use a local triangle UV basis;
  this is not a full MikkTSpace tangent reconstruction.
- Base color and alpha, metallic/roughness factors and texture channels,
  normal maps, ambient occlusion, emissive factors/maps, double-sided surfaces,
  alpha masking and `KHR_materials_unlit`.
- Correct color-space separation: color/emission texture RGB is decoded from
  sRGB; scalar material channels and normal maps remain linear; alpha remains
  linear. Linear and sRGB mip chains are generated separately from the same
  unchanged decoded base image.
- Clamp, repeat and mirrored repeat; nearest/bilinear sampling and glTF's mip
  selection modes, including trilinear filtering. Finite extreme UVs are
  reduced before integer pixel indexing.
- A fitted perspective camera, perspective-correct interpolation, per-pixel
  depth testing, back-face culling adjusted for mirrored node transforms, GGX
  direct-light material response and emissive contribution.

The viewer uses two fixed lights, an ambient approximation and a tone curve.
It does not reproduce an author's environment map, photographic exposure or
baked lighting. It has no image-based specular environment, cast shadows,
transparency sorting, supersampled antialiasing or path tracing. CPU rendering
and decoding are cached per session; GPU acceleration is not established by
this implementation. Original resource bytes and material declarations are
preserved even when the visible lighting is an approximation.

Skinning, morph targets, animation, alpha blending, non-surface primitives,
external image/buffer URIs and extensions other than `KHR_materials_unlit`
produce explicit unsupported-feature results. The runtime does not quietly
display a base pose, omit skin weights, discard morph targets or substitute an
opaque material while claiming support. Invalid structural data can fail
schema/integrity inspection before feature reporting. Generic object/binary
inspection and verified byte-range access remain available independently.

This profile accepts a self-contained GLB 2 envelope. It does not claim support
for separately referenced `.gltf` JSON files, compressed Draco/meshopt geometry,
KTX/Basis textures, advanced material extensions or animation authoring.
Authored node cameras are retained in the original GLB; the viewport uses its
own fitted camera. No scene edit is baked back into the source by viewing,
orbiting, picking or changing a budget.

## Budgets and defensive loading

| Host-selected field | Default | Host ceiling |
| --- | ---: | ---: |
| `resourceBytes` | 128 MiB | 512 MiB |
| `decodedBytes` | 256 MiB | 1 GiB |
| `vertices` | 1,000,000 instantiated | 8,000,000 |
| `triangles` | 2,000,000 instantiated | 16,000,000 |
| `texturePixels` | 33,554,432 source pixels | 67,108,864 |
| `fragmentWork` | 100,000,000 candidate pixel visits | 1,000,000,000 |
| `nodes` | 16,384 | 65,536 |

`decodedBytes` covers retained geometry, decoded base images and both mip
chains. Geometry allocation is preflighted with temporary index expansion as
well. Compressed source bytes, decoder temporary buffers, the bounded frame
buffers and parser metadata are separate bounded allocations; this is not a
claim that the table value equals the process's total resident memory.

A viewport has at most 4,194,304 pixels. Source texture dimensions and combined
pixel counts are checked before decode, with decoder allocation limits. All
accessor/view extents and sparse index ordering are checked. Attribute counts
are checked before allocating iterator output: a tiny source advertising
billions of sparse/default entries cannot force an unbounded allocation.
Indices outside the original vertex range fail. Graph cycles, multiple
parents, excessive traversal depth, singular transforms and nonfinite
coordinates produce diagnostics.

Only one decoded asset and one raster frame are cached at a time. Cache keys
include the pinned composition revision, address, viewport and orbit; budget
changes clear them. Cancellation is checked during resource streaming,
decoding boundaries, mip generation, scene traversal, vertex projection,
rasterization and pixel selection. Third-party parsing/codec calls themselves
are bounded by their input/allocation limits rather than asynchronously
interrupted mid-call.

These are selected host-runtime limits, not format limits and not document
self-grants. An unsupported or excessive asset still retains its original
bytes and remains available through the binary interfaces.

## Verification and independent asset evidence

`native/tests/scene_assets.rs` includes exact material pixel checks; independently
ray-traced per-pixel depth comparisons on crossing triangles; independently
ray-intersected perspective UV comparisons; PBR, normal, emission and alpha-mask
effects; byte/digest/index/extent/budget/cancellation hostility; nested source
authority and exact reopening; actual accessible semantic selection; and
independently authored desktop/phone workspace orbit controls. Unit checks also
cover linear versus sRGB filtering/mips, wrapping, inverse-transpose normals,
singular transforms and camera fitting independent of world-unit scale.

The independent materialization reference is Khronos's **Lantern**: original
model by Microsoft/sbtron (2017); the repository also credits Frank Galligan
(2018) for its Draco variant. The uncompressed GLB used here is CC0-1.0.

- Immutable repository commit: `e124e8d8d7330a5372bc2b4d00d39a4a9d7997ea`.
- [Exact GLB source](https://raw.githubusercontent.com/KhronosGroup/glTF-Sample-Assets/e124e8d8d7330a5372bc2b4d00d39a4a9d7997ea/Models/Lantern/glTF-Binary/Lantern.glb).
- [Pinned provenance and license](https://github.com/KhronosGroup/glTF-Sample-Assets/blob/e124e8d8d7330a5372bc2b4d00d39a4a9d7997ea/Models/Lantern/README.md).
- Original size: 9,564,264 bytes.
- SHA-256: `a79458c4b02d695187a952f23a63b8bf278e7bc3d316a3c2a314f2d6974181f1`.
- Parsed and rendered: 4,145 instantiated vertices, 5,394 triangles, and four
  2,048-by-2,048 source material images. These are independently authored source
  assets, not geometry invented to fit the renderer.

Run the local source and UI regressions:

```sh
cargo test --locked --manifest-path native/Cargo.toml --lib --test scene_assets --test native --test workspaces
```

Run the actual external asset qualification after downloading the exact source
and checking its SHA-256:

```sh
ASTERION_GLTF_REFERENCE=/absolute/path/Lantern.glb \
ASTERION_PRESENTATION_EVIDENCE=/absolute/path/evidence \
cargo test --locked --manifest-path native/Cargo.toml --lib --test scene_assets
```

With `ASTERION_PRESENTATION_EVIDENCE` set, the ordinary workspace test exports
`NativeAssetWorkspace.asterion`, `asset-transport-desktop.png`,
`asset-transport-phone.png` and `asset-transport-purpose.json`. That small
synthetic fixture is for device transport, embedded authority and UI regression;
it is explicitly not artistic-quality evidence.

With both environment variables set and the source named `Lantern.glb`, the
external test additionally exports `LanternWorkspace.asterion`,
`Lantern-native-asset.png`, `Lantern-native-workspace.png`,
`Lantern-native-phone.png`, `Lantern-native-orbit.png` and
`Lantern-asset-receipt.json`. The receipt contains the exact source/license pin,
budgets, decoded feature counts, actual semantic pick, frame hashes and source
package immutability result. The complete root package embeds both pinned source
packages and can be reopened without their sibling files. The viewport and its
semantic descriptions are authored data, not a model-specific host screen.

The optional external test returns without running when
`ASTERION_GLTF_REFERENCE` is absent. A generic successful test command without
that environment variable must not be reported as external-asset qualification.
Frame hashes identify the recorded host result; this does not assert pixel-bit
identity across different floating-point platforms.

This evidence establishes operational asset preservation and a concrete static
materialization capability. It does not establish that a character, art-style,
theme or concept knowledge package can produce specialist-quality new work,
that all glTF features are available, or that any output has owner approval.

## Primary technical references

- [Khronos glTF 2.0 specification](https://registry.khronos.org/glTF/specs/2.0/glTF-2.0.html), particularly accessors, mesh primitives, materials, texture sampling and GLB layout.
- [`gltf` 1.4.1 document API](https://docs.rs/gltf/1.4.1/gltf/struct.Document.html) and [accessor reader API](https://docs.rs/gltf/1.4.1/gltf/mesh/struct.Reader.html).
- [Khronos glTF physically based rendering overview](https://www.khronos.org/gltf/pbr).
