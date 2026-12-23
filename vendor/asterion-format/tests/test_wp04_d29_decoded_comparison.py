"""Authored source-only D29 observer checks; not an enrolled K01 trial."""
from hashlib import sha256
from io import BytesIO
import unittest

from PIL import Image

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.conventional_observation import _frames
from asterion.owned.ownership import MemoryOwner
from asterion.owned.wp04_d29_equipment_qualification import (
    METRICS, _requirements, compile_equipment_qualification,
)
from asterion.owned.wp04_equipment_view_observation import _frame


class D29DecodedComparisonTests(unittest.TestCase):
    def test_signed_d29_binds_decoded_png_comparison_as_a_worked_observation(self):
        owner = "293ef409-0774-426e-b38e-e2f83054d12d"
        probes = {"plate":[100,100,[21,63,69,255]], "palette":[100,200,[7,8,9,255]],
                  "mesh":[400,100,[31,73,79,255]], "orbit":[400,100,[41,83,89,255]]}
        cases = ("first", "second")
        compiled = compile_equipment_qualification(
            card_pointers=["/sections/2/cards/4/id","/sections/2/cards/5/id"],
            picks={case:[100,100,30,30] for case in cases},
            image_picks={case:[100,100,20,20] for case in cases},
            source={"namespace":owner,"revision":"a"*64,"signedManifestChunk":"b"*64,
                    "closureDigest":"c"*64,"objects":{case:{role:{
                        "identity":f"{owner}:fixture-{case}-{role}","payloadSha256":"a"*64}
                        for role in ("card","plate","mesh")} for case in cases}},
            views={case:{"feature":case,**probes} for case in cases}, export_policy={},max_input_bytes=1<<20)
        worked, metrics = _requirements(compiled["request"])
        self.assertEqual(worked["decoded_comparison"], "actual_effects")
        self.assertEqual(metrics["actual_effects"], METRICS["actual_effects"])
        instrument = next(row["specification"] for row in compiled["independent_measurements"]
                          if row["specification"]["metric"] == metrics["actual_effects"])
        self.assertIn({"actual":"/decoded_comparison","truth":"/decodedComparison","relation":"equal"}, instrument["checks"])
        self.assertEqual(compiled["truth"]["wp04EquipmentEnrollment"]["decodedComparison"][0],
                         {"case":"first","mediaType":"image/png","extent":[720,780],
                          "paired":{"plate":[21,63,69,255],"palette":[7,8,9,255],"mesh":[31,73,79,255]},
                          "orbited":{"mesh":[41,83,89,255]}})

    def test_viewport_observer_needs_real_independent_png_and_complete_decoded_plane(self):
        role = "d29-first-paired"
        with BytesIO() as raw, Image.new("RGBA",(720,780),(21,63,69,255)) as image:
            image.save(raw,format="PNG")
            png=raw.getvalue()
        digest=sha256(png).hexdigest()
        capture = {"observation":{"operation":"actual_native_frame","file":"character"},
                   "result":{"sha256":digest}}
        source = {"namespace":"character", "revision":"b"*64}
        budget=Budget(32<<20,32<<20,32<<20)
        with MemoryOwner(budget) as owner:
            decoded=_frames(png,"image/png",{"maximumFrames":1,"maximumPixels":720*780},budget,owner)
            frame=decoded["frames"][0]
            record={"identity":role,"mediaType":"image/png","sha256":digest,**source,"decoded":decoded}
            self.assertIs(_frame("first","paired",{role:capture},{role:record},source),frame)
            self.assertEqual(frame["rgba"][:4],bytes([21,63,69,255]))
            for change in ({"mediaType":"image/apng"},{"sha256":None},{"decoded":None},
                           {"decoded":{**decoded,"decoder":"claimed"}},
                           {"decoded":{**decoded,"envelope":{**decoded["envelope"],"plays":0,"frames":[{}]}}},
                           {"decoded":{**decoded,"frames":[{**frame,"rgba":b"\x00"}]}}):
                with self.subTest(field=next(iter(change))):
                    with self.assertRaises(OwnedFault):
                        _frame("first","paired",{role:capture},{role:record | change},source)


if __name__ == "__main__":
    unittest.main()
