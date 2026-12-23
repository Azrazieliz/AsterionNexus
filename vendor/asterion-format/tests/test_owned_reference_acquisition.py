"""Deferred actual numeric-camera and pixel-support regressions, unexecuted.

Authored mathematical observations test source authority and numeric behavior;
they do not supply trained reconstruction competence or empirical acceptance.
"""
from copy import deepcopy
from pathlib import Path
import os
import tempfile
import unittest
import uuid

from asterion.native_host import NativeLibrary
from asterion.knowledge_providers import Assembly,Program,ordinary_contract
from asterion.owned.contracts import Budget
from asterion.owned.creator import WorkItem
from asterion.owned.geometry_reference import fit_camera,measure
from asterion.owned.geometry_reference_native import functions
from asterion.owned.resolver_native import call,const,record


CAMERA={"minimumFitAnchors":6,"minimumHeldoutAnchors":2,"maximumFitRmsSigma":.001,"maximumHeldoutRmsSigma":.001,
    "minimumDepth":1e-8,"iterations":4,"huberSigma":3.,"eigenSweeps":64,"eigenTolerance":1e-13,"rankTolerance":1e-10,
    "affine":{"minimum_fit_anchors":4,"minimum_heldout_anchors":2,"minimum_covariance_determinant":1e-8,"maximum_fit_rms":.001,"minimum_axis_separation":.01}}
SURFACE={"iterations":12,"backtracking":12,"edgeWeight":.01,"priorWeight":.01,"huberSigma":3.,"minimumDepth":1e-8,"minimumDoubleArea":1e-10,
    "maximumStep":.1,"maximumDisplacement":1.,"gradientTolerance":1e-6,"maximumFitRmsSigma":.1,"maximumHeldoutRmsSigma":.1,"protected":[],"seams":[]}
POLICY={"maximum_anchors":32,"patch_radius":2,"anchor_holdout_stride":4,"surface_holdout_stride":3,"maximum_label_bytes":128,
    "minimum_patch_energy":.01,"minimum_confidence":.5,"sigma_floor_pixels":.1,"maximum_patch_spread":4.,"camera":CAMERA,"surface":SURFACE,
    "decode_policy":"test-only","calibration":{"revision":"authored-numeric-fixture","evidence":["authored-mathematical-support"],"independent":True,"confidence":{"temperature":1.,"offset":0.}}}


def camera_pairs(perspective=True):
    matrix=[[2.,.1,.2,3.],[.2,2.,.1,4.],[.05,.08,1.,1.]] if perspective else [[2.,.1,.2,3.],[.2,2.,.1,4.],[0.,0.,0.,1.]]
    rows=[]
    for x in (-1.,0.,1.):
        for y in (-1.,0.,1.):
            for z in (2.,3.,4.):
                point=[x,y,z];h=[sum(a*b for a,b in zip(row,[*point,1.])) for row in matrix]
                rows.append({"point":point,"image":[h[0]/h[2],h[1]/h[2]],"sigma":[.1,.1]})
    return [row for i,row in enumerate(rows) if i%4],[row for i,row in enumerate(rows) if not i%4]


def view(flat=False):
    values=[]
    for channel in range(3):
        for y in range(17):
            for x in range(17):values.append(0. if flat else (1. if x>=8 and y>=8 else -1.))
    return {"pixels":{"shape":[1,3,17,17],"values":values},"reference":{"handle":{"id":"authored-original"},"sha256":"01"*32,"native":{"width":17,"height":17}}}


ANCHOR={"component":"surface","vertex":0,"visibility":"visible","feature":"corner","image":[8.5/17,8.5/17],"sigma":[.01,.01],"confidence":.9,"reason":"authored-support"}


