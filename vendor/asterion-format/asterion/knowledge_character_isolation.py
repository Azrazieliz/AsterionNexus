"""Actual separate native Character elements with retained source incidence.

Ownership is an acquired semantic annotation. Extraction checks its complete
incidence and copies only the selected actual primitives. It does not infer a
garment through an occluding body, turn a silhouette into geometry, or accept
an independentConsumption flag as an independently usable representation.
"""
from __future__ import annotations

from copy import deepcopy
from .knowledge_providers import (C,V,I,G,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Merge,Concat,Both,Require,Range,Entries,Obj,Program,
    finite,fail,digest,owned_profile_domain)


def _owners(rows,count,owner,label):
    if not isinstance(rows,list) or len(rows)!=count:
        fail("unobserved_element_ownership","Every actual primitive requires its complete acquired ownership incidence",representation=label)
    selected=[]
    for index,row in enumerate(rows):
        if not isinstance(row,list) or any(not isinstance(value,str) or not value for value in row) or len(set(row))!=len(row):
            fail("invalid_element_ownership","Native primitive ownership is an exact set of semantic element identities",representation=label,primitive=index)
        if owner in row:
            if row!=[owner]:
                fail("unresolved_element_separation","An actual primitive shared with another element needs genuine geometric or image decomposition",representation=label,primitive=index)
            selected.append(index)
    return selected


