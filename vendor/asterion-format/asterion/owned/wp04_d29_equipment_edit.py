"""Private actual K01 conversational edit and independent D29 readback.

No patch is authored by the harness. It supplies the owner's frozen natural
language request to the exact signed K01 resolver, then commits the resolver's
actual patch only on a host-granted disposable copy and independently reopens it.
"""
import os

from .contracts import OwnedFault
from .native_experiments import exact_pointer
from .wp04_equipment_view_observation import _feature_links, _pixel, _EXTENT

ROLE="editable-character"
FRAME="d29-edit-preview"
WORKED="actual_conversational_edit"
OBSERVABLE="independent_edit_playback"
METRIC="G17/D29/K01/"+OBSERVABLE
STEPS="d29-edit-"
_CONTENT_SOURCE={
    "card":("d29-second-select","/content/id"),
    "feature":("d29-second-pick","/feature"),
}
_EDIT_ROLES=("card","plate","mesh")


def _fail(detail):
    raise OwnedFault("incomplete_worked_fixture","D29 private K01 edit: "+detail)


def _ref(step,pointer):
    return {"observedStep":step,"pointer":pointer}


def _pick(value,axis):
    if (not isinstance(value,list) or len(value)!=4 or any(type(v) is not int for v in value)
            or not 1<=value[0]<=8192 or not 1<=value[1]<=8192
            or not 0<=value[2]<value[0] or not 0<=value[3]<value[1]):
        _fail("actual post-edit "+axis+" pick calibration is absent")
    return value


def edit_selectors():
    def objects(step):
        return {key:_ref(step,pointer) for key,pointer in
                (("card","/content/id"),("plate","/content/illustration/id"),("mesh","/content/mesh/id"))}
    return {"first":objects("d29-first-select"),"second":objects(STEPS+"after-select")}


def equipment_edit_steps(binding):
    if (not isinstance(binding,dict) or set(binding)!={"utterance","locale","meshPick","platePick","patchGuard"}
            or any(not isinstance(binding[name],str) or not 0<len(binding[name])<8192 for name in ("utterance","locale"))):
        _fail("an exact preregistered ordinary conversational request and post-edit picks are needed")
    mw,mh,mx,my=_pick(binding["meshPick"],"mesh")
    iw,ih,ix,iy=_pick(binding["platePick"],"plate")
    card=_ref(*_CONTENT_SOURCE["card"])
    feature=_ref(*_CONTENT_SOURCE["feature"])
    def row(name,method,**fields):
        return {"id":STEPS+name,"kind":"request","file":ROLE,"request":{"method":method,**fields}}
    after=STEPS+"after-select"
    rows=[{"id":STEPS+"admit","kind":"d29AdmitPrivateEdit","file":ROLE},
        row("before-select","viewSelect",object=card,feature=feature,pane="representation"),
        row("before-context","viewState"),
        row("resolve","conversationResolve",utterance=binding["utterance"],context={"locale":binding["locale"]},
            selection=_ref(STEPS+"before-context","/selected")),
        {"id":STEPS+"commit","kind":"d29CommitPrivateEdit","file":ROLE,
            "request":{"method":"conversationCommit","resolution":_ref(STEPS+"resolve","/resolution"),
                       "patch":_ref(STEPS+"resolve","/patch")},"patchGuard":binding["patchGuard"]},
        {"id":STEPS+"reopen","kind":"reopen","file":ROLE},
        row("history","history",limit=4),
        row("after-select","viewSelect",object=card,feature=feature,pane="representation"),
        row("after-plate","imagePick",object=_ref(after,"/content/illustration/id"),pairedAsset=card,
            imageRect=[0,0,iw,ih],imageExtent=[iw,ih],x=ix,y=iy),
        row("after-mesh","scenePick",object=_ref(after,"/content/mesh/id"),pairedAsset=card,width=mw,height=mh,x=mx,y=my),
        row("after-feature","viewSelect",object=card,feature=_ref(STEPS+"after-mesh","/feature"),pane="representation"),
        {"id":FRAME,"kind":"captureFrame","file":ROLE,"artifact":FRAME,"width":_EXTENT[0],"height":_EXTENT[1]},
        {"id":STEPS+"signed","kind":"d29SignedPrivateEdit","file":ROLE,"objects":edit_selectors(),"changes":patch_selector()}]
    return rows,{FRAME:{"mediaTypes":["image/png"],"maximumBytes":8<<20,
                        "maximumFrames":1,"maximumPixels":_EXTENT[0]*_EXTENT[1]}}


