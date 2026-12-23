"""Ordinary E03 typed assembly construction, exact clearance and editable GLB."""
from copy import deepcopy
import math
import re

from ..knowledge_providers import Both,C,G,I,L,List,Merge,Program,Q,R,Require,V
from .contracts import OwnedFault
from .geometry_surface_native import surface_policy
from .production_native import native_invocation,native_result,uuid_functions


_METRIC_AXES={"rational-loft":{},"rational-patch":{"scaleX":("controlNetScale",0),"scaleY":("controlNetScale",1),"scaleZ":("controlNetScale",2)},"box":{"length":("dimensionsMetres",0),"width":("dimensionsMetres",1),"thickness":("dimensionsMetres",2)},
              "shaft":{"radius":("radiusMetres",None),"start":("startMetres",None),"end":("endMetres",None)},
              "sleeve":{"outsideRadius":("outerRadiusMetres",None),"boreRadius":("innerRadiusMetres",None),
                        "start":("startMetres",None),"end":("endMetres",None)}}
_METRIC_ID=re.compile(r"[A-Za-z][A-Za-z0-9_-]{0,62}\Z")


def enrolled_axis_assemblies(value,limits):
    """Signed defaults and contextual scalar controls, not caller JSON entry."""
    def fail():
        raise OwnedFault("invalid_resource_profile","Editable metric presets require stable actual parts, dimensions, and finite authored ranges")
    if value is None:
        return {}
    if not isinstance(value,dict) or not 1<=len(value)<=limits["components"]:
        fail()
    result={}
    for key, row in value.items():
        if (not isinstance(key,str) or not _METRIC_ID.fullmatch(key) or not isinstance(row,dict)
                or set(row)!={"title","assembly","controls"} or not isinstance(row["title"],str)
                or not 1<=len(row["title"])<=limits["label_bytes"]):
            fail()
        recipe=row["assembly"]
        if (not isinstance(recipe,dict) or recipe.get("schema")!="asterion.native-axis-assembly/1"
                or not isinstance(recipe.get("components"),list) or not 1<=len(recipe["components"])<=limits["components"]):
            fail()
        parts={}
        for index,part in enumerate(recipe["components"]):
            if (not isinstance(part,dict) or not isinstance(part.get("id"),str)
                    or part["id"] in parts or not isinstance(part.get("shape"),str) or part["shape"] not in _METRIC_AXES):
                fail()
            parts[part["id"]]=(index,part)
        controls=row["controls"]
        if not isinstance(controls,list) or len(controls)>3*len(parts):
            fail()
        destinations=set()
        ids=set()
        enroll=[]
        def finite(n):
            return type(n) in (float,int) and (type(n) is not int or n.bit_length()<60) and math.isfinite(n)
        for control in controls:
            if (not isinstance(control,dict) or set(control)!={"id","label","part","measurement","minimum","maximum"}
                    or not isinstance(control["id"],str) or not _METRIC_ID.fullmatch(control["id"])
                    or control["id"] in (ids|{"revision","seed","assembly","instruction"})
                    or not isinstance(control["label"],str) or not 1<=len(control["label"])<=limits["label_bytes"]
                    or not isinstance(control["part"],str) or control["part"] not in parts
                    or not isinstance(control["measurement"],str)):
                fail()
            index,part=parts[control["part"]]
            rule=_METRIC_AXES[part["shape"]].get(control["measurement"])
            if rule is None or (index,rule) in destinations:
                fail()
            field,axis=rule
            initial=part.get(field)
            if axis is not None:
                if not isinstance(initial,list) or len(initial)!=3:
                    fail()
                initial=initial[axis]
            minimum,maximum=control["minimum"],control["maximum"]
            if (not all(map(finite,(minimum,maximum,initial))) or not minimum<=initial<=maximum
                    or minimum>=maximum or (field not in {"startMetres","endMetres"} and minimum<=0)):
                fail()
            destinations.add((index,rule));ids.add(control["id"])
            enroll.append((index,field,axis,{"id":control["id"],"label":control["label"],"type":"number",
                "units":"ratio" if field=="controlNetScale" else "metres","minimum":minimum,"maximum":maximum,"default":initial}))
        result[key]={"title":row["title"],"assembly":deepcopy(recipe),"controls":enroll}
    return result


