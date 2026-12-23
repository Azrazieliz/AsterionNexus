"""Reproduce the distribution fixtures. Outputs contain only authored public example data."""
from contextlib import ExitStack
from pathlib import Path
import math, struct, tempfile, wave, io, json
from asterion.store import Package,canonical,digest
from asterion.language import compile_source
from asterion.engine import Environment
from asterion.evolution import evolve
from asterion.model import ABI
from asterion.components import JSON_ABI
from importlib.metadata import version

HERE=Path(__file__).parent
def obj(name,ty,value,**more): return dict(id=name,type=ty,value=value,refs=[],**more)
def view(name,kind,title,**fields): return obj(name,"core:representation",dict(kind=kind,title=title,**fields))
def ref(name,ty):return {"relation":"uses","target":name,"type":ty}
def build(dest):
    dest=Path(dest);dest.mkdir(exist_ok=True,parents=True)
    with ExitStack() as stack:
        def make(name,suffix,profile,objects=(),**kwargs):
            p=stack.enter_context(Package(dest/(name+suffix),create=True))
            p.commit(expected=None,package_id=name,profile=profile,objects=objects,**kwargs)
            return p
        def compiled(stem,suffix,extra,home=None):
            code=compile_source((HERE/"source"/(stem+".ast")).read_text())
            objects=code.pop("objects")+extra
            for o in objects:
                if o["id"]=="amplitude":o["authority"]="editable"
            return make(code.pop("package_id"),suffix,code.pop("profile"),objects,**code,metadata={"studio":{"home":home}} if home else {})
        archive=compiled("archive",".astk",[view("index","table","Sounding archive",description="Depth and water temperature at four fictional sampling stations.",entry="Archive/deeper",parameter="limit",initial=30)],"Archive/index")
        waves=compiled("waves",".asterion",[view("interference","curve","Two travelling waves",description="Advance the clock to inspect integer displacements across 64 positions.",entry="Waves/frame",inputs={"tick":0},timeline={"name":"tick","max":63})],"Waves/interference")
        compiled("cells",".asterion",[obj("system","simulation:system",{"initial":[0]*15+[1]+[0]*16,"maxTicks":256,"transition":"Cells/step"}),
             view("history","lattice","Neighbour propagation",description="Inspect how one active site changes its two neighbours at every time step.",
                  system="Cells/system",maxTicks=32)],"Cells/history")
        note=view("chapter","page","Reading a sounding",description="Field notes from a synthetic hydrographic survey.",blocks=[
            {"kind":"paragraph","text":"Each station records depth in metres and temperature in degrees Celsius. Use the archive to isolate observations below a chosen depth."},
            {"kind":"object","label":"Explore the station measurements","target":"FieldNotes/soundings"},
            {"kind":"object","label":"Inspect the sound sample","target":"FieldNotes/listen"}])
        wav=io.BytesIO()
        with wave.open(wav,"wb") as w:
            w.setparams((1,2,8000,0,"NONE","uncompressed"))
            w.writeframes(b"".join(struct.pack("<h",int(6600*math.sin(2*math.pi*220*i/8000)*(1-i/8000))) for i in range(8000)))
        media=make("SignalMedia",".asta","asset",[
            obj("signal","media:signal",dict(video="oscillation",audio="tone",durationMs=1000,frameRate=20,origin="procedural",meaning="one-second phase reference")),
            obj("frameAt","core:operator",dict(inputs={"milliseconds":"int"},output="int",body={"op":"quot","args":[{"op":"input","name":"milliseconds"},{"op":"lit","value":50}]}))],
            resources={"tone":wav.getvalue(),"oscillation":(HERE/"source/signal.webm").read_bytes()},entrypoints=["frameAt"])
        media_view=view("playback","media","Phase reference",description="Play the original video and tone against one clock.",
                        items=[{"package":"SignalStudy","embedded":"SignalMedia","resource":"oscillation","mime":"video/webm"},
                               {"package":"SignalStudy","embedded":"SignalMedia","resource":"tone","mime":"audio/wav"}])
        make("SignalStudy",".astk","knowledge",[media_view],embedded=[(media,media.head())],dependencies={"SignalMedia":media.head()},metadata={"studio":{"home":"SignalStudy/playback"}})
        subject=obj("ridge","geometry:polyline",dict(points=[[20,80],[70,45],[120,68],[170,30],[230,64]],color="#b7dcac"),authority="editable")
        datum=obj("axis","geometry:polyline",dict(points=[[10,92],[245,92]],color="#829484"))
        layout=view("section","layers","Section profile",description="Move a survey vertex to revise its authoritative coordinates.",
                    extent=[256,112],layers=["Section/axis","Section/ridge"])
        layout["refs"]=[{"relation":"represents","target":"Section/"+o["id"],"type":o["type"]} for o in [datum,subject]]
        make("Section",".astk","knowledge",[subject,datum,layout],metadata={"studio":{"home":"Section/section"}})
        asset=make("Echo",".asta","asset",[
            obj("waveform","audio:signal",{"sampleRate":8000,"unit":"pcm16","resource":"sound","operation":"Echo/sampleTime"}),
            obj("sampleTime","core:operator",{"inputs":{"seconds":"int"},"output":"int","body":{"op":"mul","args":[{"op":"input","name":"seconds"},{"op":"lit","value":8000}]}})],
            resources={"sound":wav.getvalue()},entrypoints=["sampleTime"])
        knowledge=make("Acoustics",".astk","knowledge",[obj("echo","acoustics:observation",{"asset":"Echo/waveform","medium":"water"},
            provenance={"origin":"procedural"})],embedded=[(asset,asset.head())],dependencies={"Echo":asset.head()})
        make("FieldNotes",".asterion","intelligence",[note,view("soundings","table","Survey stations",entry="FieldNotes/deeper",parameter="limit",initial=30),
            obj("deeper","core:operator",dict(inputs={"limit":"int"},output="list",body={"op":"call","target":"Archive/deeper","inputs":{"limit":{"op":"input","name":"limit"}}})),
            view("listen","media","Synthetic echo",items=[{"package":"Acoustics","embedded":"Echo","resource":"sound","mime":"audio/wav"}])],
             entrypoints=["deeper"],embedded=[(archive,archive.head()),(knowledge,knowledge.head())],dependencies={"Archive":archive.head(),"Acoustics":knowledge.head()},metadata={"studio":{"home":"FieldNotes/chapter"}})
        a,b="Inside aperture","Inside boundary"
        x={"op":"input","name":"x"}
        make("Inclusion",".asterion","intelligence",[
            obj("transmit","theory:derivation",dict(premises=[{"implies":[a,b]},a],steps=[{"rule":"premise","index":0},{"rule":"premise","index":1},
                {"rule":"modus_ponens","implication":0,"antecedent":1}],conclusion=b)),
            obj("square","theory:formula",dict(variables={"x":"int"},assumptions=[],claim={"op":"not","args":[{"op":"lt","args":[{"op":"mul","args":[x,x]},{"op":"lit","value":0}]}]})),
            obj("unresolved","theory:formula",dict(variables={},claim={"op":"gap","reason":"No operational evaluator for visual balance."}))],metadata={"studio":{"home":"Inclusion/transmit"}})
        evaluator=compiled("estimator",".asterion",[])
        state=make("Calibration",".astmodel","model",[obj("slope","model:parameter",1,authority="evolvable")])
        first=state.head();state.branch("baseline",first)
        policy=dict(package="Calibration",target="slope",entry="Evaluator/predict",evaluator=evaluator.head(),
                    candidates=[-1,0,1,2,3,4],train=[{"input":2,"target":6},{"input":3,"target":9}],
                    holdout=[{"input":5,"target":15},{"input":6,"target":18}])
        evolve(state,"main",first,Environment(evaluator),policy,authorize=digest(canonical(policy)))
        def floats(values): return struct.pack("<"+"f"*len(values),*values)
        def tensor(name,shape,raw):return dict(dtype="f32le",resource=name,shape=shape,sha256=digest(raw))
        base=floats([1,0,0,1]);a=floats([1,-1]);b0=floats([0,0])
        baseobj=obj("linear","model:linear",dict(abi=ABI,shape=[2,2],conditioning="feature-pair/v1",output="projection/v1",weight=tensor("W",[2,2],base)))
        def adapter(b):
            return obj("adapter","model:lora",dict(abi=ABI,base=digest(canonical(baseobj)),rank=1,alpha=1,
                       A=tensor("A",[1,2],a),B=tensor("B",[2,1],b)))
        p=make("Projection",".astmodel","model",[baseobj,adapter(b0)],resources={"W":base,"A":a,"B":b0})
        p.branch("initial",p.head())
        # Fixed down projection, fit the two up-projection coefficients by squared-error SGD.
        b=[0.,0.]
        samples=[([1,0],[3,-1]),([0,1],[-2,2])]
        for epoch in range(12):
            for inputs,target in samples:
                u=inputs[0]-inputs[1]
                for j in range(2):
                    b[j]+=0.5*(target[j]-(inputs[j]+b[j]*u))*u
        trained=floats(b)
        p.commit(expected=p.head(),objects=[adapter(trained),obj("training","model:training",dict(origin="procedural",samples=samples_to_json(samples),epochs=12,
            optimizer="SGD fixed-A",holdout=[{"input":[2,1],"target":[4,0]}]))],resources={"B":trained},reason="train-rank-one")
        from samples.array_rig import instrument
        instrument(make,obj,view)
        art(dest,make)
