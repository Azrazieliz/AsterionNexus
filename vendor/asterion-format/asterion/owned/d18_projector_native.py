"""Ordinary E09-owned D18 hypotheses and exact protected instrument routes.

These build source only. The independent learning release remains responsible
for actual score, protected strata, timing claims, promotion and rollback.
"""
from copy import deepcopy
from hashlib import sha256
from pathlib import Path
from uuid import UUID

from ..knowledge_providers import A, G, I, C, L, List, Program, R, T, Q, V, ordinary_contract
from .package import construct_digest, native_dispatch_body
from .contracts import OwnedFault

OPERATION = "creator.contact.project-affine-rows"


def candidate_definition(*, adaptive_schur):
    """Build the signed portable body for the stable or strictly guarded branch."""
    if type(adaptive_schur) is not bool:
        raise OwnedFault("incomplete_worked_fixture", "Select the exact independent stable or guarded hypothesis")
    weights = G(I(), "/weightMatrix", C(None))
    options = dict(op="linear.rowProjection", rows=I("/matrix"), right=I("/rightHand"),
                   rankTolerance=1e-10, residualTolerance=1e-12, adaptiveSchur=adaptive_schur)
    solve = T(Q("eq", weights, C(None)), options, {**options, "weightMatrix": weights})
    projected = V("projected")
    program = Program(L([("projected", solve)], R(
        state=G(projected, "/state"), branch=G(projected, "/branch", C(None)),
        solution=G(projected, "/solution", C(None)), multipliers=G(projected, "/multipliers", C(None)),
        rank=G(projected, "/rank", C(None)), redundant=G(projected, "/redundant", C(None)),
        maximumResidual=G(projected, "/maximumResidual", C(None)),
        conditionWitness=G(projected, "/conditionWitness", C(None)),
        conflictWitness=G(projected, "/witness", C(None)))))
    inputs = ["matrix", "rightHand", "weightMatrix"]
    outputs = ["state", "branch", "solution", "multipliers", "rank", "redundant",
               "maximumResidual", "conditionWitness", "conflictWitness"]
    contract = ordinary_contract("creator", "contact-project-affine-rows", inputs, outputs, nullable=["weightMatrix"])
    return program, contract


def install_candidate(assembly, *, adaptive_schur):
    """Install in an explicitly authorized E09 candidate assembly, not in the live file."""
    if getattr(getattr(assembly, "item", None), "derivative", None) != "E09":
        raise OwnedFault("incomplete_worked_fixture", "Only the actual owning E09 candidate may author this operator")
    program, contract = candidate_definition(adaptive_schur=adaptive_schur)
    return assembly.program(OPERATION, program, contract)


def rank_boundary_scope(branch):
    """Bind the existing independent verifier to actual producer output."""
    if branch not in {"guarded-schur-cholesky", "rank-aware-row-basis"}:
        raise OwnedFault("incomplete_worked_fixture", "D18 guard needs an exact observed native branch")
    return {"matrix": "/matrix", "rightHand": "/rightHand", "solution": "/invocation/result/solution",
            "outcome": "/invocation/result/state", "branch": "/invocation/result/branch",
            "acceptedOutcome": "solved", "rejectedOutcome": "unresolved-inconsistent-at-guarded-rank",
            "requiredBranch": branch, "relativeDeterminantBoundary": 1e-10, "maximumPositionError": 1e-4}


