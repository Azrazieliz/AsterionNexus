"""Normal D09: independently opened original depth and actual typed bracket construction."""
from __future__ import annotations

from copy import deepcopy
from fractions import Fraction

from .contracts import OwnedFault
from .native_experiments import exact_pointer
from .wp04_depth_observation import number
from .wp04_radial_rejection_observation import _replace_pointer
from .wp04_spatial_qualification import compile_spatial_qualification


def _fail(detail):
    raise OwnedFault("incomplete_worked_fixture","D09 ordinary editable 3D trial: "+detail)


def _sha(value):
    return isinstance(value,str) and len(value)==64 and all(char in "0123456789abcdef" for char in value)


def _seen(step,pointer):
    return {"observedStep":step,"pointer":pointer}


def _construction_edit(assembly,reader,*,prepare=False):
    """Freeze a separate pose of the authored bracket, never the recovered rig."""
    import math
    from .checkpoint19_wp04_scenarios import _cross, _dot, _unit, _vector
    parts=assembly["components"]
    joint=assembly.get("hinge")
    named={key:[p for p in parts if p.get("shape")==key] for key in ("box","sleeve","shaft")}
    if (not isinstance(joint,str) or not joint or any(len(v)!=1 for v in named.values())
            or any(not isinstance(p.get("id"),str) or not p["id"] for p in parts)
            or len({joint,*(p["id"] for p in parts)})!=len(parts)+1):
        _fail("construction needs distinct editable plate, bore, shaft and actual rotation joint")
    plate,bore,shaft=(named[key][0] for key in ("box","sleeve","shaft"))
    if (plate.get("attachedToHinge") is not False or any(type(p.get("attachedToHinge")) is not bool for p in (bore,shaft))
            or bore["attachedToHinge"]==shaft["attachedToHinge"]):
        _fail("the authored bearing must articulate relative to the separate fixed plate")
    moving,fixed=(shaft,bore) if shaft["attachedToHinge"] else (bore,shaft)
    axis=_unit(_vector(assembly["axisDirection"]))
    origin=_vector(assembly["axisOriginMetres"])
    poses=reader.get("poses")
    if (not isinstance(poses,list) or not poses or not isinstance(poses[0],dict) or poses[0].get("overrides")
            or type(reader.get("maximumPoses")) is not int or reader["maximumPoses"]<max(2,len(poses))):
        _fail("grant the actual independent original and hinged construction poses")
    if len(poses)==1 and prepare:
        # The ordinary GLB places each part before its single root joint. The
        # reimport must independently resolve this active joint by unique name.
        q=[v*math.sqrt(.5) for v in axis]+[math.sqrt(.5)]
        poses.append({**poses[0],"overrides":{str(len(parts)):{"rotation":q}}})
    edits=poses[1].get("overrides") if len(poses)>1 and isinstance(poses[1],dict) else None
    rotation=next(iter(edits.values())) if isinstance(edits,dict) and len(edits)==1 else None
    q=rotation.get("rotation") if isinstance(rotation,dict) and set(rotation)=={"rotation"} else None
    if (not isinstance(q,list) or len(q)!=4 or any(type(v) not in (int,float) or not math.isfinite(v) for v in q)
            or abs(math.hypot(*q)-1)>1e-6 or math.hypot(*_cross(axis,q[:3]))>1e-6 or not _dot(axis,q[:3])):
        _fail("rotate only the active construction joint about the independently specified axis")
    return {"joint":joint,"fixedComponent":plate["id"],"pinComponent":moving["id"],"otherFixed":fixed["id"],
            "independentWorldAxis":list(axis),"independentWorldAxisOriginMetres":list(origin),
            "editRadians":2*math.atan2(_dot(axis,q[:3]),q[3])}


