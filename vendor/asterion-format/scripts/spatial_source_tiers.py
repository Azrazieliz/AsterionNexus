"""E03/E04 direct source-only tiers; numeric training is not performed here.

Legacy seeds remain byte-identical. Additional source tiers declare actual
larger native tensor graphs with all teaching roles, not an already acquired
model, capacity placeholders or a mandatory succession of trained editions.
Actual optimizer residency and compute remain independently admitted at use.
"""
import argparse
import math
from asterion.owned.contracts import Architecture

# These are selectable engineering targets, not a limit: --width/--depth and
# --codec-widths permit an independently justified direct target.
TIERS={
    "professional":{"width":768,"depth":12,"heads":12,"codec":(128,256,512)},
    "large":{"width":1536,"depth":20,"heads":24,"codec":(256,512,1024)},
    # Increase learned structural/temporal reasoning independently of the
    # already large source-image codec; real geometry/motion curricula and
    # their exact serving heads stay distinct and fully connected.
    "studio":{"width":2048,"depth":32,"heads":32,"codec":(256,512,1024)},
}

def architecture(profile,tier,*,width=None,depth=None,heads=None,codec_widths=None):
    if tier=="legacy":
        if any(v is not None for v in (width,depth,heads,codec_widths)):
            raise ValueError("use a distinct direct tier when changing the legacy source")
        return Architecture(profile,width=128 if profile=="E03" else 64,
            depth=6 if profile=="E03" else 4,heads=8 if profile=="E03" else 4,
            codec_widths=(32,64,128) if profile=="E03" else (16,32,64),
            input_channels=4,latent_channels=8,context_width=128 if profile=="E03" else 64,
            vocabulary=264,window=32,memory_slots=16)
    cfg=TIERS[tier]
    width=cfg["width"] if width is None else width
    return Architecture(profile,width=width,depth=cfg["depth"] if depth is None else depth,
        heads=cfg["heads"] if heads is None else heads,codec_widths=cfg["codec"] if codec_widths is None else codec_widths,
        input_channels=4,latent_channels=8,context_width=width,vocabulary=264,window=32,memory_slots=16)

def construction_limits():
    # Temporary construction envelope only; exact declarations below replace
    # these bounds before source emission. No numeric tensor is allocated.
    return {"maximum_nodes":1<<24,"maximum_parameters":1<<24,
            "maximum_tensor_elements":1<<52,"maximum_total_elements":1<<52}

def exact_tier(template,tier):
    a=template["architecture"]
    parameters=a["parameters"]
    trainable=sum(math.prod(row["shape"]) for row in parameters.values() if row["trainable"])
    maximum_nodes=maximum_tensor=maximum_total=0
    maximum_parameters=len(parameters)
    roles={}
    for role,g in a["programs"].items():
        maximum_nodes=max(maximum_nodes,len(g["nodes"]))
        maximum_parameters=max(maximum_parameters,len(g["parameters"]))
        pa=sum(math.prod(row["shape"]) for row in g["parameters"].values())
        hidden=sum(math.prod(row["shape"]) for row in g["nodes"])
        counts=[math.prod(row["shape"]) for row in (*g["inputs"].values(),*g["parameters"].values(),*g["nodes"])]
        maximum_tensor=max(maximum_tensor,*counts)
        maximum_total=max(maximum_total,sum(counts))
        roles[role]={"referencedParameterElements":pa,"declaredIntermediateElements":hidden,
            "tensorElementsAllDeclared":sum(counts),"largestTensorElements":max(counts)}
    # Exact topology declarations, not physical allocation/throughput claims.
    limits={"maximum_nodes":maximum_nodes,"maximum_parameters":maximum_parameters,
            "maximum_tensor_elements":maximum_tensor,"maximum_total_elements":maximum_total}
    a["limits"]=limits
    return limits,{"id":tier,"state":"unacquired-native-source",
        "declaredTrainableParameters":trainable,"f32ParameterBytes":trainable*4,
        "parameterBytesIncludingDenseAdamMasterAndMomentsIfFullyResident":trainable*20,
        "physicalBytesForFullRetainedAndRollbackBanks":trainable*40,
        "roles":roles,"requiresIndependentNumericalAdmission":True,
        "learnedQualityEstablished":False}

def arguments(profile):
    p=argparse.ArgumentParser(description="Generate an actual direct native "+profile+" source topology")
    p.add_argument("--tier",choices=("legacy",*TIERS),default="legacy")
    p.add_argument("--width",type=int)
    p.add_argument("--depth",type=int)
    p.add_argument("--heads",type=int)
    p.add_argument("--codec-widths",type=lambda s:tuple(map(int,s.split(","))))
    p.add_argument("--output",type=str)
    if profile=="E03":p.add_argument("--reference-surface-v1",action="store_true")
    return p.parse_args()
