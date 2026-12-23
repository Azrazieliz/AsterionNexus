# Owner direction — ecosystem-wide intelligence restructuring

**Recorded:** 2026-12-04
**Status:** owner decisions and architectural discussion handoff. This is not a completed replacement wire specification or an implementation claim.
**Previous implementation checkpoint:** `71ebaab8e023a11f48652876d5a96939db431807`.
**Active review:** [PR #1](https://github.com/Azrazieliz/.asterion/pull/1).

This record preserves the latest owner direction from the architecture discussion following the rejection of the Mutation, Artoria and Character Creation deliverables and inspection of the partial Theme Creation file. Read it alongside the earlier specifications, not as evidence that the revised architecture is already implemented. Where this record explicitly changes the intended direction, do not use an older implementation profile to override it. Preserve historic wire compatibility, source authority and useful implementation work while the replacement architecture is settled. Decisions explicitly marked open remain open.

## 1. Owner-established direction

Asterion is to become the common computational knowledge, intelligence, generation and interaction foundation of the whole Asterion ecosystem, not a document format whose primary purpose is to prepare inputs for separate AI models.

- The ordinary primary working and authoring format is `.asterion`.
- Start from one neutral base. Derive rigorous content-specific foundations from it; derive individual substantive files from those foundations.
- Content-specific foundations are common across the ecosystem. A character is not represented independently and inconsistently by each app.
- Asterion Library Engine is a shared computational engine, not merely a file catalog. Specialist engines consume relevant files simultaneously through a common semantic environment, produce resolved operational outputs, and materialization generators turn them into actual results.
- Independent files should be composable or "clipsable" without avoidable interference, ambiguous prompt handoffs, or silent loss of knowledge. They retain their identity and authority. The architecture must support intrafile and interfile consistency, conflict resolution, propagation of knowledge updates, self-improvement, evolution and multi-system unification.
- The owner intends to replace the conventional AI generators themselves, including the image-generation role of Miaomiao and Rin Flanime, writing generation, music generation and the visual-identification role of WD-ViT. This is not merely a LoRA replacement, another conditioning adapter, or a wrapper forwarding the real work to those models.
- The replacement intelligences should be genuinely generative/perceptual, independently evolving and interoperable with the same files and engine. They will probably need a distinct file type/family, to be defined. Do not treat a new suffix or the reuse of `.astmodel` as approved yet.
- The old authoritative Sheets system is to be discontinued. Character, Theme and Art Style Sheets should not be intermediary generated images from which other engines must infer authoritative knowledge. Existing sheets and reference assets remain usable evidence; human-facing sheets may be generated as optional projections of the actual knowledge.
- Reusable intelligent creation mechanisms are essential: the owner will not use ChatGPT to handcraft every individual file.
- The assistant is responsible for developing the initial type-specific derivatives. The mechanism by which they subsequently create individual files remains to be established.
- The owner authorizes substantial restructuring of the shared format and architecture. This does not authorize unrelated app changes, discarding historical evidence, or changing repository visibility.
- The native interface is part of the intelligence and operational architecture, not cosmetic presentation. Its quality, meaningful interaction and extensibility are central requirements.
- The target for a mature domain-specific intelligence is to be more effective within its actual domain than a general-purpose AI where specialized knowledge, construction, controls, consistency, speed, precision and reuse provide an advantage. This is a target, not a demonstrated superiority or guarantee.

## 2. Two intended families and three levels of derivation

Distinguish these logical roles. Their exact physical packaging, extension naming, registration and evolution contracts are open architectural questions.

| Level | Content family | Generative/perceptual intelligence family |
|---|---|---|
| Universal foundation | Neutral container, types, language, objects, semantic relationships, executable components, representations, interaction, revisions and permissions | Shares that same foundation rather than inventing incompatible storage and semantics |
| First derivatives | Canonical type-specific structures and their operational semantics: character, methodology, theme, art style, concept, taxonomy, material, universe, narrative, musical knowledge and other domains | Canonical operational intelligence types: image generation, visual identification, writing, music, spatial construction, motion, knowledge creation and other justified competencies |
| Individual instances | Artoria, Rin, Character Creation, Feminisation, Victory, Loss, and other actual owner content | Individual reusable and evolving specialist intelligences that perform the relevant tasks |

These are roles and derivation levels, not a decision to create a different filename extension for every content type. Do not impose a character or methodology schema on an empty neutral file. The base runtime remains installed once. A new individual file or a new type-specific derivative should be expressible through reusable runtime capabilities without an ordinary host rebuild. Host privileges still require appropriate authorization and implementation.

The initial derivative must be more than a blank template, JSON schema, taxonomy, gallery or list of field names. It should define the domain semantics, required and optional knowledge, appropriate representations, actual reusable behavior, creation/modification mechanisms, interoperability, invariants, uncertainty and provenance, human-facing operations and visual workspace, machine interfaces, and update/evolution rules. Individual files inherit or explicitly reference the relevant versioned foundation while possessing their own actual substantive content. The architecture discussion must settle how inheritance, specialization, composition, overrides, version upgrades and custom derivatives really work.

Prior extensions `.astk`, `.asta`, `.astmodel` and historical `.aststate` are implementation history. Do not require authoring a character/theme/style as several separate intermediate packages before it becomes usable. Existing package bytes and identities must not be casually invalidated. Decide which former profiles become internal content roles, optional interchangeable packages or migration inputs, and whether the distinct intelligence family reuses an existing suffix or receives another. `.asterion` content must still be able to embed or reference independently reusable resources, executable behaviors and appropriate model/asset representations. Neutrality of the foundation and rigor of the derivatives are compatible.

## 3. Meaning of the Library Engine

The architectural distinction to settle is between the neutral runtime, the library's shared semantic environment, the domain-specialist engines that consume/combine/resolve knowledge, and the generative or perceptual intelligences that actually construct, render, synthesize, interpret or identify results. These responsibilities may share components; their eventual boundaries must be justified rather than assumed.

A conceptual workflow is:
1. Resolve the intended task and its applicable independent files, revisions, roles and type-specific contracts.
2. Open one composed environment, preserving each source's identity, provenance, authority, protected properties and permissions.
3. Make the relevant knowledge available simultaneously to compatible engines without flattening it into text or lossy generic representations.
4. Resolve semantic and computational relationships, construct the required design/plan/structure or interpretation, and handle incompatible requirements explicitly.
5. Produce actual materialized outputs through the appropriate intelligence, rather than forwarding a prompt to a conventional external generator.
6. Retain the output, applicable operational knowledge, source pins, uncertainty, lineage and derivation so the result remains reusable across the ecosystem.
7. Make permitted updates through explicit propagation, preview, conflict handling and revision rules; retain independent sources and reproducible previous versions.

This is an architectural direction, not a finalized execution protocol. Establish typed ports, namespaces, identity resolution, capability discovery, schema/type versioning, dependency graphs, concurrency, shared vs task-local state, ownership of changes, transactional semantics, scheduling, caching, resource streaming, invalidation, circular dependencies, deterministic and nondeterministic boundaries, partial compatibility, security and loss reporting. Simultaneous consumption must not imply nondeterministic races or uncontrolled shared mutation.

Aim for lossless sharing of the relevant authority; no claim that arbitrary incompatible files can be fused perfectly. Conflicts that cannot be resolved by established authority or legitimate transformation must remain explicit rather than produce a silently invalid result. A deliberately modified property or representation conversion is different from accidental loss. Do not use blanket normalization to erase domain distinctions.

## 4. Replacement intelligence and creation mechanisms — important open design work

The owner is not asking for repeated integration or training of existing AI models. Asterion should supply actual self-evolving generative and perceptual intelligences as first-class computational packages.

Establish concrete mechanisms for perception, reasoning, representation, construction, generation, evaluation, correction, acquisition of knowledge, learning/evolution and persistent state. Distinguish:
- the intelligence that creates new individual knowledge/content files from a type-specific foundation;
- domain-specific methodologies and operational knowledge that constrain and inform production;
- the engines composing and resolving their inputs;
- the intelligence that materializes the final output or identifies/interprets observations;
- mechanisms shared across these roles.

Do not force a neural network, procedural system or any particular algorithm on a domain merely because it is familiar. Sophisticated procedural construction, mathematical systems, formal/semantic reasoning, search, geometric and material grammars, perceptual computation, learned techniques and hybrid systems are possible engineering mechanisms. Whether the owner intends to prohibit all learned/neural internals, or only dependence on conventional external AI models, must be settled rather than inferred. The replacement intelligence must not simply outsource its essential competency to the named conventional models. No mandatory external AI or cloud dependency for the common native runtime.

The discussion must establish an actual implementable theory for high-quality generation and identification, including how an intelligence bootstraps, represents difficult visual/auditory/linguistic knowledge, generates novel content, resolves ambiguity, evaluates its own results independently, gains competency and evolves algorithms without endlessly training new standalone neural models. Recognize actual resource constraints and the substantial research and engineering needed to attain competitive generative quality. No universal superiority, automatic correctness, or guaranteed convergence is asserted.

## 5. Content-specific structures to settle

Recover the complete applicable owner methodologies and existing specifications before defining the exact canonical inventory. Do not manufacture canon. The following inventory is a starting point for the architecture discussion, not an exhaustive approved catalog.

| Derivative | Required direction |
|---|---|
| Character | Actual multimodal identity: full-body and detailed canonical references, faithful 3D construction, anatomy/topology, rigging, expressions, hair, eye/face/body characteristics, independent clothing and weapons, equipment, voice pack (attributed/authorized), motion, canonical variations, relevant personality/abilities/relationships, operational generative graphs and reusable identity constraints. Source images are only evidence, not the whole package. |
| Methodology | An actual domain expert: applicable principles, operational concept understanding, construction mechanisms, visual experiments, materialization, reasoning, input resolution, evaluation, questions, interactions and evolution. Character Creation cannot be reduced to the taxonomy or roulette. |
| Concept | Operational semantic, structural, morphological, topological, chromatic, material, spatial, dynamic or abstract representations appropriate to the concept; genuine mechanisms of contribution and fusion. |
| Taxonomy | Stable identities, independent branches/leaves, namespaces, aliases, exact definitions, operational concept references, appropriate selection and relational exploration. Not an artistic generator by itself. |
| Theme | Executable visual/thematic grammar, thematic and compositional relationships, atmosphere, material/structural behavior, creative controls, visual experiments and genuine application to new productions. Theme sheets are optional representations. |
| Art style | Operational rendering grammar: line/edge, shapes/abstraction, anatomy treatment, light, shading, color, texture, detail hierarchy, material treatment, composition, visual rhythm and application to unseen content. Not merely an embedding, tags, or palette. |
| Asset and material | Rich editable geometry, textures, materials, audio, behavior, rigging, motion, construction operators, fields and other appropriate operational representations. Usually part of or referenced from an individual content file. |
| Narrative/universe and musical/auditory knowledge | Define coherent common entities, chronology, causality, canon, roles, abilities, language/voice, musical grammar, motifs, instruments and appropriate domain operations; recover existing project authority before selecting exact structures. |
| Scientific, formal, educational and other | Preserve universal extensibility beyond the artistic domain, with appropriate laws, proof/constraint mechanisms, simulations, interactive explanations and domain-specific operations. |

For every derivative, settle its purpose, exact mandatory/optional fields and object types, semantic meaning, stable identities, dimensions/units, representations, relationships and higher-order relationships, executable operations, interfaces to other derivatives and intelligence types, canonical authority, allowed derivation, constraints, uncertainty and gaps, input/output contracts, authoring mechanism, interaction/visual architecture, versioning, propagation and evolution. Define examples and failure cases. Determine common cross-domain primitives without reducing distinct domain knowledge to a common impoverished schema.

Artistic authority still matters: preserve meaningful A*B*C and higher-order fusion (rather than additive juxtaposition), macro/meso/micro architecture, material and chromatic relationships, topology and focal paths, internal coherence, irregularity, independent concept and score authority, meaningful population-wide differentiation and exact applicable creative controls. Recover the latest source refinements, not older contradictory assistant proposals. "The models are the methodologies and the methodologies are the models" reflected the rejection of prompt-based handoffs; reconcile its role with the newly distinct operational intelligence family instead of silently assuming the old neural-model architecture is still controlling.

## 6. Human interaction is operational infrastructure

The owner rejected the visual results and does not want another named theme, decorative skin, set of panels or generic screenshot. The interface must be designed as the human-accessible projection of actual computational knowledge and behavior.

- A document defines a tailored native workspace and its interaction affordances using a reusable runtime. Ordinary new files should not require recompilation.
- A beautiful, clear, ergonomic interface is required. PDF-like refers to quality, not mandatory pages. A character, theory, methodology, theme, musical structure and model need genuinely different appropriate workspaces.
- Support sophisticated 2D and 3D visual materialization where appropriate, audio/video, motion, timelines, interactive graphs, direct manipulation, semantic selection, contextual operations, synchronized representations, comparison, meaningful experiments and authoring.
- A selected character region, material, graph node, temporal state or other visual object should resolve actual semantic authority and available operations; changes update dependent representations through defined mechanisms. No fake manipulation or unrelated reference crops.
- Provide clean human-facing access with technical machine-readable structures hidden by default yet fully accessible through typed SDK operations. Both access the same authoritative state. Ordinary editing must not require navigating technical hierarchies or source code.
- Desktop and mobile interaction should adapt meaningfully; do not make phone testing part of the next development effort.
- Exact component and event architecture, layout/adaptation, navigation, scene/rendering systems, input/gesture routing, editing transactions, visual-to-semantic bindings, custom component extension, accessibility, theming, typography and native authoring must be settled explicitly. Present realistic functional workflow/interface designs in the architecture discussion, not only diagrams or visual mockups with inert controls.

Examples of expected behavior: manipulate Artoria's actual full-body construction, viewpoints, expression, pose, clothing, equipment and voice; inspect identity constraints and generate compatible identity conditioning. In Character Creation, explore actual concept materializations, interact with genuine fusion mechanisms, vary construction/materials, compare real candidate solutions, remove a primary concept and observe substantive consequences, and deliver resolved inputs to a real generation intelligence.

## 7. Consistency, knowledge updates and evolution

Preserve the established universal foundations: exact revision references, protected authority, transactional revisions, deterministic replay where appropriate, binary/resource integrity, explicit permissions, safe inspection, extensible typed components, virtual/lazy content, scalable resource access, semantic editing, inverse computation, explicit conversion losses, formal reasoning and independently evaluated evolution.

The architecture discussion must determine how local consistency and cross-file consistency are represented and maintained, how source observations differ from canon/inference/hypotheses/derived artifacts, how updates are proposed and propagated, which changes may be autonomous, which are prohibited or need owner authority, how conflicting authorities are handled and how to roll back. No silent evaluator weakening, hidden overwrite of original knowledge, invented canon or claim of aesthetic quality from arbitrary scores. Self-improvement includes representations, algorithms, theories, operations, interfaces and specialist competencies, not only scalar tuning. New discoveries and external evidence must retain provenance and uncertainty.

## 8. Ecosystem responsibilities and development boundaries

The shared architecture should serve Astra Art, Sound, Writer and 3D Foundry, Nexus, Control, and relevant NoWorld and other projects. Different domains consume the same authoritative entities through appropriate interfaces. A specific app does not define the universal format. Nexus remains the intended universal host and source library; Control may supply authorized external computation/research; Astra remains a specialist production environment. Reconsider application boundaries only after the common intelligence architecture has been settled. Do not duplicate existing infrastructure.

The next conversation is architecture refinement, not implementation. Do not spend one of the owner's limited Pro requests on settling questions that can be resolved in ordinary reasoning. The owner is considering **up to four** Pro implementation requests, not an obligation to spend them all. Plan them after the design is settled, with clear complementary substantive development scopes and dependencies.

For subsequent implementation:
- No Astra, Nexus, Control or other unrelated app development during the shared-format mission.
- Do not use or interact with the owner's phone.
- Do not spend the effort on repeated tests, qualification campaigns, reports, model-training campaigns, synthetic demonstrations or installing devices. The owner performs acceptance testing. Retain ordinary compile/run/regression checks needed to deliver working software and avoid regressions.
- Develop actual reusable mechanisms, sophisticated individual files and operational intelligences, not lists of API names, inert mockups or placeholder demonstrations. User-facing visual functionality is part of development, not an optional final polish.
- No purchases, new credential systems, exposure of private media, repository visibility changes or unauthorized external access.
- Preserve current native/runtime work and historical evidence, restructuring deliberately where justified. The project is not complete simply because the storage, binary contracts, UI widgets or numerical examples run.

## 9. Rejected deliverables and recovery sources

The owner explicitly rejected the Mutation, Artoria and Character Creation deliverables as satisfying their intended purpose. The Theme Creation file was also inspected and remains an incomplete example:
- `Mutation_Laboratory.asterion`: rudimentary synthetic geometry, limited fixed strategies and utilitarian interaction.
- `Artoria_Identity_Atlas.astk`: effectively a source-sheet cropping collage with lookup operators, not operational character identity, 3D construction, voice, variations or reusable generative knowledge.
- `Character_Creation_Selection_Test.asterion`: concept names/selection and a drawer, not the methodology expert or real visual experiments/fusion/materialization.
- `Theme_Creation_Symbolic_Test.asterion`: narrow symbolic/textual operations rather than operational high-quality theme intelligence.

Recover these from the library, including `Asterion_Art_Qualification_Partial.zip` and the actual native screenshots. Retain low-level useful regression mechanisms without counting them as fulfillment. The prior interface screenshot `Screenshot_20261204_132442_ChatGPT.webp` is an example of a content-centered interactive construction workspace, not a mandatory layout or an implemented result.

Relevant repository sources:
- [ARCHITECTURE.md](ARCHITECTURE.md), [V2.md](V2.md), [KNOWLEDGE.md](KNOWLEDGE.md), [NATIVE.md](NATIVE.md), [SEMANTIC.md](SEMANTIC.md), and other existing specs.
- [Qualification matrix](../evidence/QUALIFICATION_MATRIX.json), [capabilities](../evidence/CAPABILITIES.md) and [remaining acceptance](../evidence/REMAINING_ACCEPTANCE.md). These are historical/scoped implementation evidence, not completion of this revised direction.
- [AsterionArt](https://github.com/Azrazieliz/AsterionArt), its full current methodologies and owner refinements (including the December 2 and 3 clarification records), only for domain authority; do not develop Astra now.
- Existing Nexus and Control contracts as needed to establish future boundaries, not instructions to operate either app or phone.

## 10. Required architectural discussion and its output

Recover the conversation context and all relevant exact sources. Work in a normal reasoning conversation first. Do not ask the owner to reread an enormous speculative implementation directive or repeat established answers. Present coherent sections with clear decisions, concrete architecture, actual user workflows, and only the genuinely unresolved choices. Give recommendations where engineering discretion is appropriate. Record each approved decision in GitHub as it is settled. Label assistant proposals separately from owner decisions.

Settle, in a dependency-aware order:
1. The universal foundation, shared semantic language/type system and physical package roles, including the distinct generative/perceptual intelligence family and legacy migration.
2. The Library Engine's actual runtime composition, semantic authority, execution protocol and cross-domain consistency.
3. The detailed theory and architecture of autonomous generation and perception, including actual alternatives to conventional image, writing, music and identification AI.
4. The complete inventory and exact structures/operations/interfaces of first derivatives, with their reusable authoring intelligence and the creation of individual content.
5. The native interaction and authoring architecture in concrete visual and operational detail.
6. Knowledge updates, conflict resolution, discovery, self-evolution, independent evaluation, security and scalable execution.
7. The common ecosystem contracts and staged implementation boundaries.
8. Consolidation into versioned, rigorous specifications and a development-only plan with at most four complementary Pro efforts, actual deliverables and explicit ownership.

Do not silently settle the unresolved extension, derivative inventory, creation mechanism, precise intelligence algorithm or approved interface design before that discussion. No implementation is authorized merely by committing this handoff. The next implementation directive should be based on the settled specifications, not on another speculative checklist.
