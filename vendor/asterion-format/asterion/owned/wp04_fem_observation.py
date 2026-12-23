"""Independently reopen D09's actual retained FEM edge and explicit GLB surface."""
from fractions import Fraction

from .native_experiments import exact_pointer
from .wp04_depth_observation import fail, number, vec


def observe_d09_field_crossing(native, decoded, model, budget):
    fields={"step","componentReport","component","edgeMetres","fieldTolerance","positionToleranceMetres"}
    if not isinstance(model,dict) or set(model)!=fields:
        fail("D09 requires a frozen worked cell from the actual reconstruction")
    step=model["step"]
    name=model["component"]
    if (not isinstance(step,str) or not (step=="reconstruct" or step.startswith("reconstruct:"))
            or not isinstance(name,str) or not name):
        fail("D09 worked field edge must address the actual named reconstruction")
    receipt=native.get("steps",{}).get(step)
    if not isinstance(receipt,dict) or receipt.get("observation",{}).get("operation") not in ("nativeInvoke","derivativeInvoke"):
        fail("D09 worked field requires an actual native reconstruction dispatch")
    report=exact_pointer(receipt.get("result"),model["componentReport"])
    if not isinstance(report,dict) or report.get("component")!=name:
        fail("D09 retained field belongs to a different explicit component")
    field=report.get("field")
    surface=report.get("surface")
    domain=report.get("domain")
    if (not isinstance(field,dict) or field.get("schema")!="asterion.screened-poisson-field/1"
            or field.get("coordinates")!="normalized owned domain cube"
            or not isinstance(surface,dict) or number(surface.get("chosenIsovalue"))!=Fraction(1,2)
            or not isinstance(domain,dict)):
        fail("D09 actual reconstruction did not retain the chosen half-isovalue FEM field")
    extent=field.get("latticeExtent")
    nodes,values,tets=(field.get(k) for k in ("nodes","values","tetrahedra"))
    if (type(extent) is not int or not 1<=extent<2**32 or
            not all(isinstance(s,list) and s for s in (nodes,values,tets)) or len(nodes)!=len(values)):
        fail("D09 actual FEM lattice or scalar roster is incomplete")
    origin=vec(domain.get("origin"),3)
    size=number(domain.get("size"))
    if size<=0:
        fail("D09 actual FEM metric field has no positive domain extent")
    edge=model["edgeMetres"]
    if not isinstance(edge,list) or len(edge)!=2:
        fail("D09 requires two independently selected metric edge endpoints")
    a,z=(vec(p,3) for p in edge)
    tolerance=number(model["positionToleranceMetres"])
    value_tolerance=number(model["fieldTolerance"])
    if (not 0<tolerance<=Fraction(1,1000) or not 0<value_tolerance<=Fraction(1,200)
            or abs(a[0]-Fraction(3,50))>Fraction(1,10**9)
            or abs(z[0]-Fraction(2,25))>Fraction(1,10**9)
            or a[1:]!=z[1:]):
        fail("D09 independent cell does not freeze the prescribed metric geometry/calibration")
    # Recover actual adjacent lattice nodes; keep only the two candidates.
    # This never accepts two close but unrelated field samples.
    coordinate_tolerance=Fraction(1,10**9)
    found=[None,None]
    for i,node in enumerate(nodes):
        budget.charge(work=64)
        if not isinstance(node,list) or len(node)!=3 or any(type(v) is not int or not 0<=v<=extent for v in node):
            fail("D09 retained field includes malformed lattice coordinates")
        point=tuple(o+size*Fraction(n,extent) for o,n in zip(origin,node,strict=True))
        for j,wanted in enumerate((a,z)):
            if all(abs(x-y)<=coordinate_tolerance for x,y in zip(point,wanted,strict=True)):
                if found[j] is not None:
                    fail("D09 frozen location identifies ambiguous actual FEM nodes")
                found[j]=(i,point,number(values[i]))
    if any(v is None for v in found):
        fail("D09 actual FEM field does not contain both frozen fitting coordinates")
    (lo,p,f),(hi,q,g)=found
    adjacent=False
    for tet in tets:
        budget.charge(work=32)
        if (not isinstance(tet,list) or len(tet)!=4 or any(type(v) is not int or not 0<=v<len(nodes) for v in tet)
                or len(set(tet))!=4):
            fail("D09 actual retained field contains an invalid tetrahedron")
        if lo in tet and hi in tet:
            adjacent=True
    if not adjacent or abs(f-Fraction(4,5))>value_tolerance or abs(g-Fraction(1,5))>value_tolerance:
        fail("D09 actual adjacent scalar field does not match the independently frozen worked edge")
    t=(Fraction(1,2)-f)/(g-f)
    point=tuple(x+t*(y-x) for x,y in zip(p,q,strict=True))
    if abs(point[0]-Fraction(7,100))>tolerance:
        fail("D09 actual edge crossing did not recover the independently expected .07 m feature")
    nodes_by_index=decoded["document"]["nodes"]
    matches=0
    squared=tolerance*tolerance
    nearest=None
    for mesh in decoded["poses"][0]["primitives"]:
        budget.charge(work=32)
        if (type(mesh.get("node")) is not int or not 0<=mesh["node"]<len(nodes_by_index)
                or nodes_by_index[mesh["node"]].get("name")!=name):
            continue
        if mesh.get("mode")!=4:
            fail("D09 explicit named Poisson surface is not an active triangle mesh")
        indices,positions=mesh["actualIndices"],mesh["actualPositions"]
        for index in indices:
            budget.charge(work=64)
            if type(index) is not int or not 0<=index<len(positions):
                fail("D09 explicit reopened surface has invalid active incidence")
            distance=sum((x-y)**2 for x,y in zip(vec(positions[index],3),point,strict=True))
            if nearest is None or distance<nearest:
                nearest=distance
            if distance<=squared:
                matches+=1
    if not matches:
        fail("D09 independently reopened named triangles did not retain the worked field crossing")
    return {"actualAdjacentLatticeNodes":[lo,hi],"actualFittedPotential":[float(f),float(g)],
            "actualIsoCrossingMetres":list(map(float,point)),"actualIncidencesWithinTolerance":matches,
            "actualNearestSquaredErrorMetres2":float(nearest)}
