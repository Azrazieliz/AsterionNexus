"""Independent D24 comparison of the actual signed ribbon core and edit band."""
from array import array

from .conformance import reserved
from .contracts import OwnedFault
from .native_experiments import exact_pointer

OUTPUT = "d24-ribbon-core-mask"
STEP = "d24-independent-ribbon-core"


def fail(message):
    raise OwnedFault("incomplete_worked_fixture", "D24 independent ribbon edit support: " + message)


def _token(value):
    return isinstance(value,str) and 0<len(value)<=4096


def _sha(value):
    return isinstance(value,str) and len(value)==64 and all(c in "0123456789abcdef" for c in value)


def validate_local_edit(reference,native):
    original=native["sources"]["original"]
    fields={"witnessObject","resource","sha256","maximumBytes","maximumBandRadiusPixels",
            "minimumChangedCorePixels","markContrastProbes"}
    if (not isinstance(reference,dict) or set(reference)!=fields or not _sha(reference["sha256"])
            or any(not _token(reference[k]) or not reference[k].startswith(original["namespace"]+":") for k in ("witnessObject","resource"))
            or any(reference[k] in {v[k] for v in native["originalMedia"].values()} for k in ("witnessObject","resource","sha256"))
            or reference["sha256"]==native["acceptedSha256"]
            or any(type(reference[k]) is not int or not 1<=reference[k]<=m for k,m in (
                  ("maximumBytes",1<<31),("maximumBandRadiusPixels",3999),("minimumChangedCorePixels",1600*2400)))):
        fail("select the separate signed binary ribbon-core original and a bounded authorized transition radius")
    probes=reference["markContrastProbes"]
    if not isinstance(probes,list) or not 2<=len(probes)<=32:
        fail("qualify the semantic left-eye mark against surrounding protected original appearance at separate pixels")
    addresses=set()
    for pair in probes:
        if (not isinstance(pair,dict) or set(pair)!={"mark","surround","minimumRgbaContrast"} or
                any(type(pair[k]) is not int or not 0<=pair[k]<1600*2400 for k in ("mark","surround"))
                or pair["mark"]==pair["surround"] or pair["mark"] in addresses or type(pair["minimumRgbaContrast"]) is not int
                or not 1<=pair["minimumRgbaContrast"]<=255):
            fail("contrast probes need independently selected distinct mark pixels and protected surrounding original pixels")
        addresses.add(pair["mark"])
    return reference


def extra_read(reference,native):
    b=validate_local_edit(reference,native)
    pin=native["sources"]["original"]
    step={"id":STEP,"file":"original","kind":"request","request":{"method":"nativeQuery",
        "operation":"get","kind":"objects","id":b["witnessObject"],"limit":1,
        "namespace":pin["namespace"],"revision":pin["revision"]},"artifacts":[{"id":OUTPUT,"pointer":"/records/0/payload"}]}
    reader={"mediaTypes":["image/png"],"maximumBytes":b["maximumBytes"],"maximumFrames":1,"maximumPixels":1600*2400}
    return step,{OUTPUT:reader}


