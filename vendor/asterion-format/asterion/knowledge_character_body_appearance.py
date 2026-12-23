"""Resolve a retained K01 diffuse field and fresh, registered body checks."""
from .knowledge_character_hidden_texture import hidden_texture_functions, prepare_hidden_texture
from .knowledge_providers import At, Both, C, Call, G, L, Len, Q, R, Require, V, fail, finite
from .owned.production_native import scoped_request
from .owned.resolver_native import const, get


_SCHEMA="asterion.character-retained-body-appearance-policy/1"
_CAPTURE="asterion.character-assembled-bare-body-appearance-check/1"

_DIRECT="asterion.character-direct-measured-bare-body-appearance-policy/1"


def prepare_direct_body_appearance(raw,membership,authorized,occupied):
    if any(raw.get(name) is not None for name in ("retainedField","retainedFieldDigest","produceFieldEvidenceRoot")):
        fail("unscoped_character_body_appearance","Select one body source mode: direct observation, source-chart transfer, or retained-field reopening")
    root=raw.get("fitFieldEvidenceRoot")
    if not isinstance(root,str) or not 1<=len(root)<=256 or root not in authorized or root in occupied:
        fail("unscoped_character_body_appearance","Name the allowed new measured-body resource identity, distinct from all originals")
    scoped={"characterForm":membership["characterForm"],"registeredStateSha256":membership["registeredPoseSha256"]}
    policy,captures=prepare_hidden_texture({**raw,"maximumChartQueries":1},authorized,{*occupied,root},scoped,
        source_schema=_DIRECT,assembled_body=True)
    policy.update(component=membership["component"],bareConfigurationSha256=membership["bareConfigurationSha256"],
        fitFieldEvidenceRoot=root,captureSchema=_CAPTURE)
    return policy,{"retainedField":None,"captures":captures}


