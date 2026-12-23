"""Future source contract checks for independently signed direct E03 reuse."""
from asterion.owned.spatial_retained_scene_native import source_functions,slot


def walk(term):
    if isinstance(term,dict):
        yield term
        for x in term.values():
            yield from walk(x)
    elif isinstance(term,list):
        for x in term:
            yield from walk(x)


def test_retained_scene_receiver_reads_real_verified_editable_construction_and_checks_live_grant():
    functions=source_functions()
    read=list(walk(functions["retained-scene.read"]["body"]))
    renew=list(walk(functions["retained-scene.renew"]["body"]))
    field=list(walk(functions["retained-scene.field"]["body"]))
    offer=list(walk(functions["retained-scene.verify-offer"]["body"]))
    assert slot()["requiresQuery"] and slot()["nativeRetainedSceneChoice"]
    assert any(row.get("op")=="native.invoke" and "expectedProfile" in row["request"]["args"][1]["fields"] for row in offer)
    actual_read_fields={row["value"] for row in read if row.get("op")=="const" and isinstance(row.get("value"),str)}
    assert {"/type","/payload/asset","/payload/exportVerification/state","/payload/surfaceProducer"}<=actual_read_fields
    assert any(row.get("op")=="native.query" for row in field)
    assert any(row.get("path")=="/present" for row in field)
    assert any(row.get("path")=="/value" for row in field)
    assert any(row.get("name")=="retained-scene.verify-offer" for row in renew)
    assert any(row.get("name")=="retained-scene.field" for row in renew)
    assert any(row.get("path")=="/grantEvidenceDigest" for row in renew)
    assert any(row.get("value")=="/payload/exportVerification/state" for row in renew)
    assert "/payload/resource" not in actual_read_fields


