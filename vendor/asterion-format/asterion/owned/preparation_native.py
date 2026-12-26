"""Owned native raw-source preparation used by initial corpus acquisition.

These are real programs over existing codec/tokenizer/native-query exports.
They retain original source pins, exact selections and padding validity. No
generated observation or missing label becomes an independent target.
"""
from __future__ import annotations

from copy import deepcopy
from fractions import Fraction
import math
from .contracts import OwnedFault
from .resolver_native import const, var, record, get, at, bind, call, compare, branch, map_, array, merge, require, native_role
from .production_native import length, integer, native_invocation, resource_functions, scoped_request
from .construction_native import and_, or_, range_
from .observation_native import window_functions, product
from .image_window_native import image_window_functions
from .audio_window_native import audio_window_functions
from .video_window_native import video_window_functions


def preparation_contract(name):
    return {"id": name + "/1", "version": 1, "owner_revision": "self",
        "inputs": {name: native_role("asterion:acquisition-source-" + name, "native:record")
                   for name in ("resource", "selection", "revision")},
        "outputs": {name: native_role("asterion:actual-acquisition-" + name, "native:record")
                    for name in ("fields", "source", "sourceRevision", "canonicalWrite", "empiricalTruthNotInvented")},
        "effects": [], "preconditions": [], "postconditions": [], "numeric_policy": "strict-reference-v1",
        "fidelity": {}, "reference_checks": ["actual-original-source", "exact-selection", "explicit-padding-validity"],
        "applicability": "authorized-native-acquisition-source"}


def tokenizer_from_context(context, *, maximum_tokens):
    if context.get("origin") != "asterion-developed" or not context.get("tokenizer") or type(maximum_tokens) is not int or maximum_tokens <= 1:
        raise OwnedFault("unavailable_preparation", "Native acquisition text needs its actual owned tokenizer and extent")
    return {"version": 1, "origin": "asterion-developed", "numerical_policy": "strict-reference-v1",
        "encode_only": True, "token_capacity": maximum_tokens,
        "context_encode": {"input": "text", "textOnly": True}, "tokenizer": deepcopy(context["tokenizer"])}


_SPATIAL_FIELDS=("positions","normals","texcoords","topology","faceArea","positionValid","normalValid","texcoordValid","faceValid")


def spatial_patch_policy(value):
    required={"maximumVertices","maximumFaces","maximumNodes"}
    if (not isinstance(value,dict) or set(value)!=required or
            any(type(n) is not int or not 1<=n<=2**31 for n in value.values()) or
            not 3<=value["maximumVertices"]<=2**24):
        raise OwnedFault("invalid_geometry_preparation","Geometry curriculum needs signed vertex, face and scene grants; retained indices must be exactly representable")
    return deepcopy(value)


def spatial_patch_preparation(operation,source,*,node,primitive,first_face,face_count,frame,field_prefix="geometry"):
    """Build an actual corpus preparation, not authored values for its tensors."""
    if (not all(isinstance(v,str) and v for v in (operation,source,field_prefix))
            or not operation.startswith("acquire/prepare/observe/geometry/")
            or any(type(n) is not int or n<0 for n in (node,primitive,first_face,face_count)) or not face_count
            or frame not in ("original-accessor","original-active-world-metres")):
        raise OwnedFault("invalid_geometry_preparation","Select an actual signed original GLB source and finite face window")
    return {"operation":operation,"source":source,"selection":{"geometryPatch":{
            "schema":"asterion.original-spatial-patch/1","node":node,"primitive":primitive,
            "firstFace":first_face,"faceCount":face_count,"frame":frame}},
        "fields":{field_prefix+"."+name:"/"+name for name in _SPATIAL_FIELDS}}

def spatial_auto_patch_preparation(operation,source,*,first_window=0,field_prefix="geometry"):
    """Automatic spatial curriculum over the original's actual active faces.
    The native preparation partitions the decoded primitive topology and
    advances across genuine windows on successive corpus visits."""
    if (not all(isinstance(v,str) and v for v in (operation,source,field_prefix))
            or not operation.startswith("acquire/prepare/observe/geometry/")
            or type(first_window) is not int or not 0<=first_window<2**64):
        raise OwnedFault("invalid_geometry_preparation","Select an actual signed original GLB and native patch operation")
    return {"operation":operation,"source":source,
            "selection":{"geometryPatch":{"schema":"asterion.original-spatial-patch-auto/1","window":first_window},
                         "geometryVisitSchedule":"per-corpus-epoch"},
            "fields":{field_prefix+"."+name:"/"+name for name in _SPATIAL_FIELDS}}


_GEOMETRY_EVENT_FIELDS=("brief_tokens","tokens","targets","vertices","joints","vertex_target",
    "joint_parent_target","coordinates","coordinates_valid","normals","normals_valid","uv","uv_valid",
    "material","material_valid","joint","joint_valid","skin_weights","skin_weights_valid")


def geometry_corpus_preparation_profiles(plans):
    """Match the exact full E03 graph shape to its original GLB preparation.
    No generic E09 observation extent is substituted for geometry curriculum."""
    for plan in plans:
        template=plan.get("geometry_corpus_template")
        if template is None:continue
        operation=plan["operation"]
        label=operation.removeprefix("construct/architecture/E03/").removesuffix("/geometry-corpus")
        parent=next((v for v in plans if v.get("modality")=="geometry" and
            v.get("kind")=="native-source-observation" and v.get("operation")=="observe/geometry/"+label),None)
        if parent is None:
            raise OwnedFault("incomplete_geometry_corpus","Full E03 geometry has no exact original GLB decoder")
        source=template["architecture"]["source"]
        policy=source["geometryCorpusPreparations"]
        descriptor={**parent,"geometry_events":policy["events"],"geometry_views":policy["views"],"geometry_surface":policy["surface"],"geometry_texture":policy["texture"]}
        yield operation,descriptor,"acquire/prepare/"+parent["operation"]+"/geometry-corpus",source["geometryProfile"]


def geometry_event_policy(value):
    required={"maximumVertices","maximumFaces","maximumNodes","tokenCapacity","jointCapacity","briefCapacity"}
    if (not isinstance(value,dict) or set(value)!=required or
            any(type(n) is not int or not 1<=n<=2**31 for n in value.values()) or
            value["maximumVertices"]<3 or value["briefCapacity"]<2 or
            value["tokenCapacity"]<value["jointCapacity"]+11):
        raise OwnedFault("invalid_geometry_preparation","Geometry events require actual signed model tensor and complete face-window capacities")
    spatial_patch_policy({k:value[k] for k in ("maximumVertices","maximumFaces","maximumNodes")})
    return deepcopy(value)


