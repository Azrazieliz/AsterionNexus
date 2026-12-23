"""Independent exact continuous two/three-seat surface contact on original affine surfaces.

The enrolled case can translate a finite rigid support, with independent two-corner edge or three-corner face
compressive loads and optional common directed Coulomb slip. Inspect the
actual retained circuit, not a native solver's claim that its constraints
passed. Pressure or center of pressure is not identified.
"""
from fractions import Fraction
from itertools import product

from .conformance import rational, reserved
from .wp04_continuous_observation import _checked, _cubic, _number, fail
from .wp04_g06_swept_observation import (
    _cross, _dot, _gap_curves, _gap_proved, _pair_points, _partition, _policy, _prove_facet_area, _subtract,
)
from .wp04_depth_observation import cross, dot, sub


def _vector(value):
    if not isinstance(value, list) or len(value) != 3:
        fail("G06 edge contact needs actual finite world directions")
    return tuple(_checked(rational(v)) if isinstance(v,(dict,list)) else _number(v) for v in value)


def validate_edge_case(policy, motion):
    keys = {"sweep", "body", "support", "lanes", "normal", "slip", "coefficient"}
    if not isinstance(policy, dict) or set(policy) != keys:
        fail("G06 edge contact needs an independently frozen finite load and clearance scope")
    _policy(policy["sweep"])
    if policy["sweep"]["contacts"]:
        fail("continuous loaded edge witnesses cannot be replaced with a few timed collision keys")
    for role in ("body", "support"):
        value = policy[role]
        if (not isinstance(value, dict) or set(value) != {"component", "triangle"} or not isinstance(value["component"], str)
                or not value["component"] or type(value["triangle"]) is not int or value["triangle"] < 0):
            fail("exact original oriented body and support triangle identities are required")
    body, support = (policy[role]["component"] for role in ("body", "support"))
    if body == support or [body,support] not in policy["sweep"]["componentPairs"]:
        fail("the original body/support pair must be inside the complete independent facet scope")
    lanes = policy["lanes"]
    if (not isinstance(lanes, list) or len(lanes) not in (2,3) or any(not isinstance(lane, dict) or set(lane) != {"constraint", "corner"}
            or not isinstance(lane["constraint"], str) or not lane["constraint"] or type(lane["corner"]) is not int
            or not 0 <= lane["corner"] < 3 for lane in lanes)
            or len({lane["constraint"] for lane in lanes}) != len(lanes)
            or any(a["corner"]>=z["corner"] for a,z in zip(lanes,lanes[1:]))):
        fail("each of the actual finite edge or face corners must own its distinct ordered load identity")
    n, t, mu = _vector(policy["normal"]), _vector(policy["slip"]), _number(policy["coefficient"])
    if dot(n,n) != 1 or mu < 0 or (mu and (dot(t,t)!=1 or dot(n,t)!=0)) or (not mu and t!=(0,0,0)):
        fail("actual geometric and material axes need an independently normalized compatible directional cohort")
    if (motion.get("trajectory",{}).get("interpolation") not in ("linear","cubic-hermite")
            or any(motion.get(key) is not None for key in ("potentialRoot","massMatrix","viscousMetric","liquidChannel","initialContactImpact"))
            or motion.get("fixed") or not isinstance(motion.get("steps"), list)
            or any(step.get("forceRoots") is not None or step.get("boundaryContactImpact") is not None
                or step.get("damping") != 0 for step in motion["steps"])):
        fail("independent force oracle requires an actual affine inertial contact law without other unknown force sources")
    constraints = motion.get("constraints")
    if not isinstance(constraints,list) or len(constraints)!=len(lanes) or not all(isinstance(row,dict) for row in constraints):
        fail("separately identifiable original compressive seats are required, not interchangeable multipliers")
    by_id = {row["id"]: row for row in constraints}
    for lane in lanes:
        row = by_id.get(lane["constraint"],{})
        friction = row.get("friction",{})
        anchors = friction.get("geometryAnchors",{})
        first = anchors.get("first",{}) if isinstance(anchors,dict) else {}
        second = anchors.get("second",{}) if isinstance(anchors,dict) else {}
        if (row.get("kind")!="nonnegative" or row.get("unit")!="m" or row.get("compliance")!=0
                or row.get("normalDampingNewtonSecondsPerMetre",0)!=0 or row.get("prescribedCompliance") is not None
                or friction.get("coefficient")!=policy["coefficient"] or friction.get("compliance")!=0
                or any(second.get(key)!=value for key,value in policy["support"].items())
                or first!={**policy["body"],"barycentric":[1 if index==lane["corner"] else 0 for index in range(3)]}):
            fail("signed native constraints must bind the same two independent original edge corners and finite support material")
    return n,t,mu


