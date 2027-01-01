import hashlib
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import prepare_nexus_ovest as ovest

class ModelPromotionTest(unittest.TestCase):
    def test_close_write_handle_before_promotion(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            source, out = root/'source', root/'out'
            source.mkdir(); out.mkdir(); data = b'actual pinned bytes'
            (source/'input.onnx').write_bytes(data)
            handles=[]
            named=tempfile.NamedTemporaryFile
            replace=ovest.os.replace
            def tracked(*a, **k):
                value=named(*a, **k); handles.append(value); return value
            def closed_before_replace(a,b):
                self.assertTrue(handles[-1].closed)
                replace(a,b)
            with patch.object(ovest.tempfile,'NamedTemporaryFile',tracked), patch.object(ovest.os,'replace',closed_before_replace):
                ovest.stage_model(out,'encoder.onnx','input.onnx',len(data),hashlib.sha256(data).hexdigest(),source)
            self.assertEqual((out/'encoder.onnx').read_bytes(),data)
            self.assertEqual(list(out.glob('.model-*')),[])

    def test_windows_checkout_license_reproduces_exact_upstream_bytes(self):
        exact=Path(ovest.__file__).with_name('LICENSE-OVEST-Whisper.txt').read_bytes().replace(b'\r\n',b'\n')
        with tempfile.TemporaryDirectory() as work:
            license=Path(work)/'LICENSE'
            license.write_bytes(exact.replace(b'\n',b'\r\n'))
            self.assertEqual(ovest.verified_license(license),exact)
            license.write_bytes(exact+b'changed')
            with self.assertRaises(ValueError):
                ovest.verified_license(license)

    def test_only_exact_retained_bytes_can_be_reused(self):
        with tempfile.TemporaryDirectory() as work:
            out=Path(work)
            verified=b'complete verified model'
            (out/'.model-truncated').write_bytes(verified[:-1])
            (out/'.model-complete').write_bytes(verified)
            with patch.object(ovest.urllib.request,'urlopen',side_effect=AssertionError('should recover exact complete bytes')):
                ovest.stage_model(out,'decoder.onnx','ignored',len(verified),hashlib.sha256(verified).hexdigest())
            self.assertEqual((out/'decoder.onnx').read_bytes(),verified)
            self.assertTrue((out/'.model-truncated').exists())

if __name__ == '__main__': unittest.main()
