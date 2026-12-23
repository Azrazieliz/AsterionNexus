"""Reproduce the native profile examples from the preserved public v0.2 binaries."""
import struct, subprocess, shutil, tempfile
from pathlib import Path
from asterion.store import Package
from samples.build import obj, view

def build(dest):
    dest.mkdir(exist_ok=True,parents=True)
    old=Path(__file__).parent/"packages"
    with tempfile.TemporaryDirectory() as work:
        clip=Path(work)/"SignalMedia.asta"
        shutil.copyfile(old/clip.name,clip)
        with Package(clip,writable=True) as p:
            with open(Path(__file__).parent/"source/signal.webm","rb") as f: source=f.read()
            ivf=subprocess.check_output(["ffmpeg","-v","error","-i","pipe:0","-c:v","copy","-f","ivf","pipe:1"],input=source)
            pos=32;packets=[];offset=0
            while pos<len(ivf):
                n,_=struct.unpack_from("<IQ",ivf,pos);pos+=12
                packet=ivf[pos:pos+n];pos+=n;at=source.index(packet,offset);offset=at+n
                packets.append(dict(offset=at,size=n,key=not bool(packet[0]&1),ms=len(packets)*50))
            clip_rev=p.commit(expected=p.head(),objects=[obj("clip","media:clip",dict(durationMs=1000,
                video=dict(resource="oscillation",codec="vp8",packets=packets),audio=dict(resource="tone",codec="pcm16-wav")))])
            with Package(dest/"Phase.astk",create=True) as outer:
                outer.commit(expected=None,package_id="Phase",profile="knowledge",
                    objects=[view("phase","clip","Phase reference",source="SignalMedia/clip")],
                    embedded=[(p,clip_rev)],dependencies={"SignalMedia":clip_rev},metadata={"studio":{"home":"Phase/phase"}})
        shutil.copyfile(old/"Cranial.asterion",dest/"Cranial.asterion")
        with Package(dest/"Cranial.asterion",writable=True) as p:
            comp=p.object("grow");comp["value"]["compatibleBackends"]=["wasmi/0.46.0"]
            p.commit(expected=p.head(),objects=[comp],reason="qualified-portable-backend")

def section_board(dest):
    import zlib, math
    def chunk(tag, data):
        return struct.pack(">I",len(data))+tag+data+struct.pack(">I",zlib.crc32(tag+data)&0xffffffff)
    width,height=160,64
    pixels=bytearray()
    profile=[round(24+11*math.sin(x/22)+7*math.sin(x/10)) for x in range(width)]
    for y in range(height):
        pixels.append(0)
        for x in range(width):
            depth=y-profile[x]
            pixels.extend((24,49,60) if depth<0 else (83+min(depth,35)*2,145+min(depth,30),128-min(depth,40)))
    png=b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">IIBBBBB",width,height,8,2,0,0,0))+chunk(b"IDAT",zlib.compress(pixels))+chunk(b"IEND",b"")
    bed=obj("bed","survey:profile",dict(samples=profile,unit="metres",description="Depth along the authored survey transect."))
    image=obj("section","survey:section",dict(resource="crossSection",mime="image/png"))
    bed["refs"]=[dict(relation="portrayedBy",target="Transect/section",type=image["type"])]
    board=view("transect","board","Survey transect",panels=[
       dict(bounds=[0,0,640,490],source="Transect/bed",projection="series",path=["samples"]),
       dict(bounds=[0,510,640,490],source="Transect/section",projection="raster"),
       dict(bounds=[660,0,340,490],source="Transect/bed",projection="relations"),
       dict(bounds=[660,510,340,490],source="Transect/bed",projection="text",path=["description"])])
    with Package(dest/"Transect.asterion",create=True) as outer:
        outer.commit(expected=None,package_id="Transect",profile="intelligence",objects=[bed,image,board],
            resources={"crossSection":png},metadata={"studio":{"home":"Transect/transect"}})

if __name__=="__main__":
    dest=Path(__file__).parent/"native"
    build(dest)
    section_board(dest)
