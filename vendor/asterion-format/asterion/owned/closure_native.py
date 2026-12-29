"""E09-owned neutral record and portable closure construction.

The neural/symbolic provider supplies actual native objects and operation
programs. This compiler binds identities, materializes real hard-bound Core
bodies, preserves acquired parameter descriptors and outputs exact transfer
obligations. Filesystem staging, independent evaluation and owner signatures
remain separately granted host effects. No output here is an accepted file.
"""
from __future__ import annotations

from .contracts import OwnedFault
from .resolver_native import const, var, record, array, get, at, bind, call, compare, branch, map_, filter_, concat, merge, require, function
from .production_native import length, integer, native_invocation, value_functions, scoped_request
from .construction_native import kind_is, and_, or_, flat, range_, fold
from .identification_native import all_, keys, object_
from .creator_tree import tree_functions


DERIVATIVES = tuple([f"K{i:02}" for i in range(1, 8)] + [f"E{i:02}" for i in range(1, 10)])
KERNELS = ("tensor.program", "tensor.flow", "tensor.acquire", "native.program", "sequence.encode", "sequence.decode",
           "media.encode", "media.decode", "media.render", "media.transport", "media.inverse-transport", "signal.program", "mechanics.program", "geometry.ray-query")
LEARNED = ("tensor.program", "tensor.flow", "sequence.encode", "sequence.decode")


def _projected_record(**fields):
    # Keep computed fields as expressions until native execution. The same
    # shapes in literal records denote typed chunks or native byte strings.
    return {"op": "object", "entries": array(*(array(const(key), value) for key, value in fields.items()))}


def file_candidate_schema(derivative, *, complete_file=False, **limits):
    """Reuse the lossless value transport; the actual domain stays independent."""
    from ..knowledge_providers import native_candidate_schema
    if derivative not in DERIVATIVES:
        raise OwnedFault("invalid_derivative", "Portable construction targets one of the sixteen established derivatives")
    result = native_candidate_schema("K01", **limits)
    result["properties"]["derivative"] = {"const": derivative}
    # All callers of the portable native tree compiler consume a connected
    # ordered object at root zero, including observation and derivative
    # architecture proposals. Invalid trees must never occupy a completed
    # decoder slot even when the caller uses a non-complete-file proposal.
    result["nativeTree"] = True
    result["properties"]["root"] = {"const": 0}
    # The complete-file compiler already consumes a root at index zero and
    # eleven named top-level values (derivative, three record lists,
    # mechanisms, content, operations, exports, data, uncertainty, discovery).
    # Expose these necessary structural minima to the search, not arbitrary
    # limits on content or a promise that twelve nodes form a complete file.
    if complete_file:
        maximum_nodes=limits.get("maximum_nodes",65536)
        maximum_items=limits.get("maximum_items",65536)
        if maximum_nodes<12 or maximum_items<11:
            raise OwnedFault("invalid_schema","Complete native file cannot fit the actual typed tree grant")
        result["nativeTree"] = True
        result["properties"]["root"] = {"const": 0}
        result["properties"]["nodes"]["minItems"] = 12
        # The compiler has always required a connected object proposal. Make
        # that root shape visible to the grammar before exploring arbitrary
        # remaining value nodes. No additional domain content is prescribed.
        keys=("assertions","content","data","derivative","discovery","exports","mechanisms",
              "objects","operations","relations","uncertainty")
        child={"type":"integer","minimum":1,"maximum":maximum_nodes-1}
        # Match the canonical teacher's sorted root entries. The compiler
        # consumes these eleven keys; extra extension entries may follow
        # and all specialist objects, data and programs stay unconstrained
        # by this transport grammar.
        entries={"type":"array","minItems":len(keys),"maxItems":maximum_items,
            "prefixItems":[{"type":"object","properties":{"key":{"const":key},"value":child}} for key in keys],
            "items":{"type":"object","properties":{"key":{"type":"string","maxLength":limits.get("maximum_string_bytes",1<<20)},"value":child}}}
        result["properties"]["nodes"]["prefixItems"]=[{"type":"object","properties":{
            "id":{"const":0},"kind":{"const":"object"},"entries":entries}}]
    return result


def compact_file_candidate_schema(derivative, *, maximum_nodes=65536, maximum_items=65536, maximum_string_bytes=1<<20, blueprint=False):
    """Preorder wire with type-specific values and implicit child identities."""
    legacy=file_candidate_schema(derivative,complete_file=True,maximum_nodes=maximum_nodes,
        maximum_items=maximum_items,maximum_string_bytes=maximum_string_bytes)
    string={"type":"string","maxLength":maximum_string_bytes}
    obj=lambda key,field: {"type":"object","properties":{key:field}}
    root_keys=legacy["properties"]["nodes"]["prefixItems"][0]["properties"]["entries"]["prefixItems"]
    keys=([{"const":"data"},{"const":"derivative"}] if blueprint else [row["properties"]["key"] for row in root_keys])
    root=obj("o",{"type":"array","minItems":len(keys),"maxItems":maximum_items,"prefixItems":keys,"items":string})
    object_keys={"type":"array","maxItems":maximum_items,"items":string}
    types=[obj("o",object_keys),obj("a",{"type":"integer","minimum":0,"maximum":maximum_items}),
           obj("s",string),obj("i",{"type":"integer"}),obj("n",{"type":"number"}),
           obj("b",{"type":"boolean"}),obj("z",{"type":"null"})]
    return {"type":"object","compactNativeTree":True,**({"semanticBlueprintTree":True} if blueprint else {}),
        "properties":{"derivative":{"const":derivative},
        "nodes":{"type":"array","minItems":3 if blueprint else 12,"maxItems":maximum_nodes,"prefixItems":[root],"items":{"oneOf":types}}}}


