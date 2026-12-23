"""Lossless source dependency binding for exported KKBP 1.x evidence.

A bundle is a set of independently authorized immutable members, not a local
directory permission. This adapter does not invoke a game, Blender, an
exporter, or an external model. Exporter-side IDs are scoped by the manifest
root and never interpreted as Asterion canonical character/series identities.
"""
from __future__ import annotations

from collections import defaultdict
from hashlib import sha256
from pathlib import Path, PurePosixPath
import re

from .contracts import OwnedFault
from .conformance import strict_json


def fail(message, **details):
    raise OwnedFault("invalid_geometry_evidence", message, **details)


def name(value):
    if (not isinstance(value, str) or not value or "\\" in value or "\x00" in value
            or value.startswith("/") or ":" in value
            or any(part in ("", ".", "..") for part in value.split("/"))
            or PurePosixPath(value).as_posix() != value):
        fail("Bundle member is not an exact relative identity", member=value)
    return value


def rows(document, field):
    if not isinstance(document, dict) or not isinstance(document.get(field), list):
        fail("Bundle section lacks its declared records", section=field)
    values = document[field]
    if any(not isinstance(value, dict) for value in values):
        fail("Bundle records must be objects", section=field)
    return values


def index(values, field="id"):
    result = {}
    for value in values:
        key = value.get(field)
        if not isinstance(key, str) or not key or key in result:
            fail("Missing or repeated source-local identity", field=field, identity=key)
        result[key] = value
    return result


def require_ref(value, values, field):
    if not isinstance(value, str) or value not in values:
        fail("Bundle reference does not resolve to actual source-local data", field=field, identity=value)


def strings(value, field):
    if not isinstance(value, list) or any(not isinstance(v, str) for v in value):
        fail("Expected a source-local identity list", field=field)
    return value


def snapshot(record, budget, *, keep=False):
    """Check exact extent and SHA before reading any structural metadata."""
    size = record.get("bytes")
    expected = record.get("sha256")
    if type(size) is not int or size <= 0 or not isinstance(expected, str) or not re.fullmatch(r"[a-f0-9]{64}", expected):
        fail("Bundle member lacks its pinned original byte identity")
    if keep and size > 16 << 20:
        raise OwnedFault("resource_exhausted", "Bundle metadata exceeds its admitted parser extent")
    reserved = (size * 2 if keep else 0) + min(size, 1 << 20)
    budget.charge(reserve=reserved)
    try:
        path = Path(record["path"])
        h = sha256()
        count = 0
        data = bytearray() if keep else None
        with path.open("rb") as stream:
            while block := stream.read(min(1 << 20, size-count+1)):
                count += len(block)
                budget.charge(work=len(block))
                if count > size:
                    fail("Bundle member extent changed")
                h.update(block)
                if data is not None:
                    data.extend(block)
        if count != size or h.hexdigest() != expected:
            fail("Bundle member differs from its pinned source identity", root=record["root"])
        if keep:
            return bytes(data)
    finally:
        budget.release(reserved)