def _ceildiv(n,d):
    return -(-n//d)


def maximum_band_distance_squared(core, authorized, width, height, budget):
    """Exact squared Euclidean distance, no approximated pixel-neighbor metric.

    The first separable pass retains nearest vertical core distances. Each
    scanline then builds the integer lower envelope of horizontal parabolas;
    only actual authorized band pixels are queried against that envelope.
    """
    if len(core)!=width*height or len(authorized)!=len(core):
        fail("binary source/support masks differ in exact native extent")
    infinite=width*width+height*height+1
    if infinite>=1<<32:
        fail("metric distance does not fit the bounded mask workspace")
    with reserved(budget,width*height*4+width*128+8192):
        vertical=array("I",[infinite])*len(core)
        largest=0; band=0
        for x in range(width):
            budget.charge(work=height*14)
            last=-height
            for y in range(height):
                p=y*width+x
                if core[p]:
                    last=y
                if last>=0:
                    vertical[p]=(y-last)**2
            last=height*2
            for y in reversed(range(height)):
                p=y*width+x
                if core[p]:
                    last=y
                if last<height:
                    vertical[p]=min(vertical[p],(last-y)**2)
        for y in range(height):
            budget.charge(work=width*60)
            base=y*width
            owners=[]; starts=[]
            for q in range(width):
                fq=vertical[base+q]
                if fq==infinite:
                    continue
                while owners:
                    p=owners[-1]
                    begin=_ceildiv(fq+q*q-vertical[base+p]-p*p,2*(q-p))
                    if begin>starts[-1]:
                        break
                    owners.pop();starts.pop()
                if not owners:
                    begin=-(width+height+infinite)
                owners.append(q);starts.append(begin)
            if not owners:
                fail("the actual independently decoded ribbon core is empty")
            region=0
            for x in range(width):
                p=base+x
                if core[p] and not authorized[p]:
                    fail("actual chosen ribbon core falls outside independently authorized edit support")
                if not authorized[p] or core[p]:
                    continue
                while region+1<len(starts) and starts[region+1]<=x:
                    region+=1
                at=owners[region]
                largest=max(largest,vertical[base+at]+(x-at)**2)
                band+=1
        return largest,band


def observe_local_edit(native_state, records, native, reference, budget):
    from .checkpoint19_wp04_scenarios import _frames,_mask
    b=validate_local_edit(reference,native)
    record=records.get(OUTPUT,{})
    pin=native["sources"]["original"]
    result=native_state["steps"][STEP]["result"]
    artifact=exact_pointer(result,"/records/0/payload")
    if (result.get("complete") is not True or len(result.get("records",()))!=1 or
            exact_pointer(result,"/records/0/id")!=b["witnessObject"] or artifact.get("resource")!=b["resource"]
            or record.get("sha256")!=b["sha256"] or any(record.get(k)!=pin[k] for k in ("namespace","revision"))
            or record.get("mediaType")!="image/png"):
        fail("independent registered ribbon core must reopen its exact signed actual pixels")
    source,edited=(_frames(records,name)[0] for name in ("original-plate","edited-plate"))
    width,height=source["width"],source["height"]
    canvas=(width,height)
    core_image,=_frames(records,OUTPUT)
    with reserved(budget,width*height*3+8192):
        core,authorized,semantic=(_mask(frame,canvas,budget) for frame in (
            core_image,_frames(records,"editable-mask")[0],_frames(records,"semantic-mark-mask")[0]))
        largest,band=maximum_band_distance_squared(core,authorized,width,height,budget)
        if not band or largest>b["maximumBandRadiusPixels"]**2:
            fail("authorized transition band contains pixel support outside its exact independently declared radius")
        first,second=(memoryview(frame["rgba"]) for frame in (source,edited))
        changed_core=changed_band=matte=0
        for row in range(height):
            budget.charge(work=width*24)
            for x in range(width):
                i=row*width+x;pos=i*4
                if first[pos+3]!=second[pos+3]:
                    matte+=1
                if first[pos:pos+4]==second[pos:pos+4]:
                    continue
                if not authorized[i]:
                    fail("actual edit escapes the independently proven core and transition band")
                if core[i]:
                    changed_core+=1
                else:
                    changed_band+=1
        if changed_core<b["minimumChangedCorePixels"] or matte:
            fail("the scoped recolor must visibly change its authorized ribbon core without altering this cohort's alpha matte")
        observed=[]
        for pair in b["markContrastProbes"]:
            budget.charge(work=48)
            i,j=pair["mark"],pair["surround"]
            if not semantic[i] or semantic[j] or authorized[i] or authorized[j] or first[i*4+3]!=255 or first[j*4+3]!=255:
                fail("registered mark and contrast controls must remain outside the ribbon and exact transition")
            a,bg=(list(second[k*4:k*4+4]) for k in (i,j))
            if (max(abs(z-v) for z,v in zip(a,bg,strict=True))<pair["minimumRgbaContrast"]
                    or a!=list(first[i*4:i*4+4]) or bg!=list(first[j*4:j*4+4])):
                fail("actual edited PNG obscures or paints over its separately selected visible left-eye mark")
            observed.append({"mark":i,"surround":j})
    return {"actualCoreMaskSha256":record["sha256"],"actualChangedCorePixels":changed_core,"actualChangedBandPixels":changed_band,
            "actualBandPixels":band,"actualMaximumSquaredBandRadius":largest,"actualChangedAlphaPixels":matte,
            "actualPreservedMarkContrastSamples":len(observed)}
