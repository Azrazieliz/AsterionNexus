package com.asterion.nexus

import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorLessonSetTest {
    @Test fun metadataLocatesOnlyTheSheetNotOriginalRoles() {
        val pages = NexusCreatorIntake.media.indices.map { NexusCreatorIntake.bytes(it).toLong() }
        for (i in 0..3) {
            val selection = pages.reversed().toMutableList().apply { add(i, 32768L) }
            assertEquals(i, NexusCreatorLessonSet.sheetIndex(selection))
        }
        for (bad in listOf(pages, pages + listOf(8192L, 16384L), pages + 4096L,
            pages + (NexusCreatorApproval.MAX_BYTES.toLong() + 1), listOf(1024L, 2048L, 2048L, 65536L),
            listOf(-1L, 2048L, 4096L, 65536L))) {
            assertTrue(runCatching { NexusCreatorLessonSet.sheetIndex(bad) }.isFailure)
        }
    }

    @Test fun aLargerSignedObservationCanBeBiggerThanItsSheet(){
        val pages=NexusCreatorIntake.media.indices.map{NexusCreatorIntake.bytes(it,NexusCreatorIntake.Graph.DETAIL).toLong()}
        for(i in 0..3){
            val selection=pages.reversed().toMutableList().apply{add(i,32768L)}
            assertEquals(i,NexusCreatorLessonSet.sheetIndex(selection))
        }
    }

    @Test fun standalonePublicKeyAndFingerprintAreInterchangeableNotAnEnvelopeOrPrivateKey() {
        val pair = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        val der = pair.public.encoded
        val expected = NexusCreatorIntake.hash(der)
        val pem = "-----BEGIN PUBLIC KEY-----\r\n" +
            Base64.getEncoder().encodeToString(der).chunked(64).joinToString("\r\n") +
            "\r\n-----END PUBLIC KEY-----\r\n"
        for (value in listOf(der, pem.toByteArray(), (expected.uppercase() + "\n").toByteArray()))
            assertEquals(expected, NexusCreatorLessonSet.fingerprint(value))
        for (bad in listOf(pair.private.encoded, der + byteArrayOf(0), (pem + pem).toByteArray(),
            ("{\"ownerSpkiPin\":\"" + expected + "\"}").toByteArray(), "0".repeat(64).toByteArray(),
            (expected + "x").toByteArray(), ByteArray(513))) {
            assertTrue(runCatching { NexusCreatorLessonSet.fingerprint(bad) }.isFailure)
        }
    }
}