def samples_to_json(samples): return [dict(input=i,target=t) for i,t in samples]
def art(dest,make):
    provenance={"repository":"Azrazieliz/AsterionArt","revision":"eb911c826b1fde15bd3adb0fdab3fb3c4a438fe3","path":"spec/taxonomies/character_v4_authored_overlay.json",
                "status":"technical construction study; parameter choices and visual results have no owner rating"}
    concepts=make("ConceptMechanics",".astk","knowledge",[
        obj("SC726","art:concept",dict(label="Nautilus",chambers=12),provenance=provenance),
        obj("SC718","art:concept",dict(label="Jellyfish",canals=16),provenance=provenance),
        obj("SC728","art:concept",dict(label="Stained Glass",facets=5),provenance=provenance)])
    identity=make("Ione",".astk","knowledge",[obj("identity","art:character",dict(name="Ione",region="cranial",attachment="temporal ridge",
         profile="offset ear line",constructionScope="cranial organ only"))],metadata={"com.asterion.astra":{"original":"character","admission":"experimental"}})
    wasm=(HERE/"source/cranial.wasm").read_bytes()
    params=["chambers","canals","facets","strategy","divergence","expression"]
    comp=obj("grow","component:wasm",dict(abi=JSON_ABI,backend="wasmtime/"+version("wasmtime"),inputs={k:"int" for k in params},
              output="json",parameters=params,capabilities=["compute.wasm"],fuel=10_000_000,memory=8*1024*1024,
              export="grow",resource="constructor",sha256=digest(wasm)),provenance={"source":"samples/source/cranial.rs"})
    slots={"chambers":"SC726","canals":"SC718","facets":"SC728"}
    inputs={k:{"op":"read","target":"ConceptMechanics/"+v,"path":[k]} for k,v in slots.items()}
    for k in params[3:]: inputs[k]=dict(op="input",name=k)
    body={"op":"call","target":"Cranial/grow","inputs":inputs}
    op=obj("construct","core:operator",dict(inputs={k:"int" for k in params[3:]},output="json",body=body))
    op["refs"]=[ref("ConceptMechanics/"+x,"art:concept") for x in slots.values()]+[ref("Ione/identity","art:character"),ref("Cranial/grow","component:wasm")]
    for k,lo,hi in [("strategy",0,2),("divergence",-100,100),("expression",-100,100)]:
        op["value"].setdefault("requires",[]).extend([{"op":"lt","args":[dict(op="lit",value=lo-1),dict(op="input",name=k)]},
            {"op":"lt","args":[dict(op="input",name=k),dict(op="lit",value=hi+1)]}])
    v=view("study","mesh","Cranial construction study",description="Inspect the auricular coil, split arch or suspended canopy. Drag to rotate the constructed surface.",
       entry="Cranial/construct",inputs={"strategy":0,"divergence":35,"expression":65},controls=[{"name":"strategy","min":0,"max":2},
              {"name":"divergence","min":-100,"max":100},{"name":"expression","min":-100,"max":100}])
    make("Cranial",".asterion","intelligence",[op,comp,v,obj("quality","core:gap",{"reason":"Owner visual evaluation and complete identity construction are outstanding."})],
         resources={"constructor":wasm},dependencies={p.manifest()["id"]:p.head() for p in (concepts,identity)},
         entrypoints=["construct"],metadata={"studio":{"home":"Cranial/study"}})
if __name__=="__main__":
    import sys
    build(sys.argv[1] if len(sys.argv)>1 else HERE/"packages")