def _isolated_skin(native,result,used,vertex_count,budget):
    """Preserve both admitted native skin layouts without guessing either."""
    authored=native.get("joints")
    skeleton=native.get("skeleton")
    modern=native.get("joint_indices")
    if ((authored is not None and not isinstance(authored,list)) or (skeleton is not None and not isinstance(skeleton,list))):
        fail("invalid_element_skin","Actual joint rows and joint records require explicit array domains")
    authored=authored if authored is not None else []
    joints_are_records=bool(authored and isinstance(authored[0],dict))
    budget.charge(work=len(authored))
    if authored and any(isinstance(row,dict)!=joints_are_records for row in authored):
        fail("invalid_element_skin","Native joint records cannot be mixed with actual per-vertex index rows")
    if skeleton is not None and joints_are_records and skeleton!=authored:
        fail("invalid_element_skin","Competing skeleton and native joint record authorities")
    records=authored if joints_are_records else skeleton
    legacy=authored if not joints_are_records and "joints" in native else None
    if modern is not None and legacy is not None and modern!=legacy:
        fail("invalid_element_skin","The two native per-vertex palette aliases disagree")
    refs=modern if modern is not None else legacy
    weights=native.get("weights")
    if ((refs is not None and not isinstance(refs,list)) or (weights is not None and not isinstance(weights,list))):
        fail("invalid_element_skin","Complete authored skin row arrays are required")
    if not refs:
        if weights:
            fail("invalid_element_skin","Actual native skin weights have no joint index domain")
        # Empty atlas channels are not evidence of an actual skin.
        return []
    if native.get("space")=="world" and native.get("deformation")=="final":
        fail("invalid_element_skin","Already deformed world-space equipment cannot declare unapplied influences")
    if not records or not isinstance(weights,list) or len(refs)!=vertex_count or len(weights)!=vertex_count:
        fail("invalid_element_skin","Actual native rig and complete per-vertex joint/weight incidence are required")
    ids={}
    for i,record in enumerate(records):
        budget.charge(work=1,reserve=128)
        if not isinstance(record,dict):
            fail("invalid_element_skin","Actual native skeleton records are not indexed row data")
        name=record.get("id")
        if name is not None:
            if not isinstance(name,str) or not name or name in ids:
                fail("invalid_element_skin","Actual skeleton identifiers must be unique")
            ids[name]=i
    matrices=native.get("inverse_bind_matrices")
    if joints_are_records and matrices is None:
        fail("invalid_element_skin","Modern native joint records require their actual inverse binds")
    if matrices is not None:
        if not isinstance(matrices,list) or len(matrices)!=len(records) or native.get("matrixConvention") not in ("row-major","column-major"):
            fail("invalid_element_skin","The exact inverse-bind catalog needs complete joint incidence and matrix convention")
        for matrix in matrices:
            budget.charge(work=16)
            if not isinstance(matrix,list) or len(matrix)!=4 or any(not isinstance(row,list) or len(row)!=4 for row in matrix):
                fail("invalid_element_skin","Native inverse binds retain actual 4×4 matrices")
            for row in matrix:
                for value in row:
                    if abs(finite(value))>3.4028234663852886e38:
                        fail("invalid_element_skin","Native inverse bind exceeds its representable range")
    def parent(index):
        value=records[index].get("parent")
        if value is None:return None
        if isinstance(value,str):value=ids.get(value,-1)
        if type(value) is not int or not 0<=value<len(records):
            fail("invalid_element_skin","Native skeleton has invalid parent incidence")
        return value
    active=set()
    selected_rows=[]
    for i in used:
        joint_row,weight_row=refs[i],weights[i]
        if (not isinstance(joint_row,list) or not isinstance(weight_row,list) or not joint_row or len(joint_row)!=len(weight_row)
                or any(type(j) is not int or not 0<=j<len(records) for j in joint_row)):
            fail("invalid_element_skin","The isolated skin row must retain its exact joint palette")
        budget.charge(work=len(joint_row)*8,reserve=256+len(joint_row)*64)
        if any(not 0<=finite(w)<=1 for w in weight_row) or abs(sum(weight_row)-1)>1e-6:
            fail("invalid_element_skin","The actual source skin is not a nonnegative partition")
        influenced=[(j,w) for j,w in zip(joint_row,weight_row) if w>0]
        active.update(j for j,_ in influenced)
        selected_rows.append(influenced)
    closure=set()
    for first in active:
        chain=set()
        current=first
        while current is not None and current not in closure:
            budget.charge(work=4,reserve=64)
            if current in chain:fail("invalid_element_skin","Native skeleton has cyclic influencing ancestry")
            chain.add(current);current=parent(current)
        closure.update(chain)
    indices=sorted(closure)
    mapping={old:new for new,old in enumerate(indices)}
    retained=[]
    for i in indices:
        budget.charge(work=1,reserve=256)
        p=parent(i)
        retained.append({**deepcopy(records[i]),"parent":None if p is None else mapping[p]})
    row_indices=[[mapping[i] for i,_ in row] for row in selected_rows]
    if modern is not None:result["joint_indices"]=row_indices
    if legacy is not None:result["joints"]=deepcopy(row_indices)
    if joints_are_records:result["joints"]=retained
    if skeleton is not None:result["skeleton"]=deepcopy(retained)
    result["weights"]=[[w for _,w in row] for row in selected_rows]
    if matrices is not None:
        budget.charge(work=len(indices)*16,reserve=len(indices)*384)
        result["inverse_bind_matrices"]=[deepcopy(matrices[i]) for i in indices]
    return indices