def admit_edit_host(files,paths,revisions,fixed):
    original,copy=files.get("character"),files.get(ROLE)
    if (original is None or copy is None or "character" not in fixed or ROLE in fixed
            or original.profile!="K01" or copy.profile!="K01" or original.namespace!=copy.namespace
            or revisions["character"]!=revisions[ROLE] or original.revision!=copy.revision
            or original.options.get("edit") or original.allowed_effects or original.writable_root is not None
            or copy.allowed_effects!=frozenset({"conversationCommit"})
            or copy.writable_root is None or os.path.samefile(paths["character"],paths[ROLE])):
        _fail("the conversational trial must use a separate writable copy of the exact read-only signed K01 source")


def admit_resolved_patch(request,guard,namespace,revision,budget):
    patch=request.get("patch")
    if (set(request)!={"method","resolution","patch"} or request["method"]!="conversationCommit"
            or not isinstance(guard,list) or not 0<len(guard)<=16 or not isinstance(patch,dict)
            or patch.get("expected_revision")!=revision or patch.get("namespace")!=namespace
            or not patch.get("reconciliation") or not isinstance(patch.get("targets"),list)
            or len(patch["targets"])!=len(guard)):
        _fail("actual resolved patch did not satisfy the pre-commit private edit authority")
    allowed={(row["id"],row["pointer"]):row for row in guard}
    for actual in patch["targets"]:
        budget.charge(work=64)
        specific=allowed.pop((actual["id"],actual["pointer"]),None)
        if (specific is None or actual["kind"]!="objects" or actual["authority"]!=namespace
                or any(actual[key]!=specific[key] for key in ("expected","replacement"))):
            _fail("unrelated or unexpected actual edit cannot cross the native commit boundary")
    if allowed:
        _fail("actual resolved patch omits independent unchanged-content protections")


def validate_edit_truth(truth):
    if (not isinstance(truth,dict) or set(truth)!={"patchChanges","afterFeatureLinks","afterPlatePoint","editedProbes"}
            or not isinstance(truth["patchChanges"],list) or not 0<len(truth["patchChanges"])<=16
            or not isinstance(truth["afterPlatePoint"],list) or len(truth["afterPlatePoint"])!=2
            or not isinstance(truth["editedProbes"],dict) or set(truth["editedProbes"])!={"plate","palette","mesh"}):
        _fail("an independently frozen edit, feature correspondence and changed three-pane reference are required")
    seen=set()
    for change in truth["patchChanges"]:
        if (not isinstance(change,dict) or set(change)!={"id","pointer","expected","replacement"}
                or not isinstance(change["id"],str) or not change["id"] or not isinstance(change["pointer"],str)
                or not change["pointer"].startswith("/payload/data/character/") or change["expected"]==change["replacement"]
                or (change["id"],change["pointer"]) in seen):
            _fail("the edit must address exact independently admitted Character field changes")
        seen.add((change["id"],change["pointer"]))


