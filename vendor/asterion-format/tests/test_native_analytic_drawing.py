"""Future actual native anatomy/drawing regressions; never an acquired model.

These authored mathematical states exercise the retained equations and real
PNG codec only after a separately authorized native build is supplied. They do
not establish acquired anatomy breadth, visual quality or product acceptance.
"""
from copy import deepcopy
from io import BytesIO
from pathlib import Path
import math
import os
import tempfile
import unittest
import uuid

from asterion.native_host import NativeLibrary
from asterion.knowledge_providers import Assembly,Program,ordinary_contract,C,V,G,A,R,L,Map,Fold,Concat,Call
from asterion.owned.contracts import Budget
from asterion.owned.creator import WorkItem
from asterion.owned.illustration_native import drawing_functions
from asterion.owned.production_native import native_invocation


PROFILE={"maximumVariables":2,"maximumJoints":4,"maximumPatches":4,"maximumStations":4,"maximumCurves":4,"maximumControls":8,
    "maximumMaterials":4,"maximumLights":4,"maximumConstraints":8,"maximumCandidates":4,"maximumLabelBytes":80,
    "radialSamples":8,"longitudinalSamples":3,"maximumVisiblePieces":256,"maximumCurveFitSteps":16,
    "finiteDifferenceStep":1e-4,"minimumLength":1e-4,"minimumRadius":1e-5,"projectionTolerance":1e-10,
    "inverseDepthTolerance":1e-10,"orthographicDepthTolerance":1e-10,"minimumProjectedArea":1e-10,
    "curveFitTolerance":.2,"maximumContourCurvature":100.,"anatomyAngleTolerance":1e-6,"anatomyLengthTolerance":1e-6,"anatomyRatioTolerance":1e-6,"softCostSlack":.1,
    "decodePolicy":"authored-regression-policy","frame":"drawing-world","units":"m",
    "anatomy":{"jointRules":[{"roles":[],"parentRoles":[],"allowRoot":True,"rotationMinimum":[-math.pi]*3,"rotationMaximum":[math.pi]*3}],
        "shapeRules":[{"roles":[],"lengthRange":[.001,100.],"radiusRange":[.0001,10.],"slendernessRange":[.001,1000.]}]},
    "defaultStyle":{"contours":{"cameraTolerance":1e-8,"creaseRadians":1.,"classOrder":["silhouette","material","crease"],"roles":[]},
        "stroke":{"roles":[],"widthKnots":[[0.,1.],[1.,1.]],"widthInterpolation":"linear","color":[0.,0.,0.,1.],
            "curveSampling":{"positionTolerance":.01,"arcLengthTolerancePerCurve":.02,"maximumSubdivisions":256,"maximumDepth":16}}},
    "solver":{"iterations":20,"lineSearchSteps":16,"damping":1e-6,"stepTolerance":1e-9},
    "continuation":{"maximumStepsPerActivation":32,"maximumRetainedPrimitives":4096}}


def scalar(value):return {"constant":value}
def vector(value):return [scalar(x) for x in value]
def joint(identity,parent,position,rotation=(0.,0.,0.)):
    return {"id":identity,"role":identity,"feature":None,"parent":parent,"translation":vector(position),"rotation":vector(rotation)}
def station(position,radius=.2,slope=0.):
    return {"position":position,"radiusX":scalar(radius),"radiusZ":scalar(radius),"centerX":scalar(0.),"centerZ":scalar(0.),
        "radiusXSlope":scalar(slope),"radiusZSlope":scalar(slope),"centerXSlope":scalar(0.),"centerZSlope":scalar(0.)}
def state():
    return {"parameters":[],"joints":[joint("body",-1,(0.,0.,3.))],
        "patches":[{"id":"body-surface","role":"body","feature":None,"joint":0,"length":scalar(1.),"profile":[station(0.),station(1.)],"material":0,"caps":True}],
        "materials":[{"id":"red-pigment","bands":[{"upper":100.,"color":[.8,.1,.1,1.],"role":"body-color"}],"ambient":.5,"diffuse":.5,"specular":0.,"exponent":8.,"rim":0.,"rimExponent":2.,"opacity":1.}],
        "lights":[],"curves":[],"camera":{"projection":"perspective","origin":vector((0.,0.,0.)),"rotation":vector((0.,0.,0.)),
            "focalPixels":scalar(32.),"pixelsPerUnit":scalar(16.),"principalPoint":vector((32.,48.)),"near":.1,"far":100.},
        "constraints":[],"background":[0.,0.,0.,0.],"purpose":"authored-mathematical-regression"}