def _mesh(native,owner,label,budget):
    vertices=native.get("vertices");faces=native.get("faces",native.get("triangles"))
    if "triangles" in native and native["triangles"]!=faces:
        fail("invalid_element_geometry","Actual face and triangle aliases disagree")
    if not isinstance(vertices,list) or not isinstance(faces,list) or not vertices or not faces:
        fail("unavailable_element_geometry","Separate element requires actual decoded native coordinates and face incidence",representation=label)
    budget.charge(work=len(vertices)*3+len(faces)*8)
    for point in vertices:
        if not isinstance(point,list) or len(point)!=3:fail("invalid_element_geometry","Three actual native coordinate axes are required")
        for value in point:finite(value)
    for face in faces:
        if not isinstance(face,list) or len(face)!=3 or len(set(face))!=3 or any(type(i) is not int or not 0<=i<len(vertices) for i in face):
            fail("invalid_element_geometry","The source element face has invalid actual triangle incidence")
    selected=_owners(native.get("faceOwnership"),len(faces),owner,label)
    if not selected:fail("empty_element","The actual source contains no owned element surface",representation=label)
    used=sorted({vertex for index in selected for vertex in faces[index]});mapping={old:new for new,old in enumerate(used)}
    keep=("frame","units","material","materials","morphWeights","morph_weights","name","skin","skinConvention","matrixConvention","transform","space","deformation",
        "uvMode","surfaceFeatureIndexSpace")
    result={name:deepcopy(native[name]) for name in keep if name in native}
    result.update(vertices=[deepcopy(vertices[i]) for i in used],faces=[[mapping[i] for i in faces[j]] for j in selected],faceOwnership=[[owner] for _ in selected])
    if "triangles" in native:result["triangles"]=deepcopy(result["faces"])
    def subset(rows, indices, source_count, attribute, *, empty=False):
        if not isinstance(rows,list) or (len(rows)!=source_count and not (empty and not rows)):
            fail("invalid_element_attribute","Every retained attribute must have its actual source incidence",attribute=attribute)
        budget.charge(work=len(indices)+1)
        return [deepcopy(rows[i]) for i in indices] if rows else []

    for name in ("normals","tangents","uv","topologyVertices","uvVertices","sourceVertexWeights"):
        if name in native:
            result[name]=subset(native[name],used,len(vertices),name,empty=True)
    for name in ("faceLabels","faceMaterials","sourceFaces","topologyFaces"):
        if name in native:
            result[name]=subset(native[name],selected,len(faces),name)
    for name in ("uvSets","texcoords","colors"):
        if name not in native:
            continue
        data=native[name]
        if name=="colors" and isinstance(data,list):
            result[name]=subset(data,used,len(vertices),name)
        elif isinstance(data,dict):
            result[name]={key:subset(rows,used,len(vertices),f"{name}/{key}") for key,rows in data.items()}
        else:
            fail("invalid_element_attribute","Every named vertex attribute needs its actual source incidence",attribute=name)
    for left,right in (("morphTargets","morph_targets"),("morphWeights","morph_weights")):
        if left in native and right in native and native[left]!=native[right]:
            fail("invalid_element_attribute","The two native morph aliases disagree",attribute=left)
    for field in ("morphTargets","morph_targets"):
        if field not in native:continue
        targets=native[field]
        if not isinstance(targets,list) or any(not isinstance(target,dict) for target in targets):
            fail("invalid_element_attribute","Actual morph targets require an ordered object list",attribute=field)
        result[field]=[
            {name:subset(values,used,len(vertices),name) if name in ("positions","normals","tangents") else deepcopy(values)
                for name,values in target.items()} for target in targets
        ]
    # Joint scaffolding does not retain any body geometry, only the true
    # influencing ancestry, inverse binds, and exact nonzero vertex weights.
    source_joints=_isolated_skin(native,result,used,len(vertices),budget)
    return result,{"kind":"actual-face-and-vertex-extraction","sourceFaces":selected,"sourceVertices":used,
        "sourceVertexCount":len(vertices),"sourceFaceCount":len(faces),"sourceJoints":source_joints,"sourceDigest":digest(native)}


