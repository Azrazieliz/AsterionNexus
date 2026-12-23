"""Exact moving-axis SAT for actual affine retained E04 triangle trajectories."""
from fractions import Fraction
from itertools import product
from math import comb

from .conformance import rational, reserved
from .contracts import OwnedFault
from .wp04_continuous_observation import _affine, _checked, _cubic, _number, _split, fail


def _difference(a,b):
    return tuple(_checked(x-y) for x,y in zip(a,b,strict=True))


def _multiply(a,b):
    m,n=len(a)-1,len(b)-1
    return tuple(_checked(sum(Fraction(comb(m,i)*comb(n,k-i),comb(m+n,k))*a[i]*b[k-i]
                              for i in range(max(0,k-n),min(m,k)+1))) for k in range(m+n+1))


def _cross(a,b):
    return tuple(_difference(_multiply(a[i],b[j]),_multiply(a[j],b[i])) for i,j in ((1,2),(2,0),(0,1)))


def _dot(a,b):
    return tuple(_checked(sum(v)) for v in zip(*(_multiply(x,y) for x,y in zip(a,b,strict=True)),strict=True))


def _subtract(a,b):
    return tuple(_difference(x,y) for x,y in zip(a,b,strict=True))


def _at_half(poly):
    degree=len(poly)-1
    return _checked(sum(c*comb(degree,k) for k,c in enumerate(poly))/2**degree)


def _edges(v):
    return tuple(_subtract(v[j],v[i]) for i,j in ((0,1),(1,2),(2,0)))


def _gap_curves(a,b,budget):
    left,right=_edges(a),_edges(b)
    na,nb=(_cross(edge[0],edge[1]) for edge in (left,right))
    # The additional in-plane axes are valid separating axes and make
    # longitudinal coplanar disjoint supports independently provable.
    axes=(na,nb,*(_cross(x,y) for x,y in product(left,right)),
          *(_cross(na,x) for x in left),*(_cross(nb,y) for y in right))
    difference=tuple(_subtract(y,x) for x,y in product(a,b))
    for axis in axes:
        if not any(any(curve) for curve in axis):
            continue
        budget.charge(work=256*sum(len(poly) for poly in axis))
        yield tuple(_dot(axis,row) for row in difference)


def _delta(a,b):
    return tuple(x-y for x,y in zip(a,b,strict=True))


def _normal(a,b):
    return (a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0])


def _scalar(a,b):
    return sum(x*y for x,y in zip(a,b,strict=True))


def _pierces(a,b):
    # Strict finite segment/interior intersection: no shared edge or grazed
    # vertex is misreported as a demonstrated interior crossing.
    n=_normal(_delta(b[1],b[0]),_delta(b[2],b[0]))
    signed=[_scalar(n,_delta(v,b[0])) for v in a]
    for i,j in ((0,1),(1,2),(2,0)):
        if signed[i]*signed[j]>=0:
            continue
        t=signed[i]/(signed[i]-signed[j])
        point=tuple(x+(y-x)*t for x,y in zip(a[i],a[j],strict=True))
        if all(_scalar(n,_normal(_delta(q,p),_delta(point,p)))>0
               for p,q in zip(b,(*b[1:],b[0]),strict=True)):
            return True
    return False


def _gap_proved(curves,*,allow_start,allow_end):
    for direction in (1,-1):
        if all(all(direction*v>=0 for v in p) and any(direction*v>0 for v in p)
               and (allow_start or direction*p[0]>0) and (allow_end or direction*p[-1]>0)
               for p in curves):
            return True
    return False


def _partition(triangle):
    split=[[_split(p) for p in v] for v in triangle]
    return tuple(tuple(tuple(v[k] for v in vertex) for vertex in split) for k in range(2))


def _split_area_component(curve):
    # Cross-products of two cubic edge paths are degree-six Bernstein
    # polynomials, not the cubic vertex paths accepted by _split.
    left,right=[curve[0]],[curve[-1]]
    while len(curve)>1:
        curve=tuple(_checked((a+b)/2) for a,b in zip(curve,curve[1:]))
        left.append(curve[0])
        right.append(curve[-1])
    return tuple(left),tuple(reversed(right))