def closure_functions(namespace, *, asset_catalog, maximum_input_bytes, derivative):
    """Compile actual identities/programs/bytes; all source assets are owned pins."""
    from .package import native_dispatch_relocation
    from .closure_acquisition_native import graph_functions
    if not isinstance(asset_catalog, dict):
        raise OwnedFault("unacquired", "E09 has no actual acquired construction asset catalog")
    functions = graph_functions(maximum_input_bytes)
    invocation_inputs = {"op": "input", "path": ""}
    incoming = get(invocation_inputs, "/acquiredAssets", {})
    functions["closure.catalog"] = function([], require(all_(keys(incoming), "key", {"op":"not", "value":compare("in", var("key"), const(sorted(asset_catalog)))}),
        merge(const(asset_catalog), incoming), "new-acquisition-does-not-rewrite-earlier-owned-catalog"))
    functions["closure.media-catalog"] = function([], get(invocation_inputs, "/mediaAssets", {}))
    functions["closure.fit-catalog"] = function([], get(invocation_inputs, "/fittedKnowledge", {}))
    functions["closure.retained-voice"] = function([], get(invocation_inputs, "/retainedVocalKnowledge", {}))
    # Only the actual signed evidence context supplies candidate induction
    # scopes. A provider cannot invent a measured mechanism identity.
    source=var("source")
    functions["closure.measurement-declaration"]=function(["source"],bind([
        ("direct",get(source,"/native/payload/mechanismEvidence",None)),
        ("plan",get(source,"/native/payload/mechanismMeasurementPlan",None)),
    ],require(or_(compare("eq",var("direct"),const(None)),compare("eq",var("plan"),const(None))),
        branch(compare("ne",var("direct"),const(None)),var("direct"),
            branch(compare("ne",var("plan"),const(None)),var("plan"),const({}))),
        "unambiguous-signed-mechanism-observation")))
    observed=call("closure.measurement-declaration",source)
    observed_sources={"op":"filter","value":get(invocation_inputs,"/evidence"),"itemName":"source",
        "body":and_(compare("eq",get(source,"/epistemic",None),const("retained-signed-native-source")),
            compare("in",get(observed,"/schema",None),const(["asterion.mechanism-observation/1","asterion.mechanism-measurement-plan/1"])),
            compare("eq",get(observed,"/derivative",None),const(derivative)))}
    functions["closure.induction-catalog"]=function([],{"op":"unique","value":map_(observed_sources,"source",record(
        mechanism=get(observed,"/mechanism"),contract=get(observed,"/contract"),
        inputs=get(observed,"/inputs"),outputs=get(observed,"/outputs")))})
    functions["closure.fit-resources"] = function([],object_(flat(map_(keys(call("closure.fit-catalog")),"fit",
        map_(get(at(call("closure.fit-catalog"),var("fit")),"/resources",[]),"resource",record(
            name=concat(var("fit"),const("/"),get(var("resource"),"/name")),resource=var("resource"),fit=var("fit"))))),
        "row",get(var("row"),"/name"),var("row")))
    functions["closure.fit-resource-id"] = function(["name","kind"],{"op":"identity",
        "namespace":get(invocation_inputs,"/objective/namespace"),"seed":branch(compare("gt",length(call("closure.retained-voice")),const(0)),
            record(name=var("name"),kind=var("kind"),retainedRevision=get(call("closure.retained-voice"),"/source/revision")),
            record(name=var("name"),kind=var("kind"))),"stream":"E09-fitted-native-resource"})
    characters = {character: ord(character) for character in "0123456789abcdef-:"}
    functions["closure.ascii-id"] = function(["identity"], require(compare("eq", length(var("identity")), const(73)),
        _projected_record(nativeBytes=map_({"op": "text.chars", "value": var("identity")}, "character", at(const(characters), var("character")))), "actual-neutral-semantic-id"))
    emitted = require(const(False), const(None), "unknown-portable-kernel")
    for kernel in reversed(KERNELS):
        relocation = native_dispatch_relocation(max_input_bytes=maximum_input_bytes, kernel=kernel)
        body = {"op": "bytes.concat", "args": [const({"nativeBytes": list(relocation["prefix"])}), call("closure.ascii-id", var("program_id")), const({"nativeBytes": list(relocation["suffix"])})]}
        emitted = branch(compare("eq", var("kernel"), const(kernel)), body, emitted)
    functions["closure.core-body"] = function(["kernel", "program_id"], emitted)
    value = var("value")
    is_object, is_array = kind_is(value, "object"), kind_is(value, "array")
    native_ref = and_(is_object, compare("eq", keys(value), const(["nativeRef"])))
    asset_ref = and_(is_object, compare("eq", keys(value), const(["ownedAsset"])))
    resource_ref = and_(is_object, compare("eq", keys(value), const(["nativeResource"])))
    fitted_ref = and_(is_object, compare("eq", keys(value), const(["nativeFit"])))
    fitted_resource_ref = and_(is_object,compare("eq",keys(value),const(["nativeFitResource"])))
    owner_ref = and_(is_object, compare("eq", keys(value), const(["nativeOwner"])), compare("eq", get(value, "/nativeOwner"), const(True)))
    # A selected original design is executable construction evidence. Install
    # its actual native fragments in the K01 objects/programs, not an image
    # reconstruction or a metadata reference to a foreign Methodology.
    retained_original = and_(is_object, compare("eq", keys(value), const(["retainedOriginal"])))
    originals = {"op":"filter","value":get(invocation_inputs,"/evidence"),"itemName":"source",
        "body":compare("eq",get(var("source"),"/epistemic",None),const("retained-original-native-construction"))}
    original_pointer=var("pointer")
    def below(prefix):
        return and_(compare("ge",length(original_pointer),const(len(prefix))),
            compare("eq",{"op":"text.slice","value":original_pointer,"start":const(0),"end":const(len(prefix))},const(prefix)))
    functions["closure.original-source"]=function([],require(and_(const(derivative=="K01"),
        compare("eq",length(originals),const(1))),at(originals,const(0)),"one-authenticated-original-Character-source"))
    functions["closure.original-fragment"]=function(["pointer"],require(and_(kind_is(original_pointer,"string"),
        or_(compare("eq",original_pointer,const("/candidate/native")),below("/candidate/native/"),
            below("/realization/result/objects/"))),
        get(get(call("closure.original-source"),"/native"),original_pointer),"actual-native-original-fragment-scope"))
    # Explicit, bijective local identity relocation is applied to keys and
    # values; no other strings, geometry coordinates or material values change.
    original_value=var("fragment")
    relocations=var("relocations")
    def relocated(term):
        return branch(and_(kind_is(term,"string"),compare("in",term,keys(relocations))),at(relocations,term),term)
    original_entries={"op":"entries","value":original_value}
    functions["closure.original-relocate"]=function(["fragment","relocations"],
        branch(kind_is(original_value,"array"),map_(original_value,"child",call("closure.original-relocate",var("child"),relocations)),
        branch(kind_is(original_value,"object"),object_(original_entries,"pair",relocated(at(var("pair"),const(0))),
            call("closure.original-relocate",at(var("pair"),const(1)),relocations)),relocated(original_value))))
    marker=var("marker")
    local_map=get(marker,"/identities",{})
    functions["closure.original-bind"]=function(["marker","ids"],bind([
        ("relocations",object_({"op":"entries","value":local_map},"pair",at(var("pair"),const(0)),
            at(var("ids"),at(var("pair"),const(1)))))],
        require(compare("eq",length({"op":"unique","value":map_(keys(relocations),"key",at(relocations,var("key")))}),length(keys(relocations))),
            call("closure.original-relocate",call("closure.original-fragment",get(marker,"/pointer")),relocations),
            "bijective-local-original-identity-relocation")))
    bound_value = branch(retained_original,
        call("closure.original-bind",get(value,"/retainedOriginal"),var("ids")),
        branch(native_ref, at(var("ids"), get(value, "/nativeRef")),
        branch(asset_ref, get(at(call("closure.catalog"), get(value, "/ownedAsset")), "/descriptor"),
        branch(resource_ref, get(at(call("closure.media-catalog"), get(value, "/nativeResource")), "/descriptor"),
        branch(fitted_ref, get(at(call("closure.fit-catalog"), get(value, "/nativeFit")), "/value"),
        branch(fitted_resource_ref,bind([("resource",at(call("closure.fit-resources"),get(value,"/nativeFitResource")))],
            call("closure.fit-resource-id",get(var("resource"),"/name"),const("asset"))),
        branch(owner_ref, {"op":"text.slice", "value":at(var("ids"), const("$profile")), "start":const(0), "end":const(36)},
        branch(is_array, map_(value, "child", call("closure.bind-value", var("child"), var("ids"))),
        branch(is_object, object_({"op": "entries", "value": value}, "pair", at(var("pair"), const(0)), call("closure.bind-value", at(var("pair"), const(1)), var("ids"))), value)))))))))
    if derivative=="K02":
        # The marker is a request to read one byte-exact selected document, not
        # authority to supply Markdown or paraphrase as allegedly original bytes.
        written_ref = and_(is_object, compare("eq", keys(value), const(["authoredMethodSource"])),
            compare("eq", get(value, "/authoredMethodSource", None), const(True)))
        documents = {"op":"filter","value":get(invocation_inputs,"/evidence"),"itemName":"source",
            "body":and_(compare("eq",get(source,"/native/authoredWriting/schema",None),const("asterion.authored-methodology-source/1")),
                compare("eq",get(source,"/native/epistemic",None),const("inferred-from-observed-source")),
                compare("eq",get(source,"/native/perception/modality",None),const("text")),
                compare("eq",get(source,"/native/authoredWriting/sha256"),get(source,"/root")))}
        actual_document = require(and_(const(derivative=="K02"),compare("eq",length(var("writtenDocuments")),const(1))),
            at(var("writtenDocuments"),const(0)), "one-exact-authorized-K02-writing")
        functions["closure.authored-method-document"] = function([],bind([
            ("writtenDocuments",documents)],actual_document))
        functions["closure.authored-method-source"] = function([],bind([
            ("writtenDocument",call("closure.authored-method-document"))],
            get(at(get(var("writtenDocument"),"/native/observations"),
                get(var("writtenDocument"),"/native/authoredWriting/observation")),"/selection/text")))
        # Proposals need not regenerate cryptographic identifiers from the
        # context. Resolve the exact same authenticated source for evidence
        # and provenance references. Explicit authored values remain intact.
        written_digest_ref=and_(is_object,compare("eq",keys(value),const(["authoredMethodSourceSha256"])),
            compare("eq",get(value,"/authoredMethodSourceSha256",None),const(True)))
        bound_value=branch(written_ref,call("closure.authored-method-source"),
            branch(written_digest_ref,get(call("closure.authored-method-document"),"/root"),bound_value))
    functions["closure.bind-marker"] = function(["value", "ids"], bound_value)
    marker_rules={key:None for key in ("nativeRef","ownedAsset","nativeResource","nativeFit","nativeFitResource","retainedOriginal")}
    marker_rules["nativeOwner"]=True
    if derivative=="K02":
        marker_rules["authoredMethodSource"]=True
        marker_rules["authoredMethodSourceSha256"]=True
    functions["closure.bind-value"] = function(["value","ids"], {
        "op":"value.map-markers","value":var("value"),"markers":const(marker_rules),
        "itemName":"marker","body":call("closure.bind-marker",var("marker"),var("ids"))})
    functions["closure.fits"] = function(["value"], branch(fitted_ref, array(get(value,"/nativeFit")),
        branch(is_array, flat(map_(value,"child",call("closure.fits",var("child")))),
        branch(is_object,flat(map_({"op":"entries","value":value},"pair",call("closure.fits",at(var("pair"),const(1))))),const([])))))
    # Only references in the actual native program body or reachable called
    # functions discharge operational use. An unused function, profile data,
    # acquisition label or mechanism metadata cannot satisfy this obligation.
    expressions=get(var("program"),"/functions",{})
    function_name=get(value,"/name",False)
    called=and_(is_object,compare("eq",get(value,"/op",False),const("call")),
        compare("in",function_name,keys(expressions)),{"op":"not","value":compare("in",function_name,var("seen"))})
    direct=branch(fitted_ref,array(get(value,"/nativeFit")),branch(is_array,flat(map_(value,"child",call("closure.reachable-fits",var("program"),var("child"),var("seen")))),
        branch(is_object,flat(map_({"op":"entries","value":value},"pair",call("closure.reachable-fits",var("program"),at(var("pair"),const(1)),var("seen")))),const([]))))
    functions["closure.reachable-fits"]=function(["program","value","seen"],concat(direct,branch(called,
        call("closure.reachable-fits",var("program"),get(at(expressions,function_name),"/body"),concat(var("seen"),array(function_name))),const([]))))
    functions["closure.resource-fits"]=function(["value"],branch(fitted_resource_ref,array(get(value,"/nativeFitResource")),
        branch(is_array,flat(map_(value,"child",call("closure.resource-fits",var("child")))),
        branch(is_object,flat(map_({"op":"entries","value":value},"pair",call("closure.resource-fits",at(var("pair"),const(1))))),const([])))))
    # These records construct an executable AST, not a textual fallback claim.
    # The attempted new fit is pure and catches only native predicate failures.
    # A resource, cancellation, authority or runtime error never selects the
    # old law. It remains callable with the exact original native performance.
    fallback_ast = record(op=const("get"),path=const("/result"),value=record(op=const("native.invoke"),request=record(
        op=const("record"),fields=record(operation=record(op=const("const"),value=get(var("retained"),"/publicOperation")),
            revision=const(const("self")),inputs=const(record(performance={"op":"input","path":"/performance"}))))))
    retained_body=record(op=const("let"),bindings=array(record(name=const("retainedVoiceAttempt"),
        value=record(op=const("attempt"),value=get(var("fit"),"/program/body")))),body=record(op=const("if"),
            condition=const(get(var("retainedVoiceAttempt"),"/accepted")),then=const(get(var("retainedVoiceAttempt"),"/value")),
            **{"else":fallback_ast}))
    # An induced-program request selects a mechanism observation identity only.
    # The native kernel reconstructs the executable law from the granted signed
    # records, not from any generated expression, tolerance or claimed score.
    functions["closure.induce-program"] = function(["row"],require(and_(
        compare("eq",get(var("row"),"/kernel"),const("native.program")),
        compare("eq",get(var("row"),"/contract/effects"),const([]))),bind([
            ("mechanism",get(var("row"),"/program/nativeInduction")),
            ("checkpoints",get(invocation_inputs,"/inductionCheckpoints",{})),
            ("declarations",{"op":"filter","value":observed_sources,"itemName":"source",
                "body":compare("eq",get(observed,"/mechanism"),var("mechanism"))}),
            ("measurementRoots",concat(map_(var("declarations"),"source",get(source,"/root")),
                flat(map_(var("declarations"),"source",branch(
                    compare("eq",get(observed,"/schema"),const("asterion.mechanism-measurement-plan/1")),
                    get(observed,"/sourceRoots"),const([])))))),
            ("measurements",{"op":"filter","value":get(invocation_inputs,"/evidence"),"itemName":"source",
                "body":or_(compare("in",get(source,"/root"),var("measurementRoots")),
                    and_(compare("eq",get(source,"/epistemic",None),const("retained-signed-native-source")),
                        compare("eq",get(source,"/native/payload/schema",None),const("asterion.program/1")),
                        compare("eq",get(source,"/native/payload/induction/schema",None),const("asterion.induced-mechanism/1"))))}),
        ],{"op":"mechanism.induce","evidence":var("measurements"),
            "mechanism":var("mechanism"),"derivative":const(derivative),
            "contract":get(var("row"),"/contract"),
            "search":branch(compare("in",var("mechanism"),keys(var("checkpoints"))),
                record(operation=const("finalize"),checkpoint=at(var("checkpoints"),var("mechanism"))),const(None))}),
        "pure-owned-observed-mechanism-induction"))
    functions["closure.fit-program"] = function(["row"],bind([("program",get(var("row"),"/program"))],
        branch(compare("eq",keys(var("program")),const(["nativeFitProgram"])),bind([
            ("fit",at(call("closure.fit-catalog"),get(var("program"),"/nativeFitProgram"))),
            ("retained",call("closure.retained-voice")),
            ("contract",require(and_(compare("eq",get(var("row"),"/kernel"),const("native.program")),
                compare("eq",get(var("row"),"/contract"),get(var("fit"),"/contract"))),const(True),"exact-owned-fitted-program-contract")),
        ],branch(and_(compare("eq",get(var("program"),"/nativeFitProgram"),const("character.vocalIdentity")),
            compare("ne",get(var("retained"),"/publicOperation",None),const(None))),
            require(compare("eq",get(var("fit"),"/contract"),get(var("retained"),"/publicContract")),
                merge(get(var("fit"),"/program"),record(body=retained_body,retainedVocalBinding=get(var("retained"),"/bindingDigest"))),
                "same-native-performance-meaning-for-retained-vocal-continuation"),get(var("fit"),"/program"))),
        branch(compare("eq",keys(var("program")),const(["nativeInduction"])),
            call("closure.induce-program",var("row")),var("program")))))
    functions["closure.fit-resource"] = function(["name"],
        call("closure.actual-local-media",var("name"),get(at(call("closure.fit-resources"),var("name")),"/resource")))
    functions["closure.actual-local-media"] = function(["name","sample"],bind([
        ("bytes",get(var("sample"),"/bytes")),
        ("size",{"op":"bytes.length","bytes":var("bytes")}),("sha",{"op":"bytes.sha256","bytes":var("bytes")}),
        ("valid",require(and_(compare("gt",var("size"),const(0)),compare("eq",var("sha"),get(var("sample"),"/sha256"))),const(True),"actual-fitted-native-media-bytes")),
        ("digest",{"op":"chunk.digest","kind":const(6),"bytes":var("bytes")}),
        ("resource",call("closure.fit-resource-id",var("name"),const("resource"))),("asset",call("closure.fit-resource-id",var("name"),const("asset"))),
    ],record(records=array(record(id=var("resource"),kind=const("Object"),type=const("native:resource"),payload=record(
            mime=get(var("sample"),"/mime"),size=var("size"),sha256=var("sha"),chunks=array(_projected_record(chunk=var("digest"),kind=const(6),bytes=var("size"))))),
        record(id=var("asset"),kind=const("Object"),type=const("knowledge:representation"),payload=record(
            resource=var("resource"),mime=get(var("sample"),"/mime"),bytes=var("size"),sha256=var("sha"),title=get(var("sample"),"/name"),
            attribution=get(var("sample"),"/attribution"),source=get(var("sample"),"/source"),evidence=get(var("sample"),"/evidence"),
            provenance=get(var("sample"),"/derivation"),claimsCanonicalTruth=const(False)))),
        chunk=record(kind=const(6),bytes=var("bytes"),expectedSha256=var("sha")),ownedRoot=var("digest"))))
    functions["closure.assets"] = function(["value"], branch(asset_ref, array(get(value, "/ownedAsset")),
        branch(is_array, flat(map_(value, "child", call("closure.assets", var("child")))),
        branch(is_object, flat(map_({"op": "entries", "value": value}, "pair", call("closure.assets", at(var("pair"), const(1))))), const([])))))
    functions["closure.native-resources"] = function(["value"], branch(resource_ref, array(get(value, "/nativeResource")),
        branch(is_array, flat(map_(value, "child", call("closure.native-resources", var("child")))),
        branch(is_object, flat(map_({"op":"entries", "value":value}, "pair", call("closure.native-resources", at(var("pair"), const(1))))), const([])))))
    functions["closure.native-resource"] = function(["name"], bind([
        ("asset", at(call("closure.media-catalog"), var("name"))), ("handle", get(var("asset"), "/resource")),
        ("scope", require(and_(compare("eq", get(var("asset"), "/origin"), const("observed-input")),
            compare("eq", get(var("asset"), "/state"), const("materialized-evidence")), compare("eq", get(var("asset"), "/claimsCanonicalTruth"), const(False)),
            compare("gt", length(get(var("asset"), "/evidence")), const(0))), const(True), "actual-authorized-native-media-input")),
        ("info", get({"op":"native.query", "request":scoped_request(var("handle"),
            id=get(var("handle"), "/object"), operation=const("resourceInfo"))}, "/info")),
        ("actual", require(and_(compare("eq", get(var("info"), "/size"), get(var("asset"), "/descriptor/size")),
            compare("eq", get(var("info"), "/size"), get(var("asset"), "/descriptor/bytes")),
            compare("eq", get(var("info"), "/sha256"), get(var("asset"), "/descriptor/sha256")),
            compare("eq", get(var("info"), "/chunks"), get(var("asset"), "/descriptor/chunks"))), const(True), "actual-complete-native-media-chunks")),
    ], merge(var("asset"), record(name=var("name")))))
    functions["closure.asset"] = function(["name", "source_revision"], bind([
        ("asset", at(call("closure.catalog"), var("name"))),
        ("acquisition", get(var("asset"), "/acquisition")),
        ("owned", require(and_(compare("eq", get(var("asset"), "/origin"), const("asterion-developed")),
            compare("in", get(var("asset"), "/state"), const(["trained_candidate", "accepted"])),
            compare("gt", get(var("acquisition"), "/updates"), const(0)), compare("gt", length(get(var("acquisition"), "/evidence")), const(0)),
            compare("gt", length(get(var("acquisition"), "/objectives")), const(0))), const(True), "actual-acquired-owned-parameter")),
        ("handle", branch(kind_is(get(var("asset"), "/resource"), "string"),
            record(namespace=const(namespace), revision=var("source_revision"), object=get(var("asset"), "/resource")), get(var("asset"), "/resource"))),
        ("info", get({"op":"native.query", "request":scoped_request(var("handle"),
            id=get(var("handle"), "/object"), operation=const("resourceInfo"))}, "/info")),
        ("actual", require(and_(compare("eq", get(var("info"), "/size"), get(var("asset"), "/descriptor/bytes")),
            compare("eq", get(var("info"), "/sha256"), get(var("asset"), "/descriptor/sha256")),
            compare("eq", get(var("info"), "/chunks"), get(var("asset"), "/descriptor/chunks"))), const(True), "actual-immutable-acquired-resource-bytes")),
    ], merge(var("asset"), record(name=var("name"), resource=var("handle")))))
    functions["closure.record"] = function(["row", "kind", "ids"], record(id=at(var("ids"), get(var("row"), "/key")), kind=var("kind"),
        type=get(var("row"), "/type"), payload=call("closure.bind-value", get(var("row"), "/payload"), var("ids"))))
    functions["closure.mechanism"] = function(["row", "ids", "target_namespace", "seed", "source_revision", "automatic"], bind([
        ("id", at(var("ids"), get(var("row"), "/key"))),
        ("program_id", {"op": "identity", "namespace": var("target_namespace"), "seed": branch(and_(
            compare("eq",get(var("row"),"/program",{}),const({"nativeFitProgram":"character.vocalIdentity"})),
            compare("gt",length(call("closure.retained-voice")),const(0))),record(seed=var("seed"),key=get(var("row"),"/key"),mechanism=var("id")),
            record(seed=var("seed"), key=get(var("row"), "/key"))), "stream": "E09-owned-program"}),
        ("source_program",call("closure.fit-program",var("row"))),
        ("assets", branch(or_(var("automatic"),compare("eq",keys(get(var("row"),"/program")),const(["nativeInduction"]))),const([]),
            {"op": "unique", "value": call("closure.assets", var("source_program"))})),
        ("acquired", map_(var("assets"), "asset", call("closure.asset", var("asset"), var("source_revision")))),
        ("learned", compare("in", get(var("row"), "/kernel"), const(list(LEARNED)))),
        ("weights", require(branch(var("learned"), compare("gt", length(var("assets")), const(0)), const(True)), const(True), "actual-owned-learned-closure-parameters")),
        # Do not reinterpret measured literal values or alter an evidence-bound
        # induced program via proposal relocation markers.
        ("program", branch(or_(var("automatic"),compare("eq",keys(get(var("row"),"/program")),const(["nativeInduction"]))),
            var("source_program"),call("closure.bind-value", var("source_program"), var("ids")))),
        ("contract", call("closure.bind-value", get(var("row"), "/contract"), var("ids"))),
        ("contract_valid", require(and_(compare("eq", get(var("contract"), "/owner_revision"), const("self")),
            compare("eq", get(var("contract"), "/numeric_policy"), const("strict-reference-v1"))), const(True), "actual-self-bound-operation-contract")),
        ("acquisition_valid", require(branch(compare("eq", get(var("row"), "/kernel"), const("tensor.acquire")),
            and_(compare("eq", get(var("contract"), "/effects"), const(["candidate:parameters"])),
                compare("eq", get(var("program"), "/schema"), const("asterion.native-acquisition/1"))), const(True)), const(True), "separately-authorized-native-acquisition-effect")),
        ("body", call("closure.core-body", get(var("row"), "/kernel"), var("program_id"))),
        ("digest", {"op": "chunk.digest", "kind": const(6), "bytes": var("body")}),
        ("sha256", {"op": "bytes.sha256", "bytes": var("body")}),
        ("size", {"op": "bytes.length", "bytes": var("body")}),
    ], record(trainingGraphs=branch(var("learned"),call("fit.slots",var("program_id"),get(var("row"),"/kernel"),
                var("source_program")),const([])),
        program=record(id=var("program_id"), kind=const("Object"), type=const("owned:constructed-program"), payload=var("program")),
        mechanism=record(id=var("id"), kind=const("Mechanism"), type=branch(var("learned"), const("owned:learned-closure"), const("owned:program-closure")),
            payload=record(contract=var("contract"), program=var("program_id"), body=_projected_record(chunk=var("digest"), kind=const(6), bytes=var("size")),
                bodySha256=var("sha256"), entry=const("run"), abi=const("asterion.native/1"), imports=const(["length", "read", "allocate", "write", "request"]),
                numericalPolicy=const("strict-reference-v1"), mode=get(var("row"), "/mode"), effects=get(var("contract"), "/effects"),
                nativeKernel=get(var("row"), "/kernel"),
                origin=const("asterion-developed"), acquisitionState=branch(var("learned"), const("trained_candidate"), const("source-constructed")),
                acquisitionGrantRequired=compare("eq", get(var("row"), "/kernel"), const("tensor.acquire")),
                acquiredAssets=var("acquired"))),
        chunk=record(kind=const(6), bytes=var("body"), expectedSha256=var("sha256")), ownedRoot=var("digest"), assets=var("assets"))))
    return functions


def _measured_element_export(inputs,contract):
    element_mechanism=at(var("ids"),var("metric_element_role"))
    roots=concat(
        array(record(table=const("mechanisms"),id=element_mechanism),record(table=const("objects"),id=var("profile_id"))),
        map_(var("metric_element_keys"),"item",record(table=const("objects"),id=at(var("ids"),get(var("item"),"/key")))),
        map_(var("metric_element_unrigged_rest"),"item",record(table=const("objects"),
            id=at(var("ids"),concat(get(var("item"),"/key"),const(":original-unrigged-rest"))))),
        map_(var("metric_element_observed_articulation"),"item",record(table=const("objects"),
            id=at(var("ids"),concat(get(var("item"),"/key"),const(":observed-articulation"))))),
    )
    return record(object=element_mechanism,contract=const(contract),policy=get(inputs,"/objective/export_policy"),closureRoots=roots)


def direct_constructor_context(derivative=None):
    """Present construction evidence once. Native custody/authority still
    consumes the complete original input, not a shortened source. The
    learned context does not need duplicate host receipts, chunk-page
    manifests, random seed or repeated numerical model catalogs.
    """
    inputs={"op":"input","path":""}
    source=var("source")
    observations=get(source,"/native",{})
    semantic=object_(filter_({"op":"entries","value":observations},"entry",
        compare("ne",at(var("entry"),const(0)),const("referenceCustody"))),
        "entry",at(var("entry"),const(0)),at(var("entry"),const(1)))
    objective=get(inputs,"/objective")
    extra={}
    if derivative=="K05":
        # Ordinary measured Artist source analysis needs the exact
        # whole-recording binding and disjoint recording groups, not the
        # binary-page manifest. The compact projection used to remove
        # both, making the real native fit inaccessible in ordinary use.
        custody=get(observations,"/referenceCustody",None)
        semantic=branch(kind_is(custody,"object"),merge(semantic,record(referenceCustody=record(
            schema=get(custody,"/schema"),sha256=get(custody,"/sha256"),mime=get(custody,"/mime"),size=get(custody,"/size")))),semantic)
        extra={"groups":get(source,"/groups",[]),"provenance":record(
            attributedRecordingProof=get(source,"/provenance/attributedRecordingProof",None))}
    return function([],record(
        objective=record(identity=get(objective,"/identity"),goals=get(objective,"/goals",{}),
            constraints=get(objective,"/constraints",{})),
        evidence=map_(get(inputs,"/evidence"),"source",record(root=get(source,"/root"),
            sha256=get(source,"/sha256"),mime=get(source,"/mime"),bytes=get(source,"/bytes"),
            sourceKind=get(source,"/provenance/kind",None),native=semantic,**extra))))