def _component_source(native,budget):
    """Select a signed explicit E03 component, not a component guessed by name."""
    selector=native.get("elementComponent")
    components=native.get("components")
    if (not isinstance(selector,str) or not selector or not isinstance(components,list) or not components
            or any(key in native for key in ("vertices","triangles","faces","parts"))):
        fail("unscoped_element_component","Independent extraction requires one exact, explicitly selected E03 component ID")
    components_by_id={}
    for component in components:
        budget.charge(work=1,reserve=64)
        identity=component.get("id") if isinstance(component,dict) else None
        if not isinstance(identity,str) or not identity or identity in components_by_id:
            fail("unscoped_element_component","The native scene must have unique immutable component identities")
        components_by_id[identity]=component
    if selector not in components_by_id:
        fail("unscoped_element_component","The selected component is not retained by its native scene")
    source=components_by_id[selector]
    if any(key in source for key in ("components","parts","resource")):
        fail("unresolved_element_separation","Use actual selected geometry, not mixed scene/source primitives")
    part={name:value for name,value in source.items() if name not in ("sourcePrimitive","materials")}
    if "name" not in part:part["name"]=selector
    for shared in ("joints","skeleton","inverse_bind_matrices"):
        if shared not in native:continue
        if shared in source and source[shared]!=native[shared]:
            fail("conflicting_element_component","The selected part and native scene disagree about a shared authority",field=shared)
        part[shared]=native[shared]
    for field in ("frame","units"):
        if field in native and field not in part:part[field]=native[field]
    root_order=native.get("matrixConvention","row-major")
    part_order=source.get("matrixConvention","row-major")
    if root_order not in ("row-major","column-major") or part_order not in ("row-major","column-major"):
        fail("invalid_element_component","The native part transform and root bind matrices need actual matrix conventions")
    if "transform" in source:
        transform=source["transform"]
        if not isinstance(transform,list) or len(transform)!=4 or any(not isinstance(row,list) or len(row)!=4 for row in transform):
            fail("invalid_element_component","The actual component transform must be a complete 4×4 matrix")
        for row in transform:
            for scalar in row:finite(scalar)
        if part_order!=root_order:part["transform"]=[list(row) for row in zip(*transform)]
    part["matrixConvention"]=root_order
    if "joints" in native and native.get("inverse_bind_matrices") is None and source.get("joint_indices"):
        fail("unresolved_element_separation","The shared modern scene rig does not supply its actual inverse binds")
    if "materials" in native and "materials" in source and source["materials"]!=native["materials"]:
        fail("conflicting_element_component","The selected part and native scene disagree about a shared catalog")
    return part,selector,native.get("materials",source.get("materials",[]))


def _component_materials(result,catalog,budget):
    """Keep actual local surface assignments, not unrelated scene materials."""
    if not isinstance(catalog,list):
        fail("invalid_element_component","The shared source must expose its actual list of materials")
    by_name={}
    for index,row in enumerate(catalog):
        budget.charge(work=1,reserve=64)
        if not isinstance(row,dict):fail("invalid_element_component","Actual material rows require typed objects")
        name=row.get("id",row.get("name"))
        if name is not None:
            if not isinstance(name,str) or not name or name in by_name:
                fail("conflicting_element_component","Shared material IDs must be unique")
            by_name[name]=index
    def resolve(value):
        if isinstance(value,str):value=by_name.get(value)
        if type(value) is not int or not 0<=value<len(catalog):
            fail("invalid_element_component","An actual retained primitive refers to an unavailable material")
        return value
    def validate(row):
        original=row.get("gltf",{})
        if not isinstance(original,dict):
            fail("invalid_element_component","The actual independent material declaration is malformed")
        pbr=original.get("pbrMetallicRoughness",{})
        if not isinstance(pbr,dict):fail("invalid_element_component","The actual native material's PBR record is malformed")
        source=row.get("source",{})
        if not isinstance(source,dict):fail("invalid_element_component","The original material source pin is malformed")
        if (source.get("material") is not None
                or ("baseColorTexture" in pbr and "texture_rgba" not in row)
                or "metallicRoughnessTexture" in pbr or any(key in original for key in ("normalTexture","occlusionTexture","emissiveTexture"))):
            fail("unresolved_element_material_closure","The selected material still needs an original scene closure; provide an independently materialized material")
        return row
    material=result.get("material")
    face=[resolve(value) for value in result.get("faceMaterials",[])]
    default=resolve(material) if material is not None and not isinstance(material,dict) else None
    ids=sorted(set(face)|({default} if default is not None else set()))
    remap={source:i for i,source in enumerate(ids)}
    if "faceMaterials" in result:result["faceMaterials"]=[remap[i] for i in face]
    if default is not None:result["material"]=remap[default]
    if isinstance(material,dict):validate(material)
    if ids:result["materials"]=[deepcopy(validate(catalog[i])) for i in ids]
    return ids