def observe_equipment_edit(native,records,truth,baseline_report,view_truth,budget):
    validate_edit_truth(truth)
    steps=native["steps"]
    result=lambda name:steps[STEPS+name]["result"]
    original=native["receiversBefore"]["character"]
    before=result("admit")
    selected=baseline_report["equipment_content_selection"][1]
    old=original["revision"]
    observation=steps[STEPS+"commit"]["observation"]
    new=observation.get("publishedRevision")
    resolve=result("resolve")
    patch=resolve.get("patch")
    if (before["namespace"]!=original["namespace"] or before["revision"]!=old
            or before["signedManifestChunk"]!=original["signedManifestChunk"]
            or before["closureDigest"]!=original["closureDigest"] or before["materialized"] is not True
            or result("before-context").get("selected",{}).get("object")!=selected["card"]
            or resolve.get("state")!="awaiting-authorization" or resolve.get("revision")!=old
            or exact_pointer(resolve,"/record/context/selection/object")!=selected["card"]
            or not isinstance(patch,dict) or patch.get("expected_revision")!=old
            or patch.get("namespace")!=original["namespace"] or not patch.get("reconciliation")
            or observation.get("operation")!="conversationCommit" or observation.get("previousRevision")!=old
            or not isinstance(new,str) or new==old or result("commit").get("contextId")!=resolve.get("resolution")
            or result("reopen").get("revision")!=new or result("reopen").get("namespace")!=original["namespace"]):
        _fail("actual resolver, signed canonical publication, and fresh native reopen did not share the scoped selected edit")
    changes=patch.get("targets")
    if not isinstance(changes,list) or len(changes)!=len(truth["patchChanges"]):
        _fail("actual conversational patch omitted or introduced an unrelated field")
    expected={(c["id"],c["pointer"]):c for c in truth["patchChanges"]}
    for change in changes:
        budget.charge(work=64)
        key=(change["id"],change["pointer"])
        admitted=expected.pop(key,None)
        if (admitted is None or change["kind"]!="objects" or change["authority"]!=original["namespace"]
                or any(change[prop]!=admitted[prop] for prop in ("expected","replacement"))):
            _fail("actual typed patch escaped the independent exact-edit authority")
    signed=result("signed")
    if (steps[STEPS+"signed"]["observation"].get("operation")!="independent_signed_equipment_edit"
            or signed["namespace"]!=original["namespace"] or signed["revision"]!=new
            or signed.get("parents")!=[old] or signed["signedManifestChunk"]==original["signedManifestChunk"]
            or signed["manifestBefore"]!=original["signedManifestChunk"]
            or sorted(signed["fieldChecks"],key=lambda row:(row["id"],row["pointer"]))!=
                sorted(truth["patchChanges"],key=lambda row:(row["id"],row["pointer"]))):
        _fail("independent signed ancestry or native field recovery failed")
    history=result("history").get("revisions",())
    if not any(row.get("revision")==new and row.get("parents")==[old] for row in history):
        _fail("the actual native revision browser did not recover the independently proven edit parent")
    roots=baseline_report["signedOriginals"]["objects"]
    if (signed["objects"]["first"]!=roots["first"] or signed["objects"]["second"]["card"]["identity"]!=selected["card"]
            or any(signed["objects"]["second"][role]["payloadSha256"]==roots["second"][role]["payloadSha256"]
                   for role in ("plate","mesh"))):
        _fail("the actual edit did not selectively reconstruct this card's two original representations")
    content=result("after-select")["content"]
    vector,mesh=content["illustration"],content["mesh"]
    if any(signed["objects"]["second"][role]["identity"]!=live
           for role,live in (("card",content["id"]),("plate",vector["id"]),("mesh",mesh["id"]))):
        _fail("reopened representation does not match the independently signed successor")
    image=result("after-plate")
    picked=result("after-mesh")
    feature=selected["feature"]
    if (image.get("pairedAsset")!=selected["card"] or image.get("selection",{}).get("object")!=vector["id"]
            or image.get("selection",{}).get("revision")!=new or image.get("selection",{}).get("feature")!=feature
            or image.get("selection",{}).get("point")!=truth["afterPlatePoint"] or picked.get("feature")!=feature
            or picked.get("revision")!=new or picked.get("object")!=mesh["id"]):
        _fail("updated correspondence failed actual native plate and mesh selection")
    _feature_links(result("after-feature"),mesh,vector,feature,truth["afterFeatureLinks"],picked["selection"],budget)
    record=records.get(FRAME,{})
    captured=steps[FRAME]
    frames=record.get("decoded",{}).get("frames")
    if (captured["observation"].get("operation")!="actual_native_frame" or captured["observation"].get("file")!=ROLE
            or record.get("sha256")!=captured["result"].get("sha256") or record.get("revision")!=new
            or record.get("namespace")!=original["namespace"] or not isinstance(frames,list) or len(frames)!=1
            or (frames[0].get("width"),frames[0].get("height"))!=_EXTENT):
        _fail("edited view requires independently decoded actual successor pixels")
    actual={}
    for role,probe in truth["editedProbes"].items():
        if probe[:2]!=view_truth["second"][role][:2] or probe[2]==view_truth["second"][role][2]:
            _fail("conventional independent edit must change the same scoped pixels")
        actual[role]=_pixel(frames[0],probe,budget)
    return {"actualFields":sorted(signed["fieldChecks"],key=lambda row:(row["id"],row["pointer"])),"actualChangedPixels":actual,
            "originalRevision":old,"publishedRevision":new,"originalProtectedAsset":signed["objects"]["first"],
            "actualSelectedFeature":picked["feature"],"actualIndependentSignedManifest":signed["signedManifestChunk"]}


def patch_selector():
    return _ref(STEPS+"resolve","/patch/targets")