def prepare_body_appearance(raw,membership,authorized,already_used,*,pose_replay=False):
    if raw is None:
        return None,None
    if not pose_replay and isinstance(raw,dict) and raw.get("schema")==_DIRECT:
        return prepare_direct_body_appearance(raw,membership,authorized,already_used)
    if not isinstance(raw,dict) or raw.get("schema")!=_SCHEMA:
        fail("unscoped_character_body_appearance","Independent body appearance requires an actual separate retained field and fresh same-state originals")
    seen=set(already_used)

    def number(record,field,lo,hi):
        value=record.get(field)
        if type(value) is not int or not lo<=value<=hi:
            fail("invalid_character_body_appearance","Require explicit bounded stored-field and original RGB-D observation work",field=field)
        return value

    def real(record,field,hi):
        value=finite(record.get(field))
        if not 0<value<=hi:
            fail("invalid_character_body_appearance","Require explicit calibrated body surface sample and appearance tolerance",field=field)
        return value

    def digest(value):
        if not isinstance(value,str) or len(value)!=64 or any(c not in "0123456789abcdef" for c in value):
            fail("unscoped_character_body_appearance","Exact original, retained field and assembled body byte digests are required")
        return value

    def fresh(value,is_root):
        if (not isinstance(value,str) or not 1<=len(value)<=256 or value in seen
                or is_root and value not in authorized):
            fail("unscoped_character_body_appearance","Do not use unapproved or repeated originals as a fresh independent body appearance check")
        seen.add(value)
        return value

    def handle(value):
        required=("namespace","revision","object")
        optional=("lease","lease_epoch","generation","selector","binding")
        if (not isinstance(value,dict) or any(not isinstance(value.get(k),str) or not value[k] for k in required)
                or value["revision"]=="self" or not value["object"].startswith(value["namespace"]+":")):
            fail("unscoped_character_body_appearance","Require exact immutable authorized field, camera and original resource handles")
        identity=tuple(value[k] for k in required)
        if identity in seen:
            fail("unscoped_character_body_appearance","Distinct original and verification handles may not be reused")
        seen.add(identity)
        return {key:value[key] for key in required+optional if value.get(key) is not None}

    policy={"schema":_SCHEMA,"captureSchema":_CAPTURE,"characterForm":membership["characterForm"],
        "registeredStateSha256":membership["registeredPoseSha256"],"bareConfigurationSha256":membership["bareConfigurationSha256"],
        "component":membership["component"],"calibrationSha256":digest(raw.get("calibrationSha256")),
        "maximumSourceVertices":number(raw,"maximumSourceVertices",3,1_048_576),
        "maximumSourceFaces":number(raw,"maximumSourceFaces",1,1_048_576),
        "maximumDegree":number(raw,"maximumDegree",1,12),
        "maximumBindings":number(raw,"maximumBindings",1,262_144),
        "maximumPixelsPerView":number(raw,"maximumPixelsPerView",1,16_777_216),
        "maximumAggregatePixels":number(raw,"maximumAggregatePixels",1,67_108_864),
        "maximumAggregateEncodedBytes":number(raw,"maximumAggregateEncodedBytes",2,128<<20),
        "maximumComparedSamples":number(raw,"maximumComparedSamples",1,4_194_304),
        "minimumIndependentChecks":number(raw,"minimumIndependentChecks",1,12),
        "coverageSubdivisions":number(raw,"coverageSubdivisions",2,12),
        "minimumSamplesPerCell":number(raw,"minimumSamplesPerCell",1,16),
        "maximumRegistrationErrorMetres":real(raw,"maximumRegistrationErrorMetres",0.1),
        "maximumDepthIntervalMetres":real(raw,"maximumDepthIntervalMetres",0.2),
        "maximumPixelLocalizationError":real(raw,"maximumPixelLocalizationError",0.499),
        "maximumCalibratedChannelUncertainty":real(raw,"maximumCalibratedChannelUncertainty",0.1),
        "maximumHeldoutChannelError":real(raw,"maximumHeldoutChannelError",1.),
    }
    mode=raw.get("independentCoverageMode","whole-face-per-view")
    if mode not in ("whole-face-per-view","each-cell-across-views"):
        fail("invalid_character_body_appearance","Independent appearance coverage needs an explicit whole-face or per-cell verification policy")
    if "independentCoverageMode" in raw:
        policy["independentCoverageMode"]=mode
    if "maximumSharedEdgeChannelDifference" in raw:
        policy["maximumSharedEdgeChannelDifference"]=real(raw,"maximumSharedEdgeChannelDifference",1.)
    if policy["maximumCalibratedChannelUncertainty"]>=policy["maximumHeldoutChannelError"]:
        fail("invalid_character_body_appearance","The independent channel residual tolerance cannot be less than the measurement uncertainty")
    tolerance=raw.get("maximumOrientedMaterialCorrespondenceMetres")
    correspondence=raw.get("orientedMaterialCorrespondenceEvidence")
    if tolerance is not None or correspondence is not None:
        if (pose_replay or not isinstance(raw.get("retainedField"),dict)
                or not isinstance(correspondence,list) or not 1<=len(correspondence)<=64):
            fail("unscoped_character_body_appearance","Bounded material correspondence needs an exact earlier field and separately authorized correspondence evidence")
        policy["maximumOrientedMaterialCorrespondenceMetres"]=real(raw,"maximumOrientedMaterialCorrespondenceMetres",0.1)
        policy["orientedMaterialCorrespondenceEvidence"]=[fresh(root,True) for root in correspondence]
    source=raw.get("retainedField")
    output_root=raw.get("produceFieldEvidenceRoot")
    if pose_replay:
        if source is not None or output_root is not None or raw.get("retainedFieldDigest") is not None:
            fail("unscoped_character_body_appearance","A posed check uses the exact already accepted rest chart, never a competing appearance fit")
        field=None
    elif output_root is not None:
        if source is not None or raw.get("retainedFieldDigest") is not None:
            fail("unscoped_character_body_appearance","Select either enrolled retained-field reopening or bounded first production")
        field=None
        policy["produceFieldEvidenceRoot"]=fresh(output_root,True)
        policy["retainedFieldRoot"]=policy["produceFieldEvidenceRoot"]
        if raw.get("bodyGeometryDigest") is not None:
            policy["bodyGeometryDigest"]=digest(raw["bodyGeometryDigest"])
    else:
        if not isinstance(source,dict):
            fail("unscoped_character_body_appearance","A retained body appearance field cannot be substituted by a caller claim")
        field={"evidenceRoot":fresh(source.get("evidenceRoot"),True),"handle":handle(source.get("witness"))}
        policy["retainedFieldRoot"]=field["evidenceRoot"]
        policy["retainedFieldDigest"]=digest(raw.get("retainedFieldDigest"))
        policy["bodyGeometryDigest"]=digest(raw.get("bodyGeometryDigest"))
    captures=raw.get("captures")
    if not isinstance(captures,list) or not policy["minimumIndependentChecks"]<=len(captures)<=12:
        fail("unscoped_character_body_appearance","Require independently measured alternate heldout RGB-D originals")
    cap_specs,cap_pins=[],{}
    total=0
    for v in captures:
        if not isinstance(v,dict):
            fail("unscoped_character_body_appearance","A camera pin needs actual signed independent heldout capture authority")
        root=fresh(v.get("evidenceRoot"),True)
        spec={"evidenceRoot":root,"partition":"heldout","witness":handle(v.get("witness"))}
        pin={"partition":"heldout"}
        for label in ("color","depth"):
            record=v.get(label)
            if not isinstance(record,dict):
                fail("unscoped_character_body_appearance","Each independently measured heldout source needs color and first-hit depth")
            key=fresh(record.get("sourceRoot"),True)
            sha=fresh(digest(record.get("sha256")),False)
            n=number(record,"encodedBytes",1,64<<20)
            total+=n
            pin[label]={"sourceRoot":key,"sha256":sha,"encodedBytes":n}
            spec[label]={**pin[label],**handle(record.get("handle"))}
        cap_specs.append(spec)
        cap_pins[root]=pin
    if total>policy["maximumAggregateEncodedBytes"]:
        fail("invalid_character_body_appearance","All exact RGB-D check originals must fit the aggregate grant before reads")
    policy["capturePins"]=cap_pins
    preview=raw.get("preview")
    if preview is not None:
        if not isinstance(preview,dict):
            fail("invalid_character_body_appearance","Optional independently checked native body texture preview needs geometry and precision limits")
        policy["preview"]={key:number(preview,key,1,hi) for key,hi in (
            ("maximumSubdivisions",128),("maximumTriangles",1_000_000),("maximumVertices",1_000_000))}
        policy["preview"].update(maximumLinearColorError=real(preview,"maximumLinearColorError",1.),
            maximumCoordinateErrorMetres=real(preview,"maximumCoordinateErrorMetres",0.1))
    return policy,{"retainedField":field,"captures":cap_specs}


