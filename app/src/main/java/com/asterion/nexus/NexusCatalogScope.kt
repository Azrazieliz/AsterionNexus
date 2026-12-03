package com.asterion.nexus

/** Catalogue categories and actual following stores are not interchangeable. */
internal object NexusCatalogScope {
    fun followingArea(area:String):String?=when(area){
        "ALL","ARTWORK","X","COSPLAY","CREATORS","COMICS","PERFORMERS","KOIKATSU"->area
        "BOOKS"->"COMICS"
        "ASSETS"->"KOIKATSU"
        "ADULT"->"PERFORMERS"
        else->null
    }
}
