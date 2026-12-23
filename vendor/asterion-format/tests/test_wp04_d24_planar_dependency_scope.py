"""Future closed-world D24 tests; never evidence of executed product trials."""
from copy import deepcopy
from types import SimpleNamespace

import pytest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.wp04_planar_dependency_scope import D24_SCOPE, admit_planar_host, observe_planar_dependency_scope


def _case(tmp_path):
    roles={"animation":"E04","artwork":"E01","hair":"K06","ribbon":"K06","original":None}
    paths={role:tmp_path/f"{role}.asterion" for role in roles}
    for path in paths.values():
        path.touch()
    revisions={role:f"{i+1:x}"*64 for i,role in enumerate(roles)}
    files={role:SimpleNamespace(namespace=f"ns-{role}",profile=profile,operation_capabilities={})
           for role,profile in roles.items()}
    roster=[{"path":str(paths[role]),"revision":revisions[role],"namespace":files[role].namespace}
            for role in ("original","hair","ribbon")]
    options={role:{} for role in roles}
    options["animation"]["dependencies"]=deepcopy(roster)
    files["animation"].operation_capabilities["frozen-run"]=SimpleNamespace(
        method="nativeTask",bindings={"/files":deepcopy(roster)})
    budget=Budget(1<<20,100_000,0)
    return files,options,paths,revisions,frozenset(roles),budget


def test_d24_actual_host_grants_bind_opening_and_task_sources(tmp_path):
    files,options,paths,revisions,fixed,budget=_case(tmp_path)
    scope=admit_planar_host(files,options,paths,revisions,fixed,budget)
    assert scope["animation"]["openingDependencies"]==scope["animation"]["taskFileGrants"]["frozen-run"]
    assert {row["profile"] for row in scope["animation"]["openingDependencies"]}=={None,"K06"}
    assert all("path" not in row for row in scope["animation"]["openingDependencies"])
    assert budget.reservations==0


@pytest.mark.parametrize("flaw",["hidden-host-file","task-revision","wrong-task-namespace","default-open","symbolic-alias","mutable-source","3d-enrolled"])
def test_d24_refuses_unallocated_dynamic_and_opening_sources(tmp_path,flaw):
    files,options,paths,revisions,fixed,budget=_case(tmp_path)
    if flaw=="hidden-host-file":
        extra=tmp_path/"not-enrolled.asterion"
        extra.touch()
        options["animation"]["dependencies"][0]["path"]=str(extra)
    elif flaw=="task-revision":
        files["animation"].operation_capabilities["frozen-run"].bindings["/files"][0]["revision"]="f"*64
    elif flaw=="wrong-task-namespace":
        files["animation"].operation_capabilities["frozen-run"].bindings["/files"][0]["namespace"]="other"
    elif flaw=="default-open":
        del options["animation"]["dependencies"][0]["revision"]
    elif flaw=="symbolic-alias":
        alias=tmp_path/"alias.asterion"
        alias.symlink_to(paths["original"])
        options["animation"]["dependencies"][0]["path"]=str(alias)
    elif flaw=="mutable-source":
        fixed=fixed-{"artwork"}
    else:
        files["artwork"].profile="E03"
    with pytest.raises(OwnedFault):
        admit_planar_host(files,options,paths,revisions,fixed,budget)
    assert budget.reservations==0


@pytest.mark.parametrize("flaw",[None,"embedded-3d","missing-root","changed-closure","undeclared-task-pin","missing-scope"])
def test_d24_needs_independent_required_manifest_profiles_and_unchanged_trial(tmp_path,flaw):
    files,options,paths,revisions,fixed,budget=_case(tmp_path)
    scope=admit_planar_host(files,options,paths,revisions,fixed,budget)
    traces={}
    roster={}
    for i,(role,file) in enumerate(files.items()):
        pin={"namespace":file.namespace,"revision":revisions[role],"profile":file.profile}
        signed=f"{i+1:x}"*64
        roster[role]=pin
        traces[role]={"namespace":file.namespace,"revision":revisions[role],"materialized":True,"authority":"authorized-for-observation",
                      "signedManifestChunk":signed,"closureDigest":"f"*64,
                      "requiredManifestProfiles":[{**pin,"manifest":signed}]}
    animation=traces["animation"]["requiredManifestProfiles"]
    animation.append({"namespace":"embedded-k07","revision":"e"*64,"manifest":"e"*64,"profile":"K07"})
    if flaw=="embedded-3d":
        animation[-1]["profile"]="E03"
    elif flaw=="missing-root":
        animation.pop(0)
    elif flaw=="undeclared-task-pin":
        scope["animation"]["taskFileGrants"]["frozen-run"].append({"namespace":"unknown","revision":"f"*64,"profile":"K06"})
    state={"files":roster,"receiversBefore":traces,"receiversAfter":deepcopy(traces),
           "executionScope":{"schema":D24_SCOPE,"hostGrants":scope}}
    if flaw=="changed-closure":
        state["receiversAfter"]["animation"]["closureDigest"]="d"*64
    elif flaw=="missing-scope":
        state.pop("executionScope")
    if flaw is not None:
        with pytest.raises(OwnedFault):
            observe_planar_dependency_scope(state,budget)
    else:
        out=observe_planar_dependency_scope(state,budget)
        assert out["actualHostFiles"]==5
        assert out["actualRequiredManifestObservations"]==6
        assert out["enrolledOrRequired3DSpecialist"] is False
    assert budget.reservations==0
