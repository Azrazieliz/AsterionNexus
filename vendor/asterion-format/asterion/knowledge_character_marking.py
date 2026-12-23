"""Exact authority and native geometry for canonical marking attachments."""
from __future__ import annotations

from copy import deepcopy

from .knowledge_character_studies import _read, _source_path, _vector
from .knowledge_providers import (
    A, At, Both, C, Call, Entries, Either, Filter, Fold, G, I, L, Len, List,
    Map, Merge, Obj, Program, Q, R, Require, T, V, digest, fail, finite, keyed,
    ordinary_contract,
)


def prepare_attachment(model, native, character, features, allowed):
    if (not model.get("scope") or not model.get("evidence") or not set(model["evidence"]) <= set(allowed)
            or not model.get("frame") or model["frame"]!=native.get("frame") or native.get("units")!="m"):
        fail("unscoped_marking_attachment","An attachment requires an exact original mesh, chart, frame and authorized evidence")
    feature=features.get(model["feature"],model["feature"])
    if feature not in character["features"]:
        fail("unbound_marking_attachment","Native marking attachment must identify a canonical feature")
    target=deepcopy(model["source"])
    required=("coordinatePath","uncertaintyPath","framePath","unitsPath","sidePath","orientationPath")
    for field in required:
        target[field]=_source_path(target[field],features,feature)
    if (target.get("side") not in ("left","right") or target.get("orientation") is None
            or not target.get("frame") or not target.get("units")
            or any(target[key]!=_read(character,target[key+"Path"]) for key in ("frame","units","side","orientation"))):
        fail("unscoped_marking_attachment","The signed anatomical side and orientation must agree with the original")
    vertices,faces=native.get("vertices"),native.get("faces")
    triangle=model["triangle"]
    if not isinstance(vertices,list) or not isinstance(faces,list) or type(triangle) is not int or not 0<=triangle<len(faces):
        fail("unbound_marking_attachment","Native attachment must address a real oriented triangle")
    face=faces[triangle]
    if (not isinstance(face,list) or len(face)!=3 or len(set(face))!=3
            or any(type(i) is not int or not 0<=i<len(vertices) for i in face)):
        fail("unbound_marking_attachment","Every native triangle corner must exist and retain its original order")
    corners=model.get("orderedEdgeCorners")
    if (not isinstance(corners,list) or len(corners)!=2 or corners[0]==corners[1]
            or any(type(i) is not int or not 0<=i<3 for i in corners)):
        fail("invalid_marking_attachment_chart","Select the original two ordered endpoint corners")
    a,z=_vector(model["endpointChartCoordinates"],2,"native chart endpoint coordinates")
    if z<=a:
        fail("invalid_marking_attachment_chart","The authored directional chart must have increasing original endpoints")
    normal=_vector(model["positiveSideNormal"],3,"authored marking-side normal")
    tolerance=finite(model["maximumChartResidual"])
    minimum=finite(model["minimumOrientedArea"])
    if not any(normal) or tolerance<=0. or minimum<=0.:
        fail("invalid_marking_attachment_chart","Original chart needs distinct nondegenerate oriented geometry and independent residual limits")
    u=finite(_read(character,target["coordinatePath"]))
    sigma=finite(_read(character,target["uncertaintyPath"]))
    if sigma<0. or u-sigma<a or u+sigma>z:
        fail("invalid_marking_attachment_chart","Original uncertain extent must fit its admitted chart")
    matching=[edge for edge in character["correspondences"] if edge["feature"]==feature and edge["representation"]==model["representation"]
        and edge.get("locator",{}).get("kind")=="triangle-barycentric" and edge.get("locator",{}).get("triangle")==triangle
        and edge.get("scope")==model["scope"] and edge.get("frame")==model["frame"]]
    if len(matching)!=1 or not set(model["evidence"])<=set(matching[0].get("evidence",())):
        fail("unscoped_marking_attachment","The original exact mesh correspondence and its own authority must already exist")
    edge=matching[0]
    weights=_vector(edge["locator"].get("barycentric"),3,"original marking locator")
    i,j=corners
    if (any(not 0<=w<=1 for w in weights) or abs(sum(weights)-1.)>tolerance or weights[3-i-j]!=0.
            or abs(weights[i]*a+weights[j]*z-u)>tolerance):
        fail("invalid_marking_attachment_chart","Existing native locator does not represent the original canonical coordinate")
    return {"feature":feature,"representation":model["representation"],"scope":model["scope"],"frame":model["frame"],
        "triangle":triangle,"triangleVertices":face,"orderedEdgeCorners":corners,"endpointChartCoordinates":[a,z],
        "positiveSideNormal":normal,"minimumOrientedArea":minimum,"maximumChartResidual":tolerance,"source":target,
        "evidence":sorted(set(model["evidence"])),"triggerPaths":sorted({target[k] for k in required}),
        "relationLabel":"character/correspondence/"+digest(edge)}


