"""Future D29 source regressions; physical and runtime acceptance are separate."""
from copy import deepcopy

import pytest

from asterion.owned.contracts import OwnedFault
from asterion.owned.wp04_equipment_view_observation import equipment_observation_steps, validate_equipment_request


def test_two_real_atlas_selections_bind_both_decoded_viewport_captures():
    pointers=["/sections/0/cards/5/id","/sections/0/cards/6/id"]
    picks={"first":[320,320,165,148],"second":[320,320,144,157]}
    illustration_picks={"first":[160,240,20,50],"second":[240,160,40,60]}
    steps,readers=equipment_observation_steps(pointers,picks,illustration_picks)
    request={"wp04EquipmentObservation":{"cardPointers":pointers,"picks":picks,"imagePicks":illustration_picks},
        "experiments":{"candidate":{"schema":"asterion.native-experiment/1","immutableReceivers":["character"],"steps":steps}},
        "outputObservations":{"candidate":readers}}
    frozen={"fixtures":["D29"],"profile":"K01"}
    assert validate_equipment_request(request,frozen,expected_binding=True)
    by_id={row["id"]:row for row in steps}
    assert by_id["d29-second-select"]["request"]["object"]=={"observedStep":"d29-atlas","pointer":pointers[1]}
    assert by_id["d29-second-pick"]["request"]["object"]=={"observedStep":"d29-second-select","pointer":"/content/mesh/id"}
    assert by_id["d29-second-illustration-pick"]["request"]["object"]=={"observedStep":"d29-second-select","pointer":"/content/illustration/id"}
    assert by_id["d29-second-illustration-pick"]["request"]["imageExtent"]==[240,160]
    assert by_id["d29-second-feature"]["request"]["feature"]=={"observedStep":"d29-second-pick","pointer":"/feature"}
    assert by_id["d29-second-orbited"]["kind"]=="captureFrame"

    forged=deepcopy(request)
    forged["experiments"]["candidate"]["steps"][1]["request"]["object"]="forged"
    with pytest.raises(OwnedFault,match="sequence was replaced"):
        validate_equipment_request(forged,frozen,expected_binding=True)
    forged=deepcopy(request)
    forged["outputObservations"]["candidate"]["d29-second-orbited"]["maximumPixels"]-=1
    with pytest.raises(OwnedFault,match="sequence was replaced"):
        validate_equipment_request(forged,frozen,expected_binding=True)
    with pytest.raises(OwnedFault,match="requires the actual source experiment"):
        validate_equipment_request({},frozen,expected_binding=True)


def test_equipment_correspondence_observer_discriminates_copied_other_asset_relations():
    from asterion.owned.contracts import Budget
    from asterion.owned.wp04_equipment_view_observation import _feature_links
    budget=Budget(1<<20,100_000,1<<20)
    mesh={"id":"own:3d"}
    vector={"id":"own:2d","native":{"paths":[{"id":"trim"}]},
        "palette":{"native":{"swatches":[{"feature":"own:trim","rgb":[55,75,95]}]}}}
    steps={"correspondence":{"correspondences":[
        {"feature":"own:trim","representation":"own:3d","locator":{"kind":"triangle-barycentric","triangle":1}},
        {"feature":"own:trim","representation":"own:2d","locator":{"kind":"path-point","path":"/paths/0","id":"trim"}}]}}
    witness={"triangle":1,"vectorPath":"/paths/0","vectorPathId":"trim"}
    _feature_links(steps,mesh,vector,"own:trim",witness,{"triangle":1},budget)
    copied=deepcopy(steps)
    copied["correspondence"]["correspondences"][1]["representation"]="other:2d"
    with pytest.raises(OwnedFault,match="both exact independent representations"):
        _feature_links(copied,mesh,vector,"own:trim",witness,{"triangle":1},budget)
    swapped=deepcopy(vector)
    swapped["palette"]["native"]["swatches"][0]["feature"]="other:trim"
    with pytest.raises(OwnedFault,match="same exact selected feature"):
        _feature_links(steps,mesh,swapped,"own:trim",witness,{"triangle":1},budget)


# This is a future real runtime fixture, not a substitute for owner D29
# qualification. Only an authorized compiled native library may run it.
from io import BytesIO
import unittest

from asterion.knowledge_providers import ordinary_contract
import test_knowledge_portable as _portable_test_host


