"""Real, incompressible half-GiB file; open and inspect in a fresh process."""
from pathlib import Path
import tempfile, sys, random, resource, time, subprocess, json, os
from asterion.store import Package,CHUNK

class Stream:
    def __init__(self):
        self.r=random.Random(3104517)
        self.left=int(os.environ.get("ASTERION_BENCH_MIB","512"))*CHUNK
    def read(self,n):
        n=min(n,self.left)
        self.left-=n
        return self.r.randbytes(n)

def inspect(path):
    start=time.monotonic()
    with Package(path) as p:
        assert p.object("Definition")["value"]["unit"]=="ms"
        assert len(b"".join(p.stream("instrument",start=500*CHUNK-7,stop=500*CHUNK+7)))==14
    rss=resource.getrusage(resource.RUSAGE_SELF).ru_maxrss
    assert rss<128*1024 # Linux KiB
    print(json.dumps({"physicalBytes":os.stat(path).st_size,"payloadBytes":int(os.environ.get("ASTERION_BENCH_MIB","512"))*CHUNK,
                      "peakReaderKiB":rss,"readExtent":14,"elapsedMs":round(1000*(time.monotonic()-start))}))

if __name__=="__main__":
    if len(sys.argv)>1: inspect(sys.argv[1])
    else:
        with tempfile.TemporaryDirectory() as d:
            path=Path(d)/"Large.astk"
            with Package(path,create=True) as p:
                p.commit(expected=None,package_id="Large",profile="knowledge",compress=False,
                         resources={"instrument":Stream()},objects=[dict(id="Definition",type="core:data",refs=[],value={"unit":"ms"})])
            subprocess.run([sys.executable,__file__,str(path)],check=True)