def _cbor_pointer(record,pointer,budget):
    if not isinstance(pointer,str) or not pointer.startswith("/payload/data/character/") or len(pointer)>4096:
        _fail("independent readback cannot leave the authored native Character field authority")
    value=record
    for segment in pointer[1:].split("/"):
        budget.charge(work=len(segment)+1)
        if any(segment[i+1:i+2] not in {"0","1"} for i,c in enumerate(segment) if c=="~"):
            _fail("invalid native field JSON pointer")
        token=segment.replace("~1","/").replace("~0","~")
        if value.kind=="array":
            if (not token.isascii() or not token.isdecimal() or len(token)>10
                    or (len(token)>1 and token[0]=="0") or int(token)>=len(value.value)):
                _fail("the authenticated actual patch path escaped its array")
            value=value.value[int(token)]
        elif value.kind=="map":
            budget.charge(work=len(value.value))
            value=value.field(token)
        else:
            _fail("the authenticated actual patch path traverses a scalar")
    return value


def read_signed_edit(paths,files,revisions,objects,changes,budget,read_bytes,deadline):
    """Independently reopen both signed editions and exact operative fields."""
    import time
    from .collection import _project
    from .contracts import canonical
    from .independent_package import Allocation, IndependentPackageReader, Limits
    from .ownership import MemoryOwner

    if (not isinstance(changes,list) or not 0<len(changes)<=16 or any(
            not isinstance(change,dict) or change.get("kind")!="objects" or change.get("authority")!=files[ROLE].namespace
            or not isinstance(change.get("id"),str) or not isinstance(change.get("pointer"),str)
            for change in changes)):
        _fail("signed revision comparison needs bounded actual Character patch targets")
    selected_fields=[{"id":change["id"],"pointer":change["pointer"]} for change in changes]
    if len({(row["id"],row["pointer"]) for row in selected_fields})!=len(selected_fields):
        _fail("signed revision comparison cannot duplicate intended fields")
    scopes={}
    remaining=read_bytes
    with MemoryOwner(budget) as retained:
        for role,transition in (("character","expected"),(ROLE,"replacement")):
            if time.monotonic()>=deadline or remaining<=0:
                raise OwnedFault("resource_exhausted","D29 aggregate independent signed revision read grant expired")
            spec=files[role]
            with paths[role].open("rb") as stream, IndependentPackageReader(stream,budget,revision=revisions[role],
                    trusted_keys=spec.options["trustedKeys"],revoked_keys=spec.options.get("revokedKeys",()),
                    minimum_epoch=spec.options.get("minimumEpochs",{}),
                    limits=Limits(read_bytes=remaining,closure_bytes=remaining)) as reader:
                report=reader.report()
                if (report["authority"]!="authorized-for-observation" or report["profile"]!="K01"
                        or report["namespace"]!=spec.namespace or report["revision"]!=revisions[role]):
                    _fail("independent edit reader opened an unrelated or untrusted revision")
                view=scopes[role]={key:report[key] for key in ("namespace","revision","signedManifestChunk")}
                view["parents"]=[root.hex() for root in reader.selected.info["parents"]]
                for row,change in zip(selected_fields,changes,strict=True):
                    if time.monotonic()>=deadline:
                        raise OwnedFault("resource_exhausted","D29 independent native field read exceeded its wall grant")
                    with reader.semantic_record("objects",row["id"]) as record, Allocation(budget) as allocation:
                        if record is None:
                            _fail("the actual conversational field record is absent from signed Objects")
                        value=_project(_cbor_pointer(record,row["pointer"],budget),budget,allocation)
                        if canonical(value)!=canonical(change[transition]):
                            _fail("a signed operative field differs from the actual typed conversational patch")
                        row[transition]=value
                        retained.claim(selected_fields)
                if role==ROLE:
                    view["objects"]={}
                    for key,group in objects.items():
                        mounted=view["objects"][key]={}
                        for medium,identity in group.items():
                            with reader.semantic_record("objects",identity,with_payload_digest=True) as selected:
                                if selected is None:
                                    _fail("a reconstructed selected representation is absent from the actual signed successor")
                                _,sha=selected
                                mounted[medium]={"identity":identity,"payloadSha256":sha}
                    retained.claim(scopes)
                remaining-=reader.read_bytes
                reader.unchanged_source()
        return scopes[ROLE]|{"manifestBefore":scopes["character"]["signedManifestChunk"],"fieldChecks":selected_fields}