def geometry_event_preparation(operation,source,*,first_window=0):
    """Actual E03 autoregressive geometry tensors; no caller-provided plans or labels."""
    if (not isinstance(operation,str) or not operation.startswith("acquire/prepare/observe/geometry/") or
            not isinstance(source,str) or not source or type(first_window) is not int or not 0<=first_window<2**64):
        raise OwnedFault("invalid_geometry_preparation","Exact signed geometry event source and native window required")
    return {"operation":operation,"source":source,
            "selection":{"geometryEvents":{"schema":"asterion.original-spatial-patch-auto/1","window":first_window},
                         "geometryVisitSchedule":"per-corpus-epoch"},
            "fields":{name:"/"+name for name in _GEOMETRY_EVENT_FIELDS}}


def geometry_view_policy(value):
    required={"events","reference","depth","render"}
    if not isinstance(value,dict) or set(value) not in (required,required|{"surface","solidPolicy"}):
        raise OwnedFault("invalid_geometry_preparation","Actual derived geometry view and render profile required")
    geometry_event_policy(value["events"])
    for key,fields in (("reference",{"height","width","views","channels"}),("depth",{"height","width","views"})):
        row=value[key]
        if (not isinstance(row,dict) or set(row)!=fields or
                any(type(n) is not int or not 1<=n<=2**31 for n in row.values())):
            raise OwnedFault("invalid_geometry_preparation","Exact geometry reference/depth tensor extent")
    if value["reference"]["channels"] not in (3,4):
        raise OwnedFault("invalid_geometry_preparation","Geometry reference encoder is RGB or RGBA")
    if not isinstance(value["render"],dict) or not value["render"]:
        raise OwnedFault("invalid_geometry_preparation","Signed original model renderer capacity required")
    if "surface" in value:
        geometry_surface_policy(value["surface"])
        from .geometry_poisson_native import poisson_policy
        poisson_policy(value["solidPolicy"])
    return deepcopy(value)


def geometry_view_preparation(operation,source,*,first_window=0,kind="reference"):
    if kind not in ("reference","depth","correspondence","solid","surface-reference"):
        raise OwnedFault("invalid_geometry_preparation","Geometry derived study role")
    recipe=geometry_event_preparation(operation,source,first_window=first_window)
    recipe["selection"]["geometryViewStudy"]={**recipe["selection"].pop("geometryEvents"),"kind":kind}
    recipe["fields"]={key:"/"+key for key in (("reference_images","reference_valid") if kind in ("reference","correspondence","surface-reference") else ("depth_images","depth_valid"))}
    if kind in ("correspondence","solid","surface-reference"):recipe["fields"].update({key:"/"+key for key in ("brief_tokens","tokens","targets")})
    return recipe


def geometry_surface_policy(value):
    if not isinstance(value,dict) or set(value) not in ({"events"},{"events","construction","merges"}):
        raise OwnedFault("invalid_geometry_preparation","Exact native surface sequence topology required")
    geometry_event_policy(value["events"])
    if "construction" in value:
        c=value["construction"]
        if (not isinstance(c,dict) or set(c)!={"nodes","label_tokens","maximum_depth"} or
                any(type(v) is not int or v<=0 for v in c.values()) or not isinstance(value["merges"],list)):
            raise OwnedFault("invalid_geometry_preparation","Exact typed Geometry field lattice and tokenizer")
    return deepcopy(value)


def geometry_surface_preparation(operation,source,*,first_window=0,conditioning=False):
    recipe=geometry_event_preparation(operation,source,first_window=first_window)
    recipe["selection"]["geometrySurfaceStudy"]={**recipe["selection"].pop("geometryEvents"),"kind":"conditioning" if conditioning else "surface"}
    recipe["fields"]={key:"/"+key for key in ("brief_tokens","tokens","targets")}
    if conditioning:
        recipe["fields"].update({key:"/"+key for key in ("labels","fields","adjacency","valid")})
    return recipe


def geometry_texture_policy(value):
    required={"width","height","briefCapacity","maximumOriginalBytes","maximumOriginalPixels"}
    if (not isinstance(value,dict) or set(value) not in (required,required|{"chartPriority"}) or
            any(type(value[n]) is not int or value[n]<=0 for n in required) or value["briefCapacity"]<2 or
            ("chartPriority" in value and value["chartPriority"]!="active-uv-first/1")):
        raise OwnedFault("invalid_geometry_preparation","Actual E03 texture and direction tensor profile")
    return deepcopy(value)


def geometry_texture_preparation(operation,source,*,first_window=0,flow=False):
    recipe=geometry_event_preparation(operation,source,first_window=first_window)
    recipe["selection"]["geometryTextureStudy"]=recipe["selection"].pop("geometryEvents")
    recipe["fields"]={"media":"/media"}
    if flow:
        recipe["fields"].update(material="/material",brief_tokens="/brief_tokens")
    return recipe


def geometry_role_preparations(operation,source="original",*,reference_surface=False):
    """Automatic exact native source recipes for all eight E03 graphs."""
    recipes={"geometry":[geometry_event_preparation(operation,source)],
        "reference-reconstruction":[geometry_event_preparation(operation,source),geometry_view_preparation(operation,source)],
        "native-surface":[geometry_view_preparation(operation,source,kind="surface-reference") if reference_surface else geometry_surface_preparation(operation,source)],
        "solid-depth-construction":[geometry_view_preparation(operation,source,kind="solid")],
        "reference-correspondence":[geometry_view_preparation(operation,source,kind="correspondence")],
        "native-conditioning":[geometry_surface_preparation(operation,source,conditioning=True)],
        "surface-codec":[geometry_texture_preparation(operation,source)],
        "surface-flow":[geometry_texture_preparation(operation,source,flow=True)]}
    for role,rows in recipes.items():
        profile="rigged" if role in ("geometry","reference-reconstruction") else "static-uv" if role in ("native-surface","solid-depth-construction","native-conditioning") else "all"
        for row in rows:
            for name in ("geometryEvents","geometryViewStudy","geometrySurfaceStudy"):
                if name in row["selection"]:row["selection"][name]["role"]=profile
    return recipes


