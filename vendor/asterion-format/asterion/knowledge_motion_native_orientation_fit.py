"""Fit signed local SO(3) from independent originals at different frame rates.

A bounded intervening interval can corroborate an actual measurement but is
never an observation. Source holes and disagreements remain hard barriers.
"""
from .knowledge_providers import A,At,Both,C,Call,Filter,Fold,L,Len,List,Map,Merge,Q,R,Range,T,V,Z
from .owned.knowledge_reconstruction_native import All,G
from .knowledge_motion import _rational
from .knowledge_motion_finite_rotation import call as quaternion_call
from .knowledge_motion_native_affine_fit import affine_call, delta, elapsed


def original_orientation_fit_functions(policy):
    f={}
    def define(name,args,body):
        f["motion.finite.orientation."+name]={"parameters":args,"body":body}
    target=V("exactTime")
    knots=G(V("track"),"/samples")
    index=V("i")
    left=V("left")
    right=V("right")
    epoch=lambda item:G(item,"/exactTime")
    sigma=lambda item:G(item,"/sigma")
    value=lambda item:G(item,"/value")
    visible=lambda item:Call("motion.finite.visible",item)
    speed=G(V("track"),"/domain/maximumAngularSpeedRadiansPerSecond")
    dt=elapsed(epoch(left),epoch(right))
    before=elapsed(epoch(left),target)
    after=elapsed(target,epoch(right))
    left_radius=A("add",sigma(left),A("mul",speed,before))
    right_radius=A("add",sigma(right),A("mul",speed,after))
    distance=quaternion_call("distance",value(left),value(right))
    # A missing original between the neighbors cannot lie inside the cell.
    # Both neighboring source knots must genuinely have been visible and
    # their advance must fit the independently calibrated speed envelope.
    bracket=L([("left",At(knots,Z("sub",index,C(1)))),("right",At(knots,index))],
        T(Both(visible(left),visible(right),Q("lt",epoch(left),target),Q("lt",target,epoch(right)),
            Q("le",delta(epoch(left),epoch(right)),C(policy["maximumInterpolationGap"])),Q("le",distance,A("add",A("mul",speed,dt),sigma(left),sigma(right))),
            Q("lt",left_radius,C(3.141592653589793)),Q("lt",right_radius,C(3.141592653589793))),
            R(kind=C("between-visible-originals"),first=value(left),last=value(right),firstRadius=left_radius,lastRadius=right_radius),
            C(None)))
    exact=At(knots,index)
    define("support",["track","exactTime"],L([
        ("i",affine_call("first-at-or-after",V("track"),target))],
        T(Q("lt",index,Len(knots)),
            T(Q("eq",G(exact,"/exactTime"),target),
                T(visible(exact),R(kind=C("exact-original"),sample=exact),C(None)),
                T(Q("gt",index,C(0)),bracket,C(None))),C(None))))
    sample=V("candidate")
    support=V("support")
    def consistent(point,radius):
        return Q("le",quaternion_call("distance",value(sample),point),A("add",sigma(sample),radius))
    define("consistent",["candidate","support"],T(Q("eq",G(support,"/kind"),C("exact-original")),
        consistent(value(G(support,"/sample")),sigma(G(support,"/sample"))),
        Both(consistent(G(support,"/first"),G(support,"/firstRadius")),consistent(G(support,"/last"),G(support,"/lastRadius")))))
    original=G(V("item"),"/sample")
    direct=Filter(V("supports"),Q("eq",G(V("item"),"/kind"),C("exact-original")))
    candidates=Map(direct,original)
    all_consistent=Filter(V("candidates"),All(V("supports"),orientation_fit_call("consistent",sample,V("item"))),"candidate")
    ranked={"op":"sort","order":"numeric","value":V("eligible"),"key":sigma(V("item"))}
    chosen=V("selected")
    extra=A("add",sigma(V("item")),quaternion_call("distance",value(chosen),value(V("item"))))
    declare=L([("selected",At(ranked,C(0)))],Merge(chosen,R(
        sigma=Fold(V("candidates"),sigma(chosen),A("max",V("acc"),extra)),
        originalFitState=C("actual-original-rotation-with-independent-constraints"),
        fitObservations=Len(V("candidates")),
        boundedFitWorks=Z("sub",Len(V("supports")),Len(V("candidates"))))))
    define("knot",["fits","exactTime","empty"],L([
        ("supports",Map(V("fits"),orientation_fit_call("support",V("item"),target)))],
        T(All(V("supports"),Q("ne",V("item"),C(None))),L([
            ("candidates",candidates),("eligible",all_consistent)],
            T(Q("gt",Len(V("eligible")),C(0)),declare,V("empty"))),V("empty"))))

    # Unlike a set of camera observations, a reopened glTF LINEAR rotation
    # channel owns its entire shortest-arc interpolation between original keys.
    # No signed accessor means no between-key authority.
    define("authored",["track"],Both(
        Q("eq",G(V("track"),"/representation",None),C("native-3d")),
        Q("eq",G(V("track"),"/originalInterpolation",None),C("LINEAR")),
        Q("eq",G(V("track"),"/sourceChannelPath",None),C("rotation")),
        Q("eq",G(V("track"),"/extraction/kind",None),C("actual-original-native-animation-accessors")),
        Q("eq",G(V("track"),"/extraction/state",None),C("actual-original-local-skeleton-orientation-reopened")),
        Q("eq",G(V("track"),"/extraction/target/path",None),C("rotation")),
        Q("eq",G(V("track"),"/extraction/sourceValuesRecomputed",False),C(True))))
    a,z=V("a"),V("z")
    lane=V("lane")
    norm=lambda op:A("sqrt",Fold(Range(C(0),C(4)),C(0.),L([
        ("d",A(op,At(a,lane),At(z,lane)))],A("add",V("acc"),A("mul",V("d"),V("d")))),"lane"))
    define("chord",["a","z"],norm("sub"))
    define("angle",["a","z"],A("mul",C(2.),A("atan2",norm("sub"),norm("add"))))
    segment=V("segment")
    begin,end=G(segment,"/startClock"),G(segment,"/endClock")
    lo,hi=V("lo"),V("hi")
    j=V("cell")
    previous=At(knots,Z("sub",j,C(1)))
    following=At(knots,j)
    first=At(knots,C(0))
    last=At(knots,Z("sub",Len(knots),C(1)))
    crossed=Filter(Range(C(1),Len(knots)),Both(
        Q("lt",epoch(At(knots,Z("sub",V("item"),C(1)))),end),
        Q("gt",epoch(At(knots,V("item"))),begin)))
    clip_begin=T(Q("gt",epoch(left),begin),epoch(left),begin)
    clip_end=T(Q("lt",epoch(right),end),epoch(right),end)
    def source_at(t):
        fraction=A("div",elapsed(epoch(left),t),elapsed(epoch(left),epoch(right)))
        return T(Q("eq",epoch(left),t),value(left),T(Q("eq",epoch(right),t),value(right),
            quaternion_call("slerp",value(left),value(right),fraction)))
    pred_at=lambda t:Call("motion.finite.point",segment,t)
    # For arc r in [0,pi/2], each slerp weight sin(pr)/sin(r) is Lipschitz
    # with constant pi/2: write it as the ratio of the integrals of cos(tr)
    # over [0,p] and [0,1], differentiate and use denominator >= 2/pi.
    # Consequently the Euclidean chord separating two arcs with the same
    # progress is bounded by both endpoint chords plus pi times their arc
    # length difference. Physical SO(3) distance is <= pi times the chord.
    # Constants 4 dominate both pi factors; include binary64 evaluation slack.
    p0,p1,r0,r1=(V(name) for name in ("predictionFirst","predictionLast","sourceFirst","sourceLast"))
    curve_bound=A("add",C(1e-10),A("mul",C(4.),A("add",
        orientation_fit_call("chord",p0,r0),orientation_fit_call("chord",p1,r1),
        A("mul",C(4.),A("abs",A("sub",orientation_fit_call("angle",p0,p1),orientation_fit_call("angle",r0,r1)))))))
    # Do not choose an arbitrary lift when the authored source is at the
    # shortest-arc cut locus. Such a source cell cannot certify a candidate.
    valid_arc=Both(affine_call("cell-admissible",left,right),
        Q("gt",A("abs",quaternion_call("dot",value(left),value(right))),C(1e-6)))
    bounded_cell=L([
        ("lo",clip_begin),("hi",clip_end),
        ("predictionFirst",pred_at(lo)),("predictionLast",quaternion_call("align",p0,pred_at(hi))),
        ("sourceFirst",quaternion_call("align",p0,source_at(lo))),
        ("sourceLast",quaternion_call("align",r0,source_at(hi))),
        ("bound",T(Q("gt",quaternion_call("dot",p1,r1),C(0.)),curve_bound,C(3.141592653589793))),
        ("sourceSigma",A("max",sigma(left),sigma(right)))],
        R(work=G(V("track"),"/sourceWork"),time=_rational(lo,floating=True),exactTime=lo,
            kind=C("authored-shortest-arc-interval"),sourceKeys=List(epoch(left),epoch(right)),
            interval=List(lo,hi),maximumSourceNormalizedError=A("div",V("bound"),V("sourceSigma")),
            maximumNormalizedError=A("div",V("bound"),A("max",V("sourceSigma"),G(segment,"/sigma")))))
    cell=L([("left",previous),("right",following)],
        T(valid_arc,bounded_cell,C(None)))
    define("span",["track","segment"],L([("cells",Map(crossed,cell,"cell")),
        ("checks",Filter(V("cells"),Q("ne",V("item"),C(None))))],
        R(work=G(V("track"),"/sourceWork"),scope=C("complete-authored-shortest-arc-source-curve"),
            complete=Both(Q("ge",begin,epoch(first)),Q("le",end,epoch(last)),
                Q("gt",Len(V("checks")),C(0)),Q("eq",Len(V("checks")),Len(V("cells")))),
            checks=V("checks"))))
    return f


def orientation_fit_call(name,*args):
    return Call("motion.finite.orientation."+name,*args)