def controlled_assembly(preset):
    if preset is None:
        return I("/assembly")
    recipe=preset["assembly"]
    fields={}
    for index,key,axis,control in preset["controls"]:
        bound=I("/"+control["id"])
        value=Require(Both(Q("ge",bound,C(control["minimum"])),Q("le",bound,C(control["maximum"]))),
                      bound,"actual signed metric assembly control must remain in its measured range")
        fields.setdefault(index,{}).setdefault(key,{})[axis]=value
    parts=[]
    for index,part in enumerate(recipe["components"]):
        changes={}
        for key,row in fields.get(index,{}).items():
            changes[key]=row[None] if None in row else List(*(row.get(i,C(component)) for i,component in enumerate(part[key])))
        parts.append(Merge(C(part),R(**changes)) if changes else C(part))
    return Merge(C(recipe),R(components=List(*parts)))

def axis_assembly_program(namespace,plan,operations):
    entries={key:operations[name] for key,name in plan["entries"].items()}
    p=surface_policy(plan["surface_preparation"])
    limits=plan["surface_limits"]
    construction_limits=C({"maximumFaces":min(p["maximumFaces"],limits["faces"]),
        "maximumVertices":min(p["maximumOutputVertices"],limits["vertices"]),
        "maximumComponents":min(p["maximumComponents"],limits["components"]),
        "maximumMaterials":limits["materials"],"maximumRingSegments":limits["faces"]//4})
    policy=C(p)
    def invoke(ident, **inputs):
        return G(native_invocation(namespace,entries[ident],R(**inputs)),"/result")
    body=L([
        ("request",controlled_assembly(plan.get("axis_assembly_preset"))),
        ("construction",{"op":"geometry.construct-axis-assembly","request":V("request"),"policy":construction_limits}),
        ("source",G(V("construction"),"/asset")),
        ("prepared",{"op":"geometry.prepare-retained-surface","asset":V("source"),"policy":policy}),
        ("asset",Require(Both(Q("eq",G(V("prepared"),"/state"),C("prepared")),
            Q("eq",G(V("construction"),"/canonicalWrite"),C(False))),G(V("prepared"),"/asset"),
            "actual authorized metric editable assembly and original parts")),
        ("requirements",Merge(G(V("prepared"),"/requirements"),R(radialInterfaces=G(V("construction"),"/radialInterfaces"),boundaryClearances=G(V("construction"),"/boundaryClearances"),verifyAuthoredRationalAssembly=V("request")))),
        ("clearance",{"op":"geometry.verify-radial-interfaces","asset":V("asset"),"requirements":V("requirements"),"policy":policy}),
        ("encoded",invoke("export",media=V("asset"))),
        ("decoded",invoke("export_decode",bytes=G(V("encoded"),"/bytes"))),
        ("same",Require(Q("eq",G(V("encoded"),"/sha256"),G(V("decoded"),"/sourceSha256")),C(True),
            "actual conventional assembly bytes must be independently reopened")),
        ("inspection",{"op":"geometry.verify-export","asset":V("asset"),"decoded":V("decoded"),
            "requirements":V("requirements"),"policy":policy}),
        ("verified",Require(Q("eq",G(V("inspection"),"/state"),C("verified-structure")),V("inspection"),
            "actual independently observed editable construction")),
    ],native_result("E03",namespace,plan,payload=Merge(V("asset"),R(nativeStateRetained=C(True),
            reconstructionStatus=C("authored-editable-metric-assembly"),independentGeometryVerification=C("pending-qualification"))),
        construction=R(asset=V("asset"),surfaceSourceAsset=V("source"),surfaceProducer=C(plan["operation"]),
            surfacePreparation=G(V("prepared"),"/observations"),surfaceRequirements=Merge(G(V("prepared"),"/requirements"),R(radialInterfaces=G(V("construction"),"/radialInterfaces"),boundaryClearances=G(V("construction"),"/boundaryClearances"))),
            rigRequirements=C({"components":[],"jointAnchors":[],"poses":[]}),nativeAssembly=V("request"),
            radialInterfaceVerification=V("clearance"),portPlacement=G(V("construction"),"/portPlacement"),exportVerification=V("verified"),depthSources=C([]),
            canonicalWrite=C(False),learnedProposalUsed=C(False),empiricalAcceptance=C("pending")),
        encoded=V("encoded"),format_="glb",medium="media:mesh",acquisition_state=C("authored_native_assembly_candidate")))
    return Program(body,uuid_functions())
