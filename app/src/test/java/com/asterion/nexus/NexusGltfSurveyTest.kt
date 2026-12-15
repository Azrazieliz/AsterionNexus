package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusGltfSurveyTest {
    @Test fun sharedVerticesAreNotCountedAgainForMaterialPartitions() {
        val root=JSONObject("""{
            "accessors":[{"count":7},{"count":6},{"count":4}],
            "meshes":[{"primitives":[
                {"attributes":{"POSITION":0,"JOINTS_0":3,"WEIGHTS_0":4,"JOINTS_1":5,"WEIGHTS_1":6},"indices":1},
                {"attributes":{"POSITION":0},"indices":2,"mode":5}
            ]}],
            "materials":[{"name":"Clay","pbrMetallicRoughness":{"baseColorFactor":[1,0,0,1]}},
                         {"name":"Slate","doubleSided":true}],
            "skins":[{"joints":[0,1,2,3,4]}]
        }""")
        val report=NexusGltfSurvey.describe(root)
        assertTrue(report.summary.contains("7 position rows · 4 triangle slots"))
        assertTrue(report.summary.contains("5 joint entries · up to 2 weight sets"))
        assertEquals(2,report.materialCount)
        assertEquals(0xffff0000.toInt(),report.material(0).swatch)
        assertTrue(report.material(1).text.contains("Two-sided"))
        assertEquals(null,report.material(1).picture)
    }
}
