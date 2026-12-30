package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDownloadSearchRelevanceTest {
    @Test fun observedCreatorAliasesAndJapaneseTitlesAreNotSubstringNoise(){
        val query="marmaladestar"
        assertTrue(NexusDownloadSearchRelevance.publisher(query,"マーマレード★スター | Marmalade☆Star",null,
            "https://blog.livedoor.jp/marmaladestar")>0)
        assertTrue(NexusDownloadSearchRelevance.work(query,"異世界の庭",
            listOf("マーマレード★スター","Ｍａｒｍａｌａｄｅ Star"),"https://fiction.example/work/17")>0)
        assertEquals(0,NexusDownloadSearchRelevance.publisher(query,"Industrial compressor replacement",null,
            "https://parts.example/air-compressors"))
        assertEquals(0,NexusDownloadSearchRelevance.work("marmalade","Not Marmalades",
            emptyList(),"https://fiction.example/work/17"))
        assertTrue(NexusDownloadSearchRelevance.work("マーマレード","マーマレード★スター",
            emptyList(),"https://fiction.example/work/17")>0)
    }
    @Test fun aliasesAndDecodedPathsRemainEvidenceWithoutLiteralEnglishTitles(){
        assertTrue(NexusDownloadSearchRelevance.publisher("a snow fox","暁の狐",null,
            "https://fiction.example/creator/a%20snow%20fox")>0)
        assertEquals(0,NexusDownloadSearchRelevance.publisher("snowfox","Compressor","Spare parts",
            "https://snowfox.example/parts"))
        assertTrue(NexusDownloadSearchRelevance.correspondence("Aurora Atlas",listOf("Aurora Atlas"))>
            NexusDownloadSearchRelevance.correspondence("Aurora Atlas",listOf("The latest Aurora Atlas release")))
    }
    @Test fun onlyAnObservedMatchingIdentityCanOpenAnotherQueryVariant(){
        val observed=listOf(listOf("マーマレード★スター","Marmalade☆Star","Marmalade Star"),
            listOf("Different Creator","異なる作者"))
        assertEquals(setOf("マーマレード★スター","Marmalade☆Star","Marmalade Star"),
            NexusDownloadSearchRelevance.qualifiedAliasVariants("marmaladestar",observed).toSet())
        assertTrue(NexusDownloadSearchRelevance.qualifiedAliasVariants("landscape illustration",observed).isEmpty())
        assertTrue("auroraatlas" in NexusDownloadSearchRelevance.normalizedVariants("Aurora Atlas"))
    }
}
