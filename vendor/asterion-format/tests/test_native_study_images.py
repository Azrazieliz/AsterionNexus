"""Future actual-source registration/pass interaction counterexamples.

No fixture, native library, renderer or test is executed in the code-only phase.
These establish selection and numerical registration behavior, not art quality.
"""
from copy import deepcopy
import unittest

from asterion.knowledge_providers import native_study, ordinary_contract
import test_knowledge_portable as _knowledge_fixture


class NativeStudyImages(unittest.TestCase):
    _seed = _knowledge_fixture.PortableKnowledgeTests._seed
    _public = _knowledge_fixture.PortableKnowledgeTests._public
    setUp = _knowledge_fixture.PortableKnowledgeTests.setUp

    def fixture(self, *, changed_landmark=False, wrong_source=False):
        landmarks = [[0.0, 0.0], [15.0, 0.0], [0.0, 15.0], [15.0, 15.0], [7.0, 9.0]]
        payload = {"title": "Actual layered source", "width": 16, "height": 16, "landmarks": landmarks,
            "layers": [{"id": "base", "regions": [{"d": "M0 0 L16 0 L16 16 L0 16 Z", "fill": "#e0c0a0"}]},
                {"id": "lines", "paths": [{"d": "M0 0 L15 15", "stroke": "#201010", "width": 1.0}]}]}
        left = self.assembly.object("source-image", "style:illustration", payload)
        candidate = deepcopy(payload)
        if changed_landmark:
            candidate["landmarks"][4][0] += 2.0
        right = self.assembly.object("candidate-image", "style:illustration", candidate)
        registration = {"schema": "asterion.study-image-registration/1", "coordinateSpace": "pixel-centers",
            "reference": {"object": right if wrong_source else left}, "generated": {"object": right},
            "referenceExtent": [16, 16], "generatedExtent": [16, 16], "homography": [[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]],
            "maximumErrorPixels": 0.01, "landmarks": [{"referencePath": f"/landmarks/{index}", "generatedPath": f"/landmarks/{index}",
                "partition": "fit" if index < 4 else "evaluation"} for index in range(5)]}
        study = self.assembly.object("registered-study", "style:study", {"title": "Actual source comparisons",
            "comparisons": [{"reference": left, "generated": right, "alignment": {"imageRegistration": registration}}],
            "renderPasses": [{"label": "Actual retained line layer", "reference": {"object": right, "nativePath": "/layers/1", "projection": "isolate"}}],
            "boundaryComparisons": [{"label": "Retained boundary construction", "reference": left, "generated": right}],
            "evidence": ["authored-mathematical-counterexample-only"]})
        self.assembly.object("asterion.profile", "asterion:profile", {"content": {"style.studies": [study]}, "data": {}, "operations": {}})
        native = self.assembly.finish()
        exports = {**native["exports"], "asterion.profile": {"object": self.profile_id, "contract": ordinary_contract("future-regression", "profile", [], ["native"]),
            "policy": {}, "closureRoots": [{"table": "objects", "id": self.profile_id}]}}
        path = self.root / "native-study-source-counterexample.asterion"
        trust = {self.namespace: [self._public]}
        self.library.construct({"construct": True, "edit": True, "path": str(path), "namespace": self.namespace, "profile": "K04",
            "signingKeyFile": str(self.key), "trustedKeys": trust, "records": native["records"], "chunks": native["chunks"],
            "exports": exports, "ownedRoots": native["ownedRoots"], "evidenceRoots": [], "validationReceipts": []})
        return path, trust, study, left, right

    def test_registered_points_and_pass_pages_select_actual_source_content(self):
        path, trust, study, left, right = self.fixture()
        with self.library.open(path, trustedKeys=trust) as session:
            opened = session.request({"method": "viewStudy", "object": study, "index": 0, "mode": "difference"})
            self.assertEqual(opened["count"], 3)
            point = session.request({"method": "viewStudy", "operation": "point", "object": study, "index": 0,
                "imageRect": [0, 0, 16, 16], "x": 7.5, "y": 9.5})
            self.assertEqual(point["reference"], {"object": left, "point": [7.0, 9.0]})
            self.assertEqual(point["generated"], {"object": right, "point": [7.0, 9.0]})
            isolated = session.request({"method": "viewStudy", "object": study, "index": 1})
            self.assertEqual(isolated["reference"], right)
            selected = session.request({"method": "imagePick", "object": right, "nativePath": "/layers/1", "studyProjection": "isolate",
                "imageRect": [0, 0, 16, 16], "imageExtent": [16, 16], "x": 5.0, "y": 5.0})
            self.assertEqual(selected["selection"]["nativePath"], "/layers/1")
            self.assertIsNone(selected["feature"])

    def test_changed_withheld_landmark_cannot_silently_render_as_registered(self):
        path, trust, study, _, _ = self.fixture(changed_landmark=True)
        with self.library.open(path, trustedKeys=trust) as session:
            before = session.request({"method": "viewState"})
            with self.assertRaises(Exception):
                session.request({"method": "viewStudy", "object": study, "index": 0, "mode": "overlay"})
            self.assertEqual(session.request({"method": "viewState"}), before)

    def test_registration_for_another_source_is_not_reused(self):
        path, trust, study, _, _ = self.fixture(wrong_source=True)
        with self.library.open(path, trustedKeys=trust) as session:
            with self.assertRaises(Exception):
                session.request({"method": "viewStudy", "object": study, "index": 0, "mode": "difference"})