def model_functions(specification):
    functions={}
    for name,row in specification["models"].items():
        prefix="marking."+name
        mesh,knowledge=V("mesh"),V("knowledge")
        locator=V("locator")
        face=At(G(mesh,"/faces"),C(row["triangle"]))
        vertices=Map(face,At(G(mesh,"/vertices"),V("item")))
        a,z=row["endpointChartCoordinates"]
        left,right=row["orderedEdgeCorners"]
        source=row["source"]
        begin,end=V("u"),V("sigma")
        sub=lambda u,v:List(*[A("sub",At(u,C(k)),At(v,C(k))) for k in range(3)])
        x,y=V("uEdge"),V("vEdge")
        normal=List(*[A("sub",A("mul",At(x,C(j)),At(y,C(k))),A("mul",At(x,C(k)),At(y,C(j))))
                      for j,k in ((1,2),(2,0),(0,1))])
        area=G({"op":"numeric.sum","values":List(*[A("mul",At(V("normal"),C(k)),C(row["positiveSideNormal"][k]))
                                                  for k in range(3)])},"/value")
        scope=L([("positions",vertices),("uEdge",sub(At(V("positions"),C(1)),At(V("positions"),C(0)))),
                 ("vEdge",sub(At(V("positions"),C(2)),At(V("positions"),C(0)))),("normal",normal)],
            Both(Q("eq",face,C(row["triangleVertices"])),Q("eq",G(mesh,"/frame"),C(row["frame"])),Q("eq",G(mesh,"/units"),C("m")),
                Q("ge",area,C(row["minimumOrientedArea"])),Q("eq",G(locator,"/triangle"),C(row["triangle"])),
                Q("eq",G(locator,"/kind"),C("triangle-barycentric")),
                *[Q("eq",G(knowledge,source[k+"Path"]),C(source[k])) for k in ("side","orientation","units","frame")],
                Q("ge",end,C(0.)),Q("ge",A("sub",begin,end),C(a)),Q("le",A("add",begin,end),C(z))))
        functions[prefix+".scope"]={"parameters":["mesh","knowledge","locator"],"body":
            L([("u",G(knowledge,source["coordinatePath"])),("sigma",G(knowledge,source["uncertaintyPath"]))],scope)}
        weights=List(*[A("sub",C(1.),V("weight")) if k==left else V("weight") if k==right else C(0.) for k in range(3)])
        functions[prefix+".move"]={"parameters":["mesh","knowledge","locator"],"body":
            Require(Call(prefix+".scope",mesh,knowledge,locator),
                L([("weight",A("div",A("sub",G(knowledge,source["coordinatePath"]),C(a)),C(z-a)))],
                    Merge(locator,R(barycentric=weights))),"actual-native-marking-side-topology-or-uncertainty-not-proved")}
        raw=G(locator,"/barycentric")
        mapped=A("add",A("mul",C(a),At(raw,C(left))),A("mul",C(z),At(raw,C(right))))
        # Indexed physical point in the unchanged independent mesh; each
        # channel comes from the actual original oriented incidence.
        physical=Map(C([0,1,2]),G({"op":"numeric.sum","values":Map(C([0,1,2]),A("mul",At(raw,V("j")),
            At(At(G(mesh,"/vertices"),At(face,V("j"))),V("axis"))),"j")},"/value"),"axis")
        functions[prefix+".position"]={"parameters":["mesh","locator"],"body":physical}
        functions[prefix+".check"]={"parameters":["mesh","knowledge","locator"],"body":
            Both(Call(prefix+".scope",mesh,knowledge,locator),Q("eq",Len(raw),C(3)),
                Q("eq",Len(Filter(raw,Both(Q("ge",V("item"),C(0.)),Q("le",V("item"),C(1.))))),C(3)),
                Q("eq",At(raw,C(3-left-right)),C(0.)),
                Q("le",A("abs",A("sub",G({"op":"numeric.sum","values":raw},"/value"),C(1.))),C(row["maximumChartResidual"])),
                Q("le",A("abs",A("sub",mapped,G(knowledge,source["coordinatePath"]))),C(row["maximumChartResidual"])))}
    return functions