def test_future_ordinary_spatial_animation_reads_signed_3d_scene_under_actual_clip():
    """Requires a saved nonstatic E03→E04 qualification cohort and real file authorities."""
    from copy import deepcopy
    from fractions import Fraction
    import json
    import os
    from pathlib import Path
    import shutil
    import tempfile

    from asterion.native_host import NativeLibrary
    from asterion.owned.contracts import Budget,OwnedFault
    from asterion.owned.conformance import rational
    from asterion.owned.conventional_observation import observe_outputs
    from asterion.owned.experiment_authority import ExperimentCapability
    from asterion.owned.native_experiments import ExperimentFile,ExperimentGrant,NativeExperimentSession

    path=os.environ.get("ASTERION_WP04_DIRECT_SAVED_3D_CASE")
    if not path:
        raise OwnedFault("unacquired_acceptance_case","Enroll independently an actual saved E03 scene, signed E04 consumer lease, and nonstatic rigged production case.")
    case=json.loads(Path(path).read_text(encoding="utf-8"))
    grants=frozenset(case["phaseGrants"])
    assert case["schema"]=="asterion.wp04.direct-saved-3d-e04-cohort/2"
    assert {"product_execution","independent_evaluation","private_fixture_construction"}<=grants
    source,receiver,evaluator=(case["files"][name] for name in ("geometry","animation","evaluator"))
    assert set(case["files"])=={"geometry","animation","evaluator"}
    assert len({source["namespace"],receiver["namespace"],evaluator["namespace"]})==3
    assert evaluator["profile"] not in ("E03","E04")
    assert receiver["options"].get("edit") is True and not receiver["options"].get("dependencies")
    reader=case["independentAPNG"]
    assert set(reader)=={"maximumBytes","maximumFrames","maximumPixels"}
    source_id=case["selectedConstruction"]
    denied_id=case["unauthorizedConstruction"]
    catalogue=case["selectedCatalogueObject"]
    assert len({source_id,denied_id,catalogue})==3
    assert all(value.startswith(source["namespace"]+":") for value in (source_id,denied_id,catalogue))
    budget=Budget(**case["observationBudget"])
    library=NativeLibrary(case["nativeLibrary"])
    def pin(file):
        return {key:file[key] for key in ("namespace","revision")}
    def ref(step,pointer):
        return {"observedStep":step,"pointer":pointer}
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-e03-to-e04-") as location:
        root=Path(location)
        private=root/"receiver.asterion"
        shutil.copyfile(receiver["path"],private)
        journal=root/"independent-style";journal.mkdir(mode=0o700)
        conformance=case["conformance"]
        assert set(conformance)=={"suite","signingKeyFile","maximumCases","maximumRecordBytes","maximumInvocationWork"}
        assert all(type(conformance[k]) is int and conformance[k]>0 for k in (
            "maximumCases","maximumRecordBytes","maximumInvocationWork"))
        capabilities={"real-scene-conformance":ExperimentCapability("nativeConformance","evaluate",{
            "/journal":str(journal),"/evaluator/namespace":evaluator["namespace"],"/evaluator/revision":evaluator["revision"],
            "/evaluator/signingKeyFile":conformance["signingKeyFile"],"/executionAuthorized":True,"/evaluationGrant":True,
            **{"/"+key:conformance[key] for key in ("maximumCases","maximumRecordBytes","maximumInvocationWork")}},1)}
        files={
            "geometry":ExperimentFile(Path(source["path"]),source["namespace"],source["revision"],"E03",source["options"]),
            "evaluator":ExperimentFile(Path(evaluator["path"]),evaluator["namespace"],evaluator["revision"],evaluator["profile"],evaluator["options"]),
            "animation":ExperimentFile(private,receiver["namespace"],receiver["revision"],"E04",{
                **receiver["options"],"dependencies":[{"path":entry["path"],"revision":entry["revision"]} for entry in (source,evaluator)]},
                writable_root=root,allowed_effects=frozenset({"clipAttach","clipDetach"}),operation_capabilities=capabilities),
        }
        attach=case["attachment"]
        assert attach["method"]=="clipAttach" and all(attach[field]==source[field] for field in ("namespace","revision"))
        policy=attach["policy"]
        assert policy.get("bindings",{})=={},"The native evaluator must create the actual live binding"
        active,=(row["lease"] for row in policy["leases"] if row["lease"]["id"]==policy["activeLease"])
        assert set(active["operations"])=={"invoke","query"} and not active["effects"] and not active["delegate"]
        assert active["caller"]==receiver["namespace"] and active["revision"]==source["revision"]
        allowed={item["object"] for item in active["selectors"]}
        assert {catalogue,source_id}<=allowed and denied_id not in allowed and "*" not in allowed
        scoped_fields={item["path"] for item in active["selectors"] if item["object"]==source_id}
        assert scoped_fields=={"/type","/payload/asset","/payload/exportVerification/state","/payload/surfaceProducer"}
        attachment_handle={key:ref("attach","/"+key) for key in ("namespace","revision","lease","lease_epoch","generation")}
        evaluation={"method":"nativeConformance","operation":"evaluate","hostBinding":"real-scene-conformance",
            "object":case["ordinarySpatialCard"],"slot":"retainedSceneSource","suite":conformance["suite"],"attach":True,
            "source":{**attachment_handle,"operation":"inspect/native-retained-scene"}}
        form={"method":"derivativeAction","operation":"prepare",**pin(receiver), "object":case["ordinarySpatialCard"],"action":"produce"}
        # The cohort freezes the actual retained-scene slot and offer index
        # before execution, then binds only the actual prepared option handle.
        offer=f"/actionPrompt/cooperationSlots/{case['retainedSceneSlotOrdinal']}/offers/{case['retainedSceneOfferOrdinal']}"
        handle={field:ref("form",f"{offer}/{field}") for field in ("namespace","revision","operation","lease","lease_epoch","generation","binding")}
        inputs=deepcopy(case["nativeActionInputs"])
        assert not any(key in inputs for key in ("nativeScene","nativeCharacterScene","nativeEditableCharacterScene","retainedSceneSource","retainedSceneObject","nativeInputs"))
        request={**form,"operation":"invoke","inputs":{**inputs,"nativeInputs":{},"outputFormat":"apng",
            "retainedSceneSource":handle,"retainedSceneObject":source_id}}
        def get_source(ident,pointer=None):
            result={"method":"nativeQuery",**pin(source),"operation":"get","kind":"objects","id":ident}
            if pointer is not None:
                result["pointer"]=pointer
            return result
        trial={"schema":"asterion.native-experiment/1","immutableReceivers":["geometry","animation","evaluator"],"steps":[
            {"id":"signed-scene","file":"geometry","request":get_source(source_id)},
            {"id":"signed-catalogue","file":"geometry","request":get_source(catalogue)},
            {"id":"real-denied-scene","file":"geometry","request":get_source(denied_id)},
            {"id":"attach","file":"animation","request":attach},
            {"id":"prior-form","file":"animation","request":form},
            {"id":"actual-conformance","file":"animation","request":evaluation},
            {"id":"form","file":"animation","request":form},
            {"id":"read-narrow-state","file":"animation","request":get_source(source_id,"/payload/exportVerification/state")},
            {"id":"read-narrow-type","file":"animation","request":get_source(source_id,"/type")},
            {"id":"animated","file":"animation","request":request},
            {"id":"retained-animation","file":"animation","request":{"method":"nativeQuery",**pin(receiver),
                "operation":"get","kind":"objects","id":ref("animated","/construction")}},
            {"id":"export","file":"animation","request":{"method":"nativeExport","object":ref("animated","/outputs/0/object"),"format":"apng"},
             "artifacts":[{"id":"actual-apng","pointer":""}]},
            {"id":"no-authority-to-read-source-whole-record","file":"animation","request":get_source(source_id),
                "expectedError":"E_PERMISSION"},
            {"id":"no-authority-to-read-other-real-scene","file":"animation","request":get_source(denied_id,"/payload/asset"),
                "expectedError":"E_PERMISSION"},
            {"id":"no-authority-to-render-other-real-scene","file":"animation",
                "request":{**request,"inputs":{**request["inputs"],"retainedSceneObject":denied_id}},
                "expectedError":"E_PERMISSION"},
            {"id":"detach","file":"animation","request":{"method":"clipDetach",**pin(source)}},
            {"id":"no-authority-after-detach","file":"animation","request":request,"expectedError":"E_SCOPE"},
        ]}
        with NativeExperimentSession(library,files,primary="animation",grant=ExperimentGrant(**case["experimentGrant"]),
            phase_grants=grants,budget=budget,capture_root=root) as runner, runner.run(trial) as actual,observe_outputs(actual,
                {"actual-apng":{**reader,"mediaTypes":["image/apng"]}},budget,scratch_root=root) as read:
            steps=actual.native_state["steps"]
            slot=case["retainedSceneSlotOrdinal"]
            assert not steps["prior-form"]["result"]["actionPrompt"]["cooperationSlots"][slot]["offers"]
            actual_conformance=steps["actual-conformance"]["result"]
            assert actual_conformance["complete"] and actual_conformance["receiverParametersModified"] is False
            assert actual_conformance["canonicalPublication"] is False
            option=steps["form"]["result"]["actionPrompt"]["cooperationSlots"][case["retainedSceneSlotOrdinal"]]["offers"][case["retainedSceneOfferOrdinal"]]
            assert option["binding"]==actual_conformance["usableBinding"]
            assert option["operation"]=="inspect/native-retained-scene" and option["profile"]=="E03"
            assert {row["object"] for row in option["retainedSceneOptions"]}=={source_id}
            saved,=steps["signed-scene"]["result"]["records"]
            withheld,=steps["real-denied-scene"]["result"]["records"]
            catalogued,=steps["signed-catalogue"]["result"]["records"]
            assert catalogued["type"]=="owned:E03-editable-scene-reference" and catalogued["payload"]["construction"]==source_id
            assert saved["type"]==withheld["type"]=="owned:E03-construction"
            saved,withheld=saved["payload"],withheld["payload"]
            assert saved["exportVerification"]["state"]==withheld["exportVerification"]["state"]=="verified-structure"
            assert saved["asset"]!=withheld["asset"] and saved["asset"]["lengthUnit"]==withheld["asset"]["lengthUnit"]=="m"
            state,=steps["read-narrow-state"]["result"]["records"]
            assert state=={"id":source_id,"pointer":"/payload/exportVerification/state","present":True,"value":"verified-structure"}
            actual_type,=steps["read-narrow-type"]["result"]["records"]
            assert actual_type=={"id":source_id,"pointer":"/type","present":True,"value":"owned:E03-construction"}
            for rejected in ("no-authority-to-read-source-whole-record","no-authority-to-read-other-real-scene",
                    "no-authority-to-render-other-real-scene","no-authority-after-detach"):
                assert steps[rejected]["observation"]["actualNativeDispatch"] is True
                assert steps[rejected]["observation"]["expectedFailureObserved"] is True
            assert "native selector outside lease" in steps["no-authority-to-read-other-real-scene"]["result"]["message"]
            retained,=steps["retained-animation"]["result"]["records"]
            retained=retained["payload"]
            assert retained["importedGeometry"] is None and retained["empiricalAcceptance"]=="pending"
            inherited=retained["retainedE03Scene"]
            assert inherited["object"]==source_id and inherited["receiverTrainingRequired"] is False
            assert all(inherited[key]==source[key] for key in ("namespace","revision"))
            assert all(isinstance(inherited[key],str) and len(inherited[key])==64 for key in ("nativeDigest","grantEvidenceDigest"))
            used=retained["spatialRevision"]["restScene"]
            for key in ("frame","lengthUnit","components","materials","joints","inverse_bind_matrices"):
                if key in saved["asset"]:
                    assert used[key]==saved["asset"][key]
            independent=read.records["actual-apng"]["decoded"]
            frames=independent["frames"]
            assert len(frames)>1 and len({frame["rgbaSha256"] for frame in frames})>1
            assert sum((rational(frame["duration"]) for frame in frames),Fraction())==rational(retained["mechanicalPlan"]["duration"])
            observed=retained["scene"]["timeline"]["coordinatePath"]
            criterion=case["motionWitness"]
            coordinate=criterion["coordinate"]
            assert type(coordinate) is int and coordinate>=0
            values=[state["coordinates"][coordinate] for state in observed["states"]]
            assert abs(values[-1]-values[0])>=criterion["minimumCoordinateTravel"]>0
            assert steps["export"]["result"]["resource"]==steps["animated"]["result"]["artifacts"][0]["resource"]
            assert actual.native_state["receiverUnchanged"] is True


