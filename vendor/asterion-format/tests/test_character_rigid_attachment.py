"""Future exact-source attachment qualification; not executed in code-only work."""
from copy import deepcopy
from hashlib import sha256
import os
from pathlib import Path
import struct
import tempfile
import unittest
import uuid

from asterion.knowledge_character_attachment import install_rigid_attachment
from asterion.knowledge_character_isolation import compile_element_consumption, isolate_descriptor
from asterion.knowledge_geometry import compile_character_pose
from asterion.knowledge_providers import Assembly, compile_character_geometry, ordinary_contract
from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget, canonical
from asterion.owned.creator import WorkItem
from asterion.store import Fault


def sealed_digest(domain, value):
    data = canonical(value)
    assert data.isascii()
    return sha256(b"ASTERION/request/v1\0" + struct.pack("<Q", len(domain)) + domain.encode()
        + struct.pack("<Q", len(data)) + data).hexdigest()


def authored_body_glb():
    # A legitimate native scene with authored poses, not precomputed posed
    # positions supplied in place of the ordinary geometry decoder.
    verts = struct.pack("<9f", 0,0,0, 1,0,0, 0,1,0)
    indices = struct.pack("<3H", 0,1,2)
    binary = verts + indices + b"\0\0"
    document = {
        "asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[0]}],
        "nodes":[{"mesh":0}],"meshes":[{"primitives":[{"attributes":{"POSITION":0},"indices":1}]}],
        "buffers":[{"byteLength":len(binary)}],
        "bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":len(verts),"target":34962},
                       {"buffer":0,"byteOffset":len(verts),"byteLength":len(indices),"target":34963}],
        "accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3","min":[0,0,0],"max":[1,1,0]},
                     {"bufferView":1,"componentType":5123,"count":3,"type":"SCALAR","min":[0],"max":[2]}],
    }
    encoded = canonical(document)
    encoded += b" " * ((4-len(encoded)%4)%4)
    content = struct.pack("<II",len(encoded),0x4E4F534A) + encoded + struct.pack("<II",len(binary),0x004E4942) + binary
    return struct.pack("<4sII",b"glTF",2,12+len(content)) + content