class NativeStudyMotion(unittest.TestCase):
    _seed = _knowledge_fixture.PortableKnowledgeTests._seed
    _public = _knowledge_fixture.PortableKnowledgeTests._public
    setUp = _knowledge_fixture.PortableKnowledgeTests.setUp

    def test_paired_native_animations_seek_and_loop_against_their_signed_shared_clock(self):
        def clip(name, intervals, colors):
            frames = [{"durationMs": delay, "width": 16, "height": 16,
                "regions": [{"d": "M0 0 L16 0 L16 16 L0 16 Z", "fill": color}]}
                for delay, color in zip(intervals, colors)]
            return self.assembly.object(name, "motion:loop", {"title": name, "frames": frames, "loop": True})

        left = clip("reference-motion", [77, 146], ["#801020", "#107020"])
        right = clip("variation-motion", [105, 182], ["#102080", "#a08010"])
        study = self.assembly.object("motion-variation-study", "motion:study", {
            "comparisons": [{"reference": left, "generated": right,
                "alignment": {"offsetSeconds": {"numerator": 87, "denominator": 1000}}}]})
        self.assembly.object("asterion.profile", "asterion:profile", {
            "content": {"motion.variation": [study], "motion.loops": [left, right]}, "data": {}, "operations": {}})
        native = self.assembly.finish()
        exports = {**native["exports"], "asterion.profile": {"object": self.profile_id,
            "contract": ordinary_contract("future-regression", "profile", [], ["native"]),
            "policy": {}, "closureRoots": [{"table": "objects", "id": self.profile_id}]}}
        path = self.root / "native-motion-study-counterexample.asterion"
        trust = {self.namespace: [self._public]}
        self.library.construct({"construct": True, "edit": True, "path": str(path), "namespace": self.namespace, "profile": "K06",
            "signingKeyFile": str(self.key), "trustedKeys": trust, "records": native["records"], "chunks": native["chunks"],
            "exports": exports, "ownedRoots": native["ownedRoots"], "evidenceRoots": [], "validationReceipts": []})
        req = {"method": "viewStudy", "object": study, "index": 0, "operation": "animation-compare"}
        with self.library.open(path, trustedKeys=trust) as session:
            started = session.request({**req, "command": "play"})
            self.assertEqual((started["durationMs"], started["referenceTimeMs"], started["candidateTimeMs"]), (200, 0, 87))
            sought = session.request({**req, "command": "seek", "milliseconds": 157})
            self.assertEqual((sought["referenceTimeMs"], sought["candidateTimeMs"]), (157, 244))
            session.request({"method": "tick", "tick": 4})
            paused = session.request({**req, "command": "pause"})
            self.assertEqual((paused["timeMs"], paused["referenceTimeMs"], paused["candidateTimeMs"]), (7, 7, 94))
            session.request({"method": "tick", "tick": 5})
            before = session.request({"method": "viewState"})
            self.assertEqual(before["timeMs"], 7)
            with self.assertRaises(Exception):
                session.request({**req, "command": "seek", "milliseconds": 200})
            self.assertEqual(session.request({"method": "viewState"}), before)
            session.request({"method": "mediaSelect", "object": right, "playing": False})
            self.assertIsNone(session.request({"method": "viewState"})["animationStudyPair"])


class StudyPassAdmission(unittest.TestCase):
    def test_study_admission_requires_actual_layer_incidence(self):
        records = {"objects": {"source": {"payload": {"layers": [{"paths": [{"id": "actual"}]}]}}}}
        study = {"renderPasses": [{"reference": {"object": "source", "nativePath": "/layers/0", "projection": "isolate"}}], "evidence": ["actual-source-binding"]}
        self.assertEqual(native_study(study, records)["renderPasses"], study["renderPasses"])
        changed = deepcopy(study)
        changed["renderPasses"][0]["reference"]["nativePath"] = "/layers/1"
        with self.assertRaises(Exception):
            native_study(changed, records)
