package com.asterion.nexus

import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSpatialBatchTest {
    private val now=1_000_000L
    private fun Fixture(profile:String):Pair<List<ByteArray>,String>{
        val keys=KeyPairGenerator.getInstance("EC").apply{
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        fun sha(label:String)=NexusSpatialIntake.hash(label.toByteArray(Charsets.UTF_8))
        val owner=NexusSpatialIntake.hash(keys.public.encoded)
        val roles=NexusSpatialIntake.sources(profile).drop(3)
        val inputs=roles.map{("Original "+it.role).toByteArray(Charsets.UTF_8)}
        fun evidence(sha256:String,label:String)=JSONObject().put("sha256",sha256)
            .put("source",sha(label+":source")).put("identity",sha(label+":identity"))
            .put("work",sha(label+":work")).put("lineage",JSONArray()).put("rightsReceipt",sha(label+":rights"))
        val scope=JSONObject().put("schema","nexus.spatial-study-approval/1").put("profile",profile)
            .put("ownerSpkiPin",owner).put("scope",NexusSpatialIntake.SCOPE)
            .put("template",if(profile=="E03")NexusGeometryIntake.TEMPLATE else NexusAnimationIntake.TEMPLATE)
            .put("notBeforeUtcMs",now-1).put("expiresAtUtcMs",now+1)
            .put("boundaries","Private study only").put("steps",16).put("checkpoint",4)
            .put("maximumStorageBytes",NexusCreatorSpans.LEGACY_BYTES)
            .put("selection",JSONArray(roles.mapIndexed{i,role->
                evidence(NexusSpatialIntake.hash(inputs[i]),role.role).put("role",role.role)
            })).put("heldOut",JSONArray().put(evidence(sha("holdout"),"independent")))
        if(profile=="E03")scope.put("teaching",JSONObject())
        val raw=scope.toString().toByteArray(Charsets.UTF_8)
        val signed=Signature.getInstance("SHA256withECDSA").run{
            initSign(keys.private)
            update(raw)
            sign()
        }
        return listOf(keys.public.encoded,raw,signed)+inputs to owner
    }

    @Test fun onePickerRestoresExactRoleOrderWithoutReplacingSignatureVerification(){
        for(profile in listOf("E03","E04")){
            val (expected,owner)=Fixture(profile)
            val presented=expected.reversed()
            val roles=NexusSpatialIntake.sources(profile)
            val refs=roles.map{"private reference for "+it.role}
            val order=NexusSpatialIntake.ordered(profile,presented,owner){}
            assertEquals(expected.indices.reversed().toList(),order)
            val selected=roles.indices.associate{roles[it].role to presented[order[it]]}
            val pin=NexusSpatialIntake.inspect(profile,refs,selected,owner,now)
            assertEquals(owner,pin.owner)
            assertEquals(expected.map(NexusSpatialIntake::hash),pin.hashes)
            assertTrue(runCatching{NexusSpatialIntake.inspect(profile,refs,selected,owner,now+1)}.isFailure)
            val altered=presented.toMutableList().apply{set(0,"unrelated original".toByteArray())}
            assertTrue(runCatching{NexusSpatialIntake.ordered(profile,altered,owner){}}.isFailure)
            val wrongSignature=selected+("signature" to byteArrayOf(1,2,3))
            assertTrue(runCatching{NexusSpatialIntake.inspect(profile,refs,wrongSignature,owner,now)}.isFailure)
        }
    }
}
