"""Publish exact original backing into an existing independently authored K01 plate."""
from copy import deepcopy

from .knowledge_providers import (At,Both,C,Call,Entries,Filter,I,L,Len,List,Map,Merge,Obj,Program,Q,R,Require,T,V,
    at_pointer,fail,ordinary_contract)
from .owned.creator_character_elements import materialize_plate_bitmaps,prepare_plate_bitmap_rows
from .owned.knowledge_reconstruction_native import All,G
from .owned.production_native import native_invocation,resource_functions

STAGE="character.plate.stage-original-backing"
RECONCILE="character.plate.reconcile-original-backing"
READ="character.plate.read-original-backing"
FIELD="independentOriginalBacking"
SCHEMA="asterion.character-grounded-independent-plate-backing/1"
BITMAP_SLOT="asterion.original-character-plate-png-slot/1"
DOMAIN="K01-signed-original-backed-independent-plate/v1"
DRAWING_FIELDS=("kind","independent","title","width","height","extent","paths","layers","regions","background",
    "palette","legend","frame","units","construction","transform","opacity","blend")


def _prepare(assembly,spec,character,authorized,representations,feature_ids):
    if not isinstance(spec,dict) or spec.get("schema")!="asterion.character-independent-plate-originals/1":
        fail("invalid_character_plate_backing","An existing authored K01 plate needs a signed original backing contract")
    maximum=spec.get("maximumEncodedBytes")
    pixels=spec.get("maximumDecodedPixels")
    samples=spec.get("maximumPointSamples")
    plates=spec.get("plates")
    if (type(maximum) is not int or not 24<=maximum<=64<<20 or type(pixels) is not int or not 1<=pixels<=67108864
            or type(samples) is not int or not 2<=samples<=32768 or not isinstance(plates,dict) or not 1<=len(plates)<=128):
        fail("invalid_character_plate_backing","Bound actual original bytes, decoded pixels, semantic observations and plate count")
    occupied=set();catalog={};remaining=maximum
    for label,row in plates.items():
        if not isinstance(label,str):
            fail("invalid_character_plate_backing","An actual named authored plate representation is required")
        identity=representations.get(label)
        role="character.details" if label.startswith("detail/") else "character."+label
        if (not isinstance(row,dict) or set(row)!={"originalBitmapLayers","semanticWitnesses"}
                or label not in ("canonical","clinical") and not label.startswith("detail/")
                or not identity or identity not in assembly.content.get(role,[])):
            fail("invalid_character_plate_backing","Bind an actual retained canonical, clinical or detail representation, not a projected 3D plate")
        record=assembly.records["objects"][identity];plate=record["payload"]
        extent=[plate.get("width"),plate.get("height")]
        if (any(type(v) is not int or v<=0 for v in extent) or extent[0]*extent[1]>pixels or plate.get("units")!="px"
                or not isinstance(plate.get("frame"),str) or not plate["frame"] or plate.get("resource")
                or plate.get("independent") is False or plate.get("construction",{}).get("method") in ("crop","project-3d","render-3d")
                or plate.get("transform") or FIELD in plate):
            fail("invalid_character_plate_backing","The independent printable drawing needs a protected same-canvas native layout")
        lanes,remaining=prepare_plate_bitmap_rows(row["originalBitmapLayers"],authorized,occupied,
            lambda *_:None,remaining,slot_schema=BITMAP_SLOT)
        indexed={a["layer"]:a for a in lanes}
        layer_rows=plate.get("layers",[])
        for key,lane in indexed.items():
            found=[a for a in layer_rows if isinstance(a,dict) and a.get("id")==key]
            slot=lane["slot"]
            if (len(found)!=1 or found[0].get("registeredBitmapSource")!=slot or found[0].get("registeredBitmap") is not None
                    or found[0].get("transform") is not None or found[0].get("visible",True) is not True
                    or [slot["width"],slot["height"]]!=extent):
                fail("invalid_character_plate_backing","The bitmap needs its exact visible, untransformed, same-frame signed slot")
            lane["authoredLayer"]=deepcopy(found[0])
        observations=row["semanticWitnesses"]
        if not isinstance(observations,list) or not 1<=len(observations)<=4096:
            fail("invalid_character_plate_backing","Register actual editable semantic regions with independently observed interior and exterior pixels")
        seen=set();used_layers=set();work=0;links=[]
        for x in observations:
            if not isinstance(x,dict) or set(x)!={"feature","path","bitmapLayer","correspondenceEvidence","inside","outside"}:
                fail("invalid_character_plate_backing","An original-backed semantic path requires explicitly enrolled pixel and native-path evidence")
            feature=feature_ids.get(x["feature"],x["feature"])
            pointer=x["path"];lane=indexed.get(x["bitmapLayer"]);evidence=x["correspondenceEvidence"]
            if (feature not in character["features"] or not isinstance(pointer,str) or (feature,pointer) in seen or lane is None
                    or evidence not in authorized or evidence in {a["slot"]["evidenceRoot"] for a in lanes}):
                fail("invalid_character_plate_backing","The authored feature correspondence is separate from the original bitmap's evidence")
            atoms=pointer.split("/")[1:]
            top=len(atoms)==2 and atoms[0]=="paths" and atoms[1].isdigit()
            layered=len(atoms)==4 and atoms[0]=="layers" and atoms[1].isdigit() and atoms[2]=="paths" and atoms[3].isdigit()
            if not (top or layered):
                fail("invalid_character_plate_backing","Select an exact existing authored editable vector path")
            path=at_pointer(plate,pointer)
            parent=layer_rows[int(atoms[1])] if layered and int(atoms[1])<len(layer_rows) else {}
            if (not isinstance(path,dict) or not path.get("id") or not(path.get("points") or path.get("commands"))
                    or path.get("closed") is not True or path.get("visible",True) is not True
                    or any(a in path for a in ("transform","clip","mask","resource","registeredBitmap"))
                    or parent.get("visible",True) is not True or any(a in parent for a in ("transform","clip","mask"))):
                fail("invalid_character_plate_backing","No hidden, transformed or raster-only locus can prove a registered editable region")
            matches=[edge for edge in character["correspondences"] if edge["feature"]==feature
                and edge["representation"]==identity and edge.get("frame")==plate["frame"]
                and edge.get("locator",{}).get("path")==pointer and evidence in edge.get("evidence",())]
            if len(matches)!=1:
                fail("invalid_character_plate_backing","An existing exact canonical semantic correspondence with distinct authority is required")
            seen.add((feature,pointer));used_layers.add(x["bitmapLayer"])
            all_points=set();bound=[]
            for role_ in ("inside","outside"):
                points=x[role_]
                if not isinstance(points,list) or not points:
                    fail("invalid_character_plate_backing","Each path needs distinct inside and outside original observations")
                for point in points:
                    if not isinstance(point,dict) or set(point)!={"pixel","rgba"}:
                        fail("invalid_character_plate_backing","Signed observed original PNG pixel and exact RGBA are both mandatory")
                    xy=point["pixel"];rgba=point["rgba"]
                    if (not isinstance(xy,list) or len(xy)!=2 or any(type(v) is not int or not 0<=v<limit for v,limit in zip(xy,extent))
                            or tuple(xy) in all_points or not isinstance(rgba,list) or len(rgba)!=4
                            or any(type(v) is not int or not 0<=v<=255 for v in rgba)
                            or role_=="inside" and rgba[3]==0):
                        fail("invalid_character_plate_backing","Original semantic witness must be a distinct valid same-canvas pixel")
                    all_points.add(tuple(xy));bound.append({**point,"membership":role_})
            work+=len(bound)
            if work>samples:
                fail("invalid_character_plate_backing","The exact plate's total measured semantic samples exceed its admitted grant")
            links.append({"feature":feature,"path":pointer,"pathId":path["id"],"bitmapLayer":x["bitmapLayer"],
                "correspondenceEvidence":evidence,"authoredPath":deepcopy(path),"witnesses":bound})
        if used_layers!=set(indexed):
            fail("invalid_character_plate_backing","Every enrolled original bitmap must contribute actual semantic alignment")
        catalog[label]={"object":identity,"role":role,"frame":plate["frame"],"extent":extent,"originalBitmapLayers":lanes,
            "links":links,"evidence":sorted({r["correspondenceEvidence"] for r in links}|{a["slot"]["evidenceRoot"] for a in lanes})}
    return catalog,pixels,samples