def _unsafe_two_axis_normal_equations():
    """Only for the independently staged adverse fork.

    This is the actual rounded normal-equation computation, including its
    unsound small-determinant recovery to zero followed by a residual-only
    success report. It never labels a hard-coded measured error as observed.
    """
    add = lambda *values: A("add", *values)
    mul = lambda *values: A("mul", *values)
    sub = lambda a, b: A("sub", a, b)
    div = lambda a, b: A("div", a, b)
    at = lambda v, i: G(v, f"/{i}")
    a = [I(f"/matrix/0/{i}") for i in range(2)]
    z = [I(f"/matrix/1/{i}") for i in range(2)]
    right = [I(f"/rightHand/{i}") for i in range(2)]
    gram = lambda x, y: add(*(mul(u, v) for u, v in zip(x, y)))
    q, d, r = (V(name) for name in ("left", "cross", "right"))
    det = V("determinant")
    fallback = Q("lt", A("abs", det), C(1e-14))
    lam = V("lambda")
    solution = V("solution")
    position = List(*(add(mul(a[i], at(lam, 0)), mul(z[i], at(lam, 1))) for i in range(2)))
    residual = A("max", *(A("abs", sub(gram(row, [at(solution, 0), at(solution, 1)]), value))
                            for row, value in zip((a, z), right)))
    return Program(L([("left", gram(a, a)), ("cross", gram(a, z)), ("right", gram(z, z)),
                      ("determinant", sub(mul(q, r), mul(d, d))),
                      ("lambda", T(fallback, C([0.0, 0.0]),
                                   List(div(sub(mul(r, right[0]), mul(d, right[1])), det),
                                        div(sub(mul(q, right[1]), mul(d, right[0])), det)))),
                      ("solution", position)],
                     R(state=C("solved"), branch=C("unprotected-normal-equations"),
                       solution=solution, multipliers=lam, rank=C(2), redundant=C(False),
                       maximumResidual=residual, conditionWitness=C(None), conflictWitness=C(None))))


def staged_publication_request(configuration, expected, target, variant):
    """Prepare a signed D18 fork on the exact stable operative E09 export."""
    target = Path(target)
    if (variant not in {"stable", "unsafe", "adaptive"} or not target.is_absolute() or not isinstance(expected, str)
            or len(expected) != 64 or any(c not in "0123456789abcdef" for c in expected)):
        raise OwnedFault("incomplete_worked_fixture", "D18 needs the stable revision and a host-owned absolute target")
    namespace, mechanism, program = (configuration[k] for k in ("namespace", "mechanismObject", "programObject"))
    try:
        owner = UUID(namespace)
        split = [value.split(":") for value in (mechanism, program)]
        if (owner.version != 4 or str(owner) != namespace or mechanism == program
                or any(len(parts) != 2 or parts[0] != namespace or UUID(parts[1]).version != 4
                       or str(UUID(parts[1])) != parts[1] for parts in split)):
            raise ValueError("foreign or noncanonical identity")
    except (ValueError, TypeError, AttributeError) as error:
        raise OwnedFault("incomplete_worked_fixture", "D18 needs its two actual file-owned mechanism identities") from error
    source, contract = candidate_definition(adaptive_schur=variant == "adaptive")
    if variant == "unsafe":
        source = _unsafe_two_axis_normal_equations()
    module = native_dispatch_body(program, max_input_bytes=65536, kernel="native.program")
    body = {"chunk": construct_digest(6, module), "kind": 6, "bytes": len(module)}
    record = {"id": mechanism, "kind": "Mechanism", "type": "owned:knowledge-closure",
              "payload": {"contract": contract, "body": body, "program": program, "entry": "run",
                          "abi": "asterion.native/1", "imports": ["length", "read", "allocate", "write", "request"],
                          "mode": "deterministic", "origin": "asterion-developed", "effects": [],
                          "acquisitionState": "constructed-native-operator"}}
    addressed = {"id": program, "kind": "Object", "type": "owned:native-program", "payload": source}
    request = deepcopy(configuration["publication"])
    request.update(path=str(target), namespace=namespace, profile="E09", expectedRevision=expected,
        records={"objects": {program: addressed}, "mechanisms": {mechanism: record}},
        chunks=[{"kind": 6, "bytes": list(module), "expectedSha256": sha256(module).hexdigest()}],
        ownedRoots=[body["chunk"]], evidenceRoots=[], validationReceipts=[],
        exports={OPERATION: {"object": mechanism, "contract": contract, "policy": deepcopy(configuration["exportPolicy"]),
                            "closureRoots": [{"table": "objects", "id": program}]}})
    return request

