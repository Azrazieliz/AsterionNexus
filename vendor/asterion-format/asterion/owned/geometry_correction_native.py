"""Exact pinned editing of E03 native surface regions."""
from .construction_native import and_,or_
from .production_native import length, scoped_request
from .resolver_native import at, bind, branch, compare, const, filter_, function, get, map_, record, require, var


CHARACTER_RIG_MATERIAL_STATE="material-only-exact-inherited-character-rig"


def inherited_character_rig_functions(character_producer):
    """No new fit or independent pose is manufactured for a material-only change."""
    old,current,edit,scope=map(var,("original","current","edit","scope"))
    prior_asset=get(old,"/asset")
    old_source=get(prior_asset,"/nativeCharacterSource",None)
    current_source=get(current,"/nativeCharacterSource",None)
    evidence=get(old,"/postRetopologyRigVerification",None)
    exact_scene_core=lambda source: {"op":"object","entries":filter_(
        {"op":"entries","value":source},"pair",
        compare("eq",compare("in",at(var("pair"),const(0)),const(["materials","components"])),const(False)))}
    exact_component_core=lambda component:{"op":"object","entries":filter_(
        {"op":"entries","value":component},"pair",
        compare("eq",compare("in",at(var("pair"),const(0)),const(["material","faceMaterials"])),const(False)))}
    parts=get(prior_asset,"/components")
    current_parts=get(current,"/components")
    listed=lambda source:map_(source,"part",exact_component_core(var("part")))
    adopted=and_(
        compare("eq",get(scope,"/mode",None),const("material")),
        compare("ne",old_source,const(None)),
        compare("gt",length(get(prior_asset,"/joints",[])),const(0)),
        compare("eq",length(get(old,"/rigRequirements/poses",[])),const(0)),
        or_(compare("eq",get(old,"/surfaceProducer",None),const(character_producer)),
            compare("eq",get(evidence,"/state",None),const(CHARACTER_RIG_MATERIAL_STATE))))
    comparison=and_(
        compare("eq",get(old,"/exportVerification/state",None),const("verified-structure")),
        compare("eq",get(old,"/exportVerification/explicitGeometryReopened",None),const(True)),
        compare("eq",get(old_source,"/receiverTrainingRequired",None),const(False)),
        compare("eq",length(get(old_source,"/candidateDigest","")),const(64)),
        compare("eq",length(get(old_source,"/bindingGeometryDigest","")),const(64)),
        compare("eq",old_source,current_source),
        compare("eq",get(edit,"/changedVertices",None),const(0)),
        compare("gt",length(get(edit,"/materialChanges",[])),const(0)),
        compare("eq",get(edit,"/untargetedState",None),const("exactly-retained")),
        compare("eq",exact_scene_core(prior_asset),exact_scene_core(current)),
        compare("eq",listed(parts),listed(current_parts)))
    witness=require(comparison,record(state=const(CHARACTER_RIG_MATERIAL_STATE),
        inheritedCharacterCandidateDigest=get(old_source,"/candidateDigest"),
        inheritedGeometryDigest=get(old_source,"/bindingGeometryDigest"),
        unchangedNativeGeometryAndRigDigest={"op":"digest","domain":"E03-material-edit-unchanged-k01-geometry-and-rig/v1",
            "value":record(scene=exact_scene_core(current),components=listed(current_parts))},
        scopedMaterialsChanged=const(True),originalRigAndSkinAreUnchanged=const(True),
        newPoseEvidenceClaimed=const(False),acquisitionPerformed=const(False),canonicalWrite=const(False)),
        "only a proved material-only correction can retain an unmodified exact signed Character rig")
    return {
        "surface.inherited-character-rig-material-applies":function(["original","current","edit","scope"],adopted),
        "surface.verify-unchanged-character-rig-material":function(["original","current","edit","scope"],witness),
    }