def _match(edge,row):
    return Both(Q("eq",G(edge,"/feature"),C(row["feature"])),Q("eq",G(edge,"/representation"),C(row["representation"])),
                Q("eq",G(edge,"/scope"),C(row["scope"])),Q("eq",G(edge,"/locator/triangle",C(None)),C(row["triangle"])))


def _records(snapshot,table):
    source=G(snapshot,"/"+table,C({}))
    return T(G({"op":"match","value":source,"pattern":{"$var":"rows","$type":"array"}},"/matched"),
             source,Map(Entries(source),At(V("item"),C(1))))


def _read_record(snapshot,table,identity):
    fallback={"op":"native.query","request":R(operation=C("get"),kind=C(table),revision=C("self"),id=C(identity),limit=C(1))}
    return L([("rows",Filter(_records(snapshot,table),Q("eq",G(V("item"),"/id"),C(identity)))),
              ("rows",T(Q("eq",Len(V("rows")),C(0)),G(fallback,"/records"),V("rows")))],
            At(Require(Q("eq",Len(V("rows")),C(1)),V("rows"),"exact-independent-native-marking-record"),C(0)))


def compile_attachment_reconstruction(namespace,specification):
    functions=model_functions(specification)
    produced=[]
    for name,row in sorted(specification["models"].items()):
        prefix="marking."+name
        original=V("edge")
        produced.append(L([("edges",Filter(G(I("/candidate"),"/correspondences"),_match(V("item"),row))),
            ("edge",At(Require(Q("eq",Len(V("edges")),C(1)),V("edges"),"one-original-marking-correspondence"),C(0))),
            ("relation",_read_record(R(relations=I("/records")),"relations",row["relation"])),
            ("mesh",G(_read_record(R(objects=I("/records")),"objects",row["representation"]),"/payload")),
            ("locator",Call(prefix+".move",V("mesh"),I("/candidate"),G(original,"/locator"))),
            ("point",Call(prefix+".position",V("mesh"),V("locator")))],
            Require(Q("eq",G(V("relation"),"/authority"),C(namespace)),
                R(edge=Merge(original,R(locator=V("locator"))),original=original,
                   relation=Merge(V("relation"),R(payload=Merge(G(V("relation"),"/payload"),R(locator=V("locator"))))),
                   observation=R(feature=C(row["feature"]),representation=C(row["representation"]),location=V("point"),
                      retainedOrientedFace=C(row["triangleVertices"]),originalMeshEdited=C(False),evidence=C(row["evidence"]))),
                "native-marking-relation-write-authority")))
    workspace=V("rows")
    patched=Map(G(I("/candidate"),"/correspondences"),Fold(workspace,V("edge"),
        T(Q("eq",G(V("item"),"/original"),V("edge")),G(V("item"),"/edge"),V("acc"))),"edge")
    return Program(Require(Q("eq",G(I("/candidate"),"/nativeAttachmentCharts"),C(specification)),L([("rows",List(*produced))],
        R(knowledge=Merge(I("/candidate"),R(correspondences=patched)),
          records=R(objects=C({}),assertions=C({}),mechanisms=C({}),
              relations=Obj(Map(workspace,List(G(V("item"),"/relation/id"),G(V("item"),"/relation"))))),
          chunks=C([]),witnesses=Map(workspace,G(V("item"),"/observation")),uncertainty=C([]))),"current-owned-native-marking-charts"),functions)


