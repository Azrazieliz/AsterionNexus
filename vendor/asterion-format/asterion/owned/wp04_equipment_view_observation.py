"""D29 K01-only independent equipment observation on the actual native host."""
from .contracts import OwnedFault
from .native_experiments import exact_pointer

_EXTENT = (720, 780)
_ROLE = "character.equipment"
_CASES = ("first", "second")


def _fail(detail):
    raise OwnedFault("incomplete_worked_fixture", "D29 K01 equipment: "+detail)


def _ref(step, pointer):
    return {"observedStep":step,"pointer":pointer}


def _equipment_original_selectors():
    return {case: {key:_ref("d29-"+case+"-select",path) for key,path in
        (("card","/content/id"),("plate","/content/illustration/id"),("mesh","/content/mesh/id"))}
        for case in _CASES}


def equipment_observation_steps(card_pointers, picks, image_picks, *, signed_originals=False):
    """Build frozen experiment steps composable with all other D29 obligations.

    The selections are read from the actual atlas; raw candidate IDs and
    precomputed outputs never enter the operation request. Pixel pick and view
    controls are independently supplied from the authored fixture calibration.
    """
    if (not isinstance(card_pointers,list) or len(card_pointers)!=2 or
            any(not isinstance(p,str) or not p.startswith("/sections/") or not p.endswith("/id") for p in card_pointers)
            or card_pointers[0]==card_pointers[1]):
        _fail("two distinct exact atlas card pointers are required")
    if (not isinstance(picks,dict) or set(picks)!=set(_CASES) or
            not isinstance(image_picks,dict) or set(image_picks)!=set(_CASES)):
        _fail("each selected real mesh and independent plate needs a frozen native pixel pick")
    def request(name,method,**fields):
        return {"id":"d29-"+name,"kind":"request","file":"character","request":{"method":method,**fields}}
    def capture(case,suffix):
        name=case+"-"+suffix
        return {"id":"d29-"+name,"kind":"captureFrame","file":"character","artifact":"d29-"+name,
                "width":_EXTENT[0],"height":_EXTENT[1]}
    steps=[request("atlas","derivativeDescribe",section="atlas")]
    for case,ptr in zip(_CASES,card_pointers,strict=True):
        point=picks[case]
        if (not isinstance(point,list) or len(point)!=4 or any(type(v) is not int for v in point)
                or not 1<=point[0]<=1024 or not 1<=point[1]<=1024 or not 0<=point[2]<point[0] or not 0<=point[3]<point[1]):
            _fail("invalid independent mesh pick extent")
        w,h,x,y=point
        illustration_pick=image_picks[case]
        if (not isinstance(illustration_pick,list) or len(illustration_pick)!=4 or
                any(type(v) is not int for v in illustration_pick) or
                not 1<=illustration_pick[0]<=8192 or not 1<=illustration_pick[1]<=8192 or
                not 0<=illustration_pick[2]<illustration_pick[0] or not 0<=illustration_pick[3]<illustration_pick[1]):
            _fail("invalid independent plate pick extent")
        iw,ih,ix,iy=illustration_pick
        card=_ref("d29-atlas",ptr)
        mesh=_ref("d29-"+case+"-select","/content/mesh/id")
        illustration=_ref("d29-"+case+"-select","/content/illustration/id")
        picked="d29-"+case+"-pick"
        steps.extend([request(case+"-select","viewSelect",object=card,pane="representation"),
            capture(case,"paired"),
            request(case+"-illustration-pick","imagePick",object=illustration,pairedAsset=card,
                imageRect=[0,0,iw,ih],imageExtent=[iw,ih],x=ix,y=iy),
            request(case+"-mesh","sceneDescribe",object=mesh),
            request(case+"-pick","scenePick",object=mesh,pairedAsset=card,width=w,height=h,x=x,y=y),
            request(case+"-feature","viewSelect",object=card,feature=_ref(picked,"/feature"),pane="representation"),
            request(case+"-isolate","viewIsolate",isolation=[{"node":_ref(picked,"/selection/node"),
                "primitive":_ref(picked,"/selection/primitive")}]),
            request(case+"-orbit","viewOrbit",yaw=.5 if case=="first" else -.5,pitch=.125),
            capture(case,"orbited"),
            request(case+"-state","viewState")])
    if signed_originals:
        ids=_equipment_original_selectors()
        iw,ih,ix,iy = image_picks["second"]
        crossed=request("crossed-plate","imagePick",object=ids["first"]["plate"],pairedAsset=ids["second"]["card"],
            imageRect=[0,0,iw,ih],imageExtent=[iw,ih],x=ix,y=iy)
        crossed["expectedError"]="E_SCOPE"
        steps.extend([crossed,request("after-crossed-plate","viewState"),
            {"id":"d29-signed-originals","kind":"d29SignedEquipment","file":"character","objects":ids}])
    readers={"d29-"+case+"-"+suffix:{"mediaTypes":["image/png"],"maximumBytes":8<<20,
        "maximumFrames":1,"maximumPixels":_EXTENT[0]*_EXTENT[1]}
        for case in _CASES for suffix in ("paired","orbited")}
    return steps,readers


