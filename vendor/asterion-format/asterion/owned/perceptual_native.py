"""Compile E08's actual source-supported measurement arithmetic into its file."""
from __future__ import annotations

from .perceptual_measurements import measurement_policy
from .resolver_native import const,var,record,array,get,at,bind,call,compare,branch,map_,concat,merge,require,function
from .production_native import length,integer,arithmetic,scoped_request,bounded_image_codec
from .identification_native import filter_,all_,object_
from .construction_native import range_,flat,and_,or_,kind_is


def total(values):
    return {"op":"fold","value":values,"itemName":"summand","initial":const(0.0),
            "body":arithmetic("add",var("acc"),var("summand"))}


def square(value):
    return arithmetic("mul",value,value)


def measurement_functions(policy):
    policy=measurement_policy(policy)
    functions={}
    # Bounded exact index selection avoids rounding a float into an unchecked
    # host array index. The comparison is over the actual represented value.
    functions["measure.index"]=function(["value","count"],bind([
        ("domain",require(and_(compare("gt",var("count"),const(0)),compare("ge",var("value"),const(0)),
            compare("lt",var("value"),var("count"))),const(True),"actual-measurement-index-domain")),
        ("search",{"op":"iterate","stateName":"bounds","indexName":"iteration",
            "initial":record(low=const(0),high=var("count")),"maximum":const(policy["maximum_pixels"].bit_length()+2),
            "condition":compare("gt",integer("sub",get(var("bounds"),"/high"),get(var("bounds"),"/low")),const(1)),
            "body":bind([("middle",integer("div",integer("add",get(var("bounds"),"/low"),get(var("bounds"),"/high")),const(2)))],
                branch(compare("le",var("middle"),var("value")),merge(var("bounds"),record(low=var("middle"))),
                    merge(var("bounds"),record(high=var("middle")))))}),
    ],require(get(var("search"),"/complete"),get(var("search"),"/state/low"),"complete-measurement-index-search")))
    functions["measure.qsorted"]=function(["ordered","probability"],branch(compare("eq",length(var("ordered")),const(0)),const(None),bind([
        ("position",arithmetic("mul",var("probability"),integer("sub",length(var("ordered")),const(1)))),
        ("lower",call("measure.index",var("position"),length(var("ordered")))),
        ("upper",branch(compare("lt",integer("add",var("lower"),const(1)),length(var("ordered"))),integer("add",var("lower"),const(1)),var("lower"))),
    ],arithmetic("add",at(var("ordered"),var("lower")),arithmetic("mul",arithmetic("sub",at(var("ordered"),var("upper")),at(var("ordered"),var("lower"))),
        arithmetic("sub",var("position"),var("lower")))))))
    functions["measure.robust"]=function(["values"],bind([
        ("ordered",{"op":"sort","order":"numeric","value":var("values")}),
        ("median",call("measure.qsorted",var("ordered"),const(.5))),
        ("deviations",branch(compare("eq",length(var("ordered")),const(0)),const([]),
            {"op":"sort","order":"numeric","value":map_(var("ordered"),"sample",arithmetic("abs",arithmetic("sub",var("sample"),var("median"))))})),
    ],record(count=length(var("ordered")),median=var("median"),
        quantiles=map_(const(policy["quantiles"]),"probability",call("measure.qsorted",var("ordered"),var("probability"))),
        medianAbsoluteDeviation=call("measure.qsorted",var("deviations"),const(.5)))))
    functions["measure.pixel"]=function(["pixels","pixel","channel"],arithmetic("div",arithmetic("add",
        at(get(var("pixels"),"/values"),integer("add",integer("mul",var("channel"),integer("mul",at(get(var("pixels"),"/shape"),const(2)),
            at(get(var("pixels"),"/shape"),const(3)))),var("pixel"))),const(1.0)),const(2.0)))
    radius=policy["erosion_radius"]
    offsets=[[dx,dy] for dy in range(-radius,radius+1) for dx in range(-radius,radius+1)]
    functions["measure.core"]=function(["mask","masks","region","pixel","height","width"],bind([
        ("x",integer("rem",var("pixel"),var("width"))),("y",integer("div",var("pixel"),var("width"))),
    ],and_(compare("ge",var("x"),const(radius)),compare("ge",var("y"),const(radius)),
        compare("lt",var("x"),integer("sub",var("width"),const(radius))),compare("lt",var("y"),integer("sub",var("height"),const(radius))),
        all_(const(offsets),"delta",at(var("mask"),integer("add",integer("mul",integer("add",var("y"),at(var("delta"),const(1))),var("width")),
            integer("add",var("x"),at(var("delta"),const(0)))))),
        all_(range_(length(var("masks"))),"other",branch(compare("eq",var("other"),var("region")),const(True),
            {"op":"not","value":at(at(var("masks"),var("other")),var("pixel"))})))))
    functions["measure.sample"]=function(["pixel","pixels","core","maskHeight","maskWidth"],bind([
        ("height",at(get(var("pixels"),"/shape"),const(2))),("width",at(get(var("pixels"),"/shape"),const(3))),
        ("x",integer("rem",var("pixel"),var("width"))),("y",integer("div",var("pixel"),var("width"))),
        ("mx",integer("div",integer("mul",integer("add",integer("mul",var("x"),const(2)),const(1)),var("maskWidth")),integer("mul",var("width"),const(2)))),
        ("my",integer("div",integer("mul",integer("add",integer("mul",var("y"),const(2)),const(1)),var("maskHeight")),integer("mul",var("height"),const(2)))),
    ],and_(compare("in",integer("add",integer("mul",var("my"),var("maskWidth")),var("mx")),var("core")),
        branch(compare("eq",at(get(var("pixels"),"/shape"),const(1)),const(4)),
            compare("ge",call("measure.pixel",var("pixels"),var("pixel"),const(3)),const(policy["opacity_threshold"])),const(True)))))
    functions["measure.point"]=function(["pixel","height","width"],array(
        arithmetic("div",arithmetic("add",integer("rem",var("pixel"),var("width")),const(.5)),var("width")),
        arithmetic("div",arithmetic("add",integer("div",var("pixel"),var("width")),const(.5)),var("height"))))
    functions["measure.boundary"]=function(["mask","pixel","height","width"],bind([
        ("x",integer("rem",var("pixel"),var("width"))),("y",integer("div",var("pixel"),var("width"))),
    ],total(map_(const([[-1,0],[1,0],[0,-1],[0,1]]),"direction",bind([
        ("nx",integer("add",var("x"),at(var("direction"),const(0)))),("ny",integer("add",var("y"),at(var("direction"),const(1)))),
        ("inside",and_(compare("ge",var("nx"),const(0)),compare("lt",var("nx"),var("width")),compare("ge",var("ny"),const(0)),compare("lt",var("ny"),var("height")))),
        ("exposed",branch(var("inside"),{"op":"not","value":at(var("mask"),integer("add",integer("mul",var("ny"),var("width")),var("nx")))},const(True))),
    ],branch(var("exposed"),arithmetic("div",const(1.0),branch(compare("ne",at(var("direction"),const(0)),const(0)),var("height"),var("width"))),const(0.0)))))))
    calibration=policy["landmark"]
    functions["measure.landmark"]=function(["landmarks","region","index","mask","height","width","source"],bind([
        ("row",integer("mul",integer("add",integer("mul",var("region"),at(get(var("landmarks"),"/shape"),const(2))),var("index")),const(3))),
        ("x",at(get(var("landmarks"),"/values"),var("row"))),("y",at(get(var("landmarks"),"/values"),integer("add",var("row"),const(1)))),
        ("logit",arithmetic("div",arithmetic("add",at(get(var("landmarks"),"/values"),integer("add",var("row"),const(2))),const(calibration["offset"])),const(calibration["temperature"]))),
        ("probability",arithmetic("div",const(1.0),arithmetic("add",const(1.0),arithmetic("exp",arithmetic("neg",arithmetic("max",const(-700),arithmetic("min",const(700),var("logit")))))))),
        ("inside",and_(compare("ge",var("x"),const(0)),compare("lt",var("x"),const(1)),compare("ge",var("y"),const(0)),compare("lt",var("y"),const(1)))),
        ("supported",branch(var("inside"),at(var("mask"),integer("add",integer("mul",call("measure.index",arithmetic("mul",var("y"),var("height")),var("height")),var("width")),
            call("measure.index",arithmetic("mul",var("x"),var("width")),var("width")))),const(False))),
    ],record(index=var("index"),position=array(var("x"),var("y")),visibilityProbability=var("probability"),maskSupported=var("supported"),
        status=branch(and_(var("supported"),compare("ge",var("probability"),const(calibration["minimum_visibility"]))),const("observed-inferred"),const("insufficient-evidence")),
        covariance=const([[calibration["coordinate_sigma"][0]**2,0.0],[0.0,calibration["coordinate_sigma"][1]**2]]),units=const("normalized-image"),frame=var("source"))))
    functions["measure.distance"]=function(["landmarks","pair","metric"],bind([
        ("left",get(at(var("landmarks"),at(var("pair"),const(0))),"/position")),
        ("right",get(at(var("landmarks"),at(var("pair"),const(1))),"/position")),
    ],arithmetic("sqrt",total(map_(const([0,1]),"axis",square(arithmetic("mul",arithmetic("sub",at(var("left"),var("axis")),at(var("right"),var("axis"))),at(var("metric"),var("axis")))))))))
    functions["measure.ratio"]=function(["declaration","landmarks","source","extent","metric"],bind([
        ("ids",concat(get(var("declaration"),"/numerator"),get(var("declaration"),"/denominator"))),
        ("supported",all_(var("ids"),"index",branch(compare("lt",var("index"),length(var("landmarks"))),
            compare("eq",get(at(var("landmarks"),var("index")),"/status"),const("observed-inferred")),const(False)))),
    ],branch(var("supported"),bind([
        ("numerator",call("measure.distance",var("landmarks"),get(var("declaration"),"/numerator"),var("metric"))),
        ("denominator",call("measure.distance",var("landmarks"),get(var("declaration"),"/denominator"),var("metric"))),
        ("displacement",arithmetic("mul",const(2.0),arithmetic("sqrt",total(map_(const([0,1]),"axis",square(arithmetic("mul",at(const(calibration["coordinate_sigma"]),var("axis")),at(var("metric"),var("axis"))))))))),
    ],branch(and_(compare("ge",var("denominator"),get(var("declaration"),"/minimum_denominator")),compare("gt",var("denominator"),var("displacement"))),bind([
        ("value",arithmetic("div",var("numerator"),var("denominator"))),
        ("lower",arithmetic("div",arithmetic("max",const(0.0),arithmetic("sub",var("numerator"),var("displacement"))),arithmetic("add",var("denominator"),var("displacement")))),
        ("upper",arithmetic("div",arithmetic("add",var("numerator"),var("displacement")),arithmetic("sub",var("denominator"),var("displacement")))),
        ("uncertainty",arithmetic("add",arithmetic("max",arithmetic("sub",var("value"),var("lower")),arithmetic("sub",var("upper"),var("value"))),get(var("declaration"),"/perspective_uncertainty"))),
    ],record(status=const("observed-inferred"),value=var("value"),uncertainty=var("uncertainty"),
        interval=array(arithmetic("max",const(0.0),arithmetic("sub",var("value"),var("uncertainty"))),arithmetic("add",var("value"),var("uncertainty"))),
        units=const("ratio"),frame=var("source"),landmarks=var("ids"),projection=record(metric=const("source-pixel-diagonal"),sourceExtent=var("extent")),
        perspectiveResolved=compare("le",get(var("declaration"),"/perspective_uncertainty"),const(0)))),
        const({"status":"insufficient-evidence","value":None}))),const({"status":"insufficient-evidence","value":None}))))
    functions["measure.region"]=function(["pixels","masks","maskHeight","maskWidth","landmarks","region","source"],bind([
        ("mask",at(var("masks"),var("region"))),
        ("support",filter_(range_(length(var("mask"))),"pixel",at(var("mask"),var("pixel")))),
        ("core",filter_(var("support"),"pixel",call("measure.core",var("mask"),var("masks"),var("region"),var("pixel"),var("maskHeight"),var("maskWidth")))),
        ("indices",filter_(range_(integer("mul",at(get(var("pixels"),"/shape"),const(2)),at(get(var("pixels"),"/shape"),const(3)))),"pixel",
            call("measure.sample",var("pixel"),var("pixels"),var("core"),var("maskHeight"),var("maskWidth")))),
        ("rgb",map_(var("indices"),"pixel",map_(const([0,1,2]),"channel",call("measure.pixel",var("pixels"),var("pixel"),var("channel"))))),
        ("chromatic",filter_(var("rgb"),"rgb",compare("ge",total(var("rgb")),const(policy["minimum_chromatic_sum"])))),
        ("points",map_(var("support"),"pixel",call("measure.point",var("pixel"),var("maskHeight"),var("maskWidth")))),
        ("centroid",branch(compare("eq",length(var("points")),const(0)),const(None),
            map_(const([0,1]),"axis",arithmetic("div",total(map_(var("points"),"point",at(var("point"),var("axis")))),length(var("points")))))),
        ("covariance",branch(compare("eq",length(var("points")),const(0)),const(None),map_(const([0,1]),"left",map_(const([0,1]),"right",
            arithmetic("div",total(map_(var("points"),"point",arithmetic("mul",arithmetic("sub",at(var("point"),var("left")),at(var("centroid"),var("left"))),
                arithmetic("sub",at(var("point"),var("right")),at(var("centroid"),var("right")))))),length(var("points"))))))),
        ("observed_landmarks",map_(range_(at(get(var("landmarks"),"/shape"),const(2))),"index",
            call("measure.landmark",var("landmarks"),var("region"),var("index"),var("mask"),var("maskHeight"),var("maskWidth"),var("source")))),
        ("extent",array(at(get(var("pixels"),"/shape"),const(2)),at(get(var("pixels"),"/shape"),const(3)))),
        ("diagonal",arithmetic("sqrt",total(map_(var("extent"),"size",square(var("size")))))),
        ("metric",array(arithmetic("div",at(var("extent"),const(1)),var("diagonal")),arithmetic("div",at(var("extent"),const(0)),var("diagonal")))),
    ],record(region=var("region"),source=var("source"),
        support=record(sourcePixelIndices=var("indices"),maskIndices=var("support"),coreMaskIndices=var("core"),
            maskShape=array(var("maskHeight"),var("maskWidth")),sourceExtent=array(at(get(var("pixels"),"/shape"),const(2)),at(get(var("pixels"),"/shape"),const(3))),
            mapping=const("pixel-center-to-mask-cell; excludes competing subject support")),
        color=record(space=const("actual-decoded-code-values"),quantilePositions=const(policy["quantiles"]),
            channels=map_(const([0,1,2]),"channel",call("measure.robust",map_(var("rgb"),"rgb",at(var("rgb"),var("channel"))))),
            chromaticity=map_(const([0,1]),"channel",call("measure.robust",map_(var("chromatic"),"rgb",arithmetic("div",at(var("rgb"),var("channel")),total(var("rgb")))))),
            status=branch(compare("ge",length(var("indices")),const(policy["minimum_pixels"])),const("observed-inferred"),const("insufficient-evidence"))),
        shape=record(area=arithmetic("div",length(var("support")),integer("mul",var("maskHeight"),var("maskWidth"))),
            centroid=var("centroid"),covariance=var("covariance"),boundaryLength=total(map_(var("support"),"pixel",call("measure.boundary",var("mask"),var("pixel"),var("maskHeight"),var("maskWidth")))),
            units=const("normalized-image"),perspectiveResolved=const(False)),
        landmarks=var("observed_landmarks"),ratios=object_(const(policy.get("ratios",[])),"declaration",get(var("declaration"),"/id"),
            call("measure.ratio",var("declaration"),var("observed_landmarks"),var("source"),var("extent"),var("metric"))),
        calibration=const(policy["revision"]),canonicalWrite=const(False))))
    functions["measure.all"]=function(["pixels","masks","maskShape","landmarks","source"],bind([
        ("shape",get(var("pixels"),"/shape")),
        ("valid",require(and_(compare("eq",length(var("shape")),const(4)),compare("eq",at(var("shape"),const(0)),const(1)),
            compare("in",at(var("shape"),const(1)),const([3,4])),compare("gt",at(var("shape"),const(2)),const(0)),compare("gt",at(var("shape"),const(3)),const(0)),
            compare("le",integer("mul",at(var("shape"),const(2)),at(var("shape"),const(3))),const(policy["maximum_pixels"])),
            compare("eq",length(var("maskShape")),const(2)),all_(var("maskShape"),"size",and_(kind_is(var("size"),"integer"),compare("gt",var("size"),const(0)))),
            compare("le",integer("mul",at(var("maskShape"),const(0)),at(var("maskShape"),const(1))),const(policy["maximum_pixels"])),
            compare("gt",length(var("masks")),const(0)),compare("le",length(var("masks")),const(policy["maximum_regions"])),
            all_(var("masks"),"mask",and_(compare("eq",length(var("mask")),integer("mul",at(var("maskShape"),const(0)),at(var("maskShape"),const(1)))),all_(var("mask"),"sample",kind_is(var("sample"),"boolean")))),
            compare("eq",length(get(var("landmarks"),"/shape")),const(4)),
            compare("eq",at(get(var("landmarks"),"/shape"),const(0)),const(1)),compare("eq",at(get(var("landmarks"),"/shape"),const(1)),length(var("masks"))),
            compare("eq",at(get(var("landmarks"),"/shape"),const(3)),const(3)),compare("le",at(get(var("landmarks"),"/shape"),const(2)),const(policy["maximum_landmarks"])),
            compare("eq",length(get(var("landmarks"),"/values")),integer("mul",integer("mul",length(var("masks")),at(get(var("landmarks"),"/shape"),const(2))),const(3))),
            all_(get(var("landmarks"),"/values"),"value",kind_is(var("value"),"number")),
            all_(get(var("pixels"),"/values"),"value",and_(kind_is(var("value"),"number"),compare("ge",var("value"),const(-1)),compare("le",var("value"),const(1))))),
            const(True),"complete-actual-source-measurement-domain")),
        ("pixels_actual",require(compare("eq",length(get(var("pixels"),"/values")),integer("mul",at(var("shape"),const(1)),
            integer("mul",at(var("shape"),const(2)),at(var("shape"),const(3))))),const(True),"actual-source-pixel-coverage")),
    ],map_(range_(length(var("masks"))),"region",call("measure.region",var("pixels"),var("masks"),at(var("maskShape"),const(0)),at(var("maskShape"),const(1)),var("landmarks"),var("region"),var("source")))))
    return functions