_MOTION_FIELDS=("timeSeconds","values","incomingTangents","outgoingTangents","tangentValid","valueValid","clockValid","property","interpolation")
_PHASE_FIELDS=("phaseSeconds","phaseClockValid","phaseValues","phaseValueValid","phaseIncomingRates","phaseIncomingValid",
               "phaseOutgoingRates","phaseOutgoingValid")


def spatial_motion_policy(value):
    required={"maximumChannels","maximumKeys","maximumWidth","maximumNodes"}
    if (not isinstance(value,dict) or set(value)!=required or
            any(type(n) is not int or not 1<=n<=2**31 for n in value.values())):
        raise OwnedFault("invalid_geometry_preparation","Original animation curriculum needs signed channel, key, width and scene grants")
    return deepcopy(value)


def spatial_motion_preparation(operation,source,*,clip,windows,field_prefix="motion",sample_times=None):
    """Choose recorded node/property windows; no caller-supplied key values."""
    if (not all(isinstance(v,str) and v for v in (operation,source,field_prefix))
            or not operation.startswith("acquire/prepare/observe/geometry/")
            or type(clip) is not int or clip<0 or not isinstance(windows,list) or not windows):
        raise OwnedFault("invalid_geometry_preparation","Select an actual original GLB clip and its exact recorded key windows")
    seen=set()
    for window in windows:
        if (not isinstance(window,dict) or set(window)!={"node","path","firstKey","keyCount"}
                or any(type(window[k]) is not int or window[k]<0 for k in ("node","firstKey","keyCount"))
                or window["keyCount"]<=0 or window["path"] not in ("translation","rotation","scale","weights")
                or (window["node"],window["path"]) in seen):
            raise OwnedFault("invalid_geometry_preparation","Each actual animated target needs one independently identified original source window")
        seen.add((window["node"],window["path"]))
    if sample_times is not None:
        if not isinstance(sample_times,list) or not sample_times:
            raise OwnedFault("invalid_geometry_preparation","Original-curve samples need a nonempty exact rational clock")
        previous=None
        for q in sample_times:
            if (not isinstance(q,dict) or set(q)!={"numerator","denominator"}
                    or any(type(v) is not int for v in q.values()) or not 0<=q["numerator"]<2**63
                    or not 0<q["denominator"]<2**64):
                raise OwnedFault("invalid_geometry_preparation","Actual derived motion samples need exact nonnegative rational time")
            time=Fraction(q["numerator"],q["denominator"])
            if (time.numerator,time.denominator)!=(q["numerator"],q["denominator"]) or previous is not None and previous>=time:
                raise OwnedFault("invalid_geometry_preparation","Derived source-curve times must be reduced and strictly increasing")
            previous=time
    return {"operation":operation,"source":source,"selection":{"originalAnimation":{
            "schema":"asterion.original-spatial-key-windows/1","clip":clip,"windows":deepcopy(windows),
            **({"sampleTimes":deepcopy(sample_times)} if sample_times is not None else {})}},
        "fields":{field_prefix+"."+name:"/"+name for name in (*_MOTION_FIELDS,*(_PHASE_FIELDS if sample_times is not None else ()))}}


def protected_image_acquisition(operation, source, *, window, source_sha256, protected_runs,
                                output, field_prefix="visualProtection", weight=1.0):
    """Bind the existing original preparation to the native protected L1 recipe.

    Runs are independently designated in oriented original pixel coordinates,
    not reconstructed from a candidate, and their source/window are immutable.
    The recipe caller must select an actual owned RGB/RGBA output edge.
    """
    if (not all(isinstance(v, str) and v for v in (operation, source, output, field_prefix))
            or not operation.startswith("acquire/prepare/observe/image/")
            or type(window) is not int or not 0 <= window < 2**64
            or not isinstance(source_sha256, str) or len(source_sha256) != 64
            or any(c not in "0123456789abcdef" for c in source_sha256)
            or not isinstance(protected_runs, list) or not 1 <= len(protected_runs) <= 4096
            or type(weight) not in (int, float) or not math.isfinite(weight) or weight <= 0):
        raise OwnedFault("invalid_image_preparation", "A protected-image recipe requires its actual source, window, mask and output")
    previous = None
    for run in protected_runs:
        if (not isinstance(run, list) or len(run) != 3 or any(type(v) is not int or not 0 <= v < 2**64 for v in run)
                or not run[2] or run[1] + run[2] >= 2**64
                or previous is not None and (run[0], run[1]) < previous):
            raise OwnedFault("invalid_image_preparation", "Protected original pixel runs must be sorted and disjoint")
        previous = run[0], run[1] + run[2]
    original, mask = field_prefix + ".original", field_prefix + ".protected"
    pointer = lambda name: "/" + name.replace("~", "~0").replace("/", "~1")
    return ({"operation":operation,"source":source,
             "selection":{"window":window,"imageProtection":{"schema":"asterion.original-image-protection/1",
                 "sourceSha256":source_sha256,"window":window,"runs":deepcopy(protected_runs)}},
             "fields":{original:"/media",mask:"/protected"}},
            {"kind":"l1","output":output,"target":pointer(original),"validity":pointer(mask),
             "validityTopology":"image-protection-nchw","weight":weight})


def artwork_multiscale_acquisition(operation, source, *, window, overview_output, detail_output,
                                   overview_distances, detail_distances, field_prefix="artwork"):
    """One actual source provides paired global composition and local detail.

    This is an operative owned-graph corpus recipe, not an aesthetic rating or
    acceptance rule. The owner chooses the already existing reconstruction
    output edges and positive weights; both targets come from the same
    authenticated original. Native detail is never fabricated from the overview.
    """
    if (not all(isinstance(v,str) and v for v in (operation,source,overview_output,detail_output,field_prefix))
            or not operation.startswith("acquire/prepare/observe/image/")
            or not operation.endswith("/artwork-multiscale") or overview_output==detail_output
            or type(window) is not int or not 0<=window<2**64):
        raise OwnedFault("invalid_image_preparation", "Artwork needs the native multiscale source and actual distinct reconstruction outputs")
    fields={field_prefix+"."+name:"/"+path for name,path in {
        "overview":"globalMedia","overviewValid":"globalValid","detail":"media","detailValid":"valid",
        "originalShape":"originalShape","windowStart":"windowStart","windowValidExtent":"windowValidExtent"}.items()}
    objectives=[]
    pointer=lambda name:"/"+(field_prefix+"."+name).replace("~","~0").replace("/","~1")
    for name,output,distances in (("overview",overview_output,overview_distances),("detail",detail_output,detail_distances)):
        if not isinstance(distances,dict) or not distances or any(type(d) is not int or d<=0 or type(w) not in (int,float) or not math.isfinite(w) or w<=0 for d,w in distances.items()):
            raise OwnedFault("invalid_image_preparation", "Spatial observations require explicit positive distances and numerical weights")
        for distance,weight in sorted(distances.items()):
            objectives.append({"kind":"spatial_gradient","output":output,"target":pointer(name),"validity":pointer(name+"Valid"),"distance":distance,"weight":weight})
    return {"operation":operation,"source":source,"selection":{"window":window,"artworkScale":"detail"},"fields":fields},objectives