class ReferenceAcquisition(unittest.TestCase):
    def camera(self,fit,held,model):return fit_camera(fit,held,model,CAMERA,Budget(32<<20,100_000_000,32<<20))
    def measured(self,source,anchor):return measure(source,anchor,POLICY,Budget(32<<20,100_000_000,32<<20))

    def test_projective_and_affine_cameras_use_actual_disjoint_observation_pairs(self):
        for model in ("perspective","affine"):
            fit,held=camera_pairs(model=="perspective");result=self.camera(fit,held,model)
            self.assertEqual(result["state"],"fitted");self.assertLess(result["fitRmsSigma"],.001);self.assertLess(result["heldoutRmsSigma"],.001)
            self.assertFalse(result["physicalIntrinsicsEstablished"]);self.assertFalse(result["calibrationEstablished"])

    def test_independent_camera_holdout_cannot_be_optimized_away(self):
        fit,held=camera_pairs();changed=deepcopy(held);changed[0]["image"][0]+=100
        result=self.camera(fit,changed,"perspective")
        self.assertEqual(result["state"],"unresolved");self.assertIn("reprojection",result["reason"])

    def test_degenerate_spatial_evidence_stays_explicit(self):
        rows=[{"point":[i,0,2],"image":[i/2,1],"sigma":[.1,.1]} for i in range(12)]
        self.assertEqual(self.camera(rows[:8],rows[8:],"perspective")["state"],"unresolved")

    def test_actual_pixel_support_distinguishes_visible_signal_from_predictions(self):
        measured=self.measured(view(),ANCHOR)
        self.assertEqual(measured["state"],"measured-image-support");self.assertEqual(measured["source"]["handle"],{"id":"authored-original"})
        self.assertFalse(measured["canonicalFact"])
        self.assertEqual(self.measured(view(True),ANCHOR)["state"],"unsupported")
        self.assertEqual(self.measured(view(),{**ANCHOR,"visibility":"occluded"})["state"],"occluded")


class NativeReferenceAcquisition(ReferenceAcquisition):
    def setUp(self):
        self.assertIn("ASTERION_NATIVE_LIBRARY",os.environ,"An explicitly authorized native build must be supplied separately.")
        self.library=NativeLibrary(os.environ["ASTERION_NATIVE_LIBRARY"]);self.directory=tempfile.TemporaryDirectory();self.addCleanup(self.directory.cleanup)
        self.root=Path(self.directory.name);self.namespace=str(uuid.uuid4());self.key=self.root/"test-key"
        self.key.write_bytes(bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"))
        self.trust={self.namespace:["d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"]}

    def evaluate(self,expression):
        item=WorkItem("authored-reference-camera","E03","original",None,(),self.namespace,"test",("actual-numeric-support",),
            {"export_policy":{},"maximum_input_bytes":32<<20},1)
        assembly=Assembly(item,Budget(512<<20,1_000_000_000,512<<20),self.namespace)
        assembly.program("regression",Program(record(value=expression),functions(POLICY)),ordinary_contract("regression","reference-camera",[],["value"]))
        native=assembly.finish();path=self.root/(str(uuid.uuid4())+".asterion")
        self.library.construct({"construct":True,"edit":True,"path":str(path),"namespace":self.namespace,"profile":"E03","signingKeyFile":str(self.key),
            "trustedKeys":self.trust,"records":native["records"],"chunks":native["chunks"],"exports":native["exports"],"ownedRoots":native["ownedRoots"],"evidenceRoots":[],"validationReceipts":[]})
        with self.library.open(path,trustedKeys=self.trust,compute=True) as session:
            return session.request({"method":"nativeInvoke","operation":"regression","inputs":{},"budget":{"work":100_000_000,"read_bytes":32<<20,"memory_bytes":256<<20,"output_bytes":8<<20,"depth":256,"branches":1_000_000}})["result"]["value"]

    def camera(self,fit,held,model):
        return self.evaluate({"op":"geometry.fit-camera","fit":const(fit),"heldout":const(held),"model":const(model),"policy":const(CAMERA)})
    def measured(self,source,anchor):return self.evaluate(call("reference.measure",const(source),const(anchor)))

    def test_camera_override_cannot_substitute_an_unrelated_original(self):
        asset={"components":[{"id":"surface","vertices":[[0,0,1]],"triangles":[]}]}
        proposal={"view":0,"model":"affine","anchors":[ANCHOR]}
        override={"source":{"id":"different-original"},"matrix":[[1,0,0,0],[0,1,0,0],[0,0,0,1]]}
        with self.assertRaises(Exception) as failed:
            self.evaluate(call("reference.view",const(asset),const(view()),const(proposal),const(override)))
        self.assertIn("calibrated-camera-must-name-the-actual-original",str(failed.exception))
