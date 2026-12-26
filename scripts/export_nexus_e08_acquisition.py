"""Generate the shared wider E08 perception and private masked-image curriculum."""
from pathlib import Path
import sys
import argparse
from hashlib import sha256
import math
import json
ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/'vendor/asterion-format'))
from asterion.owned import portable
from asterion.owned.bootstrap_identification import _product,_curriculum,_shapes,_LIMITS,actual_graph_limits
from asterion.owned.bootstrap_media import boundary,parameters
from asterion.owned.contracts import Architecture,canonical,digest
from asterion.owned.graph_contract import GraphArchitecture,validate_graph
from export_nexus_paged_text_capacity import estimate as paged_estimate

TIERS={'historic':(16,2,2,(16,24)), 'wide':(128,4,8,(128,256,512,1024)),
       'deep':(256,8,8,(256,512,1024,2048)), 'massive':(512,12,16,(640,1280,2560,4096)),
       # Grow the semantic query/relationship transformer independently of
       # the costly deep convolution pyramid. The largest visual operator
       # remains unchanged; only the projections into the new semantic width
       # differ. The exact raw/full pair still shares the acquired pyramid.
       'frontier':(1024,32,32,(640,1280,2560,4096)),
       # Keep the existing expensive image pyramid while substantially
       # expanding independent semantic and relational inference. Large
       # direct roots are admitted only under actual storage/work grants.
       'studio':(2304,48,36,(640,1280,2560,4096))}
def spec_profile(tier='historic'):
    width,depth,heads,codec=TIERS[tier]
    spec=Architecture('E08',width=width, depth=depth, heads=heads, latent_channels=8,context_width=width,
        codec_widths=codec,vocabulary=264,window=8,memory_slots=4,instances=8,landmarks=2,
        region_classes=3,input_channels=3)
    profile=dict(id='visual-regions-64-v2',extent=[64,64],token_capacity=128,context_capacity=128,
                 construction=dict(nodes=8,label_tokens=16),supervision='observed-2d-regions/1')
    return spec,profile

STAGE='recognition.masked-visual'
def templates(tier="historic"):
    spec,profile=spec_profile(tier)
    source,heads=_product(spec,profile,exact_limits=tier!="historic")
    programs,components,stages=_curriculum(spec,profile,source,heads)
    bank=parameters(source['parameters'])
    provenance=dict(author='asterion-developed',purpose='initial-owned-acquisition',ownedArchitecture=spec.record(),
        acquisitionComponents=components,recognitionProfile=profile,recognitionSupervision=profile['supervision'],
        parameterNames={k:k.removeprefix('parameter/') for k in bank})
    if tier!='historic':provenance['recognitionCapacityTier']=tier
    limits=_LIMITS if tier=='historic' else actual_graph_limits(programs,bank)
    arch=GraphArchitecture('E08',programs,bank,{k:boundary('E08',k,g) for k,g in programs.items()},provenance,limits)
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
    limits=_LIMITS if tier=="historic" else actual_graph_limits({STAGE:g},shared)
    validate_graph(g,**limits)
    bank=parameters(shared)
    raw_source=dict(author='asterion-developed',purpose='private-component-study',task=STAGE,
        preparation='verified-original-masked-visual/1',ownedArchitecture=spec.record(),
        parameterNames={k:k.removeprefix('parameter/') for k in bank})
    if tier!='historic':raw_source['recognitionCapacityTier']=tier
    raw_arch=GraphArchitecture('E08',{STAGE:g},bank,{STAGE:boundary('E08',STAGE,g)},raw_source,limits)
    raw=dict(architecture=raw_arch.record(),stages=[dict(entry=STAGE,corpus=STAGE,weight=1,
        inputs={'image':'image'},objectives=[dict(output='prediction',kind='mse',target='target',validity='valid',weight=1)])])
    raw_bank=raw['architecture']['parameters'];full_bank=full['architecture']['parameters']
    assert {k:v for k,v in raw_bank.items() if not k.startswith('parameter/masked_prediction.')} == {k:v for k,v in full_bank.items() if k.startswith(('parameter/stages.','parameter/projections.'))}
    return full,raw

