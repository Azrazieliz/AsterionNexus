"""Closed host and signed-package dependency scope for the frozen D24 trial."""
from itertools import chain
from pathlib import Path
import re

from .contracts import OwnedFault
from .conformance import reserved

D24_SCOPE = "asterion.d24-native-flat-experiment/1"


def fail(message, **details):
    raise OwnedFault("incomplete_worked_fixture", message, **details)


def _sha(value):
    return isinstance(value,str) and re.fullmatch(r"[a-f0-9]{64}",value) is not None


def admit_planar_host(files, options, paths, revisions, fixed, budget, *, retained=None):
    """Use actual opening-session grants, including separately bound task pins.

    This routine does not derive trust from fields a producer returns. It
    restricts the trial's host grant to independently enrolled immutable files.
    The observer separately checks all signed required embedded manifests.
    """
    if set(files)!=fixed:
        fail("D24 every physically granted file must have an independently observed immutable closure")
    with reserved(budget,4096+512*len(files)):
        known = {}
        for role,file in files.items():
            budget.charge(work=1)
            revision = revisions[role]
            if file.profile=="E03" or not _sha(revision):
                fail("D24 cannot grant a 3D specialist or an unpinned native input",role=role)
            path = paths[role]
            key = (path,revision)
            if key in known and (known[key].namespace,known[key].profile)!=(file.namespace,file.profile):
                fail("D24 the same host file pin has conflicting identities",role=role)
            known[key] = file

        def identify(row, consumer, *, task):
            if (not isinstance(row,dict) or not isinstance(row.get("path"),str)
                    or not _sha(row.get("revision"))
                    or (task and not isinstance(row.get("namespace"),str))):
                fail("D24 an opening or task dependency escaped exact path and revision binding",role=consumer)
            raw = row["path"]
            if not raw or len(raw)>4096 or "\0" in raw or not Path(raw).is_absolute():
                fail("D24 a native dependency path is not a bounded host-selected absolute path",role=consumer)
            budget.charge(work=len(raw)+1)
            try:
                path = Path(raw).resolve(strict=True)
            except (OSError,ValueError,RuntimeError) as error:
                raise OwnedFault("incomplete_worked_fixture","D24 granted native dependency no longer resolves",role=consumer) from error
            target = known.get((path,row["revision"]))
            if str(path)!=raw or target is None or ("namespace" in row and row["namespace"]!=target.namespace):
                fail("D24 actual native runtime could open an unallocated dependency",role=consumer)
            return {"namespace":target.namespace,"revision":row["revision"],"profile":target.profile}

        grants = {}
        for role,file in files.items():
            opening = options[role].get("dependencies",[])
            if not isinstance(opening,(list,tuple)):
                fail("D24 native opening dependency roster is not an exact list",role=role)
            budget.charge(work=len(opening)+len(file.operation_capabilities))
            with reserved(budget,512+512*len(opening)):
                opening_rows = [identify(row,role,task=False) for row in opening]
                if retained is not None:
                    retained.claim(opening_rows)
            task_grants = {}
            for name,capability in file.operation_capabilities.items():
                if capability.method!="nativeTask":
                    continue
                rows = capability.bindings.get("/files",[])
                if not isinstance(rows,(list,tuple)):
                    fail("D24 task runtime has no exact host file roster",role=role)
                budget.charge(work=len(rows))
                with reserved(budget,512+512*len(rows)):
                    task_grants[name] = [identify(row,role,task=True) for row in rows]
                    if retained is not None:
                        retained.claim(task_grants[name])
            grants[role] = {"openingDependencies":opening_rows,"taskFileGrants":task_grants}
            if retained is not None:
                retained.claim(grants)
        return grants


def observe_planar_dependency_scope(native, budget):
    scoped = native.get("executionScope")
    if not isinstance(scoped,dict) or scoped.get("schema")!=D24_SCOPE or not isinstance(scoped.get("hostGrants"),dict):
        fail("D24 requires the independently enforced closed native package scope")
    files, before, after = (native.get(name) for name in ("files","receiversBefore","receiversAfter"))
    if (not all(isinstance(value,dict) for value in (files,before,after))
            or set(scoped["hostGrants"])!=set(files) or set(before)!=set(files) or before!=after):
        fail("D24 did not independently reopen every actual source closure at both boundaries")
    with reserved(budget,4096+896*len(files)):
        known = {}
        for file in files.values():
            budget.charge(work=1)
            if (not isinstance(file,dict) or not isinstance(file.get("namespace"),str)
                    or not _sha(file.get("revision")) or file.get("profile")=="E03"):
                fail("D24 host opened a 3D or unbound derivative")
            key = (file["namespace"],file["revision"])
            if key in known and known[key]!=file.get("profile"):
                fail("D24 host reported conflicting profiles for one exact file pin")
            known[key] = file.get("profile")
        manifests_checked=0
        for role,file in files.items():
            row,grants = before[role],scoped["hostGrants"][role]
            if (not isinstance(row,dict) or row.get("materialized") is not True
                    or row.get("authority")!="authorized-for-observation"
                    or any(row.get(k)!=file[k] for k in ("namespace","revision"))
                    or not _sha(row.get("signedManifestChunk")) or not _sha(row.get("closureDigest"))
                    or not isinstance(grants,dict) or not isinstance(grants.get("openingDependencies"),list)
                    or not isinstance(grants.get("taskFileGrants"),dict)):
                fail("D24 actual native readback grants or package closure differ",role=role)
            manifests = row.get("requiredManifestProfiles")
            if not isinstance(manifests,list) or not manifests:
                fail("D24 actual closure omitted independent manifest profiles",role=role)
            root = False
            previous = ""
            for manifest in manifests:
                budget.charge(work=4)
                if (not isinstance(manifest,dict) or not _sha(manifest.get("manifest"))
                        or manifest["manifest"]<=previous or not isinstance(manifest.get("namespace"),str)
                        or not _sha(manifest.get("revision")) or manifest.get("profile")=="E03"):
                    fail("D24 transitive required closure contains an invalid or 3D specialist manifest",role=role)
                previous = manifest["manifest"]
                if previous==row["signedManifestChunk"]:
                    root = all(manifest.get(k)==file.get(k) for k in ("namespace","revision","profile"))
                manifests_checked+=1
            if not root:
                fail("D24 independent profile trace did not include its selected owning package",role=role)
            for pins in chain((grants["openingDependencies"],),grants["taskFileGrants"].values()):
                if not isinstance(pins,list):
                    fail("D24 native task source file grants are not a typed roster",role=role)
                for pin in pins:
                    budget.charge(work=1)
                    if (not isinstance(pin,dict) or not isinstance(pin.get("namespace"),str)
                            or not _sha(pin.get("revision"))):
                        fail("D24 actual host grant contains an invalid package pin",role=role)
                    key = (pin["namespace"],pin["revision"])
                    if key not in known or known[key]!=pin.get("profile"):
                        fail("D24 actual host grant escaped its independent physical file enrollment",role=role)
        return {"actualHostFiles":len(files),"actualRequiredManifestObservations":manifests_checked,
                "enrolledOrRequired3DSpecialist":False,
                "scope":"admitted exact file opens and verified nonoptional signed package closures; not internal operation coverage"}
