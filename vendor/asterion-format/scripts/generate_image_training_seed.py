"""Generate deterministic source-only E01/E02 enrollment, not trained weights."""
import gzip
import json
from pathlib import Path
from copy import deepcopy
from math import prod
from sys import maxsize
from asterion.owned.contracts import Architecture
from asterion.owned.synthesis_native import artwork_corpus_template, artwork_corpus_architecture_program
from asterion.owned.tokenization import ByteTokenizer
from asterion.owned.preparation_native import source_program, native_record_program, preparation_contract
from asterion.owned.portable_acquisition import compile_architecture_acquisition
from asterion.owned.closure_native import full_file_program
from asterion.owned.resolver_native import native_role

def contract(name, inputs, outputs):
    return {"id":name+"/1","version":1,"owner_revision":"self",
            "inputs":{p:native_role("asterion:input:"+p,"native:record") for p in inputs},
            "outputs":{p:native_role("asterion:output:"+p,"native:record") for p in outputs},
            "effects":[],"preconditions":[],"postconditions":[],"numeric_policy":"strict-reference-v1",
            "fidelity":{},"reference_checks":[],"applicability":"owned-independent-image-training"}

# Exact integer interoperability across the source JSON, Android host and
# native authority parser. This is not a parameter target, dense allocation,
# or intended model ceiling; actual numerical and metadata limits are signed
# separately from current host resources on every Train.
WIRE_EXACT_INTEGER=(1<<53)-1

# Fresh signed topology choices. Existing signed source revisions are always
# reopened from their original file; these are never destructive migrations.
TIERS={
    "wide":{"E01":(768,20,12),"E02":(896,24,14)},
    "deep":{"E01":(1152,28,18),"E02":(1280,32,20)},
    # Larger global/conditional flow intelligence, still the same original
    # visual codec hierarchy and high-resolution texture path. Native
    # packed and optional specialists grow separately after acquisition.
    "frontier":{"E01":(1664,40,26),"E02":(1792,40,28)},
    "studio":{"E01":(2048,48,32),"E02":(2176,48,34)},
}

def exact_limits(architecture):
    graphs=architecture["programs"].values()
    elements=lambda row:prod(row["shape"])
    rows=lambda graph:[*graph["inputs"].values(),*graph["parameters"].values(),*graph["nodes"]]
    return {"maximum_nodes":max(len(g["nodes"]) for g in graphs),
            "maximum_parameters":max(len(architecture["parameters"]),*(len(g["parameters"]) for g in graphs)),
            "maximum_tensor_elements":max(elements(row) for g in graphs for row in rows(g)),
            "maximum_total_elements":max(sum(elements(row) for row in rows(g)) for g in graphs)}

def larger_template(profile,tier,base):
    width,depth,heads=TIERS[tier][profile]
    spec=Architecture(profile,width=width,depth=depth,heads=heads,codec_widths=(64,128,256,384),
        input_channels=4,latent_channels=16,context_width=128,vocabulary=264,window=64,memory_slots=32)
    image=deepcopy(base["architecture"]["source"]["imageProfile"])
    image["id"]="artwork-corpus-512-"+tier
    image.pop("corpusFlowProjection",None)
    key="artwork_corpus_topology" if profile=="E01" else "realistic_corpus_topology"
    # This is source-only artifact construction, not the historical inline
    # caller's one-MiB proposal. Native signing still meters actual bytes.
    validation={name:WIRE_EXACT_INTEGER for name in base["architecture"]["limits"]}
    template=artwork_corpus_template({"architecture_limits":validation,key:{"architecture":spec.record(),"imageProfile":image}},
        ByteTokenizer([]),profile,maximum_template_bytes=maxsize)
    actual=exact_limits(template["architecture"])
    template["architecture"]["limits"]=actual
    template["architecture"]["source"]["imageProfile"]["architectureLimits"]=deepcopy(actual)
    return template