def _prove_facet_area(paths,parts,depth,visit,t0,t1):
    """Independently prove that no scoped moving triangle loses its area."""
    def prove(area,remaining,start,end,part,ordinal):
        visit()
        # A nonzero area-vector component of fixed sign certifies the whole
        # cell, including both endpoints. De Casteljau subdivisions allow
        # ordinary rotation through a component's zero without rejecting it.
        if any(all(sign*x>=0 for x in axis) and sign*axis[0]>0 and sign*axis[-1]>0
               for axis in area for sign in (-1,1)):
            return
        middle=(start+end)/2
        for phase,value in ((start,[p[0] for p in area]),(middle,[_at_half(p) for p in area]),(end,[p[-1] for p in area])):
            if not any(value):
                raise OwnedFault("independent_collapsed_swept_facet",
                                 "Actual moving source triangle loses its finite area",
                                 component=part,triangle=ordinal,phase=[phase.numerator,phase.denominator])
        if not remaining:
            fail("G06 exact moving source facet area remains unresolved within the frozen work")
        halves=tuple(_split_area_component(p) for p in area)
        prove(tuple(p[0] for p in halves),remaining-1,start,middle,part,ordinal)
        prove(tuple(p[1] for p in halves),remaining-1,middle,end,part,ordinal)

    for part in sorted(parts):
        for ordinal,incidence in parts[part].items():
            first,second,third=(paths[i] for i in incidence)
            left,right=_subtract(second,first),_subtract(third,first)
            prove(_cross(left,right),depth,t0,t1,part,ordinal)


def _eval_linear(components,state,budget):
    values=state["coordinates"]
    result=[]
    for constant,linear in components:
        budget.charge(work=16+8*len(linear))
        result.append(_checked(constant+sum(coefficient*_number(values[i]) for i,coefficient in linear.items())))
    return tuple(result)


def _pair_points(geometry,bindings,policy,budget):
    if (geometry.get("sourceBindings")!=bindings or geometry.get("positionUnit")!="m"
            or not isinstance(geometry.get("frame"),str) or not geometry["frame"]):
        fail("G06 swept probe requires exact retained metric source binding")
    vertices,faces=geometry.get("vertices"),geometry.get("triangles")
    if (not isinstance(vertices,list) or not 0<len(vertices)<=policy["maximumVertices"]
            or not isinstance(faces,list) or not 0<len(faces)<=policy["maximumTriangles"]):
        fail("G06 source triangle and vertex populations escape the owner grant")
    scopes=policy["componentPairs"]
    wanted={role for row in scopes for role in row}
    parts={name:{} for name in wanted}
    used=set()
    for face in faces:
        budget.charge(work=32)
        source=face["source"]
        part=source["component"]
        if part not in parts:
            continue
        if _number(face["thickness"])!=0:
            fail("exact moving triangle separation here is not a thick-volume certificate")
        ordinal=source["triangle"]
        indices=face["vertices"]
        if (type(ordinal) is not int or ordinal<0 or ordinal in parts[part] or not isinstance(indices,list)
                or len(indices)!=3 or len(set(indices))!=3 or any(type(i) is not int or not 0<=i<len(vertices) for i in indices)):
            fail("original finite oriented source facet lacks exact working incidence")
        parts[part][ordinal]=indices
        used.update(indices)
    if any(not index for index in parts.values()):
        fail("actual swept component pair is absent from the original geometry")
    remaining=[policy["maximumExpressions"]]
    points={i:tuple(_affine(e,len(bindings),remaining,budget) for e in vertices[i]["position"]) for i in used}
    if any(len(v)!=3 for v in points.values()):
        fail("G06 original swept incidence needs three-dimensional source geometry")
    return parts,points


def _policy(policy):
    fields={"componentPairs","contacts","maximumVertices","maximumTriangles","maximumExpressions","maximumPairs","maximumCells","maximumDepth"}
    if (not isinstance(policy,dict) or set(policy)!=fields or any(type(policy[k]) is not int or not 0<policy[k]<=2**31 for k in fields
            if k.startswith("maximum")) or policy["maximumDepth"]>24):
        fail("G06 moving triangle proof needs bounded independent work grants")
    scopes=policy["componentPairs"]
    if (not isinstance(scopes,list) or not scopes or len(scopes)>policy["maximumPairs"]
            or any(not isinstance(row,list) or len(row)!=2 or any(not isinstance(name,str) or not name for name in row)
                   or row[0]==row[1] for row in scopes) or len({frozenset(row) for row in scopes})!=len(scopes)):
        fail("G06 must freeze distinct source component pairs whose complete face universe is checked")
    contacts=policy["contacts"]
    if not isinstance(contacts,list) or len(contacts)>policy["maximumPairs"]:
        fail("independent admitted timed contact witnesses need exact bounded source identities")