def require_d09_authority(binding,truth):
    from .wp04_spatial_qualification import _d09
    scope=truth["wp04D09Authority"]
    pins=scope.get("pins")
    clip=binding["d09_attachment"]
    stages=binding["stages"]
    setup=truth["wp04D09BracketAdverse"]["acceptedRequest"]
    if (not isinstance(pins,dict) or not all(_sha(pins.get(k)) for k in ("originalRevision","originalManifest","surfaceRevision"))
            or pins.get("surfaceNamespace")==pins.get("originalNamespace")
            or any(clip.get(k)!=pins.get(field) for k,field in (("namespace","originalNamespace"),
                    ("revision","originalRevision"),("manifestChunk","originalManifest")))
            or not scope.get("lease") or clip.get("policy",{}).get("activeLease")!=scope["lease"]
            or stages["construct"]!=[{"request":setup}] or setup.get("method")!="nativeInvoke"
            or setup.get("operation")!=pins["constructOperation"] or not pins["constructOperation"].startswith("produce/axis-assembly/")
            or setup["inputs"]["revision"]!=pins["surfaceRevision"] or len(stages["reconstruct"])!=2
            or any(row["request"].get("method")!="nativeInvoke" or row["request"].get("operation")!=pins["reconstructOperation"]
                   or row["request"]["inputs"]["revision"]!=pins["surfaceRevision"] for row in stages["reconstruct"])
            or truth["wp04HiddenDepthAlternatives"].get("provisionalStep")!="reconstruct:0"
            or binding["exports"]!={name:{"kind":"inline-codec","pointer":"/result/artifacts/0"}
                                    for name in ("constructed-glb","reconstructed-glb")}):
        _fail("ordinary construction, provisional depth and final reconstruction must use the enrolled E03 and original owners")
    assembly=setup["inputs"]["assembly"]
    probe=truth["wp04Geometry"].get("clearance")
    if (not isinstance(probe,dict) or len(assembly["radialInterfaces"])!=1
            or any(probe.get(key)!=assembly["radialInterfaces"][0].get(key) for key in ("innerComponent","outerComponent"))
            or _construction_edit(assembly,binding["readers"]["constructed-glb"])!=scope.get("construction")
            or _d09(truth,binding["readers"])[0]!=truth["wp04SpatialAdmission"]):
        _fail("actual construction pose and calibrated independent G06 scope changed")