def streamed_measurement_functions(policy, maximum_source_bytes):
    """Reuse the acquired geometry/landmark policy with exact source-code statistics.

    Only the full-raster color/support path changes. The source-owned native
    primitive consumes the actual eroded, mutually exclusive region cores and
    original handle, not a supplied histogram or resized perception image.
    """
    if type(maximum_source_bytes) is not int or maximum_source_bytes <= 0:
        raise ValueError("An explicit original source-byte grant is required")
    policy=measurement_policy(policy)
    functions=measurement_functions(policy)
    region=functions["measure.region"]
    region["parameters"].append("streamedRegions")
    body=region["body"]
    body["bindings"]=[row for row in body["bindings"] if row["name"] not in ("indices","rgb","chromatic")]
    body["bindings"].append({"name":"streamedRegion","value":at(var("streamedRegions"),var("region"))})
    fields=body["body"]["fields"]
    support=fields["support"]["fields"]
    del support["sourcePixelIndices"]
    support.update(sourcePixelRuns=get(var("streamedRegion"),"/sourcePixelRuns"),
                   sourcePixelCount=get(var("streamedRegion"),"/sourcePixelCount"),
                   sourcePixelIndexEncoding=const("sorted-half-open-source-pixel-runs"))
    fields["color"]=get(var("streamedRegion"),"/color")
    fields["texture"]=get(var("streamedRegion"),"/texture",None)
    fields["appearanceLandmarks"]=get(var("streamedRegion"),"/appearanceLandmarks",None)

    aggregate=functions["measure.all"]["body"]
    valid=next(row for row in aggregate["bindings"] if row["name"]=="valid")["value"]["condition"]["items"]
    # Retain every existing shape, mask and landmark assertion; only the
    # obsolete complete decoded tensor assertion is replaced.
    pixel_values=valid.pop()
    if pixel_values!=all_(get(var("pixels"),"/values"),"value",and_(kind_is(var("value"),"number"),compare("ge",var("value"),const(-1)),compare("le",var("value"),const(1)))):
        raise ValueError("Unexpected original raster validation")
    valid.extend([compare("eq",get(var("pixels"),"/sourceRasterRetained"),const(False)),
                  compare("eq",get(var("pixels"),"/source"),var("source"))])
    aggregate["bindings"]=[row for row in aggregate["bindings"] if row["name"]!="pixels_actual"]
    mh,mw=at(var("maskShape"),const(0)),at(var("maskShape"),const(1))
    source_extent=array(at(var("shape"),const(2)),at(var("shape"),const(3)))
    source=var("source")
    def request(operation,**fields):
        return {"op":"native.query","request":scoped_request(source,operation=const(operation),id=get(source,"/object"),**fields)}
    cores=map_(range_(length(var("masks"))),"region",bind([
        ("mask",at(var("masks"),var("region"))),
        ("support",filter_(range_(length(var("mask"))),"pixel",at(var("mask"),var("pixel")))),
    ],filter_(var("support"),"pixel",call("measure.core",var("mask"),var("masks"),var("region"),var("pixel"),mh,mw))))
    measured=request("measureImageRegions",codec=bounded_image_codec(get(var("sourceInfo"),"/mime")),
        maximumSourceBytes=const(maximum_source_bytes),maximumPixels=const(policy["maximum_pixels"]),
        maximumRegions=const(policy["maximum_regions"]),minimumPixels=const(policy["minimum_pixels"]),
        opacityThreshold=const(policy["opacity_threshold"]),minimumChromaticSum=const(policy["minimum_chromatic_sum"]),
        quantiles=const(policy["quantiles"]),maskShape=var("maskShape"),cores=var("cores"),appearanceLandmarks=const(True),
        sourceExtent=source_extent,sourceSha256=get(var("pixels"),"/sourceSha256"),decodedRasterWitness=const(True))
    aggregate["bindings"].extend([
        {"name":"sourceInfo","value":get(request("resourceInfo"),"/info")},
        {"name":"sourceValid","value":require(compare("eq",get(var("sourceInfo"),"/sha256"),get(var("pixels"),"/sourceSha256")),const(True),"actual-measurement-original-digest")},
        {"name":"cores","value":cores},
        {"name":"measured","value":measured},
        {"name":"streamedRegions","value":require(and_(
            compare("eq",get(var("measured"),"/sourceSha256"),get(var("sourceInfo"),"/sha256")),
            compare("eq",get(var("measured"),"/sourceExtent"),source_extent),
            compare("eq",get(var("measured"),"/completeOriginalCoverage"),const(True)),
            compare("eq",length(get(var("measured"),"/regions")),length(var("masks"))),
            all_(range_(length(var("masks"))),"i",compare("eq",get(at(get(var("measured"),"/regions"),var("i")),"/region"),var("i")))),
            get(var("measured"),"/regions"),"authenticated-complete-original-region-coverage")},
    ])
    aggregate["body"]["body"]["args"].append(var("streamedRegions"))
    aggregate["body"]=record(measurements=aggregate["body"],decodedRasterWitness=get(var("measured"),"/decodedRasterWitness",None))
    return functions