class NativeEquipmentCardSwitch(unittest.TestCase):
    _seed=_portable_test_host.PortableKnowledgeTests._seed
    _public=_portable_test_host.PortableKnowledgeTests._public
    setUp=_portable_test_host.PortableKnowledgeTests.setUp

    def test_selecting_the_second_exact_pair_clears_old_surface_and_draws_its_own_swatch(self):
        from PIL import Image

        assembly=self.assembly
        cards=[]
        features={}
        edges=[]
        expected=[
            ("engraved trim",[160,32,55],[[0,0,0],[1,0,0],[0,1,0]],[[0,1,2]]),
            ("raised inlay",[33,83,151],[[0,0,0],[1,0,0],[0,1,0],[0,0,1]],[[0,2,1],[0,1,3],[0,3,2],[1,2,3]])]
        for i,(name,rgb,vertices,faces) in enumerate(expected):
            feature=assembly.object(f"equipment-feature/{i}","character:feature",
                {"role":"independent-equipment-feature","name":name,"native":{"position":[0.25,0.25,0.0]}})
            features[feature]={"role":"independent-equipment-feature","name":name,"native":{"position":[0.25,0.25,0.0]}}
            mesh=assembly.object(f"equipment-mesh/{i}","native:representation",{"title":name,
                "vertices":vertices,"faces":faces,"material":{"baseColorFactor":[v/255 for v in rgb]+[1.0]},
                "semanticBindings":[{"node":0,"primitive":0,"triangle":0,"target":feature}]})
            plate=assembly.object(f"equipment-plate/{i}","native:representation",{"width":16,"height":16,
                "kind":"native-illustration","independent":True,
                "paths":[{"id":"outline","points":[[2,2],[14,2],[8,14]],"closed":True,"fill":[v/255 for v in rgb]+[1.0]}],
                "palette":[{"id":"swatch","label":name,"rgb":rgb}]+([
                    {"id":f"secondary-{n}","label":f"Extra colour {n}","rgb":[211,120,59]}
                    for n in range(7)] if i==0 else []),"legend":[{"text":"Original "+name}]+(
                    [{"text":"Measured upper strip"},{"text":"Back seam and recess"},{"text":"Visible inside border"}] if i==1 else [])})
            card=assembly.object(f"equipment/{i}","native:representation",{"title":name,
                "isolation":{"includesCharacterBody":False},"representations":{"2d":plate,"3d":mesh}})
            for rep,locator in ((mesh,{"kind":"triangle-barycentric","triangle":0,"barycentric":[0.5,0.25,0.25]}),
                (plate,{"kind":"point","coordinateSpace":"pixels","point":[2,2],"tolerance":2,"swatch":"swatch",
                    "path":"/paths/0","id":"outline","index":0})):
                edges.append({"feature":feature,"representation":rep,"locator":locator,
                    "scope":"independent-equipment-original-registration"})
            assembly.record("relations",f"equipment-registration/{i}","character:independent-equipment-registration",
                {"subject":feature,"ports":{"plate":plate,"mesh":mesh}})
            cards.append((card,plate,mesh,feature))

        assembly.object("subject/model", "native:representation", {
            "vertices": [[0, 0, 0], [0, 2, 0], [1, 1, 1], [1, 1, -1]],
            "faces": [[0, 2, 1], [0, 1, 3], [0, 3, 2], [1, 2, 3]],
        }, role="character.model")
        for role, points, rgb in (
            ("canonical", [[1, 1], [13, 1], [7, 13]], [76, 80, 95]),
            ("clinical", [[3, 2], [13, 6], [3, 13]], [118, 110, 97]),
            ("details", [[2, 5], [12, 4], [10, 12]], [85, 104, 119]),
        ):
            assembly.object(f"subject/{role}", "native:representation", {
                "kind": "native-illustration", "independent": True, "width": 16, "height": 16,
                "paths": [{"id": role, "points": points, "closed": True,
                           "fill": [component / 255 for component in rgb] + [1.0]}],
                "palette": [{"id": role, "label": role, "rgb": rgb}],
                "legend": [{"text": f"Authored subject {role}"}],
            }, role=f"character.{role}")
        canonical = "authored-equipment-fixture"
        assembly.object("subject/identity", "character:identity", {
            "canonicalForm": canonical, "name": "Authored equipment subject",
            "voice": {"availability": {
                "schema": "asterion.character-vocal-availability/1",
                "canonicalIdentity": canonical, "scope": "currently-retained-authorized-knowledge",
                "state": "missing-evidence", "sampleObjects": [], "mechanismObjects": [],
                "sampleCount": 0, "playbackAvailable": False, "identityRealizationAvailable": False,
                "identityMechanism": None, "constructionComplete": False,
                "missingObligations": [
                    {"role": "character.voice.samples", "state": "missing-evidence"},
                    {"role": "character.voice.mechanisms", "state": "not-acquired"},
                ],
            }},
        }, role="character.identity")
        assembly.content["character.equipment"] = [card for card, _, _, _ in cards]
        assembly.content["character.voice.samples"] = []
        assembly.content["character.voice.mechanisms"] = []
        assembly.object("asterion.profile", "asterion:profile", {
            "content": assembly.content,
            "data": {"character": {"features": features, "correspondences": edges}},
            "operations": {},
        })
        native=assembly.finish()
        profile_export={"object":self.profile_id,"contract":ordinary_contract("future-regression","profile",[],["native"]),
            "policy":{},"closureRoots":[{"table":"objects","id":self.profile_id}]}
        path=self.root/"equipment-card-regression.astk"
        trust={self.namespace:[self._public]}
        self.library.construct({"construct":True,"edit":True,"path":str(path),"namespace":self.namespace,"profile":"K01",
            "signingKeyFile":str(self.key),"trustedKeys":trust,"records":native["records"],"chunks":native["chunks"],
            "exports":{**native["exports"],"asterion.profile":profile_export},"ownedRoots":native["ownedRoots"],
            "evidenceRoots":[],"validationReceipts":[]})
        with self.library.open(path,trustedKeys=trust) as session:
            raw_meshes=[]
            for i,(card,plate,mesh,feature) in enumerate(cards):
                value=session.request({"method":"viewSelect","object":card,"feature":feature,"pane":"representation"})
                self.assertEqual(value["selection"]["object"],card)
                self.assertEqual(value["content"]["illustration"]["id"],plate)
                self.assertEqual(value["content"]["mesh"]["id"],mesh)
                options=session.request({"method":"viewMenu","object":card})["nativeMenu"]["options"]
                self.assertTrue(any(row["request"]["method"]=="viewOrbit" for row in options))
                self.assertTrue(any(row["request"].get("object")==plate for row in options))
                self.assertTrue(any(row["request"].get("object")==mesh for row in options))
                picked=session.request({"method":"imagePick","object":plate,"pairedAsset":card,
                    "imageRect":[0,0,16,16],"imageExtent":[16,16],"x":2,"y":2})
                self.assertEqual(picked["pairedAsset"],card)
                self.assertEqual(picked["selection"]["object"],plate)
                self.assertEqual(picked["selection"]["feature"],feature)
                self.assertEqual(session.request({"method":"viewState"})["selected"]["object"],card)
                with self.assertRaises(Exception):
                    session.request({"method":"imagePick","object":cards[1-i][1],"pairedAsset":card,
                        "imageRect":[0,0,16,16],"imageExtent":[16,16],"x":2,"y":2})
                self.assertEqual(session.request({"method":"viewState"})["selected"]["object"],card)
                self.assertEqual({row["representation"] for row in value["correspondence"]["correspondences"]},{plate,mesh})
                self.assertTrue(value["featureRelations"])
                info=session.request({"method":"sceneDescribe","object":mesh})
                self.assertEqual(info["triangles"],len(expected[i][3]))
                with Image.open(BytesIO(session.frame(720,780))) as frame:
                    self.assertEqual(frame.convert("RGBA").getpixel((46,608 if i==0 else 606)),tuple(expected[i][1])+(255,))
                    raw_meshes.append(frame.crop((376,174,675,604)).tobytes())
                state=session.request({"method":"viewState"})
                self.assertEqual(state.get("isolation",[]),[])
                self.assertEqual(state.get("palettePage",0),0)
                self.assertEqual(state.get("legendPage",0),0)
                if i==1:
                    with Image.open(BytesIO(session.frame(720,780))) as frame:
                        first_legend=frame.crop((35,641,328,681)).tobytes()
                    session.request({"method":"viewPalette","object":card,"legendPage":1})
                    with Image.open(BytesIO(session.frame(720,780))) as frame:
                        self.assertNotEqual(first_legend,frame.crop((35,641,328,681)).tobytes())
                if i==0:
                    session.request({"method":"viewPalette","object":card,"page":1})
                    with Image.open(BytesIO(session.frame(720,780))) as frame:
                        self.assertEqual(frame.convert("RGBA").getpixel((46,608)),(211,120,59,255))
                    with self.assertRaises(Exception):
                        session.request({"method":"viewPalette","object":cards[1][0],"page":1})
                    session.request({"method":"viewIsolate","isolation":[{"node":0,"primitive":0}]})
                    self.assertEqual(session.request({"method":"viewState"})["isolation"],[{"node":0,"primitive":0}])
            self.assertNotEqual(raw_meshes[0],raw_meshes[1])
