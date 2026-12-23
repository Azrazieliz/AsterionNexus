"""Source-preserving, independently observed D14 crop exchange."""
from __future__ import annotations

from copy import deepcopy

from .contracts import OwnedFault
from .conformance import reserved
from .wp03_visual_trials import eq


SWAP="swappedCrops"
OUTPUT="d14-independent-swap"


def fail(message):
    raise OwnedFault("incomplete_d14_swapped_crops",message)


def swap_binding(binding):
    option=binding.get(SWAP)
    if not isinstance(option,dict) or set(option)!={"afterSource","rectangles"}:
        fail("D14 crop exchange needs its actual separately frozen PNG and exact exchanged rectangles")
    native_source=binding["source"]
    other=option["afterSource"]
    if not isinstance(other,dict) or set(other)!=set(native_source) or other["sha256"]==native_source["sha256"] or other["extent"]!=native_source["extent"]:
        fail("D14 crop exchange requires two identically sized distinct exact originals")
    rectangles=option["rectangles"]
    w,h=native_source["extent"]
    if not isinstance(rectangles,list) or len(rectangles)!=2 or any(
            not isinstance(row,list) or len(row)!=4 or any(type(value) is not int for value in row)
            or not 0<=row[0]<w or not 0<=row[1]<h or not 0<row[2]<=w-row[0] or not 0<row[3]<=h-row[1]
            for row in rectangles):
        fail("D14 crop exchange lies outside its actual supported source canvas")
    a,b=rectangles
    if a[2:]!=b[2:] or (max(a[0],b[0])<min(a[0]+a[2],b[0]+b[2]) and max(a[1],b[1])<min(a[1]+a[3],b[1]+b[3])):
        fail("D14 needs disjoint identically sized exchanged subject rectangles")
    result={key:deepcopy(value) for key,value in binding.items() if key!=SWAP}
    result["source"]=deepcopy(other)
    return result


def _contains(rect,x,y):
    left,top,w,h=rect
    return left<=x<left+w and top<=y<top+h