def test_character_environment_composition_retains_two_simultaneous_source_authorities():
    from asterion.owned.spatial_retained_scene_native import environment_function
    terms=list(walk(environment_function()["body"]))
    assert any(row.get("code")=="direct saved environment must share the Character's named metric bind frame and contain no foreign rig or curves" for row in terms)
    assert any(row.get("name")=="motion.compose-character-supplement" for row in terms)
    assert any(row.get("path")=="/nativeCharacterSource/bindingGeometryDigest" for row in terms)
    assert any(row.get("path")=="/nativeRetainedScene" for row in terms)


def test_saved_environment_material_roles_are_resolved_locally_before_character_offset():
    # Static wiring fixture: the real function consumed by the E04 producer
    # must resolve names and inline rows under the original E03 scene pin.
    from asterion.owned.spatial_retained_scene_native import environment_function
    from asterion.owned.motion_native import character_scene_supplement_function

    body=environment_function()["body"]
    binds={item["name"]:item["value"] for item in body["bindings"]}
    originals=list(walk(binds["originalMaterials"]))
    assert any(node.get("path")=="/materials" for node in originals)
    names=list(walk(binds["namedMaterials"]))
    inline=list(walk(binds["inlineMaterials"]))
    assert any(node.get("path")=="/gltf/name" for node in names)
    assert any(node.get("path")=="/id" for node in names)
    assert any(node.get("name")=="originalMaterials" for node in names)
    assert any(node.get("name")=="originalMaterials" for node in inline)
    assert any(node.get("$type")=="object" for node in inline)
    component_terms=list(walk(binds["supplement"]["fields"]["components"]))
    material_terms=list(walk(binds["supplement"]["fields"]["materials"]))
    assert {"saved-environment-material-slot-must-belong-to-the-original-catalog",
            "saved-environment-material-name-not-in-original-catalog",
            "actual-saved-environment-inline-material-owner"} <= {node.get("code") for node in component_terms}
    assert any(node.get("path")=="/faceMaterials" for node in component_terms)
    assert any(node.get("name")=="inlineMaterials" for node in material_terms)
    assert any(node.get("path")=="/object" for node in material_terms)
    assert binds["scene"]["name"]=="motion.compose-character-supplement"

    composition=character_scene_supplement_function({"components":8,"materials":8,"vertices":32,"faces":16})
    terms=list(walk(composition["body"]))
    assert any(node.get("path")=="/material" and node.get("default")=={"op":"const","value":None} for node in terms)
    assert any(node.get("code")=="every-native-supplement-face-material-incidence" for node in terms)
    assert any(node.get("code")=="native-character-supplement-material-slot" for node in terms)