class ActualCharacterAttachment(unittest.TestCase):
    def setUp(self):
        self.assertIn("ASTERION_NATIVE_LIBRARY", os.environ, "Explicitly authorize source compilation before running these deferred regressions.")
        self.lib=NativeLibrary(os.environ["ASTERION_NATIVE_LIBRARY"])
        directory=tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root=Path(directory.name)
        self.key=self.root/"fixture-signing-key"
        self.key.write_bytes(bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"))
        self.owners={role:str(uuid.uuid4()) for role in ("receiver","fit","heldout")}
        self.trust={namespace:["d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"] for namespace in self.owners.values()}
        self.limits={"work":5_000_000_000,"read_bytes":128<<20,"output_bytes":32<<20,"memory_bytes":512<<20,
            "depth":180,"branches":2_000_000}

    def assembly(self, role, sources):
        item=WorkItem("authored-rigid-mount-"+role,"K01","original",None,tuple(sources),self.owners[role],"fixture-only",
            ("authored-rigid-attachment-counterexample",),{"export_policy":{},"maximum_input_bytes":32<<20},19)
        return Assembly(item,Budget(512<<20,5_000_000_000,256<<20),self.owners[role])

    def write(self, role, assembly, *, profile=None, evidence=()):
        if profile is None:
            profile=assembly.object("asterion.profile","asterion:profile",{"content":{},"data":{},"operations":{}})
        # These are independently authored mathematical geometry fixtures,
        # not complete Character files. Use the same neutral test carrier as
        # other native component tests rather than weakening K01 admission.
        assembly.records["objects"][profile]["payload"]["data"]["taxonomy"]={"families":{},"terms":{},"candidates":{}}
        evidence_roots=[]
        for wanted in evidence:
            raw=next(text for text in (f"authored independent mount {name}".encode() for name in ("fit","heldout")) if sha256(text).hexdigest()==wanted)
            evidence_roots.append(assembly.bytes(raw)["chunk"])
        native=assembly.finish()
        exports={**native["exports"],"asterion.profile":{"object":profile,"contract":ordinary_contract("character","profile",[],["native"]),
            "policy":{},"closureRoots":[{"table":"objects","id":profile}]}}
        path=self.root/(role+"-"+uuid.uuid4().hex+".asterion")
        receipt=self.lib.construct({"construct":True,"edit":True,"path":str(path),"namespace":self.owners[role],"profile":"K07",
            "signingKeyFile":str(self.key),"trustedKeys":self.trust,"records":native["records"],"chunks":native["chunks"],
            "exports":exports,"ownedRoots":native["ownedRoots"],"evidenceRoots":evidence_roots,"validationReceipts":[],"budget":self.limits})
        return path,receipt["revision"]

    def attach_query(self, receiver, role, source, source_path, revision):
        lease={"id":role+"-fixture-exact-query","namespace":self.owners[role],"revision":revision,"caller":self.owners["receiver"],
            "purpose":"authored-rigid-attachment-geometry-fixture","operations":["query"],
            "selectors":[{"object":source,"path":""}],"effects":[],"not_before":10,"expires":100,"cost":100_000_000_000,
            "retention":["local"],"delegate":False,"epoch":0,"parent":None,"issuer":self.owners[role]}
        with self.lib.open(source_path,trustedKeys=self.trust,edit=True,signingKeyFile=str(self.key),observedTime=10,budget=self.limits) as owner:
            offer=owner.request({"method":"clipIssue","caller":self.owners["receiver"],"lease":lease})
        receiver.request({"method":"clipAttach","namespace":self.owners[role],"revision":revision,"manifestChunk":offer["manifestChunk"],
            "policy":{"title":role,"purpose":lease["purpose"],"activeLease":lease["id"],
                "leases":[{"lease":offer["lease"],"proof":offer["proof"]}],"bindings":{}}})

    def evaluate(self, *, mismatch=False, reuse_lineage=False):
        roots={k:sha256(("authored independent mount "+k).encode()).hexdigest() for k in ("fit","heldout")}
        a=self.assembly("receiver",roots.values())
        glb=authored_body_glb()
        body=a.asset("character/model",{"bytesData":glb,"sha256":sha256(glb).hexdigest(),"mime":"model/gltf-binary","frame":"body-world","units":"m"},role="character.model")
        element={"vertices":[[0,0,0],[1,0,0],[0,1,0],[0,0,.5],[1,0,.5],[0,1,.75]],"faces":[[0,1,2],[3,4,5],[0,1,4]],
            "frame":"element-local","units":"m"}
        detached,_=isolate_descriptor({"native":{**element,"faceOwnership":[["fixture-mounted-plate"]]*len(element["faces"])}},
            "fixture-mounted-plate","equipment/fixture/3d",a.budget)
        mesh=a.asset("character/equipment/fixture/3d",detached)
        # Expected native rigid placement: maps (x,y,z) to (2-y,3+x,1+z).
        expected=lambda point:[2-point[1],3+point[0],1+point[2]]
        pose={"frame":"body-world","nodes":[{"node":0,"translation":[2,3,1],"rotation":[0,0,1,1]}],"rootNodes":[0],"time":0,"loop":False}
        shape=sealed_digest("K01-rigid-mount-element-geometry/v1",element)
        pose_digest=sealed_digest("K01-rigid-mount-pose/v1",pose)
        scopes={"characterForm":"authored-form","bodyObject":body,"bodyFrame":"body-world","elementObject":mesh,
            "elementFrame":"element-local","elementIdentity":"fixture-mounted-plate","bodyGlbSourceSha256":sha256(glb).hexdigest(),
            "elementGeometryDigest":shape,"poseDigest":pose_digest}
        captures={}
        for role,indices in (("fit",range(3)),("heldout",range(3,6))):
            source=self.assembly(role,[roots[role]])
            media=sha256(("authored measured original "+role).encode()).hexdigest()
            rows=[]
            for i in indices:
                measured=expected(element["vertices"][i])
                if mismatch and role=="heldout" and i==5:
                    measured[2]-=.12
                locator={"kind":"mesh-vertex","vertex":i}
                row={"id":f"{role}-{i}","elementLocator":locator,"worldPosition":measured,"visibility":"observed-registered-metric",
                    "maximumPositionErrorMetres":.00001}
                if role=="fit":
                    row.update(bodyPart={"node":0,"mesh":0,"primitive":0},bodyLocator=locator)
                rows.append(row)
            capture=source.object("mount-evidence","character:metric-mount-evidence",{
                **scopes,"schema":"asterion.character-metric-rigid-attachment-observations/1","role":role,
                "evidenceRoot":roots[role],"sourceMediaSha256":media,"units":"m","epistemic":"measured-metric",
                "sourceWork":role+"-independent-study","captureLineage":["fit-capture" if reuse_lineage else role+"-capture"],
                "anchors":rows,**({"pose":pose} if role=="fit" else {})},evidence=[roots[role]])
            path,rev=self.write(role,source,evidence=[roots[role]])
            captures[role]=(capture,path,rev,media)
        representations={"model":body,"equipment/fixture/3d":mesh}
        articulation={"rules":{},"quaternionLinearThreshold":1e-10,"barycentricSumTolerance":1e-10}
        character={"identity":{"canonicalForm":"authored-form"},"representations":representations,"correspondences":[],
            "articulation":articulation,"equipment":{"fixture":{"elementIdentity":"fixture-mounted-plate","representations":{"3d":mesh}}}}
        profile=a.identity("asterion.profile")
        a.program("character.element",compile_element_consumption(profile),ordinary_contract("character","element",
            ["element","dimension"],["native","source","bodyRequired","receiverTrainingRequired","canonicalMutation"]),dependencies=[profile,mesh])
        decode=a.program("character.geometry.decode-glb",{"schema":"asterion.codec/1","format":"glb"},ordinary_contract("character","decode-glb",["bytes"],
            ["parts","nodes","skins","animations","images","document","nativeBytes","sourceSha256"]),kernel="media.decode")
        geometry=a.program("character.geometry",compile_character_geometry(a.namespace,decode),ordinary_contract("character","geometry",["mesh"],
            ["mesh","native","semanticBindings","source","canonicalMutation"]),dependencies=[body,decode])
        a.program("character.pose-glb",compile_character_pose(profile,geometry,articulation),ordinary_contract("character","pose-glb",["mesh","pose"],
            ["mesh","valid","native","anchors","verification","source","scope","canonicalMutation"]),dependencies=[profile,geometry])
        case={k:scopes[k] for k in ("bodyGlbSourceSha256","elementGeometryDigest","poseDigest")}
        case.update(elementKind="equipment",elementName="fixture",bodyMountPart={"node":0,"mesh":0,"primitive":0},
            maximumHeldoutAnchors=6,minimumHeldoutAnchors=3,
            maximumElementVertices=32,maximumCalibrationMetres=.00002,minimumFitBaselineMetres=.25,minimumFitTriangleHeightMetres=.25,
            minimumHeldoutDistanceFromFitMetres=.15,minimumHeldoutPairSeparationMetres=.15,minimumHeldoutOutOfPlaneMetres=.2,
            maximumFitMetres=.001,maximumHeldoutMetres=.001,maximumAbsoluteCoordinateMetres=10.,maximumOrthogonalityError=1e-8,
            maximumBarycentricSumError=1e-10)
        for role,(record,path,rev,media) in captures.items():
            case[role]={"evidenceRoot":roots[role],"sourceMediaSha256":media,
                "witness":{"namespace":self.owners[role],"revision":rev,"object":record}}
        character["nativeRigidAttachments"]={"schema":"asterion.character-rigid-attachment-policy/1","maximumCases":1,"cases":{"mounted":case}}
        install_rigid_attachment(a,character,representations,set(roots.values()))
        profile=a.object("asterion.profile","asterion:profile",{"content":a.content,"data":{"character":character},"operations":a.operations})
        path,rev=self.write("receiver",a,profile=profile,evidence=roots.values())
        with self.lib.open(path,trustedKeys=self.trust,compute=True,budget=self.limits,observedTime=10,
                dependencies=[{"path":str(p),"revision":r} for _,p,r,_ in captures.values()]) as session:
            for role,(record,evidence_path,evidence_revision,_) in captures.items():
                self.attach_query(session,role,record,evidence_path,evidence_revision)
            args={"method":"nativeInvoke","operation":"character.attach-rigid-element","inputs":{"attachment":"mounted"},"budget":self.limits}
            before=session.request({"method":"nativeQuery","operation":"get","kind":"objects","id":mesh})
            result=session.request(args)["result"]
            after=session.request({"method":"nativeQuery","operation":"get","kind":"objects","id":mesh})
        # Runtime cache hits legitimately alter resource receipts, not data.
        self.assertEqual({k:v for k,v in before.items() if k!="budget"},
                         {k:v for k,v in after.items() if k!="budget"})
        self.assertEqual(before["revision"],rev)
        return result,deepcopy(element)

    def test_detached_native_geometry_reconnects_to_actual_posed_mesh_without_merging_or_changing_either_asset(self):
        result,element=self.evaluate()
        self.assertEqual(result["state"],"independently-supported-rigid-attachment-candidate")
        self.assertFalse(result["bodyRequiredForIsolatedElement"])
        self.assertFalse(result["canonicalMutation"])
        self.assertFalse(result["attachmentCollisionVerified"])
        self.assertAlmostEqual(result["placement"]["determinant"],1.,places=10)
        expected=[[0,-1,0,2],[1,0,0,3],[0,0,1,1],[0,0,0,1]]
        for actual,known in zip(result["placement"]["matrix"],expected):
            for value,target in zip(actual,known):
                self.assertAlmostEqual(value,target,places=10)
        self.assertEqual(result["placedElement"]["vertices"],element["vertices"])
        self.assertEqual(result["placedElement"]["faces"],element["faces"])
        self.assertTrue(all(row["valid"] for row in result["heldout"]))

    def test_heldout_disagreement_cannot_move_fit_or_publish_an_element_placement(self):
        accepted,_=self.evaluate()
        rejected,_=self.evaluate(mismatch=True)
        self.assertEqual(accepted["fit"],rejected["fit"])
        self.assertIsNone(rejected["placement"])
        self.assertIsNone(rejected["placedElement"])
        self.assertFalse(rejected["heldout"][-1]["valid"])

    def test_repeated_capture_lineage_cannot_enter_the_independent_heldout_path(self):
        with self.assertRaisesRegex(Fault, "actual-independent-fit-and-heldout-attachment-sources"):
            self.evaluate(reuse_lineage=True)
