"""Concrete E01–E09 neutral file construction from actual acquired mechanisms.

Each constructor creates bound native operation graphs, the prescribed fixed
interface content, actual study references and owned inference/codec entries.
It requires real acquired evidence/artifacts; it cannot populate demonstrations
with synthetic metadata or promote untrained weights into an executable.
"""
from __future__ import annotations

from copy import deepcopy
from dataclasses import asdict
from hashlib import sha256
import math
from pathlib import Path

from .contracts import OwnedFault
from .tokenization import ByteTokenizer
from .resolver import object_schema


TITLES = {"E01": "Anime Image Generation", "E02": "Realistic Image Generation", "E03": "3D Generation",
          "E04": "Animation", "E05": "Sound", "E06": "Voice", "E07": "Writing", "E08": "Identification", "E09": "File Creator"}
STUDY_ROLES = {
    "E01": {"anatomy", "shape", "perspective", "composition", "rendering", "correction"},
    "E02": {"anatomy", "optics", "materials", "lighting", "spatial-construction", "correction"},
    "E03": {"reconstruction", "topology", "materials", "rigging", "correction"},
    "E04": {"movement", "continuity", "contact", "camera", "correction"},
    "E05": {"musical-structure", "arrangement", "timbre", "acoustics", "production", "non-musical-sound"},
    "E06": {"articulation", "register", "prosody", "singing", "identity", "correction"},
    "E07": {"language", "narrative", "continuity", "revision"},
    "E08": {"segmentation", "recognition", "correspondence", "uncertainty", "correction"},
    "E09": {"evidence-extraction", "knowledge-construction", "cross-representation", "mechanism-construction", "revision"},
}


def _matched_evolution_pair(profile, pair, assembly, admitted, evidence):
    """Reuse an admitted before/after study, never infer a grade from its labels."""
    alignment = pair.get("alignment")
    if profile not in ("E03", "E04") or not isinstance(alignment, dict) or "matchedRequestEvidence" not in alignment:
        return None
    root = alignment["matchedRequestEvidence"]
    request = admitted.get(root) if isinstance(root, str) else None

    def digest(value):
        return isinstance(value, str) and len(value) == 64 and all(c in "0123456789abcdef" for c in value)

    if not request or not digest(request.get("sha256")) or type(request.get("bytes")) is not int or request["bytes"] <= 0:
        raise OwnedFault("unavailable_evidence", "A matched study needs the original admitted request bytes")
    if profile == "E04" and (type(alignment.get("offsetSeconds")) not in (int, float) or alignment["offsetSeconds"] != 0):
        raise OwnedFault("invalid_clock", "A matched sequence must start on its actual shared source clock")
    mime = "model/gltf-binary" if profile == "E03" else "image/apng"
    objects = assembly.records["objects"]
    arms = []
    for side in ("before", "after"):
        ref = pair.get(side)
        if not isinstance(ref, dict) or set(ref) - {"object", "label"} or not isinstance(ref.get("object"), str):
            raise OwnedFault("incomplete_study", "Matched studies require two complete local native artifacts")
        asset = objects.get(ref["object"], {}).get("payload", {})
        resource = objects.get(asset.get("resource"), {}) if isinstance(asset.get("resource"), str) else {}
        data = resource.get("payload", {})
        origin = asset.get("provenance")
        if resource.get("type") != "native:resource" or asset.get("mime") != mime or data.get("mime") != mime \
                or not data.get("chunks") or type(data.get("size")) is not int or data["size"] <= 0 \
                or data["size"] != asset.get("bytes") or not digest(asset.get("sha256")) or data.get("sha256") != asset["sha256"] \
                or not isinstance(origin, dict) or origin.get("namespace") != assembly.namespace or not digest(origin.get("revision")) \
                or origin.get("requestDigest") != request["sha256"] or origin.get("sealed") is not False \
                or origin.get("partition") != "development" or type(origin.get("seed")) is not int or not 0 <= origin["seed"] < 2**64:
            raise OwnedFault("unbound_study", "Only actual unsealed, request-bound development artifacts may be compared")
        arms.append((ref["object"], origin["revision"], origin["seed"], asset["sha256"]))
    before, after = arms
    if before[0] == after[0] or before[1] == after[1] or before[2] != after[2]:
        raise OwnedFault("mismatched_study", "Matched development outputs require distinct revisions and the same seed")
    return {"label": "Matched development example", "description": "Same granted request and seed. Not protected evaluation.",
        "before": {"object": before[0], "label": "Baseline " + before[1][:12]},
        "after": {"object": after[0], "label": "Candidate " + after[1][:12]},
        "alignment": {"offsetSeconds": 0} if profile == "E04" else {},
        "matchedStudy": {"evidence": evidence, "requestEvidence": root, "requestDigest": request["sha256"],
            "baseline": before[1], "candidate": after[1], "seed": before[2],
            "beforeSha256": before[3], "afterSha256": after[3]}}


def spatial_schema(limits):
    number = {"type": "number", "maxDigits": 20}
    integer = {"type": "integer", "minimum": 0, "maxDigits": 20}
    label = {"type": "string", "minLength": 1, "maxLength": limits["label_bytes"]}
    array = lambda item, count, minimum=0: {"type": "array", "items": item, "minItems": minimum, "maxItems": count}
    vec = lambda n: array(number, n, n)
    material = object_schema({"id": label, "base_color": array({**number, "minimum":0, "maximum":1},4,4),
        "metallic": {**number,"minimum":0,"maximum":1}, "roughness": {**number,"minimum":0,"maximum":1},
        "native_controls": vec(6)})
    # Optional native appearance fields stay operative when this structure
    # becomes the actual E04 posed scene. No emission/transmission is invented
    # for a material whose admitted candidate did not contain it.
    material["properties"].update({
        "emissive": array({**number, "minimum": 0},3,3),
        "doubleSided": {"type":"boolean"},
        "nativeDiffuseReflectance":{"oneOf":[object_schema({
            "schema":{"const":"asterion.native-lambertian-reflectance/1"},
            "linearRGB":array({**number,"minimum":0,"maximum":1},3,3)}),
            object_schema({"schema":{"const":"asterion.native-triangular-bernstein-diffuse/1"},
                "degree":{"type":"integer","minimum":1,"maximum":12},
                "controlsLinearRGB":array(array({**number,"minimum":0,"maximum":1},3,3),91,3)})]},
        "nativeRoughConductorReflectance": object_schema({
            "schema":{"const":"asterion.native-ggx-conductor-reflectance/1"},
            "linearNormalFresnelRGB":array({**number,"minimum":0,"maximum":1},3,3)
        }),
        "nativeMirrorReflectance": object_schema({
            "schema":{"const":"asterion.native-ideal-mirror-reflectance/1"},
            "linearRGB":array({**number,"minimum":0,"maximum":1},3,3)
        }),
        "nativeVolumeAbsorption":{"oneOf":[
            object_schema({"schema":{"const":"asterion.native-homogeneous-absorption-coefficient/1"},
                "inverseMetresLinearRGB":array({**number,"minimum":0},3,3)}),
            object_schema({"schema":{"const":"asterion.native-homogeneous-participating-medium/1"},
                "inverseMetresLinearRGB":array({**number,"minimum":0},3,3),
                "scatteringInverseMetresLinearRGB":array({**number,"minimum":0},3,3),
                "phaseAnisotropy":{**number,"exclusiveMinimum":-1,"exclusiveMaximum":1}}),
            object_schema({"schema":{"const":"asterion.native-world-affine-absorption-coefficient/1"},
                "inverseMetresLinearRGB":array(number,3,3),"originWorldMetres":array(number,3,3),
                "gradientInverseSquareMetresLinearRGB":array(array(number,3,3),3,3)})]},
        "nativeDielectricSlabTransmission":object_schema({
            "schema":{"const":"asterion.native-parallel-dielectric-slab-transmission/1"},
            "relativeRefractiveIndexLinearRGB":array({**number,"minimum":1},3,3),
            "inverseMetresLinearRGB":array({**number,"minimum":0},3,3),
            "normalThicknessMetres":{**number,"exclusiveMinimum":0}}),
        "nativeRayTransmission": object_schema({
            "schema":{"const":"asterion.native-rgb-surface-light-transmission/1"},
            "linearRGB":array({**number,"minimum":0,"maximum":1},3,3)
        })
    })
    material["properties"]["nativeRoughConductorReflectance"]["properties"]["anisotropy"] = object_schema({
        "schema":{"const":"asterion.native-world-tangent-ggx-axes/1"},
        "worldTangentReference":vec(3),"alpha":array({**number,"exclusiveMinimum":0,"maximum":1},2,2)
    })
    joint = object_schema({"id": label, "parent": {"oneOf":[{"type":"null"},integer]}, "translation":vec(3),
        "rotation":vec(4),"scale":array({**number,"minimum":1e-8},3,3),"axis":vec(3),"limits":vec(2)})
    component = object_schema({"id":label,"vertices":array(vec(3),limits["vertices"],3),
        "triangles":array(array(integer,3,3),limits["faces"],1),"normals":array(vec(3),limits["vertices"],3),
        "uv":array(vec(2),limits["vertices"],3),"material":integer,
        "weights":array(array({**number,"minimum":0,"maximum":1},limits["skin_influences"],1),limits["vertices"]),
        "joint_indices":array(array(integer,limits["skin_influences"],1),limits["vertices"])})
    return object_schema({"lengthUnit":{"const":"m"},"frame":{"const":"world"},"matrixConvention":{"const":"row-major"},
        "componentCoordinates":{"const":"bind-world"},"skinConvention":{"const":"world-joint-times-inverse-bind"},
        "components":array(component,limits["components"],1),"materials":array(material,limits["materials"],1),
        "joints":array(joint,limits["joints"]),"inverse_bind_matrices":array(array(vec(4),4,4),limits["joints"])})