def _sub_aff(a,b):
    return a[0]-b[0],{i:x for i in a[1].keys()|b[1].keys() if (x:=a[1].get(i,0)-b[1].get(i,0))}


def _combine(axis,point):
    terms = {}
    for coefficient, (_,row) in zip(axis,point,strict=True):
        for i,v in row.items():
            terms[i] = _checked(terms.get(i,0)+coefficient*v)
    return sum(coefficient*row[0] for coefficient,row in zip(axis,point,strict=True)), {i:v for i,v in terms.items() if v}


def _diff(a,b):
    return tuple(_sub_aff(x,z) for x,z in zip(a,b,strict=True))


def _poly(value, old, new, dt, mode, budget):
    if mode == "cubic-hermite":
        return _cubic(value,old,new,dt,budget)
    offset,linear = value
    budget.charge(work=64+16*len(linear))
    a,z = (offset+sum(w*_number(state["coordinates"][i]) for i,w in linear.items()) for state in (old,new))
    return (a,_checked((2*a+z)/3),_checked((a+2*z)/3),z)


def _derivative(poly,dt):
    return tuple(_checked((len(poly)-1)*(z-a)/dt) for a,z in zip(poly,poly[1:]))


def _split_at(poly,phase):
    left,right = [poly[0]],[poly[-1]]
    while len(poly)>1:
        poly=tuple(_checked(a+(z-a)*phase) for a,z in zip(poly,poly[1:]))
        left.append(poly[0]);right.append(poly[-1])
    return tuple(left),tuple(reversed(right))


def _half(poly):
    return _split_at(poly,Fraction(1,2))


def _restrict(poly,left,right):
    retained,_ = _split_at(poly,right)
    _,window = _split_at(retained,left/right)
    return window


def _area_enclosed(bounds,window,depth,visit):
    visit()
    low,high=map(_number,bounds)
    if low<=0 or high<low or any(not low<=v<=high for v in (window[0],window[-1])):
        return False
    if all(low<=v<=high for v in window):
        return True
    return depth>0 and all(_area_enclosed(bounds,segment,depth-1,visit) for segment in _half(window))


def _rank_inverse(gradients,dimension,budget):
    """Fixed small exact elimination over original generalized force columns."""
    k=len(gradients)
    pivots={}
    for coordinate in range(dimension):
        budget.charge(work=64*k*k)
        equation=[gradient.get(coordinate,Fraction(0)) for gradient in gradients]
        demand={coordinate:Fraction(1)}
        for column,(previous,transform) in sorted(pivots.items()):
            factor=equation[column]
            equation=[_checked(x-factor*y) for x,y in zip(equation,previous,strict=True)]
            for index,c in transform.items():
                demand[index]=_checked(demand.get(index,0)-factor*c)
        columns=[i for i in range(k) if equation[i]]
        if not columns:
            continue
        column=columns[0]; p=equation[column]
        equation=[_checked(x/p) for x in equation]
        demand={index:_checked(x/p) for index,x in demand.items() if x}
        for i,(previous,transform) in tuple(pivots.items()):
            factor=previous[column]
            reduced=[_checked(x-factor*y) for x,y in zip(previous,equation,strict=True)]
            weights=transform.copy()
            for index,c in demand.items():
                weights[index]=_checked(weights.get(index,0)-factor*c)
            pivots[i]=(reduced,{index:c for index,c in weights.items() if c})
        pivots[column]=(equation,demand)
        if len(pivots)==k:
            return tuple(pivots[i][1] for i in range(k))
    fail("claimed independent sustained contact loads are mechanically aliased")


def _strict(poly,depth,visit):
    visit()
    if min(poly)>0:
        return
    if poly[0] <= 0 or poly[-1] <= 0 or depth==0:
        fail("G06 actual edge lacks positive whole-interval finite clearance, support occupancy or common slip")
    for half in _half(poly):
        _strict(half,depth-1,visit)


