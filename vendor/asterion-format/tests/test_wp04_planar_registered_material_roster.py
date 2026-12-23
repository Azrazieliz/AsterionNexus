"""Future source-authority regressions for E04's actual automatic roster admission."""
import copy
import unittest

from asterion.owned.animation_continuation_native import animation_window_policy, pin_material_charts
from asterion.owned.contracts import OwnedFault


class PlanarRegisteredMaterialRoster(unittest.TestCase):
    def setUp(self):
        self.target="a"*64
        self.backing={"backingId":"captured-rear","frontRegion":"ribbon","region":"rear",
            "originalOccluder":"mask","artworkSha256":self.target,"sourceRect":[0,0,2,1],"channels":4,
            "samples":[0.125,0.375,0.,0.,0.,0.,1.,1.],
            "sampling":{"mode":"bounded-premultiplied-bilinear/1","maximumTapPremultipliedDifference":1.}}
        self.chart={"chartId":"observed-seam","region":"rear","originalOccluder":["mask","ribbon"],
            "artworkSha256":self.target,"sourceBounds":[0,0,1,1],
            "maximumCoordinateDistance":1.,"maximumSourceGradient":0.1}
        self.ray={"id":"original-heldout","artworkSha256":self.target,"totalFrames":2,
            "frameDelay":{"numerator":1,"denominator":24},"frame":1,"pixel":[0,0],"requireVerifiedStack":False,
            "layers":[{"layer":2,"region":"ribbon","materialCoordinate":[1.,0.],
                       "maximumSourceCoordinateError":0.01,"opacityInterval":[0.49,0.51]}],
            "independentCalibration":{"evidenceRoot":"eval","revision":"exact-capture-revision",
                                    "mediaSha256":"c"*64,"partition":"protected-independent"}}
        self.profile={"maximumFrames":2,"overlapFrames":1,"maximumEncodedFrameBytes":10_000,
            "maximumOverlapRms":0.1,"maximumOverlapAbsolute":0.1,
            "registeredMaterialRoster":{"schema":"asterion.native-registered-material-roster/1",
                "maximumEvidenceRoots":5,"maximumCalibrationRows":8},
            "revealedMaterialContinuity":{"schema":"asterion.native-revealed-material-continuity-policy/11",
                "maximumAtlasSamples":16,"maximumWindowSamples":16,"maximumAppearanceDifference":0.01,
                "minimumEffectiveOpacity":0.1,"maximumSourceUncertainty":0.001,"maximumPigmentLawsPerSample":6,
                "maximumLinearOutputError":0.000001,"maximumLinearSearchNodes":256,"maximumAlphaSearchNodes":256,
                "maximumNeighbourCandidates":16,"coordinateCharts":[],"maximumIsolatedBackingSamples":24,
                "maximumBackedLayersPerRay":4,"maximumBackedRayCellsPerWindow":16,
                "isolatedBackings":[],"heldOutRayTraces":[self.ray]}}
        baseline={k:v for k,v in self.ray.items() if k!="independentCalibration"}
        self.records={
            "backing":self.backing_record("b",self.backing),
            "chart":self.record("d",{"revealedMaterialChartCalibration":{
                "schema":"asterion.native-material-chart-calibration/1","partition":"protected-independent",
                "derivative":"E04","spatialEnvelopeKind":"certified-cross-occluder-same-chart-linf","charts":[self.chart]}}),
            "eval":self.record("c",{"heldOutSolvedArtworkRayCalibration":{
                "schema":"asterion.native-held-out-solved-artwork-ray/1","partition":"protected-independent",
                "derivative":"E04","observationKind":"direct-registered-layer-ray","rays":[baseline]}}),
            "alias-of-eval":self.backing_record("c",{**self.backing,"backingId":"leaked-evaluation"}),
            "not-authorized":self.backing_record("e",{**self.backing,"backingId":"foreign"}),
        }
        self.authorized=["alias-of-eval","eval","chart","backing"]

    def record(self,media,native):
        return {"sha256":media*64,"source":{"revision":"exact-capture-revision"},"native":native}

    def backing_record(self,media,backing):
        return self.record(media,{"isolatedMaterialBackingCalibration":{
            "schema":"asterion.native-isolated-material-backing-calibration/1","partition":"protected-independent",
            "derivative":"E04","observationKind":"direct-isolated-layer-original","backings":[backing]}})

    def enroll(self,authorized=None):
        authorized=self.authorized if authorized is None else authorized
        policy=animation_window_policy(self.profile,(2,3,4),1,actual=self.records,authorized=authorized)
        pin_material_charts(policy,self.records,authorized)
        return policy

    def test_exact_source_records_are_enrolled_without_manual_chart_ids(self):
        original=copy.deepcopy(self.profile)
        first=self.enroll()
        assert first==self.enroll(list(reversed(self.authorized)))
        material=first["revealedMaterialContinuity"]
        assert [row["backingId"] for row in material["isolatedBackings"]]==["captured-rear"]
        assert [row["chartId"] for row in material["coordinateCharts"]]==["observed-seam"]
        assert material["isolatedBackings"][0]["independentCalibration"]=={
            "evidenceRoot":"backing","revision":"exact-capture-revision",
            "mediaSha256":"b"*64,"partition":"protected-independent"}
        assert "registeredMaterialRoster" not in first
        assert first["sourceChartFallback"]=={"schema":"asterion.native-planar-source-chart-candidate-policy/1",
            "radiusPx":8,"maximumPremultipliedDisagreement":0.035,"maximumCandidatesPerFrame":12}
        assert self.profile==original
        self.records["backing"]["source"]["revision"]="changed"
        with self.assertRaises(OwnedFault):
            pin_material_charts(first,self.records,self.authorized)

    def test_cannot_invent_missing_original_or_admit_ambiguous_named_evidence(self):
        with self.assertRaises(OwnedFault):
            self.enroll(["eval","alias-of-eval","chart"])
        self.records["conflict"]=self.backing_record("f",{**self.backing,"samples":[0.5]*8})
        with self.assertRaises(OwnedFault):
            self.enroll([*self.authorized,"conflict"])
        self.records["alias-of-backing"]=self.backing_record("b",self.backing)
        material=self.enroll([*self.authorized,"alias-of-backing"])["revealedMaterialContinuity"]
        self.assertEqual(len(material["isolatedBackings"]),1)
        self.profile["revealedMaterialContinuity"]["maximumIsolatedBackingSamples"]=8
        with self.assertRaises(OwnedFault):
            self.enroll([*self.authorized,"alias-of-backing"])

    def test_quarter_turn_reopens_observed_rgba_and_does_not_invent_texels(self):
        from hashlib import sha256
        from pathlib import Path
        import struct
        from tempfile import TemporaryDirectory
        import zlib

        from asterion.owned.contracts import Budget

        def chunk(name, body):
            return struct.pack(">I",len(body))+name+body+struct.pack(">I",zlib.crc32(name+body))

        capture=[
            [0,255,1,255],[10,230,2,255],[20,220,3,255],
            [30,210,4,0],[40,200,5,255],[50,190,6,255],
        ]
        rows=b"".join(b"\0"+bytes(v for pixel in capture[i:i+3] for v in pixel) for i in (0,3))
        png=(b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">IIBBBBB",3,2,8,6,0,0,0))+
             chunk(b"IDAT",zlib.compress(rows))+chunk(b"IEND",b""))
        raw_digest=sha256(png).hexdigest()
        self.profile["registeredMaterialRoster"].update(schema="asterion.native-registered-material-roster/2",
            maximumOriginalBytes=4096,maximumCapturePixels=64)
        marker=lambda i,p,q,partition:{"id":i,"capture":p,"target":q,"partition":partition}
        registration={"schema":"asterion.native-isolated-material-lattice-calibration/1",
            "derivative":"E04","partition":"protected-independent","observationKind":"direct-isolated-srgb-layer-original",
            "captureOriginal":{"evidenceRoot":"raw","revision":"exact-capture-revision","mediaSha256":raw_digest},
            "artworkSha256":self.target,"backingId":"rotated-raw","region":"rear","frontRegion":"ribbon","originalOccluder":"mask",
            "sourceRect":[0,0,2,3],"captureRect":[0,0,3,2],"channels":4,"sampling":self.backing["sampling"],
            "landmarks":[marker("a",[0,0],[1,0],"fit"),marker("b",[2,0],[1,2],"fit"),
                         marker("c",[0,1],[0,0],"fit"),marker("d",[2,1],[0,2],"check")]}
        auth=["raw","measurements","eval"]
        self.records["measurements"]={"root":"measurements","mime":"application/asterion-native+json",
            **self.record("f",{"isolatedMaterialLatticeCalibration":registration})}
        with TemporaryDirectory() as path:
            original=Path(path)/"layer.png"
            original.write_bytes(png)
            self.records["raw"]={"root":"raw","sha256":raw_digest,"source":{"revision":"exact-capture-revision"},
                "path":str(original),"mime":"image/png","bytes":len(png)}
            def enroll():
                budget=Budget(1<<20,1<<20,1<<20)
                cache={}
                policy=animation_window_policy(self.profile,(2,3,4),1,actual=self.records,authorized=auth,
                    budget=budget,registrations=cache)
                pin_material_charts(policy,self.records,auth,registrations=cache)
                return policy["revealedMaterialContinuity"]["isolatedBackings"][0],budget
            tile,budget=enroll()
            target=[capture[i] for i in (3,0,4,1,5,2)]
            assert tile["samples"]==[v/127.5-1. for plane in zip(*target,strict=True) for v in plane]
            assert tile["independentCalibration"]["mediaSha256"]==raw_digest
            assert tile["independentCalibration"]["registrationCalibration"]["evidenceRoot"]=="measurements"
            assert budget.reservations==len(tile["samples"])*40
            registration["landmarks"][-1]["target"]=[0,1]
            with self.assertRaises(OwnedFault):
                enroll()
            registration["landmarks"][-1]["target"]=[0,2]
            original.write_bytes(png[:-1]+b"0")
            with self.assertRaises(OwnedFault):
                enroll()

    def test_exact_affine_registration_keeps_only_measured_sheared_and_strided_texels(self):
        from hashlib import sha256
        from pathlib import Path
        import struct
        from tempfile import TemporaryDirectory
        import zlib

        from asterion.owned.contracts import Budget

        def chunk(name, body):
            return struct.pack(">I",len(body))+name+body+struct.pack(">I",zlib.crc32(name+body))

        values=[[(x+y*6,x*2+y*7,200-x-y*4,255) for x in range(6)] for y in range(5)]
        scanlines=b"".join(b"\0"+bytes(v for pixel in row for v in pixel) for row in values)
        png=(b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">IIBBBBB",6,5,8,6,0,0,0))+
             chunk(b"IDAT",zlib.compress(scanlines))+chunk(b"IEND",b""))
        raw_digest=sha256(png).hexdigest()
        self.profile["registeredMaterialRoster"].update(schema="asterion.native-registered-material-roster/2",
            maximumOriginalBytes=4096,maximumCapturePixels=64)
        marker=lambda i,p,q,partition:{"id":i,"target":p,"capture":q,"partition":partition}
        registration={"schema":"asterion.native-isolated-material-lattice-calibration/2",
            "derivative":"E04","partition":"protected-independent","observationKind":"direct-isolated-srgb-layer-original",
            "captureOriginal":{"evidenceRoot":"raw","revision":"exact-capture-revision","mediaSha256":raw_digest},
            "artworkSha256":self.target,"backingId":"sheared-observation","region":"rear","frontRegion":"ribbon","originalOccluder":"mask",
            "sourceRect":[1,1,3,2],"captureRect":[0,0,6,5],"channels":4,"sampling":self.backing["sampling"],
            "maximumResamplingError":0,"landmarks":[marker("a",[1,1],[1,1],"fit"),marker("b",[3,1],[3,1],"fit"),
                         marker("c",[1,2],[2,3],"fit"),marker("d",[3,2],[4,3],"check")]}
        auth=["raw","measurements","eval"]
        self.records["measurements"]={"root":"measurements","mime":"application/asterion-native+json",
            **self.record("f",{"isolatedMaterialLatticeCalibration":registration})}
        with TemporaryDirectory() as path:
            original=Path(path)/"layer.png"
            original.write_bytes(png)
            self.records["raw"]={"root":"raw","sha256":raw_digest,"source":{"revision":"exact-capture-revision"},
                "path":str(original),"mime":"image/png","bytes":len(png)}
            def enroll():
                budget=Budget(1<<20,1<<20,1<<20)
                cache={}
                policy=animation_window_policy(self.profile,(2,3,4),1,actual=self.records,authorized=auth,
                    budget=budget,registrations=cache)
                pin_material_charts(policy,self.records,auth,registrations=cache)
                return policy["revealedMaterialContinuity"]["isolatedBackings"][0],budget
            tile,budget=enroll()
            target=[values[y][x] for x,y in [(1,1),(2,1),(3,1),(2,3),(3,3),(4,3)]]
            assert tile["samples"]==[v/127.5-1. for plane in zip(*target,strict=True) for v in plane]
            pin=tile["independentCalibration"]["registrationCalibration"]["sourceLattice"]
            assert pin=={"matrix":[[1,1],[0,2]],"offset":[-1,-1],
                         "captureBounds":[0,0,6,5],"maximumResamplingError":0}
            assert budget.reservations==len(tile["samples"])*40
            registration["landmarks"][-1]["capture"]=[5,3]
            with self.assertRaises(OwnedFault):
                enroll()
            registration["landmarks"][1]["capture"]=[4,1]
            # This otherwise aligned image has a between-texel interior;
            # exact source evidence cannot certify a synthesized sample.
            with self.assertRaises(OwnedFault):
                enroll()

    def test_exact_perspective_patch_transfers_observed_integer_pixels_only(self):
        from hashlib import sha256
        from pathlib import Path
        import struct
        from tempfile import TemporaryDirectory
        import zlib

        from asterion.owned.contracts import Budget

        def chunk(name, body):
            return struct.pack(">I",len(body))+name+body+struct.pack(">I",zlib.crc32(name+body))

        capture=[[(x+y*7,20+x*2+y*7,200-x-y*4,255) for x in range(7)] for y in range(13)]
        scanlines=b"".join(b"\0"+bytes(v for pixel in row for v in pixel) for row in capture)
        png=(b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">IIBBBBB",7,13,8,6,0,0,0))+
             chunk(b"IDAT",zlib.compress(scanlines))+chunk(b"IEND",b""))
        raw_digest=sha256(png).hexdigest()
        self.profile["registeredMaterialRoster"].update(schema="asterion.native-registered-material-roster/2",
            maximumOriginalBytes=4096,maximumCapturePixels=128)
        self.profile["revealedMaterialContinuity"]["maximumIsolatedBackingSamples"]=36
        marker=lambda i,p,q,partition:{"id":i,"target":p,"capture":q,"partition":partition}
        registration={"schema":"asterion.native-isolated-material-lattice-calibration/3",
            "derivative":"E04","partition":"protected-independent","observationKind":"direct-isolated-srgb-layer-original",
            "captureOriginal":{"evidenceRoot":"raw","revision":"exact-capture-revision","mediaSha256":raw_digest},
            "artworkSha256":self.target,"backingId":"perspective-original","region":"rear","frontRegion":"ribbon","originalOccluder":"mask",
            "sourceRect":[0,0,3,3],"captureRect":[0,0,7,13],"channels":4,"sampling":self.backing["sampling"],
            "maximumResamplingError":0,"landmarks":[marker("a",[0,0],[0,0],"fit"),marker("b",[2,0],[6,0],"fit"),
                         marker("c",[0,2],[0,12],"fit"),marker("d",[1,2],[4,8],"fit"),
                         marker("e",[2,2],[6,6],"check")]}
        auth=["raw","measurements","eval"]
        self.records["measurements"]={"root":"measurements","mime":"application/asterion-native+json",
            **self.record("f",{"isolatedMaterialLatticeCalibration":registration})}
        with TemporaryDirectory() as path:
            original=Path(path)/"layer.png"
            original.write_bytes(png)
            self.records["raw"]={"root":"raw","sha256":raw_digest,"source":{"revision":"exact-capture-revision"},
                "path":str(original),"mime":"image/png","bytes":len(png)}
            def enroll():
                budget=Budget(1<<20,1<<20,1<<20)
                cache={}
                policy=animation_window_policy(self.profile,(2,3,4),1,actual=self.records,authorized=auth,
                    budget=budget,registrations=cache)
                pin_material_charts(policy,self.records,auth,registrations=cache)
                return policy["revealedMaterialContinuity"]["isolatedBackings"][0],budget
            tile,budget=enroll()
            target=[capture[12*y//(x+2)][12*x//(x+2)] for y in range(3) for x in range(3)]
            assert tile["samples"]==[v/127.5-1. for plane in zip(*target,strict=True) for v in plane]
            pin=tile["independentCalibration"]["registrationCalibration"]["sourceLattice"]
            assert pin=={"matrix":[[12,0],[0,12]],"offset":[0,0],"denominator":[1,0,2],
                         "captureBounds":[0,0,7,13],"maximumResamplingError":0}
            assert budget.reservations==len(tile["samples"])*40
            registration["landmarks"][-1]["capture"]=[6,5]
            with self.assertRaises(OwnedFault):
                enroll()

    def test_fractional_view_paint_uses_qualified_support_not_the_color_holdout(self):
        from hashlib import sha256
        from pathlib import Path
        import struct
        from tempfile import TemporaryDirectory
        import zlib

        from asterion.owned.contracts import Budget

        def png(rows):
            def chunk(name,body):
                return struct.pack(">I",len(body))+name+body+struct.pack(">I",zlib.crc32(name+body))
            lines=b"".join(b"\0"+bytes(v for color in row for v in color) for row in rows)
            return (b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">IIBBBBB",len(rows[0]),len(rows),8,6,0,0,0))+
                    chunk(b"IDAT",zlib.compress(lines))+chunk(b"IEND",b""))

        raw=png([[(20,0,0,255),(40,0,0,255),(60,0,0,255),(80,0,0,255)]]*3)
        validation=png([[(20,0,0,255),(51,0,0,255),(80,0,0,255)],
                        [(20,0,0,255),(240,0,0,255),(80,0,0,255)],
                        [(20,0,0,255),(51,0,0,255),(80,0,0,255)]])
        with TemporaryDirectory() as path:
            def original(name,content):
                source=Path(path)/(name+".png")
                source.write_bytes(content)
                digest=sha256(content).hexdigest()
                self.records[name]={"root":name,"mime":"image/png","sha256":digest,"bytes":len(content),
                                    "source":{"revision":"exact-capture-revision"},"path":str(source)}
                return {"evidenceRoot":name,"mediaSha256":digest,"revision":"exact-capture-revision"}
            marker=lambda i,p,q,partition:{"id":i,"target":p,"capture":q,"partition":partition}
            calibration={"schema":"asterion.native-inferred-material-view-calibration/1","derivative":"E04",
                "partition":"protected-independent","observationKind":"separately-observed-isolated-srgb-views",
                "captureOriginal":original("raw",raw),"heldOutOriginal":original("color-validation",validation),
                "artworkSha256":self.target,"chartId":"view-inferred-rear","region":"rear","originalOccluder":"mask",
                "captureRect":[0,0,4,3],"sourceRect":[0,0,3,3],"heldOutRect":[0,0,3,3],
                "landmarks":[marker("a",[0,0],[0,0],"fit"),marker("b",[2,0],[3,0],"fit"),
                             marker("c",[0,2],[0,2],"fit"),marker("d",[2,1],[3,1],"fit"),
                             marker("e",[2,2],[3,2],"check")],
                "channels":4,"maximumTapContrast":0.2,"maximumHeldOutDifference":0.02,"minimumCoverage":0.8}
            self.records["measurements"]={"root":"measurements","mime":"application/asterion-native+json",
                **self.record("f",{"inferredMaterialViewCalibration":calibration})}
            auth=["raw","color-validation","measurements","eval"]
            self.profile["registeredMaterialRoster"].update(schema="asterion.native-registered-material-roster/3",
                maximumOriginalBytes=4096,maximumCapturePixels=64,maximumInferredViewSamples=45)
            cache={}
            budget=Budget(1<<20,1<<20,1<<20)
            policy=animation_window_policy(self.profile,(2,3,4),1,actual=self.records,authorized=auth,
                budget=budget,registrations=cache)
            pin_material_charts(policy,self.records,auth,registrations=cache)
            assert policy["revealedMaterialContinuity"]["isolatedBackings"]==[]
            tile=policy["registeredInferredPaint"]["tiles"][0]
            assert tile["support"]==[True,True,True,True,False,True,True,True,True]
            assert tile["observedCoverage"]==8/9
            assert tile["pins"]["heldOut"]["evidenceRoot"]=="color-validation"
            self.assertAlmostEqual(tile["values"][1],50/127.5-1.)
            self.assertNotEqual(tile["values"][1],51/127.5-1.)
            assert budget.reservations==45*40
            calibration["minimumCoverage"]=1.
            with self.assertRaises(OwnedFault):
                animation_window_policy(self.profile,(2,3,4),1,actual=self.records,authorized=auth,
                    budget=budget,registrations={})
            assert budget.reservations==45*40

    def test_unregistered_original_views_discover_geometry_before_color_holdout(self):
        from hashlib import sha256
        from pathlib import Path
        import struct
        from tempfile import TemporaryDirectory
        import zlib

        from asterion.owned.contracts import Budget

        def png(rows):
            def chunk(name,body):
                return struct.pack(">I",len(body))+name+body+struct.pack(">I",zlib.crc32(name+body))
            lines=b"".join(b"\0"+bytes(v for color in row for v in color) for row in rows)
            return (b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">IIBBBBB",len(rows[0]),len(rows),8,6,0,0,0))+
                    chunk(b"IDAT",zlib.compress(lines))+chunk(b"IEND",b""))

        width=48;height=48
        def distinctive(x,y):
            seed=sha256(bytes((x,y))).digest()
            return (*seed[:3],255)
        surface=[[distinctive(x,y) for x in range(width)] for y in range(height)]
        surface[24][24]=(200,170,120,255)
        raw=[[(0,0,0,0)]*(width+10) for _ in range(height+9)]
        for y in range(height):
            raw[y+5][7:7+width]=surface[y]
        color_check=[list(row) for row in surface]
        color_check[24][24]=(0,0,0,255)

        with TemporaryDirectory() as path:
            def original(name,rows):
                source=Path(path)/(name+".png")
                content=png(rows)
                source.write_bytes(content)
                digest=sha256(content).hexdigest()
                self.records[name]={"root":name,"mime":"image/png","sha256":digest,"bytes":len(content),
                                    "source":{"revision":"exact-capture-revision"},"path":str(source)}
                return {"evidenceRoot":name,"mediaSha256":digest,"revision":"exact-capture-revision"}
            calibration={"schema":"asterion.native-inferred-material-view-calibration/2","derivative":"E04",
                "partition":"protected-independent","observationKind":"separately-observed-isolated-srgb-views",
                "captureOriginal":original("raw",raw),"heldOutOriginal":original("color-validation",color_check),
                "registrationOriginal":original("registration-original",surface),
                "artworkSha256":self.target,"chartId":"view-inferred-rear","region":"rear","originalOccluder":"mask",
                "captureRect":[7,5,width,height],"sourceRect":[0,0,width,height],"heldOutRect":[0,0,width,height],
                "registrationRect":[0,0,width,height],"channels":4,"maximumTapContrast":0.4,
                "maximumHeldOutDifference":0.025,"minimumCoverage":0.12,
                "registrationPolicy":{"geometry":"projective","maximumFeatures":64,"maximumHypotheses":48,
                    "maximumDescriptorDistance":0.25,"descriptorRatio":0.75,"maximumPixelResidual":0.125,
                    "minimumFitInliers":12,"minimumCheckInliers":4,"minimumHullFraction":0.15}}
            self.records["measurements"]={"root":"measurements","mime":"application/asterion-native+json",
                **self.record("f",{"inferredMaterialViewCalibration":calibration})}
            auth=["raw","color-validation","registration-original","measurements","eval"]
            self.profile["registeredMaterialRoster"].update(schema="asterion.native-registered-material-roster/3",
                maximumOriginalBytes=32_768,maximumCapturePixels=4096,maximumInferredViewSamples=width*height*5)
            def enroll():
                cache={}
                budget=Budget(1<<24,1<<28,1<<20)
                policy=animation_window_policy(self.profile,(2,height,width),1,actual=self.records,authorized=auth,
                    budget=budget,registrations=cache)
                pin_material_charts(policy,self.records,auth,registrations=cache)
                return policy["registeredInferredPaint"]["tiles"][0],budget
            tile,budget=enroll()
            model=tile["sourceTransform"]
            x,y=20,20
            u,v=model["matrix"]
            c=model["denominator"]; d=c[0]*x+c[1]*y+c[2]
            assert ((u[0]*x+u[1]*y+model["offset"][0])/d,(v[0]*x+v[1]*y+model["offset"][1])/d)==(27.,25.)
            assert model["fitInliers"]>=12 and model["reservedInliers"]>=4
            assert tile["support"][y*width+x] and not tile["support"][24*width+24]
            assert not tile["support"][0]
            assert budget.reservations==width*height*5*40
            # A source cannot begin as a registration input and later be
            # presented as the independent color acceptance reference.
            calibration["heldOutOriginal"]=calibration["registrationOriginal"]
            with self.assertRaises(OwnedFault):
                enroll()

    def test_composite_registration_ignores_occluding_pixels_in_the_actual_source(self):
        from hashlib import sha256
        from pathlib import Path
        import struct
        from tempfile import TemporaryDirectory
        import zlib

        from asterion.owned.contracts import Budget

        def png(rows):
            def chunk(name,body):
                return struct.pack(">I",len(body))+name+body+struct.pack(">I",zlib.crc32(name+body))
            lines=b"".join(b"\0"+bytes(v for color in row for v in color) for row in rows)
            return (b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">IIBBBBB",len(rows[0]),len(rows),8,6,0,0,0))+
                    chunk(b"IDAT",zlib.compress(lines))+chunk(b"IEND",b""))

        width=64;height=64
        def distinctive(x,y):
            seed=sha256(bytes((x,y))).digest()
            return (*seed[:3],255)
        layer=[[distinctive(x,y) for x in range(width)] for y in range(height)]
        layer[32][32]=(183,77,41,255)
        raw=[[(0,0,0,0)]*(width+6) for _ in range(height+4)]
        for y in range(height):
            raw[y+3][4:4+width]=layer[y]
        composite=[list(row) for row in layer]
        runs=[]
        for y in range(height):
            if 23<=y<41:
                composite[y][23:41]=[(255,0,255,255)]*18
                runs.extend(([y,0,23],[y,41,width]))
            else:
                runs.append([y,0,width])

        with TemporaryDirectory() as path:
            def original(name,rows):
                source=Path(path)/(name+".png")
                content=png(rows)
                source.write_bytes(content)
                digest=sha256(content).hexdigest()
                self.records[name]={"root":name,"mime":"image/png","sha256":digest,"bytes":len(content),
                                    "source":{"revision":"exact-capture-revision"},"path":str(source)}
                return {"evidenceRoot":name,"mediaSha256":digest,"revision":"exact-capture-revision"}
            active=original("active-composite",composite)
            original_digest=active["mediaSha256"]
            self.ray["artworkSha256"]=original_digest
            self.records["eval"]["native"]["heldOutSolvedArtworkRayCalibration"]["rays"][0]["artworkSha256"]=original_digest
            mask_record={"schema":"asterion.native-visible-material-chart/1","derivative":"E04",
                "partition":"protected-independent","observationKind":"measured-opaque-visible-material-ownership",
                "artworkSha256":original_digest,"region":"rear","sourceRect":[0,0,width,height],"runs":runs}
            self.records["measured-visibility"]={"root":"measured-visibility","mime":"application/asterion-native+json",
                **self.record("e",{"visibleMaterialChart":mask_record})}
            registration={"schema":"asterion.native-inferred-material-view-calibration/3","derivative":"E04",
                "partition":"protected-independent","observationKind":"separately-observed-isolated-srgb-views",
                "captureOriginal":original("raw",raw),"heldOutOriginal":original("color-validation",layer),
                "registrationOriginal":active,"visibilityOriginal":{"evidenceRoot":"measured-visibility",
                    "mediaSha256":"e"*64,"revision":"exact-capture-revision"},
                "artworkSha256":original_digest,"chartId":"view-inferred-rear","region":"rear","originalOccluder":"mask",
                "captureRect":[4,3,width,height],"sourceRect":[0,0,width,height],"heldOutRect":[0,0,width,height],
                "registrationRect":[0,0,width,height],"channels":4,"maximumTapContrast":0.4,
                "maximumHeldOutDifference":0.025,"minimumCoverage":0.18,
                "registrationPolicy":{"geometry":"affine","maximumFeatures":100,"maximumHypotheses":64,
                    "maximumDescriptorDistance":0.25,"descriptorRatio":0.7,"maximumPixelResidual":0.125,
                    "minimumFitInliers":12,"minimumCheckInliers":4,"minimumHullFraction":0.18}}
            self.records["measurements"]={"root":"measurements","mime":"application/asterion-native+json",
                **self.record("f",{"inferredMaterialViewCalibration":registration})}
            auth=["raw","color-validation","active-composite","measured-visibility","measurements","eval"]
            self.profile["registeredMaterialRoster"].update(schema="asterion.native-registered-material-roster/3",
                maximumEvidenceRoots=6,maximumOriginalBytes=32_768,maximumCapturePixels=8192,maximumInferredViewSamples=width*height*5)
            def enroll():
                cache={}
                budget=Budget(1<<24,1<<28,1<<20)
                policy=animation_window_policy(self.profile,(2,height,width),1,actual=self.records,authorized=auth,
                    budget=budget,registrations=cache)
                pin_material_charts(policy,self.records,auth,registrations=cache)
                return policy["registeredInferredPaint"]["tiles"][0],budget
            tile,budget=enroll()
            model=tile["sourceTransform"]
            center=32*width+32
            assert model["measuredVisibleReferenceTexels"]==width*height-18*18
            assert tile["support"][center]
            assert tile["values"][center]==layer[32][32][0]/127.5-1.
            assert tile["values"][center]!=composite[32][32][0]/127.5-1.
            assert tile["pins"]["visibility"]["evidenceRoot"]=="measured-visibility"
            assert budget.reservations==width*height*5*40
            mask_record["runs"]=[runs[0],runs[0],*runs[1:]]
            with self.assertRaises(OwnedFault):
                enroll()
            def geometry_layer(name,depth,lo,hi):
                x0,y0=lo;x1,y1=hi
                return {"id":name,"layer":depth,"opacity":1.,
                    "points":[{"position":p} for p in ([x0,y0],[x1,y0],[x1,y1],[x0,y1])],
                    "faces":[[0,1,2],[0,2,3]]}
            mask_record.pop("runs")
            mask_record.update(schema="asterion.native-visible-material-chart/2",
                observationKind="original-enrolled-editable-planar-layer-ownership",
                artwork={"schema":"asterion.artwork-motion/1","regions":[
                    geometry_layer("rear",0,[0,0],[width-1,height-1]),geometry_layer("mask",1,[23,23],[40,40])]})
            reconstructed,recovered_budget=enroll()
            assert reconstructed["sourceTransform"]["measuredVisibleReferenceTexels"]==width*height-18*18
            assert reconstructed["support"]==tile["support"] and reconstructed["values"]==tile["values"]
            assert recovered_budget.reservations==width*height*5*40
