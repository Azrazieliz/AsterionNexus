"""E09 compiler terms for target-local parameter acquisition.

A proposal cannot know the fresh target object IDs before relocation. Capture
asset identities on the *operative* graphs before binding them to bytes, then
derive the target's existing tensor.acquire enrollment from those same edges.
No parameter updates, training samples or host grants are produced here.
"""
from .construction_native import and_, flat, fold, kind_is, range_
from .identification_native import all_, keys, object_
from .portable_acquisition import contract, policy
from .production_native import integer, length
from .resolver_native import (array, at, bind, branch, call, compare, concat, const,
    filter_, function, get, map_, merge, record, require, unique, var)


OPERATION = "asterion.acquire.parameters"


def graph_functions(maximum_input_bytes):
    """Match the five actual native kernel graph slots, not arbitrary metadata."""
    functions = {}
    local, leaf, asset = var("local"), var("leaf"), var("asset")
    n = var("n")
    functions["fit.index"] = function(["n"], concat(
        branch(compare("lt", n, const(10)), const(""), call("fit.index", integer("div", n, const(10)))),
        at(const(list("0123456789")), integer("rem", n, const(10)))))
    functions["fit.escape"] = function(["key"], fold({"op":"text.chars","value":var("key")}, "ch", const(""),
        concat(var("acc"), branch(compare("eq",var("ch"),const("/")),const("~1"),
               branch(compare("eq",var("ch"),const("~")),const("~0"),var("ch"))))))
    parameters = var("params")
    owned = and_(kind_is(leaf,"object"),compare("eq",keys(leaf),const(["ownedAsset"])))
    selected = and_(compare("eq",get(var("graph"),"/origin",None),const("asterion-developed")),
                    compare("eq",get(var("graph"),"/version",0),const(1)),
                    kind_is(get(var("graph"),"/nodes",None),"array"),
                    kind_is(parameters,"object"),compare("gt",length(parameters),const(0)),
                    all_(keys(parameters),"local",bind([("leaf",at(parameters,local))],owned)))
    functions["fit.graph"] = function(["object","pointer","graph"],bind([
        ("params",get(var("graph"),"/parameters",{})),
    ],branch(selected,array(record(object=var("object"),pointer=var("pointer"),
        parameters=object_(keys(parameters),"local",local,get(at(parameters,local),"/ownedAsset")),
        inputSignatures=get(var("graph"),"/inputs"),outputs=get(var("graph"),"/outputs"),
        entry=get(var("graph"),"/entry",None),ownedArchitecture=get(var("graph"),"/owned_architecture",None))),const([]))))
    def slot(suffix):
        return call("fit.graph",var("object"),const("/payload"+suffix),
                    get(var("source"),suffix,{}) if suffix else var("source"))
    encoder = slot("/encoder")
    kernel = var("kernel")
    functions["fit.slots"] = function(["object","kernel","source"],
        branch(compare("eq",kernel,const("tensor.program")),slot(""),
        branch(compare("eq",kernel,const("tensor.flow")),slot("/field"),
        branch(compare("eq",kernel,const("sequence.decode")),concat(slot("/forward"),encoder),
        branch(and_(compare("eq",kernel,const("sequence.encode")),
                    compare("ne",get(var("source"),"/encode_only",False),const(True))),encoder,const([]))))))

    # The native acquisition candidate writer updates every graph alias and
    # the retained descriptors/lineage in the actual relocated mechanisms.
    graph, item, key = var("graph"), var("item"), var("key")
    stem = concat(get(graph,"/object"),const("#"),get(graph,"/pointer"))
    graph_bindings = flat(map_(var("graphs"),"graph",
        map_(keys(get(graph,"/parameters")),"local",record(table=const("objects"),
            id=get(graph,"/object"),kind=const("parameter"),
            pointer=concat(get(graph,"/pointer"),const("/parameters/"),call("fit.escape",local)),
            parameter=at(get(graph,"/parameters"),local)))))
    assets = get(item,"/mechanism/payload/acquiredAssets",[])
    alias_rows = flat(map_(var("emitted"),"item",map_(range_(length(assets)),"idx",
        bind([("asset",at(assets,var("idx")))],record(table=const("mechanisms"),
            id=get(item,"/mechanism/id"),parameter=get(asset,"/name"),expected=get(asset,"/state"),
            path=concat(const("/payload/acquiredAssets/"),call("fit.index",var("idx")),const("/")))))))
    alias = var("alias")
    def links(suffix, **more):
        return map_(var("aliases"),"alias",record(table=get(alias,"/table"), id=get(alias,"/id"),
            parameter=get(alias,"/parameter"), pointer=concat(get(alias,"/path"),const(suffix)),**more))
    numerical = policy({**policy(), "maximumInputBytes":maximum_input_bytes})
    declarations = object_(var("names"),"key",key,bind([
        ("asset",at(var("catalog"),key)),
    ],merge(get(asset,"/descriptor"),record(originModel=get(asset,"/model"),
        trainable=get(asset,"/trainable",False),acquisition=get(asset,"/acquisition")))))
    functions["fit.program"] = function(["graphs","emitted","catalog"],bind([
        ("bindings",graph_bindings),
        ("names",unique(map_(var("bindings"),"binding",get(var("binding"),"/parameter")))),
        ("aliases",filter_(alias_rows,"alias",compare("in",get(alias,"/parameter"),var("names")))),
        ("parameters",declarations),
    ],record(schema=const("asterion.native-acquisition/1"),origin=const("asterion-developed"),
        source=const("authenticated-operational-episodes"),
        graphs=object_(var("graphs"),"graph",stem,graph), parameters=var("parameters"),
        bindings=concat(var("bindings"),links("descriptor",kind=const("parameter"))),
        lineageBindings=links("acquisition"),stateBindings=links("state",expected=get(alias,"/expected")),
        policy=const(numerical),initialCompetence=const("retained-actual-acquired-parents"),
        releaseAuthority=const("independent-evolution-gates"))))
    return functions