def edit_source_functions(namespace, operation, *, staged_depth=None, stereo=None, character=None, assembly=None):
    edit, handle, prior = map(var, ("edit","handle","prior"))
    ordinary=compare("eq",get(prior,"/surfaceProducer"),const(operation))
    admitted=ordinary if staged_depth is None else or_(ordinary,and_(
        compare("eq",get(prior,"/surfaceProducer"),const(staged_depth)),
        compare("eq",get(prior,"/recoverabilityEvidence/taskBound",False),const(True)),
        compare("eq",get(prior,"/directOriginalDepthConstruction",False),const(True))))
    if stereo is not None:
        admitted=or_(admitted,and_(compare("eq",get(prior,"/surfaceProducer"),const(stereo)),
            compare("ne",get(prior,"/stereoEvidence/calibration",None),const(None))))
    if character is not None:
        admitted=or_(admitted,and_(compare("eq",get(prior,"/surfaceProducer"),const(character)),
            compare("ne",get(prior,"/nativeCharacterSource/candidateDigest",None),const(None)),
            compare("eq",get(prior,"/nativeCharacterSource/receiverTrainingRequired",None),const(False))))
    if assembly is not None:
        admitted=or_(admitted,and_(compare("in",get(prior,"/surfaceProducer"),const([assembly] if isinstance(assembly,str) else assembly)),
            compare("eq",get(prior,"/nativeAssembly/schema",None),const("asterion.native-axis-assembly/1"))))
    return {"surface.closed-original-replay":closed_original_replay(), "surface.edit.source":function(["edit"],bind([
        ("schema",require(compare("eq",get(edit,"/schema"),const("asterion.surface-correction/1")),
            const(True),"typed-local-surface-correction")),
        ("handle",get(edit,"/source")),
        ("owner",require(and_(compare("eq",get(handle,"/namespace"),const(namespace)),
            compare("ne",get(handle,"/revision"),const("self"))),const(True),"exact-earlier-native-surface-revision")),
        ("loaded",{"op":"native.query","request":scoped_request(handle,operation=const("get"),kind=const("objects"),
            id=get(handle,"/object"),pointer=const("/payload"))}),
        ("prior",get(at(require(and_(get(var("loaded"),"/complete"),compare("eq",length(get(var("loaded"),"/records")),const(1))),
            get(var("loaded"),"/records"),"complete-authorized-native-surface-source"),const(0)),"/value")),
    ],require(and_(admitted,
        compare("eq",get(prior,"/exportVerification/state"),const("verified-structure"))),prior,
        "edit-source-must-be-the-actual-structurally-observed-E03-construction")))}

def closed_original_replay():
    """Only an exact, scoped deliberate redesign may retire current depth claims.

    Other original observation components stay active and must be checked
    against the independently reopened conventional geometry on every edit.
    """
    witness, departure, regions = map(var, ("witness","departure","regions"))
    proposed=get(departure,"/components")
    current=map_(get(witness,"/components"),"row",get(var("row"),"/component"))
    targets=map_(regions,"row",get(var("row"),"/component"))
    items=var("components")
    row=var("row")
    reject=filter_(items,"row",compare("eq",and_(compare("in",row,targets),compare("in",row,current)),const(False)))
    active=filter_(get(witness,"/components"),"row",compare("eq",compare("in",get(row,"/component"),items),const(False)))
    selected=bind([
        ("schema_ok",require(and_(
            compare("eq",get(departure,"/schema",None),const("asterion.closed-original-design-departure/1")),
            compare("ne",{"op":"normalize","value":get(departure,"/reason",""),"trim":True},const("")),
            compare("eq",get(witness,"/schema",None),const("asterion.closed-depth-export-evidence/1")),
            compare("eq",get(departure,"/closedWitnessDigest",None),{"op":"digest","value":witness})),
            const(True),"deliberate-closed-original-redesign-requires-exact-current-witness-and-reason")),
        ("components",require(and_(compare("gt",length(proposed),const(0)),
            compare("eq",length({"op":"unique","value":proposed}),length(proposed))),
            proposed,"explicit-distinct-design-departure-components")),
        ("scoped",require(compare("eq",length(reject),const(0)),const(True),
            "can-only-retire-depth-claims-for-explicitly-edited-components")),
        ("remaining",active),
    ],branch(compare("eq",length(var("remaining")),const(0)),const(None),
        record(schema=const("asterion.closed-depth-export-evidence/1"),components=var("remaining"))))
    return function(["witness","departure","regions"],branch(compare("eq",departure,const(None)),witness,selected))