def parse_bundle(members, manifest_root, budget):
    # The only filesystem paths consulted are supplied by the existing granted
    # evidence resolver. Manifest paths are lookup keys, never filesystem paths.
    required = set()
    roles = {}
    documents = {}

    def member(relative, role):
        relative = name(relative)
        if relative not in members:
            raise OwnedFault("missing_evidence", "KKBP dependency has no authorized original", member=relative, manifest=manifest_root)
        previous = roles.setdefault(relative, role)
        if previous != role:
            fail("Conflicting bundle role", member=relative)
        required.add(relative)
        return members[relative]

    def read_json(relative):
        record = member(relative, "structural-json")
        if record.get("mime") not in ("application/json", "application/asterion-native+json"):
            fail("Bundle JSON requires an explicit source MIME", member=relative)
        raw = snapshot(record, budget, keep=True)
        budget.charge(reserve=len(raw)*32+8192)
        value = strict_json(raw, budget)
        if not isinstance(value, dict):
            fail("Bundle JSON root must be an object", member=relative)
        documents[relative] = value
        return value

    manifest = read_json("manifest.json")
    version = manifest.get("schema_version")
    if not isinstance(version, str) or not re.fullmatch(r"1\.(0|[1-9][0-9]*)", version):
        fail("Unsupported KKBP schema major", version=version)
    if manifest.get("game") not in ("KK", "KKS", "SVS"):
        fail("Unknown KKBP game")
    options = manifest.get("options")
    option_names = ("all_outfits", "all_variations", "physics", "enabled_shape_keys", "current_pose")
    if not isinstance(options, dict) or any(type(options.get(key)) is not bool for key in option_names):
        fail("Incomplete export options")
    if not isinstance(manifest.get("exporter"), str) or not isinstance(manifest.get("exported_at"), str) or "card" not in manifest:
        fail("Missing exporter provenance or original-card declaration")
    if not isinstance(manifest.get("character_name"), str):
        fail("Missing exporter character name")
    card = manifest.get("card")
    if card is not None:
        if card != "card.png":
            fail("Invalid original card member")
        if member(card, "card-image").get("mime") != "image/png":
            fail("Card evidence must be original PNG")

    character = read_json("character.json")
    if not isinstance(character.get("name"), str):
        fail("Missing character section name")
    bones = index(rows(read_json("skeleton.json"), "bones"))
    if not bones:
        fail("Skeleton has no authored bones")
    # Verify the hierarchy without recursion, including cycles and dangling parents.
    done = set()
    for bone in bones:
        current, visiting = bone, set()
        while current is not None and current not in done:
            budget.charge(work=1)
            require_ref(current, bones, "bone.parent")
            if current in visiting:
                fail("Cyclic skeleton hierarchy", bone=bone)
            visiting.add(current)
            current = bones[current].get("parent")
        done.update(visiting)

    materials = index(rows(read_json("materials.json"), "materials"))

    def texture_slots(textures):
        if not isinstance(textures, list) or any(not isinstance(t, dict) for t in textures):
            fail("Malformed material texture records")
        slots = set()
        for texture in textures:
            relative = texture.get("file")
            if not isinstance(relative, str) or not re.fullmatch(r"textures/[0-9]{4,}\.png", relative):
                fail("Invalid KKBP texture member", member=relative)
            if member(relative, "texture-image").get("mime") != "image/png":
                fail("Texture requires actual PNG bytes", member=relative)
            slot = tuple(texture.get(key) for key in ("raw", "variant", "pattern"))
            if not isinstance(slot[0], str) or not slot[0] or any(v is not None and not isinstance(v, str) for v in slot) or slot in slots:
                fail("Invalid or duplicate material texture slot")
            slots.add(slot)
        return slots

    material_slots = {}
    for identity, material in materials.items():
        material_slots[identity] = texture_slots(material.get("textures"))
        extensions = material.get("extensions", {})
        if not isinstance(extensions, dict):
            fail("Invalid material extension map")
        for game in ("kk", "svs"):
            ext = extensions.get(game, {})
            if not isinstance(ext, dict):
                fail("Invalid game material extension")
            if "create" in ext:
                if not isinstance(ext["create"], dict):
                    fail("Invalid created-material description")
                texture_slots(ext["create"].get("textures"))

    passes, meshes, body_materials, seen_outfits = [], {}, set(), set()
    bodies = 0
    for p in rows(manifest, "passes"):
        kind, outfit = p.get("kind"), p.get("outfit")
        if kind == "body" and outfit is None:
            prefix = "body"
            bodies += 1
        elif kind == "outfit" and type(outfit) is int and 0 <= outfit <= 99 and outfit not in seen_outfits:
            prefix = f"outfits/{outfit:02d}/outfit"
            seen_outfits.add(outfit)
        else:
            fail("Invalid or repeated geometry pass", pass_kind=kind, outfit=outfit)
        if p.get("mesh") != prefix+".glb" or p.get("data") != prefix+".json":
            fail("Geometry pass does not bind its exact source members")
        geometry = member(p["mesh"], "geometry-glb")
        if geometry.get("mime") != "model/gltf-binary":
            fail("Geometry pass requires its original GLB")
        document = read_json(p["data"])
        if document.get("kind") != kind or document.get("outfit") != outfit:
            fail("Pass metadata disagrees with manifest")
        for mesh, row in index(rows(document, "meshes")).items():
            if mesh in meshes:
                fail("Source mesh identity repeats across passes", mesh=mesh)
            mesh_materials = strings(row.get("materials"), "mesh.materials")
            if not mesh_materials:
                fail("Mesh lacks its material bindings", mesh=mesh)
            for material in mesh_materials:
                require_ref(material, materials, "mesh.materials")
            if kind == "body":
                body_materials.update(mesh_materials)
            meshes[mesh] = prefix
        passes.append((p, document))
    if bodies != 1:
        fail("KKBP requires exactly one body pass", bodies=bodies)
    for p, document in passes:
        body_textures = document.get("body_textures", [])
        if not isinstance(body_textures, list) or (p["kind"] == "body" and body_textures):
            fail("Invalid body texture override pass")
        overrides = set()
        for override in body_textures:
            if not isinstance(override, dict):
                fail("Invalid body texture override")
            material = override.get("material")
            require_ref(material, body_materials, "body_texture.material")
            slots = texture_slots([override.get("texture")])
            for slot in slots:
                if slot in material_slots[material] or (material, slot) in overrides:
                    fail("Body texture override repeats an authored slot")
                overrides.add((material, slot))

    expressions = read_json("expressions.json")
    targets, seen, effects_seen, target_passes = set(), set(), set(), defaultdict(set)
    for expression in rows(expressions, "expressions"):
        mesh, target = expression.get("mesh"), expression.get("target")
        require_ref(mesh, meshes, "expression.mesh")
        if not isinstance(target, str) or not target or (mesh,target) in seen:
            fail("Missing or repeated expression target")
        seen.add((mesh,target))
        targets.add(target)
        target_passes[target].add(meshes[mesh])
    for effect in rows(expressions, "effects"):
        target = effect.get("target")
        require_ref(target, targets, "effect.target")
        if target in effects_seen:
            fail("Repeated expression effect", target=target)
        effects_seen.add(target)
        for key in ("shows", "hides"):
            for mesh in strings(effect.get(key, []), key):
                require_ref(mesh, meshes, key)
                if meshes[mesh] not in target_passes[target]:
                    fail("Expression effect crosses unrelated geometry passes", mesh=mesh)
        for change in rows({"changes":effect.get("material_changes", [])}, "changes"):
            material = change.get("material")
            require_ref(material, materials, "effect.material")
            for texture in rows(change, "textures"):
                if not any(raw == texture.get("raw") and pattern == texture.get("pattern")
                           for raw, _, pattern in material_slots[material]):
                    fail("Expression pattern references an absent authored texture")

    physics = read_json("physics.json")
    colliders = index(rows(physics, "colliders"), "name")
    for collider in colliders.values():
        require_ref(collider.get("bone"), bones, "collider.bone")
        if collider.get("outfit") is not None and collider["outfit"] not in seen_outfits:
            fail("Collider refers to an absent outfit")
    for chain in rows(physics, "chains"):
        require_ref(chain.get("root"), bones, "chain.root")
        if chain.get("outfit") is not None and chain["outfit"] not in seen_outfits:
            fail("Physics chain refers to an absent outfit")
        for collider in strings(chain.get("colliders"), "chain.colliders"):
            require_ref(collider, colliders, "chain.colliders")
        for bone in strings(chain.get("exclusions"), "chain.exclusions"):
            require_ref(bone, bones, "chain.exclusions")
        for particle in rows(chain, "particles"):
            require_ref(particle.get("bone"), bones, "particle.bone")

    # Unlisted evidence is not silently discarded or treated as a dependency.
    if required != set(members):
        fail("Bundle member grant contains unaccounted assets", members=sorted(set(members)-required))
    for relative in required-documents.keys():
        snapshot(members[relative], budget)
        # GLB decoding, accessor/morph validation and texture interpretation
        # are performed by the existing native E09 observer on these bytes.
    references = {
        relative: {"root":members[relative]["root"], "sha256":members[relative]["sha256"],
                   "bytes":members[relative]["bytes"], "mime":members[relative]["mime"], "role":roles[relative],
                   "resourceName":"evidence:"+members[relative]["sha256"]}
        for relative in sorted(required)
    }
    return {"format":"kkbp-export-bundle/1", "manifestRoot":manifest_root,
            "sourceLocalIdentityScope":manifest_root, "sourceSchema":version,
            "game":manifest["game"], "members":references, "documents":documents,
            "declaredExportOptions":options, "declaredDependencyClosureVerified":True,
            "actualGeometryAcceptance":"pending-native-decode-and-independent-verification",
            "canonicalIdentityAssigned":False, "claimsCanonicalTruth":False}