def observe_d09_authority(native,constructed,truth,budget):
    from .checkpoint19_wp04_scenarios import _hinge_edit
    scope=truth["wp04D09Authority"]
    pins=scope["pins"]
    for role in ("original","surface"):
        current=native["receiversBefore"][role]
        if (current!=native["receiversAfter"][role] or current.get("authority")!="authorized-for-observation"
                or current.get("materialized") is not True or not _sha(current.get("closureDigest"))
                or current.get("namespace")!=pins[role+"Namespace"] or current.get("revision")!=pins[role+"Revision"]
                or role=="original" and current.get("signedManifestChunk")!=pins["originalManifest"]):
            _fail("the actual E03 or original closure differs from its independent enrollment")
    steps=native["steps"]
    clip=steps["d09-attach-depth"]
    attached=clip["result"]
    if (clip["observation"].get("operation")!="clipAttach" or attached.get("attached") is not True
            or attached.get("receiverUnchanged") is not True or attached.get("lease")!=scope["lease"]
            or attached.get("namespace")!=pins["originalNamespace"] or attached.get("revision")!=pins["originalRevision"]
            or attached.get("recipient")!={"namespace":pins["surfaceNamespace"],"revision":pins["surfaceRevision"]}):
        _fail("the ordinary E03 receiver did not attach the enrolled original owner")
    captures=truth["wp04DepthReconstruction"]["captures"]
    withheld=set(scope["withheld"])
    if not withheld or not withheld<={row["originalResource"] for row in captures if row["role"]=="heldout"}:
        _fail("the interior depth intervention requires actual held-out originals")
    seen={}
    for stage in ("reconstruct:0","reconstruct"):
        event=steps[stage]["observation"]
        if (event.get("actualNativeDispatch") is not True or event.get("nativeRequestMethod")!="nativeInvoke"
                or event.get("nativeOperation")!=pins["reconstructOperation"] or event.get("sourceNamespace")!=pins["surfaceNamespace"]
                or event.get("sourceRevision")!=pins["surfaceRevision"]):
            _fail("depth reconstruction was not dispatched by the exact enrolled E03 operation")
        values=exact_pointer(steps[stage]["result"],"/result/objects/1/payload/depthSources")
        expected=[r for r in captures if stage=="reconstruct" or r["originalResource"] not in withheld]
        if not isinstance(values,list) or len(values)!=len(expected):
            _fail("actual staged depth inputs omitted or leaked the independently withheld originals")
        seen[stage]=[]
        for row,want in zip(values,expected,strict=True):
            budget.charge(work=128)
            handle=row.get("handle",{})
            if (handle.get("object")!=want["originalResource"] or row.get("sha256")!=want["sha256"]
                    or row.get("resourcePin",{}).get("sha256")!=want["sha256"]
                    or any(handle.get(k)!=attached[k] for k in ("namespace","revision","lease","lease_epoch","generation"))):
                _fail("the actual producer consumed different originals from the independently reopened depth evidence")
            seen[stage].append(row["sha256"])
    limits=truth["wp04Geometry"]["hinge"]
    control={**scope["construction"],**{key:limits[key] for key in ("maximumDecodedPoseErrorMetres","minimumRealPinMovementMetres")}}
    first,edited=constructed["poses"][:2]
    report=_hinge_edit(constructed,first,edited,control,budget)
    _hinge_edit(constructed,first,edited,{**control,"fixedComponent":control["otherFixed"]},budget)
    return {**report,"fixedCounterpartUnchanged":True,"actualProvisionalSources":seen["reconstruct:0"],
            "actualResolvedSources":seen["reconstruct"],"actualSurfaceNamespace":native["receiversBefore"]["surface"]["namespace"]}


