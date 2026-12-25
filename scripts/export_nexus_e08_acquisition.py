"""Generate the shared wider E08 perception and private masked-image curriculum."""
from pathlib import Path
import sys
import argparse
from hashlib import sha256
ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/'vendor/asterion-format'))
from asterion.owned import portable
from asterion.owned.bootstrap_identification import _product,_curriculum,_shapes,_LIMITS
from asterion.owned.bootstrap_media import boundary,parameters
from asterion.owned.contracts import Architecture,canonical,digest
from asterion.owned.graph_contract import GraphArchitecture,validate_graph

def spec_profile():
    spec=Architecture('E08',width=16, depth=2, heads=2, latent_channels=8,context_width=16,
        codec_widths=(16,24),vocabulary=264,window=8,memory_slots=4,instances=8,landmarks=2,
        region_classes=3,input_channels=3)
    profile=dict(id='visual-regions-64-v2',extent=[64,64],token_capacity=128,context_capacity=128,
                 construction=dict(nodes=8,label_tokens=16),supervision='observed-2d-regions/1')
    return spec,profile

STAGE='recognition.masked-visual'
def templates():
    spec,profile=spec_profile()
    source,heads=_product(spec,profile)
    programs,components,stages=_curriculum(spec,profile,source,heads)
    bank=parameters(source['parameters'])
    provenance=dict(author='asterion-developed',purpose='initial-owned-acquisition',ownedArchitecture=spec.record(),
        acquisitionComponents=components,recognitionProfile=profile,recognitionSupervision=profile['supervision'],
        parameterNames={k:k.removeprefix('parameter/') for k in bank})
    arch=GraphArchitecture('E08',programs,bank,{k:boundary('E08',k,g) for k,g in programs.items()},provenance,_LIMITS)
    full=dict(architecture=arch.record(),stages=stages)
    # Share every pyramid tensor, not a similarly named parallel encoder.
    # Masked RGB and two local contrast channels are measured from withheld
    # actual source pixels. The auxiliary head is discarded at transfer.
    shared={k:v for k,v in _shapes(spec).items() if k.startswith(('stages.','projections.'))}
    shared['masked_prediction.weight']={'shape':[5,spec.width,1,1],'dtype':'f32le'}
    shared['masked_prediction.bias']={'shape':[5],'dtype':'f32le'}
    builder=portable.ProgramBuilder(shared,{'image':[1,3,64,64]})
    x='image';levels=[]
    for i in range(len(spec.codec_widths)):
        x=builder.convolution(x,f'stages.{i}.0',stride=2,padding=1)
        x=builder.residual(x,f'stages.{i}.1')
        levels.append(builder.convolution(x,f'projections.{i}'))
    pixels=levels[0]
    for level in levels[1:]:
        resized=builder.node('bilinear',(level,),builder.shapes[pixels],height=32,width=32)
        pixels=builder.binary('add',pixels,resized)
    g=builder.finish({'prediction':builder.convolution(pixels,'masked_prediction')})
    g.update(entry='masked-visual',owned_architecture=digest(spec.record()))
    validate_graph(g,**_LIMITS)
    bank=parameters(shared)
    raw_source=dict(author='asterion-developed',purpose='private-component-study',task=STAGE,
        preparation='verified-original-masked-visual/1',ownedArchitecture=spec.record(),
        parameterNames={k:k.removeprefix('parameter/') for k in bank})
    raw_arch=GraphArchitecture('E08',{STAGE:g},bank,{STAGE:boundary('E08',STAGE,g)},raw_source,_LIMITS)
    raw=dict(architecture=raw_arch.record(),stages=[dict(entry=STAGE,corpus=STAGE,weight=1,
        inputs={'image':'image'},objectives=[dict(output='prediction',kind='mse',target='target',validity='valid',weight=1)])])
    return full,raw

def main():
    parser=argparse.ArgumentParser();parser.add_argument('--write',action='store_true');args=parser.parse_args()
    full,raw=templates()
    for name,value in [('recognition-graphs-v2',full),('recognition-library-graphs-v1',raw)]:
        path=ROOT/f'app/src/main/assets/asterion/{name}.json'
        data=canonical(value)+b'\n'
        if args.write:path.write_bytes(data)
        assert path.read_bytes()==data, name
        print(name,sha256(data).hexdigest(),len(data))
    # Keep the tiny raw topology beside the Files validator. Native compares
    # parsed graph values to this very template (not Python-vs-Rust float
    # serialization hashes), so Android cannot substitute a different learner.
    native=ROOT/'vendor/asterion-format/native/src/initial_visual_pretraining.json'
    encoded=canonical(raw)+b'\n'
    if args.write:native.write_bytes(encoded)
    assert native.read_bytes()==encoded,'Files raw E08 template differs'
if __name__=='__main__':main()