def install(assembly,spec,character,authorized,representations,feature_ids):
    if spec is None:
        return
    catalog,pixels,samples=_prepare(assembly,spec,character,authorized,representations,feature_ids)
    ns=assembly.namespace;profile=assembly.identity("asterion.profile")
    assembly.program("character.plate.verify-backing-pixels",{"schema":"asterion.codec/1","format":"png-pixels",
        "maximumPixels":pixels,"maximumPointSamples":samples},ordinary_contract("character","original-plate-pixel-witness",
            ["bytes","points"],["width","height","samples","sourceSha256"]),kernel="media.decode")
    bitmap_decode=assembly.operation("character.plate.verify-backing-pixels")
    objects=[entry["object"] for entry in catalog.values()]
    for object_id in objects:
        assembly.records["objects"][object_id]["payload"][FIELD]={"schema":SCHEMA,"state":"unacquired"}
    functions=resource_functions()
    cfg=V("plateScope");q=V("record")
    id_=G(cfg,"/object");links=G(cfg,"/links");asset=V("plate")
    receipt_pointer="/"+FIELD
    query={"op":"native.query","request":R(operation=C("get"),kind=C("objects"),revision=C("self"),
        id=id_,pointer=C("/payload"))}
    read=L([("page",query)],G(At(Require(Both(G(V("page"),"/complete"),Q("eq",Len(G(V("page"),"/records")),C(1))),
        G(V("page"),"/records"),"one-exact-authored-independent-Character-plate"),C(0)),"/value"))
    functions["plateBacking.read"]={"parameters":["plateScope"],"body":read}
    function_scope=At(C(catalog),G(I("/request"),"/plate"))
    stage=L([("plateScope",function_scope),("plate",Call("plateBacking.read",cfg))],R(
        patch=R(namespace=C(ns),expected_revision=I("/revision"),targets=List(R(kind=C("objects"),id=id_,
            pointer=C("/payload/"+FIELD),expected=G(asset,receipt_pointer),
            replacement=R(schema=C(SCHEMA),state=C("owner-original-backing-request"),plate=G(I("/request"),"/plate")),
            authority=C(ns),evidence=G(cfg,"/evidence"))),preconditions=C([]),protected=C({}),
            reconciliation=C([RECONCILE]),effects=C(["edit:local-knowledge"]),retention=C("local"),
            interpreted_intent=C("Retain the exact observed original backing without replacing native Character paths")),
        state=C("ready-to-stage-owner-signed-native-patch"),published=C(False),canonicalMutation=C(False)))
    assembly.program(STAGE,Program(stage,functions),ordinary_contract("character","plate-stage-original-backing",
        ["request","revision"],["patch","state","published","canonicalMutation"]),dependencies=objects)
    candidate=I("/candidate");before=I("/before")
    changed=Filter(Entries(C(catalog)),Q("in",G(At(V("item"),C(1)),"/object"),I("/affected")))
    link=V("link");obs=V("sample");bitmap=V("layerBitmap");decoded=V("decoded")
    # One still source decode per admitted backing, not one whole canvas per feature.
    layer=V("lane")
    backing_lanes=G(cfg,"/originalBitmapLayers")
    layer_links=Filter(links,Q("eq",G(V("item"),"/bitmapLayer"),G(layer,"/layer")))
    from .owned.knowledge_reconstruction_native import Flat
    witnesses=V("witnesses")
    observation_pixels=Map(witnesses,G(V("item"),"/pixel"))
    png_check=L([("witnesses",Flat(Map(layer_links,G(V("item"),"/witnesses")))),
        ("matches",Filter(G(V("grounded"),"/native/layers"),Q("eq",G(V("item"),"/id",None),G(layer,"/layer")))),
        ("layerBitmap",G(At(Require(Q("eq",Len(V("matches")),C(1)),V("matches"),
            "one-materialized-registered-Character-backing"),C(0)),"/registeredBitmap")),
        ("decoded",G(native_invocation(ns,bitmap_decode,R(bytes=G(bitmap,"/bytes"),points=observation_pixels)),"/result")),
    ],Require(Both(Q("eq",G(decoded,"/sourceSha256"),G(layer,"/slot/sha256")),
        Q("eq",List(G(decoded,"/width"),G(decoded,"/height")),G(cfg,"/extent")),
        Q("eq",G(decoded,"/samples"),Map(witnesses,R(point=G(obs,"/pixel"),rgba=G(obs,"/rgba")),"sample"))),
        R(layer=G(layer,"/layer"),sourceSha256=G(decoded,"/sourceSha256"),exactOriginalSamples=G(decoded,"/samples")),
        "actual-signed-inside-and-outside-original-Character-png-witnesses"))
    current_path={"op":"get","value":asset,"path":G(link,"/path")}
    # The pointers and actual expected authored paths are compiler-owned; the
    # path lookup term does not depend on caller-supplied JSON during stage.
    path_check=Map(links,Require(Both(Q("eq",current_path,G(link,"/authoredPath")),G(
        {"op":"media.verify-plate-coverage","request":R(path=current_path,width=At(G(cfg,"/extent"),C(0)),
            height=At(G(cfg,"/extent"),C(1)),witnesses=Map(G(link,"/witnesses"),R(pixel=G(obs,"/pixel"),
                radius=C(0),membership=G(obs,"/membership")),"sample"))},"/complete")),
        R(feature=G(link,"/feature"),path=G(link,"/path"),pathId=G(link,"/pathId"),bitmapLayer=G(link,"/bitmapLayer"),
            correspondenceEvidence=G(link,"/correspondenceEvidence"),insideAndOutsideNativePixelsChecked=C(True)),
        "existing-actually-editable-Character-semantic-path-with-independent-membership"),"link")
    selected_drawing=lambda body: Obj(Filter(Entries(body),Q("in",At(V("item"),C(0)),C(list(DRAWING_FIELDS)))))
    drawn=Merge(selected_drawing(G(V("grounded"),"/native")),R(kind=C("native-illustration"),independent=C(True)))
    observed=R(originalBitmapProvenance=G(V("grounded"),"/provenance"),exactPixelEvidence=V("pngs"),
        semanticPaths=V("checkedPaths"),frame=G(cfg,"/frame"),extent=G(cfg,"/extent"),independent2D=C(True),canonicalMutation=C(False))
    receipt=lambda next_,derived=False:R(complete=C(True),valid=C(True),candidate=next_,originalBackedPlatePublished=C(derived),
        canonicalIdentityAssigned=C(False))
    expected=R(schema=C(SCHEMA),state=C("owner-original-backing-request"),plate=V("designation"))
    prior=V("priorRecord")
    without_receipt=lambda p:Merge(p,R(**{FIELD:C(None)}))
    a=G(q,"/payload")
    protected=Both(Q("eq",without_receipt(a),without_receipt(G(prior,"/payload"))),
        Q("eq",Merge(q,R(payload=C(None))),Merge(prior,R(payload=C(None)))),
        Q("eq",I("/affected"),List(id_)))
    receipt_evidence=G(a,receipt_pointer+"/evidence")
    require_signed=Both(Q("eq",G(a,receipt_pointer+"/schema"),C(SCHEMA)),
        Q("eq",G(a,receipt_pointer+"/state"),C("retained-verified-independent-original-backing")),
        Q("eq",G(a,receipt_pointer+"/digest"),{"op":"digest","domain":DOMAIN,
            "value":R(plate=without_receipt(a),evidence=receipt_evidence)}),
        All(links,Q("eq",{"op":"get","value":a,"path":G(V("item"),"/path")},G(V("item"),"/authoredPath"))))
    actual_bitmap_slot=Filter(G(asset,"/layers"),Q("eq",G(V("item"),"/id",None),G(layer,"/layer")))
    exact_original_canvas=Both(Q("eq",G(asset,"/frame"),G(cfg,"/frame")),Q("eq",G(asset,"/units"),C("px")),
        Q("eq",List(G(asset,"/width"),G(asset,"/height")),G(cfg,"/extent")),
        All(backing_lanes,L([("lane",V("item")),("actualBitmapSlot",actual_bitmap_slot)],
            Q("eq",V("actualBitmapSlot"),List(G(layer,"/authoredLayer"))))))
    acquire=Require(Both(protected,Q("eq",G(a,receipt_pointer),expected)),L([
        ("plate",G(prior,"/payload")),
        ("canvas",Require(exact_original_canvas,C(True),"actual-untransformed-independent-original-backing-canvas-unchanged")),
        ("grounded",materialize_plate_bitmaps(asset,cfg)),
        ("pngs",Map(backing_lanes,png_check,"lane")),("checkedPaths",path_check),
        ("nativeProof",{"op":"media.verify-independent-element-plate","native":drawn}),
        ("base",Merge(G(V("grounded"),"/native"),R(**{FIELD:C(None)}))),
        ("proof",observed),
        ("release",R(schema=C(SCHEMA),state=C("retained-verified-independent-original-backing"),
            digest={"op":"digest","domain":DOMAIN,"value":R(plate=V("base"),evidence=V("proof"))},evidence=V("proof"))),
        ("saved",Merge(q,R(payload=Merge(V("base"),R(**{FIELD:V("release")}))))),
        ("next",Merge(candidate,R(objects=Merge(G(candidate,"/objects"),Obj(List(List(id_,V("saved")))))))),
    ],receipt(V("next"),True)),"only-publish-the-actual-signed-original-backing-and-frozen-authored-paths")
    role={"stage":STAGE,"read":READ,"plateObjects":objects,"schema":SCHEMA}
    profile_data=G(At(G(candidate,"/objects"),C(profile)),"/payload/data")
    forward=L([("targets",changed)],Require(Q("le",Len(V("targets")),C(1)),
        T(Q("eq",Len(V("targets")),C(0)),receipt(candidate),L([
            ("selected",At(V("targets"),C(0))),("designation",At(V("selected"),C(0))),("plateScope",At(V("selected"),C(1))),
            ("record",At(G(candidate,"/objects"),id_)),("priorRecord",At(G(before,"/objects"),id_)),
        ],T(Q("eq",G(a,receipt_pointer+"/state"),C("owner-original-backing-request")),acquire,
            Require(Both(require_signed,T(Q("eq",G(candidate,"/revision"),G(before,"/revision")),
                Q("eq",a,G(prior,"/payload")),C(True))),receipt(candidate),
                "actual-reopened-independent-original-backed-Character-paths")))),
        "select-one-exact-independent-plate-per-owner-publication"))
    guarded=Require(T(Q("in",C(profile),I("/affected")),Both(
        Q("eq",G(profile_data,"/retainedIndependentPlateBackings"),C(role)),Q("in",C(RECONCILE),G(profile_data,"/mandatoryReconciliation"))),
        C(True)),forward,"preserve-ordinary-Character-plate-backing-authority")
    assembly.program(RECONCILE,Program(guarded,functions),ordinary_contract("character","plate-reconcile-original-backing",
        ["before","candidate","affected"],["complete","valid","candidate","originalBackedPlatePublished","canonicalIdentityAssigned"]),
        dependencies=[*objects,{"table":"mechanisms","id":bitmap_decode}])
    assembly.data["retainedIndependentPlateBackings"]=role
    assembly.data["mandatoryReconciliation"]=sorted(set([*assembly.data.get("mandatoryReconciliation",[]),RECONCILE]))
    current=L([("plateScope",function_scope),("record",R(payload=Call("plateBacking.read",cfg)))],
        Require(require_signed,R(native=a,proof=G(a,receipt_pointer+"/evidence"),sourceObject=id_,
            receiverTrainingRequired=C(False),canonicalMutation=C(False)),"offline-read-exact-original-backed-editable-Character-plate"))
    assembly.program(READ,Program(current,functions),ordinary_contract("character","plate-read-original-backing",
        ["request"],["native","proof","sourceObject","receiverTrainingRequired","canonicalMutation"]),dependencies=objects)