def direct_reference_custody_functions():
    """Lower host-verified original chunks as native readable evidence.

    The writer still must rehash and materialize the complete bytes. These
    records install reference custody only, not a canonical Character
    representation, an inferred Artist identity, or a learned style law.
    """
    inputs={"op":"input","path":""}
    source=var("source")
    descriptor=get(source,"/native/referenceCustody")
    pages=get(descriptor,"/chunks")
    digest=get(source,"/sha256")
    resource={"op":"identity","namespace":get(inputs,"/objective/namespace"),
        "seed":record(source=digest),"stream":"E09-direct-reference-resource"}
    reference={"op":"identity","namespace":get(inputs,"/objective/namespace"),
        "seed":record(source=digest),"stream":"E09-direct-reference-original"}
    valid=and_(compare("eq",get(descriptor,"/schema"),const("asterion.creator-reference-custody/1")),
        compare("eq",get(source,"/root"),digest),compare("eq",get(descriptor,"/sha256"),digest),
        compare("eq",get(descriptor,"/mime"),get(source,"/mime")),
        compare("eq",get(descriptor,"/size"),get(source,"/bytes")),compare("gt",get(descriptor,"/size"),const(0)),
        compare("gt",length(pages),const(0)),
        all_(pages,"page",and_(compare("eq",get(var("page"),"/kind"),const(6)),
            compare("gt",get(var("page"),"/bytes"),const(0)),compare("eq",length(get(var("page"),"/chunk")),const(64)))),
        compare("eq",fold(pages,"page",const(0),integer("add",var("acc"),get(var("page"),"/bytes"))),get(descriptor,"/size")))
    item=bind([("valid",require(valid,const(True),"actual-complete-direct-reference-descriptor")),
        ("resource",resource),("reference",reference)],record(
        source=digest,resource=var("resource"),reference=var("reference"),
        roots=map_(pages,"page",get(var("page"),"/chunk")),
        records=array(record(id=var("resource"),kind=const("Object"),type=const("native:resource"),
            payload=record(chunks=pages,size=get(descriptor,"/size"),mime=get(descriptor,"/mime"),sha256=digest)),
            record(id=var("reference"),kind=const("Object"),type=const("knowledge:representation"),
                payload=record(resource=var("resource"),mime=get(descriptor,"/mime"),bytes=get(descriptor,"/size"),
                    sha256=digest,title=get(descriptor,"/title"),evidence=array(digest),
                    provenance=get(source,"/provenance"),referenceOnly=const(True),claimsCanonicalTruth=const(False))))))
    rows=filter_(get(inputs,"/evidence"),"source",compare("ne",get(source,"/native/referenceCustody",None),const(None)))
    return {"closure.direct-references":function([],bind([("rows",rows)],
        require(compare("eq",length(var("rows")),length({"op":"unique","value":map_(var("rows"),"source",digest)})),
            map_(var("rows"),"source",item),"distinct-direct-reference-originals"))),
        "closure.direct-reference-object":function(["sha","role"],bind([
            ("matches",filter_(call("closure.direct-references"),"item",compare("eq",get(var("item"),"/source"),var("sha"))))],
            require(and_(compare("eq",length(var("matches")),const(1)),compare("in",var("role"),const(["resource","reference"]))),
                at(at(var("matches"),const(0)),var("role")),"exact-selected-original-reference")))}


def written_methodology_lowering():
    """Lower the real semantic policy once, not thousands of learned AST bytes.

    The learned proposal owns its actual rules, evidence spans, and other
    Methodology knowledge. The compiler owns the general written-rule
    evaluator, which uses the very same native implementation as Rewrite.
    Existing authored operations and explicit source bindings are preserved.
    """
    from ..knowledge_providers import ordinary_contract
    inputs={"op":"input","path":""}
    proposal=var("proposal")
    method=get(proposal,"/data/methodology",{})
    policy=get(method,"/writtenPolicy",None)
    operation="methodology.evaluate-written"
    role="creator-native-written-evaluator"
    reference=record(nativeRef=const(role))
    contract=const(ordinary_contract("methodology","evaluate-written",["native","context"],
        ["schema","constraintsSatisfied","trace"]))
    # The existing closure.bind-value resolves this marker against the
    # exact retained source observation; no model-provided document copy
    # is needed. A conflicting explicit source is NOT silently rewritten.
    source_needed=and_(kind_is(policy,"object"),
        compare("eq",get(inputs,"/objective/goals/writtenMethodology",False),const(True)),
        compare("eq",get(policy,"/source",None),const(None)))
    source_update=merge(proposal,record(data=merge(get(proposal,"/data"),record(methodology=merge(method,
        record(writtenPolicy=merge(policy,record(source=record(authoredMethodSource=const(True))))))))))
    executable=record(schema=const("asterion.program/1"),numericPolicy=const("strict-reference-v1"),functions=const({}),
        body=record(op=const("knowledge.evaluate-written"),policy=record(op=const("const"),value=policy),
            native=const({"op":"input","path":"/native"}),case=const({"op":"input","path":"/context"})))
    mechanism=record(key=const(role),kernel=const("native.program"),mode=const("deterministic"),program=executable,contract=contract)
    update=merge(proposal,record(mechanisms=concat(get(proposal,"/mechanisms"),array(mechanism)),
        operations=merge(get(proposal,"/operations"),record(**{operation:reference})),
        exports=merge(get(proposal,"/exports"),record(**{operation:record(object=reference,contract=contract,
            policy=get(inputs,"/objective/export_policy"),closureRoots=array(
                record(table=const("mechanisms"),id=reference),record(table=const("objects"),id=record(nativeRef=const("$profile")))))}))))
    absent=and_(kind_is(policy,"object"),compare("gt",length(get(policy,"/rules",[])),const(0)),
        {"op":"not","value":compare("in",const(operation),keys(get(proposal,"/operations",{})))},
        {"op":"not","value":compare("in",const(operation),keys(get(proposal,"/exports",{})))})
    evaluator_unique=compare("eq",length(filter_(get(proposal,"/mechanisms"),"row",compare("eq",get(var("row"),"/key"),const(role)))),const(0))
    # Standard invariant validation is also code lowering. The actual
    # invariant AST, scope, authority and optional predicate functions are
    # still authored/learned domain knowledge. They become static native
    # program expressions once, rather than a dynamic eval or synthesized
    # boolean flag. Match compile_methodology_validation's existing ABI.
    invariant_source=get(method,"/invariants",{})
    entries=branch(kind_is(invariant_source,"object"),
        map_(keys(invariant_source),"identity",record(id=var("identity"),value=at(invariant_source,var("identity")))),
        map_(invariant_source,"entry",record(id=get(var("entry"),"/id"),value=var("entry"))))
    entries={"op":"sort","value":entries,"key":get(var("item"),"/id")}
    inv=var("invariant")
    inv_value=get(inv,"/value")
    ast_const=lambda value:record(op=const("const"),value=value)
    ast_record=lambda **fields:record(op=const("record"),fields=record(**fields))
    rows=map_(entries,"invariant",ast_record(id=ast_const(get(inv,"/id")),valid=get(inv_value,"/predicate"),
        scope=ast_const(get(inv_value,"/scope")),authority=ast_const(get(inv_value,"/authority")),
        evidence=ast_const(get(inv_value,"/evidence",[]))))
    checked=and_(compare("gt",length(entries),const(0)),
        compare("eq",length(entries),length({"op":"unique","value":map_(entries,"invariant",get(inv,"/id"))})),
        all_(entries,"invariant",and_(kind_is(get(inv,"/id"),"string"),
            kind_is(get(inv_value,"/predicate",None),"object"),
            kind_is(get(inv_value,"/predicate/op",None),"string"))))
    predicate_value=record(op=const("array"),items=rows)
    written_present=kind_is(policy,"object")
    written_value=get(executable,"/body")
    validators=concat(array(record(name=const("predicates"),value=predicate_value)),
        branch(written_present,array(record(name=const("writtenEvaluation"),value=written_value)),const([])))
    # These are program AST literals; comparison is evaluated by the new
    # signed Methodology at invocation, never during the compiler's bind.
    all_valid={"op":"compare","operator":"eq","args":[{"op":"length","value":{"op":"filter",
        "value":{"op":"var","name":"predicates"},"itemName":"item","body":{"op":"compare","operator":"eq",
            "args":[{"op":"get","value":{"op":"var","name":"item"},"path":"/valid"},{"op":"const","value":True}]}}},
        {"op":"length","value":{"op":"var","name":"predicates"}}]}
    output_fields=record(valid=branch(written_present,const({"op":"and","items":[all_valid,
        {"op":"get","value":{"op":"var","name":"writtenEvaluation"},"path":"/constraintsSatisfied"}]}),const(all_valid)),
        predicates=const({"op":"var","name":"predicates"}),authority=ast_const(get(method,"/authority")),
        independentArtisticEvaluation=ast_const(const("required")))
    output_fields=merge(output_fields,branch(written_present,
        const({"writtenEvaluation":{"op":"var","name":"writtenEvaluation"}}),const({})))
    validation_program=record(schema=const("asterion.program/1"),numericPolicy=const("strict-reference-v1"),
        functions=get(method,"/predicateFunctions",{}),body=record(op=const("let"),bindings=validators,
            body=record(op=const("record"),fields=output_fields)))
    validation_role="creator-native-methodology-validator";validation_operation="methodology.validate"
    validation_ref=record(nativeRef=const(validation_role))
    validation_outputs=["valid","predicates","authority","independentArtisticEvaluation"]
    validation_contract=branch(written_present,const(ordinary_contract("methodology","validate",["native","context"],
        validation_outputs+["writtenEvaluation"])),const(ordinary_contract("methodology","validate",["native","context"],validation_outputs)))
    validate_update=merge(proposal,record(mechanisms=concat(get(proposal,"/mechanisms"),array(record(
        key=const(validation_role),kernel=const("native.program"),mode=const("deterministic"),program=validation_program,contract=validation_contract))),
        operations=merge(get(proposal,"/operations"),record(**{validation_operation:validation_ref})),
        exports=merge(get(proposal,"/exports"),record(**{validation_operation:record(object=validation_ref,contract=validation_contract,
            policy=get(inputs,"/objective/export_policy"),closureRoots=array(record(table=const("mechanisms"),id=validation_ref),
                record(table=const("objects"),id=record(nativeRef=const("$profile")))))}))))
    validator_absent=and_(compare("gt",length(invariant_source),const(0)),
        {"op":"not","value":compare("in",const(validation_operation),keys(get(proposal,"/operations",{})))},
        {"op":"not","value":compare("in",const(validation_operation),keys(get(proposal,"/exports",{})))})
    validator_unique=compare("eq",length(filter_(get(proposal,"/mechanisms"),"row",
        compare("eq",get(var("row"),"/key"),const(validation_role)))),const(0))
    controls=get(method,"/controls",{})
    control_names=branch(kind_is(controls,"object"),controls,
        object_(controls,"control",get(var("control"),"/id"),var("control")))
    control_contract=const(ordinary_contract("methodology","controls",["control","score"],
        ["value","input","units","calibrationOrigin","historicalCalibrationRecovered"]))
    control_role="creator-native-methodology-controls";control_operation="methodology.controls"
    control_ref=record(nativeRef=const(control_role))
    control_program=record(schema=const("asterion.program/1"),numericPolicy=const("strict-reference-v1"),functions=const({}),
        body=record(op=const("knowledge.evaluate-control"),control=record(op=const("at"),
            value=ast_const(control_names),key=const({"op":"input","path":"/control"})),score=const({"op":"input","path":"/score"})))
    control_update=merge(proposal,record(mechanisms=concat(get(proposal,"/mechanisms"),array(record(
        key=const(control_role),kernel=const("native.program"),mode=const("deterministic"),program=control_program,contract=control_contract))),
        operations=merge(get(proposal,"/operations"),record(**{control_operation:control_ref})),
        exports=merge(get(proposal,"/exports"),record(**{control_operation:record(object=control_ref,contract=control_contract,
            policy=get(inputs,"/objective/export_policy"),closureRoots=array(record(table=const("mechanisms"),id=control_ref),
                record(table=const("objects"),id=record(nativeRef=const("$profile")))))}))))
    control_absent=and_(compare("gt",length(controls),const(0)),
        {"op":"not","value":compare("in",const(control_operation),keys(get(proposal,"/operations",{})))},
        {"op":"not","value":compare("in",const(control_operation),keys(get(proposal,"/exports",{})))})
    control_unique=and_(compare("eq",length(controls),length(keys(control_names))),
        compare("eq",length(filter_(get(proposal,"/mechanisms"),"row",
        compare("eq",get(var("row"),"/key"),const(control_role)))),const(0)))
    # Standard views are materialized from actual semantic data, so a
    # learner need not duplicate the methodology into presentation records.
    # An authored existing view always wins; no placeholders are generated.
    def view(role,key,kind,payload,available):
        ref=record(nativeRef=const(key))
        actual=record(key=const(key),type=const(kind),payload=payload)
        collision_free=compare("eq",length(filter_(get(proposal,"/objects",[]),"object",
            compare("eq",get(var("object"),"/key"),const(key)))),const(0))
        missing={"op":"not","value":compare("in",const(role),keys(get(proposal,"/content",{})))}
        add=merge(proposal,record(objects=concat(get(proposal,"/objects",[]),array(actual)),
            content=merge(get(proposal,"/content",{}),record(**{role:array(ref)}))))
        return ("proposal",branch(and_(available,missing),require(collision_free,add,"actual-methodology-view-identity"),proposal))
    purpose=get(method,"/purpose",None)
    validator=get(proposal,"/operations/methodology.validate",None)
    written=get(proposal,"/operations/methodology.evaluate-written",None)
    rule_payload=record(title=const("Authored construction and evaluation"),
        writtenPolicy=policy,invariants=get(method,"/invariants",{}),
        mechanism=branch(compare("ne",validator,const(None)),validator,written))
    taxonomy=get(method,"/taxonomy",None)
    control_action=get(proposal,"/operations/methodology.controls",None)
    select_action=get(proposal,"/operations/methodology.select",None)
    views=[
        view("methodology.purpose","creator-native-methodology-purpose","methodology:purpose",purpose,
            and_(kind_is(purpose,"object"),compare("gt",length(purpose),const(0)))),
        view("methodology.rules","creator-native-methodology-rules","methodology:production",rule_payload,
            or_(compare("ne",validator,const(None)),compare("ne",written,const(None)))),
        view("methodology.controls","creator-native-methodology-control-view","methodology:controls",
            record(controls=controls,actions=branch(compare("ne",control_action,const(None)),
                const({"Apply controls":"methodology.controls"}),const({}))),
            or_(kind_is(get(method,"/controls",None),"object"),kind_is(get(method,"/controls",None),"array"))),
        view("methodology.taxonomy","creator-native-methodology-taxonomy","methodology:taxonomy",
            merge(taxonomy,record(actions=merge(branch(compare("ne",select_action,const(None)),
                const({"Resolve selection":"methodology.select"}),const({})),get(taxonomy,"/actions",{})))),
            and_(kind_is(taxonomy,"object"),compare("gt",length(taxonomy),const(0)))),
    ]
    # The direct Creator and host Knowledge writer must both expose the
    # independently retained source fingerprint. The document is already in
    # the signed semantic profile; this small card never duplicates its text.
    document_key="creator-native-methodology-written-source"
    document_ref=record(nativeRef=const(document_key))
    document_objects=get(proposal,"/objects",[])
    source_roster=get(proposal,"/content/methodology.rules",[])
    existing_document=filter_(document_objects,"row",compare("eq",get(var("row"),"/type"),const("methodology:written-source")))
    document_available=and_(compare("eq",get(inputs,"/objective/goals/writtenMethodology",False),const(True)),
        kind_is(policy,"object"),compare("eq",length(existing_document),const(0)))
    document_unique=compare("eq",length(filter_(document_objects,"row",compare("eq",get(var("row"),"/key"),const(document_key)))),const(0))
    document_payload=record(title=const("Authored Methodology"),
        text=const("The original writing is retained in this signed Methodology."),
        sourceSha256=record(authoredMethodSourceSha256=const(True)),ruleCount=length(get(policy,"/rules",[])),
        sourceSections=const([]))
    add_document=merge(proposal,record(objects=concat(document_objects,array(record(
        key=const(document_key),type=const("methodology:written-source"),payload=document_payload))),
        content=merge(get(proposal,"/content",{}),record(**{"methodology.rules":concat(source_roster,array(document_ref))}))))
    return [("proposal",branch(source_needed,source_update,proposal)),
        ("proposal",branch(absent,require(evaluator_unique,update,"exact-native-written-evaluator-role-not-shadowed"),proposal)),
        ("proposal",branch(validator_absent,require(and_(checked,validator_unique),validate_update,
            "actual-native-invariants-and-validator-role"),proposal)),
        ("proposal",branch(control_absent,require(control_unique,control_update,"actual-authored-methodology-control-roster"),proposal)),
        *views,("proposal",branch(document_available,require(document_unique,add_document,"actual-written-methodology-source-card-identity"),proposal))]


