# Asterion computational packages

Asterion packages combine addressable knowledge, executable operators, assets and immutable revisions. The shared native runtime opens files offline from desktop programs, C, Java and Kotlin. The package and native scene contracts are independent of browser technologies.

**[Native SDK and host contract](spec/NATIVE.md)** · [Capability ledger](evidence/CAPABILITIES.md) · [Wire format](spec/V2.md) · [Binary examples](samples/packages)

## Corrective qualification

The December 4 corrective work adds verified binary component spans, protected
operational knowledge contracts, persisted typed applications, numerical model
architectures and existing-model interoperability, and native static textured
asset rendering. The [45-group requirement matrix](evidence/QUALIFICATION_MATRIX.json)
maps every section of the binding directive. [Current evidence](evidence/CAPABILITIES.md)
and [outstanding requirements](evidence/REMAINING_ACCEPTANCE.md) distinguish source
preservation, computational operation, reconstruction, generalization,
modification, composition and artistic quality. Complete specialist intelligence
and owner artistic acceptance remain unestablished.

- [Typed knowledge and exact replay](spec/KNOWLEDGE.md)
- [Source-faithful knowledge packaging](spec/SOURCE_KNOWLEDGE.md)
- [Verified binary component interface](spec/BINARY_COMPONENTS.md)
- [Static geometry, textures and material fidelity](spec/SCENE_ASSETS.md)
- [Numerical architectures](spec/MODEL_ARCHITECTURES.md) and [optional external models](spec/EXTERNAL_MODELS.md)

## Open a package

The desktop and Android builds of the native workflow publish runtime artifacts. The standalone reader takes a file directly. Building the desktop reader from source uses Rust, Cargo, a C compiler and CMake. For CMake 4 set CMAKE_POLICY_VERSION_MINIMUM=3.5 when compiling bundled SDL.

```sh
cargo build --release --locked --manifest-path native/Cargo.toml --features desktop
native/target/release/asterion-studio samples/packages/FieldNotes.asterion
native/target/release/asterion-studio samples/packages/Array.astk
native/target/release/asterion-studio samples/native/Phase.astk
native/target/release/asterion-studio samples/native/Transect.asterion
native/target/release/asterion-store compile samples/source/archive.ast NewArchive.astk
```

Select a document link or an object in the sidebar. Activate a computed representation, adjust its parameters or play its timeline. Left and right arrow keys step the timeline. A and D rotate a mesh. `--dep FILE` supplies an independently selected dependency. `--wasm` grants execution of a compatible sandboxed component after activation. Opening files defaults to read-only.

```sh
native/target/release/asterion-studio samples/native/Cranial.asterion --wasm \
  --dep samples/packages/ConceptMechanics.astk --dep samples/packages/Ione.astk
```

## Historical reference implementations

The JavaScript v0.1 and v0.2 oracles, Python executor and browser Studio retain their regression suites. For development, install the pinned Python dependencies and use `python -m asterion studio samples/packages/FieldNotes.asterion` to reproduce historical browser evidence.

## Computational examples

| Package | Executable operation |
|---|---|
| FieldNotes.asterion | Browse a document, filter imported station records and play embedded audio |
| Archive.astk | Execute the deeper query on a typed dataset |
| Inclusion.asterion | Check deduction, discharge an integer obligation and inspect a missing definition |
| Waves.asterion | Play an interference timeline, edit an amplitude and replay frames |
| Acoustics.astk | Resolve embedded Echo.asta with original waveform bytes and its sample-time operator |
| Ione.astk | Inspect a character identity and namespaced Astra metadata |
| Cranial.asterion | Compose two independent knowledge packages and execute a Rust-built Wasm tissue constructor |
| Projection.astmodel | Run a dense projection with initialized or fitted rank-one adapter weights |
| Evaluator.asterion and Calibration.astmodel | Generate virtual observations and replay an independently evaluated parameter revision |

```sh
python -m asterion studio samples/packages/Cranial.asterion --wasm \
  --dep samples/packages/ConceptMechanics.astk --dep samples/packages/Ione.astk
python -m asterion rpc samples/packages/Projection.astmodel \
  '{"method":"model","params":{"address":"Projection/linear","adapter":"adapter","conditioning":{"interface":"feature-pair/v1","values":[2,1]}}}'
```