def _drawing(native,owner,label,budget):
    kept=[];source=[];mapping=[]
    def paths(rows,path,target):
        if not isinstance(rows,list):fail("invalid_element_drawing","Actual illustration layer/path incidence is required")
        output=[]
        for index,row in enumerate(rows):
            budget.charge(work=1)
            if not isinstance(row,dict):fail("invalid_element_drawing","Native illustration primitive must be a record")
            address=[*path,index]
            children=[key for key in ("paths","layers") if key in row]
            if children:
                if row.get("resource") or row.get("commands") or row.get("clipPath") or row.get("mask") or len(children)!=1:fail("unresolved_element_separation","A mixed renderable or clipped group must be explicitly decomposed")
                child=paths(row[children[0]],[*address,children[0]],[*target,len(output),children[0]])
                if child:output.append({**{k:deepcopy(v) for k,v in row.items() if k not in ("paths","layers","owners")},children[0]:child})
            elif _owners([row.get("owners")],1,owner,label):
                if row.get("clipPath") or row.get("mask") or row.get("resource"):
                    fail("unresolved_element_separation","Clipping, mask and raster dependencies must be materialized as their actual independent element primitives")
                if not row.get("commands") and not row.get("points"):fail("unavailable_element_drawing","Native independent path has no actual drawing controls")
                mapping.append({"source":"/"+"/".join(map(str,address)),"target":"/"+"/".join(map(str,[*target,len(output)]))})
                output.append(deepcopy(row));source.append(address)
        return output
    result={key:deepcopy(native[key]) for key in ("width","height","dimensions","frame","units","colorSpace","viewBox") if key in native}
    for name in ("paths","layers"):
        if name in native:result[name]=paths(native[name],[name],[name]);kept.extend(result[name])
    if not kept:fail("empty_element","The actual source contains no independently owned element drawing")
    result["background"]=[0.,0.,0.,0.]
    return result,{"kind":"actual-native-path-extraction","sourcePaths":source,"pathMapping":mapping,"sourceDigest":digest(native)}


def _pixels(native,owner,label,budget):
    pixels=native["pixels"];shape=pixels.get("shape")
    if not isinstance(shape,list) or len(shape)!=4 or shape[:2]!=[1,4] or any(type(n) is not int or n<=0 for n in shape):
        fail("invalid_element_raster","Actual independent image requires explicitly signed-unit NCHW RGBA pixels")
    count=shape[2]*shape[3];values=pixels.get("values")
    if native.get("sampleDomain")!="signed-unit" or not isinstance(values,list) or len(values)!=count*4:
        fail("invalid_element_raster","Actual complete independent RGBA sample domain is required")
    selected=set(_owners(native.get("pixelOwnership"),count,owner,label));budget.charge(work=count*5)
    if not selected:fail("empty_element","The actual image contains no separately owned element samples")
    for value in values:
        if not -1<=finite(value)<=1:fail("invalid_element_raster","The actual signed-unit image sample is out of range")
    result={name:deepcopy(native[name]) for name in ("frame","units","colorSpace","sampleDomain") if name in native}
    result["pixels"]={"shape":shape,"values":[value if i%count in selected else -1. for i,value in enumerate(values)]}
    result["pixelOwnership"]=[[owner] if i in selected else [] for i in range(count)]
    return result,{"kind":"actual-separate-rgba-extraction","sourceDigest":digest(native),"sourcePixelCount":count,"retainedPixels":len(selected)}


