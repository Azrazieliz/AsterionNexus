package com.asterion.nexus

import com.azrael.galleryflow.AdaptiveCard
import com.azrael.galleryflow.AdaptiveCatalog
import com.azrael.galleryflow.AdaptiveRecipe
import com.azrael.galleryflow.MediaKind
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadV11RecipeMemoryTest {
    @Test fun exactWebsiteSectionAndModuleHaveIndependentMemory(){
        val s=NexusDownloadV11Contract.Source("site","https://publisher.example.org/","Publisher","Books")
        val section="https://publisher.example.org/catalogue"
        val first=NexusDownloadV11RecipeMemory.key(s,section)
        assertEquals(first,NexusDownloadV11RecipeMemory.key(s.copy(title="New title"),section))
        assertNotEquals(first,NexusDownloadV11RecipeMemory.key(s,section+"?language=en"))
        assertNotEquals(first,NexusDownloadV11RecipeMemory.key(s.copy(module="Audio"),section))
        assertNotEquals(first,NexusDownloadV11RecipeMemory.key(s.copy(id="other"),section))
    }

    @Test fun onlyIndependentlyVerifiedPublicRoutesBecomeSiteKnowledge(){
        val good=AdaptiveRecipe("main article","a[download]",MediaKind.FILE,"BOOKS")
        val speculative=AdaptiveRecipe(".other","img",MediaKind.IMAGE)
        val a="https://publisher.example.org/a"
        val b="https://publisher.example.org/b"
        val privateRoute="https://publisher.example.org/c?token=temporary"
        val catalogue=AdaptiveCatalog("Publisher",speculative,
            listOf(AdaptiveCard(a,"A"),AdaptiveCard(b,"B"),AdaptiveCard(privateRoute,"C")),null,2,
            mapOf(a to good,b to speculative,privateRoute to speculative),setOf(a,privateRoute))
        assertEquals(listOf(good),NexusDownloadV11RecipeMemory.verifiedRoutes(catalogue))
        assertTrue(NexusDownloadV11RecipeMemory.verifiedRoutes(catalogue.copy(verifiedRoutes=emptySet())).isEmpty())
    }
}
