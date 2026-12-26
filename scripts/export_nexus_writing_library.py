"""Lower E07's actual shared language parameters for self-supervised books.
The graph consumes an observed prefix and teacher-forced continuation; no
invented plot, truth label, style score or prerequisite four-study document.
"""
from pathlib import Path
from hashlib import sha256
from math import prod
import sys
root = Path(__file__).resolve().parents[1]
sys.path.insert(0,str(root/'vendor/asterion-format'))
from asterion.owned import bootstrap_writing as w, portable
from asterion.owned.contracts import Architecture, canonical, digest
from asterion.owned.graph_contract import GraphArchitecture

for version,width,depth,heads,ctx,exact in [
    ('v1',8,1,1,8,False),('v2',256,8,8,128,True),('v3',768,16,12,256,True),('v4',1024,24,16,512,True),('v5',1280,32,20,768,True),('v6',1536,40,24,1024,True),('v7',2048,44,32,1024,True)]:
    spec=Architecture('E07',width=width,depth=depth,heads=heads,context_width=ctx,vocabulary=264,latent_channels=2,codec_widths=(4,),window=4,memory_slots=2,sample_rate=8000)
    full=w.writing_template(spec,context=256,tokens=256,request_context=2944,request_tokens=256,exact_resources=exact)['architecture']
    manifest=dict(architecture=spec.record(),parameters=w._descriptors(spec))
    context=1024; tokens=256
    b=portable.ProgramBuilder(manifest['parameters'],{'brief_tokens':[1,context],'tokens':[1,tokens]})
    b.inputs['brief_tokens']['conversion']=dict(to='f32',rounding='exact',purpose='lossless-integer-index',**{'from':['int32']})
    native=w._apply(b,manifest,'intent',tokens='brief_tokens')['context']
    mask=b.reshape(b.binary('not_equal','brief_tokens',scalar=0),[1,1,1,context])
    program=b.finish(w._apply(b,manifest,'sequence',tokens='tokens',native=native,native_mask=mask))
    program.update(entry='sequence',owned_architecture=digest(manifest['architecture']))
    name='writing.library-continuation'
    parameters={key:full['parameters'][key] for key in program['parameters']}
    assert parameters and len(parameters)<len(full['parameters'])
    source=dict(author='asterion-developed',purpose='private-component-study',task=name,ownedArchitecture=spec.record(),preparation='verified-original-ordered-utf8-continuation/1',parameterNames={k:k.removeprefix('parameter/') for k in parameters})
    limits=w.exact_graph_limits([program]) if exact else w._LIMITS
    arch=GraphArchitecture('E07',{name:program},parameters,{name:w._boundary(name,program)},source,limits).record()
    stages=[dict(entry=name,corpus=name,inputs={'brief_tokens':'brief_tokens','tokens':'tokens'},objectives=[dict(kind='cross_entropy',output='logits',class_axis=2,target='targets',weight=1,ignore_index=-100)],weight=1)]
    data=canonical(dict(architecture=arch,stages=stages))+b'\n'
    out=root/f'app/src/main/assets/asterion/writing-library-graphs-{version}.json'
    if '--write' in sys.argv: out.write_bytes(data)
    assert out.read_bytes()==data
    print(version,'asset',sha256(data).hexdigest(),'bytes',len(data),'graph',sha256(canonical(program)).hexdigest(),'shared parameters',sum(prod(v['shape']) for v in parameters.values()))