def body_appearance_functions(policy,sources):
    functions=hidden_texture_functions(policy,sources["captures"],capture_schema=_CAPTURE)
    req=V("bodyAppearanceRequest")
    if sources["retainedField"] is None:
        functions["hull.body-appearance.all"]={"parameters":["bodyAppearanceRequest"],
            "body":R(retainedField=C(None),captures=Call("completion.texture.all",req))}
        return functions
    mounted=C(sources["retainedField"]["handle"])
    lookup={"op":"native.query","request":scoped_request(mounted,operation=const("get"),kind=const("objects"),
        id=get(mounted,"/object"),pointer=const("/payload"))}
    found=V("retainedBodyField")
    fields=("characterForm","bodyGeometryDigest","retainedFieldDigest","registeredStateSha256","bareConfigurationSha256","component")
    functions["hull.body-appearance.all"]={"parameters":["bodyAppearanceRequest"],"body":L([
        ("fieldReply",lookup),
        ("retainedBodyField",G(At(Require(Both(G(V("fieldReply"),"/complete"),Q("eq",Len(G(V("fieldReply"),"/records")),C(1))),
            G(V("fieldReply"),"/records"),"actual-exact-authorized-retained-K01-body-field"),C(0)),"/value")),
        ("scope",Require(Both(Q("eq",G(found,"/schema",C(None)),C("asterion.character-retained-body-diffuse-field/1")),
            Q("eq",G(found,"/frame",C(None)),G(req,"/frame")),
            Q("eq",G(found,"/evidenceRoot",C(None)),C(policy["retainedFieldRoot"])),
            *[Q("eq",G(found,"/"+key,C(None)),C(policy[key])) for key in fields]),C(True),
            "exact-same-pose-bare-body-retained-field-before-new-verification-reads")),
    ],R(retainedField=found,captures=Call("completion.texture.all",req)))}
    return functions