def artwork_texture_acquisition(operation, source, *, window, scale, texture_output,
                                residual_output=None, gradient_distances=None, field_prefix="artworkTexture",
                                reconstruction_weight=1.0, residual_weight=0.5):
    """Actual aligned texture supervision from the same authorized original.

    The native window is the high-resolution target. The lower-frequency
    conditioning is an explicit area reduction/re-expansion of those same
    pixels, never a generated high-resolution label or another artwork.
    The selected owned graph must actually expose the named output(s).
    """
    if (not all(isinstance(v,str) and v for v in (operation,source,texture_output,field_prefix))
            or not operation.startswith("acquire/prepare/observe/image/")
            or not operation.endswith("/artwork-texture") or type(window) is not int or not 0<=window<2**64
            or type(scale) is not int or scale<2
            or residual_output is not None and (not isinstance(residual_output,str) or not residual_output or residual_output==texture_output)
            or any(type(w) not in (int,float) or not math.isfinite(w) or w<=0 for w in (reconstruction_weight,residual_weight))):
        raise OwnedFault("invalid_image_preparation","Artwork texture acquisition needs its actual window, scale and distinct owned output edges")
    fields={field_prefix+"."+key:"/"+value for key,value in {
        "source":"textureSource","target":"media","mask":"textureValid","residual":"textureResidual",
        "scale":"textureScale","lowShape":"textureLowShape"}.items()}
    pointer=lambda name:"/"+(field_prefix+"."+name).replace("~","~0").replace("/","~1")
    objectives=[{"kind":"l1","output":texture_output,"target":pointer("target"),"validity":pointer("mask"),"weight":reconstruction_weight}]
    if residual_output is not None:
        objectives.append({"kind":"l1","output":residual_output,"target":pointer("residual"),"validity":pointer("mask"),"weight":residual_weight})
    if gradient_distances is not None:
        if not isinstance(gradient_distances,dict) or not gradient_distances or any(type(k) is not int or k<=0 or type(v) not in (int,float) or not math.isfinite(v) or v<=0 for k,v in gradient_distances.items()):
            raise OwnedFault("invalid_image_preparation","Artwork texture gradient weights need actual positive distances")
        for distance,weight in sorted(gradient_distances.items()):
            objectives.append({"kind":"spatial_gradient","output":texture_output,"target":pointer("target"),
                "validity":pointer("mask"),"distance":distance,"weight":weight})
    return {"operation":operation,"source":source,"selection":{"window":window,"artworkScale":"detail","textureScale":scale},"fields":fields},objectives


def artwork_corpus_preparation_profiles(plans):
    """Match every signed E01 corpus topology to its own acquired E09 image scope.

    This is a source contract calculation. It neither creates acquisition
    authority nor enlarges the actual original-pixel observation grant.
    """
    result=[]
    for plan in plans:
        if plan.get("kind")!="native-architecture-synthesis" or plan.get("derivative") not in ("E01","E02") or not plan.get("artwork_corpus_template"):
            continue
        operation=plan["operation"]
        label=operation.removeprefix("construct/architecture/"+plan["derivative"]+"/").removesuffix("/artwork-corpus")
        parents=[p for p in plans if p.get("kind")=="native-source-observation" and p.get("modality")=="image" and
            p.get("operation")=="observe/image/"+label]
        if len(parents)!=1:continue
        parent=parents[0]
        architecture=plan["artwork_corpus_template"]["architecture"]
        grid=architecture["programs"]["codec"]["inputs"]["media"]["shape"]
        if len(grid)!=4 or grid[0]!=1 or grid[1] not in (3,4) or any(type(n) is not int or n<=0 for n in grid):
            raise OwnedFault("invalid_artwork_topology","Actual Artwork codec input must be a fixed image grid")
        channels,height,width=grid[1:]
        if height*width>parent["maximum_source_pixels"]:continue
        descriptor={**parent,"source_extent":[channels,height,width],"artwork_multiscale":True,"artwork_selected_only":True}
        base="acquire/prepare/"+parent["operation"]+("/artwork-corpus-" if plan["derivative"]=="E01" else "/realistic-corpus-")+str(height)+"x"+str(width)
        result.append((operation,descriptor,base,architecture["source"]["imageProfile"]))
    return result


def artwork_corpus_original(operation, source, *, window, texture_scale=None, separate_extent=False, artwork_scale="detail", visit_seed=0, repeat_visits=False):
    """Bind the true source raster and its exact observed extent to E01's
    source-derived codec/flow curriculum. The fields state, time, velocity
    and gradients are intentionally absent; the acquired native codec and
    actual source samples derive them at each committed training step.
    """
    if not isinstance(operation,str) or not operation.startswith("acquire/prepare/observe/image/") or not isinstance(source,str) or not source or type(window) is not int or not 0<=window<2**64:
        raise OwnedFault("invalid_image_preparation","Artwork corpus requires the actual authorized original window")
    if artwork_scale not in ('overview','detail','mixed') or type(visit_seed) is not int or not 0<=visit_seed<2**64 or (artwork_scale=='overview' and window!=0):
        raise OwnedFault("invalid_image_preparation","Select an actual Artwork corpus observation scale and deterministic visit seed")
    if artwork_scale!='detail' and not operation.endswith(('/artwork-multiscale','/artwork-texture')):
        raise OwnedFault("invalid_image_preparation","Whole-frame acquisition needs the signed multiscale source operation")
    selection={"window":window}
    if type(repeat_visits) is not bool or repeat_visits and artwork_scale!='mixed':
        raise OwnedFault("invalid_image_preparation","Repeat original visits apply to an explicitly mixed Artwork curriculum")
    if artwork_scale=='mixed':
        selection['artworkVisitSeed']=visit_seed
        if repeat_visits:selection['artworkVisitSchedule']='per-corpus-epoch'
    fields={"media":"/media",("media_extent_valid" if separate_extent else "valid"):"/valid"}
    if texture_scale is not None:
        if not operation.endswith("/artwork-texture") or type(texture_scale) is not int or texture_scale<2:
            raise OwnedFault("invalid_image_preparation","Artwork texture requires the exact same-original signed preparation")
        selection.update(artworkScale=artwork_scale,textureScale=texture_scale)
        fields.update(texture_source="/textureSource",texture_residual="/textureResidual",texture_valid="/textureValid")
    elif operation.endswith("/artwork-multiscale"):
        selection["artworkScale"]=artwork_scale
    return {"operation":operation,"source":source,"selection":selection,"fields":fields}