def ordinary_d09_trial(*,authority,attachment,captures,accepted_assembly,construct_settings,reconstruction_settings,
                       readers,truth,equation_tolerances,owner_policy,max_input_bytes,provisional_reconstruction,bearing_verification):
    """Compile the real enrolled camera/geometry chain, never inject evaluator truth.

    Actual original bytes are independently opened from their native owner.
    The E03 producer gets exact resource references through its live clip,
    not the independent depth predictions, topology assertions, or ray truth.
    """
    required={"originalNamespace","originalRevision","originalManifest","surfaceNamespace","surfaceRevision",
              "constructOperation","reconstructOperation"}
    if (not isinstance(authority,dict) or set(authority)!=required or any(
            not isinstance(value,str) or not value for value in authority.values())
            or not all(_sha(authority[k]) for k in ("originalRevision","originalManifest","surfaceRevision"))
            or authority["originalNamespace"]==authority["surfaceNamespace"]
            or not authority["constructOperation"].startswith("produce/axis-assembly/")
            or not authority["reconstructOperation"].startswith("produce/")
            or authority["constructOperation"]==authority["reconstructOperation"]):
        _fail("exact separately signed E03 and original source operations")
    if (not isinstance(attachment,dict) or attachment.get("method")!="clipAttach"
            or any(attachment.get(key)!=authority[field] for key,field in (
                ("namespace","originalNamespace"),("revision","originalRevision"),("manifestChunk","originalManifest")))
            or not isinstance(attachment.get("policy"),dict) or not attachment["policy"].get("activeLease")):
        _fail("original calibration and resource access must use a real authorized exact E03 clip")
    if (not isinstance(captures,list) or not 2<=len(captures)<=64
            or not isinstance(truth,dict) or {"wp04D09BracketAdverse","worked","wp04D09Authority","wp04SpatialAdmission","wp04D09BearingOriginals"}&truth.keys()):
        _fail("actual source and independent gates are separately frozen")
    if (not isinstance(accepted_assembly,dict) or accepted_assembly.get("schema")!="asterion.native-axis-assembly/1"
            or not isinstance(accepted_assembly.get("components"),list) or not isinstance(accepted_assembly.get("radialInterfaces"),list)):
        _fail("actual metric axis assembly must supply editable independently measurable native parts")
    forbidden={"revision","nativeInputs","nativeSurfaceCorrection","directDepthConstruction","solidReconstruction"}
    if (not isinstance(construct_settings,dict) or set(construct_settings)!={"seed"}
            or not isinstance(reconstruction_settings,dict) or "seed" not in reconstruction_settings
            or forbidden&reconstruction_settings.keys() or not isinstance(provisional_reconstruction,dict)
            or set(provisional_reconstruction)!={"preset","withheldSourceObjects"}):
        _fail("positive and adverse use the same owned seed; reconstruction only uses enrolled depth controls and actual originals")
    resolved_preset=reconstruction_settings.get("directDepthPreset")
    provisional_preset=provisional_reconstruction["preset"]
    withheld=provisional_reconstruction["withheldSourceObjects"]
    if (not all(isinstance(v,str) and v and v not in {"auto","selected-depth"}
                for v in (resolved_preset,provisional_preset))
            or resolved_preset==provisional_preset or not isinstance(withheld,list) or not withheld
            or not all(isinstance(v,str) and v for v in withheld) or len(set(withheld))!=len(withheld)):
        _fail("the two actual independently enrolled depth presets must preserve the provisional/selection boundary")
    withheld=set(withheld)
    bearing_fields={"joint","maximumOriginalPointErrorMetres","maximumPoseResidualMetres",
                    "maximumOriginalAngleDifferenceRadians","originals","pairs"}
    if (not isinstance(bearing_verification,dict) or set(bearing_verification)!=bearing_fields
            or not isinstance(bearing_verification["joint"],str) or not bearing_verification["joint"]
            or not isinstance(bearing_verification["originals"],list) or not 1<=len(bearing_verification["originals"])<=64
            or not isinstance(bearing_verification["pairs"],list) or not 1<=len(bearing_verification["pairs"])<=64):
        _fail("real depth bearing verification needs independently chosen recovered shaft originals")
    depth=deepcopy(truth)
    geometry=depth.get("wp04Geometry")
    hinge=geometry.get("hinge") if isinstance(geometry,dict) else None
    if not isinstance(hinge,dict) or hinge.get("joint",bearing_verification["joint"])!=bearing_verification["joint"]:
        _fail("the reimported hinge and original bearing observations must use the same enrolled joint")
    hinge["joint"]=bearing_verification["joint"]
    reference=depth.get("wp04DepthReconstruction")
    if not isinstance(reference,dict) or not isinstance(reference.get("captures"),list) or len(reference["captures"])!=len(captures) or type(reference.get("maximumBytes")) is not int:
        _fail("all actual originals need separate discoverable independent rays")
    roles=set();ids=set();hashes=set()
    stage=[]
    pinned=[]
    provisional_handles=[]
    provisional_fit=set()
    actually_withheld=set()
    attached="d09-attach-depth"
    for index,(source,witness) in enumerate(zip(captures,reference["captures"],strict=True)):
        if (not isinstance(source,dict) or set(source)!={"object","sha256","bytes","role"}
                or not isinstance(witness,dict) or not isinstance(source["object"],str)
                or not source["object"].startswith(authority["originalNamespace"]+":") or source["object"] in ids
                or not _sha(source["sha256"]) or source["sha256"] in hashes
                or type(source["bytes"]) is not int or not 0<source["bytes"]<=min(reference["maximumBytes"],2**31)
                or source["role"] not in ("fit","heldout") or source["role"]!=witness.get("role")
                or source["sha256"]!=witness.get("sha256")):
            _fail("the disjoint original-resource census must match its separately authorized metric evidence")
        roles.add(source["role"]);ids.add(source["object"]);hashes.add(source["sha256"])
        name="depth:"+str(index)
        witness.update(step=name,pointer="/info",originalResource=source["object"],originalBytes=source["bytes"])
        stage.append({"request":{"method":"nativeQuery","operation":"resourceInfo",
            "revision":authority["originalRevision"],"id":source["object"]}})
        pinned.append({"namespace":_seen(name,"/namespace"),"revision":_seen(name,"/revision"),
            "lease":_seen(attached,"/lease"),"lease_epoch":_seen(attached,"/lease_epoch"),
            "generation":_seen(attached,"/generation"),"object":source["object"]})
        # The producer sees only the exact locator and its separately admitted
        # lease. The independent observer opens and hashes the actual bytes
        # later from that file, without retaining byte arrays in the journal.
        if source["object"] in withheld:
            if source["role"]!="heldout":
                _fail("an original used for constructive fitting cannot become the withheld interior evidence")
            actually_withheld.add(source["object"])
        else:
            provisional_handles.append(pinned[-1])
            provisional_fit.add(source["role"])
    if roles!={"fit","heldout"} or provisional_fit!={"fit","heldout"} or actually_withheld!=withheld:
        _fail("both stages need original partitioned fit and heldout views, with the extra interior originals withheld from stage one")
    alternate=deepcopy(bearing_verification)
    alternate["originals"]={}
    for index,source in enumerate(bearing_verification["originals"]):
        if (not isinstance(source,dict) or set(source)!={"object","sha256","bytes"}
                or not isinstance(source["object"],str) or not source["object"].startswith(authority["originalNamespace"]+":")
                or source["object"] in ids or not _sha(source["sha256"]) or source["sha256"] in hashes
                or type(source["bytes"]) is not int or not 0<source["bytes"]<=reference["maximumBytes"]):
            _fail("actual moved shaft captures must have separate original signed resource identities from reconstruction")
        ids.add(source["object"]);hashes.add(source["sha256"])
        name="depth" if index==len(bearing_verification["originals"])-1 else "depth:"+str(len(captures)+index)
        stage.append({"request":{"method":"nativeQuery","operation":"resourceInfo",
            "revision":authority["originalRevision"],"id":source["object"]}})
        alternate["originals"][source["sha256"]]={"sha256":source["sha256"],"step":name,"pointer":"/info",
            "originalResource":source["object"],"originalBytes":source["bytes"]}
    referenced_alternates=set()
    available={c["sha256"]:c for c in reference["captures"] if c.get("role")=="heldout"}
    for pair in bearing_verification["pairs"]:
        if (not isinstance(pair,dict) or set(pair)!={"reference","alternate"}
                or any(not isinstance(point,dict) or set(point)!={"sha256","pixel"} or not _sha(point["sha256"])
                       or not isinstance(point["pixel"],list) or len(point["pixel"])!=2
                       or any(type(n) is not int or n<0 for n in point["pixel"]) for point in pair.values())):
            _fail("independent bearing pose proof needs actual held-out source pixel selectors")
        a,z=pair["reference"]["sha256"],pair["alternate"]["sha256"]
        if a not in available or z not in alternate["originals"]:
            _fail("the nonzero original bearing pose must check separately enrolled rest and moved originals")
        referenced_alternates.add(z)
        alternate["originals"][a]=deepcopy(available[a])
    if not referenced_alternates or len(referenced_alternates)!=len(bearing_verification["originals"]):
        _fail("alternate shaft original discovery cannot include unreferenced evidence")
    alternate.update(maximumBytes=reference["maximumBytes"],maximumPixels=reference["maximumPixels"],frame=reference["frame"])
    depth["wp04D09BearingOriginals"]=alternate
    hidden=depth.get("wp04HiddenDepthAlternatives")
    if not isinstance(hidden,dict) or hidden.get("provisionalStep") not in (None,"reconstruct:0"):
        _fail("the independent hidden hypotheses must address the actual first native reconstruction")
    hidden["provisionalStep"]="reconstruct:0"
    constructive={"method":"nativeInvoke","operation":authority["constructOperation"],
        "inputs":{"revision":authority["surfaceRevision"],**deepcopy(construct_settings),"assembly":deepcopy(accepted_assembly)}}
    parts=accepted_assembly["components"]
    interfaces=accepted_assembly["radialInterfaces"]
    if len(interfaces)!=1 or not isinstance(interfaces[0],dict) or not all(isinstance(part,dict) for part in parts):
        _fail("the admitted bracket needs independent plate, pin and bore with one measured clearance")
    shapes=[part.get("shape") for part in parts]
    if shapes.count("sleeve")!=1 or shapes.count("shaft")!=1 or shapes.count("box")!=1:
        _fail("actual native D09 bracket parts are missing or aliased")
    sleeve=shapes.index("sleeve")
    shaft=shapes.index("shaft")
    plate=parts[shapes.index("box")]
    if (interfaces[0].get("outerComponent")!=parts[sleeve].get("id")
            or interfaces[0].get("innerComponent")!=parts[shaft].get("id")
            or not any(abs(number(n)-Fraction(24,100))<=Fraction(1,10**12) for n in (plate.get("dimensionsMetres") if isinstance(plate.get("dimensionsMetres"),list) else ()))):
        _fail("preserve actual independent .24m plate, fixed shaft and bore native bindings")
    roots=("/inputs/assembly/components/"+str(sleeve)+"/innerRadiusMetres",
           "/inputs/assembly/components/"+str(shaft)+"/radiusMetres",
           "/inputs/assembly/radialInterfaces/0/minimumRadialClearanceMetres")
    for path,expected in zip(roots,(Fraction(14,1000),Fraction(10,1000),Fraction(3,1000)),strict=True):
        if abs(number(exact_pointer(constructive,path))-expected)>Fraction(1,10**12):
            _fail("the actual positive assembly request must use the worked physical dimensions")
    adverse=deepcopy(constructive)
    _replace_pointer(adverse,roots[0],.012)
    depth["wp04D09BracketAdverse"]={"acceptedRequest":deepcopy(constructive),"probedRadiusPointer":roots[0],
        "fixedShaftRadiusPointer":roots[1],"fixedClearancePointer":roots[2],"maximumRequestBytes":min(max_input_bytes,8<<20)}
    reconstruct={"method":"nativeInvoke","operation":authority["reconstructOperation"],"inputs":{
        **deepcopy(reconstruction_settings),"revision":authority["surfaceRevision"],"nativeInputs":{"depth":pinned}}}
    provisional=deepcopy(reconstruct)
    provisional["inputs"]["directDepthPreset"]=provisional_preset
    provisional["inputs"]["nativeInputs"]["depth"]=provisional_handles
    readers=deepcopy(readers)
    depth["wp04D09Authority"]={"pins":deepcopy(authority),"lease":attachment["policy"]["activeLease"],
        "withheld":sorted(withheld),"construction":_construction_edit(accepted_assembly,readers["constructed-glb"],prepare=True)}
    result=compile_spatial_qualification("D09",stages={
        "depth":stage,"construct":[{"request":constructive}],"adverse":[{"request":adverse,"expectedError":"E_EVIDENCE"}],
        "reconstruct":[{"request":provisional},{"request":reconstruct}]},
        exports={name:{"kind":"inline-codec","pointer":"/result/artifacts/0"}
                 for name in ("constructed-glb","reconstructed-glb")},
        readers=readers,truth=depth,equation_tolerances=equation_tolerances,owner_policy=owner_policy,
        max_input_bytes=max_input_bytes,d09_attachment=attachment)
    return result