def reassign_annotation(binding,annotation,budget=None):
    """Move independent labels with the exact source crop operation, never with the produced masks."""
    from .d14_identification_trials import _truth

    _truth(annotation,budget)
    source=binding["source"]["extent"]
    grid=annotation["grid"]
    if any(n%k for n,k in zip(source,grid,strict=True)):
        fail("D14 crop proof needs the exact integer mapping of the independent mask grid to original pixels")
    sx,sy=(n//k for n,k in zip(source,grid,strict=True))
    rectangles=[]
    for crop in binding[SWAP]["rectangles"]:
        if any(value%factor for value,factor in zip(crop,(sx,sy,sx,sy),strict=True)):
            fail("D14 crop exchange is not exactly aligned to the independently frozen observation grid")
        rectangles.append([value//factor for value,factor in zip(crop,(sx,sy,sx,sy),strict=True)])
    changed=deepcopy(annotation)
    matched=[]
    width=grid[0]

    def covered(crop,start,count):
        y0,x0=divmod(start,width)
        y1,x1=divmod(start+count-1,width)
        return (_contains(crop,x0,y0) and _contains(crop,x1,y1)
                and (y0==y1 or (crop[0]==0 and crop[2]==width)))

    def intersects(crop,start,count):
        y0,x0=divmod(start,width)
        y1,x1=divmod(start+count-1,width)
        x,y,w,h=crop
        if y0==y1:
            return y<=y0<y+h and max(x,x0)<=min(x+w-1,x1)
        if (y<=y0<y+h and x0<=x+w-1) or (y<=y1<y+h and x<=x1):
            return True
        return max(y0+1,y)<=min(y1-1,y+h-1)

    for label in ("A","B","scene"):
        membership=set()
        moved=[]
        for start,count in annotation["supports"][label]:
            if budget is not None:
                budget.charge(work=6)
            if label=="scene":
                if any(intersects(rect,start,count) for rect in rectangles):
                    fail("D14 independent scene-only prop must remain outside both exchanged source crops")
                continue
            found=next((k for k,rect in enumerate(rectangles) if covered(rect,start,count)),None)
            if found is None:
                fail("D14 each whole independently measured subject support must be inside one exchanged crop")
            membership.add(found)
            here,there=rectangles[found],rectangles[1-found]
            moved.append([start+(there[1]-here[1])*width+there[0]-here[0],count])
        if label=="scene":
            continue
        if len(membership)!=1:
            fail("D14 cannot split one held-out reference subject over two different crops")
        matched.append(next(iter(membership)))
        changed["supports"][label]=moved
    if set(matched)!={0,1}:
        fail("D14 two subjects must occupy different crops before exchange")
    return changed


def prove_pixels(before,after,width,height,rects,budget):
    """Every independently decoded sample matches the intended exact local permutation."""
    if not isinstance(before,bytes) or not isinstance(after,bytes) or len(before)!=width*height*4 or len(after)!=len(before):
        fail("D14 crop proof requires both actual decoded RGBA8 originals")
    budget.charge(work=len(before))
    if before==after:
        fail("D14 crop exchange did not change actual pixels")
    a,b=rects
    src,dst=memoryview(before),memoryview(after)
    moved_pixels=unchanged_pixels=0
    with reserved(budget,width*16+4096):
        for y in range(height):
            active=[(rect,rects[1-index]) for index,rect in enumerate(rects) if rect[1]<=y<rect[1]+rect[3]]
            active.sort(key=lambda t:t[0][0])
            cursor=0
            for rect,other in active:
                left,top,w,_=rect
                run=(y*width+cursor)*4
                end=(y*width+left)*4
                budget.charge(work=(left-cursor+w)*4+1)
                if src[run:end]!=dst[run:end]:
                    fail("D14 actual original changed outside the two selected crops")
                start=((y-top+other[1])*width+other[0])*4
                if src[start:start+w*4]!=dst[end:end+w*4]:
                    fail("D14 actual control image did not precisely exchange the specified subject crops")
                unchanged_pixels+=left-cursor
                moved_pixels+=w
                cursor=left+w
            start=(y*width+cursor)*4
            end=(y+1)*width*4
            budget.charge(work=(width-cursor)*4+1)
            if src[start:end]!=dst[start:end]:
                fail("D14 actual original changed outside the two selected crops")
            unchanged_pixels+=width-cursor
    if moved_pixels!=2*a[2]*a[3] or unchanged_pixels+ moved_pixels!=width*height:
        fail("D14 crop exchange did not account for the entire actual canvas")
    return {"movedPixels":moved_pixels,"unchangedPixels":unchanged_pixels,"exactExchange":True}


def trace_scope(output,member,label,native,budget):
    """Positive evidence is the genuine retained E08 attribution, not an expected identity label."""
    from .d14_identification_trials import _sha

    subject=member["identity"]
    decisions=[row for row in output["interpretations"][0]["identifications"] if row.get("subject")==subject]
    if len(decisions)!=1 or decisions[0].get("pageScanComplete") is not True:
        fail("D14 crop attribution needs the actual co-owned candidate comparison for its measured subject")
    chosen=decisions[0]
    pages=chosen.get("candidatePages")
    resources={row["resource"] for row in native["steps"]["complete"]["result"]["artifacts"] if row.get("mime")=="application/json"}
    if (not isinstance(pages,list) or not pages or any(not _sha(page.get("sha256"))
            or page.get("kind")!="candidate-comparisons" or page.get("selection",{}).get("subject")!=subject
            or page.get("resource") not in resources for page in pages)):
        fail("D14 exchanged graph evidence must remain on the matching actual retained native pages")
    budget.charge(work=len(resources)+len(pages)+1)
    return {"subject":subject,"label":label,"region":member["region"],"identity":chosen.get("identity"),
            "status":chosen.get("status"),"pageHashes":[page["sha256"] for page in pages]}


def scene_scope(output,budget):
    result={}
    for family,row in output["interpretations"][0]["imageObservations"].items():
        budget.charge(work=1)
        if row.get("subject") is not None or row.get("source")!=output["source"]:
            fail("D14 unaffected scene trace cannot acquire a subject or stale original scope")
        result[family]={key:deepcopy(row.get(key)) for key in ("status","visibility","applicability","values")}
    return result


def swap_checks():
    root="/conventional/"+OUTPUT
    return [eq(root+"/exactExchange",True),eq(root+"/outsideSceneStable",True),
            eq(root+"/semanticObservationsFollowCrops",True),eq(root+"/graphAttributionFollowsCrops",True)]


def observe_swap(before,after,enrollment,budget):
    from .d14_identification_trials import ORIGINAL,OUTPUT as BASE_OUTPUT

    binding,annotation=enrollment["binding"],enrollment["annotation"]
    w,h=binding["source"]["extent"]
    left=before.conventional[ORIGINAL]["decoded"]["frames"][0]["rgba"]
    right=after.conventional[ORIGINAL]["decoded"]["frames"][0]["rgba"]
    observed=prove_pixels(left,right,w,h,binding[SWAP]["rectangles"],budget)
    base,swapped=before.conventional[BASE_OUTPUT],after.conventional[BASE_OUTPUT]
    if base["swapTrace"]["original"]==swapped["swapTrace"]["original"]:
        fail("D14 exchanged E08 graph observations cannot reuse the original native source")
    for row in (base,swapped):
        if (row["A"]["IoU"]<annotation["minimumIoU"] or row["B"]["IoU"]<annotation["minimumIoU"]
                or not row["scenePropSupport"] or not row["A"]["hairAccepted"] or not row["A"]["eyeAccepted"]
                or not row["A"]["heightUnsupported"] or not row["B"]["eyeOccludedUnaccepted"]
                or any(row[label]["propPixels"]!=0 or row[label]["subjectHornAccepted"] for label in ("A","B"))):
            fail("D14 semantics or scene attribution did not follow both separately measured actual subjects")
    if base["swapTrace"]["scene"]!=swapped["swapTrace"]["scene"]:
        fail("D14 independently observed unchanged scene produced unrelated changes to scene semantics")
    for label in ("A","B"):
        original,variant=base["swapTrace"][label],swapped["swapTrace"][label]
        if (original["subject"]==variant["subject"] or set(original["pageHashes"])&set(variant["pageHashes"])
                or (original["identity"],original["status"])!=(variant["identity"],variant["status"])):
            fail("D14 native candidate graph evidence is stale or now attached to the wrong exchanged subject")
    observed.update(outsideSceneStable=True,semanticObservationsFollowCrops=True,graphAttributionFollowsCrops=True)
    return observed