def isolate_descriptor(descriptor,owner,label,budget):
    """Materialize the independent native object; original media is provenance.

    Already independent representations still pass exactly the same primitive
    accounting. Native encoded originals alone cannot establish body exclusion.
    The producer must supply their actual authorized decoded native buffers.
    """
    if not isinstance(owner,str) or not owner:fail("unbound_element_identity","An independent item needs its established native element identity")
    native=descriptor.get("native")
    if not isinstance(native,dict):fail("unavailable_element_geometry","Actual decoded native independent representation is required",representation=label)
    if "components" in native:
        part,selected_component,materials=_component_source(native,budget)
        extracted,witness=_mesh(part,owner,label,budget)
        witness.update(sourceComponent=selected_component,sourceDigest=digest(native),
                       sourceMaterials=_component_materials(extracted,materials,budget))
    elif native.get("vertices") is not None:
        extracted,witness=_mesh(native,owner,label,budget)
    elif native.get("paths") is not None or native.get("layers") is not None:
        extracted,witness=_drawing(native,owner,label,budget)
    elif native.get("pixels") is not None:
        extracted,witness=_pixels(native,owner,label,budget)
    else:
        fail("unavailable_element_representation","Independent extraction requires actual native geometric or drawing primitives; the owned producer must prepare them",representation=label)
    witness.update(schema="asterion.element-isolation/1",owner=owner,representation=label,bodyGeometryIncluded=False,
        independentEmpiricalIdentity="pending",sourceBytes=descriptor.get("sha256"))
    extracted["isolation"]=deepcopy(witness)
    # Exporting a retained original source would bypass the extraction. The
    # ordinary native codec is bound to the exact extracted buffers instead.
    result={key:deepcopy(value) for key,value in descriptor.items() if key not in ("path","bytesData","bytes","sha256","resource","mime","exports","native","retainedObject","observedMedia")}
    result.update(native=extracted,provenance={"source":deepcopy(descriptor.get("provenance")),"isolation":witness})
    return result,witness


def retained_clothing_witness(retained, descriptor, owner, label, dimension, budget):
    """Reuse a previously isolated wardrobe primitive without re-indexing it.

    Resolve both children of the actual retained independent clothing object.
    Its signed isolation and feature correspondence already address the local
    retained incidence. Re-extracting would either fail on the metadata-only
    retained selector or apply the original index mapping a second time.
    No original or independent asset from another character is substituted.
    """
    if retained is None or dimension not in ("2d", "3d") or not label.startswith("clothing/"):
        fail("unavailable_retained_knowledge", "Clothing continuation requires its exact retained wardrobe")
    parent_label = "character/" + label.rsplit("/", 1)[0]
    parent_id = retained.identities.get(parent_label)
    child_id = retained.selector(descriptor["retainedObject"])
    role = retained.body.get("content", {}).get("character.clothing", ())
    if parent_id is None or parent_id not in role or retained.identities.get("character/" + label) != child_id:
        fail("incompatible_retained_role", "The retained garment must preserve its actual independent wardrobe identity")
    parent = retained.read("objects", parent_id).get("payload", {})
    native = retained.read("objects", child_id).get("payload", {})
    witness = native.get("isolation", {})
    kinds = ("actual-face-and-vertex-extraction",) if dimension == "3d" else (
        "actual-native-path-extraction", "actual-separate-rgba-extraction")
    if (parent.get("elementIdentity") != owner or parent.get("representations", {}).get(dimension) != child_id
            or witness.get("schema") != "asterion.element-isolation/1" or witness.get("owner") != owner
            or witness.get("kind") not in kinds or witness.get("bodyGeometryIncluded") is not False
            or parent.get("independentConsumption", {}).get(dimension) != witness):
        fail("unavailable_retained_element", "The actual retained independent garment and its isolation witness disagree")
    if dimension == "3d":
        faces = native.get("faces", ())
        if not faces or len(_owners(native.get("faceOwnership"), len(faces), owner, label)) != len(faces):
            fail("unavailable_retained_element", "The exact retained garment mesh no longer has its original independent incidence")
        budget.charge(work=len(faces))
    # The retained asset installer keeps its complete signed record, data,
    # dependencies and native codec unchanged, not a reconstruction of it.
    return deepcopy(witness)


