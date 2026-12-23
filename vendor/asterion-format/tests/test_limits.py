from pathlib import Path
import tempfile,unittest,threading,random
from asterion.store import *
from asterion.engine import Environment
from asterion.reason import check_formula
class Limits(unittest.TestCase):
    def test_cancel_before_run(self):
        event=threading.Event();event.set()
        with Package("samples/packages/Waves.asterion") as p,self.assertRaises(Fault) as fail:
            Environment(p).run("Waves/frame",{"tick":1},cancel=event)
        self.assertEqual(fail.exception.code,"E_CANCELLED")
    def test_formal_sort_confusion(self):
        v=dict(variables={"x":"bool"},claim={"op":"lt","args":[{"op":"input","name":"x"},{"op":"lit","value":1}]})
        with self.assertRaises(Fault) as fail: check_formula(v)
        self.assertEqual(fail.exception.code,"E_TYPE")
    def test_schema_and_compressed_integrity(self):
        with tempfile.TemporaryDirectory() as d:
            file=Path(d)/"a"
            with Package(file,create=True) as p:
                p.commit(expected=None,package_id="C",profile="knowledge",resources={"r":b"a"*65536})
                p.db.execute("UPDATE blocks SET size=8")
                with self.assertRaises(Fault):p.verify()
                p.db.execute("CREATE VIEW unrelated AS SELECT 1")
            with self.assertRaises(Fault):Package(file)
    def test_random_corruption_of_canonical_blocks(self):
        rng=random.Random(2091)
        with tempfile.TemporaryDirectory() as d,Package(Path(d)/"a",create=True) as p:
            data=rng.randbytes(512)
            p.commit(expected=None,package_id="Fuzz",profile="knowledge",resources={"r":data})
            for i in range(120):
                x=bytearray(data);x[rng.randrange(len(x))]^=1<<rng.randrange(8)
                p.db.execute("UPDATE blocks SET payload=?",(x,))
                with self.assertRaises(Fault): b"".join(p.stream("r"))