def compile_attachment_verification(namespace,specification):
    functions=model_functions(specification)
    checks=[]
    for name,row in sorted(specification["models"].items()):
        prefix="marking."+name
        checks.append(L([("oldRelation",_read_record(I("/before"),"relations",row["relation"])),
            ("newRelation",_read_record(I("/candidate"),"relations",row["relation"])),
            ("oldMesh",_read_record(I("/before"),"objects",row["representation"])),
            ("newMesh",_read_record(I("/candidate"),"objects",row["representation"])),
            ("edges",Filter(G(I("/knowledge"),"/correspondences"),_match(V("item"),row))),
            ("edge",At(Require(Q("eq",Len(V("edges")),C(1)),V("edges"),"unique-staged-marking-correspondence"),C(0))),
            ("locator",G(V("edge"),"/locator"))],
            R(valid=Both(Q("eq",V("oldMesh"),V("newMesh")),Q("eq",G(V("newRelation"),"/authority"),C(namespace)),
                Q("eq",V("newRelation"),Merge(V("oldRelation"),R(payload=Merge(G(V("oldRelation"),"/payload"),R(locator=V("locator")))))),
                Call(prefix+".check",G(V("newMesh"),"/payload"),I("/knowledge"),V("locator"))),
              actualNativePoint=Call(prefix+".position",G(V("newMesh"),"/payload"),V("locator")),
              stableRelation=C(row["relation"]),physicalMeshUnchanged=C(True))))
    return Program(Require(Q("eq",G(I("/knowledge"),"/nativeAttachmentCharts"),C(specification)),L([("checks",List(*checks))],
        R(complete=C(True),valid=Q("eq",Len(Filter(V("checks"),Q("eq",G(V("item"),"/valid"),C(False)))),C(0)),
          checks=V("checks"),scope=C("original-oriented-native-mesh-marking-attachment"),empiricalIdentityAccepted=C(False))),
        "current-owned-native-marking-chart-verification"),functions)


def install_attachment_charts(assembly,character,representations,feature_ids,allowed):
    source=character.get("nativeAttachmentCharts")
    if source is None:
        return
    if source.get("schema")!="asterion.character-native-marking-charts/1":
        fail("invalid_marking_attachment_chart","Unknown independent native marking chart policy")
    models={};refs=[];writes=[];seen=set()
    for name,model in keyed(source["models"]).items():
        model=deepcopy(model)
        mesh=representations.get(model["representation"],model["representation"])
        if mesh not in set(representations.values()) or mesh not in assembly.records["objects"]:
            fail("unbound_marking_attachment","An actual independent Character mesh representation is required")
        model["representation"]=mesh
        prepared=prepare_attachment(model,assembly.records["objects"][mesh]["payload"],character,feature_ids,allowed)
        relation=assembly.identity(prepared.pop("relationLabel"))
        if relation in seen or relation not in assembly.records["relations"]:
            fail("unbound_marking_attachment_relation","Preserve the unique actual original correspondence record identity")
        seen.add(relation);prepared["relation"]=relation;models[name]=prepared
        refs.append({"table":"objects","id":mesh});writes.append({"table":"relations","id":relation})
    if not models:
        fail("unacquired_marking_attachment_chart","The enrolled native chart cannot be empty")
    specification={"schema":source["schema"],"models":models}
    character["nativeAttachmentCharts"]=specification
    assembly.program("character.markings.reattach",compile_attachment_reconstruction(assembly.namespace,specification),
        ordinary_contract("character","marking-reattach",["before","candidate","records","affected","allocated","seed"],
            ["knowledge","records","chunks","witnesses","uncertainty"]),dependencies=sorted({x["id"] for x in refs+writes}))
    assembly.program("character.markings.verify",compile_attachment_verification(assembly.namespace,specification),
        ordinary_contract("character","marking-verify",["before","candidate","knowledge","affected","witnesses"],
            ["complete","valid","checks","scope","empiricalIdentityAccepted"]),dependencies=sorted({x["id"] for x in refs+writes}))
    reconciliation=character.get("nativeReconciliation")
    if not reconciliation or not reconciliation.get("validator"):
        fail("unacquired_reconciliation","Marking charts do not replace the independently owned whole Character validator")
    rules=keyed(reconciliation["rules"]);reconciliation["rules"]=rules
    rule={"triggerPaths":sorted({p for m in models.values() for p in m["triggerPaths"]}),
        "operation":"character.markings.reattach","validator":"character.markings.verify","reads":refs+writes,"writes":writes,
        "dependencies":["native-buffer-shape"] if "native-buffer-shape" in rules else []}
    title="native-marking-attachment-charts"
    if title in rules and rules[title]!=rule:
        fail("native_reconciliation_collision","Character native attachment already has a competing revision rule")
    rules[title]=rule
