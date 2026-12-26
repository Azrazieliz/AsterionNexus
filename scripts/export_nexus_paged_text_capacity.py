"""Conservative source-topology working estimates for private paged E07/E09.
No weights, optimizer state or training is allocated. Native admission
retains final authority over the actual working set."""
from pathlib import Path
import argparse, json

ROOT=Path(__file__).resolve().parents[1]
MIB=1<<20
def value_bytes(value):
    # Conservative portable upper estimate of native_program::value_bytes:
    # actual JSON capacity varies between platforms and parsed allocations.
    if isinstance(value,dict):
        return 64+(1024 if value else 0)+sum(256+2*len(k.encode())+value_bytes(v)-64 for k,v in value.items())
    if isinstance(value,list):
        return 64+128*len(value)+sum(value_bytes(v)-64 for v in value)
    if isinstance(value,str):
        return 64+2*len(value.encode())
    return 64

def estimate(template):
    # owned_graph::admit accounts its real topology copies, edge lineage
    # sets and output reachability, not the numerical parameter extents.
    resident=6*value_bytes(template)
    for graph in template['architecture']['programs'].values():
        lineage={k:set() for k in graph['inputs']}
        lineage.update({k:{k} for k in graph['parameters']})
        resident+=sum(4*len(k.encode())+1024 for k in lineage)
        referenced=set()
        for row in graph['nodes']:
            reached=set().union(*(lineage[arg] for arg in row['inputs']))
            resident+=sum(len(name.encode())+256 for name in reached)
            for arg in row['inputs']:
                if arg not in referenced:
                    resident+=len(arg.encode())+256
                    referenced.add(arg)
            resident+=3*len(row['id'].encode())+1024
            lineage[row['id']]=reached
        for port,edge in graph['outputs'].items():
            resident+=3*sum(len(name.encode())+256 for name in lineage[edge])+len(port.encode())+1024
    # Native admission lends half the grant to the actual verified topology;
    # reserve additional page/window metadata and bounded numerical scratch.
    return max(128*MIB,((2*resident+64*MIB+MIB-1)//MIB)*MIB)

def main():
    parser=argparse.ArgumentParser();parser.add_argument('--write',action='store_true');args=parser.parse_args()
    assets=ROOT/'app/src/main/assets/asterion'
    rows=[]
    for family in ['creator','writing']:
        for path in sorted(assets.glob(f'{family}-graphs-v*.json')):
            rows.append((path.name,estimate(json.loads(path.read_bytes()))))
    text='''package com.asterion.nexus

/** Generated graph metadata + numerical page estimates. The native engine
 * pages weights and adjoints from verified spans; full active-stage weights
 * are not simultaneously resident. This is a conservative planning signal,
 * not authorization or a measured device throughput claim. */
internal object NexusPagedTextCapacity {
    private val byAsset=mapOf(
'''+',\n'.join(f'        "{name}" to {value}L' for name,value in rows)+'''
    )
    fun estimate(asset:String):Long=checkNotNull(byAsset[asset.substringAfterLast('/')])
}
'''
    out=ROOT/'app/src/main/java/com/asterion/nexus/NexusPagedTextCapacity.kt'
    if args.write:out.write_text(text)
    assert out.read_text()==text
    for name,value in rows:print(name,value)

if __name__=='__main__':main()