Select **Construct surface** in the historical cranial study to exercise its three connection strategies. This is a component regression, not established specialist artistic capability. The rejected Mutation Laboratory, identity preservation, higher-order fusion and full production appearance remain explicit open requirements in the corrective ledger.

## Conformance and integration

```sh
node reference/conformance.mjs
node examples/kinetic-test.mjs
python -m unittest discover -s tests -v
cargo build --locked --manifest-path native/Cargo.toml
cargo test --locked --manifest-path native/Cargo.toml --features desktop
PYTHONPATH=. python tests/cross_language.py
PYTHONPATH=. python tests/large_file.py
```

Studio interaction tests use Playwright Chromium. Optional ONNX tests run the compiled graph on ONNX Runtime's CPU provider. ABI versions are pinned in each executable component. Historical specifications, the kinetic experiment, hashes and all v0.1 tests remain in the repository. The native Android reader and execution work is in [the canonical Astra integration](https://github.com/Azrazieliz/AsterionArt/pull/15).

- [Historical v0.1 format](spec/FORMAT.md)
- [Historical expression subset](spec/LANGUAGE.md)
- [Original architecture and owner authority](spec/ARCHITECTURE.md)

The [Array](samples/packages/Array.astk) fixture has an articulated, skinned hydrophone carrier. The [Cells](samples/packages/Cells.asterion) fixture computes and displays the time history of a periodic cellular automaton.

## Create and author an ordinary native document

Use the already installed runtime, not a new build or an application per document:

```sh
asterion-store new Notes.asterion Notes
asterion-studio Notes.asterion --edit
asterion-store duplicate Notes.asterion NotesCopy.asterion
```

A neutral file begins with no content. The native C/JNI host can create it directly using the `create` open option, then send revision-checked `author`, `compileAdd`, and `edit` requests. See [the document lifecycle contract](spec/NATIVE.md#neutral-document-lifecycle-additive-authoring). No browser or compiler installation is required by the end user. Additive source compilation and object transactions use the distributed runtime; this is not yet a full visual authoring environment.

The native distribution also builds the first reusable standard library, `Core.astk`. Documents use an exact library snapshot rather than duplicating runtime code. The same authoring transaction can stream embedded resources, bundle independent pinned packages, and edit eligible object values; `history`, `undo` and explicit `redo` use the existing immutable revision graph.

Android hosts can also embed the shared `DocumentEditorView` for ordinary pages, tables, structured objects and incremental checked source. The host creates or opens a writable local package through the native API and supplies its handle. Plain record tables use the same native renderer without requiring custom executable code.

## Reading and contextual authoring

The production native host now opens documents in reading mode by default. The native publication profile supports measured-font pagination, illustrated pages, linked knowledge, charts and record tables, bound editable values and activated document-defined tools. Choose Inspect (or start desktop Studio with --inspect) for technical objects and metadata. F2 toggles the desktop reading workspace. The shared Android editor includes an ordinary publication form.

### Tailored computational workspaces

A document can author a native workspace instead of a publication. The shared renderer lays out its declared sections and responsive component tree; operations bind to the same executable knowledge and transactional state exposed by the SDK. No host rebuild or web renderer is needed for a new workspace declaration. See [native workspace profile](spec/NATIVE.md) and the [remaining acceptance ledger](evidence/REMAINING_ACCEPTANCE.md) for demonstrated scope.

### Neutrality of the base file (binding owner clarification, 2026-12-04)

An empty package contains only the universal storage envelope, identity and initial revision. Its indexes and metadata are empty: no mandated object graph, page, workspace, database, model, operator, knowledge tree, or standard document template. The extension/profile expresses a principal distribution purpose, not a required content structure. A document can combine any supported content kinds or none. Its authored contents determine the structure and optional presentation entry point; no new file requires rebuilding the runtime. Neither workspace nor publication has universal precedence. An explicit authored home controls opening; if none is designated, a sole representation is selected, or multiple authored representations are offered without ranking their kinds. Optional templates and reusable libraries must be deliberately instantiated/imported, not silently installed into each file.
