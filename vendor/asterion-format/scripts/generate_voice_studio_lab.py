"""Generate an acoustic-only E06 studio component from actual production slots."""
import json, hashlib
from pathlib import Path
from generate_voice_studio_topology import build
from asterion.owned import portable
from asterion.owned.bootstrap_media import Join, boundary
from asterion.owned.graph_contract import GraphArchitecture

TASK = 'voice.waveform-continuation'
N = 4096
def laboratory():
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
    graph=b.finish(dict(reconstruction=restored,continuation=predicted,futureDelta=diff))
    params={k:full['parameters'][k] for k in graph['parameters']}
    assert all(k.startswith(('parameter/waveform.','parameter/alignment_features.','parameter/transcription_context.')) for k in params)
    source=dict(author='asterion-developed',purpose='private-component-study',task=TASK,
                preparation='nexus-direct-originals/1',ownedArchitecture=spec,voiceCapacityEdition=source['voiceCapacityEdition'],
                acousticEntry='voice.transcription.context',
                acousticSampling='verified-original-observed-mono-48khz-studio-causal-pcm/2')
    architecture=GraphArchitecture('E06',{TASK:graph},params,{TASK:boundary('E06',TASK,graph)},source,dict(maximum_nodes=800,maximum_parameters=400,maximum_tensor_elements=600000,maximum_total_elements=80000000)).record()
    objectives=[dict(kind='l1',output=o,target=t,weight=1) for o,t in
                [('reconstruction','media'),('continuation','future'),('futureDelta','futureDeltaTarget')]]
    return dict(architecture=architecture,stages=[dict(entry=TASK,corpus='local',weight=1,inputs={k:k for k in graph['inputs']},objectives=objectives)])
if __name__=='__main__':
    out=Path(__file__).resolve().parents[3]/'app/src/main/assets/asterion/voice-studio-acoustic-lab.json'
    data=json.dumps(laboratory(),sort_keys=True,separators=(',',':'),ensure_ascii=False).encode()
    out.write_bytes(data)
    print(len(data),hashlib.sha256(data).hexdigest())