class NativeAnalyticDrawing(unittest.TestCase):
    def setUp(self):
        self.assertIn("ASTERION_NATIVE_LIBRARY",os.environ,"An explicitly authorized native build must be supplied separately.")
        self.library=NativeLibrary(os.environ["ASTERION_NATIVE_LIBRARY"]);self.directory=tempfile.TemporaryDirectory();self.addCleanup(self.directory.cleanup)
        self.root=Path(self.directory.name);self.namespace=str(uuid.uuid4());self.key=self.root/"test-key"
        self.key.write_bytes(bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"))
        self.trust={self.namespace:["d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"]}

    def evaluate(self,expression,*,export=False):
        item=WorkItem("authored-native-drawing","E01","original",None,(),self.namespace,"test",("actual-mathematical-drawing",),{"export_policy":{},"maximum_input_bytes":32<<20},1)
        assembly=Assembly(item,Budget(512<<20,2_000_000_000,512<<20),self.namespace)
        if export:
            codec=assembly.program("encode",{"schema":"asterion.codec/1","format":"png","input":"media","layout":"native-illustration"},
                ordinary_contract("regression","png",["media"],["bytes","mime","sha256","format"]),kernel="media.encode")
            expression=native_invocation(self.namespace,codec,R(media=expression))
        assembly.program("regression",Program(R(value=expression),drawing_functions(PROFILE,[64,64])),ordinary_contract("regression","drawing",["protectedFeatures","seed"],["value"]))
        native=assembly.finish();path=self.root/(str(uuid.uuid4())+".asterion")
        self.library.construct({"construct":True,"edit":True,"path":str(path),"namespace":self.namespace,"profile":"E01","signingKeyFile":str(self.key),
            "trustedKeys":self.trust,"records":native["records"],"chunks":native["chunks"],"exports":native["exports"],"ownedRoots":native["ownedRoots"],"evidenceRoots":[],"validationReceipts":[]})
        with self.library.open(path,trustedKeys=self.trust,compute=True) as session:
            return session.request({"method":"nativeInvoke","operation":"regression","inputs":{"protectedFeatures":[],"seed":1},
                "budget":{"work":1_000_000_000,"read_bytes":64<<20,"memory_bytes":512<<20,"output_bytes":64<<20,"depth":512,"branches":10_000_000}})["result"]["value"]

    def test_articulation_moves_actual_child_frames(self):
        actual=state();actual["joints"]=[joint("root",-1,(0.,0.,0.),(0.,0.,math.pi/2)),joint("child",0,(1.,0.,0.))]
        rows=self.evaluate(Call("drawing.joints",C([0.,0.]),C(actual)))
        self.assertAlmostEqual(rows[1]["origin"][0],0.,places=12);self.assertAlmostEqual(rows[1]["origin"][1],1.,places=12)

    def test_locked_parameters_preserve_exact_source_quantity(self):
        actual=state();actual["parameters"]=[{"id":"protected-length","initial":-.5,"minimum":0.,"maximum":4.,"units":"m","frame":"drawing-world","locked":True}]
        self.assertEqual(self.evaluate(Call("drawing.scalar",C({"variable":0}),C([1.,0.]),C(actual))),1.)

    def test_cubic_profile_uses_actual_derivative_controls(self):
        actual=state();patch=actual["patches"][0];patch["profile"]=[station(0.,.1,.3),station(1.,.2,-.2)]
        result=self.evaluate(Call("drawing.profile",C(patch),C(.5),C([0.,0.]),C(actual)))
        self.assertAlmostEqual(result["radiusX"],.2125,places=12)
        extrema=self.evaluate(Call("drawing.cubic-extrema",C([0.,1.,1.,0.])))
        self.assertAlmostEqual(max(extrema),.75,places=12)

    def test_actual_front_depth_subtraction_handles_full_occlusion(self):
        back={"id":"back","polygon":[[0.,0.],[8.,0.],[0.,8.]],"depthPlane":[0.,0.,.2]}
        front={"id":"front","polygon":back["polygon"],"depthPlane":[0.,0.,.4]}
        self.assertEqual(self.evaluate(Call("drawing.paint.visible",C(back),C([back,front]))),[])
        self.assertEqual(self.evaluate(Call("drawing.paint.visible",C(front),C([back,front]))),[front["polygon"]])

    def test_translucent_foreground_retains_actual_back_paint(self):
        back={"id":"back","polygon":[[0.,0.],[8.,0.],[0.,8.]],"depthPlane":[0.,0.,.2],"opacity":1.,"occludes":True}
        front={"id":"front","polygon":back["polygon"],"depthPlane":[0.,0.,.4],"opacity":.4,"occludes":False}
        pieces=self.evaluate(Call("drawing.paint.partition",C(back),C([back,front])))
        self.assertEqual(pieces,[{"polygon":back["polygon"],"frontCount":1}])
        self.assertEqual(self.evaluate(Call("drawing.paint.partition",C(front),C([back,front]))),[{"polygon":front["polygon"],"frontCount":0}])

    def test_capsule_bound_and_segment_distance_are_actual_geometry(self):
        left={"a":[0.,0.,0.],"b":[1.,0.,0.]};right={"a":[0.,2.,0.],"b":[1.,2.,0.]}
        self.assertAlmostEqual(self.evaluate(Call("drawing.segment-distance",C(left),C(right))),2.,places=12)

    def test_independent_planar_artwork_needs_no_spatial_body(self):
        actual=state();actual.update(joints=[],patches=[],materials=[],curves=[{"id":"planar","role":"gesture","feature":None,"commands":[{"op":"move","point":vector((2.,2.))},
            {"op":"cubic","control1":vector((12.,2.)),"control2":vector((12.,12.)),"point":vector((2.,12.))}],"fill":[0.,0.,0.,0.],"strokeColor":[0.,0.,0.,1.],"width":1.,"closed":False,"layer":0,"space":"independent-planar"}])
        result=self.evaluate(Call("drawing.materialize",C([0.,0.]),C(actual)))
        self.assertEqual(result["parts"],[]);self.assertEqual(result["layers"][0]["paths"][0]["commands"][1]["control1"],[12.,2.])

    def test_actual_contact_solve_and_explicit_conflict(self):
        actual=state();actual.update(patches=[],curves=[],materials=[],parameters=[{"id":"x","initial":-1.,"minimum":0.,"maximum":10.,"units":"m","frame":"drawing-world"}],
            joints=[joint("fixed",-1,(0.,0.,0.)),joint("moving",0,(0.,0.,0.))])
        actual["joints"][1]["translation"][0]={"variable":0}
        rule={"id":"contact","kind":"contact","hard":True,"tolerance":1e-4,"weight":1.,"frame":"drawing-world","authority":"authored-regression","scope":"actual-contact",
            "left":{"joint":1,"point":vector((0.,0.,0.))},"right":{"joint":0,"point":vector((3.,0.,0.))}}
        actual["constraints"]=[rule]
        solved=self.evaluate(Call("drawing.solve/solve",C(actual),C({})))
        self.assertEqual(solved["state"],"native-hard-obligations-satisfied")
        self.assertAlmostEqual(solved["native"]["joints"][1]["origin"][0],3.,places=4)
        other=deepcopy(rule);other["id"]="conflict";other["right"]["point"][0]=scalar(7.);actual["constraints"].append(other)
        self.assertEqual(self.evaluate(Call("drawing.solve/solve",C(actual),C({})))["state"],"unresolved-continuous-construction")

    def test_constructed_anatomy_and_paint_reach_independent_png_bytes(self):
        from PIL import Image
        native=Call("drawing.paint.finish",Call("drawing.materialize",C([0.,0.]),C(state())))
        result=self.evaluate(native,export=True)["result"]
        decoded=Image.open(BytesIO(bytes(result["bytes"]["nativeBytes"]))).convert("RGBA")
        self.assertEqual(decoded.size,(64,64));self.assertTrue(any(pixel[3]>0 for pixel in decoded.getdata()))

    def test_retained_numerical_iterations_match_actual_uninterrupted_solution(self):
        actual=state();actual.update(patches=[],curves=[],materials=[],parameters=[{"id":"x","initial":-1.,"minimum":0.,"maximum":10.,"units":"m","frame":"drawing-world"}],
            joints=[joint("fixed",-1,(0.,0.,0.)),joint("moving",0,(0.,0.,0.))])
        actual["joints"][1]["translation"][0]={"variable":0}
        actual["constraints"]=[{"id":"contact","kind":"contact","hard":True,"tolerance":1e-4,"weight":1.,"frame":"drawing-world","authority":"authored-regression","scope":"actual-contact",
            "left":{"joint":1,"point":vector((0.,0.,0.))},"right":{"joint":0,"point":vector((3.,0.,0.))}}]
        uninterrupted=self.evaluate(Call("drawing.solve/solve-bound",C(actual),C({})))
        retained=self.evaluate(Call("drawing.solve/begin-bound",C(actual),C({})))
        history=[]
        while not retained["stopped"] and retained["iterations"]<PROFILE["solver"]["iterations"]:
            history.append(deepcopy(retained))
            # evaluate opens a new signed native package/session. No Python VM
            # frame, numerical cache or mutable native heap survives a boundary.
            retained=self.evaluate(Call("drawing.solve/step-bound",C(actual),C({}),C(retained)))
        resumed=self.evaluate(Call("drawing.solve/finish-bound",C(actual),C({}),C(retained)))
        self.assertGreater(len(history),1)
        self.assertEqual(resumed,uninterrupted)
        self.assertEqual(resumed["state"],"native-hard-obligations-satisfied")
        self.assertAlmostEqual(resumed["native"]["joints"][1]["origin"][0],3.,places=4)
        self.assertTrue(resumed["verification"]["hardValid"])

    def test_retained_visibility_fragments_and_strokes_reproduce_actual_png(self):
        from PIL import Image
        actual=state()
        actual["joints"].append(joint("front",-1,(0.,0.,2.)))
        front=deepcopy(actual["patches"][0]);front.update(id="front-surface",role="front",joint=1,material=1)
        actual["patches"].append(front)
        pigment=deepcopy(actual["materials"][0]);pigment.update(id="blue-pigment",opacity=.5)
        pigment["bands"][0].update(color=[.1,.1,.8,.5],role="front-color");actual["materials"].append(pigment)
        native=self.evaluate(Call("drawing.materialize",C([0.,0.]),C(actual)))
        expected=self.evaluate(Call("drawing.paint.finish",C(native)))
        faces=self.evaluate(Call("drawing.paint.faces",C(native)));projected=[]
        for start in range(0,len(faces),7):
            projected+=self.evaluate(Fold(C(faces[start:start+7]),C([]),Concat(V("acc"),Call("drawing.paint.project-world-face",V("item"),C(native["camera"])))))
        regions=[]
        for start in range(0,len(projected),7):
            regions+=self.evaluate(Fold(C(projected[start:start+7]),C([]),Concat(V("acc"),Call("drawing.paint.face-regions",C(native),C(faces),C(projected),V("item")))))
        native["regions"]=sorted(regions,key=lambda row:-row["frontCount"])
        self.assertTrue(any(row["frontCount"]>0 for row in regions),"Actual translucent ordering must survive across fragment boundaries")
        contour="style.contour.intrinsic-anime-contours."
        prepared=self.evaluate(Call(contour+"prepare",C(native)));paths=[];rays=[]
        for start in range(0,len(prepared["segments"]),5):
            group=self.evaluate(L([("paths",Fold(C(prepared["segments"][start:start+5]),C([]),Concat(V("acc"),Call(contour+"segment-paths",C(prepared["camera"]),V("item"),C(prepared["occluders"])))))],
                R(paths=V("paths"),rays=Call(contour+"verify-paths",C(prepared["camera"]),V("paths"),C(prepared["occluders"])))))
            paths+=group["paths"];rays+=group["rays"]
        native=self.evaluate(Call(contour+"finish",C(native),C(prepared),C(paths),C(rays)))
        original=deepcopy(native["paths"]);curves=[]
        for start in range(0,len(original),5):
            curves+=self.evaluate(Map(C(original[start:start+5]),Call("drawing.curve.one",V("item"),C(original))))
        native["paths"]=curves;native=self.evaluate(Call("drawing.paint.select",C(native)));strokes=[]
        for start in range(0,len(native["paths"]),5):
            strokes+=self.evaluate(Fold(C(native["paths"][start:start+5]),C([]),Concat(V("acc"),Call("style.stroke.intrinsic-anime-stroke.one",V("item")))))
        native=self.evaluate(Call("style.stroke.intrinsic-anime-stroke.finish",C(native),C(strokes)))
        self.assertEqual(native,expected)
        continuous=self.evaluate(C(expected),export=True)["result"]
        interrupted=self.evaluate(C(native),export=True)["result"]
        self.assertEqual(interrupted["sha256"],continuous["sha256"])
        image=Image.open(BytesIO(bytes(interrupted["bytes"]["nativeBytes"]))).convert("RGBA")
        self.assertEqual(image.size,(64,64));self.assertTrue(any(pixel[3]>0 for pixel in image.getdata()))