def test_future_ordinary_e03_save_survives_fresh_signed_reopen():
    """Acquire no data here: a later owner phase supplies its actual local E03."""
    from hashlib import sha256
    import json
    import os
    from pathlib import Path
    import shutil
    import tempfile

    import pytest

    from asterion.native_host import NativeLibrary
    from asterion.owned.contracts import Budget,OwnedFault
    from asterion.owned.independent_glb import IndependentGLB
    from asterion.owned.independent_package import IndependentPackageReader,Limits
    from asterion.store import Fault

    raw_case=os.environ.get("ASTERION_WP04_ORDINARY_E03_NATIVE_SAVE_CASE")
    if not raw_case:
        raise OwnedFault("unacquired_acceptance_case","Enroll an actual signed local E03 producing a structurally observed editable metric GLB.")
    case=json.loads(Path(raw_case).read_text(encoding="utf-8"))
    assert case["schema"]=="asterion.wp04.e03-local-native-save-case/1"
    assert {"product_execution","independent_evaluation","private_fixture_construction"}<=set(case["phaseGrants"])
    assert not case["openOptions"].get("dependencies")
    assert case["openOptions"]["compute"] is True and case["openOptions"]["edit"] is True
    assert not any(case["nativeActionInputs"].get("nativeInputs",{}).values())
    assert 28<=case["maximumGlbBytes"]<=case["maximumClosureBytes"]
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])

    def get(session,identity,pointer=None):
        q={"method":"nativeQuery","operation":"get","kind":"objects","id":identity}
        if pointer is not None:
            q["pointer"]=pointer
        result=session.request(q)
        assert result["complete"]
        return result["records"]

    def glb(session,identity,revision):
        export=session.request({"method":"nativeExport","object":identity,"format":"glb"})
        assert export["mime"]=="model/gltf-binary" and export["revision"]==revision
        size=export["size"]
        assert 28<=size<=case["maximumGlbBytes"]
        budget.charge(reserve=size*3)
        try:
            received=bytearray()
            for page in session.stream(export["resource"],revision,0,size):
                assert len(received)+len(page)<=size
                budget.charge(work=len(page))
                received.extend(page)
            assert len(received)==size
            raw=bytes(received)
            with IndependentGLB(raw,budget,**case["glbReaderLimits"]) as observer:
                model=observer.pose(include_geometry=False)
                assert model["vertices"]>0 and model["triangles"]>0
                observed=[(primitive["posedPositionSha256"],primitive["topologySha256"])
                          for primitive in model["primitives"]]
            return sha256(raw).hexdigest(),observed
        finally:
            budget.release(size*3)

    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-e03-save-") as directory:
        private=Path(directory)/"geometry.asterion"
        source=Path(case["source"])
        assert 0<source.stat().st_size<=case["maximumClosureBytes"]
        shutil.copyfile(source,private)
        current=case["revision"]
        with library.open(private,**{**case["openOptions"],"revision":current}) as session:
            produced=session.request({"method":"derivativeAction","operation":"invoke","object":case["ordinaryE03Card"],
                "action":"produce","inputs":case["nativeActionInputs"]})
            offer=produced["nativeSceneSaveOffer"]
            assert set(offer)=={"object","namespace","revision"}
            assert offer["namespace"]==case["namespace"] and offer["revision"]==current
            assert offer["object"]==produced["outputs"][0]["object"]
            direct=get(session,produced["construction"],"/payload/asset")
            assert len(direct)==1 and direct[0]["present"] is True
            expected_model=direct[0]["value"]
            actual=glb(session,offer["object"],current)
            request={"method":"nativeSaveE03Scene","object":offer["object"],"namespace":offer["namespace"],"expected":current}
            staged=session.request({**request,"operation":"prepare"})
            assert staged["status"]=="staged" and staged["published"] is False
            saved=staged["savedScene"];revision=staged["candidateRevision"]
            assert revision!=current and len(set(saved.values()))==4
            assert not get(session,saved["catalogue"])
            assert session.request({"method":"capabilities"})["revision"]==current
            with pytest.raises(Fault,match="explicit owner grant"):
                session.request({**request,"operation":"commit","candidateRevision":revision})
            with pytest.raises(Fault,match="exact privately staged scene revision"):
                session.request({**request,"operation":"commit","candidateRevision":current,"publicationGrant":True})
            assert session.request({"method":"capabilities"})["revision"]==current
            done=session.request({**request,"operation":"commit","candidateRevision":revision,"publicationGrant":True})
            assert done["status"]=="committed" and done["published"] is True
            assert done["revision"]==revision and done["savedScene"]==saved
        # The ephemeral producer and its artifact cache are gone. Check real
        # authority, native data and independently decoded GLB from disk.
        read_only={**case["openOptions"],"edit":False,"compute":False}
        read_only.pop("signingKeyFile")
        with private.open("rb") as stream,IndependentPackageReader(stream,budget,revision=revision,
                trusted_keys=read_only["trustedKeys"],revoked_keys=read_only.get("revokedKeys",()),
                minimum_epoch=read_only.get("minimumEpochs",{}),
                limits=Limits(read_bytes=case["maximumClosureBytes"],closure_bytes=case["maximumClosureBytes"])) as signed:
            assert signed.report()["authority"]=="authorized-for-observation" and signed.report()["profile"]=="E03"
            assert signed.closure()["complete"]
            for identity in saved.values():
                with signed.semantic_record("objects",identity) as actual_record:
                    assert actual_record is not None
        with library.open(private,**{**read_only,"revision":revision}) as reopened:
            catalogue,=get(reopened,saved["catalogue"])
            construction,=get(reopened,saved["construction"])
            assert catalogue["type"]=="owned:E03-editable-scene-reference"
            assert catalogue["payload"]["construction"]==saved["construction"]
            assert construction["payload"]["asset"]==expected_model
            assert construction["payload"]["sourceProduction"]["revision"]==current
            assert glb(reopened,saved["object"],revision)==actual
            assert not get(reopened,produced["construction"])
