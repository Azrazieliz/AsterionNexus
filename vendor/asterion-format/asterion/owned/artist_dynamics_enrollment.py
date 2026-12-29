"""Co-enroll the ordinary K05 recording-dynamics law *inside* the compiler.

The decoder proposes the Artist and ordinary resolver. Acoustics, fit/holdout
rosters, editable field contracts, catalog additions and owned operations
below come exclusively from the independently measured native source report.
No vocal identity/sample or musical sequence is synthesized by this lowering.
"""
from .resolver_native import const, var, record, array, get, at, map_, filter_, concat, merge, compare, branch, require, bind, unique
from .production_native import length
from .construction_native import and_, kind_is
from ..knowledge_providers import (ordinary_contract, measured_knowledge_evolution_program,
    measured_knowledge_evolution_contract, measured_knowledge_evolution_declaration)

METRICS = ("quietRelativeRms", "medianRelativeRms", "strongRelativeRms")
FIELD_PREFIX = "artist-acoustic/"
POLICY = "asterion.k05-independent-recording-dynamics/1"
STATE = "asterion.k05-owned-recording-dynamics/1"
ACCESSOR = "artist.acoustic-dynamics"
ACCESSOR_ROLE = "$compiler-owned-artist-acoustics-read"
RECONCILE_ROLE = "$compiler-owned-artist-acoustics-reconcile"
CATALOG_ROLE = "$compiler-owned-artist-acoustics-catalog"
MEASURED_ROLE = "$compiler-owned-artist-acoustics-fit"
MEASURED_OPERATION = "knowledge.evolve.measured-domain"
ALTERNATE_RECONCILE = "knowledge.reconcile.artist-acoustics"
# The native value grammar requires representable array maxima. Use the
# Android/neutral container's signed 32-bit array extent rather than a
# demonstration/training population ceiling. Actual resource grants govern.
ARRAY_EXTENT = (1 << 31) - 1


def keys(value):
    return {"op": "keys", "value": value}


def object_(rows, name, key, value):
    return {"op": "object", "entries": map_(rows, name, array(key, value))}


def obj(properties, required=None):
    return {"type": "object", "properties": properties,
            "required": list(properties) if required is None else required, "additionalProperties": False}


def seq(items, lower=0):
    return {"type": "array", "items": items, "minItems": lower, "maxItems": ARRAY_EXTENT}


def field_schema():
    sha = {"type": "string", "minLength": 64, "maxLength": 64}
    text = {"type": "string", "minLength": 1, "maxLength": ARRAY_EXTENT}
    relative = {"type": "number", "minimum": 0, "maximum": 1}
    measure = obj({"id": sha, "work": sha, "sourceSha256": sha,
                   "sourceRoots": seq(sha, 1), "teachingRoots": seq(sha, 1),
                   "value": relative, "recording": text, "recordingWork": sha})
    control_properties = {"heldOriginal": sha, "observed": relative,
                          "before": relative, "after": relative,
                          "artistIdentity": sha, "recording": text, "recordingWork": sha,
                          "fitExcludedHoldout": {"const": True}, "independentlyAccepted": {"const": False},
                          "initialReferenceComparison": {"type": "boolean"}}
    control = obj(control_properties, [k for k in control_properties if k != "initialReferenceComparison"])
    return obj({"estimate": relative, "measurements": seq(measure, 2),
                "independentOriginalComparisons": seq(control, 1)})


def digest(domain, value):
    return {"op": "digest", "domain": domain, "value": value}


def program(body):
    return {"schema": "asterion.program/1", "numericPolicy": "strict-reference-v1", "functions": {}, "body": body}


def accessor_program():
    # Resolve exact current file-owned profile state, not the creation
    # report or a host-supplied estimate. Self-revision binding is native.
    query = {"op": "native.query", "request": record(operation=const("get"), kind=const("objects"),
        id=const({"nativeRef": "$profile"}), revision=const("self"),
        pointer=const("/payload/data/artist/acousticDynamics"), limit=const(1))}
    state = var("state")
    metrics = map_(const(list(METRICS)), "metric", bind([("entry", at(state, var("metric")))],
        record(metric=var("metric"), estimate=get(var("entry"), "/estimate"),
               sourceMeasurements=length(get(var("entry"), "/measurements")),
               retainedControls=length(get(var("entry"), "/independentOriginalComparisons")))))
    return program(bind([("read", query),
        ("row", at(require(and_(compare("eq", get(var("read"), "/complete"), const(True)),
            compare("eq", length(get(var("read"), "/records")), const(1))), get(var("read"), "/records"),
            "exact-owned-artist-acoustics-read"), const(0))),
        ("state", get(var("row"), "/value"))],
        require(compare("eq", get(state, "/schema"), const(STATE)),
            record(dynamics=record(schema=const(STATE), artistIdentity=get(state, "/identity"), metrics=metrics,
                scope=const("relative-rms-original-level-aggregate"), independentlyAccepted=const(False))),
            "retained-artist-acoustic-dynamics-law")))