def main():
    parser=argparse.ArgumentParser();parser.add_argument('--write',action='store_true');args=parser.parse_args()
    catalog=[]
    for tier in TIERS:
        full,raw=templates(tier)
        names=('recognition-graphs-v2','recognition-library-graphs-v1') if tier=='historic' else (f'recognition-graphs-{tier}-v1',f'recognition-library-graphs-{tier}-v1')
        hashes=[];sizes=[]
        for name,value in zip(names,(full,raw)):
            path=ROOT/f'app/src/main/assets/asterion/{name}.json';data=canonical(value)+b'\n'
            if args.write:path.write_bytes(data)
            assert path.read_bytes()==data,name
            h=sha256(data).hexdigest();hashes.append(h);sizes.append(len(data));print(name,h,len(data))
        native=ROOT/'vendor/asterion-format/native/src'/('initial_visual_pretraining.json' if tier=='historic' else f'initial_visual_pretraining_{tier}.json')
        encoded=canonical(raw)+b'\n'
        if args.write:native.write_bytes(encoded)
        assert native.read_bytes()==encoded,'Files raw E08 template differs'
        native_full=ROOT/'vendor/asterion-format/native/src'/f'initial_recognition_{tier}.json'
        if args.write:native_full.write_bytes(canonical(full)+b'\n')
        assert native_full.read_bytes()==canonical(full)+b'\n'
        # Distinguish shared physical parameters, auxiliary head and serving
        # bank; both raw and full must fit the independently measured lease.
        def count(v):return sum(math.prod(r['shape']) for r in v['architecture']['parameters'].values())
        # Conservative actual tensor-based work lower-bound for one sampled
        # training graph; physical CPU/GPU/NPU admission is still independent.
        def work(g):
            edges={k:r['shape'] for k,r in g['parameters'].items()};edges.update({k:r['shape'] for k,r in g['inputs'].items()});n=0
            for row in g['nodes']:
                shapes=[edges[k] for k in row['inputs']];out=math.prod(row['shape'])
                n+=out*(math.prod(shapes[1][1:]) if row['op']=='conv' else shapes[0][-1] if row['op']=='linear' else 1)
                edges[row['id']]=row['shape']
            return n*8
        total=max(count(full),count(raw));largest=max(full['architecture']['limits']['maximum_tensor_elements'],raw['architecture']['limits']['maximum_tensor_elements'])
        # Exact byte extent of parameter and active-operator state estimates.
        catalog.append(dict(id=tier,full=names[0]+'.json',raw=names[1]+'.json',fullSha=hashes[0],rawSha=hashes[1],fullBytes=sizes[0],rawBytes=sizes[1],
            fullParameters=count(full),rawParameters=count(raw),storeBytes=40*total,
            workspaceBytes=min(32*largest,max(paged_estimate(full),paged_estimate(raw))),
            residentWorkspaceBytes=32*largest,
            work=max(work(g) for v in (full,raw) for g in v['architecture']['programs'].values())))
    kotlin=ROOT/'app/src/main/java/com/asterion/nexus/NexusE08CapacityTiers.kt'
    rows=',\n'.join('        Tier("{id}","{full}","{raw}","{fullSha}","{rawSha}",{fullBytes},{rawBytes},{fullParameters}L,{rawParameters}L,{storeBytes}L,{workspaceBytes}L,{residentWorkspaceBytes}L,{work}L)'.format(**row) for row in catalog)
    text='''package com.asterion.nexus

/** Generated exact paired E08 source templates. Estimates are physical
 * planning inputs, never a quality claim or allocation of the whole graph. */
internal object NexusE08CapacityTiers {
    data class Tier(val id:String,val full:String,val raw:String,val fullSha:String,val rawSha:String,val fullBytes:Int,val rawBytes:Int,
        val fullParameters:Long,val rawParameters:Long,val storeBytes:Long,val workspaceBytes:Long,
        val residentWorkspaceBytes:Long,val work:Long)
    val tiers=listOf(
'''+rows+'''
    )
    fun get(id:String)=tiers.single{it.id==id}
    fun workCeiling(store:Long):Long{
        require(store>0)
        val max=9007199254740991L
        // Match native private_work exactly. The topology estimate already
        // includes forward and gradient arithmetic; do not multiply its
        // cost so much that a viable paged semantic bank can never be chosen.
        return 16_000_000_000L+64L*minOf(store,(max-16_000_000_000L)/64)
    }
    fun select(memory:Long,store:Long,work:Long):Tier=tiers.lastOrNull{it.workspaceBytes<=memory&&it.storeBytes<=store&&it.work<=work/2}?:tiers.first()
    fun bindWork(request:org.json.JSONObject,frozen:Boolean=false){
        val authority=request.getJSONObject("authority")
        val tier=get(request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").optString("recognitionCapacityTier","historic"))
        if((tier.id!="historic"||request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").has("pairedVisualGrowth"))&&!frozen&&!authority.has("maximumSliceWork"))
            authority.put("maximumSliceWork",workCeiling(authority.getLong("maximumStorageBytes")))
    }
}
'''
    if args.write:kotlin.write_text(text)
    assert kotlin.read_text()==text
if __name__=='__main__':main()
