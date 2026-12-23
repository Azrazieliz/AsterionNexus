"""Future actual-incidence regressions; no Character competence claim."""
from copy import deepcopy
import unittest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.knowledge_character_isolation import isolate_descriptor, remap_correspondences


class IndependentElementIncidence(unittest.TestCase):
    def budget(self):
        return Budget(16 << 20, 1_000_000, 16 << 20)

    def source(self):
        return {"native":{"vertices":[[0,0,0],[1,0,0],[0,1,0],[3,0,0],[4,0,0],[3,1,0]],
            "faces":[[0,1,2],[3,4,5]],"faceOwnership":[["body"],["coat"]],"frame":"authored","units":"m"},
            "resource":"original-body-and-coat","path":"original.glb","bytesData":b"authored source marker","mime":"model/gltf-binary"}

    def test_isolation_removes_original_resource_and_preserves_shape_and_intrinsic_incidence(self):
        source=self.source();before=deepcopy(source)
        result,witness=isolate_descriptor(source,"coat","clothing/coat/3d",self.budget())
        self.assertEqual(source,before)
        self.assertEqual(result["native"]["vertices"],source["native"]["vertices"][3:])
        self.assertEqual(result["native"]["faces"],[[0,1,2]])
        self.assertFalse(set(result)&{"resource","path","bytesData","mime"})
        character={"correspondences":[{"representation":"clothing/coat/3d","locator":{"kind":"triangle-barycentric","triangle":1,"barycentric":[.25,.25,.5]}}],
            "articulation":{"rules":{"stretch":{"representation":"clothing/coat/3d","kind":"vertex-distance","left":{"kind":"mesh-vertex","vertex":3},"right":{"kind":"mesh-vertex","vertex":5}},
                "orientation":{"representation":"clothing/coat/3d","kind":"triangle-orientation","triangles":[1]}}},
            "nativeShape":{"models":{"coat":{"representation":"clothing/coat/3d","baseNative":deepcopy(source["native"]),"modes":{"size":{"deltas":[[i,0,0] for i in range(6)]}}}}}}
        remap_correspondences(character,"clothing/coat/3d",witness)
        self.assertEqual(character["correspondences"][0]["locator"]["triangle"],0)
        self.assertEqual(character["articulation"]["rules"]["stretch"]["right"]["vertex"],2)
        self.assertEqual(character["articulation"]["rules"]["orientation"]["triangles"],[0])
        self.assertEqual(character["nativeShape"]["models"]["coat"]["modes"]["size"]["deltas"],[[3,0,0],[4,0,0],[5,0,0]])
        self.assertEqual(character["nativeShape"]["models"]["coat"]["baseNative"]["faces"],[[0,1,2]])

    def test_material_appearance_and_persistent_indices_keep_face_and_vertex_incidence(self):
        source=self.source()
        native=source["native"]
        native.update(faceLabels=["body","hem"],faceMaterials=["body-material","cloth-material"],
                      topologyVertices=[20,21,22,10,11,12],
                      texcoords={"1":[[i,0] for i in range(6)]},
                      colors={"0":[[i/6,0,0,1] for i in range(6)]})
        result,_=isolate_descriptor(source,"coat","coat",self.budget())
        actual=result["native"]
        self.assertEqual(actual["faceLabels"],["hem"])
        self.assertEqual(actual["faceMaterials"],["cloth-material"])
        self.assertEqual(actual["topologyVertices"],[10,11,12])
        self.assertEqual(actual["texcoords"]["1"],[[3,0],[4,0],[5,0]])
        self.assertEqual(actual["colors"]["0"],native["colors"]["0"][3:])
        native["faceMaterials"].pop()
        with self.assertRaises(OwnedFault):
            isolate_descriptor(source,"coat","coat",self.budget())

    def test_modern_cut_retains_real_bind_palette_canonical_indices_and_morphs(self):
        descriptor=self.source()
        native=descriptor["native"]
        native["triangles"]=native.pop("faces")
        native.update(
            joints=[{"id":"root"},{"id":"body","parent":"root"},{"id":"equipment-mount","parent":"root","translation":[1,2,3]},
                    {"id":"button","parent":"equipment-mount","translation":[0,1,0]}],
            inverse_bind_matrices=[[[1,0,0,-i],[0,1,0,0],[0,0,1,0],[0,0,0,1]] for i in range(4)],
            matrixConvention="row-major",
            joint_indices=[[1],[1],[1],[3,1],[2,3],[3,1]],
            weights=[[1],[1],[1],[1,0],[.25,.75],[1,0]],
            topologyVertices=[20,21,22,10,11,12],
            topologyFaces=[[20,21,22],[10,11,12]],
            sourceFaces=[[50],[70,71]],
            sourceVertexWeights=[[[i,1]] for i in range(6)],
            morph_targets=[{"id":"hem-flex","positions":[[0,i/10,0] for i in range(6)]}],
            morph_weights=[.2],
        )
        result,witness=isolate_descriptor(descriptor,"coat","coat",self.budget())
        actual=result["native"]
        self.assertEqual(witness["sourceJoints"],[0,2,3])
        self.assertEqual(witness["sourceFaces"],[1])
        self.assertEqual(actual["joints"],[
            {"id":"root","parent":None},{"id":"equipment-mount","parent":0,"translation":[1,2,3]},
            {"id":"button","parent":1,"translation":[0,1,0]},
        ])
        self.assertEqual(actual["joint_indices"],[[2],[1,2],[2]])
        self.assertEqual(actual["weights"],[[1],[.25,.75],[1]])
        self.assertEqual(actual["inverse_bind_matrices"],[native["inverse_bind_matrices"][i] for i in (0,2,3)])
        self.assertEqual(actual["triangles"],actual["faces"])
        self.assertEqual(actual["topologyFaces"],[[10,11,12]])
        self.assertEqual(actual["sourceFaces"],[[70,71]])
        self.assertEqual(actual["sourceVertexWeights"],native["sourceVertexWeights"][3:])
        self.assertEqual(actual["morph_targets"][0]["positions"],native["morph_targets"][0]["positions"][3:])
        self.assertEqual(actual["morph_weights"],[.2])
        character={"articulation":{"rules":{"socket":{"representation":"coat","kind":"matrix-box","joint":3}}},
                   "nativeShape":{"models":{"coat":{"representation":"coat","baseNative":deepcopy(native)}}}}
        remap_correspondences(character,"coat",witness)
        self.assertEqual(character["articulation"]["rules"]["socket"]["joint"],2)
        self.assertEqual(character["nativeShape"]["models"]["coat"]["baseNative"]["faces"],[[0,1,2]])
        native["inverse_bind_matrices"].pop()
        with self.assertRaises(OwnedFault):
            isolate_descriptor(descriptor,"coat","coat",self.budget())

    def test_unskinned_uv_geometry_does_not_create_skin_and_alias_divergence_fails(self):
        descriptor=self.source();native=descriptor["native"]
        native.update(joint_indices=[],weights=[])
        actual=isolate_descriptor(descriptor,"coat","coat",self.budget())[0]["native"]
        self.assertFalse({"weights","joint_indices"}&actual.keys())
        native["triangles"]=[[0,1,2],[3,5,4]]
        with self.assertRaises(OwnedFault):
            isolate_descriptor(descriptor,"coat","coat",self.budget())

    def test_explicit_e03_component_retains_its_local_mesh_and_shared_native_closure(self):
        matrix=[[1,0,0,0],[0,1,0,0],[0,0,1,0],[0,0,0,1]]
        placement=[[1,0,0,7],[0,1,0,8],[0,0,1,9],[0,0,0,1]]
        native={"elementComponent":"coat-part","frame":"metric-scene","units":"m","matrixConvention":"column-major",
            "joints":[{"id":"scene-root"},{"id":"body","parent":0},{"id":"coat-latch","parent":0}],
            "inverse_bind_matrices":[matrix,matrix,matrix],
            "materials":[{"id":"body-skin","baseColor":[1,0,0,1]},{"id":"cloth","baseColor":[0,1,0,1]}],
            "components":[
                {"id":"body-part","vertices":[[0,0,0],[1,0,0],[0,1,0]],"triangles":[[0,1,2]],"faceOwnership":[["body"]]},
                {"id":"coat-part","vertices":[[3,0,0],[4,0,0],[3,1,0]],"triangles":[[0,1,2]],"faceOwnership":[["coat"]],
                 "transform":placement,"matrixConvention":"row-major","material":"cloth","faceMaterials":[1],
                 "joint_indices":[[2],[2],[2]],"weights":[[1],[1],[1]],
                 "sourcePrimitive":{"nonOperative":"original scene closure not imported"}},
            ]}
        source={"native":native}
        result,witness=isolate_descriptor(source,"coat","coat",self.budget())
        actual=result["native"]
        self.assertEqual(witness["sourceComponent"],"coat-part")
        self.assertEqual(witness["sourceMaterials"],[1])
        self.assertEqual(witness["sourceJoints"],[0,2])
        self.assertEqual(actual["materials"],[native["materials"][1]])
        self.assertEqual(actual["faceMaterials"],[0])
        self.assertEqual(actual["material"],0)
        self.assertEqual(actual["vertices"],native["components"][1]["vertices"])
        self.assertNotIn("components",actual)
        self.assertNotIn("sourcePrimitive",actual)
        self.assertEqual(actual["transform"],[list(row) for row in zip(*placement)])
        self.assertEqual(actual["matrixConvention"],"column-major")
        self.assertEqual(actual["frame"],"metric-scene")
        self.assertEqual(actual["joint_indices"],[[1],[1],[1]])
        native["components"][1]["faceOwnership"]=[["body","coat"]]
        with self.assertRaises(OwnedFault):isolate_descriptor(source,"coat","coat",self.budget())
        native["components"][1]["faceOwnership"]=[["coat"]]
        native["materials"][1]["gltf"]={"normalTexture":{"index":2}}
        with self.assertRaises(OwnedFault):isolate_descriptor(source,"coat","coat",self.budget())
        native["elementComponent"]="missing"
        with self.assertRaises(OwnedFault):isolate_descriptor(source,"coat","coat",self.budget())

    def test_shared_body_primitive_and_removed_intrinsic_reference_are_unresolved(self):
        source=self.source();source["native"]["faceOwnership"][1]=["body","coat"]
        with self.assertRaises(OwnedFault):isolate_descriptor(source,"coat","coat",self.budget())
        _,witness=isolate_descriptor(self.source(),"coat","coat",self.budget())
        with self.assertRaises(OwnedFault):remap_correspondences({"correspondences":[{"representation":"coat","locator":{"kind":"mesh-vertex","vertex":0}}]},"coat",witness)

    def test_drawing_study_and_correspondence_retain_the_selected_actual_path(self):
        native={"width":12,"height":12,"paths":[{"id":"body","owners":["body"],"points":[[0,0],[1,1]]},
            {"id":"coat","owners":["coat"],"points":[[4,0],[5,1]]}]}
        result,witness=isolate_descriptor({"native":native},"coat","coat/2d",self.budget())
        character={"correspondences":[{"representation":"coat/2d","locator":{"kind":"path-point","path":"/paths/1","id":"coat","index":1}}],
            "nativeStudies":{"models":{"contour":{"representation":"coat/2d","paths":[{"pointer":"/paths/1","id":"coat"}],
                "anchors":{"edge":{"locator":{"kind":"path-point","path":"/paths/1","id":"coat","index":0}}}}}}}
        remap_correspondences(character,"coat/2d",witness)
        self.assertEqual(result["native"]["paths"][0]["id"],"coat")
        self.assertEqual(character["correspondences"][0]["locator"]["path"],"/paths/0")
        self.assertEqual(character["nativeStudies"]["models"]["contour"]["anchors"]["edge"]["locator"]["path"],"/paths/0")

    def test_occluded_mixed_raster_cannot_be_misrepresented_as_separate_foreground(self):
        native={"sampleDomain":"signed-unit","pixels":{"shape":[1,4,1,2],"values":[1.,0.,0.,1.,0.,0.,1.,1.]},"pixelOwnership":[["body","coat"],["coat"]]}
        with self.assertRaises(OwnedFault):isolate_descriptor({"native":native},"coat","coat/2d",self.budget())
        native["pixelOwnership"][0]=["body"]
        result,_=isolate_descriptor({"native":native},"coat","coat/2d",self.budget())
        self.assertEqual(result["native"]["pixels"]["values"][6],-1.)
        self.assertEqual(result["native"]["pixels"]["values"][7],1.)