def capacity(template,tier):
    architecture=template["architecture"];spec=architecture["source"]["ownedArchitecture"]
    total=sum(prod(row["shape"]) for row in architecture["parameters"].values())
    extent=architecture["source"]["imageProfile"]["extent"]
    stride=1<<len(spec["codec_widths"]);positions=prod((n+stride-1)//stride for n in extent)
    # The actual f32 masters plus f64 Adam moments require 20 bytes/element.
    # Retain room for a candidate and its previous verified state. Workspace
    # and work estimates only choose a fresh source, never assert performance.
    return {"schema":"asterion.image-source-capacity/1","tier":tier,"actualDeclaredParameters":total,
            "minimumTrialStoreBytes":total*40,
            "workspaceEstimateBytes":architecture["limits"]["maximum_tensor_elements"]*32,
            "workEstimate":total*positions*8,"actualNativeLatentPositions":positions,
            "qualityVerified":False,"numericalAllocation":False}

def build(profile,tier="historic"):
    limits={"maximum_nodes":15000,"maximum_parameters":12000,
            "maximum_tensor_elements":64<<20,"maximum_total_elements":512<<20}
    template=artwork_corpus_template({"architecture_limits":limits},ByteTokenizer([]),profile)
    assert template is not None
    if tier!="historic":
        template=larger_template(profile,tier,template)
    image=template["architecture"]["source"]["imageProfile"]
    h,w=image["extent"]
    name=f"construct/architecture/{profile}/main/artwork-corpus"
    construction=f"construct/file/{profile}/main"
    prep=f"acquire/prepare/observe/image/standalone/{profile}/{h}x{w}/artwork-texture"
    metadata="acquire/prepare/native-record"
    # The initial graph still declares its exact unchanged base limits.
    # Allow later neutral topology growth under a fresh host grant instead
    # of accidentally treating that initial training foundation as a
    # permanent signed acquisition limit.
    enrollment_limits={key:WIRE_EXACT_INTEGER for key in limits}
    plan={"kind":"native-architecture-synthesis","derivative":profile,"operation":name,
          "architecture_limits":enrollment_limits,"artwork_corpus_template":template}
    enrollment=compile_architecture_acquisition([plan])
    original={"modality":"image","source_extent":[4,h,w],"artwork_multiscale":True,
              "artwork_selected_only":True,"artwork_texture":True,
              "maximum_source_pixels":1<<31,"maximum_source_bytes":1<<40,"entries":{"decode":"decode"}}
    programs=[
        {"operation":name,"program":artwork_corpus_architecture_program("@owner",plan),"kernel":"native.program",
         "contract":contract(name,["evidence","objective","seed","revision","deterministic"],
                               ["architectureProposal","derivative","sourceRevision","state","canonicalWrite","acquisitionPerformed","requiredVerification"])},
        {"operation":construction,"program":full_file_program("@owner",
             {"derivative":profile,"standalone_image_training":True,"construction_asset_catalog":{},"mechanism_max_input_bytes":64<<20},{}),
         "kernel":"native.program",
         "contract":contract(construction,["evidence","objective","seed","revision","deterministic","mediaAssets","acquiredAssets","acquiredGraphs","fittedKnowledge","reconstruction","retainedVocalKnowledge","inductionCheckpoints"],["nativeCandidate","derivative","sourceRevision","state","canonicalWrite","acquisitionPerformed"])},
        {"operation":prep,"program":source_program("@owner",original,{"decode":"@unused"}),"kernel":"native.program","contract":preparation_contract(prep)},
        {"operation":metadata,"program":native_record_program(),"kernel":"native.program","contract":preparation_contract(metadata)},
        {"operation":enrollment["operation"],"program":enrollment["program"],"kernel":"tensor.acquire","contract":enrollment["contract"]},
    ]
    definition={"profile":profile,"architecture":name,"construction":construction,"preparation":prep,"metadata":metadata,
            "imageProfile":image,"sourceExtent":[4,h,w],"programs":programs,
            "profileContract":{"id":f"asterion.{profile.lower()}.profile/1","version":1,"owner_revision":"self",
              "inputs":{},"outputs":{"native":native_role(f"asterion:{profile.lower()}/native",f"{profile.lower()}:native")},
              "effects":[],"preconditions":[],"postconditions":[],"numeric_policy":"strict-reference-v1","fidelity":{},
              "reference_checks":[],"applicability":f"owned-{profile.lower()}-profile"}}

    if tier!="historic":
        definition["capacity"]=capacity(template,tier)
    return definition

def kotlin_catalog(definitions):
    rows=[]
    for tier,profiles in definitions.items():
        for profile,value in profiles.items():
            c=value["capacity"]
            rows.append(f'        "{profile}" to Tier("{tier}",{c["actualDeclaredParameters"]}L,{c["minimumTrialStoreBytes"]}L,{c["workspaceEstimateBytes"]}L,{c["workEstimate"]}L)')
    return """package com.asterion.nexus

// Generated from exact owned source-only image graphs by generate_image_training_seed.py.
// These are source selection estimates, never trained capacity or runtime guarantees.
internal object NexusImageSeedTiers {
    data class Tier(val id:String,val declaredParameters:Long,val storeBytes:Long,val workspaceBytes:Long,val work:Long)
    private val catalog=listOf(
"""+",\n".join(rows)+"""
    )
    fun select(profile:String,memoryBytes:Long,storeBytes:Long,work:Long):String {
        require(profile in setOf("E01","E02")&&memoryBytes>0L&&storeBytes>0L&&work>0L)
        return catalog.asSequence().filter{it.first==profile}.map{it.second}
            .filter{it.storeBytes<=storeBytes&&it.workspaceBytes<=memoryBytes&&it.work<=work}
            .maxByOrNull{it.declaredParameters}?.id?:"historic"
    }
}
"""

if __name__ == "__main__":
    root=Path(__file__).resolve().parents[1]
    definitions={}
    for tier in ("historic",*TIERS):
        file="image_training_seeds.json.gz" if tier=="historic" else f"image_training_{tier}_seeds.json.gz"
        out=root/"native/src"/file
        profiles={p:build(p,tier) for p in ("E01","E02")}
        data=json.dumps(profiles,sort_keys=True,separators=(",",":"),ensure_ascii=False).encode()
        out.write_bytes(gzip.compress(data,compresslevel=9,mtime=0))
        print(tier,"source-only seed definitions:",len(data),"bytes; compressed:",out.stat().st_size)
        if tier!="historic":
            definitions[tier]=profiles
    android=root.parents[1]/"app/src/main/java/com/asterion/nexus"
    if android.is_dir():
        (android/"NexusImageSeedTiers.kt").write_text(kotlin_catalog(definitions),encoding="utf-8")
