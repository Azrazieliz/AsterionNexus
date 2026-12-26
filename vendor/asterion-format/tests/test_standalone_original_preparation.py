"""Exercise actual signed independent original preparation, not creative quality."""
import hashlib
import os
from pathlib import Path
import tempfile
import unittest
import uuid
from asterion.native_host import NativeLibrary

class StandaloneOriginalPreparation(unittest.TestCase):
    def setUp(self):
        self.assertIn("ASTERION_NATIVE_LIBRARY", os.environ)
        self.library = NativeLibrary(os.environ["ASTERION_NATIVE_LIBRARY"])
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        self.root = Path(self.dir.name)
        self.key = self.root / "synthetic-fixture-key"
        self.key.write_bytes(bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"))
        self.public = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"
        self.budget = {"work": (1 << 30)*256, "read_bytes": 4 << 30,
                       "output_bytes": 256 << 20, "memory_bytes": 1 << 30,
                       "depth": 512, "branches": 1_000_000}

    def prepare(self, profile, flag, original, mime, selection):
        namespace = str(uuid.uuid4())
        trust = {namespace: [self.public]}
        path = self.root / (profile + "-private.asterion")
        receipt = self.library.stage_candidate(
            {"construct": True, "edit": True, "namespace": namespace, "profile": profile,
             flag: True, "authorityEpoch": 1, "maximumCandidateBytes": 64 << 20,
             "budget": {**self.budget, "output_bytes": 64 << 20},
             "trustedKeys": trust, "signingKeyFile": str(self.key),
             "path": str(self.root / (profile + "-unused.asterion")), "stagingPath": str(path)})
        self.assertTrue(receipt["nativeProfileValid"] and receipt["closureVerified"])
        self.assertFalse(receipt["published"] or receipt["empiricalReleaseVerified"])
        raw = original.read_bytes()
        digest = hashlib.sha256(raw).hexdigest()
        with self.library.open(path, trustedKeys=trust, compute=True, edit=True,
                               signingKeyFile=str(self.key), budget=self.budget) as session:
            revision = session.request({"method": "capabilities"})["revision"]
            manifest = session.request({"method":"nativeQuery", "operation":"manifestMetadata",
                                        "namespace":namespace, "revision":revision})
            self.assertTrue(manifest["complete"])
            operation = next(k for k in manifest["exports"] if "acquire/prepare/observe/" in k)
            imported = session.request({"method":"nativeImport", "path":str(original), "mime":mime,
                "filename":original.name, "maximumBytes":len(raw), "expectedSha256":digest})
            self.assertEqual(imported["sha256"], digest)
            self.assertTrue(imported["receiverUnchanged"])
            result = session.request({"method":"nativeInvoke", "operation":operation,
                "inputs":{"resource":imported,"revision":revision,"selection":selection}})["result"]
        self.assertEqual(result["source"]["sha256"], digest)
        self.assertEqual(result["source"]["decodedSourceSha256"], digest)
        self.assertEqual(result["sourceRevision"], revision)
        self.assertFalse(result["canonicalWrite"])
        self.assertEqual(hashlib.sha256(original.read_bytes()).hexdigest(), digest)
        return result

    def test_artwork_and_cosplay_use_full_declared_rgba_training_extent(self):
        from PIL import Image, ImageDraw
        source = self.root / "analytic-original.png"
        image = Image.new("RGBA", (768, 544), (29, 68, 109, 255))
        draw = ImageDraw.Draw(image)
        draw.ellipse((118,70,445,398),fill=(234,166,45,255),outline=(16,25,48,255),width=7)
        image.save(source)
        for profile in ("E01", "E02"):
            with self.subTest(profile=profile):
                result = self.prepare(profile,"standaloneImageTrainingSeed",source,"image/png",
                                      {"window":0,"artworkScale":"detail","textureScale":2})
                fields = result["fields"]
                self.assertEqual(fields["media"]["shape"][-3:], [4,512,512])
                self.assertEqual(len(fields["media"]["values"]),4*512*512)
                self.assertTrue(result["source"]["nativeWindowPreserved"])
                self.assertEqual(fields["textureResidual"]["shape"][-2:], [512,512])

    def test_noncodec_artwork_preparation_omits_unused_texture_supervision(self):
        from PIL import Image, ImageDraw
        source = self.root / "noncodec-original.png"
        image = Image.new("RGBA", (768, 544), (29, 68, 109, 255))
        ImageDraw.Draw(image).rectangle((31,82,445,398),fill=(234,166,45,255))
        image.save(source)
        result = self.prepare("E01", "standaloneImageTrainingSeed", source, "image/png",
            {"window":0,"artworkScale":"overview","artworkTextureRequired":False})
        fields = result["fields"]
        self.assertEqual(fields["media"]["shape"][-3:], [4,512,512])
        self.assertEqual(fields["valid"]["shape"], fields["media"]["shape"])
        self.assertNotIn("textureSource", fields)
        self.assertNotIn("textureResidual", fields)
        self.assertNotIn("textureValid", fields)
        self.assertNotIn("textureConditioning", result["source"])
        self.assertEqual(result["source"]["artworkScale"],"overview")

    def test_animation_retains_real_source_clock_and_full_native_sample(self):
        from PIL import Image, ImageDraw
        source=self.root / "analytic-motion.gif"
        frames=[]
        for i in range(6):
            image=Image.new("RGBA",(64,64),(25,40,65,255))
            ImageDraw.Draw(image).rectangle((5+i*7,16,23+i*7,35),fill=(236,180,60,255))
            frames.append(image)
        frames[0].save(source,save_all=True,append_images=frames[1:],
                       duration=[70,80,100,90,120,110],loop=0,disposal=2)
        result=self.prepare("E04","standaloneAnimationTrainingSeed",source,"image/gif",
                            {"animationVisit":0,"animationVisitSchedule":"per-corpus-epoch"})
        self.assertTrue(result["fields"]["media"]["shape"])
        self.assertFalse(result["source"]["paddingIsObserved"])
        self.assertIsNotNone(result["source"]["clock"])