def artwork_corpus_observations(operation, *, window, texture_scale=None, separate_extent=False, artwork_scale="detail", visit_seed=0, repeat_visits=False):
    """Use one actual original and its own paired observed Nexus metadata.
    Semantic direction is literal and source-bound; absent labels remain
    unlabeled, not automatically a claimed Character or invented Theme.
    """
    return [artwork_corpus_original(operation,"original",window=window,texture_scale=texture_scale,separate_extent=separate_extent,artwork_scale=artwork_scale,visit_seed=visit_seed,repeat_visits=repeat_visits),
        {"operation":"acquire/prepare/native-record","source":"metadata","selection":{},
         "fields":{"artwork_metadata":"/native"}}]


def learned_enlargement_preparations(operation, low_source, high_source, *, window,
                                     low_sha256, high_sha256, target_canvas, field_prefix="enlargement"):
    """Prepare distinct low and target originals on one declared target grid.

    No target samples are used to synthesize or select the conditioning image.
    The owned acquisition recipe selects actual codec/flow edges for the fields.
    The declaration is not evidence that the underlying originals are registered.
    """
    exact_digest = lambda value: isinstance(value,str) and len(value)==64 and all(c in "0123456789abcdef" for c in value)
    if (not all(isinstance(v,str) and v for v in (operation,low_source,high_source,field_prefix))
            or not operation.startswith("acquire/prepare/observe/image/") or low_source==high_source
            or not exact_digest(low_sha256) or not exact_digest(high_sha256) or low_sha256==high_sha256
            or type(window) is not int or not 0<=window<2**64
            or not isinstance(target_canvas,(list,tuple)) or len(target_canvas)!=2
            or any(type(v) is not int or not 0<v<2**32 for v in target_canvas)):
        raise OwnedFault("invalid_image_preparation", "Enlargement needs distinct original source/target pins and one exact oriented target window")
    def prepare(source, sha, counterpart, role, fields):
        return {"operation":operation,"source":source,"selection":{"window":window,
            "reconstructionPair":{"schema":"asterion.original-image-reconstruction-pair/1",
                "sourceSha256":sha,"counterpartSha256":counterpart,"role":role,"targetCanvas":list(target_canvas)}},
            "fields":fields}
    return [prepare(low_source,low_sha256,high_sha256,"conditioning-original",{field_prefix+".source":"/media"}),
            prepare(high_source,high_sha256,low_sha256,"target-original",
                {field_prefix+".target":"/media",field_prefix+".targetValid":"/valid"})]


