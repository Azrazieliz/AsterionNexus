from copy import deepcopy
import unittest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.g11_created_trials import frozen_route
from asterion.owned.g11_clean_sound import pcm_digest, score_clock


class G11CreatedTrackSourceTest(unittest.TestCase):
    def test_clean_creator_retains_actual_grandchild_as_its_own_output(self):
        from dataclasses import replace
        from asterion.owned.conformance import Artifact
        from asterion.owned.g11_clean_creator import child_artifact_identity, require_retained_child
        identity = child_artifact_identity("clean-created")
        actual = Artifact(identity, "application/x-asterion", "a" * 64, 1705, "distinct-child", "b" * 64,
                          path="/private/observed-child.asterion")
        child = {"artifact": identity, "namespace": actual.namespace, "revision": actual.revision,
                 "sha256": actual.sha256, "bytes": actual.size}
        require_retained_child({identity: actual}, child, "clean-created")
        for changed in (None, replace(actual, sha256="c" * 64), replace(actual, size=1),
                        replace(actual, path=None, resource="producer-only"), replace(actual, revision="d" * 64)):
            with self.assertRaises(OwnedFault):
                require_retained_child({identity: changed}, child, "clean-created")
        with self.assertRaises(OwnedFault):
            require_retained_child({identity: actual}, child, "different-terminal-step")

    def fixture(self):
        target = "private-writer"
        body = {"target": "qualified-writer", "derivative": "E07", "mode": "original",
                "objective": {"namespace": target}}
        start = {"id":"begin","file":"creator","request":{"method":"nativeCreator","operation":"start",
                "hostBinding":"begin-grant","job":"writer-job","request":body}}
        finish = {"id":"finish","file":"creator","request":{"method":"nativeCreator","operation":"inspect",
                  "hostBinding":"inspect-grant","job":"writer-job"}}
        capture = {"id":"package","file":"creator","kind":"captureCreatedPackage","artifact":"writer",
                   "target":"qualified-writer","source":{"observedStep":"finish","pointer":""},
                   "observeRequiredManifestProfiles":True}
        clean = {"id":"write","file":"creator","kind":"g11CleanWriting","created":{"observedStep":"package","pointer":""},
                 "writing":{"operation":"produce/prose","inputs":{"instruction":"Write from a separate held-out brief"},"seed":17}}
        request = {"experiments":{"candidate":{"schema":"asterion.native-experiment/1","steps":[start,finish,capture,clean]}},
                   "g11CreatedPackage":{"producer":"creator","namespace":target,"artifact":"writer",
                                        "start":"begin","finish":"finish","capture":"package"}}
        frozen = {"gate":"G11","profile":"E07","constructionMode":"original","observables":["all_sixteen_original"]}
        return request, frozen

    def test_acquired_identification_proof_is_an_actual_step_for_its_published_revision(self):
        from asterion.owned.g11_clean_identification import acquired_request
        request, frozen = self.fixture()
        steps = request["experiments"]["candidate"]["steps"]
        body = steps[0]["request"]["request"]
        body.update(derivative="E08", acquisitionJob="perception-acquisition", expectedAcquisitionRequest="a"*64)
        frozen.update(profile="E08", evidence="blind-evidence")
        binding = {"step": "read-cohort", "hostBinding": "lineage-grant"}
        holdout = "b"*64
        steps[3] = {"id": "identify", "file": "creator", "kind": "g11CleanIdentification",
                    "created": {"observedStep": "package", "pointer": ""},
                    "identification": {"operation": "produce/identify", "hostBinding": "original-grant", "seed": 2,
                        "source": {"filename": "independent.png", "size": 1, "sha256": holdout,
                                   "extent": [2,2], "maximumBytes": 10, "maximumPixels": 4,
                                   "workGroups": ["private-work"]},
                        "grid": [2,2], "maximumGridPixels": 4, "maximumSubjects": 1, "maximumFamilies": 2,
                        "acquiredLineage": binding}}
        proof = {"id": binding["step"], "file": "creator", "request": acquired_request(binding, "writer-job",
                    "private-writer", {"observedStep": "finish", "pointer": "/revision"})}
        steps.insert(3, proof)
        truth = {"g11IdentificationAnnotation": {"evidence": "blind-evidence", "originalSha256": holdout,
                    "acquiredConstruction": {"acquisitionRequestDigest": "a"*64, "sampleBankCommitment": "c"*64,
                                             "schedulerCommitment": "d"*64},
                    "subjects": [[[0,1]]], "excludedImageSupport": [[3,1]],
                    "familyOrders": {"subject": ["subject-family"], "image": ["image-family"]},
                    "minimumIoU": 0.9, "heldOutWorkGroups": ["private-work"]}}
        route = frozen_route(request, frozen, truth=truth)
        self.assertEqual(route["acquisitionJob"], "perception-acquisition")
        for selector in ({"observedStep": "begin", "pointer": "/revision"}, "e"*64):
            proof["request"]["revision"] = selector
            with self.assertRaises(OwnedFault):
                frozen_route(request, frozen, truth=truth)
        steps.pop(3)
        with self.assertRaises(OwnedFault):
            frozen_route(request, frozen, truth=truth)

    def test_g13_uses_real_creator_and_does_not_receive_g11_credit(self):
        from asterion.owned.d26_domain_omission import CREATED, allocation, technical_measurement
        request, _ = self.fixture()
        metric = technical_measurement("E07", creator=True, export_policy={}, max_input_bytes=4096)
        frozen = {"gate":"G13","profile":"E07","fixtures":["D26"],"observables":[CREATED],
            "workedObservations":{"D26":{CREATED:CREATED}},"instruments":{
                CREATED:{"identity":metric["specification"]["metric"],"kind":"exact"}}}
        self.assertEqual(allocation(frozen), CREATED)
        self.assertEqual(frozen_route(request, frozen)["clean"], "write")
        with self.assertRaises(OwnedFault):
            frozen_route(request, {**frozen,"constructionMode":"original"})
        request["experiments"]["candidate"]["steps"].pop()
        with self.assertRaises(OwnedFault):
            frozen_route(request, frozen)

    def test_g13_requires_both_ordinary_spatial_readers_and_independent_review(self):
        from asterion.owned.d26_domain_omission import CREATED, validate_companions, require_companion_request
        from asterion.owned.wp04_g13_learned_qualification import _metric, _observables
        from asterion.owned.checkpoint19_worked_fixtures import d26_quality_observed
        rows=[{"gate":"G13","profile":"E07","fixtures":["D26"],"observables":[CREATED],
            "workedObservations":{"D26":{CREATED:CREATED}},
            "instruments":{CREATED:{"identity":"D26/"+CREATED,"kind":"exact"}}}]
        for profile in ("E03","E04"):
            scope={"profile":profile,"sources":{}}
            dimensions=_observables(scope)
            row={"profile":profile,"gate":"G13","fixtures":[],"observables":list(dimensions),
                 "instruments":{key:{"identity":_metric(scope,key),"kind":"exact"} for key in dimensions}}
            rows.append(row)
            with self.assertRaises(OwnedFault):
                require_companion_request(row, None)
        validate_companions(rows)
        with self.assertRaises(OwnedFault):
            validate_companions(rows[:-1])
        detail={"judgmentDigest":"j","policyDigest":"p","criterion":"composition","blinded":True}
        report={"metric":"D26/heldout_quality","kind":"empirical","measurement":"owner-review",
                "candidateDetail":detail,"baselineDetail":detail}
        self.assertFalse(d26_quality_observed(report))
        report["baselineDetail"]={**detail,"judgmentDigest":"b"}
        self.assertTrue(d26_quality_observed(report,"p"))
        self.assertFalse(d26_quality_observed(report,"other-policy"))

    def test_exact_writer_construction_scope_has_no_empirical_verdict(self):
        request, frozen = self.fixture()
        route = frozen_route(request, frozen)
        self.assertEqual((route["profile"],route["mode"],route["job"]),("E07","original","writer-job"))
        self.assertEqual(route["clean"], "write")
        self.assertNotIn("accepted",route)

    def test_substituted_target_mode_job_or_package_reference_is_rejected(self):
        request, frozen = self.fixture()
        for index, key, value in ((0,"file","writer"),(2,"target","another-target"),(2,"source",{"observedStep":"begin","pointer":""}),
                                  (2,"observeRequiredManifestProfiles",False)):
            altered=deepcopy(request)
            altered["experiments"]["candidate"]["steps"][index][key]=value
            with self.assertRaises(OwnedFault):
                frozen_route(altered, frozen)
        altered=deepcopy(request)
        altered["experiments"]["candidate"]["steps"][1]["request"]["job"]="different"
        with self.assertRaises(OwnedFault):
            frozen_route(altered, frozen)
        with self.assertRaises(OwnedFault):
            frozen_route(request,{**frozen,"constructionMode":"reconstruction"})

    def test_writer_cannot_reuse_creator_brief_or_escape_exact_clean_open(self):
        request, frozen = self.fixture()
        experiment = request["experiments"]["candidate"]
        steps = experiment["steps"]
        steps[0]["request"]["request"]["objective"]["goals"] = {"instruction":steps[3]["writing"]["inputs"]["instruction"]}
        with self.assertRaises(OwnedFault):
            frozen_route(request,frozen)
        del steps[0]["request"]["request"]["objective"]["goals"]
        steps[3]["writing"]["inputs"]["memoryHandle"] = {"namespace":"creator"}
        with self.assertRaises(OwnedFault):
            frozen_route(request,frozen)
        del steps[3]["writing"]["inputs"]["memoryHandle"]
        experiment["immutableReceivers"] = ["creator"]
        with self.assertRaises(OwnedFault):
            frozen_route(request,frozen)

    def test_exact_voice_terminal_probe_has_separate_playable_artifact_and_no_borrowed_identity(self):
        request, frozen = self.fixture()
        steps=request["experiments"]["candidate"]["steps"]
        steps[0]["request"]["request"]["derivative"]="E06"
        frozen["profile"]="E06"
        steps[3]={"id":"speak","file":"creator","kind":"g11CleanVoice",
            "created":{"observedStep":"package","pointer":""},
            "voice":{"operation":"produce/voice","inputs":{"transcript":"A distinctly held-out speech passage."},
                     "seed":17,"wavArtifact":"voice","maximumAudioBytes":65536,"maximumFrames":8192}}
        route=frozen_route(request,frozen)
        self.assertEqual((route["clean"],route["voice"]["wavArtifact"]),("speak","voice"))
        steps[3]["voice"]["wavArtifact"]="writer"
        with self.assertRaises(OwnedFault):
            frozen_route(request,frozen)
        steps[3]["voice"]["wavArtifact"]="voice"
        steps[3]["voice"]["inputs"]["voiceIdentity"]={"namespace":"other"}
        with self.assertRaises(OwnedFault):
            frozen_route(request,frozen)

    def test_exact_sound_probe_cannot_borrow_artist_or_replace_the_mastered_output_slot(self):
        request, frozen = self.fixture()
        steps=request["experiments"]["candidate"]["steps"]
        steps[0]["request"]["request"]["derivative"]="E05"
        frozen["profile"]="E05"
        steps[3]={"id":"sound","file":"creator","kind":"g11CleanSound",
            "created":{"observedStep":"package","pointer":""},
            "sound":{"operation":"produce/acoustic","inputs":{"instruction":"Held-out wood crackle","soundMode":"acoustic"},
                     "seed":17,"wavArtifact":"master","maximumAudioBytes":65536,"maximumFrames":8192,"maximumChannels":2}}
        route=frozen_route(request,frozen)
        self.assertEqual((route["clean"],route["sound"]["wavArtifact"]),("sound","master"))
        steps[3]["sound"]["inputs"]["nativeScore"]={"namespace":"other"}
        with self.assertRaises(OwnedFault):
            frozen_route(request,frozen)






    def test_motion_clean_recipe_rejects_reused_time_or_missing_independent_evidence(self):
        request, frozen = self.fixture()
        steps = request["experiments"]["candidate"]["steps"]
        steps[0]["request"]["request"]["derivative"] = frozen["profile"] = "K06"
        frozen["evidence"] = "independent-fixture-clock"
        r = lambda n,d: {"numerator": n, "denominator": d}
        steps[3] = {"id": "trace", "file": "creator", "kind": "g11CleanMotion",
                    "created": {"observedStep": "package", "pointer": ""},
                    "motion": {"operation": "motion.trace", "maximumChannels": 1,
                        "inputs": {"driver": "fixture-driver", "start": r(1,4), "end": r(3,4), "samples": 3}}}
        with self.assertRaises(OwnedFault):
            frozen_route(request, frozen)
        case = {"evidence": frozen["evidence"], "frame": "fixture-frame", "units": "m", "period": [1,1],
                "constructionTimes": [r(0,1)], "absoluteTolerance": {"value": .01, "derivative": .02},
                "points": [{"time": r(i,4), "value": [float(i)], "derivative": [4.]} for i in (1,2,3)]}
        truth = {"g11MotionTrace": case}
        route = frozen_route(request, frozen, truth=truth)
        self.assertEqual(route["motion"]["operation"], "motion.trace")
        case["constructionTimes"] = [r(2,4)]
        with self.assertRaises(OwnedFault):
            frozen_route(request, frozen, truth=truth)

    def test_k07_clean_recipe_requires_independent_authority_and_never_authors_observations(self):
        from asterion.owned.g11_clean_taxonomy import requests
        request, frozen = self.fixture()
        steps = request["experiments"]["candidate"]["steps"]
        steps[0]["request"]["request"]["derivative"] = frozen["profile"] = "K07"
        frozen["evidence"] = "independent-fixture-vocabulary-source"
        steps[3] = {"id": "traverse", "file": "creator", "kind": "g11CleanTaxonomy",
                    "created": {"observedStep": "package", "pointer": ""},
                    "taxonomy": {"familyLimit": 16, "collectionLimit": 2}}
        with self.assertRaises(OwnedFault):
            frozen_route(request, frozen)
        # Admission-only fixture. Neither these synthetic input names nor their
        # fingerprints are a declared real acceptance dataset or canonical facts.
        s = {"identity": "fixture-subject", "authoritySha256": "a" * 64}
        i = {"identity": "fixture-image", "authoritySha256": "b" * 64}
        truth = {"g11TaxonomyAuthority": {"evidence": frozen["evidence"],
                 "familyRosters": {"subject": [s], "image": [i], "scenery": [i]},
                 "catalogCount": 0, "catalogPrefix": []}}
        route = frozen_route(request, frozen, truth=truth)
        inputs = requests(route["taxonomy"], "d" * 64)
        self.assertEqual(list(inputs), ["subject", "image", "scenery", "collection"])
        self.assertTrue(all(inputs[key]["inputs"]["observations"] == {} for key in ("subject", "image", "scenery")))
        self.assertTrue(all("authoritySha256" not in repr(call) for call in inputs.values()))
        self.assertEqual(inputs["collection"]["operation"], "taxonomy.collection-page")
        truth["g11TaxonomyAuthority"]["familyRosters"]["scenery"] = [s]
        with self.assertRaises(OwnedFault):
            frozen_route(request, frozen, truth=truth)

    def test_exact_visual_clean_use_keeps_anime_and_realistic_derivatives_separate(self):
        for profile in ("E01", "E02"):
            request, frozen = self.fixture()
            steps = request["experiments"]["candidate"]["steps"]
            steps[0]["request"]["request"]["derivative"] = frozen["profile"] = profile
            steps[3] = {"id": "draw", "file": "creator", "kind": "g11CleanVisual",
                        "created": {"observedStep": "package", "pointer": ""},
                        "visual": {"profile": profile, "operation": "produce/image", "inputs": {
                            "instruction": "Make a separate held-out image."},
                            "seed": 17, "pngArtifact": "image", "maximumPixels": 2, "maximumBytes": 4096}}
            route = frozen_route(request, frozen)
            self.assertEqual((route["clean"], route["visual"]["profile"]), ("draw", profile))
            steps[3]["visual"]["profile"] = "E01" if profile == "E02" else "E02"
            with self.assertRaises(OwnedFault):
                frozen_route(request, frozen)

    def test_independent_png_detects_whole_raster_substitution_and_hidden_only_pixels(self):
        from hashlib import sha256
        from struct import pack
        import zlib
        from asterion.owned.g11_clean_visual import independently_observe_png, RASTER

        def chunk(name, data):
            return pack(">I", len(data)) + name + data + pack(">I", zlib.crc32(name + data) & 0xFFFFFFFF)

        def png(rgba):
            return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", pack(">IIBBBBB", 2, 1, 8, 6, 0, 0, 0))
                    + chunk(b"IDAT", zlib.compress(b"\0" + rgba)) + chunk(b"IEND", b""))

        def raster(rgba):
            return {"schema": RASTER, "width": 2, "height": 1, "rgbaSha256": sha256(rgba).hexdigest()}

        budget = Budget(32 << 20, 1_000_000, 32 << 20)
        scope = {"maximumPixels": 2}
        shown = b"\xff\0\0\xff\0\0\xff\xff"
        self.assertEqual(independently_observe_png(png(shown), raster(shown), scope, budget)["rgbaSha256"],
                         raster(shown)["rgbaSha256"])
        with self.assertRaises(OwnedFault):
            independently_observe_png(png(shown[4:] + shown[:4]), raster(shown), scope, budget)
        hidden = b"\xff\0\0\0\0\0\xff\0"
        with self.assertRaises(OwnedFault):
            independently_observe_png(png(hidden), raster(hidden), scope, budget)

    def test_exact_geometry_clean_use_rejects_borrowed_sources_and_artifact_alias(self):
        request, frozen = self.fixture()
        steps = request["experiments"]["candidate"]["steps"]
        steps[0]["request"]["request"]["derivative"] = frozen["profile"] = "E03"
        steps[3] = {"id": "shape", "file": "creator", "kind": "g11CleanGeometry",
                    "created": {"observedStep": "package", "pointer": ""},
                    "geometry": {"operation": "produce/mesh", "inputs": {
                        "instruction": "Construct a distinct held-out form."},
                        "seed": 17, "glbArtifact": "mesh", "maximumBytes": 8192,
                        "maximumComponents": 1, "maximumVertices": 4, "maximumTriangles": 2}}
        route = frozen_route(request, frozen)
        self.assertEqual((route["clean"], route["geometry"]["glbArtifact"]), ("shape", "mesh"))
        altered = deepcopy(request)
        altered["experiments"]["candidate"]["steps"][3]["geometry"]["inputs"]["nativeInputs"] = {"geometry": ["other"]}
        with self.assertRaises(OwnedFault):
            frozen_route(altered, frozen)
        steps[3]["geometry"]["glbArtifact"] = "writer"
        with self.assertRaises(OwnedFault):
            frozen_route(request, frozen)

    def test_independent_glb_scene_and_full_oriented_geometry(self):
        import json
        from struct import pack
        from asterion.owned.g11_clean_geometry import independently_observe_glb, native_geometry
        budget = Budget(32 << 20, 1_000_000, 32 << 20)
        scope = {"maximumComponents": 1, "maximumVertices": 4, "maximumTriangles": 2}
        vertices = [[0, 0, 0], [1, 0, 0], [1, 1, 0], [0, 1, 0]]
        native = {"components": [{"id": "Shell", "vertices": vertices, "triangles": [[0, 1, 2], [0, 2, 3]]}]}
        expected = native_geometry(native, scope, budget)

        def portable(triangles, *, coordinates=vertices, visible=True):
            binary = b"".join(pack("<3f", *row) for row in coordinates) + b"".join(pack("<3I", *row) for row in triangles)
            views = [{"buffer":0, "byteOffset":at, "byteLength":size} for at, size in ((0, 48), (48, 12), (60, 12))]
            access = [{"bufferView": i, "componentType": 5126 if not i else 5125,
                       "count": 4 if not i else 3, "type": "VEC3" if not i else "SCALAR"} for i in range(3)]
            doc = {"asset": {"version": "2.0"}, "scene": 0, "scenes": [{"nodes": [0] if visible else []}],
                   "nodes": [{"mesh": 0, "name": "Shell"}], "meshes": [{"name": "Shell",
                       "primitives": [{"attributes": {"POSITION": 0}, "indices": i, "mode":4} for i in (1, 2)]}],
                   "buffers": [{"byteLength":len(binary)}], "bufferViews": views, "accessors": access}
            text = json.dumps(doc).encode()
            text += b" " * (-len(text) % 4)
            return (b"glTF" + pack("<IIII", 2, 28 + len(text) + len(binary), len(text), 0x4e4f534a) + text
                    + pack("<II", len(binary), 0x004e4942) + binary)

        triangles = [[2, 3, 0], [1, 2, 0]]
        actual = independently_observe_glb(portable(triangles), expected, scope, budget)
        self.assertEqual(actual["actualComponents"], expected)
        for substituted in (portable([[2, 0, 3], [1, 2, 0]]), portable([[1, 2, 0], [1, 2, 0]]),
                            portable(triangles, visible=False), portable(triangles, coordinates=vertices[::-1])):
            with self.assertRaises(OwnedFault):
                independently_observe_glb(substituted, expected, scope, budget)

    def test_exact_animation_clean_open_rejects_borrowed_sources_and_artifact_alias(self):
        request, frozen = self.fixture()
        steps = request["experiments"]["candidate"]["steps"]
        steps[0]["request"]["request"]["derivative"] = frozen["profile"] = "E04"
        steps[3] = {"id": "animate", "file": "creator", "kind": "g11CleanAnimation",
                    "created": {"observedStep": "package", "pointer": ""},
                    "animation": {"operation": "produce/planar", "inputs": {
                        "instruction": "Follow a distinct held-out planar motion brief.",
                        "duration": {"numerator": 1, "denominator": 4}},
                        "seed": 17, "apngArtifact": "playback", "maximumFrames": 2,
                        "maximumPixels": 2, "maximumBytes": 4096}}
        route = frozen_route(request, frozen)
        self.assertEqual((route["clean"], route["animation"]["apngArtifact"]), ("animate", "playback"))
        for key in ("nativeArtwork", "motionSources", "nativeInputs"):
            altered = deepcopy(request)
            altered["experiments"]["candidate"]["steps"][3]["animation"]["inputs"][key] = [{"ref": "external"}]
            with self.assertRaises(OwnedFault):
                frozen_route(altered, frozen)
        steps[3]["animation"]["apngArtifact"] = "writer"
        with self.assertRaises(OwnedFault):
            frozen_route(request, frozen)

    def test_exact_animation_playback_catches_frame_clock_and_invisible_motion(self):
        from hashlib import sha256
        from struct import pack
        import zlib
        from asterion.owned.g11_clean_animation import independently_observe_playback, native_frame_fingerprints

        def chunk(name, data):
            return pack(">I", len(data)) + name + data + pack(">I", zlib.crc32(name + data) & 0xFFFFFFFF)

        def apng(samples, delays):
            header = chunk(b"IHDR", pack(">IIBBBBB", 1, 1, 8, 6, 0, 0, 0))
            control = chunk(b"acTL", pack(">II", 2, 1))
            playback = [b"\x89PNG\r\n\x1a\n", header, control]
            for i, rgba in enumerate(samples):
                playback.append(chunk(b"fcTL", pack(">IIIIIHHBB", i, 1, 1, 0, 0, *delays[i], 0, 0)))
                encoded = zlib.compress(b"\0" + rgba)
                playback.append(chunk(b"IDAT", encoded) if i == 0 else chunk(b"fdAT", pack(">I", 2) + encoded))
            return b"".join([*playback, chunk(b"IEND", b"")])

        budget = Budget(32 << 20, 1_000_000, 32 << 20)
        delays = [[1, 8], [1, 8]]
        animation = {"maximumFrames": 2, "maximumPixels": 2, "inputs": {"duration": {"numerator": 1, "denominator": 4}}}
        # -0.4 maps to 76.5: the native signed-unit quantizer selects the
        # even code 76, not the superficially plausible half-up code 77.
        first, second = b"\xff\0\0\xff", b"\0\x4c\xff\xff"
        native = {"shape": [1, 3, 2, 1, 1], "values": [1, -1, -1, -0.4, -1, 1]}
        observed = {"width": 1, "height": 1, "frameCount": 2, "nativeDelays": delays,
                    "nativeRgbaFrameSha256": native_frame_fingerprints(native, 2, 1, 1, budget)}
        self.assertEqual(observed["nativeRgbaFrameSha256"], [sha256(row).hexdigest() for row in (first, second)])
        playback = independently_observe_playback(apng([first, second], delays), observed, animation, budget)
        self.assertEqual(playback["frameRgbaSha256"], observed["nativeRgbaFrameSha256"])
        with self.assertRaises(OwnedFault):
            independently_observe_playback(apng([second, first], delays), observed, animation, budget)
        with self.assertRaises(OwnedFault):
            independently_observe_playback(apng([first, second], [[1, 16], [3, 16]]), observed, animation, budget)
        # A mutually consistent producer report and APNG can still encode
        # the wrong normal playback. The frozen short-route cadence wins.
        jitter = [[1, 16], [3, 16]]
        with self.assertRaises(OwnedFault):
            independently_observe_playback(apng([first, second], jitter),
                {**observed, "nativeDelays": jitter}, animation, budget)
        with self.assertRaises(OwnedFault):
            independently_observe_playback(apng([first, second], delays), observed,
                {**animation, "inputs": {"duration": {"numerator": 1, "denominator": 65537}}}, budget)
        invisible = [first[:3] + b"\0", second[:3] + b"\0"]
        with self.assertRaises(OwnedFault):
            independently_observe_playback(apng(invisible, delays),
                {**observed, "nativeRgbaFrameSha256": [sha256(row).hexdigest() for row in invisible]}, animation, budget)

    def test_independent_sound_clock_and_full_interleaved_signal(self):
        budget=Budget(8 << 20, 1_000_000, 8 << 20)
        time=lambda n,d:{"numerator":n,"denominator":d}
        score={"sections":[{"id":"form","start":time(0,1),"duration":time(1,2)}],
               "sources":[{"id":"wood"}],
               "events":[{"id":"first","kind":"impact","source":"wood","start":time(0,1),"duration":time(1,4),"causes":[]},
                         {"id":"tail","kind":"resonance","source":"wood","start":time(1,4),"duration":time(1,4),"causes":["first"]}]}
        self.assertEqual(score_clock(score,8,6,"acoustic",budget)["tailSamples"],2)
        score["events"][0]["causes"]=["tail"]
        with self.assertRaises(OwnedFault):
            score_clock(score,8,6,"acoustic",budget)
        native=[[0.0,1.0],[-0.5,0.25]]
        measured=[[0.0,1.0-2**-23],[-0.5,0.25]]
        fingerprint=pcm_digest(2,2,lambda i,c:native[i][c],budget,native=True)
        self.assertEqual(fingerprint,pcm_digest(2,2,lambda i,c:measured[i][c],budget,native=False))
        self.assertNotEqual(fingerprint,pcm_digest(2,2,lambda i,c:measured[i][1-c],budget,native=False))