def validate_equipment_request(request, frozen, *, expected_binding=None):
    binding=request.get("wp04EquipmentObservation")
    if binding is None:
        if expected_binding:
            _fail("sealed D29 equipment evaluation requires the actual source experiment")
        return False
    if (frozen.get("profile")!="K01" or "D29" not in frozen.get("fixtures",()) or
            not isinstance(binding,dict) or set(binding)-{"signedOriginals"}!={"cardPointers","picks","imagePicks"}
            or ("signedOriginals" in binding and binding["signedOriginals"] is not True)):
        _fail("equipment inspection belongs to the actual D29 Character stratum")
    signed=binding.get("signedOriginals",False)
    from .wp04_d29_equipment_qualification import SCHEMA
    if signed != (request.get("wp04Qualification")==SCHEMA):
        _fail("independently signed original observation is not bound to the exact equipment recipe")
    steps,readers=equipment_observation_steps(binding["cardPointers"],binding["picks"],binding["imagePicks"],
        signed_originals=signed)
    editing=request.get("wp04EquipmentEdit")
    if editing is not None:
        if not signed:
            _fail("conversational correction requires the independently enrolled original equipment")
        from .wp04_d29_equipment_edit import equipment_edit_steps
        edit, edit_readers=equipment_edit_steps(editing)
        steps.extend(edit)
        readers.update(edit_readers)
    experiments=request.get("experiments")
    output=request.get("outputObservations")
    if not isinstance(experiments,dict) or not isinstance(output,dict):
        _fail("sealed D29 needs the actual native experiment and independent readers")
    candidate=experiments.get("candidate")
    output=output.get("candidate")
    if not isinstance(candidate,dict) or not isinstance(output,dict):
        _fail("sealed D29 candidate execution or independent readers are absent")
    observed=candidate.get("steps")
    immutable=candidate.get("immutableReceivers")
    if (not isinstance(observed,list) or observed[:len(steps)]!=steps or
            not isinstance(immutable,list) or "character" not in immutable or
            any(output.get(k)!=v for k,v in readers.items())):
        _fail("frozen native selection, receiver or independent image reader sequence was replaced")
    return True


def _pixel(frame, probe, budget):
    if (not isinstance(probe,list) or len(probe)!=3 or type(probe[0]) is not int or type(probe[1]) is not int or
            not 0<=probe[0]<_EXTENT[0] or not 0<=probe[1]<_EXTENT[1] or
            not isinstance(probe[2],list) or len(probe[2])!=4 or any(type(v) is not int or not 0<=v<=255 for v in probe[2])):
        _fail("invalid frozen independent color probe")
    budget.charge(work=32)
    offset=4*(probe[1]*_EXTENT[0]+probe[0])
    rgba=list(frame["rgba"][offset:offset+4])
    if rgba!=probe[2]:
        _fail("actual selected representation, geometry or palette pixel differs")
    return rgba


def _frame(case, suffix, steps, records, file):
    artifact="d29-"+case+"-"+suffix
    capture=steps[artifact]
    reader=records[artifact]
    decoded=reader.get("decoded")
    if not isinstance(decoded,dict):
        _fail("missing exact independently decoded captured viewport")
    frames=decoded.get("frames")
    envelope=decoded.get("envelope")
    digest=reader.get("sha256")
    if (capture["observation"].get("operation")!="actual_native_frame" or capture["observation"].get("file")!="character" or
            reader.get("identity")!=artifact or reader.get("mediaType")!="image/png" or
            not isinstance(digest,str) or len(digest)!=64 or any(c not in "0123456789abcdef" for c in digest) or
            digest!=capture["result"].get("sha256") or
            any(reader.get(k)!=file[k] for k in ("namespace","revision")) or decoded.get("decoder")!="independent-pillow/1" or
            not isinstance(envelope,dict) or (envelope.get("width"),envelope.get("height"))!=_EXTENT or
            envelope.get("plays") is not None or envelope.get("frames")!=[] or
            not isinstance(frames,list) or len(frames)!=1 or not isinstance(frames[0],dict) or
            (frames[0].get("width"),frames[0].get("height"))!=_EXTENT or
            not isinstance(frames[0].get("rgba"),bytes) or len(frames[0]["rgba"])!=4*_EXTENT[0]*_EXTENT[1]):
        _fail("missing exact independently decoded captured viewport")
    return frames[0]


