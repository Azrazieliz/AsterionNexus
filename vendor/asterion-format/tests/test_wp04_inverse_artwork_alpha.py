"""Future real original-image fixtures for inverse E04 foreground calibration."""
from hashlib import sha256
from pathlib import Path
import struct
from tempfile import TemporaryDirectory
import unittest
import zlib

from asterion.owned.animation_original_layers import observed_artwork_layouts, recomposition_inventory
from asterion.owned.contracts import Budget, OwnedFault


def png(row):
    def chunk(name,body):
        return struct.pack(">I",len(body))+name+body+struct.pack(">I",zlib.crc32(name+body))
    return (b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">IIBBBBB",len(row),1,8,6,0,0,0))+
            chunk(b"IDAT",zlib.compress(b"\0"+bytes(v for color in row for v in color)))+chunk(b"IEND",b""))


class InverseArtworkAlpha(unittest.TestCase):
    def test_exact_fitted_translucency_and_independent_holdout_stay_distinct_from_raw_plate(self):
        w,h=2,1
        limits={"regions":4,"points":96,"triangles":128,"total_points":192,"label_bytes":128}
        evidence={}
        scope={"schema":"asterion.native-registered-original-layer-acquisition/1","revision":"owner-proof",
            "evidence":[],"layouts":["layout"],"maximumOriginalBytes":4096,"maximumPixels":2,"maximumRetainedPlaneBytes":16}
        with TemporaryDirectory() as root:
            def capture(role,pixels):
                raw=png(pixels);signature=sha256(raw).hexdigest();path=Path(root)/(role+".png")
                path.write_bytes(raw)
                evidence[role]={"root":role,"sha256":signature,"source":{"revision":"captured"},
                    "mime":"image/png","path":str(path),"bytes":len(raw)}
                return {"evidenceRoot":role,"mediaSha256":signature,"revision":"captured"}
            def pair(name,bg,display):
                # Pixel 1 changes only the backdrop and is independently
                # established as transparent foreground, not omitted.
                return {"composite":capture(name+"-actual",[(*display,255),(*bg,255)]),
                    "opaqueBackground":capture(name+"-background",[(*bg,255),(*bg,255)])}
            fit=[pair("black",(0,0,0),(33,56,100)),pair("white",(255,255,255),(160,183,227)),
                pair("low",(1,1,1),(34,56,101))]
            holdout=pair("holdout",(37,87,201),(52,99,200))
            under=capture("original-under",[(12,40,70,255),(17,19,21,255)])
            display=capture("final-composite",[(39,76,135,255),(17,19,21,255)])
            matte={"schema":"asterion.native-calibrated-original-alpha-matte/1","registration":"same-canvas-exact-byte-lattice",
                "fit":fit,"holdout":holdout,"maximumCandidatesPerPixel":8}
            layout={"schema":"asterion.native-observed-original-artwork-layers/3","derivative":"E04",
                "partition":"protected-independent","observationKind":"inverse-composited-material-and-original-rgba-planes",
                "blend":"rgba8-srgb-straight-over-round-even","extent":[w,h],"compositeOriginal":display,"layers":[
                    {"id":"observed backing","role":"backdrop","layer":1,"original":under,"articulationFeatures":[]},
                    {"id":"fitted translucency","role":"overlay","layer":2,"inverseMatte":matte,"articulationFeatures":[]}]}
            evidence["layout"]={"root":"layout","sha256":"a"*64,"source":{"revision":"calibration"},
                "mime":"application/asterion-native+json","native":{"originalArtworkLayerLayout":layout}}
            scope["evidence"]=list(evidence)
            budget=Budget(1<<24,1<<22,1<<20)
            rows=observed_artwork_layouts(scope,evidence,(1,h,w),4,limits,budget)
            raw,derived=rows[0]["observedRenderPlanes"]
            assert raw["sourceSha256"]==under["mediaSha256"]
            assert derived["rect"]==[0,0,1,1] and derived["rgbaHex"]=="426fc880"
            assert "sourceSha256" not in derived and derived["derivedSha256"]!=display["mediaSha256"]
            assert derived["inverseCompositing"]["observedOriginalPixels"] is False
            assert derived["inverseCompositing"]["heldOutEvidence"]==holdout
            assert recomposition_inventory(rows)==[]  # do not slip into proven-original no-latent mode
            before=budget.reservations

            matte["fit"]=fit[:-1]
            with self.assertRaisesRegex(OwnedFault,"ambiguous"):
                observed_artwork_layouts(scope,evidence,(1,h,w),4,limits,budget)
            assert budget.reservations==before

            matte["fit"]=fit
            matte["holdout"]=dict(holdout,composite=capture("holdout-actual",[(53,99,200,255),(37,87,201,255)]))
            with self.assertRaisesRegex(OwnedFault,"withheld composite"):
                observed_artwork_layouts(scope,evidence,(1,h,w),4,limits,budget)
            assert budget.reservations==before

            matte["holdout"]=fit[0]
            with self.assertRaisesRegex(OwnedFault,"must be distinct"):
                observed_artwork_layouts(scope,evidence,(1,h,w),4,limits,budget)
            assert budget.reservations==before

    def test_partial_inverse_keeps_proven_silhouette_without_assigning_ambiguous_paint(self):
        w,h=3,1
        limits={"regions":4,"points":96,"triangles":128,"total_points":192,"label_bytes":128}
        evidence={}
        scope={"schema":"asterion.native-registered-original-layer-acquisition/1","revision":"owner-proof",
            "evidence":[],"layouts":["layout"],"maximumOriginalBytes":4096,"maximumPixels":3,"maximumRetainedPlaneBytes":24}
        with TemporaryDirectory() as root:
            def capture(role,pixels):
                raw=png(pixels);signature=sha256(raw).hexdigest();path=Path(root)/(role+".png")
                path.write_bytes(raw)
                evidence[role]={"root":role,"sha256":signature,"source":{"revision":"captured"},
                    "mime":"image/png","path":str(path),"bytes":len(raw)}
                return {"evidenceRoot":role,"mediaSha256":signature,"revision":"captured"}
            def pair(name,bg,display):
                # Pixel 0: exact positive alpha with ambiguous RGB.
                # Pixel 1: uniquely measured opaque color. Pixel 2: clear.
                return {"composite":capture(name+"-actual",[(*display,255),(17,29,71,255),(*bg,255)]),
                    "opaqueBackground":capture(name+"-background",[(*bg,255)]*3)}
            fit=[pair("black",(0,0,0),(33,56,100)),pair("white",(255,255,255),(160,183,227))]
            holdout=pair("holdout",(37,87,201),(52,99,200))
            under=capture("original-under",[(12,40,70,255),(67,32,89,255),(17,19,21,255)])
            display=capture("final-composite",[(39,76,135,255),(17,29,71,255),(17,19,21,255)])
            matte={"schema":"asterion.native-calibrated-original-alpha-matte/2","registration":"same-canvas-exact-byte-lattice",
                "fit":fit,"holdout":holdout,"maximumCandidatesPerPixel":8,"minimumKnownMaterialCoverage":.5}
            layout={"schema":"asterion.native-observed-original-artwork-layers/3","derivative":"E04",
                "partition":"protected-independent","observationKind":"inverse-composited-material-and-original-rgba-planes",
                "blend":"rgba8-srgb-straight-over-round-even","extent":[w,h],"compositeOriginal":display,"layers":[
                    {"id":"observed backing","role":"backdrop","layer":1,"original":under,"articulationFeatures":[]},
                    {"id":"fitted translucency","role":"overlay","layer":2,"inverseMatte":matte,"articulationFeatures":[]}]}
            evidence["layout"]={"root":"layout","sha256":"a"*64,"source":{"revision":"calibration"},
                "mime":"application/asterion-native+json","native":{"originalArtworkLayerLayout":layout}}
            scope["evidence"]=list(evidence)
            budget=Budget(1<<24,1<<22,1<<20)
            rows=observed_artwork_layouts(scope,evidence,(1,h,w),4,limits,budget)
            raw,derived=rows[0]["observedRenderPlanes"]
            assert derived["rect"]==[0,0,2,1] and derived["rgbaHex"]=="ff01fe00111d47ff"
            assert derived["partialMaterial"] and derived["inverseCompositing"]["unknownMaterialTexels"]==1
            assert derived["inverseCompositing"]["knownMaterialTexels"]==1
            assert recomposition_inventory(rows)==[]
            before=budget.reservations

            matte["minimumKnownMaterialCoverage"]=.75
            with self.assertRaisesRegex(OwnedFault,"lacks its enrolled"):
                observed_artwork_layouts(scope,evidence,(1,h,w),4,limits,budget)
            assert budget.reservations==before

            matte["minimumKnownMaterialCoverage"]=.5
            matte["holdout"]=dict(holdout,composite=capture("holdout-actual",[(61,99,200,255),(17,29,71,255),(37,87,201,255)]))
            with self.assertRaisesRegex(OwnedFault,"withheld composite"):
                observed_artwork_layouts(scope,evidence,(1,h,w),4,limits,budget)
            assert budget.reservations==before
