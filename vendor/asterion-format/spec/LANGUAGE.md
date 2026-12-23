# Asterion language and execution contract — v0.1

**Historical v0.1 checkpoint.** Current wire profiles and implemented execution semantics are in [V2.md](V2.md). The current [capability ledger](../evidence/CAPABILITIES.md) supersedes the status statements below.

The long-term language is semantic, formal, procedural, relational, evaluative, visual and evolutionary. The v0.1 canonical machine representation is a small, deliberately bounded JSON expression AST. A textual DSL, static type inference, dependent types, proof checking, spatial reasoning, constraint synthesis, and component compilation are planned; none is silently claimed by the reference.

## Core object types
- core:data: canonical value, typed refs; immutable.
- core:gap: value {reason}; a missing semantic/operational obligation.
- core:representation: opaque description for future view profiles; not currently rendered by core.
- core:operator: value {inputs,output,body,requires?,ensures?}. inputs maps IDs to int|bool|string|json, output same. "result" reserved in postcondition context. All expressions produce canonical JSON. Requires/ensures are arrays of Boolean expressions. No mutation. Operator IDs registered as manifest entrypoints are callable externally.

## Expression AST
| op | exact additional fields | semantics |
|---|---|---|
| lit | value | canonical literal |
| input | name | resolve supplied argument or result in postcondition |
| read | target,path | read core:data by qualified ID and own-key path; a core:gap reports E_GAP |
| field | value,path | select own fields of evaluated value |
| gap | reason | explicit unresolved obligation |
| if | cond,then,else | Boolean conditional; evaluate selected branch only |
| add/sub/mul | args (2) | safe integer arithmetic, overflow fails |
| lt | args (2) | integer comparison |
| eq | args (2) | canonical structural equality |
| and/or | args (2) | Boolean short circuit |
| not | args (1) | Boolean negation |
| array | items | ordered evaluation |
| record | items | field map evaluated in canonical key order |
| call | target,inputs | invoke visible typed operator; argument keys sorted |
| random32 | none | seeded unsigned 32-bit LCG x=(1664525*x+1013904223) mod 2^32 |

No clock, filesystem, network, model, eval, shell, ambient randomness or implicit host capabilities. No loops except bounded calls; default step limit 10,000, configurable up to 1,000,000; depth 96. A step is one expression evaluation or one operator entry. The seed is explicit unsigned 32-bit integer, default zero. LCG is reproducible, not cryptographic or a universal creative selector. Unused branches do not evaluate their gaps. Expression shape and types are checked at execution in this reference; composition checks typed references, not all possible logical outcomes. Future compilation must type-check full ASTs and detect static contradictions where supported.

Execution validates input signature, preconditions, body, result type, postconditions; returns entrypoint, seed, inputs, result, pinned active dependencies, step count and operator enter/exit trace. Failed execution throws a stable error code and does not issue a success receipt. E_HEADER/E_ENCODING/E_SCHEMA/E_INDEX/E_INTEGRITY/E_COLLISION/E_DEP/E_SCOPE/E_TYPE/E_CONSTRAINT/E_GAP/E_LIMIT/E_CAPABILITY distinguish failure causes. Core asserts only explicitly expressed properties; it cannot prove arbitrary theories or aesthetics.

## Planned semantic layer
Formal object types distinguish definitions, observations, assumptions, hypotheses, proofs, verified tests, counterexamples, contradictions, explicit gaps and undecidable questions. Proof verification establishes validity relative to formal assumptions, not universal truth. Use a typed intermediate representation and declared proof/solver obligations; reuse established proof and constraint engines through explicit components. A qualitative rule is not executable until it has an operator or evaluator; missing semantics remain a gap. Preserve human-readable explanations, graph relationships, examples and counterexamples as linked representations of the same object. Extend with explicit numeric profiles, multidimensional units, hyperedges, contracts, temporal models, deterministic solvers and declarative evolution.