def decoded_comparison(case, pixels, extent=_EXTENT):
    """Project exact observed PNG comparisons, not a decoder-success flag."""
    return {"case":case,"mediaType":"image/png","extent":list(extent),
            "paired":{role:pixels[role] for role in ("plate","palette","mesh")},
            "orbited":{"mesh":pixels["orbit"]}}


def _feature_links(feature, mesh, vector, name, reference, selection, budget):
    # The relation is independent of the selected card label. It must really
    # address a mounted mesh face and an editable path of that same plate.
    if not isinstance(reference,dict) or set(reference)!={"triangle","vectorPath","vectorPathId"}:
        _fail("independent feature incidence is missing")
    if (type(reference["triangle"]) is not int or reference["triangle"]!=selection["triangle"] or
            not isinstance(reference["vectorPath"],str) or not reference["vectorPath"].startswith(("/paths/","/layers/"))
            or not isinstance(reference["vectorPathId"],str) or not reference["vectorPathId"]):
        _fail("wrong original triangle or independent drawing feature probe")
    rows=feature.get("correspondence",{}).get("correspondences")
    if not isinstance(rows,list):
        _fail("selected feature has no actual cross-representation correspondence")
    matched={mesh["id"]:[],vector["id"]:[]}
    for row in rows:
        budget.charge(work=12)
        if isinstance(row,dict) and row.get("feature")==name and row.get("representation") in matched:
            matched[row["representation"]].append(row)
    if any(len(group)!=1 for group in matched.values()):
        _fail("selected feature must address both exact independent representations once")
    surface=matched[mesh["id"]][0].get("locator",{})
    planar=matched[vector["id"]][0].get("locator",{})
    if (surface.get("kind")!="triangle-barycentric" or surface.get("triangle")!=reference["triangle"]
            or planar.get("kind") not in {"point","path-point","path-segment","bezier-parameter"}
            or planar.get("path")!=reference["vectorPath"] or planar.get("id")!=reference["vectorPathId"]
            or exact_pointer(vector["native"],reference["vectorPath"]).get("id")!=reference["vectorPathId"]):
        _fail("live selected feature incidence does not reach the originally authored path and mesh")
    swatches=vector.get("palette")
    if isinstance(swatches,dict):
        swatches=swatches.get("native",swatches)
    if isinstance(swatches,dict):
        swatches=swatches.get("swatches",swatches.get("colors"))
    if not isinstance(swatches,list):
        _fail("selected feature's actual plate palette was not reopened")
    count=0
    for swatch in swatches:
        budget.charge(work=2)
        if isinstance(swatch,dict) and (swatch.get("feature")==name or swatch.get("target")==name
                or (isinstance(planar.get("swatch"),str) and swatch.get("id")==planar["swatch"])):
            count+=1
    if count!=1:
        _fail("the palette below this plate must expose the same exact selected feature")