def remap_correspondences(character,representation,witness):
    """Keep every operational locator on the extracted actual incidence.

    A displacement basis is restricted, never re-fit or guessed. Source rules
    involving absent primitives cannot silently survive as valid independent
    rules; an actually independent owned construction must supply them.
    """
    values=lambda rows:rows.values() if isinstance(rows,dict) else rows
    if witness["kind"]=="actual-native-path-extraction":
        mapping={row["source"]:row["target"] for row in witness["pathMapping"]}
        def pointer(path):
            if not isinstance(path,str) or not path.startswith(("/paths/","/layers/")):return path
            matches=[prefix for prefix in mapping if path==prefix or path.startswith(prefix+"/")]
            if not matches:fail("unbound_element_correspondence","A study pointer addresses a primitive outside the actual independent drawing",representation=representation,path=path)
            prefix=max(matches,key=len);return mapping[prefix]+path[len(prefix):]
        def walk(node):
            if isinstance(node,list):
                for child in node:walk(child)
            elif isinstance(node,dict):
                for key,child in node.items():
                    if key in ("path","pointer"):node[key]=pointer(child)
                    elif key not in ("sourceLocator","sourceGeometry","sourcePath"):walk(child)
        for edge in character.get("correspondences",[]):
            if edge.get("representation")==representation:edge["sourceLocator"]=deepcopy(edge["locator"]);walk(edge["locator"])
        for model in values(character.get("nativeStudies",{}).get("models",{})):
            if model.get("representation")==representation:walk(model)
        return
    if witness["kind"]!="actual-face-and-vertex-extraction":return
    vertices={old:new for new,old in enumerate(witness["sourceVertices"])}
    faces={old:new for new,old in enumerate(witness["sourceFaces"])}
    joints={old:new for new,old in enumerate(witness.get("sourceJoints",[]))}
    def remap(index,lookup):
        if type(index) is not int or index not in lookup:fail("unbound_element_correspondence","An independent item's intrinsic law addresses geometry outside its actual owned representation",representation=representation,index=index)
        return lookup[index]
    def locator(value):
        key,lookup=("vertex",vertices) if value.get("kind")=="mesh-vertex" else ("triangle",faces) if value.get("kind")=="triangle-barycentric" else (None,None)
        return {**value,key:remap(value.get(key),lookup)} if key is not None else deepcopy(value)
    for edge in character.get("correspondences",[]):
        if edge.get("representation")!=representation:continue
        edge["sourceLocator"]=deepcopy(edge.get("locator",{}));edge["locator"]=locator(edge["sourceLocator"])
    changed=len(vertices)!=witness["sourceVertexCount"] or len(faces)!=witness["sourceFaceCount"]
    for rule in values(character.get("articulation",{}).get("rules",{})):
        if rule.get("representation")!=representation:continue
        if rule.get("kind")=="vertex-distance":
            for side in ("left","right"):rule[side]=locator(rule[side])
        elif rule.get("kind")=="triangle-orientation":rule["triangles"]=[remap(index,faces) for index in rule["triangles"]]
        elif rule.get("kind")=="signed-volume-range":rule["vertices"]=[remap(index,vertices) for index in rule["vertices"]]
        elif rule.get("kind")=="matrix-box":rule["joint"]=remap(rule["joint"],joints)
        elif rule.get("kind")=="owned-predicate" and changed:
            fail("unbound_element_intrinsic_program","A source program over removed geometry needs an actual independently constructed native predicate",representation=representation)
    for model in values(character.get("nativeShape",{}).get("models",{})):
        if model.get("representation")!=representation:continue
        base=model.get("baseNative")
        if base is not None and len(base.get("vertices",[]))==witness["sourceVertexCount"]:
            old=base;old_faces=old.get("faces",old.get("triangles"))
            if (not isinstance(old_faces,list) or len(old_faces)!=witness["sourceFaceCount"]
                    or "triangles" in old and old["triangles"]!=old_faces):
                fail("incompatible_shape_topology","Actual corrective reference faces differ from source extraction incidence")
            base={key:deepcopy(old[key]) for key in ("frame","units") if key in old}
            base["vertices"]=[deepcopy(old["vertices"][i]) for i in witness["sourceVertices"]]
            base["faces"]=[[remap(index,vertices) for index in old_faces[face]] for face in witness["sourceFaces"]]
            for key in ("normals","tangents","uv"):
                if key in old and old[key]:
                    if not isinstance(old[key],list) or len(old[key])!=witness["sourceVertexCount"]:
                        fail("incompatible_shape_topology","Actual corrective base attribute differs from source extraction incidence",attribute=key)
                    base[key]=[deepcopy(old[key][i]) for i in witness["sourceVertices"]]
            # The target's exact isolated skin and material fields are already
            # retained by assembly. A corrective base supplies shape only.
            model["baseNative"]=base
        for mode in values(model.get("modes",{})):
            deltas=mode.get("deltas",[])
            if len(deltas)==witness["sourceVertexCount"]:mode["deltas"]=[deepcopy(deltas[i]) for i in witness["sourceVertices"]]
            elif len(deltas)!=len(vertices):fail("incompatible_shape_topology","A corrective vector has neither source nor actual isolated vertex incidence")