def prepare_attached_body_appearance(raw,attachment,authorized,occupied,occupied_handles):
    """Enroll an actual composed-rest field and independent heldout pose RGB-D."""
    schema="asterion.character-attached-body-material-replay-policy/1"
    if not isinstance(raw,dict) or raw.get("schema")!=schema or not isinstance(raw.get("rest"),dict) or not isinstance(raw.get("heldoutPose"),dict):
        fail("unscoped_character_attached_body_material","Require the actual same-body rest field and separate posed material observations")
    seen=set(occupied)
    handles=set(occupied_handles)
    def consume_sources(policy,sources):
        pins=set()
        for root,row in policy["capturePins"].items():
            pins.add(root)
            for role in ("color","depth"):
                pins.update((row[role]["sourceRoot"],row[role]["sha256"]))
        for key in ("fitFieldEvidenceRoot","retainedFieldRoot"):
            if key in policy:
                pins.add(policy[key])
        pins.update(policy.get("orientedMaterialCorrespondenceEvidence",()))
        if pins & seen:
            fail("unscoped_character_attached_body_material","Rest and pose material captures cannot reuse any original geometry, rig or texture source identity")
        seen.update(pins)
        def walk(v):
            if isinstance(v,dict):
                if all(key in v for key in ("namespace","revision","object")):
                    identity=tuple(v[key] for key in ("namespace","revision","object"))
                    if identity in handles:
                        fail("unscoped_character_attached_body_material","Each original capture and retained field handle must have separate authority")
                    handles.add(identity)
                else:
                    for item in v.values():
                        walk(item)
            elif isinstance(v,list):
                for item in v:
                    walk(item)
        walk(sources)
    rest=raw["rest"]
    if rest.get("produceFieldEvidenceRoot") is not None:
        fail("unscoped_character_attached_body_material","Select a direct independent rest acquisition or reopen an already retained attached-body field")
    membership={key:attachment[key] for key in ("characterForm","component","registeredPoseSha256","bareConfigurationSha256")}
    rp,rs=prepare_body_appearance(rest,membership,authorized,seen)
    consume_sources(rp,rs)
    posed=raw["heldoutPose"]
    sha=posed.get("registeredPoseSha256")
    if not isinstance(sha,str) or len(sha)!=64 or any(v not in "0123456789abcdef" for v in sha) or sha==membership["registeredPoseSha256"]:
        fail("unscoped_character_attached_body_material","Pin the actual distinct heldout rig pose that the independent original RGB-D captures observe")
    pp,ps=prepare_body_appearance(posed,{**membership,"registeredPoseSha256":sha},authorized,seen,pose_replay=True)
    consume_sources(pp,ps)
    if rp["calibrationSha256"]!=pp["calibrationSha256"]:
        fail("unscoped_character_attached_body_material","Compare the same calibrated diffuse quantity in rest and posed observations")
    return {"schema":schema,"rest":rp,"heldoutPose":pp},{"rest":rs,"heldoutPose":ps}


def editable_rest_appearance_functions(policy,sources):
    readers=body_appearance_functions(policy,sources)
    names={name:"completion.editable-rest-appearance."+name for name in readers}
    def rewrite(value):
        if isinstance(value,str):
            return names.get(value,value)
        if isinstance(value,list):
            return [rewrite(item) for item in value]
        if isinstance(value,dict):
            return {key:rewrite(item) for key,item in value.items()}
        return value
    return {names[name]:rewrite(body) for name,body in readers.items()},names["hull.body-appearance.all"]


def attached_body_appearance_functions(policy,sources):
    """Keep independently enrolled rest, posed and hidden-patch readers distinct."""
    functions={}
    entries={}
    for role in ("rest","heldoutPose"):
        local=body_appearance_functions(policy[role],sources[role])
        names={name:"completion.attached-material."+role+"."+name for name in local}
        def rewrite(v):
            if isinstance(v,str):
                return names.get(v,v)
            if isinstance(v,list):
                return [rewrite(item) for item in v]
            if isinstance(v,dict):
                return {key:rewrite(item) for key,item in v.items()}
            return v
        functions.update({names[name]:rewrite(body) for name,body in local.items()})
        entries[role]=names["hull.body-appearance.all"]
    return functions,entries
