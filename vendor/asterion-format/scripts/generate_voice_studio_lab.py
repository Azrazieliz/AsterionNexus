"""Generate an acoustic-only E06 studio component from actual production slots."""
import json, hashlib, math
from pathlib import Path
from generate_voice_studio_topology import build
from asterion.owned import portable
from asterion.owned.bootstrap_media import Join, boundary
from asterion.owned.graph_contract import GraphArchitecture

TASK = 'voice.waveform-continuation'
N = 4096
def laboratory(spectral=False):
    full=build()['architecture']
    source=full['source']
    spec=source['ownedArchitecture']
    table={k.removeprefix('parameter/'): {'shape':v['shape'],'dtype':v['dtype']}
           for k,v in full['parameters'].items()}
    manifest={'architecture':spec,'parameters':table}
    b=Join(table,{'media':[1,1,N],'time':[1],'native_mask':[1,1,1,4]})
    def apply(entry,root='',extent=None,**inputs):
        return b.apply(portable.lower(manifest,entry,{k:list(b.shapes[v]) for k,v in inputs.items()},
                                     root=root,output_extent=extent),**inputs)
    encoded=apply('codec.encode',root='waveform',media='media')['latent']
    restored=apply('codec.decode',root='waveform',extent=[N],latent=encoded)['media']
    context=apply('voice.transcription.context',media='media')['context']
    velocity=apply('media.velocity',root='waveform',state=encoded,time='time',source=encoded,
                   native=context,native_mask='native_mask')['velocity']
    predicted=apply('codec.decode',root='waveform',extent=[N],latent=b.binary('add',encoded,velocity))['media']
    diff=b.binary('sub',b.slice(predicted,[0,0,1],[1,1,N-1]),b.slice(predicted,[0,0,0],[1,1,N-1]))
    outputs=dict(reconstruction=restored,continuation=predicted,futureDelta=diff)
    objectives=[dict(kind='l1',output=o,target=t,weight=1) for o,t in
                [('reconstruction','media'),('continuation','future'),('futureDelta','futureDeltaTarget')]]
    projection=[]
    if spectral:
        # Fixed Q20 Hann-windowed DFT quadratures. Coefficients are explicit
        # exact graph constants, not trainable filters that could evade the
        # independent measurement. Three clocks measure expressive transients
        # and spectral richness without requiring raw phase agreement.
        bands={
            64:[1,2,3,4,6,8,12,16,24,31],
            256:[1,2,3,4,5,6,8,10,12,16,24,32,48,64,96,127],
            1024:[1,2,3,4,5,6,8,10,12,16,24,32,48,64,96,128,192,256,384,511]}
        def log_magnitude(x):
            return b.unary('log',b.binary('add',b.binary('mul',b.unary('sqrt',b.binary('add',x,scalar=1e-8)),scalar=32),scalar=1))
        for window,indices in bands.items():
            count=len(indices);hop=window//2
            hann=[0.5-0.5*math.cos(2*math.pi*i/(window-1)) for i in range(window)]
            scale=2/sum(hann)
            coeff=[round((1<<20)*scale*hann[i]*func(2*math.pi*k*i/window))
                  for func in (math.cos,math.sin) for k in indices for i in range(window)]
            # Integer constants remain exactly representable. Scaling by a
            # power of two preserves the host measurement's coefficient bits.
            basis=b.constant([2*count,1,window],coeff)
            weight=b.binary('mul',basis,scalar=1/(1<<20))
            windows=(N-window)//hop+1
            targets={}
            for label,x in [('prefix',restored),('future',predicted)]:
                y=b.node('conv',(x,weight),[1,2*count,windows],stride=[hop],padding=[0])
                re=b.slice(y,[0,0,0],[1,count,windows]);im=b.slice(y,[0,count,0],[1,count,windows])
                mag=log_magnitude(b.binary('add',b.binary('mul',re,re),b.binary('mul',im,im)))
                out=f'{label}Spectrum{window}';target=out+'Target'
                outputs[out]=mag;objectives.append(dict(kind='l1',output=out,target=target,weight=1));targets[label]=target
            projection.append(dict(kind='quadrature',basis=basis,window=window,hop=hop,bands=count,targets=targets))
        # Frame-aligned RMS and first-difference envelopes avoid accepting
        # a quiet averaged waveform as articulate. Native adaptive pooling
        # uses honest floor/ceil intervals, including the last observed tail.
        for label,x in [('prefix',restored),('future',predicted)]:
            dx=b.binary('sub',b.slice(x,[0,0,1],[1,1,N-1]),b.slice(x,[0,0,0],[1,1,N-1]))
            for kind,z in [('energy',x),('articulation',dx)]:
                sq=b.transpose(b.binary('mul',z,z),[0,2,1])
                y=b.node('adaptive_avg_pool',(sq,),[1,64,1],length=64)
                out=f'{label}{kind.title()}';target=out+'Target'
                outputs[out]=log_magnitude(y)
                objectives.append(dict(kind='l1',output=out,target=target,weight=1))
                projection.append(dict(kind=kind,source=label,target=target,bins=64))
    graph=b.finish(outputs)
    params={k:full['parameters'][k] for k in graph['parameters']}
    assert all(k.startswith(('parameter/waveform.','parameter/alignment_features.','parameter/transcription_context.')) for k in params)
    source=dict(author='asterion-developed',purpose='private-component-study',task=TASK,
                preparation='nexus-direct-originals/1',ownedArchitecture=spec,voiceCapacityEdition=source['voiceCapacityEdition'],
                acousticEntry='voice.transcription.context',
                acousticSampling=('verified-original-observed-mono-48khz-studio-spectral-pcm/3' if spectral else 'verified-original-observed-mono-48khz-studio-causal-pcm/2'))
    architecture=GraphArchitecture('E06',{TASK:graph},params,{TASK:boundary('E06',TASK,graph)},source,dict(maximum_nodes=1000 if spectral else 800,maximum_parameters=400,maximum_tensor_elements=600000,maximum_total_elements=80000000)).record()
    return dict(**({'projection':projection} if spectral else {}),architecture=architecture,stages=[dict(entry=TASK,corpus='local',weight=1,inputs={k:k for k in graph['inputs']},objectives=objectives)])
if __name__=='__main__':
    import argparse
    parser=argparse.ArgumentParser()
    parser.add_argument("--spectral",action="store_true")
    args=parser.parse_args()
    file='voice-studio-spectral-lab.json' if args.spectral else 'voice-studio-acoustic-lab.json'
    out=Path(__file__).resolve().parents[3]/'app/src/main/assets/asterion'/file
    data=json.dumps(laboratory(args.spectral),sort_keys=True,separators=(',',':'),ensure_ascii=False).encode()
    out.write_bytes(data)
    print(len(data),hashlib.sha256(data).hexdigest())