def bind_bundles(records, admitted_roots, budget):
    """Group explicitly bound, already-authorized members. No directory scan.

    Resolver records may carry kkbp_bundle={manifest_root, member}; these are
    provenance binding keys, not instructions to acquire or open other files.
    The returned values are exact source structure, not inferred knowledge.
    """
    groups, result = defaultdict(dict), {}
    for record in records:
        binding = record.get("kkbp_bundle")
        if binding is None:
            continue
        if not isinstance(binding, dict) or set(binding) != {"manifest_root","member"}:
            fail("Incomplete KKBP member provenance")
        root = binding["manifest_root"]
        relative = name(binding["member"])
        if not isinstance(root,str) or root not in admitted_roots or record["root"] not in admitted_roots or record.get("native") is not None:
            fail("KKBP structural evidence must resolve from actual granted originals")
        if relative in groups[root]:
            fail("Duplicate KKBP member provenance", member=relative)
        groups[root][relative] = record
    for root, members in groups.items():
        if members.get("manifest.json", {}).get("root") != root:
            fail("Manifest source identity does not bind the bundle")
        descriptor = parse_bundle(members,root,budget)
        for relative, record in members.items():
            result[(root,relative)] = {"bundleManifestRoot":root, "member":relative,
                "reference":descriptor["members"][relative],
                **({"bundle":descriptor} if relative=="manifest.json" else {})}
    return result