def compile_element_consumption(profile_id):
    """Read exact isolated native buffers without requiring the Character body."""
    source={"op":"native.query","request":R(operation=C("get"),kind=C("objects"),revision=C("self"),id=V("representation"),limit=C(1))}
    mesh=Both(Q("eq",Len(Filter(G(V("native"),"/faceOwnership",C([])),Q("eq",V("item"),List(V("owner"))))),Len(G(V("native"),"/faces",C([])))),
        Q("gt",Len(G(V("native"),"/faces",C([]))),C(0)))
    return Program(L([("character",owned_profile_domain(profile_id,"character")),
        ("elements",Concat(*[Map(Entries(G(V("character"),"/"+kind,C({}))),At(V("item"),C(1))) for kind in ("clothing","weapons","equipment")])),
        ("matches",Filter(V("elements"),Q("eq",G(V("item"),"/elementIdentity",C(None)),I("/element")))),
        ("element",At(Require(Q("eq",Len(V("matches")),C(1)),V("matches"),"exact-owned-independent-Character-element"),C(0))),
        ("representation",At(G(V("element"),"/representations"),I("/dimension"))),
        ("page",source),("native",G(At(Require(Q("eq",Len(G(V("page"),"/records")),C(1)),G(V("page"),"/records"),"actual-independent-element-buffer"),C(0)),"/payload")),
        ("owner",G(V("native"),"/isolation/owner"))],Require(Both(Q("eq",V("owner"),I("/element")),
            Q("eq",G(V("native"),"/isolation/schema"),C("asterion.element-isolation/1")),
            T(Q("eq",I("/dimension"),C("3d")),mesh,Q("in",G(V("native"),"/isolation/kind"),C(["actual-native-path-extraction","actual-separate-rgba-extraction"])))),
            R(native={"op":"geometry.isolate-element","native":V("native"),"owner":I("/element")},source=R(namespace=G(V("page"),"/namespace"),revision=G(V("page"),"/revision"),object=V("representation")),
                bodyRequired=C(False),receiverTrainingRequired=C(False),canonicalMutation=C(False)),"actual-independent-primitive-ownership-required")))