def full_file_program(namespace, plan, operations):
    """Return real neutral construction payloads from E09's owned inference."""
    from .closure_acquisition_native import enrollment_terms
    derivative = plan["derivative"]
    if derivative not in DERIVATIVES:
        raise OwnedFault("invalid_derivative", "Full native file construction derivative")
    standalone_geometry=plan.get("standalone_geometry_training") is True
    standalone_animation=plan.get("standalone_animation_training") is True
    standalone_sound=plan.get("standalone_sound_training") is True
    standalone=plan.get("standalone_image_training") is True or standalone_geometry or standalone_animation or standalone_sound
    if standalone and derivative not in (("E05",) if standalone_sound else ("E04",) if standalone_animation else ("E03",) if standalone_geometry else ("E01","E02")):
        raise OwnedFault("invalid_derivative","Standalone owned training closure")
    geometry_card=plan.get("sound_production_card") if standalone_sound else plan.get("animation_production_card") if standalone_animation else plan.get("geometry_production_card") if standalone_geometry else None
    ordinary_operations=[geometry_card["actions"]["produce"]["operation"]] if standalone_geometry or standalone_animation or standalone_sound else ["produce/image","produce/image-edit"]
    head_prefix="sound-acquired:" if standalone_sound else "animation-acquired:" if standalone_animation else "geometry-acquired:" if standalone_geometry else "artwork-acquired:"
    study_prefix="sound-study:" if standalone_sound else "animation-study:" if standalone_animation else "geometry-study:" if standalone_geometry else "artwork-study:"
    interface_key="sound-corpus-ordinary-interface" if standalone_sound else "animation-corpus-ordinary-interface" if standalone_animation else "geometry-corpus-ordinary-interface" if standalone_geometry else "artwork-corpus-ordinary-interface"
    pub_head="asterion.acquired-sound-production-head/1" if standalone_sound else "asterion.acquired-animation-production-head/1" if standalone_animation else "asterion.acquired-geometry-production-head/1" if standalone_geometry else "asterion.acquired-artwork-production-head/1"
    pub_operation="asterion.acquired-sound-production-operation/1" if standalone_sound else "asterion.acquired-animation-production-operation/1" if standalone_animation else "asterion.acquired-geometry-production-operation/1" if standalone_geometry else "asterion.acquired-artwork-production-operation/1"
    decoder = None if standalone else operations[plan["entries"]["construction"]]
    catalog = plan["construction_asset_catalog"]
    functions = {**value_functions(), **tree_functions(), **closure_functions(namespace,
        asset_catalog=catalog, maximum_input_bytes=plan["mechanism_max_input_bytes"], derivative=derivative)}
    direct_references=plan.get("direct_reference_custody") is True
    if direct_references:
        if derivative not in ("K01","K03","K04","K05"):
            raise OwnedFault("invalid_derivative","Direct media reference custody is only enrolled for the actual reference profiles")
        functions.update(direct_reference_custody_functions())
        binder=functions["closure.bind-marker"]
        marker_rules=functions["closure.bind-value"]["body"]["markers"]["value"]
        marker_rules.update({"retainedEvidenceResource":None,"retainedEvidenceReference":None})
        original_binder=binder["body"]
        value=var("value")
        for marker,role in (("retainedEvidenceResource","resource"),("retainedEvidenceReference","reference")):
            original_binder=branch(and_(kind_is(value,"object"),compare("eq",keys(value),const([marker]))),
                call("closure.direct-reference-object",get(value,"/"+marker),const(role)),original_binder)
        binder["body"]=original_binder
    if derivative == "K01":
        from ..knowledge_character_metric_surface import METRIC_OBSERVED_PATCH
        from .character_reconstruction_native import (METRIC_FIT, METRIC_OPERATION, STANDALONE_CLOTHING_FIT, metric_reconstruction_contract,
            METRIC_SCENE_OPERATION, METRIC_SCENE_SCHEMA, METRIC_SCENE_RECORD_SCHEMA, METRIC_SCENE_STATE, METRIC_SCENE_OBSERVED_RIG_STATE, METRIC_SCENE_DOMAIN,
            metric_scene_contract, portable_metric_scene_program, METRIC_FROZEN_OPERATION, METRIC_FROZEN_SCHEMA,
            metric_frozen_contract, portable_metric_frozen_program, METRIC_FROZEN_DIFFUSE_SCHEMA,
            METRIC_FROZEN_DIFFUSE_RECORD, METRIC_FROZEN_DIFFUSE_STATE, METRIC_FROZEN_DIFFUSE_DOMAIN,
            METRIC_FROZEN_DIFFUSE_EXPORT, portable_metric_diffuse_export_program)
        from .character_scene_cooperation import character_diffuse_view_contract
        from .creator_character_elements import (OPERATION as MEASURED_ELEMENT_OPERATION, ROLES as ELEMENT_ROLES,
            element_contract, portable_element_program, STANDALONE_OPERATION,standalone_element_contract)
        from .character_reconstruction_profile import character_profile_functions
        functions.update(character_profile_functions())
        from ..knowledge_character_plate_fit import plate_assembly_functions
        functions.update(plate_assembly_functions())
        from ..knowledge_character_semantic_publication import (GENESIS_CLINICAL_READ,GENESIS_CLINICAL_SCHEMA,
            GENESIS_CLINICAL_HASH,GENESIS_CLINICAL_STATE,creator_clinical_contract,creator_clinical_port_program,
            GENESIS_CLINICAL_OBSERVE,creator_clinical_registration_contract,creator_clinical_registration_program)
    inputs = {"op": "input", "path": ""}
    # The durable host continuation is not a new decoder feature or a
    # candidate-provided law. Only the exact native finalizer consumes it.
    decoder_task = object_({"op":"filter","value":{"op":"entries","value":inputs},"itemName":"entry",
        "body":compare("ne",at(var("entry"),const(0)),const("inductionCheckpoints"))},
        "entry",at(var("entry"),const(0)),at(var("entry"),const(1)))
    if plan.get("direct_context_projection") is True:
        functions["closure.direct-context"]=direct_constructor_context(derivative)
        decoder_task=call("closure.direct-context")
    if derivative in ("K01","K02","K03","K04","K05","K06"):
        from ..knowledge_providers import measured_knowledge_evolution_declaration
        # The learned constructor sees the actual portable mechanism contract:
        # only an acquired operative field can declare a matching source
        # measurement and keep its accumulated observations.
        decoder_task=merge(decoder_task,record(knowledgeEvolutionContract=const(
            measured_knowledge_evolution_declaration(derivative))))
    proposal = var("proposal")
    artwork_publication_setup=[]
    artwork_publication=None
    available_assets=call("closure.catalog")
    if derivative in ("E01","E02") or standalone_geometry or standalone_animation or standalone_sound:
        acquired_graphs=get(inputs,"/acquiredGraphs",{})
        actual_entries={"op":"entries","value":acquired_graphs}
        actual_pair=var("actual_graph_pair");graph=at(actual_pair,const(1))
        is_production=lambda g:compare("in",get(g,"/publication/schema",None),const([pub_head,pub_operation]))
        artwork_publication=compare("gt",length(filter_(actual_entries,"actual_graph_pair",is_production(graph))),const(0))
        # The acquired graph algebra and real parameter binding already
        # belong to the native host. The learned Creator supplies the
        # remaining semantic resolver/ordinary file proposal, not millions
        # of previously acquired weights or another image model.
        compact=map_(actual_entries,"actual_graph_pair",record(entry=get(graph,"/entry"),model=get(graph,"/model"),
            architecture=get(graph,"/architecture"),state=get(graph,"/state"),contract=get(graph,"/contract"),
            operation=get(graph,"/publication/operation",None),kernel=get(graph,"/publication/kernel",None)))
        compact_sources=map_(get(inputs,"/evidence"),"observed",record(root=get(var("observed"),"/root"),
            sha256=get(var("observed"),"/sha256"),groups=get(var("observed"),"/groups"),
            rightsReceipt=get(var("observed"),"/rightsReceipt"),provenance=get(var("observed"),"/provenance",{})))
        decoder_task=branch(artwork_publication,merge(decoder_task,record(acquiredGraphs=compact,acquiredAssets=const({}),
            evidence=compact_sources,artworkNativeHeads=record(state=const("already-acquired-exact-native-production-wiring"),
                operations=map_(filter_(actual_entries,"actual_graph_pair",is_production(graph)),"actual_graph_pair",get(graph,"/publication/operation")),
                responsibility=const("Return the compatible semantic resolver and ordinary interfaces; do not redefine acquired head operations")))),decoder_task)
        available_assets=branch(artwork_publication,const(catalog),available_assets)
        declaration=var("artwork_head")
        model_rows=map_(actual_entries,"actual_graph_pair",bind([
            ("graph",graph),("publication",get(var("graph"),"/publication",None)),
        ],record(key=concat(const(head_prefix),get(var("graph"),"/entry")),entry=get(var("graph"),"/entry"),
            model=get(var("graph"),"/model"),state=get(var("graph"),"/state"),
            operation=branch(is_production(var("graph")),get(var("publication"),"/operation"),
                concat(const("study/"+head_prefix[:-1]+"/"),get(var("graph"),"/entry"))),
            kernel=branch(is_production(var("graph")),get(var("publication"),"/kernel"),const("tensor.program")),
            program=branch(is_production(var("graph")),get(var("publication"),"/program"),get(var("graph"),"/program")),
            contract=branch(is_production(var("graph")),get(var("publication"),"/contract"),get(var("graph"),"/contract")),
            production=is_production(var("graph")),mode=get(var("publication"),"/mode","deterministic"),
            dependencies=get(var("publication"),"/dependencies",[]),publicationSchema=get(var("publication"),"/schema",None))))
        mechanisms=map_(var("artwork_head_rows"),"artwork_head",record(key=get(declaration,"/key"),kernel=get(declaration,"/kernel"),
            mode=get(declaration,"/mode"),program=get(declaration,"/program"),contract=get(declaration,"/contract")))
        refs=object_(var("artwork_head_rows"),"artwork_head",get(declaration,"/operation"),record(nativeRef=get(declaration,"/key")))
        exports=object_(var("artwork_head_rows"),"artwork_head",get(declaration,"/operation"),record(
            object=record(nativeRef=get(declaration,"/key")),contract=get(declaration,"/contract"),
            policy=get(inputs,"/objective/export_policy"),closureRoots=concat(array(record(table=const("mechanisms"),id=record(nativeRef=get(declaration,"/key")))),
                map_(get(declaration,"/dependencies"),"dependency",record(table=const("mechanisms"),id=record(nativeRef=var("dependency")))))))
        study_key=concat(const(study_prefix),get(declaration,"/entry"))
        training=filter_(var("artwork_head_rows"),"artwork_head",compare("eq",get(declaration,"/production"),const(False)))
        studies=map_(training,"artwork_head",record(key=study_key,type=const("owned:mechanism-study"),payload=record(
            title=get(declaration,"/entry"),competencies=array(get(declaration,"/entry")),
            mechanism=array(record(nativeRef=get(declaration,"/key"))),evidence=map_(get(inputs,"/evidence"),"observed",get(var("observed"),"/root")),
            status=const("construction-evidence"),demonstrations=const([]),artisticAcceptance=const("unreviewed"))))
        production_interface=record(key=const(interface_key),type=const("owned:production-interface"),
            payload=const(geometry_card if standalone_geometry or standalone_animation or standalone_sound else {"title":"Artwork","actions":{"produce":{"operation":"produce/image","mode":"creative"}},
                "actionLabels":{"produce":"Create artwork"},"inputSlots":[],"parameterControls":[],"nativeStateRetained":True,
                "visualKnowledge":"asterion.visual-transfer/1","gridCorrection":{"operation":"produce/image-edit","source":"signed-unit-NCHW",
                    "authorizedMask":"editable","preserveAlpha":True,"fields":["labels","fields","adjacency","valid"],"localization":"proposal-only"}}))
        has_controller=all_(const(ordinary_operations),"op",compare("in",var("op"),
            map_(var("artwork_head_rows"),"artwork_head",get(declaration,"/operation"))))
        # These are unaccepted proposal records, not an installed edition.
        # The exact acquired heads are authoritative for *their own* names;
        # learned resolver and unrelated specialist records remain intact.
        native_keys=map_(var("artwork_head_rows"),"artwork_head",get(declaration,"/key"))
        object_keys=concat(map_(training,"artwork_head",study_key),branch(has_controller,array(const(interface_key)),const([])))
        preserved_mechanisms=filter_(get(proposal,"/mechanisms"),"proposed",{"op":"not","value":compare("in",get(var("proposed"),"/key"),native_keys)})
        preserved_objects=filter_(get(proposal,"/objects"),"proposed",{"op":"not","value":compare("in",get(var("proposed"),"/key"),object_keys)})
        enriched=merge(proposal,record(mechanisms=concat(preserved_mechanisms,mechanisms),
            objects=concat(preserved_objects,studies,branch(has_controller,array(production_interface),const([]))),
            operations=merge(get(proposal,"/operations"),refs),
            exports=merge(get(proposal,"/exports"),exports),content=merge(get(proposal,"/content"),record(**{
                "executable.intelligence":concat(get(proposal,"/content/executable.intelligence",[]),
                    map_(training,"artwork_head",record(nativeRef=study_key))),
                "executable.production":concat(get(proposal,"/content/executable.production",[]),
                    branch(has_controller,array(record(nativeRef=const(interface_key))),const([])))}))))
        exact_operations=map_(var("artwork_head_rows"),"artwork_head",get(declaration,"/operation"))
        unique=and_(compare("eq",length(exact_operations),length({"op":"unique","value":exact_operations})),
            compare("eq",length(native_keys),length({"op":"unique","value":native_keys})),
            all_(var("artwork_head_rows"),"artwork_head",branch(
                compare("eq",get(declaration,"/publicationSchema"),const(pub_operation)),
                compare("eq",get(declaration,"/state"),const("source-constructed")),compare("eq",get(declaration,"/state"),const("trained_candidate")))))
        artwork_publication_setup=[("artwork_head_rows",branch(artwork_publication,model_rows,const([]))),
            ("proposal",branch(artwork_publication,require(unique,enriched,"actual-acquired-artwork-operations-retain-exact-production-wiring"),proposal))]
    # Install the portable ordinary correction law only when the actual
    # candidate already provides its own reconciliation and editable fields.
    # This does not turn a partial study into complete acquired Knowledge.
    knowledge_evolution_setup=[]
    if derivative in ("K01","K02","K03","K04","K05","K06"):
        from ..knowledge_providers import (DOMAIN,confirmed_knowledge_evolution_program,
            confirmed_knowledge_evolution_contract,confirmed_knowledge_evolution_declaration)
        evolution_domain=DOMAIN[derivative]
        evolution_operation="knowledge.evolve.confirmed-corrections"
        evolution_role="creator-native-knowledge-evolution"
        evolution_marker="$independent-knowledge-namespace"
        # The receiver namespace is assigned by the signed construction
        # objective at runtime, not by the authoring provider.
        def lift_evolution_program(value):
            if value==evolution_marker: return var("target_namespace")
            if isinstance(value,dict): return record(**{k:lift_evolution_program(v) for k,v in value.items()})
            if isinstance(value,list): return array(*(lift_evolution_program(v) for v in value))
            return const(value)
        evolution_program=lift_evolution_program(confirmed_knowledge_evolution_program(evolution_marker))
        evolution_contract=const(confirmed_knowledge_evolution_contract())
        evolution_ref=record(nativeRef=const(evolution_role))
        evolution_data=get(proposal,"/data/"+evolution_domain,{})
        evolution_laws=get(evolution_data,"/evolutionOperations",{})
        evolution_complete=and_(
            compare("in",const("knowledge.reconcile"),keys(get(proposal,"/operations",{}))),
            compare("in",const("knowledge.reconcile"),keys(get(proposal,"/exports",{}))),
            compare("gt",length(keys(get(evolution_data,"/editableFields",{}))),const(0)),
            {"op":"not","value":compare("in",const(evolution_operation),keys(get(proposal,"/operations",{})))})
        evolution_update=merge(proposal,record(
            mechanisms=concat(get(proposal,"/mechanisms"),array(record(key=const(evolution_role),
                kernel=const("native.program"),mode=const("deterministic"),program=evolution_program,contract=evolution_contract))),
            operations=merge(get(proposal,"/operations"),record(**{evolution_operation:evolution_ref})),
            exports=merge(get(proposal,"/exports"),record(**{evolution_operation:record(object=evolution_ref,contract=evolution_contract,
                policy=get(inputs,"/objective/export_policy"),closureRoots=array(record(table=const("mechanisms"),id=evolution_ref)))})),
            data=merge(get(proposal,"/data"),record(**{evolution_domain:merge(evolution_data,record(evolutionOperations=merge(
                evolution_laws,record(**{"confirmed-corrections":const(confirmed_knowledge_evolution_declaration())}))))}))))
        evolution_unique=and_(compare("eq",length(filter_(get(proposal,"/mechanisms"),"row",
            compare("eq",get(var("row"),"/key"),const(evolution_role)))),const(0)),
            {"op":"not","value":compare("in",const(evolution_operation),keys(get(proposal,"/exports",{})))})
        knowledge_evolution_setup=[("proposal",branch(evolution_complete,
            require(evolution_unique,evolution_update,"reserved-native-knowledge-evolution-role"),proposal))]
        # Complete Knowledge also carries its own actual domain measurement
        # estimator. The program resolves the selected profile locally;
        # measurementLearning fields are declared by the real constructor
        # and stay bound to the existing native reconciliation.
        from ..knowledge_providers import (measured_knowledge_evolution_program,
            measured_knowledge_evolution_contract,measured_knowledge_evolution_declaration)
        measured_operation="knowledge.evolve.measured-domain"
        measured_role="creator-native-knowledge-measured-evolution"
        measured_ref=record(nativeRef=const(measured_role))
        measured_contract=const(measured_knowledge_evolution_contract())
        measured_program=const(measured_knowledge_evolution_program(derivative,{"nativeRef":"$profile"}))
        measured_update=merge(proposal,record(
            mechanisms=concat(get(proposal,"/mechanisms"),array(record(key=const(measured_role),
                kernel=const("native.program"),mode=const("deterministic"),program=measured_program,contract=measured_contract))),
            operations=merge(get(proposal,"/operations"),record(**{measured_operation:measured_ref})),
            exports=merge(get(proposal,"/exports"),record(**{measured_operation:record(object=measured_ref,contract=measured_contract,
                policy=get(inputs,"/objective/export_policy"),closureRoots=array(record(table=const("mechanisms"),id=measured_ref),
                    record(table=const("objects"),id=record(nativeRef=const("$profile")))))})),
            data=merge(get(proposal,"/data"),record(**{evolution_domain:merge(evolution_data,record(evolutionOperations=merge(
                evolution_laws,record(**{"measured-domain":const(measured_knowledge_evolution_declaration(derivative))}))))}))))
        measured_complete=and_(compare("in",const("knowledge.reconcile"),keys(get(proposal,"/exports",{}))),
            compare("gt",length(keys(get(evolution_data,"/editableFields",{}))),const(0)),
            {"op":"not","value":compare("in",const(measured_operation),keys(get(proposal,"/operations",{})))})
        measured_unique=and_(compare("eq",length(filter_(get(proposal,"/mechanisms"),"row",
            compare("eq",get(var("row"),"/key"),const(measured_role)))),const(0)),
            {"op":"not","value":compare("in",const(measured_operation),keys(get(proposal,"/exports",{})))})
        knowledge_evolution_setup.append(("proposal",branch(measured_complete,
            require(measured_unique,measured_update,"reserved-native-measured-Knowledge-evolution-role"),proposal)))
    finite_motion_setup=[]
    artist_voice_setup=[]
    artist_dynamics_setup=[]
    observed_fit_setup=[]
    if derivative in ("K03","K04"):
        from .observed_knowledge_profile import observed_fit_setup as install_observations
        observed_fit_setup=install_observations(derivative)
    if derivative=="K05":
        from .artist_reconstruction_profile import artist_voice_setup as install_artist_voice
        from .artist_dynamics_enrollment import enrollment_setup as install_artist_dynamics
        artist_voice_setup=install_artist_voice()
        artist_dynamics_setup=install_artist_dynamics()
    if derivative=="K06":
        from ..knowledge_motion_native_finite import (FIT_KIND as FINITE_MOTION_FIT,OPERATION as FINITE_MOTION_OPERATION,
            PROGRAM_ROLE as FINITE_MOTION_ROLE,contract as finite_motion_contract,program as finite_motion_program)
        template=finite_motion_program(const({}))
        template_body=template["body"]
        fitted_laws=object_(var("finite_motion_systems"),"motion_fit",var("motion_fit"),record(nativeFit=var("motion_fit")))
        sampler=merge(const(template),record(body=merge(const(template_body),
            record(bindings=concat(array(record(name=const("laws"),value=record(op=const("const"),value=fitted_laws))),
                                   const(template_body["bindings"][1:]))))))
        new_sampler=record(key=const(FINITE_MOTION_ROLE),kernel=const("native.program"),mode=const("deterministic"),
                           program=sampler,contract=const(finite_motion_contract()))
        system_keys=filter_(keys(var("fit_catalog")),"motion_fit",
            compare("eq",get(at(var("fit_catalog"),var("motion_fit")),"/kind"),const(FINITE_MOTION_FIT)))
        conflicts=filter_(get(var("proposal"),"/mechanisms"),"mechanism",
                       compare("eq",get(var("mechanism"),"/key"),const(FINITE_MOTION_ROLE)))
        unique=and_(compare("eq",length(conflicts),const(0)),
            {"op":"not","value":compare("in",const(FINITE_MOTION_OPERATION),keys(get(var("proposal"),"/operations")))})
        update=merge(var("proposal"),record(mechanisms=concat(get(var("proposal"),"/mechanisms"),array(new_sampler)),
            operations=merge(get(var("proposal"),"/operations"),record(**{
                FINITE_MOTION_OPERATION:record(nativeRef=const(FINITE_MOTION_ROLE))}))))
        finite_motion_setup=[("finite_motion_systems",system_keys),
            ("proposal",branch(compare("gt",length(var("finite_motion_systems")),const(0)),
                require(unique,update,"finite-observed-Motion-may-not-replace-existing-operation-authority"),var("proposal")))]
        from ..knowledge_motion_variation import OPERATION as VARIATION_OPERATION,ROLE as VARIATION_ROLE
        from ..knowledge_motion_variation import contract as variation_contract,program as variation_program
        variation_drivers=get(var("proposal"),"/data/motion/drivers",{})
        variation_rows=branch(kind_is(variation_drivers,"object"),filter_(keys(variation_drivers),"driver_key",
            kind_is(get(at(variation_drivers,var("driver_key")),"/variationBounds",None),"object")),const([]))
        variation_mechanism=record(key=const(VARIATION_ROLE),kernel=const("native.program"),mode=const("deterministic"),
            program=const(variation_program({"nativeRef":"$profile"})),contract=const(variation_contract()))
        variation_conflicts=filter_(get(var("proposal"),"/mechanisms"),"mechanism",
            compare("eq",get(var("mechanism"),"/key"),const(VARIATION_ROLE)))
        variation_update=merge(var("proposal"),record(
            mechanisms=concat(get(var("proposal"),"/mechanisms"),array(variation_mechanism)),
            operations=merge(get(var("proposal"),"/operations"),record(**{
                VARIATION_OPERATION:record(nativeRef=const(VARIATION_ROLE))}))))
        finite_motion_setup.extend([
            ("variation_enabled",compare("gt",length(variation_rows),const(0))),
            ("proposal",branch(var("variation_enabled"),require(and_(compare("eq",length(variation_conflicts),const(0)),
                {"op":"not","value":compare("in",const(VARIATION_OPERATION),keys(get(var("proposal"),"/operations")))}),
                variation_update,"periodic Motion variation cannot replace an existing operation"),var("proposal")))])

    can_generate_studies=derivative=="K06" and "motion_study" in plan["entries"]
    study_rows=[]
    if can_generate_studies:
        from .motion_demonstration_native import functions as motion_study_functions
        limits=plan["motion_study_limits"]
        functions.update(motion_study_functions(namespace,operations[plan["entries"]["motion_study"]],limits))
        requested=get(inputs,"/objective/nativeMotionDemonstrations",[])
        s=var("study")
        named=get(s,"/name")
        own_motion=get(var("data"),"/motion",{})
        storage_name=concat(const("motion-study/"),named)
        custody=call("closure.actual-local-media",storage_name,call("closure.generate-motion-study",s,own_motion,var("fit_catalog")))
        selected=var("generatedMotion")
        record_ref=get(s,"/asset")
        existing=get(own_motion,"/loopObjects",{})
        declarations=object_(var("generatedMotion"),"study",named,record_ref)
        assets=map_(selected,"study",record_ref)
        present=compare("gt",length(selected),const(0))
        motion_object=var("existingMotionObject")
        linked=map_(filter_(selected,"study",compare("eq",get(s,"/driver"),get(motion_object,"/payload/id",None))),
            "study",record_ref)
        study_rows=[
            ("nativeMotionStudies",require(and_(kind_is(requested,"array"),compare("le",length(requested),const(limits["maximumStudies"])),
                all_(requested,"study",and_(kind_is(named,"string"),compare("gt",length(named),const(0)),
                    {"op":"not","value":compare("in",named,keys(existing))})),
                compare("eq",length({"op":"unique","value":map_(requested,"study",named)}),length(requested))),
                requested,"exact distinct private authored study identities under the acquired display grant")),
            ("generatedMotion",map_(var("nativeMotionStudies"),"study",merge(custody,record(
                name=named,driver=get(s,"/driver"),asset=call("closure.fit-resource-id",storage_name,const("asset")))))),
            ("content",branch(present,merge(var("content"),record(**{"motion.loops":concat(get(var("content"),"/motion.loops",[]),assets)})),var("content"))),
            ("data",branch(present,merge(var("data"),record(motion=merge(own_motion,record(loopObjects=merge(existing,declarations))))),var("data"))),
            ("objects",branch(present,concat(map_(var("objects"),"existingMotionObject",
                branch(compare("eq",get(motion_object,"/type"),const("motion:periodic-field")),merge(motion_object,
                    record(payload=merge(get(motion_object,"/payload"),record(demonstrations=concat(
                        get(motion_object,"/payload/demonstrations",[]),linked))))),motion_object)),
                flat(map_(selected,"study",get(s,"/records")))),var("objects"))),
        ]
    local_studies=var("generatedMotion") if can_generate_studies else const([])
    groups = ("objects", "assertions", "relations", "mechanisms")
    metric_element_key=lambda item, suffix: concat(get(item,"/key"),const(suffix))
    metric_element_ref=lambda item, suffix: record(nativeRef=metric_element_key(item,suffix))
    metric_illustrations=var("metric_illustrations")
    metric_illustration=var("measured_illustration")
    element_link=var("measured_element_link")
    element_item=var("measured_element")
    def element_link_key(item, link):
        return concat(get(item,"/key"),const(":feature:"),{"op":"digest",
            "domain":"K01-retained-independent-element-feature/v1","value":get(link,"/name")})
    def element_feature_ref(item, link):
        return record(nativeRef=element_link_key(item,link))
    def element_edges(item, link):
        base=dict(feature=element_feature_ref(item,link),scope=const("independent-equipment-original-registration"),
            evidence=array(get(item,"/evidenceRoot"),get(item,"/illustration/originalEvidenceRoot")))
        return array(record(**base,representation=metric_element_ref(item,""),
                locator=record(kind=const("triangle-barycentric"),triangle=get(link,"/triangle"),barycentric=get(link,"/barycentric"))),
            record(**base,representation=metric_element_ref(item,":illustration"),
                locator=record(kind=const("point"),point=get(link,"/point"),coordinateSpace=const("pixels"),tolerance=const(2),
                    path=get(link,"/path"),id=get(link,"/pathId"),index=get(link,"/pointIndex"),swatch=get(link,"/swatch"),
                    curveParameter=get(link,"/curveParameter",None))))
    element_links=lambda item: get(item,"/illustration/links",[])
    native_element=lambda item: branch(compare("gt",length(element_links(item)),const(0)),
        merge(get(item,"/native"),record(semanticBindings=map_(element_links(item),"measured_element_link",
            record(node=get(item,"/native/node",0),primitive=get(item,"/native/primitive",0),
                triangle=get(element_link,"/triangle"),target=element_feature_ref(item,element_link))))),get(item,"/native"))
    def observed_ordinal_map(item):
        return get(item,"/observedArticulationNative/originalArticulationCorrespondence/originalFaces")
    def observed_links(item):
        return filter_(element_links(item),"candidate_link",
            compare("in",get(var("candidate_link"),"/triangle"),observed_ordinal_map(item)))
    def observed_ordinal(item,link):
        matches=filter_(range_(length(observed_ordinal_map(item))),"local_face",
            compare("eq",at(observed_ordinal_map(item),var("local_face")),get(link,"/triangle")))
        return at(require(compare("eq",length(matches),const(1)),matches,"unique-original-triangle-in-observed-element"),const(0))
    def observed_native(item):
        return merge(get(item,"/observedArticulationNative"),record(semanticBindings=map_(observed_links(item),
            "observed_link",record(node=const(0),primitive=const(0),triangle=observed_ordinal(item,var("observed_link")),
                target=element_feature_ref(item,var("observed_link"))))))
    def observed_edges(item, link):
        return record(feature=element_feature_ref(item,link),scope=const("independent-equipment-observed-articulation-registration"),
            representation=metric_element_ref(item,":observed-articulation"),
            locator=record(kind=const("triangle-barycentric"),triangle=observed_ordinal(item,link),barycentric=get(link,"/barycentric")),
            evidence=array(get(item,"/evidenceRoot"),get(item,"/illustration/originalEvidenceRoot")))
    def metric_content(role):
        key="character."+role
        retained=get(get(proposal,"/content"),"/"+key,[])
        added=map_(filter_(metric_illustrations,"measured_illustration",
            compare("eq",get(metric_illustration,"/role"),const(role))),"measured_illustration",
            metric_element_ref(metric_illustration,":annex-a"))
        return bind([("added",added)],branch(compare("gt",length(var("added")),const(0)),
            record(**{key:concat(branch(compare("eq",retained,const(None)),const([]),
                branch(kind_is(retained,"array"),retained,array(retained))),var("added"))}),const({})))
    standalone_setup=[]
    standalone_exports=[]
    if derivative=="K01":
        # A standalone clothing fit can be portable without inventing a
        # metric body candidate. The existing body/scene closure above and
        # its validation are unchanged.
        assets=var("standalone_clothing_keys")
        plates=var("standalone_clothing_illustrations")
        operation_role=var("standalone_clothing_role")
        item=var("item")
        features=flat(map_(plates,"measured_element",map_(element_links(element_item),"measured_element_link",record(
            key=element_link_key(element_item,element_link),type=const("character:feature"),
            payload=record(role=const("independent-equipment-feature"),name=get(element_link,"/name"),
                native=record(position=get(element_link,"/worldPosition"),frame=get(element_item,"/native/frame"),
                    units=const("m"),registeredLabel=get(element_link,"/name")),
                evidence=array(get(element_item,"/evidenceRoot"),get(element_item,"/illustration/originalEvidenceRoot")))))))
        objects=concat(get(proposal,"/objects"),
            map_(assets,"item",record(key=get(item,"/key"),type=const("native:representation"),payload=native_element(item))),
            features,
            map_(plates,"item",record(key=metric_element_key(item,":illustration"),type=const("native:representation"),
                payload=get(item,"/illustration/native"))),
            map_(plates,"item",record(key=metric_element_key(item,":annex-a"),type=const("native:representation"),
                payload=record(title=get(item,"/element"),independent=const(True),
                    isolation=record(includesCharacterBody=const(False)),
                    representations=record(**{"2d":metric_element_ref(item,":illustration"),"3d":metric_element_ref(item,"")})))))
        retained_clothing=get(proposal,"/content/character.clothing",[])
        content=merge(get(proposal,"/content"),record(**{"character.clothing":concat(
            branch(compare("eq",retained_clothing,const(None)),const([]),
                branch(kind_is(retained_clothing,"array"),retained_clothing,array(retained_clothing))),
            map_(plates,"item",metric_element_ref(item,":annex-a")))}))
        relations=concat(get(proposal,"/relations"),flat(map_(plates,"measured_element",
            map_(element_links(element_item),"measured_element_link",record(
                key=concat(element_link_key(element_item,element_link),const(":registration")),
                type=const("character:independent-equipment-registration"),payload=record(
                    subject=element_feature_ref(element_item,element_link),
                    ports=record(mesh=metric_element_ref(element_item,""),plate=metric_element_ref(element_item,":illustration")),
                    evidence=array(get(element_item,"/evidenceRoot"),get(element_item,"/illustration/originalEvidenceRoot"))))))))
        correspondences=concat(get(proposal,"/data/character/correspondences",[]),
            flat(map_(plates,"measured_element",flat(map_(element_links(element_item),"measured_element_link",
                element_edges(element_item,element_link))))))
        element_catalog=map_(assets,"item",record(
            element=get(item,"/element"),role=const("clothing"),source=get(item,"/source"),
            originalEvidenceRoot=get(item,"/evidenceRoot"),originalCandidateDigest=get(item,"/sourceDigest"),
            object=metric_element_ref(item,""),requiresExactClippedRevision=const(True),acquiredStandaloneOriginal=const(True),
            wornCorrespondenceVerified=const(False),originalAppearancePreserved=get(item,"/originalAppearancePreserved",None),rigAcquisition=const(None),
            independent2DAcquired=get(item,"/independent2DAcquired"),
            illustration=branch(get(item,"/independent2DAcquired"),record(
                object=metric_element_ref(item,":illustration"),nativeDigest=get(item,"/illustration/nativeDigest"),
                source=get(item,"/illustration/source"),originalEvidenceRoot=get(item,"/illustration/originalEvidenceRoot"),
                originalCandidateDigest=get(item,"/illustration/originalCandidateDigest"),
                originalBitmapProvenance=get(item,"/illustration/originalBitmapProvenance",[])),const(None)),
            e04Selectable=get(item,"/e04Selectable"),providerOperation=const(STANDALONE_OPERATION)))
        data=merge(get(proposal,"/data"),record(character=merge(get(proposal,"/data/character",{}),
            record(correspondences=correspondences,standaloneClothingAcquisition=record(
                state=const("retained-independent-originals"),bodyRequired=const(False),
                independentlyAccepted=const(False),canonical=const(False),independentElements=element_catalog)))))
        enriched=merge(proposal,record(objects=objects,content=content,relations=relations,data=data,
            mechanisms=concat(get(proposal,"/mechanisms"),array(record(key=operation_role,kernel=const("native.program"),
                mode=const("deterministic"),program=const({"nativeFitProgram":STANDALONE_CLOTHING_FIT}),contract=const(standalone_element_contract())))),
            operations=merge(get(proposal,"/operations"),record(**{STANDALONE_OPERATION:record(nativeRef=operation_role)}))))
        standalone_setup=[
            ("standalone_clothing_available",compare("in",const(STANDALONE_CLOTHING_FIT),keys(call("closure.fit-catalog")))),
            ("standalone_clothing_role",const("creator-K01-standalone-clothing-reader")),
            ("standalone_clothing_elements",branch(var("standalone_clothing_available"),
                get(at(call("closure.fit-catalog"),const(STANDALONE_CLOTHING_FIT)),"/value/independentElements"),const([]))),
            ("standalone_clothing_keys",map_(var("standalone_clothing_elements"),"item",merge(item,record(key=concat(
                const("creator-standalone-K01-clothing:"),{"op":"digest","domain":"K01-retained-element-semantic-role/v1",
                    "value":get(item,"/element")}))))),
            ("standalone_clothing_illustrations",filter_(assets,"item",compare("eq",get(item,"/independent2DAcquired"),const(True)))),
            ("proposal",branch(var("standalone_clothing_available"),require(and_(
                {"op":"not","value":compare("in",const(STANDALONE_OPERATION),keys(get(proposal,"/operations")))},
                {"op":"not","value":compare("in",const(STANDALONE_OPERATION),keys(get(proposal,"/exports")))}),
                enriched,"retain-exact-independent-clothing-without-inventing-a-metric-body"),proposal)),
        ]
        roots=concat(array(record(table=const("mechanisms"),id=at(var("ids"),operation_role)),
            record(table=const("objects"),id=var("profile_id"))),
            map_(assets,"item",record(table=const("objects"),id=at(var("ids"),get(item,"/key")))),
            flat(map_(plates,"item",array(record(table=const("objects"),id=at(var("ids"),metric_element_key(item,":illustration"))),
                record(table=const("objects"),id=at(var("ids"),metric_element_key(item,":annex-a")))))))
        standalone_exports=[("exports",merge(var("exports"),branch(var("standalone_clothing_available"),
            record(**{STANDALONE_OPERATION:record(object=at(var("ids"),operation_role),contract=const(standalone_element_contract()),
                policy=get(inputs,"/objective/export_policy"),closureRoots=roots)}),const({}))))]
    identity = {"op": "identity", "namespace": var("target_namespace"), "seed": record(seed=get(inputs, "/seed"), key=var("key")), "stream": "E09-owned-record"}
    rows = {}
    for name, kind in zip(groups[:3], ("Object", "Assertion", "Relation")):
        rows[name] = map_(get(proposal, "/" + name), "row", call("closure.record", var("row"), const(kind), var("ids")))
    preview_key="creator-private-editable-body-preview"
    preview_field="creatorEditableBodyPreview"
    clinical_key="creator-private-original-semantic-observation"
    clinical_reader="creator-private-clinical-observation-reader"
    clinical_registrar="creator-private-clinical-registration-observer"
    clinical_field="creatorClinicalObservation"
    clinical=var("creator_clinical_observation")
    report=get(clinical,"/report")
    preview_result=var("creator_editable_attachment")
    preview_body=var("creator_editable_body")
    preview_mesh=get(preview_body,"/asset")
    preview_state=const("unaccepted-editable-native-body-preview")
    preview_digest=lambda value:{"op":"digest","domain":"K01-creator-private-editable-preview/v1","value":value}
    values = [
        ("target_namespace", get(inputs, "/objective/namespace")),
        ("retained_voice",call("closure.retained-voice")),
        ("retained_scope",require(branch(compare("gt",length(var("retained_voice")),const(0)),and_(const(derivative=="K01"),
            compare("eq",get(var("retained_voice"),"/schema"),const("asterion.retained-vocal-knowledge/1")),
            compare("eq",get(var("retained_voice"),"/source/namespace"),var("target_namespace")),
            compare("eq",get(var("retained_voice"),"/canonicalIdentity"),get(inputs,"/objective/identity")),
            compare("eq",get(var("retained_voice"),"/claimsNewAcquisition"),const(False)),
            compare("eq",get(var("retained_voice"),"/currentIndependentAcceptance"),const("required")),
            compare("eq",get(var("retained_voice"),"/closure/complete"),const(True))),const(True)),const(True),"actual-retained-Character-vocal-owner-scope")),
        *([("proposal",const({
            "derivative":derivative,"objects":[{"key":"standalone-sound-evolution" if standalone_sound else "standalone-animation-evolution" if standalone_animation else "standalone-geometry-evolution" if standalone_geometry else "standalone-image-evolution","type":"owned:evolution-evidence",
                "payload":{"title":"First acquired Sound edition" if standalone_sound else "First acquired animation edition" if standalone_animation else "First acquired geometry edition" if standalone_geometry else "First acquired image edition","status":"trained-candidate","independentAcceptance":"pending"}}],
            "assertions":[],"relations":[],"mechanisms":[],
            "content":{"executable.evolution":[{"nativeRef":"standalone-sound-evolution" if standalone_sound else "standalone-animation-evolution" if standalone_animation else "standalone-geometry-evolution" if standalone_geometry else "standalone-image-evolution"}]},
            "operations":{},"exports":{},"data":{("standaloneSoundTraining" if standalone_sound else "standaloneAnimationTraining" if standalone_animation else "standaloneGeometryTraining" if standalone_geometry else "standaloneImageTraining"):True,
                **({"soundSequence":plan["sound_sequence"],"ownedArchitecture":plan["sound_architecture"]} if standalone_sound else {})},
            "uncertainty":["Actual learned Sound quality requires independent listening and review" if standalone_sound else "Actual learned animation quality requires independent review" if standalone_animation else "Actual learned geometry quality requires independent review" if standalone_geometry else "Actual learned image quality requires independent review"],"discovery":{("standaloneSoundTraining" if standalone_sound else "standaloneAnimationTraining" if standalone_animation else "standaloneGeometryTraining" if standalone_geometry else "standaloneImageTraining"):True}
        }))] if standalone else [
        ("captured_context", record(task=decoder_task,
            availableAssets=available_assets, availableResources=call("closure.media-catalog"),
            fittedKnowledge=call("closure.fit-catalog"),fittedResources=call("closure.fit-resources"),retainedVocalKnowledge=var("retained_voice"),
            observedMechanisms=call("closure.induction-catalog"),
            nativeKernels=const(list(KERNELS)), semanticReferences=const({"local":"nativeRef","ownedParameter":"ownedAsset","nativeResource":"nativeResource","fittedKnowledge":"nativeFit","fittedProgram":"nativeFitProgram","inducedProgram":"nativeInduction","originalFragment":"retainedOriginal","fittedResource":"nativeFitResource","owner":"nativeOwner","profile":"$profile",
                    **({"selectedOriginalResource":"retainedEvidenceResource","selectedOriginalRepresentation":"retainedEvidenceReference"} if direct_references else {})}))),
        ("decoded", get(native_invocation(namespace, decoder, record(captured_context=var("captured_context"))), "/result")),
        ("choice", call("choose", var("decoded"), get(inputs, "/seed"), get(inputs, "/deterministic", True))),
        ("proposal", call("tree.decode", get(var("choice"), "/value"))),
        ]),
        *artwork_publication_setup,
        *([("metric_fit_available", compare("in",const(METRIC_FIT),keys(call("closure.fit-catalog")))),
            ("metric_fit_role",const("creator-measured-K01-source")),
            ("metric_frozen_read_role",const("creator-measured-K01-frozen-metric-reader")),
            ("metric_frozen_candidate",branch(var("metric_fit_available"),get(at(call("closure.fit-catalog"),const(METRIC_FIT)),"/value"),const(None))),
            ("metric_scene_role",const("creator-measured-K01-native-scene")),
            ("metric_scene_read_role",const("creator-measured-K01-native-scene-reader")),
            ("metric_element_role",const("creator-measured-K01-elements")),
            ("metric_elements",branch(var("metric_fit_available"),
                get(at(call("closure.fit-catalog"),const(METRIC_FIT)),"/value/independentElements",[]),const([]))),
            ("metric_element_keys",map_(var("metric_elements"),"item",merge(var("item"),record(key=concat(
                const("creator-measured-K01-element:"),{"op":"digest","domain":"K01-retained-element-semantic-role/v1",
                    "value":get(var("item"),"/element")}))))),
            ("metric_elements_available",compare("gt",length(var("metric_element_keys")),const(0))),
            ("metric_illustrations",filter_(var("metric_element_keys"),"item",
                compare("eq",get(var("item"),"/independent2DAcquired"),const(True)))),
            ("metric_element_unrigged_rest",filter_(var("metric_element_keys"),"item",
                compare("ne",get(var("item"),"/originalUnriggedRestNative",None),const(None)))),
            ("metric_element_observed_articulation",filter_(var("metric_element_keys"),"item",
                compare("ne",get(var("item"),"/observedArticulationNative",None),const(None)))),
            ("metric_scene",branch(var("metric_fit_available"),
                get(at(call("closure.fit-catalog"),const(METRIC_FIT)),"/value/riggedAppearanceScene",None),const(None))),
            ("metric_scene_bound",and_(
                compare("eq",get(var("metric_scene"),"/schema",None),const(METRIC_SCENE_RECORD_SCHEMA)),
                compare("in",get(var("metric_scene"),"/state",None),const([METRIC_SCENE_STATE,METRIC_SCENE_OBSERVED_RIG_STATE])),
                compare("eq",get(var("metric_scene"),"/canonicalMutation",None),const(False)))),
            ("metric_frozen_bound",and_(var("metric_fit_available"),{"op":"not","value":var("metric_scene_bound")})),
            ("metric_frozen_diffuse",get(var("metric_frozen_candidate"),"/frozenDiffuseScene",None)),
            ("metric_frozen_diffuse_bound",and_(var("metric_frozen_bound"),
                compare("eq",get(var("metric_frozen_diffuse"),"/schema",None),const(METRIC_FROZEN_DIFFUSE_RECORD)),
                compare("eq",get(var("metric_frozen_diffuse"),"/state",None),const(METRIC_FROZEN_DIFFUSE_STATE)),
                compare("eq",get(var("metric_frozen_diffuse"),"/rigAcquired",None),const(False)))),
            ("metric_frozen_view_role",const("creator-measured-K01-native-diffuse-view")),
            ("metric_frozen_view_policy",get(var("metric_frozen_candidate"),"/frozenDiffuseViewPolicy",None)),
            ("metric_frozen_view_bound",and_(var("metric_frozen_diffuse_bound"),
                compare("eq",get(var("metric_frozen_view_policy"),"/schema",None),const("asterion.character-conventional-diffuse-view-policy/1")))),
            ("proposal",branch(var("metric_fit_available"),require(and_(
                {"op":"not","value":compare("in",const(METRIC_OPERATION),keys(get(proposal,"/operations")))},
                branch(var("metric_frozen_bound"),and_(
                    {"op":"not","value":compare("in",const(METRIC_FROZEN_OPERATION),keys(get(proposal,"/operations")))},
                    {"op":"not","value":compare("in",const(METRIC_FROZEN_OPERATION),keys(get(proposal,"/exports")))}),const(True)),
                {"op":"not","value":compare("in",const(METRIC_OPERATION),keys(get(proposal,"/exports")))},
                branch(var("metric_frozen_view_bound"),and_(
                    {"op":"not","value":compare("in",const(METRIC_FROZEN_DIFFUSE_EXPORT),keys(get(proposal,"/operations")))},
                    {"op":"not","value":compare("in",const(METRIC_FROZEN_DIFFUSE_EXPORT),keys(get(proposal,"/exports")))}),const(True)),
                branch(var("metric_scene_bound"),and_(
                    {"op":"not","value":compare("in",const(METRIC_SCENE_OPERATION),keys(get(proposal,"/operations")))},
                    {"op":"not","value":compare("in",const(METRIC_SCENE_OPERATION),keys(get(proposal,"/exports")))}),const(True)),
                branch(var("metric_elements_available"),and_(
                    {"op":"not","value":compare("in",const(MEASURED_ELEMENT_OPERATION),keys(get(proposal,"/operations")))},
                    {"op":"not","value":compare("in",const(MEASURED_ELEMENT_OPERATION),keys(get(proposal,"/exports")))}),const(True))),
                merge(proposal,record(objects=concat(get(proposal,"/objects"),branch(var("metric_scene_bound"),
                    array(record(key=var("metric_scene_role"),type=const("native:representation"),payload=var("metric_scene"))),const([])),
                    map_(var("metric_element_keys"),"item",record(key=get(var("item"),"/key"),
                        type=const("native:representation"),payload=native_element(var("item")))),
                    map_(var("metric_element_unrigged_rest"),"item",record(
                        key=concat(get(var("item"),"/key"),const(":original-unrigged-rest")),
                        type=const("native:representation"),payload=get(var("item"),"/originalUnriggedRestNative"))),
                    map_(var("metric_element_observed_articulation"),"item",record(
                        key=concat(get(var("item"),"/key"),const(":observed-articulation")),type=const("native:representation"),
                        payload=observed_native(var("item")))),
                    flat(map_(metric_illustrations,"measured_element",map_(element_links(element_item),"measured_element_link",
                        record(key=element_link_key(element_item,element_link),type=const("character:feature"),
                            payload=record(role=const("independent-equipment-feature"),name=get(element_link,"/name"),
                                native=record(position=get(element_link,"/worldPosition"),frame=get(element_item,"/native/frame"),
                                    units=const("m"),registeredLabel=get(element_link,"/name")),
                                originalRegistration=record(projectedPixel=get(element_link,"/projectedPixel"),
                                    observedPixel=get(element_link,"/point"),errorPixels=get(element_link,"/errorPixels"),
                                    maximumErrorPixels=get(element_link,"/maximumErrorPixels"),
                                    originalMeshResult=get(element_item,"/sourceDigest"),
                                    originalPlateResult=get(element_item,"/illustration/originalCandidateDigest")),
                                evidence=array(get(element_item,"/evidenceRoot"),get(element_item,"/illustration/originalEvidenceRoot"))))))),
                    map_(metric_illustrations,"measured_illustration",record(
                        key=metric_element_key(metric_illustration,":illustration"),type=const("native:representation"),
                        payload=get(metric_illustration,"/illustration/native"))),
                    map_(metric_illustrations,"measured_illustration",record(
                        key=metric_element_key(metric_illustration,":annex-a"),type=const("native:representation"),
                        payload=record(title=get(metric_illustration,"/element"),independent=const(True),
                            isolation=record(includesCharacterBody=const(False)),
                            representations=record(**{"2d":metric_element_ref(metric_illustration,":illustration"),
                                "3d":metric_element_ref(metric_illustration,"")}))))),
                    content=merge(get(proposal,"/content"),*(metric_content(role) for role in ELEMENT_ROLES)),
                    relations=concat(get(proposal,"/relations"),flat(map_(metric_illustrations,"measured_element",
                        map_(element_links(element_item),"measured_element_link",record(
                            key=concat(element_link_key(element_item,element_link),const(":registration")),
                            type=const("character:independent-equipment-registration"),payload=record(
                                subject=element_feature_ref(element_item,element_link),
                                ports=record(mesh=metric_element_ref(element_item,""),plate=metric_element_ref(element_item,":illustration")),
                                evidence=array(get(element_item,"/evidenceRoot"),get(element_item,"/illustration/originalEvidenceRoot")))))))),
                    mechanisms=concat(get(proposal,"/mechanisms"),array(record(
                    key=var("metric_fit_role"),kernel=const("native.program"),mode=const("deterministic"),
                    program=const({"nativeFitProgram":METRIC_FIT}),contract=const(metric_reconstruction_contract()))),
                    branch(var("metric_frozen_bound"),array(record(key=var("metric_frozen_read_role"),kernel=const("native.program"),
                        mode=const("deterministic"),program=const(portable_metric_frozen_program()),contract=const(metric_frozen_contract()))),const([])),
                    branch(var("metric_frozen_view_bound"),array(record(key=var("metric_frozen_view_role"),kernel=const("native.program"),
                        mode=const("deterministic"),program=const(portable_metric_diffuse_export_program()),
                        contract=const(character_diffuse_view_contract()))),const([])),
                    branch(var("metric_scene_bound"),array(record(key=var("metric_scene_read_role"),kernel=const("native.program"),
                        mode=const("deterministic"),program=const(portable_metric_scene_program()),contract=const(metric_scene_contract()))),const([])),
                    branch(var("metric_elements_available"),array(record(key=var("metric_element_role"),kernel=const("native.program"),
                        mode=const("deterministic"),program=const(portable_element_program()),contract=const(element_contract()))),const([]))),
                    operations=merge(get(proposal,"/operations"),record(**{METRIC_OPERATION:record(nativeRef=var("metric_fit_role"))}),
                        branch(var("metric_frozen_bound"),record(**{METRIC_FROZEN_OPERATION:record(nativeRef=var("metric_frozen_read_role"))}),const({})),
                        branch(var("metric_frozen_view_bound"),record(**{METRIC_FROZEN_DIFFUSE_EXPORT:record(nativeRef=var("metric_frozen_view_role"))}),const({})),
                        branch(var("metric_scene_bound"),record(**{METRIC_SCENE_OPERATION:record(nativeRef=var("metric_scene_read_role"))}),const({})),
                        branch(var("metric_elements_available"),
                            record(**{MEASURED_ELEMENT_OPERATION:record(nativeRef=var("metric_element_role"))}),const({}))),
                    data=merge(get(proposal,"/data"),record(character=merge(get(proposal,"/data/character",{}),
                        record(correspondences=concat(get(proposal,"/data/character/correspondences",[]),
                            flat(map_(metric_illustrations,"measured_element",flat(map_(element_links(element_item),
                                "measured_element_link",element_edges(element_item,element_link))))),
                            flat(map_(var("metric_element_observed_articulation"),"observed_element",
                                map_(observed_links(var("observed_element")),"observed_link",
                                    observed_edges(var("observed_element"),var("observed_link")))))),
                        measuredMetricAcquisition=record(state=const("retained-native-inferred-candidate"),
                            operation=record(nativeRef=var("metric_fit_role")),independentlyAccepted=const(False),canonical=const(False),
                            independentElements=map_(var("metric_element_keys"),"item",record(
                                element=get(var("item"),"/element"),role=get(var("item"),"/role"),source=get(var("item"),"/source"),
                                originalEvidenceRoot=get(var("item"),"/evidenceRoot"),originalCandidateDigest=get(var("item"),"/sourceDigest"),
                                acquiredStandaloneOriginal=get(var("item"),"/acquiredStandaloneOriginal",False),
                                wornCorrespondenceVerified=get(var("item"),"/wornCorrespondenceVerified",None),
                                originalAppearancePreserved=get(var("item"),"/originalAppearancePreserved",None),
                                acquisition=get(var("item"),"/acquisition",None),rigAcquisition=get(var("item"),"/rigAcquisition",None),
                                geometryDigest=branch(compare("ne",get(var("item"),"/acquisition",None),const(None)),
                                    {"op":"digest","domain":"K01-creator-controlled-element-native/v1","value":get(var("item"),"/native")},const(None)),
                                rigGeometryDigest=branch(compare("eq",get(var("item"),"/rigAcquisition/state",None),
                                    const("independently-observed-portable-element-skin")),
                                    {"op":"digest","domain":"K01-creator-controlled-element-rigged-native/v1",
                                     "value":merge(get(var("item"),"/native"),record(semanticBindings=const(None)))},const(None)),
                                originalUnriggedRest=branch(compare("ne",get(var("item"),"/originalUnriggedRestNative",None),const(None)),
                                    record(object=metric_element_ref(var("item"),":original-unrigged-rest"),
                                        nativeDigest={"op":"digest","domain":"K01-independent-isolated-element-rig-rest/v1",
                                            "value":get(var("item"),"/originalUnriggedRestNative")},
                                        spatiallySelectable=get(var("item"),"/originalUnriggedRestSelectable")),const(None)),
                                observedArticulation=branch(compare("ne",get(var("item"),"/observedArticulationNative",None),const(None)),
                                    record(object=metric_element_ref(var("item"),":observed-articulation"),
                                        nativeDigest={"op":"digest","domain":"K01-independent-observed-element-articulation/v1",
                                            "value":get(var("item"),"/observedArticulationNative")},
                                        spatiallySelectable=get(var("item"),"/observedArticulationSelectable"),
                                        observedSurfaceOnly=const(True)),const(None)),
                                object=record(nativeRef=get(var("item"),"/key")),requiresExactClippedRevision=const(True),
                                independent2DAcquired=get(var("item"),"/independent2DAcquired"),
                                illustration=branch(get(var("item"),"/independent2DAcquired"),record(
                                    object=metric_element_ref(var("item"),":illustration"),
                                    nativeDigest=get(var("item"),"/illustration/nativeDigest"),
                                    source=get(var("item"),"/illustration/source"),
                                    originalEvidenceRoot=get(var("item"),"/illustration/originalEvidenceRoot"),
                                    originalCandidateDigest=get(var("item"),"/illustration/originalCandidateDigest"),
                                    originalBitmapProvenance=get(var("item"),"/illustration/originalBitmapProvenance",[])),const(None)),
                                e04Selectable=get(var("item"),"/e04Selectable"),
                                providerOperation=const(MEASURED_ELEMENT_OPERATION))),
                            frozenGeometry=branch(var("metric_frozen_bound"),merge(record(
                                schema=branch(var("metric_frozen_diffuse_bound"),const(METRIC_FROZEN_DIFFUSE_SCHEMA),const(METRIC_FROZEN_SCHEMA)),
                                operation=const(METRIC_FROZEN_OPERATION),requiresExactClippedRevision=const(True),
                                candidateDigest=get(var("metric_frozen_candidate"),"/candidateDigest"),
                                bindingGeometryDigest=get(var("metric_frozen_candidate"),"/rigBindingGeometryDigest")),
                                branch(compare("eq",get(var("metric_frozen_candidate"),"/state"),const(METRIC_OBSERVED_PATCH)),
                                    record(wholeCharacterCoverageCertified=const(False),unobservedGeometryState=const("not-constructed")),const({})),
                                branch(var("metric_frozen_diffuse_bound"),record(permitsRigClaims=const(False),
                                    permitsIndependentlySupportedNativeDiffuse=const(True),
                                    appearanceCandidateDigest={"op":"digest","domain":METRIC_FROZEN_DIFFUSE_DOMAIN,
                                        "value":var("metric_frozen_diffuse")}),record(permitsClaimsOnRigOrAppearance=const(False))),
                                branch(var("metric_frozen_view_bound"),record(conventionalDiffuseOperation=const(METRIC_FROZEN_DIFFUSE_EXPORT),
                                    viewPolicyDigest={"op":"digest","domain":"K01-metric-diffuse-view-policy/v1","value":var("metric_frozen_view_policy")}),
                                    const({}))),const(None)),
                            riggedScene=branch(var("metric_scene_bound"),record(
                                object=record(nativeRef=var("metric_scene_role")),
                                schema=const(METRIC_SCENE_SCHEMA),
                                operation=const(METRIC_SCENE_OPERATION),
                                candidateDigest={"op":"digest","domain":METRIC_SCENE_DOMAIN,"value":var("metric_scene")},
                                bindingGeometryDigest=get(var("metric_scene"),"/bindingGeometryDigest"),
                                rigCatalogDigest=get(var("metric_scene"),"/actualRigCatalogDigest"),
                                requiresExactClippedRevision=const(True)),const(None))))))))),
                "retain-exact-K01-metric-acquisition-without-replacing-other-exports"),proposal))] if derivative=="K01" else []),
        *standalone_setup,
        *([("creator_preview_authority",require(and_(
                compare("eq",get(proposal,"/data/"+preview_field,None),const(None)),
                all_(get(proposal,"/objects"),"candidate_object",compare("ne",get(var("candidate_object"),"/key"),const(preview_key)))),
                const(True),"only-real-K01-fit-may-install-its-diagnostic-editable-body-preview")),
            ("creator_editable_attachment",get(var("metric_frozen_candidate"),"/hiddenEditableBodyAttachment",None)),
            ("creator_editable_body",get(preview_result,"/completion/diagnostics/independentBodyCompletionCandidate/editableBody",None)),
            ("proposal",branch(compare("eq",get(preview_result,"/state",None),const("editable-hidden-body-attachment-unaccepted")),
                require(and_(
                    compare("eq",get(preview_body,"/state"),const("editable-original-bound-inferred-native-body")),
                    compare("eq",get(preview_body,"/canonicalMutation"),const(False)),
                    compare("eq",get(preview_body,"/claimsWholeBodyCoverage"),const(False)),
                    compare("eq",get(preview_mesh,"/space"),const("world")),compare("eq",get(preview_mesh,"/lengthUnit"),const("m")),
                    compare("gt",length(get(preview_mesh,"/components")),const(0))),
                    merge(proposal,record(objects=concat(get(proposal,"/objects"),array(record(
                        key=const(preview_key),type=const("native:representation"),payload=preview_mesh))),
                        data=merge(get(proposal,"/data"),record(**{preview_field:record(
                            schema=const("asterion.creator-private-editable-body-preview/1"),state=preview_state,
                            object=record(nativeRef=const(preview_key)),meshDigest=preview_digest(preview_mesh),
                            editableBodyDigest=get(preview_body,"/editableDigest"),
                            measuredCompositionDigest=get(preview_result,"/measuredCompositionDigest"),
                            bindingGeometryDigest=get(preview_body,"/bindingGeometryDigest"),
                            attachmentCorrespondenceDigest=get(preview_body,"/attachmentCorrespondenceDigest"),
                            officialCharacterRepresentation=const(False),canonicalMutation=const(False),
                            empiricalAcceptance=const(False))})))),
                    "editable-preview-must-be-the-actual-partial-original-bound-native-body"),
                proposal))] if derivative=="K01" else []),
        *([("creator_clinical_authority",require(and_(
                compare("eq",get(proposal,"/data/"+clinical_field,None),const(None)),
                all_(get(proposal,"/objects"),"candidate_object",compare("ne",get(var("candidate_object"),"/key"),const(clinical_key))),
                all_(get(proposal,"/mechanisms"),"candidate_mechanism",and_(
                    compare("ne",get(var("candidate_mechanism"),"/key"),const(clinical_reader)),
                    compare("ne",get(var("candidate_mechanism"),"/key"),const(clinical_registrar)))),
                {"op":"not","value":compare("in",const(GENESIS_CLINICAL_READ),keys(get(proposal,"/operations")))},
                {"op":"not","value":compare("in",const(GENESIS_CLINICAL_READ),keys(get(proposal,"/exports")))},
                {"op":"not","value":compare("in",const(GENESIS_CLINICAL_OBSERVE),keys(get(proposal,"/operations")))},
                {"op":"not","value":compare("in",const(GENESIS_CLINICAL_OBSERVE),keys(get(proposal,"/exports")))}),
                const(True),"only-actual-K01-fit-observation-can-bind-unaccepted-clinical-source")),
            ("creator_clinical_observation",get(var("metric_frozen_candidate"),"/editableSemanticObservation",None)),
            ("creator_clinical_available",compare("eq",get(clinical,"/state",None),const(GENESIS_CLINICAL_STATE))),
            ("proposal",branch(var("creator_clinical_available"),require(and_(
                compare("eq",get(clinical,"/retainedCanonicalSemantics"),const(False)),
                compare("eq",get(clinical,"/empiricalAcceptance"),const(False)),
                compare("eq",get(clinical,"/editableBodyDigest"),get(preview_body,"/editableDigest")),
                compare("eq",get(report,"/source/editableBodyDigest"),get(preview_body,"/editableDigest")),
                compare("eq",get(report,"/source/measuredCompositionDigest"),get(preview_result,"/measuredCompositionDigest")),
                compare("ne",get(proposal,"/data/"+preview_field,None),const(None))),
                merge(proposal,record(
                    objects=concat(get(proposal,"/objects"),array(record(key=const(clinical_key),
                        type=const("character:unaccepted-original-semantic-observation"),payload=report))),
                    mechanisms=concat(get(proposal,"/mechanisms"),array(record(key=const(clinical_reader),kernel=const("native.program"),
                        mode=const("deterministic"),program=const(creator_clinical_port_program()),contract=const(creator_clinical_contract())),
                        record(key=const(clinical_registrar),kernel=const("native.program"),mode=const("deterministic"),
                            program=const(creator_clinical_registration_program()),contract=const(creator_clinical_registration_contract())))),
                    operations=merge(get(proposal,"/operations"),record(**{GENESIS_CLINICAL_READ:record(nativeRef=const(clinical_reader)),
                        GENESIS_CLINICAL_OBSERVE:record(nativeRef=const(clinical_registrar))})),
                    data=merge(get(proposal,"/data"),record(**{clinical_field:record(schema=const(GENESIS_CLINICAL_SCHEMA),
                        operation=const(GENESIS_CLINICAL_READ),state=const(GENESIS_CLINICAL_STATE),object=record(nativeRef=const(clinical_key)),
                        digest={"op":"digest","domain":GENESIS_CLINICAL_HASH,"value":report},
                        officialCharacterRepresentation=const(False),empiricalAcceptance=const(False))})))),
                "actual-unaccepted-editable-fit-phases-for-clinical-cooperation"),proposal))] if derivative=="K01" else []),
        ("profile", require(compare("eq", get(proposal, "/derivative"), const(derivative)), const(True), "actual-construction-derivative")),
        ("induction_catalog",call("closure.induction-catalog")),
        ("induction_coverage",require(all_(var("induction_catalog"),"observed",
            compare("eq",length({"op":"filter","value":get(proposal,"/mechanisms"),"itemName":"row","body":and_(
                compare("eq",get(var("row"),"/program"),record(nativeInduction=get(var("observed"),"/mechanism"))),
                compare("eq",get(var("row"),"/contract"),get(var("observed"),"/contract")),
                compare("eq",get(var("row"),"/kernel"),const("native.program")))}),const(1))),const(True),
            "every-applicable-granted-mechanism-observation-must-be-independently-compiled")),
        
        ("fit_catalog",call("closure.fit-catalog")),
        ("reconstruction",get(inputs,"/reconstruction",{})),
        ("reconstruction_valid",require(branch(compare("gt",length(var("reconstruction")),const(0)),and_(
            compare("eq",get(var("reconstruction"),"/fittedKnowledge"),var("fit_catalog")),
            compare("eq",get(var("reconstruction"),"/derivative"),const(derivative)),
            compare("eq",get(var("reconstruction"),"/sourceRevision"),get(inputs,"/revision")),
            compare("eq",get(var("reconstruction"),"/canonicalWrite"),const(False)),
            compare("eq",get(var("reconstruction"),"/evidence"),map_(get(inputs,"/evidence"),"source",get(var("source"),"/root")))),
            compare("eq",length(var("fit_catalog")),const(0))),const(True),"actual-native-fit-result-context")),
        ("fit_valid",require(all_(keys(var("fit_catalog")),"name",bind([("fit",at(var("fit_catalog"),var("name")))],and_(
            compare("eq",get(var("fit"),"/schema"),const("asterion.native-fitted-knowledge/1")),
            compare("eq",get(var("fit"),"/derivative"),const(derivative)),
            compare("eq",get(var("fit"),"/independentlyAccepted"),const(False)),
            compare("gt",length(get(var("fit"),"/sourceScope/sourceRoots")),const(0)),
            all_(get(var("fit"),"/sourceScope/sourceRoots"),"root",compare("in",var("root"),flat(map_(get(inputs,"/evidence"),"source",
                concat(array(get(var("source"),"/root")),get(var("source"),"/provenance/sources",[]))))))))),
            const(True),"actual-sourced-native-fit-envelopes")),
        *(written_methodology_lowering() if derivative=="K02" and plan.get("direct_context_projection") and not standalone else []),
        *finite_motion_setup,
        *artist_voice_setup,
        *artist_dynamics_setup,
        *observed_fit_setup,
        *knowledge_evolution_setup,
        ("fit_uses",map_(get(proposal,"/mechanisms"),"mechanism",record(key=get(var("mechanism"),"/key"),
            fits={"op":"unique","value":branch(compare("eq",get(var("mechanism"),"/kernel"),const("native.program")),
                branch(compare("eq",keys(get(var("mechanism"),"/program")),const(["nativeInduction"])),const([]),
                    bind([("program",call("closure.fit-program",var("mechanism")))],concat(
                        branch(compare("eq",keys(get(var("mechanism"),"/program")),const(["nativeFitProgram"])),
                            array(get(var("mechanism"),"/program/nativeFitProgram")),const([])),
                        call("closure.reachable-fits",var("program"),get(var("program"),"/body"),const([]))))),
                call("closure.fits",get(var("mechanism"),"/program")))}))),
        ("used_fits",{"op":"unique","value":flat(map_(var("fit_uses"),"use",get(var("use"),"/fits")))}),
        ("used_fit_resources",{"op":"unique","value":concat(call("closure.resource-fits",array(get(proposal,"/content"),get(proposal,"/objects"))),
            keys(call("closure.fit-resources")) if derivative == "K01" else const([]))}),
        ("operative_fits",require(and_(all_(keys(var("fit_catalog")),"name",branch(compare("eq",get(at(var("fit_catalog"),var("name")),"/kind"),const("vocal-samples")),
            all_(get(at(var("fit_catalog"),var("name")),"/resources"),"sample",compare("in",concat(var("name"),const("/"),get(var("sample"),"/name")),var("used_fit_resources"))),
            compare("in",var("name"),var("used_fits")))),
            all_(var("used_fits"),"name",compare("in",var("name"),keys(var("fit_catalog"))))),const(True),"each-actual-fit-consumed-by-executable-mechanism")),
        ("fit_resources",map_(var("used_fit_resources"),"name",call("closure.fit-resource",var("name")))),
        ("keys", concat(*(map_(get(proposal, "/" + name), "row", get(var("row"), "/key")) for name in groups))),
        ("unique", require(and_(compare("eq", length(var("keys")), length({"op": "unique", "value": var("keys")})),
            {"op":"not", "value":compare("in", const("$profile"), var("keys"))}), const(True), "unique-constructed-semantic-keys")),
        ("known", get(inputs, "/objective/identities", {})),
        ("retained_identity_keys",map_({"op":"filter","value":get(proposal,"/objects"),"itemName":"row","body":compare("eq",get(var("row"),"/type"),const("character:identity"))},"row",get(var("row"),"/key"))),
        ("vocal_fit_keys",map_({"op":"filter","value":get(proposal,"/mechanisms"),"itemName":"row","body":compare("eq",get(var("row"),"/program"),const({"nativeFitProgram":"character.vocalIdentity"}))},"row",get(var("row"),"/key"))),
        ("profile_id", branch(compare("gt",length(var("retained_voice")),const(0)),get(var("retained_voice"),"/source/profile"),
            branch(compare("in", const("$profile"), keys(var("known"))), at(var("known"), const("$profile")),
                {"op": "identity", "namespace": var("target_namespace"), "seed": get(inputs, "/seed"), "stream": "E09-owned-profile"}))),
        ("ids", object_(var("keys"), "key", var("key"), branch(and_(compare("gt",length(var("retained_voice")),const(0)),compare("in",var("key"),var("retained_identity_keys"))),
            get(var("retained_voice"),"/source/identityObject"),branch(and_(compare("gt",length(var("retained_voice")),const(0)),compare("in",var("key"),var("vocal_fit_keys"))),
                {"op":"identity","namespace":var("target_namespace"),"seed":record(seed=get(inputs,"/seed"),key=var("key"),retainedRevision=get(var("retained_voice"),"/source/revision"),
                    fit={"op":"digest","domain":"native-vocal-fit-identity","value":get(at(var("fit_catalog"),const("character.vocalIdentity")),"/value")}),"stream":"E09-enriched-vocal-mechanism"},
                branch(compare("in", var("key"), keys(var("known"))), at(var("known"), var("key")), identity))))),
        ("ids", merge(var("ids"), record(**{"$profile":var("profile_id")}))),
        ("owned", require(all_({"op": "entries", "value": var("ids")}, "pair", compare("eq", {"op": "text.slice", "value": at(var("pair"), const(1)), "start": const(0), "end": const(37)},
            concat(var("target_namespace"), const(":")))), const(True), "independent-target-semantic-authority")),
        ("mechanisms", map_(get(proposal, "/mechanisms"), "row", call("closure.mechanism", var("row"), var("ids"), var("target_namespace"), get(inputs, "/seed"), get(inputs, "/revision"), const(False)))),
        ("asset_names", {"op": "unique", "value": call("closure.assets", proposal)}),
        ("assets", map_(var("asset_names"), "asset", call("closure.asset", var("asset"), get(inputs, "/revision")))),
        ("media_names", {"op":"unique", "value":call("closure.native-resources", proposal)}),
        ("assets", concat(var("assets"), map_(var("media_names"), "name", call("closure.native-resource", var("name"))))),
        ("objects", concat(rows["objects"], map_(var("mechanisms"), "item", get(var("item"), "/program")),
            flat(map_(var("fit_resources"),"item",get(var("item"),"/records"))))),
        ("assertions", rows["assertions"]), ("relations", rows["relations"]),
        ("operations", call("closure.bind-value", get(proposal, "/operations"), var("ids"))),
        ("content", call("closure.bind-value", get(proposal, "/content"), var("ids"))),
        ("data", call("closure.bind-value", get(proposal, "/data"), var("ids"))),
        *([("data",branch(compare("gt",length(var("metric_illustrations")),const(0)),
            merge(var("data"),record(character=merge(get(var("data"),"/character",{}),record(features=merge(
                get(var("data"),"/character/features",{}),object_(
                    flat(map_(metric_illustrations,"measured_element",map_(element_links(element_item),"measured_element_link",
                        record(key=element_link_key(element_item,element_link),label=get(element_link,"/name"),
                            position=get(element_link,"/worldPosition"),frame=get(element_item,"/native/frame"),
                            evidence=array(get(element_item,"/evidenceRoot"),get(element_item,"/illustration/originalEvidenceRoot")))))),
                    "registered_feature",at(var("ids"),get(var("registered_feature"),"/key")),
                    record(role=const("independent-equipment-feature"),name=get(var("registered_feature"),"/label"),
                        native=record(position=get(var("registered_feature"),"/position"),frame=get(var("registered_feature"),"/frame"),units=const("m")),
                        evidence=get(var("registered_feature"),"/evidence")))))))),var("data")))] if derivative=="K01" else []),
        *([("objects",call("plate.materialize",var("objects"),var("content"),var("data"),
            flat(map_(get(inputs,"/evidence"),"source",concat(array(get(var("source"),"/root")),
                get(var("source"),"/provenance/sources",[])))),get(inputs,"/evidence")))] if derivative=="K01" else []),
        ("fit_uncertainty",get(var("reconstruction"),"/uncertainty",[])),
        ("data",merge(var("data"),branch(compare("gt",length(var("reconstruction")),const(0)),record(knowledgeReconstruction=record(
            state=get(var("reconstruction"),"/state"),sourceRevision=get(inputs,"/revision"),evidence=get(var("reconstruction"),"/evidence"),
            uncertainty=var("fit_uncertainty"),sourceScopes=object_(keys(var("fit_catalog")),"name",var("name"),get(at(var("fit_catalog"),var("name")),"/sourceScope")),
            independentlyAccepted=const(False))),const({})))),
        *([("character",branch(or_(compare("gt",length(var("reconstruction")),const(0)),compare("gt",length(var("retained_voice")),const(0))),call("closure.character-voice",var("objects"),var("content"),var("operations"),
            var("data"),var("fit_catalog"),get(proposal,"/mechanisms"),var("ids"),var("retained_voice")),record(objects=var("objects"),content=var("content"),operations=var("operations"),data=var("data"),uncertainty=const([])))),
            ("objects",get(var("character"),"/objects")),("content",get(var("character"),"/content")),("operations",get(var("character"),"/operations")),
            ("data",get(var("character"),"/data")),("fit_uncertainty",concat(var("fit_uncertainty"),get(var("character"),"/uncertainty")))] if derivative == "K01" else []),
        ("data", merge(var("data"),record(constructionIdentityMap=var("ids")),
            branch(compare("eq",get(inputs,"/objective/collectionSource",None),const(None)),const({}),
                record(collectionSource=get(inputs,"/objective/collectionSource"))))),
        *study_rows,
        *enrollment_terms(inputs),
        *([("direct_references",call("closure.direct-references")),
            ("objects",concat(var("objects"),flat(map_(var("direct_references"),"source",get(var("source"),"/records"))))),
            ("data",merge(var("data"),record(referenceCustody=map_(var("direct_references"),"source",
                record(source=get(var("source"),"/source"),resource=get(var("source"),"/resource"),
                    reference=get(var("source"),"/reference"),independentlyAccepted=const(False))))))] if direct_references else []),
        ("profile_record", record(id=var("profile_id"), kind=const("Object"), type=const("asterion:profile"), payload=record(content=var("content"), data=var("data"), operations=var("operations")))),
        ("objects", concat(var("objects"), array(var("profile_record")))),
        ("mechanism_rows", map_(var("mechanisms"), "item", get(var("item"), "/mechanism"))),
        ("exports", merge(call("closure.bind-value", get(proposal, "/exports"), var("ids")),var("fit_export"))),
        *([("vocal_export",get(var("operations"),"/character.voice",None)),
            ("vocal_export_scope",require(branch(compare("eq",var("vocal_export"),const(None)),
                {"op":"not","value":compare("in",const("character.voice"),keys(var("exports")))},
                branch(compare("in",const("character.voice"),keys(var("exports"))),compare("eq",get(var("exports"),"/character.voice/object"),var("vocal_export")),const(True))),
                const(True),"actual-Character-vocal-export-binding")),
            ("exports",branch(compare("eq",var("vocal_export"),get(var("retained_voice"),"/publicOperation",None)),
                object_({"op":"filter","value":{"op":"entries","value":var("exports")},"itemName":"pair","body":compare("ne",at(var("pair"),const(0)),const("character.voice"))},
                    "pair",at(var("pair"),const(0)),at(var("pair"),const(1))),var("exports"))),
            ("exports",merge(var("exports"),branch(and_(compare("gt",length(var("reconstruction")),const(0)),compare("ne",var("vocal_export"),const(None)),
                compare("ne",var("vocal_export"),get(var("retained_voice"),"/publicOperation",None))),
                record(**{"character.voice":record(object=var("vocal_export"),contract=get(at(var("fit_catalog"),const("character.vocalIdentity")),"/contract"),
                    policy=branch(compare("ne",get(var("retained_voice"),"/publicOperation",None),const(None)),get(var("retained_voice"),"/exports/character.voice/policy"),get(inputs,"/objective/export_policy")),
                    closureRoots=array(record(table=const("mechanisms"),id=var("vocal_export"))))}),const({}))))] if derivative == "K01" else []),
        *([("exports",merge(var("exports"),branch(var("metric_fit_available"),
            record(**{METRIC_OPERATION:record(object=at(var("ids"),var("metric_fit_role")),
                contract=const(metric_reconstruction_contract()),policy=get(inputs,"/objective/export_policy"),
                closureRoots=array(record(table=const("mechanisms"),id=at(var("ids"),var("metric_fit_role")))))}),const({}))))]
            if derivative=="K01" else []),
        *([("exports",merge(var("exports"),branch(var("creator_clinical_available"),
            record(**{GENESIS_CLINICAL_READ:record(object=at(var("ids"),const(clinical_reader)),
                contract=const(creator_clinical_contract()),policy=get(inputs,"/objective/export_policy"),
                closureRoots=array(record(table=const("mechanisms"),id=at(var("ids"),const(clinical_reader))),
                    record(table=const("objects"),id=var("profile_id")),
                    record(table=const("objects"),id=at(var("ids"),const(clinical_key))),
                    record(table=const("objects"),id=at(var("ids"),const(preview_key))))),
                GENESIS_CLINICAL_OBSERVE:record(object=at(var("ids"),const(clinical_registrar)),
                    contract=const(creator_clinical_registration_contract()),policy=get(inputs,"/objective/export_policy"),
                    closureRoots=array(record(table=const("mechanisms"),id=at(var("ids"),const(clinical_registrar))),
                        record(table=const("objects"),id=var("profile_id")),
                        record(table=const("objects"),id=at(var("ids"),const(clinical_key))),
                        record(table=const("objects"),id=at(var("ids"),const(preview_key)))))}),const({}))))]
            if derivative=="K01" else []),
        *([("exports",merge(var("exports"),branch(var("metric_frozen_bound"),
            record(**{METRIC_FROZEN_OPERATION:record(object=at(var("ids"),var("metric_frozen_read_role")),contract=const(metric_frozen_contract()),
                policy=get(inputs,"/objective/export_policy"),
                closureRoots=array(record(table=const("mechanisms"),id=at(var("ids"),var("metric_frozen_read_role"))),
                    record(table=const("mechanisms"),id=at(var("ids"),var("metric_fit_role"))),
                    record(table=const("objects"),id=var("profile_id"))))}),const({}))))]
            if derivative=="K01" else []),
        *([("exports",merge(var("exports"),branch(var("metric_frozen_view_bound"),
            record(**{METRIC_FROZEN_DIFFUSE_EXPORT:record(object=at(var("ids"),var("metric_frozen_view_role")),
                contract=const(character_diffuse_view_contract()),policy=get(inputs,"/objective/export_policy"),
                closureRoots=array(record(table=const("mechanisms"),id=at(var("ids"),var("metric_frozen_view_role"))),
                    record(table=const("mechanisms"),id=at(var("ids"),var("metric_fit_role"))),
                    record(table=const("objects"),id=var("profile_id"))))}),const({}))))]
            if derivative=="K01" else []),
        *([("exports",merge(var("exports"),branch(var("metric_scene_bound"),
            record(**{METRIC_SCENE_OPERATION:record(object=at(var("ids"),var("metric_scene_read_role")),contract=const(metric_scene_contract()),
                policy=get(inputs,"/objective/export_policy"),
                closureRoots=array(record(table=const("mechanisms"),id=at(var("ids"),var("metric_scene_read_role"))),
                    record(table=const("objects"),id=var("profile_id")),
                    record(table=const("objects"),id=at(var("ids"),var("metric_scene_role")))))}),const({}))))]
            if derivative=="K01" else []),
        *([("exports",merge(var("exports"),branch(var("metric_elements_available"),
            record(**{MEASURED_ELEMENT_OPERATION:_measured_element_export(inputs,element_contract())}),const({}))))]
            if derivative=="K01" else []),
        *standalone_exports,
        *([("exports",merge(var("exports"),branch(compare("gt",length(var("finite_motion_systems")),const(0)),
            require({"op":"not","value":compare("in",const(FINITE_MOTION_OPERATION),keys(var("exports")))},
                record(**{FINITE_MOTION_OPERATION:record(object=at(var("ids"),const(FINITE_MOTION_ROLE)),
                    contract=const(finite_motion_contract()),policy=get(inputs,"/objective/export_policy"),
                    closureRoots=array(record(table=const("mechanisms"),id=at(var("ids"),const(FINITE_MOTION_ROLE)))))}),
            "native finite Motion stable export must not shadow an existing authority"),const({}))))]
            if derivative=="K06" else []),
        *([("exports",merge(var("exports"),branch(var("variation_enabled"),
            require({"op":"not","value":compare("in",const(VARIATION_OPERATION),keys(var("exports")))},
                record(**{VARIATION_OPERATION:record(object=at(var("ids"),const(VARIATION_ROLE)),
                    contract=const(variation_contract()),policy=get(inputs,"/objective/export_policy"),
                    closureRoots=array(record(table=const("mechanisms"),id=at(var("ids"),const(VARIATION_ROLE))),
                        record(table=const("objects"),id=var("profile_id"))))}),
                "permitted Motion variation must preserve its owning profile"),const({}))))]
            if derivative=="K06" else []),
        ("resolver", require(
            all_(const(ordinary_operations), "action", compare("in",var("action"),keys(var("exports"))))
                if standalone else (const(derivative == "K07") if derivative == "K07" else compare("in", const("asterion.request.resolve"), keys(var("exports")))),
            const(True), "actual-ordinary-typed-image-actions" if standalone else "actual-human-request-resolver-closure")),
        ("exports", merge(var("exports"), record(**{"asterion.profile": record(object=var("profile_id"), contract=get(inputs, "/objective/profile_contract"),
            policy=get(inputs, "/objective/export_policy"), closureRoots=concat(array(record(table=const("objects"), id=var("profile_id"))),
                map_(var("mechanism_rows"), "mechanism", record(table=const("mechanisms"), id=get(var("mechanism"), "/id"))),
                *([flat(map_(var("direct_references"),"source",array(
                    record(table=const("objects"),id=get(var("source"),"/resource")),
                    record(table=const("objects"),id=get(var("source"),"/reference")))))] if direct_references else [])))}))),
        ("records", record(**{name: object_(var("mechanism_rows") if name == "mechanisms" else var(name), "row", get(var("row"), "/id"), var("row")) for name in groups})),
    ]
    constructed = record(portableClosure=const(True), namespace=var("target_namespace"), derivative=const(derivative), records=var("records"), content=var("content"), data=var("data"),
        operations=var("operations"), profile_id=var("profile_id"), identities=var("ids"), exports=var("exports"),
        chunks=concat(map_(var("mechanisms"), "mechanism", get(var("mechanism"), "/chunk")),map_(var("fit_resources"),"item",get(var("item"),"/chunk")),
            map_(local_studies,"study",get(var("study"),"/chunk"))),
        ownedRoots=concat(map_(var("mechanisms"), "mechanism", get(var("mechanism"), "/ownedRoot")),
            flat(map_(var("assets"), "asset", map_(get(var("asset"), "/descriptor/chunks"), "chunk", get(var("chunk"), "/chunk")))),
            map_(var("fit_resources"),"item",get(var("item"),"/ownedRoot")),get(var("retained_voice"),"/closureRoots",[]),
            map_(local_studies,"study",get(var("study"),"/ownedRoot")),
            *([flat(map_(var("direct_references"),"source",get(var("source"),"/roots")))] if direct_references else [])),
        assetTransfers=var("assets"), uncertainty=concat(get(proposal, "/uncertainty"),var("fit_uncertainty")), evidence=get(inputs, "/evidence"),
        discovery=get(proposal, "/discovery"), construction=record(proposal=proposal, provider=const(namespace), sourceRevision=get(inputs, "/revision"), seed=get(inputs, "/seed"),
            **({"trainingPair":record(schema=const("asterion.creator-construction-pair/1"),
                context=var("captured_context"), tree=get(var("choice"),"/value"))}
                if plan.get("direct_context_projection") and not standalone else {}),
            retainedVocalKnowledge=var("retained_voice"),
            inducedMechanisms=map_({"op":"filter","value":var("mechanisms"),"itemName":"item",
                "body":compare("eq",get(var("item"),"/program/payload/induction/schema",None),const("asterion.induced-mechanism/1"))},
                "item",record(mechanism=get(var("item"),"/mechanism/id"),program=get(var("item"),"/program/id"),
                    witness=get(var("item"),"/program/payload/induction"))),
            reconstruction=record(fittedKnowledge=var("fit_catalog"),uses=map_(var("fit_uses"),"use",record(
                mechanism=at(var("ids"),get(var("use"),"/key")),fits=get(var("use"),"/fits"))),
                resourceUses=map_(var("used_fit_resources"),"name",record(name=var("name"),object=call("closure.fit-resource-id",var("name"),const("asset")))),
                sourceRevision=get(inputs,"/revision"),independentlyAccepted=const(False))),
        acceptance=const("requires-private-materialization-and-independent-evaluation"))
    return {"schema": "asterion.program/1", "numericPolicy": "strict-reference-v1", "functions": functions,
            "body": bind(values, record(nativeCandidate=constructed, derivative=const(derivative), sourceRevision=get(inputs, "/revision"),
                state=const("unaccepted-native-closure"), canonicalWrite=const(False), acquisitionPerformed=const(False)))}
