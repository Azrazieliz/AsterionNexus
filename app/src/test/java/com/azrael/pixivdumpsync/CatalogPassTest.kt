package com.azrael.pixivdumpsync

import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogPassTest {
    @Test fun noImplicitBackfillFromSyncOrPreview(){
        val retained="https://catalog.example/list?after=previous"
        assertEquals(CatalogPass(true,false),CatalogPass.plan(false,false,true,false,false,retained))
        assertEquals(CatalogPass(true,false),CatalogPass.plan(true,true,false,true,false,retained))
        assertEquals(CatalogPass(false,false),CatalogPass.plan(false,false,false,false,false,retained))
        assertEquals(CatalogPass(false,true),CatalogPass.plan(true,false,false,false,false,retained))
    }

    @Test fun combinedPassReadsTheHeadOnceAndProtectsExhaustion(){
        assertEquals(CatalogPass(false,true),CatalogPass.plan(false,false,true,true,false,null))
        assertEquals(CatalogPass(true,true),CatalogPass.plan(false,false,true,true,false,"past"))
        assertEquals(CatalogPass(true,false),CatalogPass.plan(false,false,true,true,true,null))
        assertEquals(CatalogPass(false,false),CatalogPass.plan(false,false,false,true,true,null))
    }
}
