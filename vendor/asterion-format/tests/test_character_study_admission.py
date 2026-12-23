"""Character study metadata must not become a content-category prerequisite."""
from copy import deepcopy
import unittest

from asterion.knowledge_character_semantic_publication import creator_clinical_port_program
from asterion.knowledge_providers import C, Program, _validate_program
from asterion.owned.contracts import OwnedFault
from asterion.owned.visual_knowledge_native import clinical_morphology_functions
from asterion.owned.wp04_d08_qualification import CLINICAL_DRAW, d08_clinical_steps, validate_d08_clinical


def study():
    original = {"namespace": "selected-character", "revision": "a" * 64,
                "signedManifestChunk": "b" * 64, "closureDigest": "c" * 64,
                "mechanism": "selected-character:read", "lease": "selected-read"}
    artwork = {"namespace": "drawing-producer", "revision": "d" * 64,
               "signedManifestChunk": "e" * 64, "closureDigest": "f" * 64,
               "operation": "produce/drawing/study", "decoderMechanism": "drawing-producer:decode"}
    return {"original": original, "artwork": artwork,
            "clip": {"method": "clipAttach", "namespace": original["namespace"],
                     "revision": original["revision"], "manifestChunk": original["signedManifestChunk"],
                     "policy": {"activeLease": original["lease"]}},
            "selection": {"schema": "asterion.native-clinical-morphology-selection/1",
                          "semanticDigest": "1" * 64,
                          "character": {"characterForm": "selected-form", "frame": "body-frame",
                                        "registeredPoseSha256": "2" * 64, "bareConfigurationSha256": "3" * 64},
                          "features": ["left-shoulder", "right-shoulder"]},
            "instruction": "Construct the selected anatomical study.", "seed": 7}


class CharacterStudyAdmission(unittest.TestCase):
    def test_purpose_is_optional_metadata_including_existing_saved_selections(self):
        for purpose in (None, "clinical-anatomical-study", "owner-selected-study",
                        "nonsexual-clinical-anatomical-study"):
            with self.subTest(purpose=purpose):
                request = study()
                if purpose is not None:
                    request["selection"]["purpose"] = purpose
                validate_d08_clinical(request)

    def test_changed_original_or_geometry_is_still_rejected(self):
        original = study()
        changed_revision = deepcopy(original)
        changed_revision["clip"]["revision"] = "4" * 64
        duplicate_feature = deepcopy(original)
        duplicate_feature["selection"]["features"] = ["left-shoulder", "left-shoulder"]
        changed_digest = deepcopy(original)
        changed_digest["selection"]["semanticDigest"] = "invalid"
        for request in (changed_revision, duplicate_feature, changed_digest):
            with self.subTest(request=request), self.assertRaises(OwnedFault):
                validate_d08_clinical(request)

    def test_generation_recipe_preserves_selected_content_without_a_purpose_label(self):
        request = study()
        request["instruction"] = "Use the selected costume, expression, action and composition."
        steps = d08_clinical_steps(request)
        original_read = next(row for row in steps if row["id"] == "d08-read-clinical-original")
        self.assertNotIn("purpose", original_read["request"]["inputs"]["request"])
        drawing = next(row for row in steps if row["id"] == CLINICAL_DRAW)
        self.assertEqual(drawing["request"]["inputs"]["instruction"], request["instruction"])
        self.assertEqual(drawing["request"]["inputs"]["clinicalMorphology"], request["selection"])

    def test_calibrated_cooperation_program_can_be_generated(self):
        _validate_program(Program(C(None), clinical_morphology_functions("drawing-producer")), set())

    def test_character_read_program_can_be_generated(self):
        _validate_program(creator_clinical_port_program(), set())


if __name__ == "__main__":
    unittest.main()