def observe_swept_triangles(geometry,bindings,clocks,states,interpolation,policy,budget):
    """Prove all scoped finite faces separated or touching only at known key witnesses."""
    _policy(policy)
    if (interpolation not in ("linear","cubic-hermite") or not isinstance(bindings,list) or not bindings
            or len(clocks)!=len(states) or len(states)<2):
        fail("G06 exact collision proof requires actual full native trajectory states")
    if any(len(state.get("coordinates",()))!=len(bindings) for state in states):
        fail("G06 original resolved geometry lost one of its actual source coordinates")
    with reserved(budget,policy["maximumVertices"]*(1024+len(bindings)*512)+policy["maximumTriangles"]*1024
                  +policy["maximumPairs"]*512+(policy["maximumDepth"]+1)*2**19):
        parts,points=_pair_points(geometry,bindings,policy,budget)
        contacts={}
        for witness in policy["contacts"]:
            if not isinstance(witness,dict) or set(witness)!={"components","triangles","time","barycentric"}:
                fail("G06 actual contact needs metric oriented triangle and exact independent phase")
            roles,faces,weights=witness["components"],witness["triangles"],witness["barycentric"]
            time=rational(witness["time"])
            if (roles not in policy["componentPairs"] or not isinstance(faces,list) or len(faces)!=2 or time not in clocks
                    or not isinstance(weights,list) or len(weights)!=2
                    or any(not isinstance(row,list) or len(row)!=3 for row in weights)):
                fail("G06 contact witness selects an absent exact source side or mechanical key")
            state=states[clocks.index(time)]
            xyz=[]
            for name,face,weights in zip(roles,faces,weights,strict=True):
                if face not in parts[name]:
                    fail("G06 enrolled contact triangle is absent")
                bary=tuple(map(rational,weights))
                if min(bary)<0 or sum(bary)!=1:
                    fail("G06 contact needs exact barycentric coordinates on finite triangles")
                corners=[_eval_linear(points[i],state,budget) for i in parts[name][face]]
                xyz.append(tuple(sum(a*v for a,v in zip(bary,axis,strict=True)) for axis in zip(*corners,strict=True)))
            key=(*roles,*faces,time)
            if xyz[0]!=xyz[1] or key in contacts:
                fail("G06 oriented moving triangles do not actually meet at the enrolled exact kinematic contact")
            contacts[key]=True
        cells=pairs=0
        travelled=set()
        def visit():
            nonlocal cells
            cells+=1
            budget.charge(work=192)
            if cells>policy["maximumCells"]:
                fail("G06 exact moving facet and separating-axis proofs exceed the frozen work")
        for k,(start,end) in enumerate(zip(clocks[:-1],clocks[1:],strict=True)):
            old,new=states[k],states[k+1]
            if end<=start:
                fail("G06 original spatial time must strictly increase")
            paths={}
            for idx,point in points.items():
                if interpolation=="linear":
                    p0=_eval_linear(point,old,budget)
                    p1=_eval_linear(point,new,budget)
                    paths[idx]=tuple((a,(2*a+b)/3,(a+2*b)/3,b) for a,b in zip(p0,p1,strict=True))
                else:
                    paths[idx]=tuple(_cubic(expr,old,new,end-start,budget) for expr in point)
            _prove_facet_area(paths,parts,policy["maximumDepth"],visit,start,end)
            def prove(a,b,depth,t0,t1,start_contact,end_contact):
                visit()
                for gap in _gap_curves(a,b,budget):
                    if _gap_proved(gap,allow_start=start_contact,allow_end=end_contact):
                        return
                middle=(t0+t1)/2
                x,y=(tuple(tuple(map(_at_half,vertex)) for vertex in triangle) for triangle in (a,b))
                if _pierces(x,y) or _pierces(y,x):
                    raise OwnedFault("independent_between_key_piercing","Actual moving triangles pierce at an interior exact phase",
                                     phase=[middle.numerator,middle.denominator])
                if depth==policy["maximumDepth"]:
                    fail("G06 exact moving-axis proof remains unresolved; it cannot be replaced by display-rate sampling")
                ap,bp=(_partition(triangle) for triangle in (a,b))
                prove(ap[0],bp[0],depth+1,t0,middle,start_contact,False)
                prove(ap[1],bp[1],depth+1,middle,t1,False,end_contact)
            for left,right in policy["componentPairs"]:
                for name in (left,right):
                    if any(any(u!=p[0] for u in p[1:]) for triangle in parts[name].values() for idx in triangle for p in paths[idx]):
                        travelled.add(name)
                for (a,va),(b,vb) in product(parts[left].items(),parts[right].items()):
                    pairs+=1
                    if pairs>policy["maximumPairs"]:
                        fail("G06 all actual source-facet incidences exceed the frozen pair budget")
                    prove([paths[i] for i in va],[paths[i] for i in vb],0,start,end,
                          (left,right,a,b,start) in contacts,(left,right,a,b,end) in contacts)
        if travelled!={name for row in policy["componentPairs"] for name in row}:
            fail("actual swept cohort must move every enrolled original component")
        return {"actualCheckedFacetIntervals":pairs,"actualAdaptiveAxisCells":cells,"actualExactTimedContacts":len(contacts),
                "actualMovingComponents":sorted(travelled)}