def measurement_program(policy, *, maximum_source_bytes=None):
    inputs={"op":"input","path":""}
    functions=(measurement_functions(policy) if maximum_source_bytes is None else
               streamed_measurement_functions(policy,maximum_source_bytes))
    functions.update(catalog_functions(policy))
    observed=call("measure.all",get(inputs,"/pixels"),get(inputs,"/masks"),get(inputs,"/maskShape"),get(inputs,"/landmarks"),get(inputs,"/source"))
    bindings=[("measurements",observed)] if maximum_source_bytes is None else [
        ("sourceObservation",observed),("measurements",get(var("sourceObservation"),"/measurements"))]
    result=record(measurements=var("measurements"),catalog=call("measure.catalog",var("measurements")),summary=call("measure.summary",var("measurements")),
                calibration=const(measurement_policy(policy)["revision"]),canonicalWrite=const(False))
    if maximum_source_bytes is not None:result["fields"]["decodedRasterWitness"]=get(var("sourceObservation"),"/decodedRasterWitness",None)
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":bind(bindings,result)}



def catalog_functions(policy):
    """The decoder may associate semantic roles only with these actual values."""
    policy=measurement_policy(policy)
    floors=policy["uncertainty_floors"]
    f={}
    entry=record(measurement=var("key"),region=get(var("row"),"/region"),value=var("value"),uncertainty=var("uncertainty"),units=var("units"),
        frame=get(var("row"),"/source"),source=get(var("row"),"/source"),support=var("support"),calibration=get(var("row"),"/calibration"),
        perspectiveResolved=var("perspective"),status=const("observed-inferred"),canonicalWrite=const(False))
    f["measure.entry"]=function(["row","name","value","uncertainty","units","support","perspective"],bind([
        ("key",concat(at(const([f"region/{i}/" for i in range(policy["maximum_regions"])]),get(var("row"),"/region")),var("name"))),
    ],branch(compare("eq",var("value"),const(None)),const([]),array(array(var("key"),require(compare("gt",var("uncertainty"),const(0)),entry,"actual-measurement-uncertainty"))))))
    groups=[]
    for name,count,floor,units in (("channels",3,"code_value","code-value"),("chromaticity",2,"chromaticity","code-chromaticity")):
        sample=get(var("row"),"/color/"+name)
        values=at(sample,var("channel"))
        names=const([f"color/{name}/{i}" for i in range(count)])
        groups.append(branch(compare("eq",get(var("row"),"/color/status"),const("observed-inferred")),flat(map_(range_(const(count)),"channel",
            branch(compare("ge",get(values,"/count"),const(policy["minimum_pixels"])),call("measure.entry",var("row"),at(names,var("channel")),get(values,"/median"),
                arithmetic("max",const(floors[floor]),get(values,"/medianAbsoluteDeviation")),const(units),record(path=array(const("color"),const(name),var("channel"))),const(False)),const([])))),const([])))
    shape=concat(
        call("measure.entry",var("row"),const("shape/area"),get(var("row"),"/shape/area"),const(floors["area"]),const("image-area-fraction"),const({"path":["shape","area"]}),const(False)),
        call("measure.entry",var("row"),const("shape/boundary"),get(var("row"),"/shape/boundaryLength"),const(floors["boundary_length"]),const("normalized-image"),const({"path":["shape","boundaryLength"]}),const(False)),
        flat(map_(const([0,1]),"axis",call("measure.entry",var("row"),at(const(["shape/centroid/0","shape/centroid/1"]),var("axis")),at(get(var("row"),"/shape/centroid"),var("axis")),
            const(floors["centroid"]),const("normalized-image"),record(path=array(const("shape"),const("centroid"),var("axis"))),const(False)))))
    groups.append(branch(compare("gt",length(get(var("row"),"/support/maskIndices")),const(0)),shape,const([])))
    landmark=var("landmark")
    groups.append(flat(map_(get(var("row"),"/landmarks"),"landmark",branch(compare("eq",get(landmark,"/status"),const("observed-inferred")),
        flat(map_(const([0,1]),"axis",call("measure.entry",var("row"),at(at(const([[f"landmark/{i}/{axis}" for axis in (0,1)] for i in range(policy["maximum_landmarks"])]),get(landmark,"/index")),var("axis")),
            at(get(landmark,"/position"),var("axis")),arithmetic("sqrt",at(at(get(landmark,"/covariance"),var("axis")),var("axis"))),const("normalized-image"),
            record(path=array(const("landmarks"),get(landmark,"/index"),const("position"),var("axis"))),const(False)))),const([])))))
    ratio=at(get(var("row"),"/ratios"),var("identity"))
    groups.append(flat(map_({"op":"keys","value":get(var("row"),"/ratios")},"identity",branch(compare("eq",get(ratio,"/status"),const("observed-inferred")),
        call("measure.entry",var("row"),concat(const("ratio/"),var("identity")),get(ratio,"/value"),get(ratio,"/uncertainty"),const("ratio"),
            record(path=array(const("ratios"),var("identity")),landmarks=get(ratio,"/landmarks")),get(ratio,"/perspectiveResolved")),const([])))))
    f["measure.catalog"]=function(["measurements"],{"op":"object","entries":flat(map_(var("measurements"),"row",concat(*groups)))})
    f["measure.summary"]=function(["measurements"],map_(var("measurements"),"row",record(**{key:get(var("row"),"/"+key) for key in ("region","source","color","shape","landmarks","ratios","calibration")})))
    return f