class ExecutableNativeConstructor:
    """Ordinary E09 executable provider using the actual neutral materializer.

    Resource profiles and acquired study manifests are explicit construction
    inputs. Their existence is not presumed from an architecture configuration.
    """
    def __init__(self, *, resolver, evidence_resolver):
        self.resolver = resolver
        self.evidence_resolver = evidence_resolver

    def __call__(self, item, model, context, budget):
        from ..knowledge_providers import Assembly, ordinary_contract, character_voice_contract
        from .sound import structure_schema
        from .phonology import inventory_record, frontend_schema, score_schema
        from .speech import transcription_schema
        from .discourse import NarrativeMemory, plan_schema
        from .identification import observation_schema
        from ..knowledge_providers import native_candidate_schema
        if item.derivative != model.spec.profile:
            raise OwnedFault("incompatible_provider", "Constructed executable topology differs from its owned derivative")
        spec = model.spec
        assembly = Assembly(item, budget, item.objective["namespace"])
        configuration = item.objective["native_product"]
        assets = item.objective["owned_assets"]
        tokenizer = ByteTokenizer(assets["tokenizer"]["merges"])
        if tokenizer.vocabulary > spec.vocabulary:
            raise OwnedFault("incompatible_tokenizer", "Constructed file's acquired vocabulary differs")
        evidence = self.evidence_resolver(item.evidence_roots, item.grant, budget)
        actual = {record["root"]: record for record in evidence}
        default_taxonomy = None
        if item.derivative == "E08":
            from .identification_default import acquired_default_taxonomy
            from ..knowledge_providers import compile_taxonomy
            default_taxonomy = acquired_default_taxonomy(assets.get("default_taxonomy"), available_evidence=actual)
            default_object = assembly.object("owned/default-taxonomy", "identification:owned-default-taxonomy", default_taxonomy)
            default_operation = "identification.default-taxonomy.traverse"
            assembly.program(default_operation, compile_taxonomy(default_taxonomy["taxonomy"]),
                ordinary_contract("identification", "default-characterization", ["subject", "observations", "sceneryOnly"],
                    ["rows", "canonicalFactsAssertedVisible", "subject", "state"], nullable=["subject"]), dependencies=[default_object])
            assembly.data["ownedDefaultTaxonomy"] = {"object": default_object, "revision": default_taxonomy["revision"], "operation": assembly.operation(default_operation)}
            carrier_root=assets.get("approved_pregraph_carrier_evidence")
            if carrier_root is not None:
                from .pregraph_identity_fit_native import CARRIER_OPERATION, pregraph_carrier_contract, pregraph_carrier_program
                if not isinstance(carrier_root,str) or carrier_root not in actual:
                    raise OwnedFault("unavailable_evidence","Grouped fit carrier needs its exact authorized approval evidence")
                native=actual[carrier_root].get("native")
                approved=native.get("approvedPregraphGroupFit") if isinstance(native,dict) else None
                if not isinstance(approved,dict):
                    raise OwnedFault("unavailable_evidence","Approval evidence does not contain a native grouped fit")
                assembly.program(CARRIER_OPERATION,pregraph_carrier_program(assembly.namespace,approved),pregraph_carrier_contract())
        entries, codecs, plans, studies = [], [], [], []
        audio_study_operations={};audio_observation_operations={};audio_alignment_operations={}
        calibration_revision_candidates = []
        policy = item.objective["export_policy"]
        maximum_input = item.objective["maximum_input_bytes"]
        capacities = configuration["resource_profiles"]
        if not capacities:
            raise OwnedFault("unavailable_resource", "Executable has no admitted native task resource profiles")
        if item.derivative=="E03" and not any(p.get("texture") is not None for p in capacities):
            raise OwnedFault("unavailable_resource","An operative E03 needs a bounded learned surface texture profile")

        def contract(name, inputs, outputs, *, nullable=()):
            value = ordinary_contract(item.derivative.lower(), name, inputs, outputs, nullable=nullable)
            if "nativeConstruction" in value["inputs"]:
                value["inputs"]["nativeConstruction"]["semantic_id"] = "asterion:native/construction"
                value["inputs"]["nativeConstruction"]["native_type"] = "asterion:native-construction"
            if "nativeScore" in value["inputs"]:
                value["inputs"]["nativeScore"]["semantic_id"] = "asterion:sound/score"
                value["inputs"]["nativeScore"]["native_type"] = "asterion:native-score"
            return value

        def tensor(name, entry, shapes, *, root="", output_extent=None, outputs=()):
            value = {"operation":name,"entry":entry,"input_shapes":shapes,"root":root,"output_extent":output_extent,
                "max_input_bytes":maximum_input,"contract":contract(name,shapes,outputs)}
            entries.append(value)
            return name

        def decoder(name, schema, root, profile, context_capacity, *, dynamic_schema=None, captured=False):
            value = {"operation":name,"entry":"sequence.decode","root":root,"schema":schema,
                "policy":assets[profile["decode_policy"]],"tokenizer":tokenizer,"token_capacity":profile["token_capacity"],
                "context_capacity":context_capacity,"max_input_bytes":maximum_input,"schema_input":dynamic_schema,
                "encode_context":captured,"contract":contract(name,(["captured_context"] if captured else ["context_tensor","context_mask"])+([dynamic_schema] if dynamic_schema else []),
                ["complete","values","decode_policy","bounded_search"])}
            entries.append(value)
            return name

        def codec(name, format_, *, input_="media", kernel="media.encode", **settings):
            outputs={"image":["pixels","sourceSha256","native"],"wav":["audio","sampleRate","sourceSha256"],
                "audio":["audio","sampleRate","sourceSha256","native"],
                "video":["frames","positions","durations","sourceSha256","native"],
                "text":["text"],"text-original":["text","sourceSha256","native"],"json":["value","sourceSha256"],"glb":["parts","nodes","skins","animations","images","document","nativeBytes","sourceSha256"]}.get(format_,[]) if kernel=="media.decode" else ["bytes","mime","sha256","format",*(["metadata"] if format_ in ("gif","apng","ugoira","mov") or settings.get("layout") in ("image-tiles","native-exact-correction") or settings.get("nativeRasterObservation") is True else [])]
            if settings.get("optionalMechanicalExport") or settings.get("optionalObservedFiniteExport"):
                outputs=["state","status","artifact"]
            codecs.append({"operation":name,"program":{"schema":"asterion.codec/1","format":format_,"input":input_,**settings},
                "kernel":kernel,"max_input_bytes":maximum_input,
                "contract":contract(name,["bytes","track","schedule"] if kernel=="media.decode" and format_=="video" else ["bytes","track"] if kernel=="media.decode" and format_=="audio" else ["bytes","sourceMime"] if kernel=="media.decode" and format_=="text-original" else ["bytes"] if kernel=="media.decode" else [input_,"durations",*(["plays"] if settings.get("playCountInput") else [])] if format_ in ("apng","gif","ugoira","mov") and settings.get("layout")!="animation-frames" else [input_],
                    outputs,nullable=("track","schedule") if kernel=="media.decode" and format_=="video" else ("track",) if kernel=="media.decode" and format_=="audio" else ())})
            return name

        def signal(name,operation,inputs,*,nullable=(),**settings):
            codecs.append({"operation":name,"program":{"schema":"asterion.signal/1","operation":operation,
                "numericPolicy":"strict-reference-v1",**settings},"kernel":"signal.program","max_input_bytes":maximum_input,
                "contract":contract(name,inputs,["signal","sampleRate","clock","state","measurement"],nullable=nullable)})
            return name

        def language_acquisition(base,label,text_decode):
            from .linguistic_acquisition_native import linguistic_policy
            from .knowledge_reconstruction_native import reconstruction_contract
            acquired=linguistic_policy(assets["linguistic_acquisition"])
            if not set(acquired["calibration"]["evidence"])<=actual.keys():
                raise OwnedFault("unavailable_linguistic_calibration","Linguistic induction calibration is outside the actual acquired evidence")
            plans.append({**base,"operation":"acquire/native/E07/"+label,"kind":"native-linguistic-acquisition","derivative":"E07",
                "entries":{"text_decode":text_decode},"linguistic_policy":acquired,"mode":"deterministic","input_defaults":{},
                "contract":reconstruction_contract("E07")})

        def gesture_acquisition(base,label,audio_decode):
            from .gesture_native import gesture_policy,gesture_model
            from .knowledge_reconstruction_native import reconstruction_contract
            acquired=gesture_policy(assets["gesture_acquisition"])
            if not set(acquired["calibration"]["evidence"])<=actual.keys():
                raise OwnedFault("unavailable_gesture_calibration","Gesture fitting calibration is outside the actual acquired evidence")
            model=gesture_model(assets["gesture_model"],actual,require_acquired=False)
            plans.append({**base,"operation":"acquire/native/E06/"+label,"kind":"native-gesture-acquisition","derivative":"E06",
                "entries":{"audio_decode":audio_decode},"gesture_policy":acquired,"gesture_model":model,"mode":"deterministic","input_defaults":{},
                "contract":reconstruction_contract("E06")})

        def recognition_calibration(base,label):
            from .recognition_calibration_native import calibration_policy
            from .knowledge_reconstruction_native import reconstruction_contract
            acquired=calibration_policy(assets["recognition_calibration_acquisition"])
            plans.append({**base,"operation":"acquire/native/E08/"+label,"kind":"native-recognition-calibration","derivative":"E08",
                "entries":{},"calibration_policy":acquired,"mode":"deterministic","input_defaults":{},"contract":reconstruction_contract("E08")})

        def portrait_research_calibration(base,label):
            from .recognition_calibration_native import calibration_policy
            from .knowledge_reconstruction_native import reconstruction_contract
            full=assets["recognition_calibration_acquisition"]
            banks={key:value for key,value in full["banks"].items() if value.get("target")=="portrait"}
            if not banks:
                return
            acquired=calibration_policy({**full,"banks":banks},portrait_only=True)
            plans.append({**base,"operation":"acquire/native/E09/portrait/"+label,"kind":"native-recognition-calibration","derivative":"E09",
                "entries":{},"calibration_policy":acquired,"mode":"deterministic","input_defaults":{},"contract":reconstruction_contract("E09")})

        def flow(name, profile, native_count, *, root="", source=False):
            shapes={"state":profile["latent_shape"],"time":[1],"native":[1,native_count,spec.context_width],"native_mask":[1,1,1,native_count]}
            if source:
                shapes["source"]=profile["latent_shape"]
            entries.append({"operation":name,"entry":"tensor.flow","root":root,"input_shapes":shapes,
                "steps":profile["steps"],"maximum_steps":profile["maximum_steps"],"max_input_bytes":maximum_input,
                "contract":contract(name,shapes,["state"])})
            return name

        for profile in capacities:
            label=profile["id"]
            prefix="owned/"+label+"/"
            context_capacity=profile["context_capacity"]
            context_shape=[1,context_capacity,spec.context_width]
            context_entry=prefix+"context"
            context_descriptor={"operation":context_entry,"entry":"sequence.encode","tokenizer":tokenizer,
                "context_capacity":context_capacity,"max_input_bytes":maximum_input,"input_name":"text","text_only":True,
                "contract":contract(context_entry,["text"],["context","mask","tokenCount"])}
            entries.append(context_descriptor)
            operation="produce/"+label
            document_task_operation=None
            sound_task_operation=None
            native_entries={"context":context_entry}
            defaults={"namespace":assembly.namespace,"task":{},"selection":None,"deterministic":False,"nativeInputs":{}}
            if item.derivative in ("E01","E02","E03","E04"):
                defaults["nativeConstruction"]=None
            if item.derivative in ("E01","E02","E04"):
                defaults["nativeProtection"]=None
            if item.derivative in ("E01","E02"):
                from .visual_knowledge_native import visual_knowledge_defaults,visual_knowledge_slots,visual_knowledge_controls
                defaults.update(visual_knowledge_defaults())
                defaults["nativeReferenceMode"]="reconstruction"
                visual_slots=visual_knowledge_slots()
                visual_controls=visual_knowledge_controls()
            else:
                visual_slots=[];visual_controls={}
            if item.derivative in ("E03","E04"):
                from .visual_knowledge_native import production_theme_controls
                theme_slot,theme_controls=production_theme_controls()
                defaults.update(themeSource=None,themeSelection=None)
            if item.derivative=="E03":
                defaults["referenceCameras"]=[]
                defaults["styleSource"]=None
                defaults["rigAcquisition"]=None
                defaults["articulationMotion"]=None
                defaults["surfaceTexture"]="auto"
                defaults["surfaceFit"]=None
                defaults["nativeSurfaceCorrection"]=None
                defaults["protectedSurfaceRaster"]=None
                defaults["protectedSurfaceRasterReplay"]=None
                defaults["surfaceConstruction"]=None
                defaults["solidReconstruction"]=None
                defaults["directDepthConstruction"]=None
                defaults["directDepthPreset"]="auto"
                defaults["sourcePose"]=profile["source_pose"]
            if item.derivative=="E04":
                defaults["duration"]=profile["duration"]
                defaults.update(instruction="",nativeArtwork=None,motionSources=[],outputFormat="apng",
                    nativeAnimationCorrection=None,playback="auto")
            elif item.derivative=="E05":
                defaults.update(processing={},nativeScore=None,voiceProvider=None,producer=None,soundMode="auto",referenceRole=None,referenceWindow=None,voiceLyrics=[])
            elif item.derivative=="E06":
                defaults.update(transcript=None,voiceIdentity=None,score=None,preserveTiming=True,deliveryMode="auto",locale=None,localeSpans=[],pronunciationContext=[])
            elif item.derivative=="E07":
                defaults.update(nativeMemory={"entities":{},"assertions":{},"events":{}},memoryHandle=None,
                                memoryPointer="/payload/data/narrative",protectedAssertions=[],originalText=None,protectedSpans=[],revisionEditSpans=[],
                                permittedAmbiguities=[],semanticProtectedSpans=[],realizationMode="learned",documentContext=None,documentPlan=None,
                                narrativePerspective=None,narrativePerspectives={},writingLocale=None,writingPlanChoice=None,factualSources=None,
                                documentSource=None,documentSourcePointer="/payload",documentRevisionUnits=[],documentAction="create",outputFormat="txt")
            elif item.derivative=="E08":
                defaults.update(taxonomy=None,characters=[],pregraphFit=None,reviewConceptModel=None)
            plan={"operation":operation,"entries":native_entries,"max_input_bytes":maximum_input,"mode":"creative",
                "export_policy":policy,"input_defaults":defaults,"context_shape":context_shape,"context_width":spec.context_width,
                "contract":contract(operation,["instruction","seed","revision",*defaults],["artifacts","objects","outputs","construction","state"],nullable=defaults)}
            native_capacity=context_capacity
            if item.derivative in ("E03","E04"):
                plan["maximum_original_geometry_bytes"]=profile["maximum_source_bytes"]
                native_entries["geometry_decode"]=codec(prefix+"source-geometry","glb",kernel="media.decode")
            if item.derivative in ("E01","E02","E03","E04","E05","E08"):
                construction_profile=profile["construction"]
                nodes,labels=construction_profile["nodes"],construction_profile["label_tokens"]
                plan["construction_profile"]=construction_profile
                native_capacity+=nodes
                native_entries["construction_labels"]=prefix+"native-field-labels"
                entries.append({"operation":native_entries["construction_labels"],"entry":"sequence.tokenize","tokenizer":tokenizer,
                    "token_capacity":labels,"max_input_bytes":maximum_input,"input_name":"captured","text_only":False,
                    "contract":contract(native_entries["construction_labels"],["captured"],["tokens","mask","tokenCount"])})
                native_entries["construction_fields"]=tensor(prefix+"native-construction","native.construction",
                    {"labels":[1,nodes,labels],"fields":[1,nodes,16],"adjacency":[1,nodes,nodes],"valid":[1,nodes]},outputs=["context","mask"])
            controls=[]
            if item.derivative=="E05":
                controls.append({"id":"soundMode","label":"Sound construction","type":"choice","default":"auto",
                    "options":[{"value":"auto","label":"From reference or direction"},{"value":"music","label":"Musical score"},
                        {"value":"acoustic","label":"Acoustic events"},{"value":"hybrid","label":"Music and acoustic events"}]})
            elif item.derivative=="E06":
                controls.append({"id":"deliveryMode","label":"Vocal delivery","type":"choice","default":"auto",
                    "options":[{"value":"auto","label":"From score or source"},{"value":"speech","label":"Speak"},{"value":"singing","label":"Sing"}]})
            if item.derivative in ("E01","E02","E04","E05","E06"):
                extent=list(profile["extent"])
                dimensions=3 if item.derivative=="E04" else 1 if item.derivative in ("E05","E06") else 2
                if len(extent)!=dimensions or any(type(n) is not int or n<=0 for n in extent):
                    raise OwnedFault("invalid_resource_profile", "Owned domain extent differs from its actual topology")
                profile={**profile,"latent_shape":[1,spec.latent_channels,*[math.ceil(n/(2**len(spec.codec_widths))) for n in extent]]}
                root="audio" if item.derivative=="E05" else "waveform" if item.derivative=="E06" else ""
                native_entries["codec"]=tensor(prefix+"decode","codec.decode",{"latent":profile["latent_shape"]},root=root,output_extent=extent,outputs=["media"])
                plan.update(extent=extent,latent_shape=profile["latent_shape"],context_shape=context_shape)
                if item.derivative in ("E01","E02","E04"):
                    from .editing import calibration_policy
                    calibration_policy(assets["edit_calibration"])
                    plan["edit_calibration"]=assets["edit_calibration"]
                    native_entries["edit_localization"]=tensor(prefix+"edit-localization","visual.edit-localization",
                        {"image":[1,spec.input_channels,*extent[-2:]],"native":[1,native_capacity,spec.context_width],"native_mask":[1,1,1,native_capacity]},
                        outputs=["logits","probability"])
                    plan["kind"]="native-visual-flow"
                    native_entries["flow"]=flow(prefix+"flow",profile,native_capacity)
                    native_entries["flow_source"]=flow(prefix+"flow-source",profile,native_capacity,source=True)
                    native_entries["source_codec"]=tensor(prefix+"source-encode","source.animation" if item.derivative=="E04" else "codec.encode",
                        {"media":[1,spec.input_channels,*extent[-2:]]},output_extent=extent,outputs=["latent"])
                    native_entries["source_decode"]=codec(prefix+"source-image","image",kernel="media.decode",
                        conditioningChannels=spec.input_channels)
                    native_entries["export"]=codec(prefix+"export","apng" if item.derivative=="E04" else "png",layout="NCTHW" if item.derivative=="E04" else "NCHW",sampleDomain="signed-unit",
                        **({"playCountInput":"plays","plays":1} if item.derivative=="E04" else {"nativeRasterObservation":True}))
                    if item.derivative in ("E01","E02"):
                        from .visual_tiling_native import tiling_policy
                        factor=2**len(spec.codec_widths)
                        high=tiling_policy(profile["high_resolution"],extent,factor)
                        plan.update(maximum_source_bytes=profile["maximum_source_bytes"],maximum_source_pixels=high["maximumPixels"],
                            source_conditioning_channels=spec.input_channels,preserve_original_bit_depth=True)
                        native_entries["exact_edit_export"]=codec(prefix+"native-exact-correction","png",layout="native-exact-correction",maximumPixels=math.prod(extent))
                        provenance=assets["high_resolution_acquisition"]
                        if not provenance.get("revision") or not provenance.get("evidence") or not set(provenance["evidence"])<=actual.keys():
                            raise OwnedFault("unacquired_high_resolution","Global overview, absolute-position detail and seam fidelity require actual owned multiscale acquisition evidence")
                        native_entries["tile_retain"]=codec(prefix+"retained-native-image-tile","asterion-image-tile",layout="native-image-tile",maximumTilePixels=math.prod(extent))
                        native_entries["edit_tile_retain"]=codec(prefix+"retained-exact-source-and-correction-tile","asterion-image-tile",layout="native-image-tile",sampleFormat="exact-source-and-candidate-rgba16",maximumTilePixels=math.prod(extent),editCalibration=assets["edit_calibration"])
                        native_entries["tiles_export"]=codec(prefix+"complete-stream-image","png",layout="image-tiles",
                            maximumTilePixels=math.prod(extent),preserveExactSourceBitDepth=True,
                            localGrade="asterion.local-raster-grade/1",**high)
                        native_entries["hires_source_decode"]=codec(prefix+"source-image-overview","image",kernel="media.decode",
                            conditioningChannels=spec.input_channels,conditioningExtent=[extent[1],extent[0]],maximumPixels=high["maximumPixels"])
                        image_task="produce/high-resolution-task/"+label
                        image_defaults={**defaults,"width":None,"height":None,"nativeEdit":None,"nativeReferenceMode":"reconstruction"}
                        image_request=contract(image_task+"/request",["instruction","seed","revision",*image_defaults],
                            ["artifacts","objects","outputs","construction","state"],nullable=(*defaults,"width","height","nativeEdit"))
                        plans.append({**plan,"operation":image_task,"kind":"native-tiled-image-task","high_resolution":high,"codec_factor":factor,"acquisition":provenance,
                            "maximum_source_bytes":profile["maximum_source_bytes"],"source_conditioning_channels":spec.input_channels,
                            "mode":"creative","continuation_protocol":"asterion.continuation/1","request_contract":image_request,"request_defaults":image_defaults,"input_defaults":{},
                            "contract":contract(image_task,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                                ["protocol","status","phase","nativeState","continuation","retainedArtifacts"],nullable=["nativeState","continuation"])})
                        assembly.object("production/high-resolution/"+label,"owned:production-interface",{
                            "title":"High-resolution image construction","description":"Complete composition and retained native detail at the selected image extent.",
                            "actions":{"produce":{"operation":operation,"taskOperation":image_task,"continuationProtocol":"asterion.continuation/1","mode":"creative"}},
                            "actionLabels":{"produce":"Construct high-resolution image"},
                            "inputSlots":[{"id":"source","label":"Original source or reference","acceptedMimeTypes":["image/png","image/jpeg","image/webp","image/gif","image/bmp","image/x-ms-bmp"],
                                "extensions":[],"required":False,"multiple":False,"maxBytes":profile["maximum_source_bytes"],"nativeRoles":["source"]}],
                            "parameterControls":[{"id":"width","label":"Image width (optional; reconstruction keeps source proportions when either side is blank)","type":"integer","minimum":1,"maximum":high["maximumPixels"],"nullable":True},
                                {"id":"height","label":"Image height (optional; reconstruction keeps source proportions when either side is blank)","type":"integer","minimum":1,"maximum":high["maximumPixels"],"nullable":True}],
                            "inputDefaults":image_defaults,"nativeStateRetained":True,"cooperationSlots":visual_slots,
                             "contextualOperations":{**visual_controls,"nativeReferenceMode":{"input":"nativeReferenceMode","choices":[{"id":"reconstruction","label":"Reconstruct from original local detail"},{"id":"creative-reference","label":"Construct a new composition using reference"}],"default":"reconstruction"},
                                 "nativeEdit":{"input":"nativeEdit","schema":"asterion.image-region-correction/1",
                                 "coordinateFrame":"EXIF-oriented-original-pixels","regions":"half-open rectangles [x,y,width,height]",
                                 "protected":"half-open rectangles [x,y,width,height]","featherPixels":"nonnegative integer, inward only for rectangles",
                                 "maskRuns":"sorted disjoint [y,x,length,optional uint16 coverage] runs","protectedRuns":"sorted disjoint [y,x,length] runs; protection always wins",
                                 "localization":{"default":"explicit","choices":["explicit","acquired-feature"],"feature":"typed selected feature/role/anchor; required for acquired-feature","ambiguity":"block publication until resolved"},
                                 "sourceRole":"source","requiresOriginalExtent":True,"preserveSourceAlpha":True,
                                 "preserveExactSourceBitDepth":True,
                                 "retainedEnlargement":{"tileExtent":[extent[1],extent[0]],"overlap":high["overlapPixels"],
                                    "maximumTiles":high["maximumTiles"],"maximumPixels":high["maximumPixels"]},
                                 "localGrade":{"schema":"asterion.local-raster-grade/1","paintPercent":[1,100],
                                    "gain":[-100,100],"contrast":[-100,100],"saturation":[-100,100]},
                                 "promptRequired":False}}},role="executable.production")
                    if item.derivative=="E01":
                        from .illustration_native import drawing_profile,drawing_schema
                        from .illustration_continuation_native import continuation_policy
                        drawing=drawing_profile(profile["drawing"])
                        continuation_policy(drawing)
                        provenance=assets["analytic_drawing_acquisition"]
                        if not provenance.get("revision") or not provenance.get("evidence") or not set(provenance["evidence"])<=actual.keys():
                            raise OwnedFault("unacquired_anatomy","Intrinsic anatomy and drawing operators require their actual authorized acquisition evidence")
                        native_entries["drawing"]=decoder(prefix+"analytic-drawing",drawing_schema(drawing),"analytic_drawing",
                            {**profile,"decode_policy":drawing["decodePolicy"]},native_capacity)
                        native_entries["drawing_export"]=codec(prefix+"analytic-png","png",layout="native-illustration")
                        # A completed K04 vector/paint result is not an anatomy
                        # proposal. Render it directly with E01's own compositor
                        # rather than solve/reinterpret the subject again.
                        vector_operation="produce/vector-paint/"+label
                        vector_defaults={"nativeIllustration":None}
                        plans.append({**plan,"operation":vector_operation,"kind":"native-vector-raster",
                            "entries":{"drawing_export":native_entries["drawing_export"]},
                            "input_defaults":vector_defaults,
                            "contract":contract(vector_operation,["instruction","seed","revision","nativeIllustration"],
                                ["artifacts","objects","outputs","construction","state"])})
                        assembly.object("production/vector-paint/"+label,"owned:production-interface",{
                            "title":"Native vector and paint realization",
                            "description":"Realize an already constructed native vector and paint state without replacing its anatomy or style.",
                            "actions":{"produce":{"operation":vector_operation,"mode":"creative"}},
                            "actionLabels":{"produce":"Rasterize native vector and paint"},
                            "inputSlots":[],"parameterControls":[],"inputDefaults":vector_defaults,
                            "nativeStateRetained":True},role="executable.production")
                        pixel_reader=prefix+"drawing-verify-png-pixel"
                        native_entries["drawing_pixel_decode"]=pixel_reader
                        codecs.append({"operation":pixel_reader,"program": {"schema":"asterion.codec/1","format":"png-pixels",
                            "maximumPixels":math.prod(extent),"maximumPointSamples":min(64,drawing["maximumVisiblePieces"])},
                            "kernel":"media.decode","max_input_bytes":maximum_input,
                            "contract":contract(pixel_reader,["bytes","points"],["width","height","samples","sourceSha256"])})
                        from .animation_vector_native import SOURCE_OPERATION as vector_source_operation, source_contract as vector_source_contract
                        if not any(candidate["operation"]==vector_source_operation for candidate in plans):
                            plans.append({**plan,"operation":vector_source_operation,"kind":"native-vector-source","entries":{},
                                "mode":"deterministic","input_defaults":{"object":None},"contract":vector_source_contract()})
                        from .visual_knowledge_native import clinical_morphology_slot
                        drawing_operation="produce/drawing/"+label
                        drawing_defaults={**defaults,"nativeDrawing":None,"drawingConstraints":[],"editableParameters":None,
                            "protectedFeatures":[],"styleSource":None,"authorityChecks":[],"visibilityChecks":[],"nativeCharacterMark":None,
                            "clinicalMorphologySource":None,"clinicalMorphology":None,"clinicalMorphologyAuto":False,"clinicalMorphologyView":None}
                        drawing_plan={**plan,"operation":drawing_operation,"kind":"native-analytic-drawing","drawing_profile":drawing,
                            "input_defaults":drawing_defaults,"acquisition":provenance,
                            "contract":contract(drawing_operation,["instruction","seed","revision",*drawing_defaults],
                                ["artifacts","objects","outputs","construction","state"],nullable=drawing_defaults)}
                        plans.append(drawing_plan)
                        drawing_task="produce/drawing-task/"+label
                        drawing_task_defaults={**drawing_defaults,"maximumStageSteps":1}
                        plans.append({**drawing_plan,"operation":drawing_task,"kind":"native-analytic-drawing-task",
                            "mode":"creative","continuation_protocol":"asterion.continuation/1",
                            "request_contract":contract(drawing_task+".request",["instruction","seed","revision",*drawing_task_defaults],[],nullable=drawing_task_defaults),
                            "request_defaults":drawing_task_defaults,"input_defaults":{},
                            "contract":contract(drawing_task,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                                ["protocol","status","phase","nativeState","continuation","retainedArtifacts"],nullable=["nativeState","continuation"])})
                        assembly.object("production/drawing/"+label,"owned:production-interface",{
                            "title":"Anatomical and planar drawing","description":"Construct articulated anatomy, original planar curves, projective contours and material paint from the requested composition.",
                            "actions":{"produce":{"operation":drawing_operation,"taskOperation":drawing_task,"continuationProtocol":"asterion.continuation/1","mode":"creative"}},"actionLabels":{"produce":"Construct editable drawing"},
                            "inputSlots":[],"cooperationSlots":[*visual_slots,clinical_morphology_slot(),{"id":"styleSource","label":"Apply Art Style to finished drawing","semanticRole":"asterion:style/native",
                                "multiple":False,"required":False,"requiredContract":ordinary_contract("style","apply",["native","protectedFeatures","seed"],
                                    ["native","protectedFeatures","receiverModified"],nullable=["seed"])}],
                            "parameterControls":[{"id":"clinicalMorphologyAuto","type":"boolean","default":False,
                                "label":"Construct a clinical study from the selected measured Character"}],
                            "inputDefaults":drawing_task_defaults,"nativeStateRetained":True,
                            "contextualOperations":{**visual_controls,"clinicalMorphology":{"input":"clinicalMorphology","sourceSlot":"clinicalMorphologySource",
                                "schema":"asterion.native-clinical-morphology-selection/1","purpose":"nonsexual-clinical-anatomical-study",
                                "automaticSelectionInput":"clinicalMorphologyAuto","automaticScope":"exact attached Character retained measured morphology only",
                                "scope":"original-bound-meter-landmarks-as-learned-proposal-conditioning","requiresPreexistingIllustration":False,
                                "artisticAcceptance":"independent-pending"},
                                "retainedDrawingCorrection":{"schema":"asterion.retained-drawing-correction/1","source":"retained-analytic-drawing","scope":"exclusive-feature-parameter-incidence","preserve":"all-other-native-state"}}},role="executable.production")
                    if item.derivative=="E04":
                        from .animation_exports import format_control, gif_policy, ugoira_clock_policy
                        plan["ugoira_clock"]=ugoira_clock_policy(profile.get("ugoira_clock","exact"))
                        from .artwork_motion_placement_native import PORT as PLANAR_PLACEMENTS
                        from .artwork_free_actions import PORT as FREE_ACTIONS, control_defaults as free_defaults, controls as free_controls, schema as free_schema
                        from .motion_verification_native import related_verifier
                        artwork=profile["artwork"]
                        observed_layers=[]
                        if "artwork_layer_acquisition" in assets:
                            from .animation_original_layers import observed_artwork_layouts
                            observed_layers=observed_artwork_layouts(assets["artwork_layer_acquisition"],actual,
                                extent,spec.input_channels,artwork["limits"],budget)
                        timed_controls=free_controls(observed_layers,artwork)
                        axis_overlap_control={"id":"motionOverlapMode","label":"Overlapping Motion","type":"choice","default":"source",
                            "options":[{"value":"source","label":"Keep each Motion’s composition"},
                                {"value":"disjoint-axes","label":"Combine independent horizontal and vertical moves"},
                                {"value":"joint-blend","label":"Blend two motions while keeping attachments"}]}
                        overlap_balance_control={"id":"motionOverlapFirstWeight","label":"Two-motion blend: first clip balance",
                            "type":"number","minimum":0.001,"maximum":0.999,"default":0.5}
                        planar_defaults={**defaults,PLANAR_PLACEMENTS:[],FREE_ACTIONS:[],**free_defaults(),
                            "motionOverlapMode":"source","motionOverlapFirstWeight":0.5}
                        plan["input_defaults"]=planar_defaults
                        plan["contract"]=contract(operation,["instruction","seed","revision",*planar_defaults],
                            ["artifacts","objects","outputs","construction","state"],nullable=planar_defaults)
                        gif=gif_policy(profile["gif"])
                        duration_control={"id":"duration","label":"Duration","type":"number","minimum":0.001,
                            "units":"seconds","default":profile["duration"]}
                        controls=[duration_control,format_control(),axis_overlap_control,overlap_balance_control,*timed_controls]
                        from .animation_exports import playback_control, stream_format_control
                        controls.append(playback_control())
                        native_entries["export_gif"]=codec(prefix+"gif","gif",layout="NCTHW",sampleDomain="signed-unit",playCountInput="plays",plays=1,gifPolicy=gif)
                        native_entries["export_ugoira"]=codec(prefix+"ugoira","ugoira",layout="NCTHW",sampleDomain="signed-unit",
                            ugoiraClock=plan["ugoira_clock"])
                        native_entries["export_mov"]=codec(prefix+"mov","mov",layout="NCTHW",sampleDomain="signed-unit")
                        from . import animation_vector_finite_hinge as vector_hinge
                        vector_hinge_calibrations=vector_hinge.enroll(assets.get("vector_hinge_acquisition"),actual,extent)
                        vector_short_plan=None
                        if extent[0]>=2:
                            from .animation_vector_native import ROLE as vector_source_role,SOURCE_OPERATION as vector_source_export,source_contract as vector_source_contract,vector_controls,vector_defaults
                            vector_kernel=prefix+"render-native-vector-timeline"
                            vector_operation="produce/planar-vector/"+label
                            vector_parameters=vector_controls(profile["duration"],artwork["numerics"]["maximumDisplacement"])
                            vector_input_defaults=vector_defaults(vector_parameters)
                            if vector_hinge_calibrations:
                                vector_parameters=vector_parameters+vector_hinge.controls()
                                vector_input_defaults.update(vector_hinge.defaults())
                            vector_outputs=["artifacts","objects","outputs","construction","state"]
                            vector_entries={role:native_entries[role] for role in ("export","export_gif","export_ugoira","export_mov")}
                            vector_entries["vector_raster"]=vector_kernel
                            codecs.append({"operation":vector_kernel,"program":{"schema":"asterion.codec/1","layout":"animation-editable-vector",
                                "format":"png","continuousPaint":True,"frames":extent[0],"maximumPixels":math.prod(extent[1:]),
                                "maximumActions":artwork["limits"]["drivers"],"maximumDisplacement":artwork["numerics"]["maximumDisplacement"]},
                                "kernel":"media.encode","max_input_bytes":maximum_input,
                                "contract":contract(vector_kernel,["source","actions","previous","motion","paintObservation"],["media","timeline","observation"],
                                    nullable=["previous","paintObservation"])})
                            vector_short_plan={**plan,"operation":vector_operation,"kind":"native-vector-animation","entries":vector_entries,
                                "input_defaults":vector_input_defaults,"vector_hinge_calibrations":vector_hinge_calibrations,"vector_motion_policy":{
                                    "limits":artwork["limits"],"maximumCycles":artwork["maximumCycles"]},
                                "contract":contract(vector_operation,["seed","revision",*vector_input_defaults],vector_outputs,
                                    nullable=set(vector_input_defaults)-{"drawingSource"})}
                            plans.append(vector_short_plan)
                            from ..knowledge_motion_samples import sample_contract as vector_motion_contract
                            assembly.object("production/planar-vector/"+label,"owned:production-interface",{
                                "title":"Animate editable artwork","description":"Move chosen vector layers of an authorized saved drawing without flattening the original paths.",
                                "actions":{"produce":{"operation":vector_operation,"mode":"creative"}},
                                "actionLabels":{"produce":"Animate vector layers"},"inputSlots":[],"hideInstruction":True,
                                "nativeVectorPrevious":True,
                                "cooperationSlots":[{"id":"drawingSource","label":"Saved editable artwork","semanticRole":vector_source_role,
                                    "requiredContract":vector_source_contract(),"requiredProfile":"E01","operation":vector_source_export,
                                    "requiresQuery":True,"multiple":False,"required":True,
                                    "nativeVectorResultChoice":True,"maximumCanvasPixels":math.prod(extent[1:])},
                                    {"id":"motionSources","label":"Motion files","semanticRole":"asterion:motion/sample-times",
                                     "requiredContract":vector_motion_contract(),"requiresQuery":True,"multiple":True,"required":False},
                                    *([vector_hinge.clip_slot()] if vector_hinge_calibrations else [])],
                                "parameterControls":vector_parameters,"inputDefaults":vector_input_defaults,
                                "nativeStateRetained":True},role="executable.production")
                        phase_long=None
                        if "long_animation" in profile:
                            from .animation_continuation_native import (animation_window_policy, pin_material_charts,
                                pin_learned_layers, pin_temporal_material_change, registered_paint_occupancy)
                            factor=2**len(spec.codec_widths)
                            evidence=assets.get("animation_continuation_acquisition",{})
                            if not evidence.get("revision") or not evidence.get("evidence") or not set(evidence["evidence"])<=actual.keys():
                                raise OwnedFault("unacquired_temporal_continuation","Long E04 windows need actual authorized model and overlap calibration evidence")
                            registrations={}
                            window_policy=animation_window_policy(profile["long_animation"],extent,factor,
                                actual=actual,authorized=evidence["evidence"],budget=budget,registrations=registrations)
                            try:
                                pin_material_charts(window_policy,actual,evidence["evidence"],registrations=registrations)
                            except BaseException:
                                budget.release(sum(registered_paint_occupancy(row) for row in registrations.values()))
                                raise
                            pin_learned_layers(window_policy,actual,evidence["evidence"])
                            stable_material=window_policy.get("learnedLayerCompletion")
                            if stable_material is not None and stable_material["schema"]=="asterion.native-planar-learned-layer-policy/2":
                                plan.update(short_planar_layer_completion=stable_material,short_planar_layer_factor=factor)
                            dynamic_rest_demand=("short_planar_layer_completion" in plan and
                                "revealedMaterialContinuity" not in window_policy)
                            if "committedFeatureTracking" in window_policy:
                                from .animation_feature_tracking_native import pin_feature_tracks
                                pin_feature_tracks(window_policy["committedFeatureTracking"],actual,evidence["evidence"],spec.input_channels)
                            if "heldOutTemporalFlow" in window_policy:
                                from .animation_temporal_flow import enrolled_temporal_flow
                                window_policy["heldOutTemporalFlow"]=enrolled_temporal_flow(window_policy["heldOutTemporalFlow"],
                                    window_policy.get("committedFeatureTracking"),actual,evidence["evidence"],extent=extent,
                                    maximum_frames=window_policy["maximumFrames"],namespace=assembly.namespace,budget=budget)
                                if spec.input_channels not in (3,4) and any("resource" in row["original"] for row in window_policy["heldOutTemporalFlow"]):
                                    raise OwnedFault("invalid_planar_temporal_flow","An exact raw-video locator needs compatible signed RGB(A) raster patch observability")
                            pin_temporal_material_change(window_policy)
                            flow_capture=prefix+"reopen-exact-original-planar-flow-capture"
                            from .animation_vector_paint_observation import enroll_vector_paint
                            vector_paint=enroll_vector_paint(window_policy.get("heldOutTemporalFlow",()),actual,extent)
                            if vector_paint and vector_short_plan is not None:
                                vector_short_plan["vector_paint_evidence"]=vector_paint
                                vector_short_plan["entries"]["vector_paint_original"]=flow_capture
                            temporal_flow_controls=[]
                            if "heldOutTemporalFlow" in window_policy:
                                layer_completion=window_policy.get("learnedLayerCompletion",{})
                                material_witness=layer_completion.get("independentVisibleChange",{}).get("witness")
                                comparison_options=[{"value":row["id"],"label":row["label"]}
                                    for row in window_policy["heldOutTemporalFlow"] if material_witness in (None,row["id"])]
                                temporal_flow_controls=[{"id":"temporalFlowWitness","label":"Compare actual motion to an original recording",
                                    "type":"choice","default":material_witness or "none",
                                    "options":([{"value":"none","label":"Do not compare to a recording"}] if material_witness is None else [])+
                                        comparison_options}]
                            window_operation=prefix+"retain-animation-window"
                            native_entries["retain_animation_window"]=window_operation
                            retention_policy={k:v for k,v in window_policy.items() if k not in ("registeredInferredPaint","sourceChartFallback")}
                            window_codec={"operation":window_operation,"program":{"schema":"asterion.codec/1","format":"png","input":"media",
                                "layout":"animation-window","windowFrames":extent[0],"height":extent[1],"width":extent[2],
                                "latentShape":profile["latent_shape"],"codecFactor":factor,**retention_policy,
                                **({"allowGrowingLearnedRestRoster":True} if dynamic_rest_demand else {})},
                                "kernel":"media.encode","max_input_bytes":maximum_input,
                                "contract":contract(window_operation,["media"],["nextIndex","nativeTail","anchor","retained","overlapObservation","nativeWindow","correctionObservation"],
                                    nullable=["nativeTail","anchor","overlapObservation","correctionObservation"])}
                            codecs.append(window_codec)
                            window_project=prefix+"project-retained-animation-window-frame"
                            native_entries["project_animation_window_frame"]=window_project
                            codecs.append({"operation":window_project,"program":{"schema":"asterion.codec/1","format":"png",
                                "layout":"animation-window-frame","windowFrames":extent[0],"height":extent[1],"width":extent[2],
                                "channels":spec.input_channels,"maximumFrames":window_policy["maximumFrames"],
                                "maximumEncodedFrameBytes":window_policy["maximumEncodedFrameBytes"]},
                                "kernel":"media.encode","max_input_bytes":maximum_input,
                                "contract":contract(window_project,["index","window","locator","retained"],
                                    ["index","windowSha256","verifiedBlocks","bytes","sha256","mime"])})
                            native_entries["animation_latent_decode"]=codec(prefix+"reopen-planar-window-latent","json",kernel="media.decode",
                                maximumBytes=math.prod(profile["latent_shape"])*32+512)
                            planar_blocks=spec.input_channels*extent[0]*((extent[1]*extent[2]+4095)//4096)
                            native_entries["animation_sample_decode"]=codec(prefix+"reopen-planar-window-samples","json",kernel="media.decode",
                                maximumBytes=max(4096*32+2,planar_blocks*320+512))
                            native_entries["export_animation_windows"]=codec(prefix+"complete-stream-planar-animation","apng",layout="animation-frames",
                                maximumFrames=window_policy["maximumFrames"],maximumEncodedFrameBytes=window_policy["maximumEncodedFrameBytes"],
                                maximumFramePixels=extent[1]*extent[2])
                            native_entries["export_animation_windows_mov"]=codec(prefix+"complete-stream-planar-mov","mov",layout="animation-frames",
                                maximumFrames=window_policy["maximumFrames"],maximumEncodedFrameBytes=window_policy["maximumEncodedFrameBytes"],
                                maximumFramePixels=extent[1]*extent[2])
                            native_entries["export_animation_windows_ugoira"]=codec(prefix+"complete-stream-planar-ugoira","ugoira",layout="animation-frames",
                                maximumFrames=min(window_policy["maximumFrames"],65533),maximumEncodedFrameBytes=window_policy["maximumEncodedFrameBytes"],
                                maximumFramePixels=extent[1]*extent[2],ugoiraClock=plan["ugoira_clock"])
                            if extent[0]>=4:
                                vector_task="produce/planar-vector-task/"+label
                                long_controls=[c for c in vector_parameters if c["id"]!="outputFormat"]+[
                                    stream_format_control(),{"id":"frameCount","label":"Frames","type":"integer","minimum":4,
                                        "maximum":window_policy["maximumFrames"],"default":extent[0]}]
                                vector_task_defaults=vector_defaults(long_controls)
                                if vector_hinge_calibrations:
                                    vector_task_defaults.update(vector_hinge.defaults())
                                vector_frame=prefix+"one-editable-vector-frame"
                                codecs.append({"operation":vector_frame,"program":{"schema":"asterion.codec/1","layout":"animation-editable-vector",
                                    "format":"png","frameSampling":True,"continuousPaint":True,"frames":window_policy["maximumFrames"],
                                    "maximumPixels":math.prod(extent[1:]),"maximumActions":artwork["limits"]["drivers"],
                                    "maximumDisplacement":artwork["numerics"]["maximumDisplacement"]},
                                    "kernel":"media.encode","max_input_bytes":maximum_input,
                                    "contract":contract(vector_frame,["source","actions","motion","previous","frame","frameCount","paintObservation"],
                                        ["media","timeline","observation"],nullable=["previous","paintObservation"])})
                                task_entries={"frame":vector_frame,"png":codec(prefix+"editable-vector-frame-png","png",layout="RGBA8"),
                                    "apng":native_entries["export_animation_windows"],"mov":native_entries["export_animation_windows_mov"],
                                    "ugoira":native_entries["export_animation_windows_ugoira"]}
                                if vector_paint:
                                    task_entries["vector_paint_original"]=flow_capture
                                plans.append({**plan,"operation":vector_task,"kind":"native-vector-animation-task","entries":task_entries,
                                    "vector_paint_evidence":vector_paint,"vector_hinge_calibrations":vector_hinge_calibrations,
                                    "vector_long_policy":{k:window_policy[k] for k in ("maximumFrames","maximumEncodedFrameBytes")},
                                    "vector_motion_policy":{"limits":artwork["limits"],"maximumCycles":artwork["maximumCycles"]},
                                    "mode":"creative","continuation_protocol":"asterion.continuation/1","input_defaults":{},
                                    "request_defaults":vector_task_defaults,
                                    "request_contract":contract(vector_task+"/request",["seed","revision",*vector_task_defaults],[],
                                        nullable=set(vector_task_defaults)-{"drawingSource"}),
                                    "contract":contract(vector_task,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                                        ["protocol","status","phase","nativeState","continuation","retainedArtifacts"],nullable=["nativeState","continuation"])})
                                assembly.object("production/planar-vector-task/"+label,"owned:production-interface",{
                                    "title":"Recoverable editable vector animation",
                                    "description":"Animate saved paths directly. Resume at the next safely saved frame.",
                                    "actions":{"produce":{"operation":vector_task,"taskOperation":vector_task,
                                        "mode":"creative","continuationProtocol":"asterion.continuation/1"}},
                                    "actionLabels":{"produce":"Start recoverable vector animation"},"inputSlots":[],"hideInstruction":True,
                                    "nativeVectorPrevious":True,
                                    "cooperationSlots":[{"id":"drawingSource","label":"Saved editable artwork","semanticRole":vector_source_role,
                                        "requiredContract":vector_source_contract(),"requiredProfile":"E01","operation":vector_source_export,
                                    "requiresQuery":True,"multiple":False,"required":True,
                                        "nativeVectorResultChoice":True,"maximumCanvasPixels":math.prod(extent[1:])},
                                        {"id":"motionSources","label":"Motion files","semanticRole":"asterion:motion/sample-times",
                                         "requiredContract":vector_motion_contract(),"requiresQuery":True,"multiple":True,"required":False},
                                        *([vector_hinge.clip_slot()] if vector_hinge_calibrations else [])],
                                    "parameterControls":long_controls,"inputDefaults":vector_task_defaults,"nativeStateRetained":True},role="executable.production")
                            long_operation="produce/planar-animation-task/"+label
                            long_defaults={**planar_defaults,"frameCount":extent[0],"outputFormat":"apng","checkpointFrameProjection":False}
                            if temporal_flow_controls:
                                long_defaults["temporalFlowWitness"]=material_witness or "none"
                            request_contract=contract(long_operation+"/request",["instruction","seed","revision",*long_defaults],
                                ["artifacts","objects","outputs","construction","state"],nullable=long_defaults)
                            long_plan={**plan,"operation":long_operation,"kind":"native-planar-animation-task","animation_windows":window_policy,
                                "acquisition":evidence,"codec_factor":factor,"mode":"creative","continuation_protocol":"asterion.continuation/1",
                                "request_contract":request_contract,"request_defaults":long_defaults,"input_defaults":{},
                                "contract":contract(long_operation,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                                    ["protocol","status","phase","nativeState","continuation","retainedArtifacts"],nullable=["nativeState","continuation"])}
                            if dynamic_rest_demand:
                                long_plan["windowed_rest_material_demand"]=True
                            plans.append(long_plan)
                            if temporal_flow_controls and spec.input_channels in (3,4):
                                # Reobserve signed sparse endpoints from actual original video,
                                # without requiring playback, learning or a model invocation.
                                flow_roster=window_policy["heldOutTemporalFlow"]
                                from .animation_temporal_flow import capture_program
                                observer=capture_program(window_policy,extent[2],extent[1],maximum_input)
                                flow_capture=prefix+"reopen-exact-original-planar-flow-capture"
                                native_entries["observe_temporal_capture"]=flow_capture
                                flow_operation="observe/planar-original-flow/"+label
                                codecs.append({"operation":flow_capture,"program":observer,
                                    "kernel":"media.decode","max_input_bytes":maximum_input,
                                    "contract":contract(flow_capture,["bytes","track","witnessId","mime"],["observation"],nullable=["track"])})
                                plans.append({**plan,"operation":flow_operation,"kind":"native-planar-original-temporal-flow",
                                    "entries":{"observe_temporal_capture":flow_capture},"original_flow_maximum_input":maximum_input,
                                    "original_flow_capture_program":observer,
                                    "original_flow_roster":[{k:row[k] for k in ("id","original")} for row in flow_roster],
                                    "mode":"deterministic","input_defaults":{"track":None},
                                    "contract":contract(flow_operation,["source","witnessId","track"],
                                        ["observation","sourcePin","independentEvidenceRoot","calibrationCreated"],nullable=["track"])})
                            if "animation_phase_acquisition" in assets:
                                from .animation_phase_native import FEATURE_OUTPUTS, SEAM_OUTPUTS, WINDOW_OUTPUTS, phase_enrollment, phase_lift_enrollment
                                phase=phase_enrollment(assets["animation_phase_acquisition"],actual)
                                if phase["policy"]["maximumPeriodFrames"]>window_policy["maximumFrames"]:
                                    raise OwnedFault("invalid_planar_phase_policy","Owning animation profile cannot admit that exact phase period extent")
                                phase_input="prepare/planar-phase-input/"+label
                                phase_seam="observe/planar-continuous-phase/"+label
                                base={**plan,"entries":{},"phase_enrollment":phase,"mode":"deterministic","input_defaults":{}}
                                plans.extend([
                                    {**base,"operation":phase_input,"kind":"native-planar-phase-input",
                                        "contract":contract(phase_input,["periodFrames","originFrame","strideFrames","sampleCount","harmonics"],
                                            FEATURE_OUTPUTS)},
                                    {**base,"operation":phase_seam,"kind":"native-planar-continuous-phase-observer",
                                        "contract":contract(phase_seam,["source"],[*SEAM_OUTPUTS,"sourcePin","instrumentEnrollment"])},
                                ])
                                if "animation_phase_lift_acquisition" in assets:
                                    from .animation_phase_acquisition_native import FIT_OUTPUTS, PHASE_FIT_OUTPUTS, phase_fit_enrollment
                                    phase_fit=phase_fit_enrollment(assets["animation_phase_lift_acquisition"],phase,actual,
                                        item.objective["namespace"],maximum_input,extent,factor,profile["latent_shape"])
                                    phase_policy=phase_fit["policy"]
                                    phase_decode=prefix+"reopen-aligned-original-phase-video"
                                    codecs.append({"operation":phase_decode,"program":{"schema":"asterion.codec/1","format":"video","input":"bytes",
                                        **phase_policy["codec"],"phaseAcquisition":{"windowFrames":extent[0],"height":extent[1],
                                            "width":extent[2],"channels":spec.input_channels,"codecFactor":factor}},
                                        "kernel":"media.decode","max_input_bytes":maximum_input,
                                        "contract":contract(phase_decode,["bytes","track","schedule","alignment"],["media","observation"],
                                            nullable=["track","schedule"])})
                                    # This genuinely consumes the entire video tensor. The
                                    # existing source.animation entry expands only a single still.
                                    phase_encode=tensor(prefix+"encode-aligned-original-phase-video","codec.encode",
                                        {"media":[1,spec.input_channels,*extent]},outputs=["latent"])
                                    phase_moments=prefix+"observe-original-phase-latent-moments"
                                    phase_fit_kernel=prefix+"fit-original-phase-harmonics"
                                    for operation_,layout,port,outputs_,nullable_ in (
                                        (phase_moments,"animation-phase-latent-moments","latent",
                                            ["latentShape","moments","cellsPerMoment","spatialResidualRetained"],[]),
                                        (phase_fit_kernel,"animation-phase-harmonic-fit","observations",FIT_OUTPUTS,
                                            ["bias","coefficients","minimumPivotRatio","calibratedRmse"])):
                                        codecs.append({"operation":operation_,"program":{**phase_policy,
                                            "schema":"asterion.planar-phase-acquisition-kernel/1","layout":layout,
                                            "latentShape":profile["latent_shape"],"harmonics":phase_fit["harmonics"],"sourceWindowFrames":extent[0]},
                                            "kernel":"media.encode","max_input_bytes":maximum_input,
                                            "contract":contract(operation_,[port],outputs_,nullable=nullable_)})
                                    acquire="acquire/planar-phase-lift/"+label
                                    plans.append({**base,"operation":acquire,"kind":"native-planar-phase-lift-acquisition",
                                        "entries":{"phase_input":phase_input,"phase_decode":phase_decode,"phase_encode":phase_encode,
                                            "phase_moments":phase_moments,"phase_fit_kernel":phase_fit_kernel,
                                            "flow_source":native_entries["flow_source"]},
                                        "phase_fit":phase_fit,"codec_factor":factor,"phase_input_channels":spec.input_channels,
                                        "contract":contract(acquire,["histories"],PHASE_FIT_OUTPUTS,nullable=["candidateLift"])})
                                    if "animation_phase_production_adjudication" in assets:
                                        from .animation_phase_adjudication_native import OUTPUTS as ADJUDICATION_OUTPUTS, adjudication_enrollment
                                        adjudication=adjudication_enrollment(assets["animation_phase_production_adjudication"],phase_fit,actual)
                                        phase_observer=prefix+"observe-paired-phase-original-pixels"
                                        codecs.append({"operation":phase_observer,"program":{**adjudication["pixelPolicy"],
                                            "schema":"asterion.planar-phase-production-observer-kernel/1","layout":"animation-phase-production-ab",
                                            "sourceShape":[1,spec.input_channels,*extent]},
                                            "kernel":"media.encode","max_input_bytes":maximum_input,
                                            "contract":contract(phase_observer,["original","conditioned","control","clock"],
                                                ["state","passed","truePhaseError","shuffledPhaseError","trueTransitionError","shuffledTransitionError",
                                                    "reverseReferenceError","originalDirectionWitness","originalTransitionActivity","armPixelDifference",
                                                    "conditionedRasterDigest","controlRasterDigest","framesIndependentlyReopenedPerArm",
                                                    "sameExtentAndPixelClock","metricScope","continuousTrajectoryOrCreativeQualityQualified"])})
                                        adjudicate="observe/planar-phase-production-ab/"+label
                                        adjudication_plan={**base,"operation":adjudicate,"kind":"native-planar-phase-production-adjudication",
                                            "entries":{key:native_entries[key] for key in ("context","flow_source","codec","construction_labels","construction_fields")}
                                                |{"phase_input":phase_input,"phase_decode":phase_decode,"phase_encode":phase_encode,
                                                     "phase_moments":phase_moments,"phase_pixel_observer":phase_observer},
                                            "phase_fit":phase_fit,"phase_adjudication":adjudication,"codec_factor":factor,
                                            "phase_input_channels":spec.input_channels,"contract":contract(adjudicate,["lift","histories"],ADJUDICATION_OUTPUTS)}
                                        plans.append(adjudication_plan)
                                        from .animation_phase_adjudication_continuation_native import OUTPUTS as ADJUDICATION_TASK_OUTPUTS
                                        adjudicate_task="observe/planar-phase-production-ab-task/"+label
                                        plans.append({**adjudication_plan,"operation":adjudicate_task,"kind":"native-planar-phase-production-adjudication-task",
                                            "continuation_protocol":"asterion.continuation/1","request_defaults":{},
                                            "request_contract":contract(adjudicate_task+"/request",["lift","histories"],ADJUDICATION_OUTPUTS),
                                            "contract":contract(adjudicate_task,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                                                ADJUDICATION_TASK_OUTPUTS,nullable=["nativeState","continuation"])})
                                if "animation_phase_lift" in assets:
                                    lift=phase_lift_enrollment(assets["animation_phase_lift"],phase,actual)
                                    if profile["latent_shape"][2]>phase["policy"]["maximumWindowSamples"]:
                                        raise OwnedFault("invalid_planar_phase_lift","The actual latent window exceeds its signed phase input budget")
                                    phase_window="produce/planar-phase-conditioned-window/"+label
                                    plans.append({**base,"operation":phase_window,"kind":"native-planar-phase-conditioned-window",
                                        "entries":{key:native_entries[key] for key in ("context","flow_source","codec","construction_labels","construction_fields")}
                                            |{"phase_input":phase_input},"phase_lift":lift,"codec_factor":factor,
                                        "phase_input_channels":spec.input_channels,"mode":"creative",
                                        "input_defaults":{"nativeConstruction":None},
                                        "contract":contract(phase_window,["instruction","seed","periodFrames","originFrame","nativeConstruction"],
                                            WINDOW_OUTPUTS,nullable=["nativeConstruction"])})
                                    overlap=window_policy["overlapFrames"]
                                    terminal_lead=overlap-factor if overlap>=2*factor else overlap+factor
                                    minimum=max(extent[0],(2*lift["harmonics"]+1)*factor)
                                    maximum=phase["policy"]["maximumPeriodFrames"]//factor*factor
                                    # Degenerate window profiles may still produce an enrolled
                                    # single candidate, but cannot independently straddle both
                                    # sides of the actual cut from a different temporal context.
                                    if minimum<=maximum and terminal_lead+factor<=extent[0] and extent[0]-overlap>=factor:
                                        phase_retainer=prefix+"retain-phase-animation-window"
                                        calibrated_phase_features=None
                                        # Rendering-only source maps remain solely in the producer, and a
                                        # phase retainer owns a different learned overlap observation lane.
                                        phase_window_policy={k:v for k,v in retention_policy.items()
                                            if k not in ("committedFeatureTracking","learnedLayerCompletion","heldOutTemporalFlow")}
                                        if "animation_phase_feature_tracking" in assets:
                                            from .animation_feature_tracking_native import phase_feature_enrollment
                                            calibrated_phase_features=phase_feature_enrollment(assets["animation_phase_feature_tracking"],phase,lift,
                                                actual,extent,spec.input_channels,(minimum,maximum,factor,extent[0]-overlap))
                                            phase_window_policy["committedFeatureTracking"]=calibrated_phase_features["tracks"]
                                            phase_window_policy["featureTrackingPeriodFrames"]=calibrated_phase_features["periodFrames"]
                                        codecs.append({**window_codec,"operation":phase_retainer,
                                            "program":{**{k:v for k,v in window_codec["program"].items() if k not in
                                                ("committedFeatureTracking","learnedLayerCompletion")},
                                                **phase_window_policy,"cyclicFirstWindow":True},
                                            "contract":contract(phase_retainer,["media"],["nextIndex","nativeTail","anchor","retained",
                                                "overlapObservation","nativeWindow","correctionObservation"],
                                                nullable=["nativeTail","anchor","overlapObservation","correctionObservation"])})
                                        phase_bands=prefix+"observe-planar-phase-bands"
                                        codecs.append({"operation":phase_bands,"program":{"schema":"asterion.codec/1","format":"png","input":"request",
                                            "layout":"animation-phase-bands","channels":spec.input_channels,"windowFrames":extent[0],
                                            "height":extent[1],"width":extent[2],"probeFrames":factor,**phase_window_policy},
                                            "kernel":"media.encode","max_input_bytes":maximum_input,
                                            "contract":contract(phase_bands,["request"],["band","preTerminal","postTerminal"],
                                                nullable=["band","preTerminal","postTerminal"])})
                                        phase_long={"window":phase_window,"retainer":phase_retainer,"terminalLead":terminal_lead,
                                            "bands":phase_bands,"minimumFrames":minimum,"maximumFrames":maximum,
                                            "calibratedFeatures":calibrated_phase_features}
                            # Original seam acquisition has a separate signed
                            # policy/evidence contract. Temporal overlap's
                            # quality policy cannot silently authorize repeat.
                            if "animation_periodic_observation_acquisition" in assets:
                                from .animation_loop_observation_native import observation_policy
                                enrolled=assets["animation_periodic_observation_acquisition"]
                                if not isinstance(enrolled,dict) or not enrolled.get("revision") or not enrolled.get("evidence") or not set(enrolled["evidence"])<=actual.keys():
                                    raise OwnedFault("unacquired_planar_loop_observation","Original loop witnesses need their separately enrolled signed policy and source evidence")
                                loop_policy=observation_policy(enrolled.get("policy"))
                                if loop_policy["maximumSourceBytes"]>maximum_input:
                                    raise OwnedFault("invalid_loop_observation_policy","Declared original loop resource exceeds the executable source admission")
                                loop_decoder=prefix+"observe-original-planar-loop"
                                codecs.append({"operation":loop_decoder,"program":{"schema":"asterion.codec/1","format":"video","input":"bytes",
                                    **loop_policy["codec"],"loopObservation":{name:loop_policy[name] for name in
                                        ("minimumProbeSeconds","maximumProbeSeconds","maximumStencilCondition")}},
                                    "kernel":"media.decode","max_input_bytes":maximum_input,
                                    "contract":contract(loop_decoder,["bytes","track","schedule","loopWitness"],["observation"],nullable=["track","schedule"])})
                                loop_operation="acquire/planar-loop-observation/"+label
                                plans.append({**plan,"operation":loop_operation,"kind":"native-planar-loop-observation",
                                    "entries":{"observe_original_loop":loop_decoder},"loop_observation_policy":loop_policy,
                                    "loop_observation_evidence":{"revision":enrolled["revision"],"evidence":enrolled["evidence"]},
                                    "mode":"deterministic","input_defaults":{},
                                    "contract":contract(loop_operation,["histories"],["schema","state","candidateEnvelope","admittedEnvelope",
                                        "observations","heldoutChecks","fittedOnlyFromPositiveHistories","numericPolicy","acquisitionEvidence",
                                        "continuousDerivativeProved","learnedPeriodicConditioningAcquired","productionRepeatAuthorized"],
                                        nullable=["admittedEnvelope"])})
                            from ..knowledge_motion_samples import sample_contract
                            assembly.object("production/planar-long/"+label,"owned:production-interface",{
                                "title":"Recoverable 2D animation","description":"Resume at the next retained image-native window, optionally with selected Motion files.",
                                "actions":{"produce":{"operation":long_operation,"taskOperation":long_operation,"mode":"creative",
                                    "continuationProtocol":"asterion.continuation/1"}},"actionLabels":{"produce":"Construct long 2D animation"},
                                "inputSlots":[{"id":"source","label":"Original artwork","acceptedMimeTypes":["image/png","image/jpeg","image/webp"],
                                    "extensions":[],"required":False,"multiple":False,"maxBytes":profile["maximum_source_bytes"],"nativeRoles":["source"]}],
                                "contextualOperations":theme_controls,
                                "cooperationSlots":[{"id":"motionSources","label":"Motion files","semanticRole":"asterion:motion/sample-times",
                                    "requiredContract":sample_contract(),"requiredRelatedContracts":related_verifier(),"requiresQuery":True,
                                    "multiple":True,"required":False},theme_slot],
                                "parameterControls":[duration_control,{"id":"frameCount","label":"Frames","type":"integer","minimum":1,
                                    "maximum":window_policy["maximumFrames"],"default":extent[0]},stream_format_control(),playback_control(),
                                    axis_overlap_control,overlap_balance_control,*timed_controls,*temporal_flow_controls],
                                "typedPlanarActions":free_schema(artwork),"inputDefaults":long_defaults,"nativeStateRetained":True},role="executable.production")
                        from .artwork_motion_native import artwork_schema
                        artwork_context_count=math.prod(profile["latent_shape"][-2:])
                        native_entries["artwork_source"]=tensor(prefix+"artwork-source","animation.source.context",
                            {"media":[1,spec.input_channels,*extent[-2:]]},outputs=["context"])
                        native_entries["artwork_plan"]=decoder(prefix+"artwork-correspondence",artwork_schema(artwork["limits"]),"artwork_plan",
                            {**profile,"decode_policy":artwork["decode_policy"]},native_capacity+artwork_context_count)
                        from ..knowledge_motion import mechanics_program, MECHANICAL_CYCLE_OUTPUTS
                        if artwork["mechanics"].get("continuous") is None or artwork["mechanics"].get("collision") is not None:
                            raise OwnedFault("invalid_resource_profile", "Planar mechanics needs its own continuous 2D contact policy without a spatial collision surrogate")
                        native_entries["artwork_cycle"]=prefix+"artwork-periodic-cycle"
                        codecs.append({"operation":native_entries["artwork_cycle"],"program":mechanics_program(artwork["mechanics"]),
                            "kernel":"mechanics.program","max_input_bytes":maximum_input,
                            "contract":contract(native_entries["artwork_cycle"],["initial","stateScale","fixed","steps"],MECHANICAL_CYCLE_OUTPUTS)})
                        if "long_animation" in profile:
                            native_entries["artwork_cycle_stage"]=prefix+"journal-artwork-periodic-shooting"
                            codecs.append({"operation":native_entries["artwork_cycle_stage"],
                                "program":{**mechanics_program(artwork["mechanics"]),"operation":"periodic-cycle-stage"},
                                "kernel":"mechanics.program","max_input_bytes":maximum_input,
                                "contract":contract(native_entries["artwork_cycle_stage"],["initial","stateScale","fixed","steps","frontier"],
                                    ["state","frontier","solution"],nullable=["frontier","solution"])})
                        native_entries["artwork_static_contact"]=prefix+"verify-planar-static-contact"
                        codecs.append({"operation":native_entries["artwork_static_contact"],
                            "program":{**mechanics_program(artwork["mechanics"]),"operation":"observe-planar-static-contacts",
                                       "artworkContactTolerancePixels":artwork["numerics"]["contactTolerance"],
                                       "artworkMinimumOrientedAreaPixelsSquared":artwork["numerics"]["minimumArea"],
                                       **({"artworkPlanarPairSeparation":artwork["numerics"]["planarPairSeparation"]}
                                          if "planarPairSeparation" in artwork["numerics"] else {})},
                            "kernel":"mechanics.program","max_input_bytes":maximum_input,
                            "contract":contract(native_entries["artwork_static_contact"],
                                ["times","frames","regions","contacts"],["intervals","passed","tolerance","comparison","scope",
                                "sampledPredicateSubstitution","physicalModelValidity"])})
                        native_entries["artwork_force_window"]=prefix+"observe-planar-force-window"
                        codecs.append({"operation":native_entries["artwork_force_window"],
                            "program":{**mechanics_program(artwork["mechanics"]),"operation":"observe-planar-force-window"},
                            "kernel":"mechanics.program","max_input_bytes":maximum_input,
                            "contract":contract(native_entries["artwork_force_window"],
                                ["times","laws","coupledForces"],["observation"])})
                        native_entries["artwork_feedback_curve"]=prefix+"observe-planar-feedback-curve"
                        codecs.append({"operation":native_entries["artwork_feedback_curve"],
                            "program":{**mechanics_program(artwork["mechanics"]),"operation":"observe-planar-feedback-curve"},
                            "kernel":"mechanics.program","max_input_bytes":maximum_input,
                            "contract":contract(native_entries["artwork_feedback_curve"],
                                ["times","stepClocks","states","laws","coupledForces"],["observation"])})
                        native_entries["artwork_observe"]=prefix+"artwork-retained-path-observations"
                        codecs.append({"operation":native_entries["artwork_observe"],
                            "program":{**mechanics_program(artwork["mechanics"]),"operation":"observe-path"},
                            "kernel":"mechanics.program","max_input_bytes":maximum_input,
                            "contract":contract(native_entries["artwork_observe"],["previous","current","time","dt","clock","trajectory","controlReceipts"],["observations"])})
                        plane_sources=[{"artworkSha256":row["artworkSha256"],"authoritySha256":row["sourceAuthority"]["mediaSha256"],
                                        "planes":row["observedRenderPlanes"]}
                                       for row in observed_layers if row["observedRenderPlanes"]]
                        native_entries["artwork_raster"]=prefix+"owned-tiled-planar-artwork-raster"
                        codecs.append({"operation":native_entries["artwork_raster"],"program":{
                            "schema":"asterion.native-artwork-raster-window/1","channels":spec.input_channels,
                            "height":extent[1],"width":extent[2],"maximumFrames":extent[0],
                            "maximumCells":artwork["limits"]["regions"]*artwork["limits"]["triangles"],
                            "minimumArea":artwork["numerics"]["minimumArea"],
                            "preservePartiallyObservedFilterSupport":True,
                            "sourceChartMaterialContinuation":{"schema":"asterion.native-planar-source-chart-continuation/1",
                                "radiusPx":8,"maximumPremultipliedDisagreement":0.035},
                            **({"originalRenderPlanes":plane_sources} if plane_sources else {}),
                            **({"maximumLearnedMaterialRegions":window_policy["learnedLayerCompletion"]["maximumRegions"],
                                **({"learnedLayerCoordinateDomain":"original-rest-canvas"} if
                                    window_policy["learnedLayerCompletion"]["schema"].endswith(("/2","/3")) else {}),
                                **({"learnedLayerTemporalMaterial":True} if
                                    window_policy["learnedLayerCompletion"]["schema"].endswith("/3") else {})}
                               if "long_animation" in profile and "learnedLayerCompletion" in window_policy else {})},
                            "kernel":"media.render","max_input_bytes":maximum_input,
                            "contract":contract(native_entries["artwork_raster"],["source","completion","originalCells","frames","origin","emitMedia"],
                                ["media","inspection","frameProvenance"],nullable=["media"])})
                        if "short_planar_layer_completion" in plan:
                            source_raster=codecs[-1]
                            demand=prefix+"observe-ordinary-original-material-demand"
                            native_entries["artwork_material_demand"]=demand
                            codecs.append({**source_raster,"operation":demand,
                                "program":{**source_raster["program"],"measureLayerDemand":True},
                                "contract":contract(demand,["source","completion","originalCells","frames","origin","emitMedia"],
                                    ["schema","layers","unknownCanvas","checkedFrames","origin","sourceSha256","constructedMedia"],
                                    nullable=["completion"])})
                            if dynamic_rest_demand:
                                scoped=demand+"-window"
                                native_entries["artwork_material_demand_window"]=scoped
                                codecs.append({**codecs[-1],"operation":scoped,
                                    "program":{**codecs[-1]["program"],"measureLayerDemandWindow":True},
                                    "contract":contract(scoped,["source","completion","originalCells","frames","origin","emitMedia"],
                                        ["schema","layers","unknownCanvas","checkedFrames","origin","sourceSha256","constructedMedia"],
                                        nullable=["completion"])})
                        if "long_animation" in profile and "sourceChartFallback" in window_policy:
                            native_entries["artwork_chart_fallback"]=prefix+"prepare-native-local-chart-paint"
                            codecs.append({"operation":native_entries["artwork_chart_fallback"],"kernel":"media.render",
                                "max_input_bytes":maximum_input,"program":{
                                    "schema":"asterion.native-artwork-chart-candidate-window/1","channels":spec.input_channels,
                                    "height":extent[1],"width":extent[2],"maximumFrames":extent[0],
                                    "maximumCells":artwork["limits"]["regions"]*artwork["limits"]["triangles"],
                                    "minimumArea":artwork["numerics"]["minimumArea"],
                                    "maximumLayersPerRay":window_policy["revealedMaterialContinuity"]["maximumBackedLayersPerRay"]+1,
                                    "policy":window_policy["sourceChartFallback"]},
                                "contract":contract(native_entries["artwork_chart_fallback"],["source","originalCells","frames"],
                                    ["frames"])})
                        plan.update(artwork_profile={**artwork,"frames":extent[0],"channels":spec.input_channels},
                            artwork_context_count=artwork_context_count,observedArtworkLayers=observed_layers)
                        if "long_animation" in profile:
                            if plane_sources and "revealedMaterialContinuity" in window_policy:
                                from .animation_original_layers import heldout_original_plane_crops
                                raw_crops=heldout_original_plane_crops(observed_layers,window_policy["revealedMaterialContinuity"],budget)
                                if raw_crops:
                                    window_codec["program"]["heldOutOriginalLayerCrops"]=raw_crops
                            if plane_sources and "learnedLayerCompletion" not in window_policy:
                                from .animation_original_layers import recomposition_inventory
                                window_codec["program"]["authorizedOriginalRecompositions"]=recomposition_inventory(observed_layers)
                            long_plan.update(artwork_profile={**plan["artwork_profile"],"maximumFrames":window_policy["maximumFrames"]},
                                artwork_context_count=artwork_context_count,observedArtworkLayers=observed_layers)
                            if phase_long is not None:
                                from .animation_phase_replay_native import OUTPUTS as PHASE_REPLAY_OUTPUTS
                                phase_replay="seek/planar-phase-raster/"+label
                                replay_kernel=prefix+"planar-phase-raster-replay"
                                replay_limits={"maximumFrames":phase_long["maximumFrames"],"maximumFramePixels":extent[1]*extent[2],
                                    "maximumEncodedFrameBytes":window_policy["maximumEncodedFrameBytes"]}
                                codecs.append({"operation":replay_kernel,
                                    "program":{"schema":"asterion.planar-phase-replay-kernel/1","layout":"animation-phase-replay",**replay_limits},
                                    "kernel":"media.encode","max_input_bytes":maximum_input,
                                    "contract":contract(replay_kernel,["action","request","frames"],["raster","observation","selection"],
                                        nullable=["raster","observation","selection"])})
                                plans.append({**plan,"operation":phase_replay,"kind":"native-planar-authored-raster-replay",
                                    "entries":{"replay_kernel":replay_kernel},"phase_replay":replay_limits,
                                    "mode":"deterministic","input_defaults":{"time":None},
                                    "contract":contract(phase_replay,["source","mode","time"],PHASE_REPLAY_OUTPUTS,nullable=["time","raster"])})
                                phase_task="produce/planar-phase-conditioned-animation-task/"+label
                                calibrated_features=phase_long["calibratedFeatures"]
                                phase_defaults={**long_defaults,"playback":"once","frameCount":phase_long["minimumFrames"] if calibrated_features is None
                                    else calibrated_features["periodFrames"]}
                                if "animation_phase_learned_subframes" in assets:
                                    from .animation_phase_subframe_native import OUTPUTS as LEARNED_SUBFRAME_OUTPUTS, subframe_enrollment
                                    subframe=subframe_enrollment(assets["animation_phase_learned_subframes"],actual,phase,window_policy)
                                    subframe_operation="seek/planar-phase-learned-subframe/"+label
                                    high_rate_operation="produce/planar-phase-learned-high-rate-task/"+label
                                    subframe={**subframe,"operation":subframe_operation,"taskOperation":phase_task,
                                        "rasterReplayOperation":phase_replay,"maximumFrames":phase_long["maximumFrames"],
                                        "highRateOperation":high_rate_operation}
                                    learned_repeat=None
                                    if "animation_phase_learned_repeat" in assets:
                                        from .animation_phase_repeat_native import RATE_OUTPUTS, repeat_enrollment
                                        learned_repeat=repeat_enrollment(assets["animation_phase_learned_repeat"],actual,phase,lift,subframe)
                                    fractional="prepare/planar-fractional-phase-input/"+label
                                    plans.append({**base,"operation":fractional,"kind":"native-planar-fractional-phase-input",
                                        "subframe_denominator":subframe["policy"]["maximumSubframeDenominator"],
                                        "contract":contract(fractional,["periodFrames","originFrame","strideFrames","sampleCount","harmonics","offset"],
                                            [*FEATURE_OUTPUTS,"offset"])})
                                    subframe_entries={}
                                    for key,layout,inputs_,outputs_ in (
                                        ("phase_noise","animation-phase-subframe-noise",["left","right","offset"],["noise"]),
                                        ("phase_frame","animation-phase-subframe-frame",["media","localFrame"],["raster","localFrame"]),
                                        ("phase_subframe_observer","animation-phase-subframe-observe",["left","right","replayLeft","replayRight","sample","fraction"],
                                            ["state","passed","leftDecodedPixelsExact","rightDecodedEndpoint","rightDecodedEndpointWithinPolicy",
                                             "interiorDifferenceFromLinearReference","interiorWithinPolicy","interiorDifferenceFromLeft",
                                             "interiorDifferenceFromRight","scope","sampleSha256","fraction","learnedContinuousTrajectoryProved","conventionalRepeatAuthorized"]),
                                        ("phase_subframe_boundaries","animation-phase-subframe-anchors",["left","right","replayLeft","replayRight"],
                                            ["schema","passed","state","leftDecodedPixelsExact","rightDecodedEndpointWithinPolicy","rightDecodedEndpoint",
                                             "originalLeftSha256","originalRightSha256","learnedLeftSha256","learnedRightSha256","continuousTrajectoryProved"]),
                                        ("phase_subframe_interior","animation-phase-subframe-interior",["left","right","sample","fraction"],
                                            ["schema","passed","state","sampleSha256","originalLeftSha256","originalRightSha256",
                                              "interiorDifferenceFromLinearReference","fraction","scope","learnedEndpointCorrespondenceTestedHere","continuousTrajectoryProved"]),
                                        ("phase_subframe_spool","animation-phase-high-rate-spool",["raster"],["bytes","sha256","mime"])):
                                        op=prefix+layout
                                        subframe_entries[key]=op
                                        codecs.append({"operation":op,"program":{"schema":"asterion.planar-learned-subframe-kernel/1",
                                            "layout":layout,"latentShape":profile["latent_shape"],"mediaShape":[1,spec.input_channels,*extent],
                                            "codecFactor":factor,"maximumEncodedFrameBytes":subframe["maximumEncodedFrameBytes"],**subframe["policy"]},
                                            "kernel":"media.encode","max_input_bytes":maximum_input,"contract":contract(op,inputs_,outputs_)})
                                    if learned_repeat is not None:
                                        op=prefix+"animation-phase-high-rate-repeat-observer"
                                        subframe_entries["phase_repeat_observer"]=op
                                        codecs.append({"operation":op,"program":{"schema":"asterion.planar-learned-subframe-kernel/1",
                                            "layout":"animation-phase-high-rate-repeat-observer","mediaShape":[1,spec.input_channels,*extent],
                                            "maximumEncodedFrameBytes":subframe["maximumEncodedFrameBytes"],
                                            "maximumSubframeDenominator":subframe["policy"]["maximumSubframeDenominator"],
                                            "maximumFrames":window_policy["maximumFrames"],"repeatPolicy":learned_repeat["policy"]},
                                            "kernel":"media.encode","max_input_bytes":maximum_input,
                                            "contract":contract(op,["delay","frameCount","subdivisions","frames","anchorSha256",
                                                "incomingEndpointSha256","outgoingEndpointSha256"],RATE_OUTPUTS)})
                                    subframe_plan={**base,"operation":subframe_operation,"kind":"native-planar-learned-subframe",
                                        "entries":{key:native_entries[key] for key in ("context","flow_source","codec","construction_labels","construction_fields")}
                                            |{"phase_input":phase_input,"phase_fractional_input":fractional}|subframe_entries,
                                        "phase_lift":lift,"codec_factor":factor,"phase_input_channels":spec.input_channels,"subframe_capability":subframe,
                                        "contract":contract(subframe_operation,["source","leftFrame","fraction"],LEARNED_SUBFRAME_OUTPUTS,nullable=["raster"])}
                                    plans.append(subframe_plan)
                                    from .animation_phase_high_rate_native import OUTPUTS as HIGH_RATE_OUTPUTS
                                    plans.append({**subframe_plan,"operation":high_rate_operation,"kind":"native-planar-learned-high-rate-task",
                                        "entries":{**subframe_plan["entries"],**{key:native_entries[key] for key in
                                            ("export_animation_windows","export_animation_windows_mov","export_animation_windows_ugoira")}},
                                        "continuation_protocol":"asterion.continuation/1","request_defaults":{"playback":"once"},
                                        "learned_repeat_qualification":learned_repeat,
                                        "high_rate_maximum_frames":window_policy["maximumFrames"],
                                        "request_contract":contract(high_rate_operation+"/request",["revision","source","subdivisions","outputFormat","playback"],
                                            ["artifacts","objects","outputs","construction","state"],nullable=["playback"]),
                                        "contract":contract(high_rate_operation,
                                            ["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                                            HIGH_RATE_OUTPUTS,nullable=["nativeState","continuation"])})
                                    phase_long={**phase_long,"subframe":subframe}
                                plans.append({**long_plan,"operation":phase_task,"request_defaults":phase_defaults,
                                    "entries":{**native_entries,"phase_window":phase_long["window"],
                                        "retain_animation_window":phase_long["retainer"],"phase_bands":phase_long["bands"]},
                                    "phase_candidate":{**phase_long,"replayOperation":phase_replay},
                                    "request_contract":contract(phase_task+"/request",["instruction","seed","revision",*phase_defaults],
                                        ["artifacts","objects","outputs","construction","state"],nullable=phase_defaults),
                                    "contract":contract(phase_task,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                                        ["protocol","status","phase","nativeState","continuation","retainedArtifacts"],
                                        nullable=["nativeState","continuation"])})
                        from .motion_native import mechanical_schema
                        spatial=profile["spatial"]
                        from .spatial_hinge_transform_native import hinge_contract,hinge_policy
                        hinge_profile=hinge_policy(spatial,extent)
                        for hinge_batch in (False,True):
                            hinge_kind="native-hinge-point-batch" if hinge_batch else "native-hinge-point-transform"
                            hinge_operation=("animation.hinge-point-batch/" if hinge_batch else "animation.d19-hinge-transform/")+label
                            plans.append({**base,"operation":hinge_operation,"kind":hinge_kind,"hinge_policy":hinge_profile,
                                "entries":{},"mode":"deterministic","input_defaults":{},"contract":hinge_contract(hinge_profile,batch=hinge_batch)})
                        native_entries["spatial_scene"]=decoder(prefix+"spatial-scene",spatial_schema(spatial["surface_limits"]),"spatial_scene",
                            {**profile,"decode_policy":spatial["decode_policy"]},native_capacity)
                        native_entries["spatial_plan"]=decoder(prefix+"spatial-motion",mechanical_schema(spatial["mechanical_limits"]),"spatial_plan",
                            {**profile,"decode_policy":spatial["decode_policy"]},native_capacity)
                        viscous_fields=["viscousMetric"] if spatial["mechanics"].get("forceSolve",{}).get("allowMixedInertialViscousMetric") is True else []
                        for operation_kind,key,inputs_,outputs_ in (
                            ("constrained-step","mechanical_step",["state","time","dt","damping","forces","forceExpressions","potentialExpression","coordinateUnits",
                                "inverseMass","massMatrix","stateScale","forceScale","forceUnits","constraints","controlReceipts","trajectory","collisionGeometry","clock",
                                "initialContactImpact","contactImpactBoundary","discoverContactImpact",*viscous_fields],
                                ["state","coordinateUnits","converged","residuals","trace","constraintVelocityChange","constraintGeneralizedImpulse",
                                "forceVerification","continuousVerification","integration","segmentFrames"]),
                            ("periodic-cycle","mechanical_cycle",["initial","stateScale","fixed","steps"],
                                ["initial","final","converged","maximumScaledClosureResidual","scaledClosureResidual","maximumScaledShootingResidual","scaledShootingResidual","trace","frames","forceVerification","continuousVerification","method","endpointBlending","empiricalAcceptance"])):
                            native_entries[key]=prefix+key
                            codecs.append({"operation":native_entries[key],"program":{**spatial["mechanics"],"schema":"asterion.mechanics/1",
                                "numericPolicy":"strict-reference-v1","operation":operation_kind,"warmStart":False},"kernel":"mechanics.program","max_input_bytes":maximum_input,
                                "contract":contract(native_entries[key],inputs_,outputs_,
                                    nullable=["forceExpressions","potentialExpression","inverseMass","massMatrix","forceUnits","initialContactImpact",
                                        "contactImpactBoundary","discoverContactImpact","segmentFrames",*viscous_fields] if operation_kind=="constrained-step" else [])})
                        native_entries["mechanical_fluid"]=prefix+"conserved-liquid-channel"
                        fluid_policy=spatial["mechanics"].get("fluid",{"maximumCells":spatial["mechanical_limits"]["coordinates"],
                            "maximumSubsteps":spatial["mechanics"]["continuous"]["maximumIntervals"]})
                        codecs.append({"operation":native_entries["mechanical_fluid"],"program":{**spatial["mechanics"],"fluid":fluid_policy,
                            "schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"conserved-liquid-channel"},
                            "kernel":"mechanics.program","max_input_bytes":maximum_input,
                            "contract":contract(native_entries["mechanical_fluid"],
                                ["channel","times","trajectory","periodic","coordinates","bindings","initial","collisionGeometry","collidingNativeSurface","clippedForceWindows"],
                                ["state","initial","frames","converged","conservation"])})
                        if isinstance(fluid_policy.get("conventionalRotorApproximation"), dict):
                            for key, operation_kind, inputs_, outputs_ in (
                                ("rotor_conventional_keys","build-immersed-rotor-conventional-keys",["timeline"],
                                    ["candidate","continuousObservation"]),
                                ("rotor_conventional_observe","observe-immersed-rotor-conventional-keys",["timeline","candidate"],
                                    ["schema","accepted","glbBytesVerified","exactAnalyticEquivalence","component","qualifiedCurves",
                                     "clockPolicy","units","maximumErrors","signedThresholds","verifiedOriginalHolds","verifiedKeyIntervals"]),
                            ):
                                native_entries[key]=prefix+operation_kind
                                codecs.append({"operation":native_entries[key],"program":{**spatial["mechanics"],"fluid":fluid_policy,
                                    "schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":operation_kind},
                                    "kernel":"mechanics.program","max_input_bytes":maximum_input,
                                    "contract":contract(native_entries[key],inputs_,outputs_)})
                        native_entries["spatial_action_schedule"]=prefix+"schedule-spatial-actions"
                        codecs.append({"operation":native_entries["spatial_action_schedule"],"program":{**spatial["mechanics"],
                            "schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"schedule-spatial-actions"},
                            "kernel":"mechanics.program","max_input_bytes":maximum_input,
                            "contract":contract(native_entries["spatial_action_schedule"],["requirements","times"],["requirements"])})
                        native_entries["spatial_events"]=prefix+"observe-spatial-anchor-events"
                        codecs.append({"operation":native_entries["spatial_events"],"program":{
                            **spatial["mechanics"],"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1",
                            "operation":"observe-spatial-events"},
                            "kernel":"mechanics.program","max_input_bytes":maximum_input,
                            "contract":contract(native_entries["spatial_events"],["requirements","timeline","geometry","certified","view","viewport","appearance"],
                                ["complete","sequences","scope","contactLoadOrGraspProved","rasterVisibilityProved","empiricalAcceptance"],nullable=["view","appearance"])})
                        if spatial["mechanics"]["continuous"].get("allowVariableContactNormalization") is True:
                            native_entries["finite_contact_bracket"]=prefix+"observe-original-finite-contact-bracket"
                            axes=["state","time","dt","damping","forces","forceExpressions","coordinateUnits","forceUnits",
                                  "inverseMass","constraints","controlReceipts","collisionGeometry","clock","discoverContactImpact"]
                            report=["schema","state","sourceWindow","constraint","first","second","physicalRootLowerAbsolute",
                                    "physicalRootUpperAbsolute","physicalRootPolynomialDegree","completeIsolatingDepth","visitedIsolationCells",
                                    "earlierInwardRootsExcludedInSignedRelation","originalFaceAreaStrictlyPositive",
                                    "originalMaterialAnchorsAndFiniteSupportingPlaneProvedAtIsolatedRoot",
                                    "sameSignedFacePairPreBracketPenetrationExcluded","wholeSceneClearanceClaimed","eventKey",
                                    "pointClockEqualityClaimed","impulseProved","trajectoryModified"]
                            codecs.append({"operation":native_entries["finite_contact_bracket"],"program":{
                                **spatial["mechanics"],"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1",
                                "operation":"observe-original-finite-contact-bracket"},
                                "kernel":"mechanics.program","max_input_bytes":maximum_input,
                                "contract":contract(native_entries["finite_contact_bracket"],axes,report,
                                    nullable=["forceExpressions","controlReceipts","eventKey"])})
                        native_entries["spatial_render"]=prefix+"spatial-render"
                        codecs.append({"operation":native_entries["spatial_render"],"program":{"schema":"asterion.render/1","layout":"native-scene","input":"scene",
                            "collisionGeometryInput":"collisionGeometry","collisionPositionPolicy":{
                                "maximumExpressionNodes":spatial["mechanics"]["maximumExpressionNodes"],
                                "maximumExpressionDepth":spatial["mechanics"]["maximumExpressionDepth"],
                                # Explicit raster-observation tolerances for f32 world projection,
                                # not a physical clearance or swept-motion guarantee.
                                "absoluteMetres":1e-5,"relative":4e-6},
                            "viewInput":"view","extentInput":"extent","maximumExtent":[extent[2],extent[1]],"outputs":["rgba"]},
                            "kernel":"media.render","max_input_bytes":maximum_input,"contract":contract(native_entries["spatial_render"],["scene","view","extent","collisionGeometry"],["width","height","rgba","metadata","work","alpha","colorSpace"],
                                nullable=["collisionGeometry"])})
                        # Keep full opacity/depth evidence a separately enrolled
                        # read-only probe; ordinary frame generation does not
                        # retain or serialize these additional raster lanes.
                        inspect_opacity=spatial.get("inspect_front_opacity",False)
                        if type(inspect_opacity) is not bool:
                            raise OwnedFault("invalid_spatial_opacity_inspection","Use an explicit boolean for independent front-fragment inspection")
                        if inspect_opacity:
                            original=codecs[-1]
                            operation=prefix+"inspect-spatial-fragment-opacity"
                            native_entries["spatial_opacity_inspect"]=operation
                            codecs.append({**original,"operation":operation,"program":{**original["program"],
                                "outputs":["frontFragmentOpacity","faceIds","depth"]},
                                "contract":contract(operation,["scene","view","extent","collisionGeometry"],
                                    ["width","height","metadata","work","alpha","colorSpace","frontFragmentOpacity","faceIds","depth"])})
                        harmony=spatial.get("conventional_harmonic_material")
                        if harmony is not None:
                            from math import isfinite
                            if (not isinstance(harmony,dict) or set(harmony)!={"schema","maximumAbsoluteNativeFactorError"}
                                or harmony["schema"]!="asterion.native-harmonic-material-glb-policy/1"
                                or type(harmony["maximumAbsoluteNativeFactorError"]) not in (int,float)
                                or not 0<harmony["maximumAbsoluteNativeFactorError"]<=3.402823466e38
                                or not isfinite(harmony["maximumAbsoluteNativeFactorError"])):
                                raise OwnedFault("invalid_resource_profile", "Harmonic GLB needs an explicit finite native-factor error grant.")
                        native_entries["spatial_glb"]=codec(prefix+"spatial-glb","glb",optionalMechanicalExport=True,
                            **({"conventionalSampleParity":spatial["conventional_sample_parity"]}
                                if "conventional_sample_parity" in spatial else {}),
                            **({"harmonicMaterialApproximation":harmony} if harmony is not None else {}),
                            **({"conventionalRotorApproximation":fluid_policy["conventionalRotorApproximation"]}
                                if isinstance(fluid_policy.get("conventionalRotorApproximation"), dict) else {}),
                            **({"conventionalSpatialRigidApproximation":fluid_policy["conventionalSpatialRigidApproximation"]}
                                if isinstance(fluid_policy.get("conventionalSpatialRigidApproximation"), dict) else {}))
                        for name in ("apng","gif","ugoira","mov"):
                            native_entries["spatial_"+name]=codec(prefix+"spatial-"+name,name,layout="RGBA8",plays=0,
                                **({"playCountInput":"plays"} if name in ("apng","gif") else {}),
                                **({"gifPolicy":gif} if name=="gif" else {"ugoiraClock":plan.get("ugoira_clock","exact")} if name=="ugoira" else {}))
                        from .spatial_action_library_native import admit_action_library,event_library_controls
                        action_presets=admit_action_library(spatial.get("action_presets"),spatial["mechanics"]["maximumExpressionNodes"])
                        action_defaults,action_controls=event_library_controls(action_presets)
                        if action_presets:
                            spatial={**spatial,"action_presets":action_presets}
                        spatial_defaults={**defaults,**action_defaults,"instruction":"","nativeScene":None,"nativeCharacterScene":None,"nativeEditableCharacterScene":None,"nativeDynamics":None,"nativeSpatialCorrection":None,"nativeSpatialEvents":None,"nativeSpatialMaterials":None,
                            "view":None,"motionSources":[],"sourcePose":spatial["source_pose"],"duration":None,"loopPolicy":"native",
                            "nativeSpatialStyle":None,"nativeCharacterElements":None,"affineProjectorSource":None}
                        from .spatial_retained_scene_native import INPUT as RETAINED_3D,OBJECT as RETAINED_OBJECT,slot as retained_3d_slot
                        spatial_defaults.update({RETAINED_3D:None,RETAINED_OBJECT:""})
                        from ..knowledge_motion import mechanical_fields_contract
                        spatial_operation="produce/spatial/"+label
                        spatial_direct_defaults={**spatial_defaults,"additionalOutputFormats":[]}
                        plans.append({**plan,"operation":spatial_operation,"kind":"native-spatial-motion","input_defaults":spatial_direct_defaults,"spatial_profile":spatial,
                            "contract":contract(spatial_operation,["seed","revision",*spatial_direct_defaults],["artifacts","objects","outputs","construction","state"],nullable=spatial_direct_defaults)})
                        spatial_slots=[{"id":"geometry","label":"Source geometry and authored rig","acceptedMimeTypes":["model/gltf-binary"],
                            "extensions":[],"required":False,"multiple":False,"maxBytes":profile["maximum_source_bytes"],"nativeRoles":["geometry"]}]
                        spatial_slots.append({"id":"meteredLighting","label":"Calibrated changing light originals",
                            "acceptedMimeTypes":["application/json"],"extensions":[".json"],"required":False,
                            "multiple":True,"maxBytes":profile["maximum_source_bytes"],"nativeRoles":["meteredLighting"]})
                        from .geometry_character_native import character_geometry_slots
                        from .spatial_contact_projector_native import projector_slot
                        spatial_cooperation=[retained_3d_slot(allow_native_optical=True),*character_geometry_slots(),projector_slot(),
                            {"id":"motionSources","label":"Motion files","semanticRole":"asterion:motion/start","requiresQuery":True,
                            "multiple":True,"required":False,"requiredContract":mechanical_fields_contract(),
                            "requiredRelatedContracts":related_verifier()},theme_slot]
                        if extent[0]>=2:
                            from .spatial_finite_motion_native import KIND as FINITE_SPATIAL,clip_slot,defaults as finite_defaults
                            from .animation_exports import format_control
                            from .character_scene_cooperation import character_slot
                            finite_formats=format_control()
                            finite_formats["options"]=[choice for choice in finite_formats["options"] if choice["value"]!="ugoira"]
                            finite_operation="produce/finite-spatial-motion/"+label
                            finite_inputs=finite_defaults()
                            finite_bounds=spatial.get("maximum_finite_spatial_knots",max(256,extent[0]+1))
                            if type(finite_bounds) is not int or finite_bounds<2:
                                raise OwnedFault("invalid_resource_profile","Finite spatial playback needs a positive owned observation-knot allowance")
                            finite_glb=codec(prefix+"finite-spatial-glb","glb",optionalObservedFiniteExport=True,
                                **({"conventionalSampleParity":spatial["conventional_sample_parity"]}
                                    if "conventional_sample_parity" in spatial else {}))
                            finite_glb_control={"id":"includeAnimatedGlb","label":"Include editable animated GLB","type":"boolean","default":False}
                            finite_entries={key:native_entries[key] for key in ("spatial_render","spatial_apng","spatial_gif","spatial_ugoira","spatial_mov")}
                            finite_entries["spatial_finite_glb"]=finite_glb
                            plans.append({**plan,"entries":finite_entries,"operation":finite_operation,
                                "kind":FINITE_SPATIAL,"input_defaults":finite_inputs,"maximum_finite_spatial_knots":finite_bounds,
                                "character_scene_limits":spatial["surface_limits"],"contract":contract(finite_operation,["seed","revision",*finite_inputs],
                                    ["artifacts","objects","outputs","construction","state"],nullable=finite_inputs)})
                            assembly.object("production/spatial-finite/"+label,"owned:production-interface",{
                                "title":"Observed spatial motion","description":"Use an observed Motion range once without wrapping or filling gaps.",
                                "actions":{"produce":{"operation":finite_operation,"mode":"creative"}},
                                "actionLabels":{"produce":"Render observed Motion"},
                                "inputSlots":[],"cooperationSlots":[retained_3d_slot(allow_native_optical=True),character_slot(),clip_slot(),clip_slot(additional=True)],
                                "parameterControls":[
                                    {"id":"motionStartMillis","label":"Original start (ms)","type":"integer","minimum":0,
                                        "maximum":86400000,"default":0},
                                    {"id":"motionDurationMillis","label":"Duration (ms)","type":"integer","minimum":1,
                                        "maximum":86400000,"default":1000},finite_formats,finite_glb_control],
                                "inputDefaults":finite_inputs,"nativeStateRetained":True},role="executable.production")
                        if "long_render" in spatial:
                            from .spatial_animation_continuation_native import spatial_render_policy
                            long_render=spatial_render_policy(spatial["long_render"],extent)
                            native_entries["mechanical_fluid_stage"]=prefix+"journal-conserved-liquid-window"
                            codecs.append({"operation":native_entries["mechanical_fluid_stage"],"program":{
                                **spatial["mechanics"],"fluid":fluid_policy,"schema":"asterion.mechanics/1",
                                "numericPolicy":"strict-reference-v1","operation":"conserved-liquid-channel-stage"},
                                "kernel":"mechanics.program","max_input_bytes":maximum_input,
                                "contract":contract(native_entries["mechanical_fluid_stage"],["source","frontier"],
                                    ["complete","frame","frontier","conservation","solution"],nullable=["frame","frontier","conservation","solution"])})
                            native_entries["mechanical_cycle_stage"]=prefix+"journal-periodic-shooting"
                            codecs.append({"operation":native_entries["mechanical_cycle_stage"],"program":{
                                **spatial["mechanics"],"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1",
                                "operation":"periodic-cycle-stage","warmStart":False},"kernel":"mechanics.program","max_input_bytes":maximum_input,
                                "contract":contract(native_entries["mechanical_cycle_stage"],["initial","stateScale","fixed","steps","frontier"],
                                    ["state","frontier","solution"],nullable=["frontier","solution"])})
                            force_policy=spatial["mechanics"].get("forceSolve",{})
                            force_grants=tuple(force_policy.get(key) for key in ("maximumForceIterationsPerStage","maximumProjectionSweepsPerStage"))
                            if any(value is not None for value in force_grants):
                                if any(type(value) is not int or value<=0 for value in force_grants if value is not None):
                                    raise OwnedFault("invalid_resource_profile", "Long spatial force and XPBD stages need positive owned iteration/sweep grants")
                                native_entries["mechanical_step_stage"]=prefix+"journal-coupled-force-iteration"
                                step_inputs=["state","time","dt","damping","forces","forceExpressions","potentialExpression","coordinateUnits",
                                    "inverseMass","massMatrix","stateScale","forceScale","forceUnits","constraints","controlReceipts",
                                    "trajectory","collisionGeometry","clock","initialContactImpact","contactImpactBoundary","discoverContactImpact","frontier",*viscous_fields]
                                codecs.append({"operation":native_entries["mechanical_step_stage"],"program":{
                                    **spatial["mechanics"],"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1",
                                    "operation":"constrained-step-stage","warmStart":False},"kernel":"mechanics.program","max_input_bytes":maximum_input,
                                    "contract":contract(native_entries["mechanical_step_stage"],step_inputs,
                                        ["state","frontier","solution"],nullable=["forceExpressions","potentialExpression","inverseMass",
                                            "massMatrix","forceUnits","initialContactImpact","contactImpactBoundary","discoverContactImpact","frontier","solution",*viscous_fields])})
                                branch_observer=prefix+"observe-original-algebraic-coulomb-branches"
                                # Same owned staged policy, inputs and warm-start
                                # rule. The observer never returns a replacement
                                # frontier or an authorized impulse.
                                native_entries["algebraic_coulomb_branches"]=branch_observer
                                codecs.append({"operation":branch_observer,"program":{
                                    **spatial["mechanics"],"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1",
                                    "operation":"observe-original-algebraic-coulomb-branches","warmStart":False},
                                    "kernel":"mechanics.program","max_input_bytes":maximum_input,
                                    "contract":contract(branch_observer,step_inputs,
                                        ["schema","state","sourceEquationDigest","originalInputFrontierCursor","operationAdvanced","authorizedImpulse"],
                                        nullable=["forceExpressions","potentialExpression","inverseMass","massMatrix","forceUnits",
                                            "initialContactImpact","contactImpactBoundary","discoverContactImpact","frontier",
                                            "originalInputFrontierCursor",*viscous_fields])})
                            native_entries["spatial_frame_png"]=codec(prefix+"journal-spatial-frame","png",layout="RGBA8")
                            native_entries["spatial_frames_apng"]=codec(prefix+"complete-stream-spatial","apng",layout="animation-frames",
                                maximumFrames=long_render["maximumFrames"],maximumEncodedFrameBytes=long_render["maximumEncodedFrameBytes"],
                                maximumFramePixels=extent[1]*extent[2])
                            native_entries["spatial_frames_mov"]=codec(prefix+"complete-stream-spatial-mov","mov",layout="animation-frames",
                                maximumFrames=long_render["maximumFrames"],maximumEncodedFrameBytes=long_render["maximumEncodedFrameBytes"],
                                maximumFramePixels=extent[1]*extent[2])
                            native_entries["spatial_frames_ugoira"]=codec(prefix+"complete-stream-spatial-ugoira","ugoira",layout="animation-frames",
                                maximumFrames=min(long_render["maximumFrames"],65533),maximumEncodedFrameBytes=long_render["maximumEncodedFrameBytes"],
                                maximumFramePixels=extent[1]*extent[2],ugoiraClock=plan.get("ugoira_clock","exact"))
                            staged="produce/spatial-render-task/"+label
                            long_defaults={**spatial_defaults,"frameCount":extent[0],"outputFormat":"apng"}
                            request_contract=contract(staged+"/request",["seed","revision",*long_defaults],
                                ["artifacts","objects","outputs","construction","state"],nullable=long_defaults)
                            plans.append({**plan,"operation":staged,"kind":"native-spatial-render-task","spatial_profile":spatial,
                                "spatial_long_render":long_render,"mode":"creative","continuation_protocol":"asterion.continuation/1",
                                "request_contract":request_contract,"request_defaults":long_defaults,"input_defaults":{},
                                "contract":contract(staged,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                                    ["protocol","status","phase","nativeState","continuation","retainedArtifacts"],nullable=["nativeState","continuation"])})
                            if extent[0]>=2:
                                from .spatial_finite_motion_native import TASK as FINITE_TASK
                                finite_staged="produce/finite-spatial-motion-task/"+label
                                finite_long_inputs={**finite_inputs,"frameCount":extent[0]}
                                finite_long_entries={key:native_entries[key] for key in (
                                    "spatial_render","spatial_frame_png","spatial_frames_apng","spatial_frames_mov")}
                                finite_long_entries["spatial_finite_glb"]=finite_glb
                                finite_long_contract=contract(finite_staged+"/request",["seed","revision",*finite_long_inputs],
                                    ["artifacts","objects","outputs","construction","state"],nullable=finite_long_inputs)
                                plans.append({**plan,"entries":finite_long_entries,"operation":finite_staged,"kind":FINITE_TASK,
                                    "spatial_long_render":long_render,"maximum_finite_spatial_knots":finite_bounds,
                                    "character_scene_limits":spatial["surface_limits"],"mode":"creative","continuation_protocol":"asterion.continuation/1",
                                    "request_contract":finite_long_contract,"request_defaults":finite_long_inputs,"input_defaults":{},
                                    "contract":contract(finite_staged,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                                        ["protocol","status","phase","nativeState","continuation","retainedArtifacts"],nullable=["nativeState","continuation"])})
                                finite_long_formats=format_control()
                                finite_long_formats["options"]=[row for row in finite_long_formats["options"] if row["value"] in ("apng","mov")]
                                assembly.object("production/spatial-finite-long/"+label,"owned:production-interface",{
                                    "title":"Recoverable observed spatial motion",
                                    "description":"Resume one-shot spatial playback from the last retained native picture.",
                                    "actions":{"produce":{"operation":finite_staged,"mode":"creative","taskOperation":finite_staged,
                                        "continuationProtocol":"asterion.continuation/1"}},
                                    "actionLabels":{"produce":"Render recoverable observed Motion"},
                                    "inputSlots":[],"cooperationSlots":[retained_3d_slot(allow_native_optical=True),character_slot(),clip_slot(),clip_slot(additional=True)],
                                    "parameterControls":[{"id":"frameCount","label":"Frames","type":"integer","minimum":2,
                                        "maximum":long_render["maximumFrames"],"default":extent[0]},
                                        {"id":"motionStartMillis","label":"Original start (ms)","type":"integer","minimum":0,
                                        "maximum":86400000,"default":0},
                                        {"id":"motionDurationMillis","label":"Duration (ms)","type":"integer","minimum":1,
                                        "maximum":86400000,"default":1000},finite_long_formats,finite_glb_control],
                                    "inputDefaults":finite_long_inputs,"nativeStateRetained":True},role="executable.production")
                            spatial_action={"operation":staged,"mode":"creative","taskOperation":staged,"continuationProtocol":"asterion.continuation/1"}
                            assembly.object("production/spatial-long/"+label,"owned:production-interface",{
                                "title":"Recoverable spatial animation","description":"Resume at the next retained frame of a verified native trajectory.",
                                "actions":{"produce":spatial_action},"actionLabels":{"produce":"Render recoverable spatial animation"},
                                "inputSlots":spatial_slots,"cooperationSlots":spatial_cooperation,"contextualOperations":theme_controls,
                                "parameterControls":[{"id":"frameCount","label":"Frames","type":"integer","minimum":1,
                                    "maximum":long_render["maximumFrames"],"default":extent[0]},stream_format_control(),playback_control(),*action_controls],
                                "inputDefaults":long_defaults,"nativeStateRetained":True},role="executable.production")
                        assembly.object("production/spatial/"+label,"owned:production-interface",{
                            "title":"Spatial animation","description":"Actual scene-specific construction, native motion equations and retained physical trajectory",
                            "actions":{"produce":{"operation":spatial_operation,"mode":"creative"}},"actionLabels":{"produce":"Construct spatial animation"},
                            "inputSlots":spatial_slots,"cooperationSlots":spatial_cooperation,"contextualOperations":theme_controls,
                            "parameterControls":[*controls,*action_controls,{"id":"loopPolicy","label":"Trajectory continuity","type":"choice","default":"native",
                                "options":[{"value":"native","label":"Use native motion continuity"},{"value":"periodic","label":"Require closed loop"},{"value":"finite","label":"Finite trajectory"}]}],"inputDefaults":spatial_direct_defaults,"nativeStateRetained":True},role="executable.production")
                    elif item.derivative=="E02":
                        from .radiance_native import physical_schema
                        physical=profile["physical"]
                        physical_context_count=math.prod(profile["latent_shape"][2:])
                        native_entries["physical_source"]=tensor(prefix+"physical-source","realistic.source.context",
                            {"media":[1,spec.input_channels,*extent]},outputs=["context"])
                        native_entries["physical_scene"]=decoder(prefix+"physical-scene",physical_schema(physical["scene_limits"],len(physical["transport"]["wavelengthsNm"])),
                            "radiance_scene",{**profile,"decode_policy":physical["decode_policy"]},native_capacity+physical_context_count)
                        native_entries["transport"]=prefix+"spectral-transport"
                        checkpoint_input=physical["transport"].get("checkpointInput")
                        stage_limit=physical["transport"].get("maximumSamplesPerStage")
                        if (checkpoint_input is None)!=(stage_limit is None) or (checkpoint_input is not None and
                            (not isinstance(checkpoint_input,str) or not checkpoint_input or checkpoint_input in {"scene","camera","extent","seed","rasterWindow"}
                             or type(stage_limit) is not int or stage_limit<=0)):
                            raise OwnedFault("invalid_resource_profile","Physical stages require an actual distinct checkpoint role and positive sample slice")
                        for declared,owned in (("triangles","maximumTriangles"),("materials","maximumMaterials"),("media","maximumMedia"),
                            ("point_lights","maximumPointLights"),("textures","maximumTextures"),("texture_values","maximumTextureValues"),
                            ("volume_values","maximumVolumeValues"),("motion_keys","maximumMotionKeys")):
                            if type(physical["transport"].get(owned)) is not int or physical["scene_limits"][declared]>physical["transport"][owned]:
                                raise OwnedFault("invalid_resource_profile","Physical decoder extent exceeds its actual transport admission",field=declared)
                        codecs.append({"operation":native_entries["transport"],"program":{**physical["transport"],"schema":"asterion.transport/1",
                            "numericPolicy":"strict-reference-v1","sceneInput":"scene","cameraInput":"camera","extentInput":"extent",
                            "maximumExtent":[extent[1],extent[0]]},"kernel":"media.transport","max_input_bytes":maximum_input,
                            "contract":contract(native_entries["transport"],["scene","camera","extent","seed"]+([checkpoint_input] if checkpoint_input else []),
                                ["radiance","varianceOfMean","sampleCounts","checkpoint","clock","transport"],nullable=[checkpoint_input] if checkpoint_input else [])})
                        native_entries["physical_export"]=codec(prefix+"physical-png","png",layout="NCHW",sampleDomain="unit")
                        if checkpoint_input is None:
                            raise OwnedFault("invalid_resource_profile","Phone-native full-sensor transport must retain bounded actual radiometric moments across task stages")
                        native_entries["transport_tiled"]=prefix+"full-sensor-tile-transport"
                        codecs.append({"operation":native_entries["transport_tiled"],"program":{**physical["transport"],"schema":"asterion.transport/1",
                            "numericPolicy":"strict-reference-v1","sceneInput":"scene","cameraInput":"camera","extentInput":"extent",
                            "maximumExtent":[extent[1],extent[0]],"rasterWindowInput":"rasterWindow","maximumRasterPixels":high["maximumPixels"]},
                            "kernel":"media.transport","max_input_bytes":maximum_input,
                            "contract":contract(native_entries["transport_tiled"],["scene","camera","extent","seed","rasterWindow",checkpoint_input],
                                ["radiance","varianceOfMean","sampleCounts","checkpoint","clock","transport"],nullable=[checkpoint_input])})
                        native_entries["tile_retain64"]=codec(prefix+"retained-float64-image-tile","asterion-image-tile",layout="native-image-tile",sampleFormat="float64",maximumTilePixels=math.prod(extent))
                        native_entries["radiometry_export"]=codec(prefix+"retained-lossless-radiometry","json",maximumBytes=maximum_input)
                        physical_defaults={**defaults,"physicalScene":None,"exposure":physical["display_exposure"],"toneMapping":physical["tone_mapping"]}
                        physical_operation="produce/physical/"+label
                        plans.append({**plan,"operation":physical_operation,"kind":"native-spectral-image","physical_context_count":physical_context_count,
                            "checkpoint_input":checkpoint_input,
                            "input_defaults":physical_defaults,"contract":contract(physical_operation,["instruction","seed","revision",*physical_defaults],
                                ["artifacts","objects","outputs","construction","state"],nullable=physical_defaults)})
                        physical_action={"operation":physical_operation,"mode":"creative"}
                        if checkpoint_input:
                            task_operation="produce/physical-task/"+label
                            plans.append({**plan,"operation":task_operation,"kind":"native-spectral-image","physical_context_count":physical_context_count,
                                "checkpoint_input":checkpoint_input,"mode":"deterministic","continuation_protocol":"asterion.continuation/1",
                                "input_defaults":{},"request_defaults":physical_defaults,
                                "request_contract":contract(physical_operation,["instruction","seed","revision",*physical_defaults],
                                    ["artifacts","objects","outputs","construction","state"],nullable=physical_defaults),
                                "contract":contract(task_operation,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                                    ["protocol","status","phase","nativeState","continuation","retainedArtifacts"],nullable=["nativeState","continuation"])})
                            physical_action.update(taskOperation=task_operation,continuationProtocol="asterion.continuation/1")
                        assembly.object("production/physical/"+label,"owned:production-interface",{
                            "title":"Physical image realization","description":"Actual camera, independent spectral materials, lighting and spatial construction",
                            "actions":{"produce":physical_action},"actionLabels":{"produce":"Construct physical image"},
                            "inputSlots":[{"id":"source","label":"Calibrated source or reference","acceptedMimeTypes":["image/png","image/jpeg","image/webp"],
                                "extensions":[],"required":False,"multiple":False,"maxBytes":profile["maximum_source_bytes"],"nativeRoles":["source"]}],
                            "parameterControls":[{"id":"exposure","label":"Display exposure","type":"number","minimum":1e-12,"default":physical["display_exposure"]}],
                            "inputDefaults":physical_defaults,"nativeStateRetained":True,"cooperationSlots":visual_slots,"contextualOperations":visual_controls},role="executable.production")
                        physical_tiled="produce/physical-high-resolution-task/"+label
                        physical_tiled_defaults={**physical_defaults,"width":extent[1],"height":extent[0]}
                        plans.append({**plan,"operation":physical_tiled,"kind":"native-spectral-tiled-task","physical_context_count":physical_context_count,
                            "checkpoint_input":checkpoint_input,"high_resolution":high,"mode":"creative","continuation_protocol":"asterion.continuation/1",
                            "input_defaults":{},"request_defaults":physical_tiled_defaults,
                            "request_contract":contract(physical_tiled+"/request",["instruction","seed","revision",*physical_tiled_defaults],
                                ["artifacts","objects","outputs","construction","state"],nullable=physical_defaults),
                            "contract":contract(physical_tiled,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                                ["protocol","status","phase","nativeState","continuation","retainedArtifacts"],nullable=["nativeState","continuation"])})
                        assembly.object("production/physical-high-resolution/"+label,"owned:production-interface",{
                            "title":"High-resolution physical image","description":"Complete calibrated camera, spectral materials and native optical transport at the selected image extent.",
                            "actions":{"produce":{"operation":physical_operation,"taskOperation":physical_tiled,"continuationProtocol":"asterion.continuation/1","mode":"creative"}},
                            "actionLabels":{"produce":"Construct physical image"},
                            "inputSlots":[{"id":"source","label":"Calibrated source or reference","acceptedMimeTypes":["image/png","image/jpeg","image/webp"],
                                "extensions":[],"required":False,"multiple":False,"maxBytes":profile["maximum_source_bytes"],"nativeRoles":["source"]}],
                            "parameterControls":[{"id":"width","label":"Image width","type":"integer","minimum":1,"maximum":high["maximumPixels"],"default":extent[1]},
                                {"id":"height","label":"Image height","type":"integer","minimum":1,"maximum":high["maximumPixels"],"default":extent[0]},
                                {"id":"exposure","label":"Display exposure","type":"number","minimum":1e-12,"default":physical["display_exposure"]}],
                            "inputDefaults":physical_tiled_defaults,"nativeStateRetained":True,"cooperationSlots":visual_slots,"contextualOperations":visual_controls},role="executable.production")
                        from .radiance_inverse_native import inverse_profile,inverse_schema,acquired_radiometric_calibration
                        inverse=inverse_profile(physical["inverse"])
                        calibration,calibration_promotion=acquired_radiometric_calibration(assets,physical["transport"],actual,item,budget)
                        if calibration_promotion is not None:
                            calibration_revision_candidates.append({**calibration_promotion,"resourceProfile":label})
                            assembly.object("calibration/revision/"+label,"owned:radiometric-calibration-revision",
                                {**calibration_promotion,"title":"Measured calibration revision candidate","calibration":calibration},
                                role="executable.evolution",evidence=[calibration_promotion["candidateRoot"],*calibration["evidence"]])
                        provenance=assets["radiometric_inverse_acquisition"]
                        if not provenance.get("revision") or not provenance.get("evidence") or not set(provenance["evidence"])<=actual.keys():
                            raise OwnedFault("unacquired_radiometry","Inverse scene/material/camera construction requires its actual owned acquisition evidence")
                        if checkpoint_input is None:
                            raise OwnedFault("invalid_resource_profile","Inverse transport must retain bounded actual forward samples across authorized task stages")
                        native_entries["inverse_original_decode"]=codec(prefix+"calibrated-original","image",kernel="media.decode",
                            conditioningChannels=4,maximumPixels=inverse["maximumObservationPixels"])
                        native_entries["inverse_context_decode"]=codec(prefix+"calibrated-context","image",kernel="media.decode",
                            conditioningChannels=spec.input_channels,conditioningExtent=[extent[1],extent[0]],maximumPixels=inverse["maximumObservationPixels"])
                        native_entries["inverse_calibration_decode"]=codec(prefix+"calibration-document","json",kernel="media.decode",maximumBytes=inverse["maximumCalibrationBytes"])
                        native_entries["inverse_scene"]=decoder(prefix+"inverse-hypotheses",inverse_schema(inverse,physical["scene_limits"],len(physical["transport"]["wavelengthsNm"])),
                            "radiance_inverse",{**profile,"decode_policy":inverse["decodePolicy"],"token_capacity":inverse["tokenCapacity"]},
                            native_capacity+physical_context_count*inverse["maximumViews"])
                        native_entries["inverse_fit"]=prefix+"inverse-transport"
                        codecs.append({"operation":native_entries["inverse_fit"],"program":{"schema":"asterion.inverse-transport/1","numericPolicy":"strict-reference-v1",
                            "policy":inverse,"calibration":calibration,"transport":{**physical["transport"],"schema":"asterion.transport/1","numericPolicy":"strict-reference-v1",
                                "sceneInput":"scene","cameraInput":"camera","extentInput":"extent","maximumExtent":[extent[1],extent[0]],
                                "rasterWindowInput":"rasterWindow","maximumRasterPixels":high["maximumPixels"]}},
                            "kernel":"media.inverse-transport","max_input_bytes":maximum_input,
                            "contract":contract(native_entries["inverse_fit"],["hypotheses","observations","protectedPaths","seed","state"],
                                ["state","complete","phase","result","stageSteps","authority"],nullable=["state"])})
                        calibration_operation="acquire/sensor-calibration/"+label
                        calibration_inputs=["instruction","seed","revision","nativeInputs","calibrationRoot","calibrationFitPolicy"]
                        plans.append({**plan,"operation":calibration_operation,"kind":"native-sensor-calibration",
                            "inverse_profile":inverse,"sensor_transport":physical["transport"],
                            "calibration_evidence":{root:row["sha256"] for root,row in actual.items() if isinstance(row.get("sha256"),str) and len(row["sha256"])==64},
                            "entries":{"document_decode":native_entries["inverse_calibration_decode"],"export":native_entries["radiometry_export"]},
                            "input_defaults":{},"contract":contract(calibration_operation,calibration_inputs,["artifacts","objects","outputs","construction","state"])})
                        assembly.object("production/sensor-calibration/"+label,"owned:production-interface",{
                            "title":"Measured spectral sensor calibration","description":"Fit an independently measured spectral basis and repeated exact original capture pairs; inspect source-work-disjoint response and temporal noise residuals before any separate asset promotion.",
                            "actions":{"produce":{"operation":calibration_operation,"mode":"creative"}},
                            "actionLabels":{"produce":"Fit calibration candidate"},
                            "inputSlots":[{"id":"source","label":"Registered repeated original exposures","acceptedMimeTypes":["image/png","image/jpeg","image/webp"],
                                "extensions":[],"required":True,"multiple":True,"maxBytes":profile["maximum_source_bytes"],"nativeRoles":["source"]},
                                {"id":"calibration","label":"Independent spectral/reference measurements and capture selection","acceptedMimeTypes":["application/json"],
                                    "extensions":[".json"],"required":True,"multiple":False,"maxBytes":inverse["maximumCalibrationBytes"],"nativeRoles":["calibration"],
                                    "nativeSelection":{"schema":"asterion.sensor-calibration-observations/1","fitAndHeldOutSourceWorks":True,"exactOriginalWindows":True}}],
                            "contextualOperations":{"calibrationRoot":{"kind":"exact-authorized-evidence-root"},
                                "calibrationFitPolicy":{"kind":"explicit-calibration-fit-policy","fields":["minimumValidPixels","minimumVariance","clippedLow","clippedHigh",
                                    "maximumFitResponseRms","maximumHeldResponseRms","maximumFitNoiseRms","maximumHeldNoiseRms"]}},
                            "parameterControls":[],"nativeStateRetained":True},role="executable.production")
                        inverse_operation="produce/inverse/"+label
                        inverse_defaults={**defaults,"calibration":None,"initialHypotheses":None,"physicalConstraints":[],"protectedPaths":[],"authorityChecks":[],
                            "outputCamera":None,"exposure":physical["display_exposure"],"toneMapping":physical["tone_mapping"]}
                        inverse_plan={**plan,"kind":"native-inverse-image","physical_context_count":physical_context_count,
                            "checkpoint_input":checkpoint_input,"inverse_profile":inverse,"radiometric_calibration":calibration,"inverse_acquisition":provenance}
                        inverse_contract=contract(inverse_operation,["instruction","seed","revision",*inverse_defaults],
                            ["artifacts","objects","outputs","construction","state"],nullable=inverse_defaults)
                        plans.append({**inverse_plan,"operation":inverse_operation,"input_defaults":inverse_defaults,"contract":inverse_contract})
                        inverse_task="produce/inverse-task/"+label
                        plans.append({**inverse_plan,"operation":inverse_task,"mode":"creative","continuation_protocol":"asterion.continuation/1",
                            "input_defaults":{},"request_defaults":inverse_defaults,"request_contract":inverse_contract,
                            "contract":contract(inverse_task,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                                ["protocol","status","phase","nativeState","continuation","retainedArtifacts"],nullable=["nativeState","continuation"])})
                        assembly.object("production/inverse/"+label,"owned:production-interface",{
                            "title":"Calibrated reconstruction","description":"Fit actual original observations, inspect physical alternatives and preserve independently measured camera and sensor relationships.",
                            "actions":{"produce":{"operation":inverse_operation,"taskOperation":inverse_task,"continuationProtocol":"asterion.continuation/1","mode":"creative"}},
                            "actionLabels":{"produce":"Reconstruct from observations"},
                            "inputSlots":[{"id":"source","label":"Original fit and independent comparison images","acceptedMimeTypes":["image/png","image/jpeg","image/webp"],
                                "extensions":[],"required":True,"multiple":True,"maxBytes":profile["maximum_source_bytes"],"nativeRoles":["source"]},
                                {"id":"calibration","label":"Source camera and sensor measurements","acceptedMimeTypes":["application/json"],"extensions":[".json"],
                                    "required":False,"multiple":False,"maxBytes":inverse["maximumCalibrationBytes"],"nativeRoles":["calibration"],
                                    "nativeSelection":{"schema":"asterion.radiometric-observations/1","sourceExtent":"oriented original [width,height]",
                                        "windows":"independently selected disjoint original windows with exact origin, extent and optional Boolean mask",
                                        "fullOriginalWhenWithinGrant":True,"heldOutOriginalsNeverFit":True}}],
                            "parameterControls":[{"id":"exposure","label":"Output exposure","type":"number","minimum":1e-12,"default":physical["display_exposure"]}],
                            "inputDefaults":inverse_defaults,"nativeStateRetained":True,"cooperationSlots":visual_slots,"contextualOperations":visual_controls},role="executable.production")
                        inverse_tiled="produce/inverse-high-resolution-task/"+label
                        inverse_tiled_defaults={**inverse_defaults,"width":extent[1],"height":extent[0]}
                        plans.append({**inverse_plan,"operation":inverse_tiled,"kind":"native-inverse-tiled-task","high_resolution":high,
                            "mode":"creative","continuation_protocol":"asterion.continuation/1","input_defaults":{},"request_defaults":inverse_tiled_defaults,
                            "request_contract":contract(inverse_tiled+"/request",["instruction","seed","revision",*inverse_tiled_defaults],
                                ["artifacts","objects","outputs","construction","state"],nullable=inverse_defaults),
                            "contract":contract(inverse_tiled,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                                ["protocol","status","phase","nativeState","continuation","retainedArtifacts"],nullable=["nativeState","continuation"])})
                        assembly.object("production/inverse-high-resolution/"+label,"owned:production-interface",{
                            "title":"High-resolution calibrated reconstruction","description":"Fit the actual original observations, preserve the fitted scene and realize its complete camera image at the selected extent.",
                            "actions":{"produce":{"operation":inverse_operation,"taskOperation":inverse_tiled,"continuationProtocol":"asterion.continuation/1","mode":"creative"}},
                            "actionLabels":{"produce":"Reconstruct physical image"},
                            "inputSlots":[{"id":"source","label":"Original fit and independent comparison images","acceptedMimeTypes":["image/png","image/jpeg","image/webp"],
                                "extensions":[],"required":True,"multiple":True,"maxBytes":profile["maximum_source_bytes"],"nativeRoles":["source"]},
                                {"id":"calibration","label":"Source camera and sensor measurements","acceptedMimeTypes":["application/json"],"extensions":[".json"],
                                    "required":False,"multiple":False,"maxBytes":inverse["maximumCalibrationBytes"],"nativeRoles":["calibration"]}],
                            "parameterControls":[{"id":"width","label":"Image width","type":"integer","minimum":1,"maximum":high["maximumPixels"],"default":extent[1]},
                                {"id":"height","label":"Image height","type":"integer","minimum":1,"maximum":high["maximumPixels"],"default":extent[0]},
                                {"id":"exposure","label":"Display exposure","type":"number","minimum":1e-12,"default":physical["display_exposure"]}],
                            "inputDefaults":inverse_tiled_defaults,"nativeStateRetained":True,"cooperationSlots":visual_slots,"contextualOperations":visual_controls},role="executable.production")
                elif item.derivative=="E05":
                    from .acoustics_native import acoustic_policy
                    physical_acoustics=acoustic_policy(profile["physical_acoustics"])
                    context_descriptor.update(input_name="captured_context",text_only=False,
                        contract=contract(context_entry,["captured_context"],["context","mask","tokenCount"]))
                    plan.update(kind="native-score-audio",structure_capacity=profile["token_capacity"],samples=extent[0],sample_rate=spec.sample_rate,
                        channels=spec.input_channels,master_ceiling=profile["master_ceiling"],maximum_output_samples=profile["maximum_output_samples"],
                        maximum_source_bytes=profile["maximum_source_bytes"],source_audio_limits=profile["source_audio"],
                        impulse_source_limit=min(maximum_input,profile["maximum_source_bytes"]),physical_acoustics=physical_acoustics)
                    if physical_acoustics["maximumSamples"]<profile["maximum_output_samples"]:
                        raise OwnedFault("invalid_resource_profile","Physical source and retained tail need their complete admitted native sample extent")
                    native_entries["structure"]=decoder(prefix+"structure",structure_schema(**{**assets["sound_structure_limits"],
                        "physical_acoustics":physical_acoustics,"event_excitation":True,**({"causal_graph":profile["causal_graph"]} if profile.get("causal_graph") is not None else {})}),"structure",profile,native_capacity)
                    native_entries["structure_context"]=tensor(prefix+"score-context","sound.context",{"tokens":[1,profile["token_capacity"]],"native":[1,native_capacity,spec.context_width],"native_mask":[1,1,1,native_capacity]},outputs=["context","mask"])
                    native_entries["flow"]=flow(prefix+"flow",profile,native_capacity+profile["token_capacity"],root=root)
                    native_entries["source_codec"]=tensor(prefix+"source-audio-context","codec.encode",
                        {"media":[1,spec.input_channels,*extent]},root=root,outputs=["latent"])
                    native_entries["flow_source"]=flow(prefix+"flow-continuation",profile,native_capacity+profile["token_capacity"],root=root,source=True)
                    native_entries["reference_window"]=signal(prefix+"source-window","sound-reference-window",["signal","sampleRate","window"],
                        nullable=("window",),maximumSamples=profile["source_audio"]["maximumFrames"])
                    native_entries["reference_pad"]=signal(prefix+"source-pad","sound-reference-pad",["signal","sampleRate","window"],
                        nullable=("window",),maximumSamples=extent[0],samples=extent[0],channels=spec.input_channels)
                    native_entries["export"]=codec(prefix+"wav","wav",layout="NCT",sampleDomain="signed-unit",sampleRate=spec.sample_rate,bitDepth=24)
                    native_entries["score_tokens"]=prefix+"score-tokens"
                    entries.append({"operation":native_entries["score_tokens"],"entry":"sequence.tokenize","tokenizer":tokenizer,
                        "token_capacity":profile["token_capacity"],"max_input_bytes":maximum_input,"input_name":"captured","text_only":False,
                        "contract":contract(native_entries["score_tokens"],["captured"],["tokens","mask","tokenCount"])})
                    native_entries["mix"]=signal(prefix+"mix","mix",["stems","sampleRate","samples","channels"])
                    native_entries["event_excitation"]=signal(prefix+"source-excitation","event-excitation",
                        ["signal","sampleRate","events","law"],maximumEvents=assets["sound_structure_limits"]["maximum_events"],
                        maximumSamples=physical_acoustics["maximumSamples"],maximumChannels=physical_acoustics["maximumChannels"])
                    native_entries["modal_source"]=signal(prefix+"physical-modal-source","modal",["signal","modes","sampleRate","sampleOffset","state","outputUnit"],nullable=("state",),**physical_acoustics)
                    native_entries["room_impulse"]=signal(prefix+"physical-room-response","room-impulse",["room","sampleRate"],**physical_acoustics)
                    native_entries["acoustic_convolution"]=signal(prefix+"physical-propagation","convolve-block",["signal","impulse","sampleRate","sampleOffset","state"],nullable=("state",),**physical_acoustics)
                    graph_limits=assets["sound_structure_limits"]
                    graph_nodes=graph_limits.get("maximum_graph_nodes",graph_limits["maximum_events"])
                    graph_edges=graph_limits.get("maximum_graph_edges",graph_limits["maximum_events"]+graph_limits["maximum_sources"])
                    if any(type(n) is not int or n<=0 for n in (graph_nodes,graph_edges)):
                        raise OwnedFault("invalid_resource_profile","Sound graph node/edge budgets must be explicit positive extents")
                    native_entries["signal_graph"]=signal(prefix+"signal-graph","graph",["stems","graph","minimumSamples","sampleRate"],
                        maximumNodes=max(graph_nodes,graph_limits["maximum_sources"]),maximumEdges=graph_edges,
                        maximumSamples=profile["maximum_output_samples"])
                    if profile.get("causal_graph") is not None:
                        from .signal_graph_native import graph_policy
                        causal=graph_policy(profile["causal_graph"])
                        plan["causal_graph"]=causal
                        native_entries["signal_graph_block"]=signal(prefix+"signal-graph-block","graph-block",
                            ["stems","graph","samples","sampleRate","sampleOffset","state"],nullable=["state"],**causal)
                    native_entries["master"]=signal(prefix+"master","master-gain",["signal","sampleRate","ceiling","references"],
                        support=profile["reconstruction_support"],oversampling=profile["peak_oversampling"])
                    native_entries["splice_sound_region"]=signal(prefix+"splice-sound-region","splice-sound-region",
                        ["signal","candidate","sampleRate","startSample","endSample","fadeSamples"],
                        sampleRate=spec.sample_rate,maximumSamples=profile["maximum_output_samples"],
                        maximumFadeSamples=min(spec.sample_rate,profile["maximum_output_samples"]))
                    fingerprint_settings = {
                        "maximumSamples":profile["maximum_output_samples"],
                        "maximumFingerprints":profile.get("maximum_fingerprints", assets["sound_structure_limits"]["maximum_events"]),
                        "maximumFingerprintBins":profile.get("maximum_fingerprint_bins", 32),
                        "maximumFingerprintWindows":profile.get("maximum_fingerprint_windows", profile["maximum_output_samples"]),
                        "maximumFingerprintChannels":max(spec.input_channels, 2, profile["source_audio"]["maximumChannels"]),
                    }
                    for field, value in fingerprint_settings.items():
                        if type(value) is not int or value <= 0:
                            raise OwnedFault("invalid_resource_profile", "Sample fingerprint limits need actual positive resource extents", field=field)
                    from .music_originality_native import admitted_sound_fingerprints
                    plan["sound_fingerprints"]=admitted_sound_fingerprints(assets.get("sound_fingerprint_observations",[]),
                        actual,fingerprint_settings["maximumFingerprints"])
                    for purpose, inputs, outputs in (
                        ("observe", ["signal","sampleRate","geometry","amplitudeFloor"], ["fingerprint"]),
                        ("verify", ["signal","sampleRate","references"], ["measurement"]),
                    ):
                        fingerprint_operation = prefix+"sample-fingerprint-"+purpose
                        native_entries["music_fingerprint_"+purpose] = fingerprint_operation
                        codecs.append({"operation":fingerprint_operation, "kernel":"signal.program", "max_input_bytes":maximum_input,
                            "program":{"schema":"asterion.signal/1","operation":"music-fingerprint-"+purpose,
                                       "numericPolicy":"strict-reference-v1", **fingerprint_settings},
                            "contract":contract(fingerprint_operation, inputs, outputs)})
                    native_entries["gain"]=signal(prefix+"gain","gain",["signal","sampleRate","gain"])
                    native_entries["filter"]=signal(prefix+"filter","biquad",["signal","sampleRate","coefficients","state"])
                    native_entries["convolve"]=signal(prefix+"convolve","convolve",["signal","sampleRate","impulse"],block=profile["convolution_block"])
                    native_entries["resample"]=signal(prefix+"resample","resample",["signal","sourceRate","sampleRate"],support=profile["reconstruction_support"])
                    native_entries["impulse_decode"]=codec(prefix+"impulse-audio","audio",kernel="media.decode",**profile["source_audio"])
                    if profile.get("room_decay_acquisition") is not None:
                        from .room_decay_native import room_decay_policy
                        fit_operation="acquire/native/E05-room-decay/"+label
                        fit=room_decay_policy(profile["room_decay_acquisition"],physical_acoustics,spec.sample_rate)
                        plans.append({**plan,"operation":fit_operation,"kind":"native-room-decay-acquisition","room_decay_policy":fit,
                            "entries":{"audio_decode":native_entries["impulse_decode"]},"mode":"deterministic","input_defaults":{},
                            "contract":contract(fit_operation,["calibration","evidence"],
                                ["state","measurement","sourceScope","independentlyAccepted","lateFieldFit"])})
                    from .music_acquisition_native import acquire_contract as music_observation_contract, observation_policy as music_observation_policy
                    from .music_alignment_native import alignment_contract as music_alignment_contract, alignment_policy as music_alignment_policy
                    measurement=prefix+"observe-native-musical-structure"
                    observed_policy=music_observation_policy(profile,profile["source_audio"],spec.sample_rate)
                    codecs.append({"operation":measurement,"kernel":"signal.program","max_input_bytes":maximum_input,
                        "program":{"schema":"asterion.signal/1","operation":"music-observe-original","numericPolicy":"strict-reference-v1",
                            **observed_policy},
                        "contract":contract(measurement,["signal","sampleRate"],["observation"])})
                    music_observation="observe/original-music/"+label
                    plans.append({**plan,"operation":music_observation,"kind":"native-original-music-observation",
                        "entries":{"decode":native_entries["impulse_decode"],"measure":measurement},
                        "maximum_source_bytes":profile["maximum_source_bytes"],"mode":"deterministic",
                        "input_defaults":{"track":None,"selectPulseHypothesis":None,"selectAdaptivePulse":None},
                        "contract":music_observation_contract(music_observation)})
                    audio_observation_operations[label]=music_observation
                    fingerprint_observation="observe/original-sample-fingerprint/"+label
                    plans.append({**plan,"operation":fingerprint_observation,"kind":"native-original-sample-bank-observation",
                        "entries":{"decode":native_entries["impulse_decode"],"measure":native_entries["music_fingerprint_observe"]},
                        "mode":"deterministic","input_defaults":{"track":None},
                        "contract":contract(fingerprint_observation,["resource","originalSha256","track","geometry","amplitudeFloor"],
                            ["fingerprint","source"],nullable=("track",))})
                    if "native_music_mix_observation" in profile:
                        from .music_mix_native import policy as mix_observation_policy
                        mixing=mix_observation_policy(profile["native_music_mix_observation"],profile["source_audio"])
                        math_operation=prefix+"observe-native-mix-levels"
                        codecs.append({"operation":math_operation,"kernel":"signal.program","max_input_bytes":maximum_input,
                            "program":{"schema":"asterion.signal/1","operation":"music-observe-mix-levels","numericPolicy":"strict-reference-v1",**mixing},
                            "contract":contract(math_operation,["mix","stems","sampleRate","windows"],["state","gains","measurement"])})
                        observe_mix="observe/original-mix-levels/"+label
                        plans.append({**plan,"operation":observe_mix,"kind":"native-original-mix-level-observation","mode":"deterministic",
                            "entries":{"decode":native_entries["impulse_decode"],"measure":math_operation},"input_defaults":{},
                            "maximum_mix_stems":mixing["maximumStems"],
                            "contract":contract(observe_mix,["mix","stems","windows"],
                                ["state","gains","measurement","source","independentlyCalibratedAcrossWorks","requiresIndependentEnrollment"])})
                    if "source_decomposition" in profile:
                        from .music_decompose_native import policy as decomposition_policy
                        split=decomposition_policy(profile["source_decomposition"],profile["source_audio"])
                        math_operation=prefix+"decompose-original-sound"
                        codecs.append({"operation":math_operation,"kernel":"signal.program","max_input_bytes":maximum_input,
                            "program":{"schema":"asterion.signal/1","operation":"decompose-original-sound","numericPolicy":"strict-reference-v1",**split},
                            "contract":contract(math_operation,["signal","sampleRate","rank"],["components","residual","sampleRate","factorModel","measurement"])})
                        split_operation="decompose/original-sound/"+label
                        split_defaults={"resource":None,"nativeInputs":{},"originalSha256":None,"track":None,"rank":min(2,split["maximumRank"])}
                        plans.append({**plan,"operation":split_operation,"kind":"native-original-sound-decomposition","mode":"deterministic",
                            "entries":{"separate":math_operation,"decode":native_entries["impulse_decode"],
                                "gain":native_entries["gain"],"wav":native_entries["export"]},
                            "maximum_source_bytes":profile["maximum_source_bytes"],"input_defaults":split_defaults,
                            "contract":contract(split_operation,["seed","revision",*split_defaults],
                                ["artifacts","objects","outputs","construction","source","measurement","state"],nullable=split_defaults)})
                        assembly.object("production/sound-components/"+label,"owned:production-interface",{
                            "title":"Explore original sound components","description":"Separate the selected original into aligned playable components without assigning unverified instruments or speakers.",
                            "actions":{"produce":{"operation":split_operation,"mode":"deterministic"}},"actionLabels":{"produce":"Separate sound components"},
                            "inputSlots":[{"id":"source","label":"Original sound","acceptedMimeTypes":["audio/wav","audio/flac","audio/mpeg"],
                                "extensions":[],"required":True,"multiple":False,"maxBytes":profile["maximum_source_bytes"],"nativeRoles":["source"]}],
                            "parameterControls":[{"id":"rank","label":"Components","type":"integer","minimum":1,"maximum":split["maximumRank"],
                                "default":split_defaults["rank"]}],"inputDefaults":split_defaults,"nativeStateRetained":True},role="executable.production")
                    alignment=prefix+"align-native-musical-anchors"
                    sidecar_limit=min(maximum_input,profile["maximum_source_bytes"])
                    sidecar=codec(prefix+"source-musical-anchor-json","json",kernel="media.decode",maximumBytes=sidecar_limit)
                    codecs.append({"operation":alignment,"kernel":"signal.program","max_input_bytes":maximum_input,
                        "program":{"schema":"asterion.signal/1","operation":"music-align-anchors","numericPolicy":"strict-reference-v1",
                            **music_alignment_policy(profile,observed_policy)},
                        "contract":contract(alignment,["observation","annotations","audioSha256","audioTrack","annotationSha256",
                            "audioRoot","annotationRoot","observationRevision"],["alignment"])})
                    alignment_operation="observe/anchored-music/"+label
                    plans.append({**plan,"operation":alignment_operation,"kind":"native-musical-anchor-alignment",
                        "entries":{"annotations":sidecar,"observer":music_observation,"align":alignment},
                        "maximum_annotation_bytes":sidecar_limit,"mode":"deterministic","input_defaults":{"track":None},
                        "contract":music_alignment_contract(alignment_operation)})
                    audio_alignment_operations[label]=alignment_operation
                    native_entries["export_flac"]=codec(prefix+"flac","flac",layout="NCT",sampleDomain="signed-unit",sampleRate=spec.sample_rate,
                        bitDepth=24,blockSize=profile["flac_block_size"],predictorOrder=profile["flac_predictor_order"])
                    if profile.get("long_form") is not None:
                        from .sound_continuation_native import long_form_profile,long_form_schema
                        long_sound=long_form_profile(profile["long_form"],extent[0])
                        if "causal_graph" not in plan or plan["causal_graph"]["maximumTotalSamples"]<long_sound["maximumSamples"] or plan["causal_graph"]["maximumSamples"]<extent[0]-long_sound["prefixSamples"]:
                            raise OwnedFault("invalid_resource_profile","Long Sound must retain one actual continuous graph clock and sufficient block resources")
                        provenance=assets["long_form_sound_acquisition"]
                        if not provenance.get("revision") or not provenance.get("evidence") or not set(provenance["evidence"])<=actual.keys():
                            raise OwnedFault("unacquired_long_form","Complete musical form and acoustic continuation require actual authorized acquisition evidence")
                        if physical_acoustics["maximumTotalSamples"]<long_sound["maximumSamples"]:
                            raise OwnedFault("invalid_resource_profile","Actual acoustic source continuation needs the complete long-form clock")
                        native_entries["long_form"]=decoder(prefix+"long-form",long_form_schema(long_sound,extent[0],plan["causal_graph"],physical_acoustics),"long_form",
                            {**profile,"token_capacity":long_sound["formTokenCapacity"],"decode_policy":long_sound["formDecodePolicy"]},native_capacity)
                        native_entries["chunk_export"]=codec(prefix+"retained-float64-wave","wav",layout="NCT",sampleRate=spec.sample_rate,bitDepth=64,sampleFormat="float64")
                        native_entries["retained_wave_window"]=signal(prefix+"retained-vocal-passage-window","read-retained-wave-window",
                            ["retained","sourceOffset","samples","sourceSamples","sampleRate","channels"],
                            maximumWindowSamples=extent[0]-long_sound["prefixSamples"],maximumSourceSamples=long_sound["maximumSamples"])
                        native_entries["block_master"]=signal(prefix+"complete-stream-master","master-blocks",["blocks","references","sampleRate","ceiling"],
                            maximumBlocks=long_sound["maximumBlocks"],maximumSamples=long_sound["maximumSamples"],maximumSources=long_sound["maximumSources"],
                            support=profile["reconstruction_support"],oversampling=profile["peak_oversampling"])
                        fingerprint_stream=prefix+"sample-fingerprint-verify-stream"
                        native_entries["music_fingerprint_verify_stream"]=fingerprint_stream
                        codecs.append({"operation":fingerprint_stream,"kernel":"signal.program","max_input_bytes":maximum_input,
                            "program":{**fingerprint_settings,"schema":"asterion.signal/1","operation":"music-fingerprint-verify-stream",
                                "numericPolicy":"strict-reference-v1","maximumBlocks":long_sound["maximumBlocks"],
                                "maximumSamples":long_sound["maximumSamples"],
                                "maximumFingerprintWindows":profile.get("maximum_fingerprint_windows",long_sound["maximumSamples"])},
                            "contract":contract(fingerprint_stream,["signal","sampleRate","references"],["measurement"])})
                        for format_ in ("wav","flac"):
                            native_entries["blocks_"+format_]=codec(prefix+"complete-stream-"+format_,format_,layout="audio-blocks",sampleRate=spec.sample_rate,bitDepth=24,
                                maximumBlocks=long_sound["maximumBlocks"],maximumSamples=long_sound["maximumSamples"],
                                **({"blockSize":profile["flac_block_size"],"predictorOrder":profile["flac_predictor_order"]} if format_=="flac" else {}))
                        sound_task_operation="produce/long-sound-task/"+label
                        plans.append({**plan,"operation":sound_task_operation,"kind":"native-long-sound-task","long_form":long_sound,"acquisition":provenance,
                            "mode":"creative","continuation_protocol":"asterion.continuation/1","request_contract":plan["contract"],"request_defaults":defaults,"input_defaults":{},
                            "contract":contract(sound_task_operation,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                                ["protocol","status","phase","nativeState","continuation","retainedArtifacts"],nullable=["nativeState","continuation"])})
                else:
                    capacity=profile["phone_capacity"]
                    controls.extend([{"id":"transcript","label":"Words to speak (optional with source audio)","type":"text","multiline":True,"nullable":True,
                        "maximumCharacters":profile["maximum_transcript_characters"],"default":None},
                        {"id":"preserveTiming","label":"Preserve source pronunciation timing","type":"boolean","default":True}])
                    plan.update(kind="native-phonology-voice",phone_capacity=capacity,samples=extent[0],sample_rate=spec.sample_rate,
                        acoustic_hop_samples=assets["acoustic_hop_samples"],voice_registers=assets["voice_registers"],
                        score_limits=assets["voice_score_limits"],register_count=spec.region_classes,channels=spec.input_channels,
                        source_feature_factor=4**len(spec.codec_widths),maximum_transcript_characters=profile["maximum_transcript_characters"],
                        source_audio_limits=profile["source_audio"],maximum_source_bytes=profile["maximum_source_bytes"])
                    inventory=inventory_record(assets["phone_inventory"],spec.vocabulary)
                    plan["inventory"]={str(key):value for key,value in inventory.items()}
                    if "pronunciation_lattice" in assets:
                        from .phonology import lexicon_profile
                        plan["pronunciation_lattice"]=lexicon_profile(assets["pronunciation_lattice"],inventory,actual,
                            maximum_scalars=plan["maximum_transcript_characters"])
                    if "pronunciation_lattices" in assets:
                        from .phonology import lexicon_profiles
                        if "pronunciation_lattice" in assets:
                            raise OwnedFault("invalid_profile","Voice pronunciation has two incompatible defaults")
                        plan["pronunciation_lattices"]=lexicon_profiles(assets["pronunciation_lattices"],inventory,actual,
                            maximum_scalars=plan["maximum_transcript_characters"])
                        controls.append({"id":"locale","label":"Pronunciation language","type":"choice",
                            "default":plan["pronunciation_lattices"]["defaultLocale"],"options":[{"value":locale,"label":locale}
                                for locale in sorted(plan["pronunciation_lattices"]["locales"])]})
                    if "pronunciation_acquisition" in profile:
                        from .pronunciation_acquisition_native import policy as pronunciation_policy
                        fit=pronunciation_policy(profile["pronunciation_acquisition"],plan["maximum_transcript_characters"])
                        decode_text=codec(prefix+"pronunciation-original","text",kernel="media.decode",maximumBytes=fit["maximumSourceBytes"])
                        fit_operation="acquire/native/E06-pronunciation/"+label
                        plans.append({**plan,"operation":fit_operation,"kind":"native-pronunciation-acquisition","mode":"deterministic",
                            "entries":{"text_decode":decode_text},"input_defaults":{},"pronunciation_fit_policy":fit,"pronunciation_inventory":sorted(inventory),
                            "contract":contract(fit_operation,["evidence","locale"],["state","pronunciationLattice","scope","measurement","independentlyAccepted"],
                                nullable=("pronunciationLattice",))})
                    if "singing_alignment_policy" in assets:
                        from .phonology import singing_alignment_profile
                        plan["singing_alignment_policy"]=singing_alignment_profile(assets["singing_alignment_policy"],inventory,actual,
                            capacity=capacity,maximum_notes=assets["voice_score_limits"]["maximum_notes"])
                    from .gesture_native import gesture_policy,gesture_model
                    plan["gesture_policy"]=gesture_policy(assets["gesture_acquisition"])
                    plan["gesture_model"]=gesture_model(assets["gesture_model"],actual)
                    context_descriptor.update(input_name="captured_context",text_only=False,
                        contract=contract(context_entry,["captured_context"],["context","mask","tokenCount"]))
                    schema=frontend_schema(inventory," "*profile["maximum_transcript_characters"],capacity)
                    native_entries["phonology"]=decoder(prefix+"phonology",schema,"frontend",profile,context_capacity)
                    native_entries["score"]=decoder(prefix+"vocal-score",score_schema(**assets["voice_score_limits"]),"voice_score",profile,context_capacity,captured=True)
                    native_entries["singing"]=decoder(prefix+"singing-alignment",{"type":"null"},"singing_alignment",profile,context_capacity,dynamic_schema="value_schema",captured=True)
                    performance_outputs=["duration","hz","voiced","acoustic","effort","register_logits"]
                    shapes={"tokens":[1,capacity],"native":context_shape,"native_mask":[1,1,1,context_capacity]}
                    native_entries["performance"]=tensor(prefix+"performance","voice.performance",shapes,outputs=performance_outputs)
                    native_entries["singing_performance"]=tensor(prefix+"singing-performance","voice.performance",{
                        **shapes,"note_hz":[1,capacity],"note_frames":[1,capacity]},outputs=performance_outputs)
                    def vocal_context(name, slots):
                        return tensor(prefix+name,"voice.context",{
                            "duration":[1,slots],"hz":[1,slots],"voiced":[1,slots],"acoustic":[1,slots,spec.context_width],"identity":[1,slots,spec.context_width],
                            "start":[1,slots],"end":[1,slots],"effort":[1,slots],"register_logits":[1,slots,spec.region_classes],
                            "native":context_shape,"native_mask":[1,1,1,context_capacity],"phone_mask":[1,1,1,slots]},outputs=["context","mask"])
                    native_entries["performance_context"]=vocal_context("performance-context",capacity)
                    native_entries["flow"]=flow(prefix+"flow",profile,context_capacity+capacity,root=root)
                    native_entries["flow_source"]=flow(prefix+"flow-source",profile,context_capacity+capacity,root=root,source=True)
                    contour_capacity=profile.get("voice_contour_capacity",capacity)
                    if type(contour_capacity) is not int or contour_capacity<1:
                        raise OwnedFault("invalid_profile","Voice continuous-control capacity must be positive",field="voice_contour_capacity")
                    plan["voice_contour_capacity"]=contour_capacity
                    plan["voice_context_width"]=spec.context_width
                    native_entries["contour_context"]=vocal_context("vocal-contour-context",contour_capacity)
                    native_entries["contour_flow"]=flow(prefix+"vocal-contour-flow",profile,context_capacity+contour_capacity,root=root)
                    native_entries["contour_flow_source"]=flow(prefix+"vocal-contour-flow-source",profile,context_capacity+contour_capacity,root=root,source=True)
                    native_entries["source_decode"]=codec(prefix+"source-audio","audio",kernel="media.decode",**profile["source_audio"])
                    gesture_acquisition(plan,label,native_entries["source_decode"])
                    native_entries["source_codec"]=tensor(prefix+"source-encode","codec.encode",{"media":[1,spec.input_channels,*extent]},root=root,outputs=["latent"])
                    native_entries["alignment"]=tensor(prefix+"alignment","voice.alignment",{"media":[1,spec.input_channels,*extent]},outputs=["logits"])
                    speech_frames=math.ceil(extent[0]/(4**len(spec.codec_widths)))
                    native_entries["speech_context"]=tensor(prefix+"speech-context","voice.transcription.context",{"media":[1,spec.input_channels,*extent]},outputs=["context"])
                    native_entries["transcription"]=decoder(prefix+"transcription",transcription_schema(**assets["speech_transcription_limits"]),
                        "transcription",{**profile,"decode_policy":"speech_transcription_decode"},speech_frames)
                    plan["speech_context_capacity"]=speech_frames
                    native_entries["resample"]=signal(prefix+"resample","resample",["signal","sourceRate","sampleRate"],support=profile["reconstruction_support"])
                    native_entries["source_mix"]=signal(prefix+"source-mix","mix",["stems","sampleRate","samples","channels"])
                    native_entries["waveguide"]=signal(prefix+"waveguide","waveguide",["sampleRate","samples","delaysSamples","frames","noise","state","nasalBranch"],
                        nullable=("state","nasalBranch"),solveTolerance=profile["waveguide_solve_tolerance"])
                    native_entries["export"]=codec(prefix+"wav","wav",layout="NCT",sampleDomain="signed-unit",sampleRate=spec.sample_rate,bitDepth=24)
                    native_entries["export_flac"]=codec(prefix+"flac","flac",layout="NCT",sampleDomain="signed-unit",sampleRate=spec.sample_rate,
                        bitDepth=24,blockSize=profile["flac_block_size"],predictorOrder=profile["flac_predictor_order"])
                    if "voice_pitch_verification" in profile:
                        verification=deepcopy(profile["voice_pitch_verification"])
                        calibration=verification.get("calibration",{})
                        if calibration.get("independent") is not True or not calibration.get("revision") or not calibration.get("evidence") or not set(calibration["evidence"])<=actual.keys():
                            raise OwnedFault("unavailable_pitch_calibration","Voice pitch observation needs an independent pinned calibration in actual admitted evidence")
                        plan["measure_all_vocal_pitch"]=verification.pop("measureAllPerformances",False)
                        if type(plan["measure_all_vocal_pitch"]) is not bool:
                            raise OwnedFault("invalid_profile","Voice pitch observation mode must be an explicit boolean")
                        name=prefix+"observe-vocal-pitch"
                        codecs.append({"operation":name,"program":{**verification,"schema":"asterion.signal/1","numericPolicy":"strict-reference-v1",
                            "operation":"measure-vocal-pitch"},"kernel":"signal.program","max_input_bytes":maximum_input,
                            "contract":contract(name,["sampleRate","audio","pitch","voicing","units"],["measurement"])})
                        native_entries["pitch_observation"]=name
                    if "voice_pitch_correction" in profile:
                        from .voice_correction_native import correction_policy
                        if "pitch_observation" not in native_entries:
                            raise OwnedFault("unavailable_pitch_calibration","Targeted voice pitch correction needs calibrated sample verification")
                        edit=correction_policy(profile["voice_pitch_correction"],verification,extent[0])
                        native_entries["pitch_correct"]=signal(prefix+"correct-vocal-pitch","correct-vocal-pitch",
                            ["signal","sampleRate","startSample","endSample","targetHz"],**edit)
                        edit_operation="correct/voice-pitch/"+label
                        edit_defaults={"voiceSource":None,"startSample":0,"endSample":None,"targetHz":None}
                        edit_contract=contract(edit_operation,["instruction","revision","seed",*edit_defaults],
                            ["artifacts","objects","outputs","construction","state"],nullable=("voiceSource",))
                        edit_contract["inputs"]["voiceSource"].update(semantic_id="asterion:voice/retained-take",native_type="asterion:native-object-handle")
                        plans.append({**plan,"operation":edit_operation,"kind":"native-voice-correction","mode":"deterministic",
                            "entries":{key:native_entries[key] for key in ("pitch_correct","export","export_flac")},
                            "input_defaults":edit_defaults,"contract":edit_contract})
                        assembly.object("production/voice-pitch/"+label,"owned:production-interface",{
                            "title":"Correct a voiced interval","description":"Adjust pitch in one measured stable voiced region while preserving all samples outside it.",
                            "actions":{"produce":{"operation":edit_operation,"mode":"deterministic","selectedRetainedVocalTake":True}},
                            "actionLabels":{"produce":"Correct pitch"},"inputSlots":[],"nativeStateRetained":True,
                            "parameterControls":[{"id":"startSample","label":"Selection start sample","type":"integer","minimum":0,"default":0},
                                {"id":"endSample","label":"Selection end sample","type":"integer","minimum":1,"maximum":extent[0]},
                                {"id":"targetHz","label":"Target pitch (Hz)","type":"number",
                                    "minimum":edit["minimumFrequencyHz"],"maximum":edit["maximumFrequencyHz"]}],
                            "inputDefaults":{**edit_defaults,"instruction":"Local vocal pitch correction"}},role="executable.production")
                    if "voice_scoped_correction" in profile:
                        from .voice_correction_native import scoped_edit_policy
                        edit=scoped_edit_policy(profile["voice_scoped_correction"],extent[0])
                        edit_kernel=prefix+"splice-vocal-correction"
                        codecs.append({"operation":edit_kernel,"program":{**edit,"schema":"asterion.signal/1","numericPolicy":"strict-reference-v1",
                            "operation":"splice-vocal-correction"},"kernel":"signal.program","max_input_bytes":maximum_input,
                            "contract":contract(edit_kernel,["signal","candidateSignal","sampleRate","base","candidate","correctionKind","startSample","endSample"],
                                ["signal","sampleRate","performance","pronunciation","score","measurement"])})
                        edit_operation="correct/voice-selection/"+label
                        edit_defaults={"voiceSource":None,"revisionCandidate":None,"startSample":0,"endSample":None,"correctionKind":"pronunciation"}
                        edit_contract=contract(edit_operation,["instruction","revision","seed",*edit_defaults],
                            ["artifacts","objects","outputs","construction","state"],nullable=("voiceSource","revisionCandidate"))
                        for role in ("voiceSource","revisionCandidate"):
                            edit_contract["inputs"][role].update(semantic_id="asterion:voice/retained-take",native_type="asterion:native-object-handle")
                        plans.append({**plan,"operation":edit_operation,"kind":"native-voice-correction","mode":"deterministic",
                            "entries":{"splice_correct":edit_kernel,"export":native_entries["export"],"export_flac":native_entries["export_flac"]},
                            "input_defaults":edit_defaults,"contract":edit_contract})
                        # The signed native action has two independent retained
                        # take roles. Do not expose a one-selection button that
                        # cannot populate the second role; WP08 binds both.
                    if "pronunciation_observer" in profile:
                        from .voice_alignment_observer import observer_policy
                        observation=observer_policy(profile["pronunciation_observer"],actual)
                        text_decoder=codec(prefix+"alignment-original-transcript","text",kernel="media.decode",maximumBytes=observation["maximumTextBytes"])
                        operation_observe="observe/original-vocal-alignment/"+label
                        plans.append({**plan,"operation":operation_observe,"entries":{**native_entries,"transcript_decode":text_decoder},
                            "mode":"deterministic","input_defaults":{},"pronunciation_observer":observation,
                            "contract":contract(operation_observe,["audioResource","audioSha256","transcriptResource","transcriptSha256","transcriptSpan",
                                "locale","pronunciationContext","lexicalScope","sourceWork","seed"],
                                ["state","observation","fittedLexicalCandidate","failedUnits"],
                                nullable=("pronunciationContext","lexicalScope","sourceWork"))})
                    if "blind_voice_observer" in profile:
                        recognizer=profile["blind_voice_observer"]
                        if (not isinstance(recognizer,dict) or set(recognizer) not in ({"maximumAudioBytes"},{"maximumAudioBytes","minimumPhoneMargin"},
                                    {"maximumAudioBytes","minimumPhoneMargin","acousticPhoneModel"}) or
                                type(recognizer["maximumAudioBytes"]) is not int or
                                not 0<recognizer["maximumAudioBytes"]<=profile["maximum_source_bytes"] or
                                "minimumPhoneMargin" in recognizer and (type(recognizer["minimumPhoneMargin"]) not in (int,float) or
                                    not math.isfinite(recognizer["minimumPhoneMargin"]) or recognizer["minimumPhoneMargin"]<0)):
                            raise OwnedFault("invalid_profile","A blind native recognizer needs its exact bounded original-byte domain")
                        if "acousticPhoneModel" in recognizer:
                            from .voice_alignment_observer import fitted_acoustic_policy
                            fitted_acoustic_policy(recognizer["acousticPhoneModel"],actual,set(inventory))
                        blind_operation="observe/blind-voice-transcription/"+label
                        blind_contract=contract(blind_operation,["audioResource","audioSha256"],
                            ["state","transcript","phones","recognizer","alternatives","source","claimsIndependentAcceptance","requiresSeparatedEvaluator"],
                            nullable=("transcript","phones"))
                        blind_contract["outputs"]["transcript"].update(semantic_id="asterion:speech/acoustically-observed-transcript",
                            native_type="asterion:timed-speech-transcript")
                        plans.append({**plan,"operation":blind_operation,"entries":dict(native_entries),"input_defaults":{},
                            "mode":"deterministic","blind_voice_observer":recognizer,"contract":blind_contract})
                    if "vocal_identity_observer" in profile:
                        from .voice_identity_observer import observer_policy
                        similarity=observer_policy(profile["vocal_identity_observer"],actual,profile["maximum_source_bytes"])
                        identity_operation="observe/independent-vocal-similarity/"+label
                        identity_contract=contract(identity_operation,["calibration","authorizedEvidence","probe"],
                            ["comparison","calibrationRevision","evidence","probe","authorityChanged","listeningAcceptance"])
                        identity_contract["outputs"]["comparison"].update(semantic_id="asterion:voice/independent-vocal-evidence",
                            native_type="asterion:calibrated-vocal-comparison")
                        plans.append({**plan,"operation":identity_operation,"kind":"native-voice-identity-evidence",
                            "entries":{"source_decode":native_entries["source_decode"]},"input_defaults":{},
                            "mode":"deterministic","vocal_identity_observer":similarity,"contract":identity_contract})
            elif item.derivative=="E03":
                from .geometry_reference_native import reference_policy
                from .geometry_surface_native import surface_policy,surface_schema
                from .geometry_poisson_native import direct_depth_presets,poisson_policy,solid_schema
                from .geometry_skin_native import skin_policy
                plan["kind"]="native-editable-surface"
                from .spatial_retained_scene_native import SOURCE_OPERATION as retained_source,source_contract as retained_source_contract
                if not any(candidate["operation"]==retained_source for candidate in plans):
                    plans.append({**plan,"operation":retained_source,"kind":"native-retained-spatial-scene","entries":{},
                        "mode":"deterministic","input_defaults":{"object":None},"contract":retained_source_contract()})
                references=profile["references"]
                reference_extent=references["extent"]
                reference_count=math.prod([math.ceil(value/(2**len(spec.codec_widths))) for value in reference_extent])
                reference_acquisition=reference_policy(assets["reference_acquisition"])
                if not set(reference_acquisition["calibration"]["evidence"])<=actual.keys():
                    raise OwnedFault("unavailable_calibration","3D correspondence/camera calibration refers to unavailable authorized evidence")
                preparation=surface_policy(profile["surface_preparation"])
                solid=poisson_policy(profile["solid_reconstruction"])
                direct_depth=direct_depth_presets(profile.get("direct_depth_presets"),solid,actual.keys())
                if solid.get("requireExplicitDepthPartition") and solid.get("maximumClosedHeldoutFirstHitSigma") is not None:
                    controls.append({"id":"directDepthPreset","label":"Reconstruction source","type":"choice","default":"auto",
                        "options":[{"value":"auto","label":"From reference or direction"},
                            {"value":"selected-depth","label":"Reconstruct from selected depth captures"}]+
                            [{"value":key,"label":key} for key in direct_depth]})
                rig=skin_policy(profile["rig_acquisition"])
                depth_conditioning=profile["depth_conditioning"]
                depth_extent=depth_conditioning.get("extent") if isinstance(depth_conditioning,dict) else None
                if not isinstance(depth_extent,list) or len(depth_extent)!=2 or any(type(n) is not int or n<=0 for n in depth_extent) or math.prod(depth_extent)>solid["maximumDepthPixels"]:
                    raise OwnedFault("invalid_resource_profile","Actual depth perception requires its bounded acquired raster extent")
                depth_count=math.prod(math.ceil(n/(2**len(spec.codec_widths))) for n in depth_extent)
                plan.update(reference_profile=references,reference_context_count=reference_count,reference_acquisition=reference_acquisition,surface_preparation=preparation,
                    solid_reconstruction=solid,direct_depth_presets=direct_depth,
                    depth_conditioning=depth_conditioning,depth_context_count=depth_count,
                    rig_acquisition=rig,surface_limits=deepcopy(profile["surface_limits"]))
                native_entries["reference_decode"]=codec(prefix+"reference-image","image",kernel="media.decode",
                    conditioningExtent=[reference_extent[1],reference_extent[0]],conditioningChannels=spec.input_channels)
                native_entries["reference_fields"]=tensor(prefix+"reference-fields","geometry.reference-context",
                    {"media":[1,spec.input_channels,*reference_extent]},outputs=["context"])
                native_entries["structure"]=decoder(prefix+"surface",solid_schema(surface_schema(spatial_schema(profile["surface_limits"]),preparation,profile["surface_limits"]),solid),"native_structure",profile,
                    native_capacity+references["maximum_views"]*reference_count+solid["maximumSources"]*depth_count)
                native_entries["reference_observation"]=decoder(prefix+"reference-correspondence",{"type":"null"},"reference_observation",{**profile,"decode_policy":reference_acquisition["decode_policy"]},
                    native_capacity+references["maximum_views"]*reference_count,dynamic_schema="value_schema")
                native_entries["rig_construction"]=decoder(prefix+"rig-construction",{"type":"null"},"native_structure",profile,native_capacity,dynamic_schema="value_schema")
                if profile.get("texture") is not None:
                    from .geometry_native import texture_policy
                    texture=texture_policy(profile["texture"],spec,maximum_input)
                    plan["surface_texture"]=texture
                    native_entries["texture_material"]=tensor(prefix+"texture-material","geometry.material-context",
                        {"native":[1,native_capacity,spec.context_width],"material":[1,1,12]},outputs=["context"])
                    native_entries["texture_flow"]=flow(prefix+"texture-flow",texture,native_capacity+1,root="surface_texture")
                    native_entries["texture_codec"]=tensor(prefix+"texture-decode","codec.decode",
                        {"latent":texture["latent_shape"]},root="surface_texture",
                        output_extent=[texture["height"],texture["width"]],outputs=["media"])
                    controls.append({"id":"surfaceTexture","label":"Surface detail","type":"choice","default":"auto",
                        "options":[{"value":"auto","label":"Generate for new work only"},
                            {"value":"off","label":"Keep material factors"},{"value":"learned","label":"Require learned textures"}]})
                native_entries["export"]=codec(prefix+"glb","glb")
                native_entries["export_decode"]=codec(prefix+"inspect-glb","glb",kernel="media.decode")
                native_entries["depth_decode"]=codec(prefix+"original-depth","json",kernel="media.decode",maximumBytes=profile["maximum_source_bytes"])
                native_entries["depth_fields"]=tensor(prefix+"depth-fields","geometry.depth-context",{"media":[1,6,*depth_extent]},outputs=["context"])
                from .spatial_retained_scene_native import INPUT as absorption_scene, OBJECT as absorption_object, ROLE as absorption_role, slot as absorption_slot
                measured_absorption="produce/measured-transparent-material/"+label
                measured_defaults={absorption_scene:None,absorption_object:None,"nativeInputs":{"absorptionOriginals":[]}}
                measured_contract=contract(measured_absorption,["revision","seed",*measured_defaults],
                    ["artifacts","objects","outputs","construction","state"],nullable=(absorption_scene,absorption_object))
                measured_contract["inputs"][absorption_scene]["semantic_id"]=absorption_role
                plans.append({**base,"operation":measured_absorption,"kind":"native-measured-volume-absorption","output_title":"Measured transparent surface","entries":{},
                    "mode":"deterministic","input_defaults":measured_defaults,"contract":measured_contract,
                    "maximum_absorption_originals":max(3,solid["maximumSources"]),"max_input_bytes":profile["maximum_source_bytes"]})
                assembly.object("production/measured-transparent-material/"+label,"owned:production-interface",{
                    "title":"Measured transparent material",
                    "description":"Use a retained closed shell and actual transmission originals to recover editable native absorption.",
                    "actions":{"produce":{"operation":measured_absorption,"mode":"deterministic"}},
                    "actionLabels":{"produce":"Recover transparent material"},
                    "cooperationSlots":[{**absorption_slot(),"required":True}],"inputSlots":[{"id":"absorptionOriginals",
                        "label":"Original absorption calibrations","multiple":True,"required":True,
                        "acceptedMimeTypes":["application/json"],"extensions":[".json"],"maxBytes":profile["maximum_source_bytes"],
                        "nativeRoles":["absorptionOriginals"]}],
                    "parameterControls":[],"inputDefaults":measured_defaults,"hideInstruction":True,"nativeStateRetained":True},
                    role="executable.production")
                sheet_operation="produce/measured-portable-sheet/"+label
                sheet_defaults={absorption_scene:None,absorption_object:None,"nativeInputs":{"sheetOriginals":[]}}
                sheet_contract=contract(sheet_operation,["revision","seed",*sheet_defaults],
                    ["artifacts","objects","outputs","construction","state"],nullable=(absorption_scene,absorption_object))
                sheet_contract["inputs"][absorption_scene]["semantic_id"]=absorption_role
                plans.append({**base,"operation":sheet_operation,"kind":"native-measured-thin-sheet",
                    "output_title":"Measured portable thin sheet","entries":{},"mode":"deterministic",
                    "independent_native_mesh_view":True,
                    "input_defaults":sheet_defaults,"contract":sheet_contract,
                    "maximum_absorption_originals":min(32,max(3,solid["maximumSources"])),
                    "max_input_bytes":profile["maximum_source_bytes"]})
                assembly.object("production/measured-portable-sheet/"+label,"owned:production-interface",{
                    "title":"Measured portable thin sheet",
                    "description":"Recover an editable single-layer material from calibrated images over different solid backings. Native inspection and standard GLB.",
                    "actions":{"produce":{"operation":sheet_operation,"mode":"deterministic"}},
                    "actionLabels":{"produce":"Recover portable sheet"},
                    "cooperationSlots":[{**absorption_slot(),"required":True}],"inputSlots":[{"id":"sheetOriginals",
                        "label":"Original thin-sheet calibrations","multiple":True,"required":True,
                        "acceptedMimeTypes":["application/json"],"extensions":[".json"],"maxBytes":profile["maximum_source_bytes"],
                        "nativeRoles":["sheetOriginals"]}],
                    "parameterControls":[],"inputDefaults":sheet_defaults,"hideInstruction":True,"nativeStateRetained":True},
                    role="executable.production")
                conductor_operation="produce/measured-uv-conductor/"+label
                conductor_defaults={absorption_scene:None,absorption_object:None,"nativeInputs":{"conductorOriginals":[]}}
                conductor_contract=contract(conductor_operation,["revision","seed",*conductor_defaults],
                    ["artifacts","objects","outputs","construction","state"],nullable=(absorption_scene,absorption_object))
                conductor_contract["inputs"][absorption_scene]["semantic_id"]=absorption_role
                plans.append({**base,"operation":conductor_operation,"kind":"native-measured-uv-conductor",
                    "output_title":"Measured brushed material","entries":{},"mode":"deterministic",
                    "input_defaults":conductor_defaults,"contract":conductor_contract,
                    "maximum_absorption_originals":min(32,max(4,solid["maximumSources"])),
                    "max_input_bytes":profile["maximum_source_bytes"]})
                assembly.object("production/measured-uv-conductor/"+label,"owned:production-interface",{
                    "title":"Measured brushed material",
                    "description":"Recover both directional widths from independent metered originals and a retained metric UV coupon.",
                    "actions":{"produce":{"operation":conductor_operation,"mode":"deterministic"}},
                    "actionLabels":{"produce":"Recover brushed material"},
                    "cooperationSlots":[{**absorption_slot(),"required":True}],"inputSlots":[{"id":"conductorOriginals",
                        "label":"Original angular material calibrations","multiple":True,"required":True,
                        "acceptedMimeTypes":["application/json"],"extensions":[".json"],"maxBytes":profile["maximum_source_bytes"],
                        "nativeRoles":["conductorOriginals"]}],"parameterControls":[],"inputDefaults":conductor_defaults,
                    "hideInstruction":True,"nativeStateRetained":True},role="executable.production")
                affine_operation="produce/measured-varying-absorption/"+label
                affine_defaults={absorption_scene:None,absorption_object:None,"nativeInputs":{"affineAbsorptionOriginals":[]}}
                affine_contract=contract(affine_operation,["revision","seed",*affine_defaults],
                    ["artifacts","objects","outputs","construction","state"],nullable=(absorption_scene,absorption_object))
                affine_contract["inputs"][absorption_scene]["semantic_id"]=absorption_role
                plans.append({**base,"operation":affine_operation,"kind":"native-measured-affine-absorption",
                    "output_title":"Measured varying transparent material","entries":{},"mode":"deterministic",
                    "input_defaults":affine_defaults,"contract":affine_contract,
                    "maximum_absorption_originals":min(128,max(3,solid["maximumSources"])),
                    "max_input_bytes":profile["maximum_source_bytes"]})
                assembly.object("production/measured-varying-absorption/"+label,"owned:production-interface",{
                    "title":"Measured varying transparent material",
                    "description":"Fit how absorption changes through a closed material using original ray calibrations over different angles and offsets.",
                    "actions":{"produce":{"operation":affine_operation,"mode":"deterministic"}},
                    "actionLabels":{"produce":"Recover spatial absorption"},
                    "cooperationSlots":[{**absorption_slot(),"required":True}],"inputSlots":[{"id":"affineAbsorptionOriginals",
                        "label":"Original spatial transmission calibrations","multiple":True,"required":True,
                        "acceptedMimeTypes":["application/json"],"extensions":[".json"],"maxBytes":profile["maximum_source_bytes"],
                        "nativeRoles":["affineAbsorptionOriginals"]}],"parameterControls":[],"inputDefaults":affine_defaults,
                    "hideInstruction":True,"nativeStateRetained":True},role="executable.production")
                mirror_operation="produce/measured-ideal-mirror/"+label
                mirror_defaults={absorption_scene:None,absorption_object:None,"nativeInputs":{"mirrorOriginals":[]}}
                mirror_contract=contract(mirror_operation,["revision","seed",*mirror_defaults],
                    ["artifacts","objects","outputs","construction","state"],nullable=(absorption_scene,absorption_object))
                mirror_contract["inputs"][absorption_scene]["semantic_id"]=absorption_role
                plans.append({**base,"operation":mirror_operation,"kind":"native-measured-ideal-mirror",
                    "output_title":"Measured mirror","entries":{},"mode":"deterministic",
                    "input_defaults":mirror_defaults,"contract":mirror_contract,
                    "maximum_absorption_originals":min(64,max(3,solid["maximumSources"])),
                    "max_input_bytes":profile["maximum_source_bytes"]})
                assembly.object("production/measured-ideal-mirror/"+label,"owned:production-interface",{
                    "title":"Measured mirror",
                    "description":"Recover native mirror reflectance from calibrated original views of an actual retained metric mirror surface.",
                    "actions":{"produce":{"operation":mirror_operation,"mode":"deterministic"}},
                    "actionLabels":{"produce":"Recover measured mirror"},
                    "cooperationSlots":[{**absorption_slot(),"required":True}],"inputSlots":[{"id":"mirrorOriginals",
                        "label":"Original mirror calibration views","multiple":True,"required":True,
                        "acceptedMimeTypes":["application/json"],"extensions":[".json"],"maxBytes":profile["maximum_source_bytes"],
                        "nativeRoles":["mirrorOriginals"]}],"parameterControls":[],"inputDefaults":mirror_defaults,
                    "hideInstruction":True,"nativeStateRetained":True},role="executable.production")
                dielectric_operation="produce/measured-dielectric-slab/"+label
                dielectric_defaults={absorption_scene:None,absorption_object:None,"nativeInputs":{"dielectricSlabOriginals":[]}}
                dielectric_contract=contract(dielectric_operation,["revision","seed",*dielectric_defaults],
                    ["artifacts","objects","outputs","construction","state"])
                dielectric_contract["inputs"][absorption_scene]["semantic_id"]=absorption_role
                plans.append({**base,"operation":dielectric_operation,"kind":"native-measured-dielectric-slab",
                    "output_title":"Measured dielectric transmission","entries":{},"mode":"deterministic",
                    "input_defaults":dielectric_defaults,"contract":dielectric_contract,
                    "maximum_absorption_originals":min(64,max(3,solid["maximumSources"])),
                    "max_input_bytes":profile["maximum_source_bytes"]})
                assembly.object("production/measured-dielectric-slab/"+label,"owned:production-interface",{
                    "title":"Measured dielectric transmission",
                    "description":"Recover native angular transmission from separately calibrated original through-path radiometry.",
                    "actions":{"produce":{"operation":dielectric_operation,"mode":"deterministic"}},
                    "actionLabels":{"produce":"Recover measured dielectric"},
                    "cooperationSlots":[{**absorption_slot(),"required":True}],"inputSlots":[{"id":"dielectricSlabOriginals",
                        "label":"Original dielectric radiometry","multiple":True,"required":True,
                        "acceptedMimeTypes":["application/json"],"extensions":[".json"],"maxBytes":profile["maximum_source_bytes"],
                        "nativeRoles":["dielectricSlabOriginals"]}],"parameterControls":[],"inputDefaults":dielectric_defaults,
                    "hideInstruction":True,"nativeStateRetained":True},role="executable.production")
                scattering_operation="produce/measured-participating-medium/"+label
                scattering_defaults={absorption_scene:None,absorption_object:None,"nativeInputs":{"scatteringOriginals":[]}}
                scattering_contract=contract(scattering_operation,["revision","seed",*scattering_defaults],
                    ["artifacts","objects","outputs","construction","state"],nullable=(absorption_scene,absorption_object))
                scattering_contract["inputs"][absorption_scene]["semantic_id"]=absorption_role
                plans.append({**base,"operation":scattering_operation,"kind":"native-measured-participating-medium",
                    "output_title":"Measured scattering material","entries":{},"mode":"deterministic",
                    "input_defaults":scattering_defaults,"contract":scattering_contract,
                    "maximum_absorption_originals":min(64,max(3,solid["maximumSources"])),
                    "max_input_bytes":profile["maximum_source_bytes"]})
                assembly.object("production/measured-participating-medium/"+label,"owned:production-interface",{
                    "title":"Measured scattering material",
                    "description":"Recover actual camera in-scatter through the selected closed material using independent calibrated originals.",
                    "actions":{"produce":{"operation":scattering_operation,"mode":"deterministic"}},
                    "actionLabels":{"produce":"Recover measured scattering"},
                    "cooperationSlots":[{**absorption_slot(),"required":True}],"inputSlots":[{"id":"scatteringOriginals",
                        "label":"Original scattering radiometry","multiple":True,"required":True,
                        "acceptedMimeTypes":["application/json"],"extensions":[".json"],"maxBytes":profile["maximum_source_bytes"],
                        "nativeRoles":["scatteringOriginals"]}],"parameterControls":[],"inputDefaults":scattering_defaults,
                    "hideInstruction":True,"nativeStateRetained":True},role="executable.production")
                from .geometry_axis_assembly_native import enrolled_axis_assemblies
                axis_assembly="produce/axis-assembly/"+label
                axis_defaults={**base,"kind":"native-editable-axis-assembly",
                    "surface_preparation":preparation,"surface_limits":deepcopy(profile["surface_limits"]),
                    "entries":{key:native_entries[key] for key in ("export","export_decode")},"mode":"creative"}
                axis_outputs=["artifacts","objects","outputs","construction","state"]
                plans.append({**axis_defaults,"operation":axis_assembly,"input_defaults":{},
                    "contract":contract(axis_assembly,["revision","seed","assembly"],axis_outputs)})
                axis_presets=enrolled_axis_assemblies(profile.get("axis_assembly_presets"),profile["surface_limits"])
                plan["axis_assembly_producers"]=[axis_assembly]
                for preset_id,preset in axis_presets.items():
                    operation=axis_assembly+"/"+preset_id
                    controls_=[row[3] for row in preset["controls"]]
                    defaults_={c["id"]:c["default"] for c in controls_}
                    plans.append({**axis_defaults,"operation":operation,"axis_assembly_preset":preset,"input_defaults":defaults_,
                        "contract":contract(operation,["revision","seed",*defaults_],axis_outputs)})
                    plan["axis_assembly_producers"].append(operation)
                    assembly.object("production/axis-assembly/"+label+"/"+preset_id,"owned:production-interface",{
                        "title":preset["title"],"description":"Change dimensions, check actual clearances, and create separate editable 3D parts.",
                        "actions":{"produce":{"operation":operation,"mode":"creative"}},
                        "actionLabels":{"produce":"Build editable assembly"},"inputSlots":[],"parameterControls":controls_,
                        "inputDefaults":defaults_,"nativeStateRetained":True},role="executable.production")
                from .geometry_character_native import character_geometry_slots
                from .character_scene_cooperation import character_diffuse_view_slot
                inherited="produce/from-character/"+label
                character_defaults={"nativeCharacterScene":None,"nativeEditableCharacterScene":None,
                    "nativeCharacterElements":None,"nativeCharacterPortableView":None}
                plans.append({**base,"operation":inherited,"kind":"native-editable-character-surface",
                    "surface_preparation":preparation,"surface_limits":deepcopy(profile["surface_limits"]),
                    "entries":{key:native_entries[key] for key in ("export","export_decode")},
                    "mode":"creative","input_defaults":character_defaults,
                    "contract":contract(inherited,["revision","seed",*character_defaults],
                        ["artifacts","objects","outputs","construction","state"],nullable=character_defaults)})
                assembly.object("production/from-character/"+label,"owned:production-interface",{
                    "title":"Native Character scene","description":"Use a clipped Character's actual editable body, appearance and available rig.",
                    "actions":{"produce":{"operation":inherited,"mode":"creative"}},
                    "actionLabels":{"produce":"Open as an editable 3D scene"},"inputSlots":[],"hideInstruction":True,
                    "cooperationSlots":[*character_geometry_slots(),character_diffuse_view_slot()],"parameterControls":[],
                    "inputDefaults":character_defaults,"nativeStateRetained":True},role="executable.production")
                if profile.get("stereo_reconstruction") is not None:
                    from .geometry_stereo_native import stereo_enrollment
                    enrollment=stereo_enrollment(profile["stereo_reconstruction"],profile["maximum_source_bytes"],profile["surface_limits"])
                    fit=prefix+"calibrated-original-stereo"
                    codecs.append({"operation":fit,"program":{"schema":"asterion.codec/1","format":"stereo-surface","stereo":enrollment["policy"]},
                        "kernel":"media.decode","max_input_bytes":maximum_input,
                        "contract":contract(fit,["bytes","rightBytes","calibration","heldout","supportViews","registrationDepth"],
                            ["components","frame","lengthUnit","sourceSha256","supportSourceSha256","independentDepthObservation","rasterSampleSites","supportedMeshVertices","missesLeftOpen","displayAppearance","cameraCalibration"],
                            nullable=["heldout","displayAppearance","registrationDepth"])})
                    replay=prefix+"observe-reopened-calibrated-stereo"
                    codecs.append({"operation":replay,"program":{"schema":"asterion.codec/1","format":"stereo-depth-reopen",
                        "stereo":enrollment["policy"]},"kernel":"media.decode","max_input_bytes":maximum_input,
                        "contract":contract(replay,["decoded","authored","heldout"],
                            ["state","actualVisibleDepthCount","hitCount","maximumErrorSigma","heldoutUsedForFitting",
                             "reopenedGlbSha256","usedActualActiveScene","displayColorAccessorObserved","nativeDepthObservation"],
                            nullable=["heldout","maximumErrorSigma"])})
                    stereo="produce/calibrated-stereo/"+label
                    plans.append({**base,"operation":stereo,"kind":"native-editable-stereo-surface","stereo":enrollment,
                        "surface_preparation":preparation,"maximum_original_bytes_total":maximum_input,
                        "entries":{key:native_entries[key] for key in ("export","export_decode","depth_decode")}|{"stereo_fit":fit,"stereo_reopen":replay},
                        "mode":"creative","input_defaults":{"capture":next(iter(enrollment["collections"]))},
                        "contract":contract(stereo,["capture","revision","seed"],["artifacts","objects","outputs","construction","state"])})
                    options=[{"value":key,"label":key} for key in enrollment["collections"]]
                    assembly.object("production/calibrated-stereo/"+label,"owned:production-interface",{
                        "title":"Calibrated color reconstruction",
                        "description":"Build an editable visible surface from signed overlapping originals. Unknown regions stay open.",
                        "actions":{"produce":{"operation":stereo,"mode":"creative"}},
                        "actionLabels":{"produce":"Reconstruct from the selected color views"},"inputSlots":[],"hideInstruction":True,
                        "parameterControls":[{"id":"capture","label":"Original view collection","type":"choice","default":options[0]["value"],"options":options}],
                        "inputDefaults":{"capture":options[0]["value"]},"nativeStateRetained":True},role="executable.production")
                    plan["stereo_reconstruction_enabled"]=True
            elif item.derivative=="E07":
                from .document_continuation_native import document_limits, outline_schema
                from .document_exports import format_control as document_format_control
                controls.append(document_format_control())
                controls.append({"id":"documentAction","label":"Document task","type":"choice","default":"create",
                    "options":[{"value":"create","label":"Write a new document"},{"value":"revise-selected","label":"Revise the selected document"}]})
                continuation=document_limits(profile["document_continuation"])
                if continuation["maximum_passage_bytes"]>min(profile["document_bytes"],assets["semantic_limits"]["maximum_text_bytes"],
                        assets["revision_limits"]["maximum_result_bytes"]):
                    raise OwnedFault("invalid_resource_profile","Long-document passages exceed their actual decoder/parser/revision profile")
                if continuation["maximum_document_bytes"]*6+64>maximum_input:
                    raise OwnedFault("invalid_resource_profile","Whole conventional document export lacks its bounded literal input capacity")
                plan.update(kind="native-discourse-document",plan_capacity=profile["token_capacity"],
                    discourse_limits=assets["discourse_limits"],semantic_calibration=assets["semantic_calibration"],revision_limits=assets["revision_limits"],
                    semantic_limits=assets["semantic_limits"],semantic_parser_calibration=assets["semantic_parser_calibration"],
                    discourse_repair_limits=assets["discourse_repair_limits"],document_continuation=continuation)
                context_descriptor.update(input_name="captured_context",text_only=False,
                    contract=contract(context_entry,["captured_context"],["context","mask","tokenCount"]))
                memory=NarrativeMemory.from_record({"entities":{},"assertions":{},"events":{}})
                native_entries["plan"]=decoder(prefix+"plan",plan_schema(memory,**assets["discourse_limits"]),"planner",profile,context_capacity,dynamic_schema="value_schema")
                native_entries["plan_context"]=tensor(prefix+"plan-context","sequence.context",{"tokens":[1,profile["token_capacity"]],"native":context_shape,"native_mask":[1,1,1,context_capacity]},root="planner",outputs=["context","mask"])
                native_entries["document"]=decoder(prefix+"document",object_schema({"text":{"type":"string","minLength":1,"maxLength":profile["document_bytes"]}}),"",profile,context_capacity+profile["token_capacity"])
                native_entries["document_outline"]=decoder(prefix+"document-outline",outline_schema(continuation),"planner",profile,context_capacity,captured=True)
                if assets.get("synchronous_grammar") is not None:
                    from .grammar import admitted_grammar, tree_schema
                    grammar=admitted_grammar(assets["synchronous_grammar"],actual,maximum_document_bytes=profile["document_bytes"])
                    plan["synchronous_grammar"]=grammar
                    controls.append({"id":"realizationMode","label":"Linguistic realization","type":"choice","default":"learned",
                        "options":[{"value":"learned","label":"Learned realization"},{"value":"synchronous-grammar","label":"Acquired synchronous grammar"}]})
                    native_entries["grammar_tree"]=decoder(prefix+"semantic-grammar-tree",tree_schema(grammar,
                        maximum_label_bytes=assets["discourse_limits"]["maximum_text_bytes"]),"",profile,context_capacity+profile["token_capacity"])
                if assets.get("writing_language_profiles") is not None:
                    from .writing_language_native import admitted_writing_languages
                    languages=admitted_writing_languages(assets["writing_language_profiles"],actual,maximum_document_bytes=profile["document_bytes"],
                        maximum_label_bytes=assets["discourse_limits"]["maximum_text_bytes"])
                    language_directory={}
                    for locale,row in languages["profiles"].items():
                        grammar_object=morphology_object=None
                        key=sha256(locale.encode("utf-8")).hexdigest()[:20]
                        if row["grammar"] is not None:
                            standalone_grammar={k:v for k,v in row["grammar"].items() if k!="morphology"}
                            grammar_object=assembly.object("writing/grammar/"+label+"/"+key,"linguistics:synchronous-grammar",
                                {"locale":locale,"grammar":standalone_grammar,"treeSchema":row["treeSchema"]})
                        if row["morphology"] is not None:
                            morphology_object=assembly.object("writing/morphology/"+label+"/"+key,"linguistics:productive-morphology",
                                {"locale":locale,"morphology":row["morphology"]})
                        language_directory[locale]={"modelLanguage":row["modelLanguage"],"calibrationRevision":row["calibrationRevision"],
                            "grammarObject":grammar_object,"morphologyObject":morphology_object}
                    plan["writing_languages"]={"default":languages["default"],"profiles":language_directory}
                    if any(row["grammarObject"] for row in language_directory.values()):
                        native_entries["grammar_tree_locale"]=decoder(prefix+"locale-grammar-tree",{"type":"null"},"",profile,
                            context_capacity+profile["token_capacity"],dynamic_schema="value_schema")
                        if "grammar_tree" not in native_entries:
                            controls.append({"id":"realizationMode","label":"Linguistic realization","type":"choice","default":"learned",
                                "options":[{"value":"learned","label":"Learned realization"},{"value":"synchronous-grammar","label":"Acquired synchronous grammar"}]})
                    if any(row["morphologyObject"] for row in language_directory.values()):
                        morphology_operation="realize/morphology/"+label
                        morphology_contract=contract(morphology_operation,["locale","lemma","category","features"],
                            ["locale","forms","morphologyRevision","calibrationRevision","canonicalWrite"])
                        morphology_contract["outputs"]["forms"].update(semantic_id="asterion:linguistics/productive-inflections",
                            native_type="asterion:owned-morphological-alternatives")
                        plans.append({**plan,"operation":morphology_operation,"kind":"native-writing-morphology","mode":"deterministic",
                            "input_defaults":{},"contract":morphology_contract})
                native_entries["revision"]=decoder(prefix+"source-revision",{"type":"null"},"revision",{**profile,"decode_policy":"revision_policy"},
                    assets["revision_limits"]["context_capacity"],dynamic_schema="value_schema",captured=True)
                native_entries["semantic_parser"]=decoder(prefix+"duplex-semantics",{"type":"null"},"semantic_parser",{**profile,"decode_policy":"semantic_parser_policy"},
                    assets["semantic_limits"]["context_capacity"],dynamic_schema="value_schema",captured=True)
                native_entries["source_decode"]=codec(prefix+"source-document","text",kernel="media.decode")
                language_acquisition(plan,label,native_entries["source_decode"])
                if "factual_source_observation" in profile:
                    from .factual_source_native import factual_policy
                    factual=factual_policy(profile["factual_source_observation"],assets["semantic_limits"],actual)
                    factual_operation="interpret/factual-source/"+label
                    factual_contract=contract(factual_operation,["source","sourceSha256","locale","startScalar","endScalar","linguisticContext"],
                        ["schema","source","sourceSha256","locale","literalWindow","alternatives","complete","resolution","rejectedAlternatives",
                         "calibration","canonicalWrite","externalTruthAsserted"],nullable=("linguisticContext",))
                    factual_contract["inputs"]["source"].update(semantic_id="asterion:linguistics/pinned-factual-source",
                        native_type="asterion:native-resource-handle")
                    factual_contract["outputs"]["alternatives"].update(semantic_id="asterion:linguistics/attributed-source-readings",
                        native_type="asterion:factual-readings")
                    plans.append({**plan,"operation":factual_operation,"kind":"native-factual-source","mode":"deterministic",
                        "factual_source_observation":factual,"input_defaults":{"linguisticContext":{}},"contract":factual_contract})
                    if "factual_reconciliation" in profile:
                        from .factual_reconciliation_native import reconciliation_policy
                        reconciliation=reconciliation_policy(profile["factual_reconciliation"],factual)
                        operation_id="reconcile/factual-sources/"+label
                        reconciliation_contract=contract(operation_id,["sources","correspondences","proofHandles"],
                            ["schema","observed","assertions","compared","proofs","authorityChanged","inferredConclusions",
                             "correspondencesOwnerConfirmed","externalTruthAsserted"],nullable=("correspondences","proofHandles"))
                        reconciliation_contract["inputs"]["proofHandles"].update(semantic_id="asterion:linguistics/pinned-factual-proofs",
                            native_type="asterion:native-object-handles")
                        reconciliation_contract["outputs"]["compared"].update(semantic_id="asterion:linguistics/source-assertion-comparison",
                            native_type="asterion:factual-assertion-comparisons")
                        plans.append({**plan,"operation":operation_id,"kind":"native-factual-reconciliation","mode":"deterministic",
                            "factual_reconciliation":reconciliation,"factual_operation":factual_operation,
                            "input_defaults":{"correspondences":[],"proofHandles":[]},"contract":reconciliation_contract})
                        plan["factual_context_operation"]=operation_id
                elif "factual_reconciliation" in profile:
                    raise OwnedFault("invalid_profile","Factual reconciliation requires the exact source observation profile")
                native_entries["claim_tokens"]=prefix+"claim-tokens"
                entries.append({"operation":native_entries["claim_tokens"],"entry":"sequence.tokenize","tokenizer":tokenizer,
                    "token_capacity":profile["entailment_token_capacity"],"max_input_bytes":maximum_input,"input_name":"captured","text_only":False,
                    "contract":contract(native_entries["claim_tokens"],["captured"],["tokens","mask","tokenCount"])})
                native_entries["judge"]=tensor(prefix+"entailment","writing.entailment",{
                    "tokens":[1,profile["entailment_token_capacity"]],"native":[1,context_capacity+profile["token_capacity"],spec.context_width],
                    "native_mask":[1,1,1,context_capacity+profile["token_capacity"]]},outputs=["logits"])
                native_entries["export"]=codec(prefix+"text","txt",input_="text")
                native_entries["export_markdown"]=codec(prefix+"markdown","markdown",input_="text")
                document_text_bound=continuation["maximum_document_bytes"]+continuation["maximum_units"]*continuation["maximum_label_bytes"]
                native_entries["export_docx"]=codec(prefix+"docx","docx",input_="text",maximumTextBytes=document_text_bound,
                    maximumParagraphs=continuation["maximum_document_bytes"]+2*continuation["maximum_units"]+1,
                    maximumOutputBytes=document_text_bound*64+continuation["maximum_units"]*512+16384)
                reading_operation="interpret/retained-reading/"+label
                reading_defaults={key:defaults[key] for key in ("nativeInputs","originalText","nativeMemory","memoryHandle","memoryPointer",
                    "narrativePerspective","permittedAmbiguities","writingLocale","factualSources")}
                reading_defaults["interpretationFocus"]=""
                reading_contract=contract(reading_operation,list(reading_defaults),
                    ["status","interpretation","perspective","writingLanguage","literalIdentity","literalSha256","source","nativeMemoryRevision","canonicalWrite","executedRequestedOperation"],
                    nullable=("originalText","memoryHandle","narrativePerspective","interpretationFocus","writingLocale","factualSources"))
                reading_contract["outputs"]["interpretation"].update(semantic_id="asterion:linguistics/contextual-reading-alternatives",
                    native_type="asterion:grounded-duplex-interpretation")
                plans.append({**plan,"operation":reading_operation,"mode":"deterministic","reading_only":True,
                    "input_defaults":reading_defaults,"contract":reading_contract})
                options_operation="study/writing-plans/"+label
                option_defaults={key:defaults[key] for key in ("nativeInputs","originalText","nativeMemory","memoryHandle","memoryPointer",
                    "narrativePerspective","writingLocale","protectedAssertions","protectedSpans","revisionEditSpans","documentContext","factualSources")}
                option_defaults["instruction"]=""
                options_contract=contract(options_operation,list(option_defaults),
                    ["state","alternatives","trace","literalProductionPerformed","canonicalWrite"],nullable=tuple(option_defaults))
                options_contract["outputs"]["alternatives"].update(semantic_id="asterion:linguistics/grounded-writing-plan-options",
                    native_type="asterion:writing-plan-options")
                plans.append({**plan,"operation":options_operation,"mode":"deterministic","plans_only":True,
                    "input_defaults":option_defaults,"contract":options_contract})
                document_task_operation="produce/document-task/"+label
                plans.append({**plan,"operation":document_task_operation,"mode":"deterministic","continuation_protocol":"asterion.continuation/1","request_contract":plan["contract"],
                    "input_defaults":{},"request_defaults":defaults,
                    "contract":contract(document_task_operation,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                        ["protocol","status","phase","nativeState","continuation","retainedArtifacts"],nullable=["nativeState","continuation"])})
            elif item.derivative=="E08":
                from .perceptual_native import measurement_program
                recognition_calibration(plan,label)
                from .identity_band_native import identity_band_program
                band_json=codec(prefix+"reopen-identity-band-json","json",kernel="media.decode",maximumBytes=maximum_input)
                band_operation=prefix+"extract-identity-calibration-band"
                band_contract=contract(band_operation,["constructionSource","subject"],["record","state","canonicalWrite"])
                band_contract["inputs"]["constructionSource"].update(native_type="asterion:native-object-handle")
                assembly.program(band_operation,identity_band_program(assembly.namespace,assembly.operation(band_json),maximum_input),
                                 band_contract,dependencies=[assembly.operation(band_json)])
                native_entries["extract_joint_identity_band"]=band_operation
                if assets.get("joint_identity_calibration_pin") is not None:
                    from .recognition_calibration_native import joint_identity_prediction_program
                    joint_operation=prefix+"joint-identity-posterior"
                    joint_contract=contract(joint_operation,["slateSource","calibrationSource"],
                        ["state","posterior","calibration","reason","scope","canonicalWrite"],nullable=["posterior","reason","scope"])
                    for key in ("slateSource","calibrationSource"):
                        joint_contract["inputs"][key].update(native_type="asterion:native-object-handle")
                    assembly.program(joint_operation,joint_identity_prediction_program(assets["joint_identity_calibration_pin"]),joint_contract)
                    native_entries["joint_identity_posterior"]=joint_operation
                    calibrated_reading=prefix+"calibrate-retained-identification"
                    reading_contract=contract(calibrated_reading,["constructionSource","subject","calibrationSource"],
                        ["state","posterior","calibration","reason","scope","candidateCoverageComplete","canonicalWrite"],
                        nullable=["posterior","reason","scope","candidateCoverageComplete"])
                    for key in ("constructionSource","calibrationSource"):
                        reading_contract["inputs"][key].update(native_type="asterion:native-object-handle")
                    reading_contract["outputs"]["posterior"].update(semantic_id="asterion:recognition/joint-identity-posterior")
                    assembly.program(calibrated_reading,identity_band_program(assembly.namespace,assembly.operation(band_json),maximum_input,
                        calibration_pin=assets["joint_identity_calibration_pin"]),reading_contract,
                        dependencies=[assembly.operation(band_json)])
                    native_entries["calibrate_retained_identification"]=calibrated_reading
                if assets.get("pregraph_identity_fit_policy") is not None:
                    from .pregraph_identity_fit_native import pregraph_fit_program
                    pregraph_fit=prefix+"fit-reviewed-pregraph-identity-group"
                    fit_contract=contract(pregraph_fit,["reviewedCases"],
                        ["state","revision","calibration","reason","canonicalWrite","promoted"],
                        nullable=["revision","calibration","reason"])
                    fit_contract["inputs"]["reviewedCases"].update(native_type="asterion:native-object-handles")
                    assembly.program(pregraph_fit,pregraph_fit_program(assets["pregraph_identity_fit_policy"]),fit_contract)
                    native_entries["fit_reviewed_pregraph_identity_group"]=pregraph_fit
                if assets.get("pregraph_identity_fit_pin") is not None:
                    from .pregraph_identity_fit_native import pregraph_score_program
                    pregraph_score=prefix+"score-retained-pregraph-identity-group"
                    score_contract=contract(pregraph_score,["constructionSource","subject","candidate","pageOrdinal","calibrationSource"],
                        ["state","reason","fitRevision","logLikelihoodRatio","logRatioLowerBound","logRatioUpperBound","canonicalWrite",
                         "exclusionAuthority","posteriorAsserted","identityAsserted","independentGeneralizationAsserted","candidate","subject"],
                        nullable=["reason","logLikelihoodRatio","logRatioLowerBound","logRatioUpperBound"])
                    for key in ("constructionSource","calibrationSource"):
                        score_contract["inputs"][key].update(native_type="asterion:native-object-handle")
                    score_contract["outputs"]["logLikelihoodRatio"].update(semantic_id="asterion:recognition/joint-candidate-conditioned-log-likelihood-ratio")
                    assembly.program(pregraph_score,pregraph_score_program(assembly.namespace,assembly.operation(band_json),maximum_input,
                        assets["pregraph_identity_fit_pin"]),score_contract,dependencies=[assembly.operation(band_json)])
                    native_entries["score_retained_pregraph_identity_group"]=pregraph_score
                measurement_operation=prefix+"source-measurements"
                assembly.program(measurement_operation,measurement_program(assets["measurement_policy"],maximum_source_bytes=maximum_input),
                    contract(measurement_operation,["pixels","masks","maskShape","landmarks","source"],
                        ["measurements","catalog","summary","calibration","canonicalWrite"]))
                native_entries["measurements"]=measurement_operation
                native_entries["recognition_page_encode"]=codec(prefix+"recognition-evidence-page","json",maximumBytes=maximum_input)
                plan.update(kind="native-perception",instances=spec.instances,context_capacity=context_capacity,
                    extent=list(profile["extent"]),source_conditioning_channels=spec.input_channels,
                    maximum_source_pixels=assets["measurement_policy"]["maximum_pixels"],maximum_source_bytes=maximum_input,
                    default_taxonomy=default_taxonomy,
                    observation_limits=assets["observation_limits"],mask_calibration=assets["mask_calibration"],
                    measurement_policy=assets["measurement_policy"],knownness_calibration=assets["knownness_calibration"],
                    partition_calibration=assets["partition_calibration"],
                    observation_repair_limits=assets["observation_repair_limits"],
                    observation_calibration=assets["observation_calibration"],identity_calibration=assets["identity_calibration"],
                    candidate_page_size=profile["candidate_page_size"],maximum_candidate_pages=profile["maximum_candidate_pages"],
                    graph_work_per_candidate=profile["graph_work_per_candidate"],graph_frontier_states=profile["graph_frontier_states"])
                context_descriptor.update(input_name="captured_context",text_only=False,
                    contract=contract(context_entry,["captured_context"],["context","mask","tokenCount"]))
                native_entries["default_taxonomy"] = default_operation
                native_entries["source_decode"]=codec(prefix+"source-image","image",kernel="media.decode")
                native_entries["perception_decode"]=codec(prefix+"perception-image","image",kernel="media.decode",
                    conditioningExtent=list(reversed(profile["extent"])), conditioningChannels=spec.input_channels)
                native_entries["perception"]=tensor(prefix+"perception","perception",{"image":[1,spec.input_channels,*profile["extent"]],"native":context_shape},
                    outputs=["class_logits","mask_logits","boxes","landmarks","knownness","variance","features","relative_inverse_depth","depth_variance"])
                native_entries["evidence_context"]=tensor(prefix+"evidence-context","perception.context",
                    {"features":[1,spec.instances,spec.width],"native":[1,native_capacity,spec.context_width]},outputs=["context"])
                native_entries["interpret"]=decoder(prefix+"native-evidence",{"type":"null"},"knowledge",profile,
                    native_capacity+spec.instances,dynamic_schema="value_schema")
                # Separate future signed frame producer; preserve the
                # original-image Recognition task and its calibration.
                # Explicit source limits use the owner's live resource
                # grant, rather than inheriting a still-image byte ceiling.
                if spec.input_channels==4:
                    frame_operation="observe/video-frame/"+label
                    frame_contract=contract(frame_operation,["nativeInputs","frame","resourceLimits","instruction","regionMeasurement"],
                        ["state","source","frameWitness","projectionCoordinates","rawPerception","measuredRegions","calibration",
                         "semanticSceneAcceptance","wholeVideoClassification","identityClaim","canonicalWrite"],nullable=["regionMeasurement","measuredRegions"])
                    frame_contract["inputs"]["nativeInputs"].update(semantic_id="asterion:recognition/original-video-evidence",native_type="native:record")
                    frame_contract["outputs"]["frameWitness"].update(semantic_id="asterion:recognition/authenticated-video-frame",native_type="native:record")
                    plans.append({**plan,"operation":frame_operation,"kind":"native-video-frame-perception","mode":"deterministic",
                        "entries":{"context":context_entry,"perception":native_entries["perception"]},
                        "input_defaults":{"regionMeasurement":None},"contract":frame_contract})
            else:
                # The native inference code is part of the E09 file itself;
                # authorized host construction/acquisition supplies filesystem
                # and authority effects after independent provider validation.
                context_descriptor.update(input_name="captured_context",text_only=False,
                    contract=contract(context_entry,["captured_context"],["context","mask","tokenCount"]))
                from .closure_native import file_candidate_schema
                observation_profiles=profile["observation_profiles"]
                if set(observation_profiles)!={"image","audio","video","geometry","text"}:
                    raise OwnedFault("unacquired_observation", "File Creator requires its actual acquired raw-source paths for every prescribed medium")
                geometry_decode=codec(prefix+"source-geometry","glb",kernel="media.decode")
                for modality in ("image","audio","video","geometry","text"):
                    selected=observation_profiles[modality]
                    observation_entries={"context":context_entry}
                    observation_plan={**plan,"operation":"observe/"+modality+"/"+label,"kind":"native-source-observation","modality":modality,
                        "mode":"deterministic","input_defaults":{"deterministic":True,"track":None,"schedule":None,"embeddedImage":None},
                        "maximum_source_bytes":selected["maximum_source_bytes"],"calibration":assets["observation_calibration"][modality],
                        "context_width":spec.context_width,"context_shape":context_shape}
                    format_={"image":"image","audio":"audio","video":"video","geometry":"glb","text":"text"}[modality]
                    if modality=="text":
                        # Still enroll the literal-only reader used by the
                        # separate linguistic reconstruction provider.
                        codec(prefix+"source-text","text",kernel="media.decode",**selected["decode_limits"])
                        observation_entries["decode"]=codec(prefix+"source-text-original","text-original",kernel="media.decode",**selected["decode_limits"])
                        observation_plan["verified_original_text_mime"]=True
                    else:
                        observation_entries["decode"]=geometry_decode if modality=="geometry" else codec(prefix+"source-"+modality,format_,kernel="media.decode",**selected["decode_limits"])
                    if modality in ("image","audio","video"):
                        extent=selected["source_extent"]
                        dimensions={"image":2,"audio":1,"video":3}[modality]
                        channels=spec.source_audio_channels if modality=="audio" else spec.input_channels
                        if len(extent)!=dimensions+1 or extent[0]!=channels or modality!="audio" and channels!=4:
                            raise OwnedFault("incompatible_observation", "Raw media windows must match the actual acquired channel/spatial topology")
                        feature_count=math.prod((value+(1<<len(spec.codec_widths))-1)//(1<<len(spec.codec_widths)) for value in extent[1:])
                        observation_entries["features"]=tensor(prefix+modality+"-source-features","creator.source."+modality,{"media":[1,*extent]},outputs=["context"])
                        observation_plan.update(source_extent=extent,maximum_windows=selected["maximum_windows"],feature_count=feature_count,
                            decoder_context_capacity=context_capacity+feature_count)
                        if modality=="image":
                            observation_entries["geometry_decode"]=geometry_decode
                            # Retain the enrolled source decoder ceiling when present;
                            # otherwise use the complete observation window frontier.
                            observation_plan["maximum_source_pixels"]=selected["decode_limits"].get("maximumPixels",
                                selected["maximum_windows"]*extent[1]*extent[2])
                        elif modality=="audio":
                            observation_plan["audio_source_limits"]={name:selected["decode_limits"][name]
                                for name in ("maximumFrames","maximumChannels","maximumPacketFrames")}
                            for name in ("maximumPacketBytes","maximumMetadataBytes"):
                                if name in selected["decode_limits"]:
                                    observation_plan["audio_source_limits"][name]=selected["decode_limits"][name]
                        elif modality=="video":
                            observation_plan["video_source_limits"]={name:selected["decode_limits"][name]
                                for name in ("maximumFrames","maximumPixels","maximumFramePixels","maximumMetadataBytes","maximumEncodedFrameBytes")}
                    elif modality=="geometry":
                        from .preparation_native import spatial_patch_policy,spatial_motion_policy,geometry_event_policy,geometry_view_policy,geometry_surface_policy,geometry_texture_policy
                        if "geometry_patch" in selected:
                            observation_plan["geometry_patch"]=spatial_patch_policy(selected["geometry_patch"])
                        if "spatial_motion" in selected:
                            observation_plan["spatial_motion"]=spatial_motion_policy(selected["spatial_motion"])
                        if "geometry_events" in selected:
                            observation_plan["geometry_events"]=geometry_event_policy(selected["geometry_events"])
                        if "geometry_views" in selected:
                            observation_plan["geometry_views"]=geometry_view_policy(selected["geometry_views"])
                        if "geometry_surface" in selected:
                            observation_plan["geometry_surface"]=geometry_surface_policy(selected["geometry_surface"])
                        if "geometry_texture" in selected:
                            observation_plan["geometry_texture"]=geometry_texture_policy(selected["geometry_texture"])
                        construction_profile=selected["construction_profile"]
                        nodes,labels=construction_profile["nodes"],construction_profile["label_tokens"]
                        observation_plan.update(construction_profile=construction_profile,decoder_context_capacity=context_capacity+nodes)
                        observation_entries["construction_labels"]=prefix+"observed-geometry-labels"
                        entries.append({"operation":observation_entries["construction_labels"],"entry":"sequence.tokenize","tokenizer":tokenizer,
                            "token_capacity":labels,"max_input_bytes":maximum_input,"input_name":"captured","text_only":False,
                            "contract":contract(observation_entries["construction_labels"],["captured"],["tokens","mask","tokenCount"])})
                        observation_entries["construction_fields"]=tensor(prefix+"observed-geometry-fields","native.construction",
                            {"labels":[1,nodes,labels],"fields":[1,nodes,16],"adjacency":[1,nodes,nodes],"valid":[1,nodes]},outputs=["context","mask"])
                        observation_entries["texture_observe"]="observe/image/"+label
                    else:observation_plan["decoder_context_capacity"]=context_capacity
                    observation_entries["observe"]=decoder(prefix+modality+"-source-interpretation",file_candidate_schema("E09",**profile["candidate_limits"]),
                        "observation",profile,observation_plan["decoder_context_capacity"],captured=modality=="text")
                    observation_plan.update(entries=observation_entries,contract=contract(observation_plan["operation"],
                        ["resource","objective","evidence","seed","revision","deterministic","track","schedule","embeddedImage"],
                        ["observations","source","sourceRevision","state","sourceBytesPreserved","completeSourceCoverage","canonicalWrite","receiverAdaptation"],
                        nullable=("deterministic","track","schedule","embeddedImage")))
                    plans.append(observation_plan)
                from ..knowledge_vocal_acquisition import acquisition_policy as vocal_policy, acquisition_contract as vocal_contract
                language_acquisition(plan,label,prefix+"source-text")
                gesture_acquisition(plan,label,prefix+"source-audio")
                recognition_calibration(plan,label)
                portrait_research_calibration(plan,label)
                vocal = vocal_policy(assets["vocal_identity_acquisition"])
                if not set(vocal["calibration"]["evidence"]) <= set(item.evidence_roots):
                    raise OwnedFault("permission_denied", "Vocal fitting calibration is outside the actual E09 acquisition evidence")
                vocal_entries = {
                    "decode":prefix+"source-audio",
                    "resample":signal(prefix+"vocal-resample", "resample", ["signal","sourceRate","sampleRate"], support=vocal["resampleSupport"]),
                    "encode":codec(prefix+"vocal-recording", "wav", layout="NCT", sampleDomain="signed-unit", sampleRate=vocal["sampleRate"], bitDepth=24),
                }
                if "nasalBranchAcquisition" in vocal:
                    vocal_entries["nasal_decode"]=codec(prefix+"original-vocal-probe","json",kernel="media.decode",
                        maximumBytes=vocal["nasalBranchAcquisition"]["maximumSourceBytes"])
                plans.append({**plan,"operation":"acquire/vocal-identity/"+label,"kind":"native-vocal-acquisition",
                    "entries":vocal_entries,"vocal_policy":vocal,"profile_object":assembly.identity("asterion.profile"),
                    "mode":"deterministic","input_defaults":{},"contract":vocal_contract()})
                from .knowledge_reconstruction_native import reconstruction_contract, reconstruction_policy
                from ..knowledge_character_metric_surface import install_creator_metric_surface,install_creator_standalone_clothing
                character_metric=install_creator_metric_surface(assembly,prefix,assets.get("character_metric_acquisition"),
                    set(item.evidence_roots))
                standalone_clothing=install_creator_standalone_clothing(assembly,prefix,assets.get("character_standalone_clothing"),
                    set(item.evidence_roots))
                if standalone_clothing:
                    assembly.data.setdefault("characterStandaloneClothingOperations",{})[label]=standalone_clothing
                    # The existing exact Character-original registry is the
                    # native acquisition handoff, including semantic originals.
                    # Reuse it for these already enrolled garment sources
                    # rather than inventing another authority or I/O route.
                    originals=assembly.data.setdefault("characterMetricOriginalInputs",{})
                    for identity,scopes in standalone_clothing.items():
                        rows=originals.setdefault(identity,[])
                        for scope in scopes.values():
                            for original in scope["roster"]:
                                if original not in rows:
                                    rows.append(original)
                if character_metric:
                    assembly.data.setdefault("characterMetricAcquisitionScopes",{})[label]={
                        identity:list(scopes) for identity,scopes in character_metric.items()}
                    originals=assembly.data.setdefault("characterMetricOriginalInputs",{})
                    for identity,scopes in character_metric.items():
                        rows=originals.setdefault(identity,[])
                        for scope in scopes.values():
                            for original in scope["roster"]:
                                if original not in rows:
                                    rows.append(original)
                plans.append({**plan,"operation":"reconstruct/native/K01/"+label,"kind":"native-character-reconstruction",
                    "derivative":"K01","entries":{"vocal":"acquire/vocal-identity/"+label},"vocal_policy":vocal,
                    "character_metric":character_metric,"character_standalone_clothing":standalone_clothing,
                    "mode":"deterministic","input_defaults":{},"contract":reconstruction_contract("K01")})
                theme_resource=assets["knowledge_reconstruction"].get("K03",{})
                if not theme_resource:
                    # Reuse the already enrolled source/work capacities only,
                    # not a Style accuracy target or its calibration.
                    theme_resource={key:assets["knowledge_reconstruction"]["K04"][key]
                        for key in ("maximumSources","maximumObservations","maximumSystems")}
                theme_reconstruction=reconstruction_policy(theme_resource,"K03")
                plans.append({**plan,"operation":"reconstruct/native/K03/"+label,"kind":"native-knowledge-reconstruction",
                    "derivative":"K03","entries":{},"reconstruction_policy":theme_reconstruction,
                    "mode":"deterministic","input_defaults":{},"contract":reconstruction_contract("K03")})
                for derivative in ("K04","K05","K06"):
                    reconstruction=reconstruction_policy(assets["knowledge_reconstruction"][derivative],derivative)
                    if not set(reconstruction["calibration"]["evidence"]) <= set(item.evidence_roots):
                        raise OwnedFault("permission_denied","Native Knowledge reconstruction calibration is outside actual acquired evidence")
                    reconstruction_entries=({"audio_decode":prefix+"source-audio"} if derivative=="K05" else
                        {"image_decode":prefix+"source-image","geometry_decode":geometry_decode} if derivative=="K04" else
                        {"geometry_decode":geometry_decode,"json_decode":codec(prefix+"motion-original-json","json",
                            kernel="media.decode",maximumBytes=reconstruction["maximumNativeSourceBytes"])})
                    motion_video_limits={}
                    if derivative=="K06":
                        from .animation_loop_observation_native import CODEC_LIMITS as MOTION_VIDEO_CODEC_LIMITS
                        contracted_video=observation_profiles["video"]["decode_limits"]
                        if any(type(contracted_video.get(key)) is not int or contracted_video[key]<=0 for key in MOTION_VIDEO_CODEC_LIMITS):
                            raise OwnedFault("invalid_motion_acquisition","Original Motion region measurements need actual bounded presentation decoding")
                        motion_video_limits={key:contracted_video[key] for key in MOTION_VIDEO_CODEC_LIMITS}
                        video_regions=prefix+"motion-original-video-regions"
                        codecs.append({"operation":video_regions,"kernel":"media.decode","max_input_bytes":maximum_input,
                            "program":{"schema":"asterion.codec/1","format":"video","input":"bytes",
                                **motion_video_limits,
                                "motionObservation":{key:reconstruction[key] for key in ("maximumObservations","maximumPixelsPerObservation")}},
                            "contract":contract(video_regions,["bytes","track","schedule","regions"],
                                ["rows","width","height","sourceSha256","originalFrameCount","completeOriginalClockObserved","originalSourcePreserved"],
                                nullable=("track","schedule"))})
                        reconstruction_entries["video_decode"]=video_regions
                        observer_operation=prefix+"motion-original-path-observations"
                        observer_program={"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1",
                            **reconstruction["observationNumerics"],"operation":"observe-path"}
                        codecs.append({"operation":observer_operation,"kernel":"mechanics.program","program":observer_program,
                            "contract":contract(observer_operation,["previous","current","time","dt","clock","trajectory","controlReceipts"],["observations"])})
                        reconstruction_entries["motion_observe"]=observer_operation
                    if derivative=="K05":
                        reconstruction_entries["vocal"]="acquire/vocal-identity/"+label
                    plans.append({**plan,"operation":"reconstruct/native/"+derivative+"/"+label,"kind":"native-knowledge-reconstruction",
                        "derivative":derivative,"entries":reconstruction_entries,"reconstruction_policy":reconstruction,
                        **({"vocal_policy":vocal} if derivative=="K05" else {}),
                        **({"motion_video_limits":motion_video_limits} if derivative=="K06" else {}),
                        "mode":"deterministic","input_defaults":{},"contract":reconstruction_contract(derivative)})
                for derivative in (f"K{i:02}" for i in range(1,8)):
                    name=prefix+derivative+"-construction"
                    decoder(name,native_candidate_schema(derivative,**profile["candidate_limits"]),"program",profile,context_capacity,captured=True)
                    plans.append({**plan,"operation":"construct/"+derivative+"/"+label,"kind":"native-file-construction","derivative":derivative,
                        "entries":{"construction":name},"mode":"deterministic",
                        "contract":contract("construct/"+derivative,["evidence","objective","seed"],["nativeCandidate","derivative","evidence","state","sourceRevision","canonicalWrite","acquisitionPerformed"])})
                from .closure_native import DERIVATIVES, file_candidate_schema
                motion_study_profile=assets["knowledge_reconstruction"]["K06"]
                motion_study_limits={
                    "maximumStudyFrames":motion_study_profile["maximumObservations"],
                    "maximumStudyPixels":motion_study_profile["maximumPixelsPerObservation"],
                    "maximumStudyEncodedBytes":motion_study_profile["maximumNativeSourceBytes"],
                    "maximumStudies":motion_study_profile["maximumSources"],
                }
                motion_study=codec(prefix+"owned-original-motion-study","apng",
                    layout="independently-registered-planar-rotation-study",plays=0,
                    **{label:bound for label,bound in motion_study_limits.items() if label!="maximumStudies"})
                for derivative in DERIVATIVES:
                    architecture_name = prefix + derivative + "-architecture-proposal"
                    decoder(architecture_name,file_candidate_schema(derivative,**profile["candidate_limits"]),"program",profile,context_capacity,captured=True)
                    architecture_operation = "construct/architecture/" + derivative + "/" + label
                    plans.append({**plan,"operation":architecture_operation,"kind":"native-architecture-synthesis","derivative":derivative,
                        "entries":{"architecture":architecture_name},"mode":"deterministic","input_defaults":{"deterministic":True},
                        "architecture_limits":profile["architecture_limits"],
                        "contract":contract(architecture_operation,["evidence","objective","seed","revision","deterministic"],
                            ["architectureProposal","derivative","sourceRevision","state","canonicalWrite","acquisitionPerformed","requiredVerification"],nullable=("deterministic",))})
                    if derivative in ("E01","E02"):
                        from .synthesis_native import artwork_corpus_template
                        artwork_template=artwork_corpus_template(profile,tokenizer,derivative)
                        if artwork_template is not None:
                            artwork_operation=architecture_operation+"/artwork-corpus"
                            plans.append({**plan,"operation":artwork_operation,"kind":"native-architecture-synthesis","derivative":derivative,
                                "entries":{},"mode":"deterministic","input_defaults":{"deterministic":True},
                                "architecture_limits":profile["architecture_limits"],"artwork_corpus_template":artwork_template,
                                "contract":contract(artwork_operation,["evidence","objective","seed","revision","deterministic"],
                                    ["architectureProposal","derivative","sourceRevision","state","canonicalWrite","acquisitionPerformed","requiredVerification"],nullable=("deterministic",))})
                    if derivative=="E03":
                        from .synthesis_native import geometry_corpus_template
                        geometry_template=geometry_corpus_template(profile,tokenizer)
                        if geometry_template is not None:
                            geometry_operation=architecture_operation+"/geometry-corpus"
                            plans.append({**plan,"operation":geometry_operation,"kind":"native-architecture-synthesis","derivative":"E03",
                                "entries":{},"mode":"deterministic","input_defaults":{"deterministic":True},
                                "architecture_limits":profile["architecture_limits"],"geometry_corpus_template":geometry_template,
                                "contract":contract(geometry_operation,["evidence","objective","seed","revision","deterministic"],
                                    ["architectureProposal","derivative","sourceRevision","state","canonicalWrite","acquisitionPerformed","requiredVerification"],nullable=("deterministic",))})
                    name = prefix + derivative + "-neutral-construction"
                    decoder(name,file_candidate_schema(derivative,**profile["candidate_limits"]),"program",profile,context_capacity,captured=True)
                    operation = "construct/file/" + derivative + "/" + label
                    plans.append({**plan,"operation":operation,"kind":"native-neutral-file","derivative":derivative,
                        "entries":{"construction":name,**({"motion_study":motion_study} if derivative=="K06" else {})},
                        **({"motion_study_limits":motion_study_limits} if derivative=="K06" else {}),
                        "mode":"deterministic","input_defaults":{"deterministic":True,"acquiredAssets":{},"acquiredGraphs":{},"mediaAssets":{},"fittedKnowledge":{},"reconstruction":{},"retainedVocalKnowledge":{},"inductionCheckpoints":{}},
                        "mechanism_max_input_bytes":profile["maximum_constructed_input_bytes"],
                        "contract":contract(operation,["evidence","objective","seed","revision","deterministic","acquiredAssets","acquiredGraphs","mediaAssets","fittedKnowledge","reconstruction","retainedVocalKnowledge","inductionCheckpoints"],
                            ["nativeCandidate","derivative","sourceRevision","state","canonicalWrite","acquisitionPerformed"],nullable=("deterministic","acquiredAssets","acquiredGraphs","mediaAssets","fittedKnowledge","reconstruction","retainedVocalKnowledge","inductionCheckpoints"))})
                plan=None
            if plan is not None:
                plans.append(plan)
                if item.derivative=="E05":
                    remix_operation="correct/stem-level/"+label
                    remix_defaults={"mixSource":None,"stemLevel":1.0}
                    remix_contract=contract(remix_operation,["instruction","revision","seed",*remix_defaults],
                        ["artifacts","objects","outputs","construction","state"],nullable=("mixSource",))
                    remix_contract["inputs"]["mixSource"].update(semantic_id="asterion:sound/retained-stem",native_type="asterion:native-object-handle")
                    plans.append({**plan,"operation":remix_operation,"native_stem_correction":True,"mode":"deterministic",
                        "input_defaults":remix_defaults,"contract":remix_contract})
                    assembly.object("production/stem-level/"+label,"owned:production-interface",{
                        "title":"Stem level correction","description":"Select an isolated stem, then adjust its level without regenerating the performance.",
                        "actions":{"produce":{"operation":remix_operation,"mode":"deterministic","selectedRetainedSoundStem":True}},
                        "actionLabels":{"produce":"Adjust selected stem"},"inputSlots":[],"nativeStateRetained":True,
                        "parameterControls":[{"id":"stemLevel","label":"Level multiplier","type":"number","minimum":0.0,"maximum":4.0,"default":1.0}],
                        "inputDefaults":{**remix_defaults,"instruction":"Stem level correction"}},role="executable.production")
                    event_operation="correct/score-event-level/"+label
                    event_defaults={"mixSource":None,"eventId":None,"eventLevel":1.0}
                    event_contract=contract(event_operation,["instruction","revision","seed",*event_defaults],
                        ["artifacts","objects","outputs","construction","state"],nullable=("mixSource","eventId"))
                    event_contract["inputs"]["mixSource"].update(semantic_id="asterion:sound/retained-take",native_type="asterion:native-object-handle")
                    plans.append({**plan,"operation":event_operation,"native_stem_correction":"event","mode":"deterministic",
                        "input_defaults":event_defaults,"contract":event_contract})
                    assembly.object("production/score-event-level/"+label,"owned:production-interface",{
                        "title":"Score event correction","description":"Adjust a selected event's amplitude, recreating only its affected source before remixing.",
                        "actions":{"produce":{"operation":event_operation,"mode":"deterministic","selectedRetainedSoundEvent":True}},
                        "actionLabels":{"produce":"Adjust selected score event"},"inputSlots":[],"nativeStateRetained":True,
                        "parameterControls":[{"id":"eventLevel","label":"Event level multiplier","type":"number","minimum":0.0,"maximum":4.0,"default":1.0}],
                        "inputDefaults":{**event_defaults,"instruction":"Score event correction"}},role="executable.production")
                    region_operation="correct/sound-region/"+label
                    region_defaults={"mixSource":None,"revisionCandidate":None,"startSample":0,"endSample":None,"fadeSamples":min(64,spec.sample_rate)}
                    region_contract=contract(region_operation,["instruction","revision","seed",*region_defaults],
                        ["artifacts","objects","outputs","construction","state"],nullable=("mixSource","revisionCandidate","endSample"))
                    for role in ("mixSource","revisionCandidate"):
                        region_contract["inputs"][role].update(semantic_id="asterion:sound/retained-stem",native_type="asterion:native-object-handle")
                    plans.append({**plan,"operation":region_operation,"native_stem_correction":"region","mode":"deterministic",
                        "input_defaults":region_defaults,"contract":region_contract})
                if item.derivative=="E06":
                    from .sound_voice_native import limits as sound_source_limits
                    source_operation="realize/sound/"+label
                    source_contract=contract(source_operation,["performance"],["waveform"])
                    source_contract["inputs"]["performance"].update(semantic_id="asterion:sound/source-performance",native_type="asterion:sound-source-performance")
                    source_contract["outputs"]["waveform"].update(semantic_id="asterion:sound/source-waveform",native_type="asterion:sound-source-waveform")
                    plans.append({**plan,"operation":source_operation,"kind":"native-sound-voice","input_defaults":{},"production_operation":operation,
                        "sound_source_limits":sound_source_limits(profile.get("sound_source",{
                            "maximum_passages":profile["phone_capacity"],"maximum_events":profile["phone_capacity"],
                            "maximum_text_bytes":profile["maximum_transcript_characters"]*4,"maximum_output_samples":extent[0]})),"contract":source_contract})
                production_actions={"produce":{"operation":operation,"mode":"creative"}}
                production_labels={"produce":configuration["action_label"]}
                if item.derivative=="E08":
                    task_operation="identify/task/"+label
                    plans.append({**plan,"operation":task_operation,"continuation_protocol":"asterion.continuation/1","mode":"deterministic",
                        "input_defaults":{},"request_defaults":defaults,"request_contract":plan["contract"],
                        "contract":contract(task_operation,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                            ["protocol","status","phase","nativeState","continuation","retainedArtifacts"],nullable=["nativeState","continuation"])})
                    production_actions["produce"].update(taskOperation=task_operation,continuationProtocol="asterion.continuation/1")
                if document_task_operation is not None:
                    production_actions["composeDocument"]={"operation":document_task_operation,"taskOperation":document_task_operation,
                        "mode":"creative","continuationProtocol":"asterion.continuation/1","conversationRevision":True}
                    production_labels["composeDocument"]="Create long document"
                if sound_task_operation is not None:
                    assembly.object("production/long-sound/"+label,"owned:production-interface",{
                        "title":"Complete Sound production","description":"Construct the complete form, continue actual source audio and processing state, and produce mastered audio with aligned components.",
                        "actions":{"produce":{"operation":sound_task_operation,"taskOperation":sound_task_operation,"mode":"creative","continuationProtocol":"asterion.continuation/1"}},
                        "actionLabels":{"produce":"Create long sound"},"inputSlots":[],"parameterControls":controls,
                        "inputDefaults":{**defaults,"instruction":""},"nativeStateRetained":True},role="executable.production")
                source_required=item.derivative=="E08"
                mime=["image/png","image/jpeg","image/webp","image/gif","image/bmp","image/x-ms-bmp"] if item.derivative in ("E01","E02") else ["image/png","image/jpeg","image/webp"] if item.derivative in ("E03","E04","E08") else ["audio/wav","audio/flac","audio/mpeg"] if item.derivative in ("E05","E06") else ["text/plain","text/markdown"] if item.derivative=="E07" else ["text/plain","text/markdown","application/json"]
                slots=[{"id":"source","label":"Source evidence" if source_required else "Source or reference","acceptedMimeTypes":mime,
                    "extensions":[],"required":source_required,"multiple":item.derivative=="E03","maxBytes":profile["maximum_source_bytes"],"nativeRoles":["source"]}]
                if item.derivative=="E03":
                    from .geometry_poisson_native import depth_slot
                    slots.append(depth_slot(profile["maximum_source_bytes"]))
                    slots.append({"id":"geometry","label":"Existing editable geometry","acceptedMimeTypes":["model/gltf-binary"],
                        "extensions":[".glb"],"required":False,"multiple":False,"maxBytes":profile["maximum_source_bytes"],"nativeRoles":["geometry"]})
                cooperation_slots=[]
                if item.derivative=="E04":
                    from ..knowledge_motion_samples import sample_contract
                    from .motion_verification_native import related_verifier
                    cooperation_slots=[{"id":"motionSources","label":"Motion files","semanticRole":"asterion:motion/sample-times",
                        "requiredContract":sample_contract(),"requiredRelatedContracts":related_verifier(),"requiresQuery":True,"multiple":True,"required":False},theme_slot]
                elif item.derivative=="E03":
                    from .geometry_style_native import style_slot
                    from .geometry_skin_native import articulation_slot
                    cooperation_slots=[style_slot(),theme_slot,articulation_slot()]
                elif item.derivative=="E06":
                    from ..knowledge_providers import character_voice_contract
                    cooperation_slots=[{"id":"voiceIdentity","label":"Acquired Character or Artist voice","semanticRole":"asterion:voice/performance",
                        "requiredAlternatives":[{"profile":"K01","operation":"character.voice"},{"profile":"K05","operation":"artist.voice"}],
                        "requiredContract":character_voice_contract(),"multiple":False,"required":False}]
                elif item.derivative=="E08":
                    from .pregraph_identity_fit_native import pregraph_carrier_slot
                    cooperation_slots=[
                        pregraph_carrier_slot(),
                        {"id":"taxonomy","label":"Authorized identification taxonomy","semanticRole":"asterion:taxonomy/revision",
                         "requiredProfile":"K07","requiredOperation":"taxonomy.page","profileObject":True,"requiresQuery":True,"multiple":False,"required":False,
                         "requiredContract":ordinary_contract("taxonomy","page",["revision","limit","cursor"],
                            ["entries","next_cursor","revision","complete","count","canonical_order"],nullable=["cursor"]),
                         "requiredRelatedContracts":{
                             "traverse":{"operation":"taxonomy.traverse","semanticRole":"asterion:taxonomy/observations",
                                "requiredContract":ordinary_contract("taxonomy","traverse",["subject","observations","sceneryOnly"],
                                    ["rows","canonicalFactsAssertedVisible","subject","state"],nullable=["subject"])},
                             "compare":{"operation":"taxonomy.compare-page","semanticRole":"asterion:taxonomy/candidates",
                                "requiredContract":ordinary_contract("taxonomy","compare-page",["subject","observations","candidates"],
                                    ["subject","candidates","eliminated","identity","completion","unknownKnowledgeDoesNotEliminate"])}}},
                        {"id":"characters","label":"Character knowledge for graph matching","semanticRole":"asterion:character/observed",
                         "requiredProfile":"K01","requiredOperation":"character.graph-match","profileObject":True,"requiresQuery":True,"multiple":True,"required":False,
                         "requiredContract":ordinary_contract("character","graph-match",
                            ["observed","unmatchedCost","relationMismatchCost","unmatchedRelationCost","maximumSearchWork","maximumFrontierStates"],
                            ["assignments","relations","unaryLowerBound","bestCost","costBounds","exactCost","searchWork","unexpandedStates","state","identityEstablished",
                             "equivalentMappingsEnumerated","globalOptimumWithinTolerance","numericTolerance","completeness","resourceLimit","continuation","source","receiverModified"])}]
                production_controls=controls if item.derivative!="E06" else [
                    {"id":"transcript","label":"Text to perform (optional with original audio)","type":"string","default":""},
                    {"id":"preserveTiming","label":"Keep the supplied recording’s timing","type":"boolean","default":True},*controls]
                production=assembly.object("production/"+label,"owned:production-interface",{
                    "title":TITLES[item.derivative],"description":configuration["purpose"],"resourceProfile":profile,
                    "actions":production_actions,"actionLabels":production_labels,
                    "inputSlots":slots,
                    **({"cooperationSlots":cooperation_slots} if cooperation_slots else {}),
                    **({"contextualOperations":theme_controls} if item.derivative in ("E03","E04") else {}),
                    **({"cooperationSlots":visual_slots,
                        "contextualOperations":{**visual_controls,"nativeReferenceMode":{"input":"nativeReferenceMode","choices":[
                            {"id":"reconstruction","label":"Reconstruct from reference"},
                            {"id":"creative-reference","label":"Construct a new composition using reference"},
                            {"id":"selective-correction","label":"Correct selected feature with source protection"}],"default":"reconstruction"}}}
                        if item.derivative in ("E01","E02") else {}),
                    **({"localizedCorrection":{"protocol":"asterion.native-raster-correction/1","action":"produce",
                        "width":extent[1],"height":extent[0],"sourceRole":"source","protectionRole":"nativeProtection",
                        "preserveSourceAlpha":True,"alphaProtectionRole":"nativeProtection.preserveSourceAlpha",
                        "preservation":"decoded-source-samples-outside-selected-region"}}
                        if item.derivative in ("E01","E02") else {}),
                    "parameterControls":production_controls,"inputDefaults":planar_defaults if item.derivative=="E04"
                        else {**defaults,"instruction":""} if item.derivative in ("E03","E05","E06") else defaults,
                    **({"typedPlanarActions":free_schema(artwork)} if item.derivative=="E04" else {}),
                    "nativeStateRetained":True},role="executable.production")
                if item.derivative=="E03":
                    from .geometry_import import original_scene_edit_policy
                    original_operation="revise/original-3d-scene/"+label
                    finish_operation="revise/picked-3d-finish/"+label
                    edit_policy=original_scene_edit_policy(profile,plan["surface_preparation"])
                    finish_defaults={"geometrySource":None,"pickedSurface":None,"roughness":0.5,"instruction":""}
                    control=assembly.object("production/selected-3d-surface-finish/"+label,"owned:production-interface",{
                        "title":"Adjust a picked surface",
                        "description":"Pick a surface on the opened model. Change only its finish; the other parts stay as they were.",
                        "actions":{"produce":{"operation":finish_operation,"mode":"creative","selectedRetainedGeometrySurface":True}},
                        "actionLabels":{"produce":"Adjust picked surface finish"},
                        "parameterControls":[{"id":"roughness","label":"Surface finish","type":"choice","default":0.5,
                            "options":[{"label":name,"value":value} for name,value in (
                                ("Mirror-smooth",0.0),("Glossy",0.15),("Satin",0.3),("Balanced",0.5),("Soft matte",0.75),("Fully matte",1.0))]}],
                        "inputDefaults":finish_defaults,"hideInstruction":True,"nativeStateRetained":True},role="executable.production")
                    plans.append({**plan,"operation":finish_operation,"kind":"native-editable-original-glb",
                        "mode":"creative","original_scene_edit":edit_policy,"finish_control":control,"picked_finish":True,
                        "input_defaults":finish_defaults,
                        "contract":contract(finish_operation,["seed","revision",*finish_defaults],
                            ["artifacts","objects","outputs","construction","state"],nullable=["geometrySource","pickedSurface","instruction"])})
                    original_defaults={"nativeInputs":{},"scene":None,"edits":[],"instruction":""}
                    plans.append({**plan,"operation":original_operation,"kind":"native-editable-original-glb",
                        "mode":"creative","original_scene_edit":edit_policy,"finish_control":control,
                        "input_defaults":original_defaults,
                        "contract":contract(original_operation,["seed","revision",*original_defaults],
                            ["artifacts","objects","outputs","construction","state"],nullable=["scene","instruction"])})
                    assembly.object("production/edit-original-3d-scene/"+label,"owned:production-interface",{
                        "title":"Open an editable original model",
                        "description":"Inspect or revise the selected model with its original component hierarchy, rig, materials and animation intact.",
                        "actions":{"produce":{"operation":original_operation,"mode":"creative"}},
                        "actionLabels":{"produce":"Open editable original"},
                        "inputSlots":[{"id":"geometry","label":"Original editable 3D model","acceptedMimeTypes":["model/gltf-binary"],
                            "extensions":[".glb"],"required":True,"multiple":False,"maxBytes":profile["maximum_source_bytes"],"nativeRoles":["geometry"]}],
                        "parameterControls":[],"inputDefaults":original_defaults,"nativeStateRetained":True},role="executable.production")
                if (item.derivative=="E03" and plan["solid_reconstruction"].get("requireExplicitDepthPartition")
                        and plan["solid_reconstruction"].get("maximumClosedHeldoutFirstHitSigma") is not None):
                    staged="produce/recoverable-measured-scene/"+label
                    from .geometry_depth_task_native import staged_depth_presets
                    scene_presets=staged_depth_presets(plan)
                    depth_defaults={"nativeInputs":{},"instruction":""}
                    depth_controls=[]
                    if scene_presets:
                        depth_defaults["directDepthPreset"]="selected-depth"
                        depth_controls.append({"id":"directDepthPreset","label":"Original reconstruction scope","type":"choice",
                            "default":"selected-depth","options":[{"value":"selected-depth","label":"Use registered depth captures"},
                                *[{"value":key,"label":key} for key in scene_presets]]})
                    plans.append({**plan,"operation":staged,"kind":"native-editable-depth-task",
                        "mode":"creative","continuation_protocol":"asterion.continuation/1",
                        "request_contract":contract(staged+"/request",["seed","revision",*depth_defaults],
                            ["artifacts","objects","outputs","construction","state"],nullable=["instruction"]),
                        "input_defaults":{},"request_defaults":depth_defaults,
                        "contract":contract(staged,["protocol","request","context","task","nativeState","continuation","streams",
                            "artifacts","operationSeed"],["protocol","status","phase","nativeState","continuation","retainedArtifacts"],
                            nullable=["nativeState","continuation"])})
                    assembly.object("production/recoverable-measured-scene/"+label,"owned:production-interface",{
                        "title":"Recoverable measured reconstruction",
                        "description":"Reconstruct from original depth and calibrated color. Continue from the last retained region.",
                        "actions":{"produce":{"operation":staged,"mode":"creative","taskOperation":staged,
                            "continuationProtocol":"asterion.continuation/1"}},
                        "actionLabels":{"produce":"Reconstruct selected captures"},
                        "inputSlots":[{**depth_slot(profile["maximum_source_bytes"]),"required":True}],
                        "parameterControls":depth_controls,"inputDefaults":depth_defaults,"nativeStateRetained":True},role="executable.production")
                if item.derivative=="E05":
                    from ..knowledge_providers import artist_development_contract
                    from .music_study_native import artist_study_program, study_contract, ARTIST_DEVELOPMENT_EXPORT
                    profile_id = assembly.identity("asterion.profile")
                    production_id = plan.setdefault("identity", assembly.identity("mechanism/"+operation))
                    study_operation = "study/artist/"+label
                    assembly.program(study_operation, artist_study_program(assembly.namespace, profile_id, production_id, defaults),
                        study_contract(), dependencies=[profile_id, {"table":"mechanisms","id":production_id}], creative=True)
                    audio_study_operations[label] = {
                        "operation": assembly.operation(study_operation), "producer": production_id,
                        "requiredArtistExport": ARTIST_DEVELOPMENT_EXPORT,
                        "requiredArtistContract": artist_development_contract(prepared=True),
                        "state": "independent-listening-acceptance-deferred"}
                    assembly.object("production/vocal/"+label,"owned:production-interface",{
                        "title":"Sound with Voice","description":"Compose actual musical or spoken passages and realize their precise events through the selected Voice file.",
                        "actions":production_actions,"actionLabels":{"produce":"Create sound with Voice"},"inputSlots":slots,
                        "producerRole":"asterion:sound/source-performance","parameterControls":controls,
                        "inputDefaults":{**defaults,"instruction":""},"nativeStateRetained":True},role="executable.production")
                if item.derivative=="E06":
                    from .voice_study_native import study_contract,study_program
                    profile_id=assembly.identity("asterion.profile")
                    production_id=plan.setdefault("identity",assembly.identity("mechanism/"+operation))
                    study_operation="study/character-voice/"+label
                    comparison_defaults={"deliveryMode":"auto","score":None,"locale":None,"localeSpans":[],"pronunciationContext":[]}
                    assembly.program(study_operation,study_program(assembly.namespace,profile_id,production_id,defaults),
                        study_contract(),dependencies=[profile_id,{"table":"mechanisms","id":production_id}],creative=True)
                    audio_study_operations[label]={"operation":assembly.operation(study_operation),"producer":production_id,
                        "requiredCharacterContract":character_voice_contract(),"state":"independent-blinded-acceptance-deferred"}
                    assembly.object("production/voice-comparison/"+label,"owned:production-interface",{
                        "title":"Compare Character voices","description":"Listen to two compatible Character files perform exactly the same vocal material.",
                        "actions":{"produce":{"operation":study_operation,"mode":"creative"}},"actionLabels":{"produce":"Create matched comparison"},
                        "inputSlots":[],"inputDefaults":comparison_defaults,"nativeStateRetained":True,
                        "cooperationSlots":[{**cooperation_slots[0],"id":role,"label":name,"required":True}
                            for role,name in (("referenceIdentity","First Character"),("candidateIdentity","Second Character"))],
                        "parameterControls":[{"id":"transcript","label":"Shared spoken text or lyrics","type":"string"},*controls]},
                        role="executable.production")
        if item.derivative in ("E01","E02"):
            for source_plan in tuple(plans):
                if source_plan.get("kind")=="native-tiled-image-task":
                    production_operation=source_plan["operation"]
                    study_operation="study/visual/"+production_operation.removeprefix("produce/")
                    study_defaults=visual_knowledge_defaults()
                    shared_study_roles=tuple(sorted(study_defaults))
                    study_request=contract(study_operation+"/request",["instruction","seed","revision",
                        "baselineInputs","candidateInputs","changedInputRoles",*shared_study_roles],
                        ["artifacts","objects","outputs","construction","state"],nullable=shared_study_roles)
                    plans.append({**source_plan,"operation":study_operation,"kind":"native-tiled-image-study-task",
                        "production_operation":production_operation,
                        "production_request_defaults":source_plan["request_defaults"],
                        "production_request_contract":source_plan["request_contract"],
                        "shared_visual_knowledge_roles":shared_study_roles,
                        "request_contract":study_request,"request_defaults":study_defaults,"input_defaults":{},
                        "contract":contract(study_operation,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                            ["protocol","status","phase","nativeState","continuation","retainedArtifacts"],nullable=["nativeState","continuation"])})
                    assembly.object("production/"+study_operation,"owned:production-interface",{
                        "title":"Matched high-resolution production study",
                        "description":"Construct both complete images in one recoverable native task, preserving actual tiles, PNG exports and constructions under matched controls.",
                        "actions":{"compare":{"operation":study_operation,"taskOperation":study_operation,
                            "continuationProtocol":"asterion.continuation/1","mode":"creative"}},
                        "actionLabels":{"compare":"Create matched high-resolution study"},
                        "inputSlots":[],"parameterControls":[],"nativeStateRetained":True,"inputDefaults":study_defaults,
                        "cooperationSlots":visual_knowledge_slots(),
                        "contextualOperations":{**{role:{**control,"directRealizationChoices":["conditioning"]}
                                if role in ("themeSelection","styleSelection") else control for role,control in visual_knowledge_controls().items()},
                            "sharedVisualKnowledge":{"roles":list(shared_study_roles),"scope":"same-exact-authorized-Knowledge-for-both-sides"},
                            "baselineInputs":{"input":"baselineInputs","contract":source_plan["request_contract"],
                                "defaults":source_plan["request_defaults"]},
                            "candidateInputs":{"input":"candidateInputs","contract":source_plan["request_contract"],
                                "defaults":source_plan["request_defaults"]},
                            "changedInputRoles":{"input":"changedInputRoles","choices":sorted(set(source_plan["request_contract"]["inputs"])
                                -{"seed","revision","namespace"}-set(shared_study_roles))}}
                        },role="executable.production")
                    portfolio_operation="produce/composition-portfolio/"+production_operation.rsplit("/",1)[-1]
                    # The normal production form sends signed typed roles, not
                    # a programmatic nested request map. Freeze those roles in
                    # the portfolio request and forward their actual values.
                    portfolio_roles=("width","height","nativeInputs","nativeConstruction",*visual_knowledge_defaults())
                    portfolio_defaults={role:source_plan["request_defaults"][role] for role in portfolio_roles}
                    portfolio_defaults.update(productionInputs=None,candidateCount=3,maximumAttempts=6)
                    portfolio_request=contract(portfolio_operation+"/request",["instruction","seed","revision",
                        *portfolio_defaults,"minimumCompositionDistance"],["artifacts","objects","outputs","construction","state"],
                        nullable=("productionInputs",*portfolio_roles))
                    plans.append({**source_plan,"operation":portfolio_operation,"kind":"native-visual-portfolio-task",
                        "production_operation":production_operation,"production_authoring_roles":portfolio_roles,
                        "production_request_defaults":source_plan["request_defaults"],
                        "production_request_contract":source_plan["request_contract"],
                        "request_contract":portfolio_request,"request_defaults":portfolio_defaults,"input_defaults":{},
                        "contract":contract(portfolio_operation,["protocol","request","context","task","nativeState","continuation","streams","artifacts","operationSeed"],
                            ["protocol","status","phase","nativeState","continuation","retainedArtifacts"],nullable=["nativeState","continuation"])})
                    portfolio_controls=visual_knowledge_controls()
                    for role in ("themeSelection","styleSelection"):
                        portfolio_controls[role]["directRealizationChoices"]=["conditioning"]
                    assembly.object("production/"+portfolio_operation,"owned:production-interface",{
                        "title":"Native composition alternatives",
                        "description":"Construct multiple independent full-resolution images under the same actual Knowledge and brief. Screen duplicate and insufficiently different decoded global compositions; retain every attempted result for independent artistic and identity review.",
                        "actions":{"produce":{"operation":portfolio_operation,"taskOperation":portfolio_operation,
                            "continuationProtocol":"asterion.continuation/1","mode":"creative"}},
                        "actionLabels":{"produce":"Construct composition alternatives"},
                        "inputSlots":[{"id":"source","label":"Original image reference (optional)",
                            "acceptedMimeTypes":["image/png","image/jpeg","image/webp","image/gif","image/bmp","image/x-ms-bmp"],
                            "extensions":[],"required":False,"multiple":False,"maxBytes":source_plan["maximum_source_bytes"],"nativeRoles":["source"]}],
                        "cooperationSlots":visual_knowledge_slots(),
                        "inputDefaults":portfolio_defaults,
                        "parameterControls":[{"id":axis,"label":"Image "+axis+" (optional)","type":"integer","minimum":1,
                            "maximum":source_plan["high_resolution"]["maximumPixels"],"nullable":True} for axis in ("width","height")]+[
                            {"id":"candidateCount","label":"Requested alternatives","type":"integer","minimum":2,"maximum":8,"default":3},
                            {"id":"maximumAttempts","label":"Bounded composition attempts","type":"integer","minimum":2,"maximum":8,"default":6},
                            {"id":"minimumCompositionDistance","label":"Minimum coarse composition distance","type":"number","minimum":0.001,"maximum":1}],
                        "nativeStateRetained":True,"contextualOperations":{**portfolio_controls,
                            "productionInputs":{"input":"productionInputs","scope":"explicit complete producer request for compatible callers",
                                "contract":source_plan["request_contract"],"defaults":source_plan["request_defaults"]},
                            "minimumCompositionDistance":{"input":"minimumCompositionDistance","scope":"actual global overview screening only",
                                "independentArtisticAcceptanceRequired":True}}},
                        role="executable.production")
                    continue
                if source_plan.get("continuation_protocol") or source_plan.get("kind") not in (
                        "native-visual-flow","native-analytic-drawing","native-spectral-image","native-inverse-image"):
                    continue
                production_operation=source_plan["operation"]
                study_operation="study/visual/"+production_operation.removeprefix("produce/")
                study_contract=contract(study_operation,["instruction","seed","revision","baselineInputs","candidateInputs",
                    "changedInputRoles","baselineSource"],["artifacts","objects","outputs","construction","state"],nullable=["baselineSource"])
                plans.append({**source_plan,"operation":study_operation,"kind":"native-visual-study",
                    "production_operation":production_operation,"production_contract":source_plan["contract"]["id"],
                    "entries":{},"input_defaults":{"baselineSource":None},"contract":study_contract})
                assembly.object("production/"+study_operation,"owned:production-interface",{
                    "title":"Matched production study","description":"Compare actual completed PNG productions, with explicit changed controls or a pinned historical revision. Review outputs and retained constructions independently.",
                    "actions":{"compare":{"operation":study_operation,"mode":"creative"}},
                    "actionLabels":{"compare":"Create matched visual study"},"inputSlots":[],"parameterControls":[],
                    "inputDefaults":{"baselineSource":None},"nativeStateRetained":True,
                    "cooperationSlots":[{"id":"baselineSource","label":"Historical producer revision",
                        "semanticRole":"asterion:native/construction","requiredContract":source_plan["contract"],
                        "multiple":False,"required":False}],
                    "contextualOperations":{"baselineInputs":{"input":"baselineInputs","contract":source_plan["contract"]},
                        "candidateInputs":{"input":"candidateInputs","contract":source_plan["contract"]},
                        "changedInputRoles":{"input":"changedInputRoles","choices":sorted(source_plan["contract"]["inputs"])}}
                    },role="executable.production")
        if item.derivative in ("E05","E06"):
            from .retained_correction_interfaces import enroll_retained_audio_interfaces
            enroll_retained_audio_interfaces(assembly,item.derivative,plans)
        if item.derivative=="E09":
            for plan in plans:
                if plan.get("kind")=="native-neutral-file" and plan.get("derivative")=="K01":
                    assembly.object("production/collection/"+plan["operation"].rsplit("/",1)[-1],"owned:production-interface",{
                        "title":"Character collection maintenance",
                        "description":"Construct, enrich and independently inspect the authorized canonical Character population, preserving existing identities, selections and operative knowledge.",
                        "actions":{"maintain":{"operation":plan["operation"],"mode":"deterministic","hostOperation":"nativeCollection","derivative":"K01"}},
                        "actionLabels":{"maintain":"Maintain Character collection"},"inputSlots":[],"parameterControls":[],"nativeStateRetained":True},role="executable.production")
            assembly.object("production/creator","owned:production-interface",{"title":TITLES[item.derivative],"description":configuration["purpose"],
                "actions":{plan["operation"]:{"operation":plan["operation"],"mode":"deterministic",
                    **({"hostOperation":"nativeCreator","derivative":plan["derivative"],
                        **({"reconstructionOperation":next(candidate["operation"] for candidate in plans
                            if candidate.get("derivative")==plan["derivative"] and candidate.get("kind") in ("native-knowledge-reconstruction","native-character-reconstruction","native-linguistic-acquisition","native-gesture-acquisition","native-recognition-calibration")
                            and candidate["operation"].rsplit("/",1)[-1]==plan["operation"].rsplit("/",1)[-1])}
                            if plan["derivative"] in ("K01","K03","K04","K05","K06","E06","E07","E08") else {})} if plan.get("kind")=="native-neutral-file" else {})} for plan in plans},
                "inputSlots":[{"id":"evidence","label":"Authorized source evidence","acceptedMimeTypes":["image/png","audio/wav","video/mp4","model/gltf-binary","text/plain","application/json"],
                    "extensions":[],"required":False,"multiple":True,"maxBytes":configuration["maximum_evidence_bytes"],"nativeRoles":["evidence"]}],
                "providerEffects":"host-authorized-acquisition-construction-and-publication"},role="executable.production")
        matched=[]
        roles=set()
        for study in configuration["studies"]:
            source=actual.get(study["evidence"])
            if source is None or not source.get("native"):
                raise OwnedFault("unavailable_evidence", "Executable study is not materialized authorized native evidence")
            payload=deepcopy(source["native"]["study"])
            mapping={}
            for label,artifact in source["native"]["artifacts"].items():
                if artifact.get("path"):
                    path=Path(artifact["path"]).resolve()
                    authorized=[row for row in evidence if Path(row["path"]).resolve()==path and row["sha256"]==artifact.get("sha256") and row["bytes"]==artifact.get("bytes")]
                    if not authorized:
                        raise OwnedFault("permission_denied", "An Intelligence study artifact path is not a granted source capability")
                mapping[label]=assembly.asset("study/"+study["id"]+"/"+label,artifact)
            for pair in payload.get("comparisons",()):
                for key in ("reference","generated","before","after"):
                    if key in pair:
                        pair[key]["object"]=mapping[pair[key]["object"]]
                retained_pair=_matched_evolution_pair(item.derivative,pair,assembly,actual,study["evidence"])
                if retained_pair is not None:
                    matched.append(retained_pair)
            for demo in payload.get("demonstrations",()):
                demo["object"]=mapping[demo["object"]]
            studies.append({"id":assembly.identity("study/"+study["id"]),"payload":payload,"operations":study["operations"]})
            roles.update(study["competencies"])
        if STUDY_ROLES[item.derivative]-roles:
            raise OwnedFault("unacquired_studies", "Required actual Intelligence studies are absent", missing=sorted(STUDY_ROLES[item.derivative]-roles))
        assembly.object("evolution/current","owned:evolution-evidence",{"title":"Acquired revision","status":"trained-candidate",
            "evidence":list(item.evidence_roots),"acquisitionComponents":assets.get("acquisition_components",[]),
            "independentAcceptance":"pending","sourceRevision":item.expected_revision,
            **({"comparisons":matched,"brief":"Matched development artifacts only. Protected measurements require a separately granted independent review."} if matched else {}),
            "improvements":[],"regressions":[],"boundaries":configuration["declared_boundaries"]},role="executable.evolution")
        assembly.data={"domain":item.derivative,"architecture":spec.record(),"resourceProfiles":capacities,
                       "nativeStructures":configuration["native_structures"],"acquisitionState":"trained_candidate"}
        if item.derivative=="E04":
            phase_fit_operations=[plan["operation"] for plan in plans if plan.get("kind")=="native-planar-phase-lift-acquisition"]
            if "animation_phase_lift_acquisition" in assets and not phase_fit_operations:
                raise OwnedFault("unacquired_planar_phase_fit", "An actual long animation and phase-feature enrollment must own the phase-lift fitting instrument")
            assembly.data["planarPhaseLiftAcquisitionOperations"]=phase_fit_operations
            production_checks=[plan["operation"] for plan in plans if plan.get("kind")=="native-planar-phase-production-adjudication"]
            if "animation_phase_production_adjudication" in assets and not production_checks:
                raise OwnedFault("unacquired_planar_phase_adjudicator", "An actual source acquisition and owned rendering profile must support this separate phase production check")
            assembly.data["planarPhaseProductionObservationOperations"]=production_checks
            assembly.data["planarPhaseProductionObservationTaskOperations"]=[
                plan["operation"] for plan in plans if plan.get("kind")=="native-planar-phase-production-adjudication-task"]
            learned_subframes=[plan["operation"] for plan in plans if plan.get("kind")=="native-planar-learned-subframe"]
            if "animation_phase_learned_subframes" in assets and not learned_subframes:
                raise OwnedFault("unacquired_planar_subframe", "Subframe inspection needs an admitted actually owned standalone phase-conditioned production profile")
            assembly.data["planarLearnedSubframeOperations"]=learned_subframes
            assembly.data["planarLearnedHighRateOperations"]=[
                plan["operation"] for plan in plans if plan.get("kind")=="native-planar-learned-high-rate-task"]
            repeat_qualified=[plan["operation"] for plan in plans if plan.get("learned_repeat_qualification") is not None]
            if "animation_phase_learned_repeat" in assets and not repeat_qualified:
                raise OwnedFault("unacquired_planar_learned_repeat","Repeat needs actual owned learned high-rate production and a separately enrolled witness")
            assembly.data["planarLearnedSampledRepeatOperations"]=repeat_qualified
        if item.derivative=="E05":
            assembly.data["roomDecayAcquisitionOperations"]=[plan["operation"] for plan in plans if plan.get("kind")=="native-room-decay-acquisition"]
            assembly.data["artistStudyOperations"]=audio_study_operations
            assembly.data["musicObservationOperations"]=audio_observation_operations
            assembly.data["sampleFingerprintObservationOperations"]=[
                plan["operation"] for plan in plans if plan.get("kind")=="native-original-sample-bank-observation"]
            assembly.data["musicMixObservationOperations"]=[
                plan["operation"] for plan in plans if plan.get("kind")=="native-original-mix-level-observation"]
            assembly.data["soundRegionCorrectionOperations"]=[
                plan["operation"] for plan in plans if plan.get("native_stem_correction")=="region"]
            assembly.data["musicAlignmentOperations"]=audio_alignment_operations
        if calibration_revision_candidates:
            assembly.data["radiometricCalibrationRevisionCandidates"]=calibration_revision_candidates
        if item.derivative in ("E07","E09"):
            assembly.data["linguisticAcquisitionOperations"]=[plan["operation"] for plan in plans if plan.get("kind")=="native-linguistic-acquisition"]
        if item.derivative=="E07":
            assembly.data["factualSourceInterpretationOperations"]=[plan["operation"] for plan in plans if plan.get("kind")=="native-factual-source"]
            assembly.data["factualReconciliationOperations"]=[plan["operation"] for plan in plans if plan.get("kind")=="native-factual-reconciliation"]
            assembly.data["groundedReadingOperations"]=[plan["operation"] for plan in plans if plan.get("reading_only")]
            assembly.data["morphologicalRealizationOperations"]=[plan["operation"] for plan in plans if plan.get("kind")=="native-writing-morphology"]
            assembly.data["writingPlanStudyOperations"]=[plan["operation"] for plan in plans if plan.get("plans_only")]
        if item.derivative in ("E08","E09"):
            assembly.data["recognitionCalibrationOperations"]=[plan["operation"] for plan in plans if plan.get("kind")=="native-recognition-calibration"]
        if item.derivative=="E08":
            assembly.data["videoFrameObservationOperations"]=[plan["operation"] for plan in plans if plan.get("kind")=="native-video-frame-perception"]
        if item.derivative in ("E06","E09"):
            assembly.data["gestureAcquisitionOperations"]=[plan["operation"] for plan in plans if plan.get("kind")=="native-gesture-acquisition"]
        if item.derivative=="E06":
            assembly.data["pronunciationAcquisitionOperations"]=[plan["operation"] for plan in plans if plan.get("kind")=="native-pronunciation-acquisition"]
            assembly.data["pronunciationObservationOperations"]=[plan["operation"] for plan in plans if plan.get("pronunciation_observer")]
            assembly.data["blindVoiceObservationOperations"]=[plan["operation"] for plan in plans if plan.get("blind_voice_observer")]
            assembly.data["vocalIdentityObservationOperations"]=[plan["operation"] for plan in plans if plan.get("vocal_identity_observer")]
            assembly.data["characterVoiceStudyOperations"]=audio_study_operations
        if item.derivative == "E09":
            # The direct independently authored E09 seed owns the stable
            # worked projection. A guarded successor is a new E09 proposal,
            # not a silent mutation of this initial comparison revision.
            from .d18_projector_native import OPERATION as stable_projector, install_candidate
            install_candidate(assembly, adaptive_schur=False)
            assembly.data["stableAffineProjectorOperation"] = stable_projector
            from .series_research_native import research_policy, reasoning_program, reconciliation_program
            investigation = research_policy(assets.get("series_research"),assets.get("portrait_reference_calibration"))
            portrait_calibration=investigation.get("portraitCalibration")
            if portrait_calibration is not None and not set(portrait_calibration["evidence"])<=set(item.evidence_roots):
                raise OwnedFault("permission_denied","Cross-original portrait calibration is outside the actual E09 acquisition evidence")
            reasoning = "creator.research.reason"
            reconciliation = "creator.research.reconcile"
            assembly.program(reasoning, reasoning_program(investigation),
                contract("research-reason", ["request"], ["plan"]))
            assembly.program(reconciliation, reconciliation_program(),
                contract("research-reconcile", ["provider","request"], ["reconciliation","receipt"]))
            assembly.data["researchOperations"] = {"reason":reasoning,"reconcile":reconciliation}
            assembly.data["researchPolicy"] = investigation
            # A separately owned E09 can be the independent original-design
            # reviewer. Only its actual retained, independently authored
            # correspondence policy is compiled; no synthetic reviewer or
            # approval is created inside a producer's candidate.
            original_review=assets.get("original_character_review")
            if original_review is not None:
                from .original_review_native import review_policy, selector_program
                original_review=review_policy(original_review)
                if not set(original_review["evidence"])<=set(item.evidence_roots):
                    raise OwnedFault("permission_denied","Original preservation correspondences are outside the reviewer's actual evidence")
                selector="creator.review.original-character.select"
                assembly.program(selector,selector_program(original_review),contract("original-character-review-selector",["request"],["selection"]))
                assembly.data["originalCharacterReviewSelector"]={"operation":selector,"evidence":original_review["evidence"],
                    "requestRole":"request","resultRole":"selection","independentApproval":False}
            # This owned pure export advances one measured output role.
            # The native Creator work journal retains its actual receipts;
            # closure construction subsequently replays the complete frontier.
            discovery = "creator.mechanism.discover"
            field = lambda key: {"op":"input","path":"/request/"+key}
            assembly.program(discovery,{"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},
                "body":{"op":"record","fields":{"discovery":{"op":"mechanism.induce",
                    "evidence":field("evidence"),"mechanism":field("mechanism"),"derivative":field("derivative"),
                    "contract":field("contract"),"search":field("search")}}}},
                contract("mechanism-discovery",["request"],["discovery"]))
            assembly.data["mechanismDiscoveryOperation"] = discovery
            assembly.data["portableProviderOperations"] = {derivative:[plan["operation"] for plan in plans
                if plan.get("kind") == "native-neutral-file" and plan["derivative"] == derivative] for derivative in DERIVATIVES}
            assembly.data["architectureProviderOperations"] = {derivative:[plan["operation"] for plan in plans
                if plan.get("kind") == "native-architecture-synthesis" and plan["derivative"] == derivative] for derivative in DERIVATIVES}
            assembly.data["observationOperations"] = {modality:[plan["operation"] for plan in plans
                if plan.get("kind") == "native-source-observation" and plan["modality"] == modality]
                for modality in ("image","audio","video","geometry","text")}
            assembly.data["vocalAcquisitionOperations"] = [plan["operation"] for plan in plans if plan.get("kind") == "native-vocal-acquisition"]
            assembly.data["nativeReconstructionOperations"] = {derivative:[plan["operation"] for plan in plans
                if plan.get("kind") in ("native-knowledge-reconstruction","native-character-reconstruction","native-linguistic-acquisition","native-gesture-acquisition","native-recognition-calibration") and plan["derivative"] == derivative] for derivative in ("K01","K03","K04","K05","K06","E06","E07","E08","E09")}
        resolver_native={"namespace":assembly.namespace,"records":assembly.records,"content":assembly.content,
                         "data":assembly.data,"operations":assembly.operations}
        resolver=self.resolver(item,resolver_native,context) if callable(self.resolver) else deepcopy(self.resolver)
        if not resolver:
            raise OwnedFault("unacquired", "Executable lacks its actual human request resolver")
        catalog=resolver.setdefault("catalog",{})
        catalog.update(namespace=assembly.namespace,records={kind:[{"id":identity,"label":record["payload"].get("title",record["type"])} for identity,record in table.items()] for kind,table in assembly.records.items()})
        result={"namespace":assembly.namespace,"records":assembly.records,"content":assembly.content,"data":assembly.data,"operations":assembly.operations,
            "chunks":assembly.chunks,"ownedRoots":sorted(assembly.owned_roots),"exports":assembly.exports,"dependencies":assembly.dependencies,
            "native_entries":entries,"native_codecs":codecs,"production_plans":plans,"studies":studies,"resolver":resolver,
            "profile_export":{"contract":contract("profile",[],["native"]),"policy":policy},"identities":assembly.identities,
            "independent_measurements":deepcopy(configuration.get("independent_measurements",[])),
            "worked_fixtures":deepcopy(configuration.get("worked_fixtures",[])),
            "conformance_suites":deepcopy(configuration.get("conformance_suites",[])),
            "uncertainty":[{"scope":"empirical product quality","status":"unverified"}]}
        # Every ordinary executable candidate needs the exact owned root at
        # the private stage/readback boundary, not just profiles whose own
        # programs already reference the profile object.
        result["profile_id"] = assembly.identity("asterion.profile")
        if item.derivative == "E09":
            result["provider_models"] = deepcopy(configuration["provider_models"])
        return result