def observe_equipment_views(native, records, truth, budget):
    """Observe source identity, actual display, exact features and scoped state.

    Does not claim Character conversational revision, other derivatives,
    device acceptance or the other D29/G17 dimensions.
    """
    if not isinstance(truth,dict) or set(truth)!=set(_CASES):
        _fail("two independently frozen equipment and view witnesses are required")
    file=native["files"]["character"]
    if (file.get("profile")!="K01" or native.get("receiverUnchanged") is not True or
            "character" not in native.get("receiversBefore",{}) or native.get("receiversBefore")!=native.get("receiversAfter")):
        _fail("the exact original K01 inspection authority must stay unchanged")
    steps=native["steps"]
    unique=set()
    results=[]
    comparisons=[]
    for case in _CASES:
        ref=truth[case]
        names={"vertices","triangles","feature","featureLinks","legendPointer","legend","plate","palette","mesh","orbit",
            "plateFeaturePoint","originalPlateExtent"}
        if not isinstance(ref,dict) or set(ref)!=names or not isinstance(ref["feature"],str) or not ref["feature"]:
            _fail("missing separate geometry, feature and visual truth")
        get=lambda name:steps["d29-"+case+"-"+name]["result"]
        selected=get("select")
        content=selected["content"]
        vector,mesh=content["illustration"],content["mesh"]
        bundle=(content,vector,mesh)
        for card in bundle:
            handle=card["handle"]
            key=card["id"]
            if (not isinstance(key,str) or not key or key in unique or handle.get("object")!=key or
                    any(handle.get(k)!=file[k] for k in ("namespace","revision"))):
                _fail("switched equipment must reopen three distinct revision-pinned asset handles")
            unique.add(key)
        if (selected["selection"]!=content["handle"] or content["medium"]!="independent-asset" or content["role"]!=_ROLE or
                content["native"]["representations"]!={"2d":vector["id"],"3d":mesh["id"]} or
                content["native"].get("isolation",{}).get("includesCharacterBody") is not False or
                vector["native"].get("independent") is not True or vector["native"].get("construction",{}).get("method")=="crop"):
            _fail("selected card is not an isolated equipment asset with its own illustrated representation")
        image_pick=get("illustration-pick")
        image_source=vector["native"]
        extent=image_source.get("extent",[image_source.get("width"),image_source.get("height")])
        observed_selection=image_pick.get("selection")
        if (extent!=ref["originalPlateExtent"] or not isinstance(observed_selection,dict)
                or image_pick.get("state")!="resolved" or image_pick.get("pairedAsset")!=content["id"]
                or observed_selection.get("object")!=vector["id"] or observed_selection.get("revision")!=file["revision"]
                or observed_selection.get("point")!=ref["plateFeaturePoint"] or observed_selection.get("feature")!=ref["feature"]):
            _fail("actual original plate selection did not identify the same independently frozen physical feature")
        scene=get("mesh")
        if any(type(ref[k]) is not int or ref[k]<1 or scene.get(k)!=ref[k] for k in ("vertices","triangles")):
            _fail("the selected mesh was not actually reopened with the independently known incidence")
        picked=get("pick")
        selection=picked.get("selection")
        if (picked.get("object")!=mesh["id"] or picked.get("pairedAsset")!=content["id"] or picked.get("revision")!=file["revision"] or
                picked.get("feature")!=ref["feature"] or not isinstance(selection,dict) or
                any(type(selection.get(k)) is not int or selection[k]<0 for k in ("node","primitive","triangle"))):
            _fail("actual rendered mesh pick does not identify the original equipment feature")
        feature=get("feature")
        relations=feature.get("featureRelations")
        if (feature.get("selection",{}).get("object")!=content["id"] or feature.get("selection",{}).get("feature")!=ref["feature"]
                or not isinstance(relations,list) or not relations or not isinstance(feature.get("featureRecord"),dict)):
            _fail("active equipment did not resolve its own actual contextual feature relations")
        _feature_links(feature,mesh,vector,ref["feature"],ref["featureLinks"],selection,budget)
        if not isinstance(ref["legend"],str) or not ref["legend"].strip() or exact_pointer(vector["legend"],ref["legendPointer"])!=ref["legend"]:
            _fail("the independent plate's actual legend is absent or not its own")
        paired=_frame(case,"paired",steps,records,file)
        orbited=_frame(case,"orbited",steps,records,file)
        readback={field:_pixel(orbited if field=="orbit" else paired,ref[field],budget)
                  for field in ("plate","palette","mesh","orbit")}
        if (ref["plate"][0]>=_EXTENT[0]//2 or ref["palette"][0]>=_EXTENT[0]//2 or ref["mesh"][0]<=_EXTENT[0]//2
                or ref["palette"][1]<=ref["plate"][1] or ref["orbit"][:2]!=ref["mesh"][:2]
                or ref["orbit"][2]==ref["mesh"][2]):
            _fail("independent probes do not discriminate plate, lower palette and rotating mesh")
        state=get("state")
        if (state.get("isolation")!=[{"node":selection["node"],"primitive":selection["primitive"]}] or
                state.get("yaw")!=(.5 if case=="first" else -.5)):
            _fail("scoped isolate and orbit actions are not reflected in the native rendering state")
        comparisons.append(decoded_comparison(case,readback,(paired["width"],paired["height"])))
        results.append({"card":content["id"],"plate":vector["id"],"mesh":mesh["id"],"feature":picked["feature"],
            "paletteRGBA":readback["palette"],"meshRGBA":readback["mesh"],"plateRGBA":readback["plate"],
            "orbitRGBA":readback["orbit"]})
    if (results[0]["feature"]==results[1]["feature"] or results[0]["paletteRGBA"]==results[1]["paletteRGBA"]
            or results[0]["meshRGBA"]==results[1]["meshRGBA"]):
        _fail("the frozen two-card witnesses do not discriminate switched content and context")
    return {"equipment_content_selection":results,"per_plate_palette":[row["paletteRGBA"] for row in results],
        "decoded_comparison":comparisons,"independent_equipment_assets":[len(results)],
        "qualification":"D29-K01-source-witness-only"}