def _encloses(row,polynomial,left,right):
    if not isinstance(row,list) or len(row)!=2:
        return False
    lower,upper=map(_number,row)
    return all(lower<=polynomial[0]+u*(polynomial[1]-polynomial[0])<=upper for u in (left,right))


def _encloses_traction(rows,load,coefficient,left,right):
    if not coefficient:
        return rows is None
    if not isinstance(rows,list) or len(rows)!=2:
        return False
    minimum_squared,maximum_squared=0,0
    for row in rows:
        if not isinstance(row,list) or len(row)!=2:
            return False
        lo,hi=map(_number,row)
        if lo>hi:
            return False
        minimum_squared+=0 if lo<=0<=hi else min(lo*lo,hi*hi)
        maximum_squared+=max(lo*lo,hi*hi)
    # The native receipt stores the two tangent components in the admitted
    # material basis. The norm tests the physical Coulomb magnitude without
    # copying its basis-transform implementation. Direction is independently
    # constrained by material slip and full generalized virtual-work balance.
    return all(minimum_squared<=((load[0]+u*(load[1]-load[0]))*coefficient)**2<=maximum_squared for u in (left,right))


def observe_edge_contact(construction, original_motion, policy, budget):
    n,t,mu = validate_edge_case(policy, original_motion)
    solved, timeline = construction["mechanicalResult"],construction["scene"]["timeline"]
    trajectory,geometry=timeline["coordinatePath"],solved["collisionGeometry"]
    bindings=trajectory["bindings"]
    steps=original_motion["steps"]
    mode=trajectory["interpolation"]
    states=trajectory["states"]
    clocks=list(map(rational,timeline["times"]))
    frames=solved["frames"]
    expected=[Fraction(0),*(rational(step["time"]) for step in steps)]
    if (clocks!=expected or len(frames)!=len(steps) or len(states)!=len(clocks) or not bindings
            or bindings!=original_motion["bindings"] or mode!=original_motion["trajectory"]["interpolation"]
            or states[0]["coordinates"]!=original_motion["initialCoordinates"]
            or states[0]["velocity"]!=original_motion["initialVelocity"]
            or any(a["coordinates"]!=b["coordinates"] or a["velocity"]!=b["velocity"]
                for a,b in zip(states,[solved["initial"],*(row["state"] for row in frames)],strict=True))
            or any(row.get("outgoingVelocity",row["velocity"])!=row["velocity"] or len(row["coordinates"])!=len(bindings)
                or len(row["velocity"])!=len(bindings) for row in states)
            or any(binding["unit"]!="m" for binding in bindings) or original_motion["forceUnits"]!=["N"]*len(bindings)
            or geometry["frame"]!=construction["scene"]["frame"]):
        fail("original authored inertial clocks and observed mechanics/render states must agree without a hidden impulse")
    raw_mass=original_motion["inverseMass"]
    raw_mass=raw_mass.get("diagonal") if isinstance(raw_mass,dict) else raw_mass
    if not isinstance(raw_mass,list) or len(raw_mass)!=len(bindings) or any(_number(value)<=0 for value in raw_mass):
        fail("independent finite reaction replay requires the actual positive diagonal metric")
    inverse_mass=tuple(map(_number,raw_mass))
    sweep=policy["sweep"]
    body,support=(policy[r]["component"] for r in ("body","support"))
    body_face,support_face=(policy[r]["triangle"] for r in ("body","support"))
    contact=(body,support,body_face,support_face)
    cells=checked=0
    def visit():
        nonlocal cells
        cells+=1
        budget.charge(work=192)
        if cells>sweep["maximumCells"]:
            fail("G06 exact finite edge and remaining facet proof exceeds the frozen cell grant")

    with reserved(budget,sweep["maximumVertices"]*(2048+len(bindings)*768)+sweep["maximumTriangles"]*1024
                  +sweep["maximumPairs"]*512+(sweep["maximumDepth"]+1)*2**19):
        parts, points = _pair_points(geometry,bindings,sweep,budget)
        if body_face not in parts[body] or support_face not in parts[support]:
            fail("actual signed original support incidence is incomplete")
        body_vertices=parts[body][body_face]
        face=parts[support][support_face]
        a,z,q=(points[i] for i in face)
        e1,e2=_diff(z,a),_diff(q,a)
        if any(terms for _,terms in (*e1,*e2)):
            fail("retained finite support is not the measured rigid translating material plane")
        e1,e2=(tuple(v[0] for v in edge) for edge in (e1,e2))
        oriented=cross(e1,e2)
        area2=dot(oriented,n)
        if area2<=0 or any(cross(oriented,n)):
            fail("independent oriented original support face is degenerate or not the signed material normal")
        corners=[row["corner"] for row in policy["lanes"]]
        face_bearing=len(corners)==3
        remainder=None if face_bearing else next(iter(set(range(3))-set(corners)))
        relatives=[_diff(points[i],a) for i in body_vertices]
        wrench=tuple(x-mu*y for x,y in zip(n,t,strict=True))
        normal_gradients=[_combine(n,relatives[i])[1] for i in corners]
        normal_rank=_rank_inverse(normal_gradients,len(bindings),budget)
        gradients=[_combine(wrench,relatives[i])[1] for i in corners] if mu else normal_gradients
        inverse_load=_rank_inverse(gradients,len(bindings),budget) if mu else normal_rank
        facets=geometry["triangles"]
        ids={(part,row["source"]["triangle"]):idx for idx,row in enumerate(facets)
             if (part:=row["source"]["component"]) in (body,support)}
        pair={ids[(body,body_face)],ids[(support,support_face)]}
        locus="three-lane-original-face" if face_bearing else "two-lane-original-edge"
        kind="exact-"+locus+"-"+("coulomb" if mu else "normal")+"-resultant"
        loads_count=0
        for k,(old,new,step,frame,definition) in enumerate(zip(states[:-1],states[1:],steps,frames,solved["definitions"],strict=True)):
            dt=clocks[k+1]-clocks[k]
            if (dt<=0 or definition["forces"]!=step["forces"] or len(step["forces"])!=len(bindings)
                    or rational(frame["integration"]["sourceClock"]["start"])!=clocks[k]
                    or rational(frame["integration"]["sourceClock"]["end"])!=clocks[k+1]):
                fail("independent original edge load discarded a physical force input or source interval")
            lowered={item["id"]:item for item in definition["constraints"]}
            for lane in policy["lanes"]:
                actual=lowered.get(lane["constraint"],{}).get("friction",{}).get("geometryBinding",{})
                if (actual.get("frame")!="world" or actual.get("units")!="m" or actual.get("normal")!="oriented-second-face"
                        or actual.get("first")!=policy["body"] or actual.get("second")!=policy["support"]
                        or actual.get("anchors",{}).get("first")!={**policy["body"],
                            "barycentric":[1 if a==lane["corner"] else 0 for a in range(3)]}):
                    fail("actual ordinary E04 lowering changed a material contact anchor or its oriented world authority")
            positive=lambda polynomial:_strict(polynomial,sweep["maximumDepth"],visit)
            poly=lambda expr:_poly(expr,old,new,dt,mode,budget)
            for corner in corners:
                rel=relatives[corner]
                if any(poly(_combine(n,rel))):
                    fail("actual original vertex leaves or crosses the support plane between keys")
                bary_z=poly(_combine(cross(e2,n),rel));bary_q=poly(_combine(cross(n,e1),rel))
                positive(bary_z);positive(bary_q)
                positive(tuple(area2-x-y for x,y in zip(bary_z,bary_q,strict=True)))
                if mu:
                    across=cross(n,t)
                    if any(_derivative(poly(_combine(across,rel)),dt)):
                        fail("two actual material slip directions are incompatible, not one whole-edge Coulomb law")
                    positive(_derivative(poly(_combine(t,rel)),dt))
            first_edge=tuple(poly(expr) for expr in _diff(points[body_vertices[corners[1]]],points[body_vertices[corners[0]]]))
            if face_bearing:
                second_edge=tuple(poly(expr) for expr in _diff(points[body_vertices[2]],points[body_vertices[0]]))
                area=tuple(-v/2 for v in _dot(_cross(first_edge,second_edge),tuple((v,) for v in n)))
                positive(area)
                observed=[row for row in frame["continuousVerification"]["geometry"]["pairs"] if set(row["triangles"])==pair]
                if len(observed)!=1 or observed[0]["state"]!="proved":
                    fail("actual ordinary native face contact has no independently recoverable geometric area")
                reviewed=Fraction(0)
                for cell in observed[0]["intervals"]:
                    lo,hi=map(_number,cell["parameter"])
                    proof=cell.get("exactCoupledFiniteFaceSupport",{})
                    bound=proof.get("certifiedGeometricContactAreaSquareMetres")
                    if (lo!=reviewed or not lo<hi<=1 or not isinstance(bound,list) or len(bound)!=2
                            or proof.get("pressureDistributionIdentified") is not False
                            or not _area_enclosed(bound,_restrict(area,lo,hi),sweep["maximumDepth"],visit)):
                        fail("native area interval must enclose the actual finite face, without claiming an identified pressure field")
                    reviewed=hi
                if reviewed!=1:
                    fail("complete original face-area witness lacks between-key coverage")
            else:
                positive(poly(_combine(n,relatives[remainder])))
                positive(_dot(first_edge,first_edge))
            demands=[]
            for a,(inv,force) in enumerate(zip(inverse_mass,step["forces"],strict=True)):
                acceleration=_derivative(_derivative(poly((0,{a:1})),dt),dt)
                demands.append(tuple(_checked(c/inv-_number(force)) for c in acceleration))
            loads=[tuple(_checked(sum(weight*demands[d][j] for d,weight in equation.items())) for j in range(2))
                   for equation in inverse_load]
            if any(min(load)<=0 for load in loads) or any(req!=tuple(
                    sum(g.get(d,0)*load[j] for g,load in zip(gradients,loads,strict=True)) for j in range(2))
                    for d,req in enumerate(demands)):
                fail("independently recovered positive finite contact loads do not balance every real inertial coordinate")
            force_proof=frame["continuousVerification"]["continuousManifoldForceBalance"]
            if force_proof["state"]!="proved" or force_proof["solverMultipliersUsed"] is not False or force_proof["coverageComplete"] is not True:
                fail("native work proof must expose recovered original loads, not a solver-only success")
            cursor=Fraction(0)
            for cell in force_proof["intervals"]:
                visit()
                left,right=map(_number,cell["parameter"])
                rows={row["constraint"]:row for row in cell["actualFiniteLoadSupport"]}
                if left!=cursor or not left<right<=1 or len(rows)!=len(corners) or len(cell["actualFiniteLoadSupport"])!=len(corners):
                    fail("native load observation omits part of the continuous source clock or aliases reactions")
                for lane,recovered in zip(policy["lanes"],loads,strict=True):
                    row=rows.get(lane["constraint"],{})
                    if (row.get("kind")!=kind or set(row.get("actualTriangles",()))!=pair or row.get("pressureDistributionIdentified") is not False
                            or row.get("combinedNormalReactionGroup") is not None or row.get("certifiedGeometricOverlapAreaSquareMetres") is not None
                            or not _encloses(row.get("normalLoadNewtons"),recovered,left,right)
                            or not _encloses_traction(row.get("tangentLoadNewtons"),recovered,mu,left,right)
                            or (mu and row.get("wholeContactLocusCompatibleCoulombProved" if face_bearing else "wholeEdgeCompatibleCoulombProved") is not True)):
                        fail("actual finite native reaction does not enclose the independently recovered contact load")
                    loads_count+=1
                cursor=right
            if cursor!=1:
                fail("actual native force coverage is incomplete")
            paths={idx:tuple(poly(e) for e in point) for idx,point in points.items()}
            _prove_facet_area(paths,parts,sweep["maximumDepth"],visit,clocks[k],clocks[k+1])
            def prove(a,b,depth):
                visit()
                if any(_gap_proved(gap,allow_start=False,allow_end=False) for gap in _gap_curves(a,b,budget)):
                    return
                if not depth:
                    fail("a non-contact original facet pair crosses or has unproved clearance between native keys")
                for x,y in zip(_partition(a),_partition(b),strict=True):
                    prove(x,y,depth-1)
            for left,right in sweep["componentPairs"]:
                for (a,x),(z,y) in product(parts[left].items(),parts[right].items()):
                    checked+=1
                    if checked>sweep["maximumPairs"]:
                        fail("G06 full original facet incidence exceeds the predeclared pair budget")
                    if (left,right,a,z)!=contact:
                        prove([paths[i] for i in x],[paths[i] for i in y],sweep["maximumDepth"])
    return {"actualCheckedFacetIntervals":checked,"actualCoupledLoadRows":loads_count,"actualIndependentEdgeIntervals":0 if face_bearing else len(steps),
            "actualIndependentFaceIntervals":len(steps) if face_bearing else 0,"actualCoulombIntervals":len(steps) if mu else 0,"actualAdaptiveAxisCells":cells}