def source_program(namespace, plan, operations, *, tokenizer_operation=None, token_capacity=None, tokenizer=None):
    modality = plan["modality"]
    text_original = modality == "text" and plan.get("verified_original_text_mime") is True
    inputs = {"op": "input", "path": ""}
    handle, selection = get(inputs, "/resource"), get(inputs, "/selection")
    functions = resource_functions(with_preflight=True)
    info={"op":"native.query","request":scoped_request(handle,operation=const("resourceInfo"),id=get(handle,"/object"))}
    prefix = [("original_info",info),
        ("read",call("read_bounded_preflight_original",handle,const(plan["maximum_source_bytes"]),var("original_info"))),
        ("decoded", get(native_invocation(namespace, operations[plan["entries"]["decode"]], record(bytes=get(var("read"), "/bytes"),
            **({"track": get(selection, "/track", None)} if modality in ("audio", "video") else {}),
            **({"schedule": get(selection, "/schedule", None)} if modality == "video" else {}),
            **({"sourceMime": get(var("read"), "/metadata/mime")} if text_original else {}))), "/result"))]
    if modality == "image":
        functions.update(image_window_functions(plan))
        # Do not call read_resource or materialize the full decoded raster.
        prefix = [("read", call("image.describe", handle)), ("decoded", var("read"))]
    elif modality == "audio":
        functions.update(audio_window_functions(plan))
        prefix = [("read", call("audio.describe", handle, get(selection, "/track", None))), ("decoded", var("read"))]
    elif modality == "video":
        functions.update(video_window_functions(plan))
        prefix = [("read", call("video.describe", handle, get(selection, "/track", None), get(selection, "/schedule", None))), ("decoded", var("read"))]
    source = record(resource=handle, sha256=get(var("read"), "/metadata/sha256"), bytes=get(var("read"), "/metadata/size"),
        mime=get(var("read"), "/metadata/mime"), modality=const(modality), selection=selection,
        interpretation=const("actual-decoded-source"), claimsCanonicalTruth=const(False))
    eligibility_body=None
    if modality=="video" and plan.get("animation_corpus_windows") is True:
        actual=get(var("decoded"),"/native")
        moving=compare("gt",get(actual,"/frameCount"),const(1))
        # A readable packet clock alone does not establish that the phone
        # actually decodes the video (e.g. unavailable codec or HDR planes).
        # Run the same signed whole-canvas window used in learning, with no
        # fabricated pixels; retain only its compact original-derived proof.
        sample=var("animationEligibilitySample")
        sampled=branch(moving,call("video.window",handle,var("decoded"),const(0),const(True)),const(None))
        sample_digest=branch(moving,{"op":"digest","domain":"asterion.e04-original-decode-eligibility/1","value":record(
            tensor=get(sample,"/tensor"),clock=get(sample,"/clock"),selection=get(sample,"/selection"))},const(None))
        eligibility=merge(source,record(decodedSourceSha256=get(var("decoded"),"/sourceSha256"),
            videoEligibility=record(frameCount=get(actual,"/frameCount"),width=get(actual,"/width"),height=get(actual,"/height"),
                frameClockDigest=get(actual,"/frameClockDigest"),sampleDigest=sample_digest,
                eligible=moving,scope=const("actual-original-presentation-clock-and-raster"))))
        eligibility_body=bind(prefix.copy()+[("animationEligibilitySample",sampled)],record(fields=const({}),source=eligibility,sourceRevision=get(inputs,"/revision"),
            canonicalWrite=const(False),empiricalTruthNotInvented=const(True)))
    if modality=="audio" and plan.get("sound_corpus_windows") is True:
        description=var("decoded");native=get(description,"/native");sample=var("soundEligibilitySample")
        nonempty=compare("gt",get(description,"/audio/shape/2"),const(0))
        sampled=branch(nonempty,call("audio.window",handle,description,const(0)),const(None))
        sample_digest=branch(nonempty,{"op":"digest","domain":"asterion.e05-original-decode-eligibility/1","value":record(tensor=get(sample,"/tensor"),selection=get(sample,"/selection"))},const(None))
        eligibility=merge(source,record(decodedSourceSha256=get(description,"/sourceSha256"),audioEligibility=record(frameCount=get(description,"/audio/shape/2"),channels=get(description,"/audio/shape/1"),sampleRate=get(description,"/sampleRate"),packetClockDigest=get(native,"/packetClockDigest"),sampleDigest=sample_digest,eligible=nonempty,scope=const("actual-original-audio-packet-clock-and-samples"))))
        eligibility_body=bind(prefix.copy()+[("soundEligibilitySample",sampled)],record(fields=const({}),source=eligibility,sourceRevision=get(inputs,"/revision"),canonicalWrite=const(False),empiricalTruthNotInvented=const(True)))
    if modality in ("image", "audio", "video"):
        extent = plan["source_extent"]
        functions.update(window_functions(extent))
        field = {"image": "pixels", "audio": "audio", "video": "frames"}[modality]
        ordinary = call(modality + ".window", handle, var("decoded"), var("ordinal"))
        if modality=="video" and plan.get("animation_corpus_windows") is True:
            ordinary=call("video.window",handle,var("decoded"),var("ordinal"),compare("eq",integer("rem",get(selection,"/animationVisit",0),const(2)),const(0)))
        prefix.append(("source", get(var("decoded"), "/" + field)))
        count = call("observation.window-count", var("source"))
        reconstruction = get(selection, "/reconstructionPair", None)
        paired = compare("ne", reconstruction, const(None))
        if modality == "image":
            artwork_multiscale=plan.get("artwork_multiscale") is True
            if artwork_multiscale:
                requested_scale=get(selection,"/artworkScale","detail")
                mixed=compare("eq",requested_scale,const("mixed"))
                # Explicit mixed curricula derive scale and native tile from
                # the authenticated source and a signed visit seed. They do
                # not use a fixed top-left crop or caller-authored pixels.
                visit={"op":"digest","domain":"asterion.e01-original-multiscale-visit/1","bytes":True,
                    "value":record(source=get(var("decoded"),"/sourceSha256"),seed=get(selection,"/artworkVisitSeed",0))}
                prefix.append(("artworkVisit",visit))
                scale=branch(mixed,branch(compare("lt",at(var("artworkVisit"),const(0)),const(128)),const("overview"),const("detail")),requested_scale)
                is_overview=compare("eq",scale,const("overview"))
                is_detail=compare("eq",scale,const("detail"))
                prefix.append(("artworkStudyAdmission",require(and_(or_(is_overview,is_detail),
                    compare("eq",reconstruction,const(None)),compare("eq",get(selection,"/imageProtection",None),const(None))),
                    const(True),"Artwork-study-uses-one-actual-original-and-an-explicit-scale")))
                count=branch(is_overview,const(1),count)
                ordinary=branch(is_overview,call("image.overview",handle,var("decoded")),ordinary)
            prefix.append(("pairAdmission", require(branch(paired,
                compare("eq",get(selection,"/imageProtection",None),const(None)),const(True)),const(True),
                "candidate-independent-original-protection-cannot-share-a-scaled-pair-window")))
            count = branch(paired, call("image.reconstructionCount", var("decoded"), reconstruction), count)
            ordinary = branch(paired, call("image.reconstructionWindow", handle, var("decoded"), var("ordinal"), reconstruction), ordinary)
        ordinal=get(selection,"/window",0)
        if modality=="image" and artwork_multiscale:
            index=const(0)
            for i in range(1,8):index=integer("add",integer("mul",index,const(256)),at(var("artworkVisit"),const(i)))
            # New signed curricula resolve the graph's explicit scale before
            # decoding. A detail visit rotates through native windows without
            # replacement; it does not draw another random tile each epoch.
            # Older mixed and explicit-window editions keep their exact ABI.
            role_rotation=compare("eq",get(selection,"/artworkVisitSchedule",None),const("role-scale-rotation/1"))
            epoch=get(selection,"/artworkVisitEpoch",0)
            rotation=integer("rem",integer("add",integer("rem",index,var("count")),integer("rem",epoch,var("count"))),var("count"))
            ordinal=branch(role_rotation,branch(is_overview,const(0),rotation),branch(mixed,integer("rem",index,var("count")),ordinal))
        if modality=="video" and plan.get("animation_corpus_windows") is True:
            # Traverse real temporal windows across the entire original.
            # Across repeats use a stable digest of the original and epoch,
            # never just the first few top-left image tiles of a long video.
            prefix.append(("animationVisit",{"op":"digest","domain":"asterion.e04-original-window-visit/1","bytes":True,
                "value":record(source=get(var("decoded"),"/sourceSha256"),epoch=get(selection,"/animationVisit",0))}))
            index=const(0)
            for i in range(1,8):index=integer("add",integer("mul",index,const(256)),at(var("animationVisit"),const(i)))
            ordinal=integer("rem",index,var("count"))
        if modality=="audio" and plan.get("sound_corpus_windows") is True:
            # Original-specific rotation, without replacement within each
            # traversal. Every original window is reachable across epochs;
            # a hash of the epoch alone could repeatedly omit sections.
            prefix.append(("soundVisit",{"op":"digest","domain":"asterion.e05-original-window-origin/2","bytes":True,
                "value":record(source=get(var("decoded"),"/sourceSha256"))}))
            index=const(0)
            for i in range(1,8):index=integer("add",integer("mul",index,const(256)),at(var("soundVisit"),const(i)))
            ordinal=integer("rem",integer("add",integer("rem",index,var("count")),integer("rem",get(selection,"/soundVisit",0),var("count"))),var("count"))
        prefix.extend([("count", count), ("ordinal", ordinal),
            ("window", require(and_(compare("ge", var("ordinal"), const(0)), compare("lt", var("ordinal"), var("count"))),
                ordinary, "actual-acquisition-window"))])
        inside = []
        for axis, size in enumerate(extent):
            coordinate = integer("rem", integer("div", var("index"), product([const(n) for n in extent[axis + 1:]])), const(size))
            inside.append(compare("lt", coordinate, at(get(var("window"), "/selection/validExtent"), const(axis))))
        validity = record(shape=const([1, *extent]), dtype=const("f32"), values=map_(range_(product([const(n) for n in extent])), "index", branch(and_(*inside), const(1.0), const(0.0))))
        if modality=="image" and artwork_multiscale:
            validity={"op":"image.extentMask","viewExtent":const(extent),"validExtent":get(var("window"),"/selection/validExtent")}
        fields = record(media=get(var("window"), "/tensor"), valid=validity)
        if modality == "image":
            protection = get(selection, "/imageProtection", None)
            authenticated = var("window")
            mask = {"op": "image.protectedMask", "selection": protection,
                "sourceSha256": get(authenticated, "/sourceSha256"), "window": var("ordinal"),
                "start": get(authenticated, "/selection/start"), "validExtent": get(authenticated, "/selection/validExtent"),
                "viewExtent": get(authenticated, "/selection/viewExtent")}
            if not artwork_multiscale:
                fields = branch(compare("eq", protection, const(None)), fields, merge(fields, record(protected=mask)))
            if artwork_multiscale:
                # Global context and its local native detail belong to the same
                # independently authenticated source, with exact coordinates.
                # A codec or flow loss can bind both; no semantic label or
                # supposed target is invented for an unlabeled artwork.
                fields=merge(fields,record(originalShape=get(var("window"),"/selection/sourceShape"),
                    windowStart=get(var("window"),"/selection/start"),windowValidExtent=get(var("window"),"/selection/validExtent")))
                if not plan.get("artwork_selected_only"):
                    prefix.append(("global",branch(is_overview,var("window"),call("image.overview",handle,var("decoded")))))
                    fields=merge(fields,record(globalMedia=get(var("global"),"/tensor"),
                        globalValid={"op":"image.extentMask","viewExtent":const(extent),"validExtent":get(var("global"),"/selection/validExtent")}))
                if plan.get("artwork_texture") is True:
                    texture_scale=get(selection,"/textureScale",None)
                    # Only the codec's signed objectives consume these
                    # three full-size auxiliary tensors. Other roles still
                    # observe the actual original and validity but do not
                    # manufacture unused inverse texture supervision. Older
                    # explicit texture requests retain the exact default.
                    texture_required=compare("ne",get(selection,"/artworkTextureRequired",True),const(False))
                    prefix.append(("texture",branch(texture_required,require(and_(or_(is_detail,is_overview),compare("ne",texture_scale,const(None))),
                        {"op":"image.textureCondition","tensor":get(var("window"),"/tensor"),
                            "validExtent":get(var("window"),"/selection/validExtent"),"scale":texture_scale,
                            "sourceSha256":get(var("window"),"/sourceSha256")},
                        "actual-same-original-texture-conditioning"),const(None))))
                    fields=merge(fields,branch(texture_required,record(textureSource=get(var("texture"),"/textureSource"),
                        textureResidual=get(var("texture"),"/textureResidual"),textureValid=get(var("texture"),"/textureValid"),
                        textureScale=get(var("texture"),"/scale"),textureLowShape=get(var("texture"),"/textureLowShape")),const({})))
        if modality == "audio":
            fields = merge(fields, record(sampleLengths=record(shape=const([1]), dtype=const("int64"), values=array(at(get(var("window"), "/selection/validExtent"), const(1)))),
                sampleRate=record(shape=const([1]), dtype=const("int64"), values=array(get(var("decoded"), "/sampleRate")))))
        if modality in ("image", "audio", "video"):
            source = merge(source, record(decodedSourceSha256=get(var("window"), "/sourceSha256"),
                nativeMetadata=get(var("window"), "/native")))
        clock = (get(var("window"), "/clock") if modality == "video" else
            record(positions=get(var("decoded"), "/positions", None), durations=get(var("decoded"), "/durations", None),
                sampleRate=get(var("decoded"), "/sampleRate", None)))
        source = merge(source, record(window=get(var("window"), "/selection"), windows=var("count"),
            paddingIsObserved=const(False), clock=clock))
        if modality == "image":
            source = branch(paired,merge(source,record(reconstructionPair=reconstruction)),source)
            if artwork_multiscale:
                source=merge(source,record(artworkScale=scale,nativeWindowPreserved=is_detail,selectedWindow=var("ordinal")))
                if not plan.get("artwork_selected_only"):
                    source=merge(source,record(globalObservation=get(var("global"),"/native"),globalSourceSha256=get(var("global"),"/sourceSha256")))
                if plan.get("artwork_texture") is True:
                    source=merge(source,branch(texture_required,record(textureConditioning=record(schema=get(var("texture"),"/schema"),
                        sourceSha256=get(var("texture"),"/sourceSha256"),scale=get(var("texture"),"/scale"),
                        lowShape=get(var("texture"),"/textureLowShape"),derivedInput=const(True),targetIsOriginal=is_detail,targetIsObservedProjection=is_overview)),const({})))
    elif modality == "text":
        if tokenizer_operation is None or token_capacity is None or tokenizer is None:
            raise OwnedFault("unavailable_preparation", "Text acquisition must bind the actual owned byte tokenizer")
        decoded_sha = get(var("decoded"), "/sourceSha256")
        if text_original:
            prefix.append(("exact_text_original", require(compare("eq", decoded_sha, get(var("read"), "/resourcePin/sha256")),
                const(True), "decoded-document-projection-must-bind-the-exact-signed-original")))
        prefix.extend([
            ("text", get(var("decoded"), "/text")), ("start", get(selection, "/start", 0)), ("end", get(selection, "/end", None)),
            ("end", branch(compare("eq", var("end"), const(None)), length(var("text")), var("end"))),
            ("selected", require(and_(compare("ge", var("start"), const(0)), compare("gt", var("end"), var("start")), compare("le", var("end"), length(var("text")))),
                {"op": "text.slice", "value": var("text"), "start": var("start"), "end": var("end")}, "actual-literal-acquisition-selection")),
            ("encoded", get(native_invocation(namespace, tokenizer_operation, record(text=var("selected"))), "/result"))])
        tokens = get(var("encoded"), "/tokens/values")
        count = get(var("encoded"), "/tokenCount")
        fields = record(tokens=record(shape=const([1, token_capacity - 1]), dtype=const("int64"),
                values=map_(range_(const(token_capacity - 1)), "index", at(tokens, var("index")))),
            targets=record(shape=const([1, token_capacity - 1]), dtype=const("int64"), values=map_(range_(const(token_capacity - 1)), "index",
                branch(compare("lt", integer("add", var("index"), const(1)), count), at(tokens, integer("add", var("index"), const(1))), const(-100)))))
        source = merge(source, record(start=var("start"), end=var("end"), units=const("Unicode scalar positions"),
            tokens=count, tokenizer=const(tokenizer), literalDigest={"op": "digest", "domain": "native-acquisition-literal", "value": var("selected")},
            **({"decodedSourceSha256": decoded_sha, "documentCoverage": get(var("decoded"), "/native/documentCoverage", None)} if text_original else {})))
    elif modality == "geometry":
        # Exact decoded geometry remains native: point/face/rig fields can be
        # selected directly or projected by an owned fitted construction graph.
        patch=get(selection,"/geometryPatch",None)
        motion=get(selection,"/originalAnimation",None)
        has_patch=compare("ne",patch,const(None))
        has_motion=compare("ne",motion,const(None))
        events=get(selection,"/geometryEvents",None)
        has_events=compare("ne",events,const(None))
        views=get(selection,"/geometryViewStudy",None)
        has_views=compare("ne",views,const(None))
        surface=get(selection,"/geometrySurfaceStudy",None)
        has_surface=compare("ne",surface,const(None))
        texture=get(selection,"/geometryTextureStudy",None)
        has_texture=compare("ne",texture,const(None))
        prefix.extend([
            ("actualSha",require(compare("eq",get(var("decoded"),"/sourceSha256"),get(var("read"),"/resourcePin/sha256")),
                const(True),"actual-glb-decoder-must-match-the-exact-signed-original")),
            ("scope",require(and_(*[compare("eq",and_(a,z),const(False)) for a,z in
                ((has_patch,has_motion),(has_patch,has_events),(has_events,has_motion),
                 (has_views,has_patch),(has_views,has_motion),(has_views,has_events),
                 (has_surface,has_patch),(has_surface,has_motion),(has_surface,has_events),(has_surface,has_views),
                 (has_texture,has_patch),(has_texture,has_motion),(has_texture,has_events),(has_texture,has_views),(has_texture,has_surface))]),const(True),
                "each original geometry operation must have one exact tensor profile at a time")),
        ])
        for found,selection_,key,validation,operator,name in (
                (has_patch,patch,"geometry_patch",spatial_patch_policy,"geometry.prepare-acquisition-patch","patch"),
                (has_motion,motion,"spatial_motion",spatial_motion_policy,"geometry.prepare-acquisition-motion","motion"),
                (has_events,events,"geometry_events",geometry_event_policy,"geometry.prepare-acquisition-events","events"),
                (has_views,views,"geometry_views",geometry_view_policy,"geometry.prepare-acquisition-views","views"),
                (has_surface,surface,"geometry_surface",geometry_surface_policy,"geometry.prepare-acquisition-surface","surface"),
                (has_texture,texture,"geometry_texture",geometry_texture_policy,"geometry.prepare-acquisition-texture","texture")):
            if plan.get(key) is not None:
                prefix.append((name,branch(found,{"op":operator,"decoded":var("decoded"),
                    "selection":selection_,"policy":const(validation(plan[key]))},const(None))))
            else:
                prefix.append(("without_"+name,require(compare("eq",found,const(False)),const(True),
                    "requested observation requires the actual signed bounded "+name+" preparation")))
                prefix.append((name,const(None)))
        chosen=branch(has_texture,var("texture"),branch(has_surface,var("surface"),branch(has_views,var("views"),branch(has_events,var("events"),branch(has_patch,var("patch"),var("motion"))))))
        prefix.append(("compactSpatial",chosen))
        compact=compare("ne",var("compactSpatial"),const(None))
        fields=branch(compact,get(var("compactSpatial"),"/fields"),record(native=var("decoded")))
        # A first-use role census performs the exact same original preparation,
        # but retains only its genuine compact source observation. Never feed
        # this projection as a numerical sample or invent missing supervision.
        if plan.get("geometry_events") is not None:
            fields=branch(compare("eq",get(selection,"/geometryEligibilityOnly",False),const(True)),const({}),fields)
        source=merge(source,record(spatialObservation=branch(compact,get(var("compactSpatial"),"/source"),const(None))))
    else:
        raise OwnedFault("unavailable_preparation", "Actual native source modality has no preparation mechanism")
    body = bind(prefix, record(fields=fields, source=source, sourceRevision=get(inputs, "/revision"),
        canonicalWrite=const(False), empiricalTruthNotInvented=const(True)))
    if eligibility_body is not None:
        body=branch(compare("eq",get(selection,"/soundEligibilityOnly" if modality=="audio" else "/animationEligibilityOnly",False),const(True)),eligibility_body,body)
    return {"schema": "asterion.program/1", "numericPolicy": "strict-reference-v1", "functions": functions, "body": body}


def native_record_program():
    """Select an actual signed native record, retaining its original authority."""
    inputs = {"op": "input", "path": ""}
    handle = get(inputs, "/resource")
    body = bind([("read", {"op": "native.query", "request": scoped_request(handle, operation=const("get"), id=get(handle, "/object"))}),
        ("record", require(compare("eq", length(get(var("read"), "/records")), const(1)), at(get(var("read"), "/records"), const(0)), "actual-native-training-observation"))],
        record(fields=record(native=var("record")), source=record(resource=handle, interpretation=const("retained-native-record"), claimsCanonicalTruth=const(False)),
            sourceRevision=get(inputs, "/revision"), canonicalWrite=const(False), empiricalTruthNotInvented=const(True)))
    return {"schema": "asterion.program/1", "numericPolicy": "strict-reference-v1", "functions": {}, "body": body}