def reconcile_program(strict):
    return program({"op": "knowledge.reconcile-artist-acoustics",
        "before": {"op": "input", "path": "/before"},
        "candidate": {"op": "input", "path": "/candidate"},
        "profile": const({"nativeRef": "$profile"}), "namespace": const({"nativeOwner": True}),
        "strict": strict})


def enrollment_setup():
    proposal = var("proposal")
    input_ = {"op": "input", "path": ""}
    report = var("artistDynamicsReport")
    enrollment = var("artistDynamicsEnrollment")
    artist = get(proposal, "/data/artist", {})
    fields = get(artist, "/editableFields", {})
    authority = var("target_namespace")
    has_reconcile = var("artistExistingReconcile")
    reconciliation = branch(has_reconcile, const(["knowledge.reconcile", ALTERNATE_RECONCILE]), const(["knowledge.reconcile"]))
    operation_name = branch(has_reconcile, const(ALTERNATE_RECONCILE), const("knowledge.reconcile"))
    handler = var("artistAcousticReconcileName")
    measured_program = measured_knowledge_evolution_program("K05", {"nativeRef": "$profile"})
    measured_contract = measured_knowledge_evolution_contract()
    measured_declaration = measured_knowledge_evolution_declaration("K05")
    has_measured = var("artistExistingMeasuredDomain")
    existing_measured = get(get(proposal, "/operations", {}), "/" + MEASURED_OPERATION, None)
    existing_measured_export = get(get(proposal, "/exports", {}), "/" + MEASURED_OPERATION, {})
    exact_measured = filter_(get(proposal, "/mechanisms"), "mechanism", and_(
        compare("eq", record(nativeRef=get(var("mechanism"), "/key")), existing_measured),
        compare("eq", get(existing_measured_export, "/object", None), existing_measured),
        compare("eq", get(var("mechanism"), "/kernel"), const("native.program")),
        compare("eq", get(var("mechanism"), "/program"), const(measured_program)),
        compare("eq", get(var("mechanism"), "/contract"), const(measured_contract)),
        compare("eq", get(existing_measured_export, "/contract", None), const(measured_contract))))
    all_catalogs = filter_(get(proposal, "/objects"), "catalog",
        compare("eq", get(var("catalog"), "/type"), const("owned:request-catalog")))
    resolver_export = get(get(proposal, "/exports", {}), "/asterion.request.resolve", {})
    catalog_rows = all_catalogs
    catalog = var("artistAcousticCatalog")
    existing_catalog = var("artistAcousticExistingCatalog")
    catalog_payload = get(catalog, "/payload", {})
    existing_catalog_fields = get(catalog_payload, "/editable_fields", {})
    field_contract = field_schema()
    field_ids = [FIELD_PREFIX + metric for metric in METRICS]

    def native_field(metric):
        return record(authority=authority, pointer=const("/acousticDynamics/" + metric),
            label=const("Observed recording dynamics: " + metric), unit=const("relative-rms"),
            schema=const(field_contract), effects=const(["candidate.write"]), reconciliation=reconciliation,
            evidence=get(report, "/fitSources"), preconditions=const([]),
            measurementLearning=const({"kind": "artist-acoustics", "units": "relative-rms",
                "reportPointer": "/artistReferenceDynamics/" + metric,
                "independentRecordingPolicy": POLICY}))

    def catalog_field(metric):
        return merge(native_field(metric), record(kind=const("objects"), id=const({"nativeRef": "$profile"}),
            pointer=const("/payload/data/artist/acousticDynamics/" + metric)))

    def state_field(metric, index):
        source = var("fitRecording")
        root = get(source, "/source")
        work = digest("knowledge-study-source-work/1", array(root))
        witness = var("heldRecording")
        estimate = get(at(get(report, "/metrics"), const(index)), "/fitMedian")
        def recording_work(row):
            return digest("knowledge-artist-recording-work/1", array(get(enrollment, "/artistIdentity"), get(row, "/recording")))
        measurement = record(id=digest("knowledge-observed-measurement/1", array(authority, const(FIELD_PREFIX + metric),
            const("artist-acoustics"), const("relative-rms"), root, work, const("/artistReferenceDynamics/" + metric))),
            work=work, sourceSha256=root, sourceRoots=array(root), teachingRoots=array(root),
            value=at(get(source, "/relativeRms"), const(index)), recording=get(source, "/recording"),
            recordingWork=recording_work(source))
        initial_control = bind([("heldRecording", get(enrollment, "/heldMeasurement"))],
            record(heldOriginal=get(witness, "/source"), observed=at(get(witness, "/relativeRms"), const(index)),
                before=estimate, after=estimate, artistIdentity=get(enrollment, "/artistIdentity"),
                recording=get(witness, "/recording"), recordingWork=recording_work(witness),
                fitExcludedHoldout=const(True), independentlyAccepted=const(False), initialReferenceComparison=const(True)))
        return record(estimate=estimate, measurements=map_(get(enrollment, "/fitMeasurements"), "fitRecording", measurement),
            independentOriginalComparisons=array(initial_control))

    new_fields = record(**{FIELD_PREFIX + metric: native_field(metric) for metric in METRICS})
    new_catalog_fields = record(**{FIELD_PREFIX + metric: catalog_field(metric) for metric in METRICS})
    acoustic_state = record(schema=const(STATE), identity=get(enrollment, "/artistIdentity"),
        sourceRoster=record(fit=get(enrollment, "/fitMeasurements"), held=get(enrollment, "/heldMeasurement")),
        scope=const("relative-rms-original-level-aggregate"), independentlyAccepted=const(False),
        **{metric: state_field(metric, index) for index, metric in enumerate(METRICS)})

    reconcile_contract = ordinary_contract("knowledge", "reconcile", ["before", "candidate", "affected"],
        ["complete", "valid", "candidate", "witnesses", "constructionAuthority", "scope"])
    accessor_contract = ordinary_contract("artist", "acoustic-dynamics", [], ["dynamics"])
    new_reconcile = record(key=const(RECONCILE_ROLE), kernel=const("native.program"), mode=const("deterministic"),
        program=branch(has_reconcile, const(reconcile_program(False)), const(reconcile_program(True))), contract=const(reconcile_contract))
    new_read = record(key=const(ACCESSOR_ROLE), kernel=const("native.program"), mode=const("deterministic"),
        program=const(accessor_program()), contract=const(accessor_contract))
    new_measured = record(key=const(MEASURED_ROLE), kernel=const("native.program"), mode=const("deterministic"),
        program=const(measured_program), contract=const(measured_contract))
    def export(role, contract):
        return record(object=const({"nativeRef": role}), contract=const(contract),
            policy=get(input_, "/objective/export_policy"),
            closureRoots=array(record(table=const("mechanisms"), id=const({"nativeRef": role})),
                record(table=const("objects"), id=const({"nativeRef": "$profile"}))))

    # The catalog object is already the actual resolver's declared closure
    # root; preserve its original record, query and edit roles. Only the
    # compiler-created acoustic field contracts become additional entries.
    catalog_records=get(catalog_payload,"/records",{})
    catalog_objects=get(catalog_records,"/objects",[])
    profile_catalog_row=record(id=const({"nativeRef":"$profile"}),type=const("asterion:profile"),queryable=const(True))
    profile_catalog_present=compare("gt",length(filter_(catalog_objects,"row",
        compare("eq",get(var("row"),"/id"),const({"nativeRef":"$profile"})))),const(0))
    new_catalog = merge(catalog, record(payload=merge(catalog_payload, record(
        records=merge(catalog_records,record(objects=branch(profile_catalog_present,catalog_objects,
            concat(catalog_objects,array(profile_catalog_row))))),
        editable_fields=merge(existing_catalog_fields, new_catalog_fields),
        permitted_effects=unique(concat(get(catalog_payload, "/permitted_effects", []), const(["candidate.write"]))),
        query_pointers=unique(concat(get(catalog_payload, "/query_pointers", []),
            const(["/payload/data/artist/acousticDynamics"] + ["/payload/data/artist/acousticDynamics/" + m for m in METRICS])))))))
    new_people = merge(artist, record(acousticDynamics=acoustic_state, editableFields=merge(fields, new_fields),
        evolutionOperations=merge(get(artist,"/evolutionOperations",{}),
            record(**{"measured-domain":const(measured_declaration)}))))
    resolver_catalog_root=record(table=const("objects"),id=record(nativeRef=get(catalog,"/key")))
    bind_catalog=record(**{"asterion.request.resolve":merge(resolver_export,
        record(closureRoots=unique(concat(get(resolver_export,"/closureRoots",[]),array(resolver_catalog_root)))))})
    update = merge(proposal, record(
        mechanisms=concat(get(proposal, "/mechanisms"), array(new_reconcile, new_read),
            branch(has_measured,const([]),array(new_measured))),
        objects=branch(existing_catalog,
            map_(get(proposal, "/objects"), "row", branch(compare("eq", get(var("row"), "/key"), get(catalog, "/key")), new_catalog, var("row"))),
            concat(get(proposal, "/objects"), array(new_catalog))),
        operations=merge(get(proposal, "/operations"), object_(array(handler, const(ACCESSOR)), "name", var("name"),
            branch(compare("eq", var("name"), handler), const({"nativeRef": RECONCILE_ROLE}), const({"nativeRef": ACCESSOR_ROLE}))),
            branch(has_measured,const({}),record(**{MEASURED_OPERATION:const({"nativeRef":MEASURED_ROLE})}))),
        exports=merge(get(proposal, "/exports"), object_(array(handler, const(ACCESSOR)), "name", var("name"),
            branch(compare("eq", var("name"), handler), export(RECONCILE_ROLE, reconcile_contract), export(ACCESSOR_ROLE, accessor_contract))),
            branch(has_measured,const({}),record(**{MEASURED_OPERATION:export(MEASURED_ROLE,measured_contract)})),bind_catalog),
        data=merge(get(proposal, "/data"), record(artist=new_people))))
    def absent(value, name):
        return {"op": "not", "value": compare("in", const(name), keys(value))}
    compatible = and_(
        compare("eq", get(enrollment, "/schema", None), const("asterion.creator-artist-ordinary-acoustic-enrollment/1")),
        compare("eq", get(enrollment, "/independentlyAccepted", True), const(False)),
        compare("eq", get(enrollment, "/fitExcludedHoldout", False), const(True)),
        compare("eq", get(enrollment, "/artistIdentity", None), get(input_, "/objective/goals/selectedIdentity", None)),
        kind_is(resolver_export,"object"),
        compare("in",const("asterion.request.resolve"),keys(get(proposal,"/exports",{}))),
        {"op":"or","items":[and_(compare("eq",length(all_catalogs),const(1)),existing_catalog),
            compare("eq",length(all_catalogs),const(0))]},
        absent(artist, "acousticDynamics"),
        *[absent(fields, field) for field in field_ids],
        *[absent(existing_catalog_fields, field) for field in field_ids],
        absent(get(proposal, "/exports", {}), ACCESSOR),
        absent(get(proposal, "/operations", {}), ACCESSOR),
        branch(has_measured,compare("eq",length(exact_measured),const(1)),
            absent(get(proposal,"/exports",{}),MEASURED_OPERATION)),
        absent(get(proposal, "/exports", {}), ALTERNATE_RECONCILE),
        absent(get(proposal, "/operations", {}), ALTERNATE_RECONCILE),
        compare("eq", compare("in", const("knowledge.reconcile"), keys(get(proposal, "/operations", {}))),
            compare("in", const("knowledge.reconcile"), keys(get(proposal, "/exports", {})))),
        compare("eq", length(filter_(concat(get(proposal,"/mechanisms"),get(proposal,"/objects")), "row",
            compare("in", get(var("row"), "/key"), const([RECONCILE_ROLE, ACCESSOR_ROLE, CATALOG_ROLE, MEASURED_ROLE])))), const(0)))
    # If the existing human resolver has no request-catalog object, attach
    # exactly one compiler-produced typed catalog to its existing closure.
    # This is the actual authority consumed by direct measured evolution;
    # it does not invent a replacement language model or conversational
    # edits to measurement-only fields. Ambiguous existing catalogs abstain.
    empty_catalog = record(key=const(CATALOG_ROLE),type=const("owned:request-catalog"),payload=record(
        namespace=authority,records=record(objects=array(record(id=const({"nativeRef":"$profile"}),
            type=const("asterion:profile"),queryable=const(True))),assertions=const([]),relations=const([]),mechanisms=const([])),
        query_pointers=const(["/payload/data/artist/acousticDynamics"]),traversal_roles=const([]),
        editable_fields=const({}),creative_operations=const({}),protected=const({}),canonical_maintenance=const(False),
        query_limit=const(256),max_query_depth=const(16),max_patch_changes=const(64),permitted_effects=const([]),retention=const("local")))
    return [
        ("artistDynamicsReport", get(var("captured_context"), "/task/artistDynamicsSynthesis", {})),
        ("artistDynamicsEnrollment", get(report, "/recordingFitEvidence", {})),
        ("artistAcousticExistingCatalog",compare("eq",length(catalog_rows),const(1))),
        ("artistAcousticCatalog", branch(existing_catalog, at(catalog_rows, const(0)), empty_catalog)),
        ("artistExistingMeasuredDomain",compare("in",const(MEASURED_OPERATION),keys(get(proposal,"/operations",{})))),
        ("artistExistingReconcile", compare("in", const("knowledge.reconcile"), keys(get(proposal, "/exports", {})))),
        ("artistAcousticReconcileName", operation_name),
        ("proposal", branch(compatible, update, proposal)),
    ]