def enrollment_terms(inputs):
    """Do not overwrite an explicit acquisition provider or create a new effect."""
    op = const(OPERATION)
    existing = get(var("data"),"/nativeAcquisitionOperations",{})
    collision = {"op":"or","items":[compare("in",op,keys(var("operations"))),
        compare("in",op,keys(get(var("proposal"),"/exports"))),compare("in",op,keys(existing))]}
    mechanism = var("fit_mechanism")
    program = get(mechanism,"/program")
    program_id = get(program,"/id")
    mechanism_id = get(mechanism,"/mechanism/id")
    name = var("fit_key")
    identifier = {"op":"identity","namespace":var("target_namespace"),
                  "seed":get(inputs,"/seed"),"stream":"E09-target-parameter-acquisition"}
    item = var("item")
    # Only callable mappings, never an unselected proposal or diagnostic graph.
    callable_ids = map_({"op":"entries","value":var("operations")},"pair",at(var("pair"),const(1)))
    graphs = flat(map_(filter_(var("mechanisms"),"item",
        compare("in",get(item,"/mechanism/id"),callable_ids)),"item",get(item,"/trainingGraphs",[])))
    generate = branch(collision,const([]),graphs)
    active = var("fit_enabled")
    automatic = get(var("fit_program"),"/parameters",{})
    can_fit = filter_(keys(automatic),"p",compare("eq",get(at(automatic,var("p")),"/trainable"),const(True)))
    export = record(object=mechanism_id,contract=const(contract()),policy=get(inputs,"/objective/export_policy"),
                    closureRoots=array(record(table=const("mechanisms"),id=mechanism_id)))
    enrollment = record(mechanism=mechanism_id,program=program_id,source=const("authenticated-operational-episodes"),
        graphs=keys(get(program,"/payload/graphs")),parameters=keys(get(program,"/payload/parameters")),
        canonicalWrite=const(False),independentReleaseRequired=const(True))
    return [
        ("fit_graphs",generate),
        ("fit_program",branch(compare("gt",length(var("fit_graphs")),const(0)),
            call("fit.program",var("fit_graphs"),var("mechanisms"),call("closure.catalog")),const({}))),
        ("fit_enabled",compare("gt",length(can_fit),const(0))),
        ("fit_key",const("$owned.parameter.acquisition")),
        ("fit_mechanism",branch(active,require(compare("eq",compare("in",name,keys(var("ids"))),const(False)),
            call("closure.mechanism",record(key=name,kernel=const("tensor.acquire"),mode=const("deterministic"),
                contract=const(contract()),program=var("fit_program")),
                merge(var("ids"),record(**{"$owned.parameter.acquisition":identifier})),var("target_namespace"),
                get(inputs,"/seed"),get(inputs,"/revision"),const(True)),"exact-local-training-identity"),const(None))),
        ("mechanisms",branch(active,concat(var("mechanisms"),array(mechanism)),var("mechanisms"))),
        ("objects",branch(active,concat(var("objects"),array(program)),var("objects"))),
        ("operations",branch(active,merge(var("operations"),record(**{OPERATION:mechanism_id})),var("operations"))),
        ("data",branch(active,merge(var("data"),record(nativeAcquisitionOperations=merge(existing,
            record(**{OPERATION:enrollment})))),var("data"))),
        ("fit_export",branch(active,record(**{OPERATION:export}),const({}))),
    ]
