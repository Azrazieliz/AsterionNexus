package com.asterion.nexus

/** Human creation routes deliberately exclude machine Identification. */
internal object NexusAstraNavigation{
    val creative=listOf("E01","E02","E03","E04","E05","E06","E07","E09")
    val knowledge=listOf("K01","K02","K03","K04","K05","K06")
    fun title(profile:String)=when(profile){
        "E01"->"Illustration";"E02"->"Realistic image";"E03"->"3D creation";"E04"->"Animation"
        "E05"->"Music";"E06"->"Voice";"E07"->"Writing";"E09"->"File creator"
        else->profile
    }
    fun visibleRoute(section:String):String=when{
        section in setOf("Astra:E08","Astra:K07")->"Activity"
        section=="Astra:Art"->"Astra:Executables"
        section=="Astra:Sound"->"Astra:Executables"
        section=="Astra:Writer"->"Astra:Executables"
        section=="Astra:Foundry"->"Astra:Executables"
        else->section
    }
    fun localTab(from:String,to:String):Boolean=from.startsWith("Astra:")&&to.startsWith("Astra:")&&
        from.substringAfter(':') in creative+listOf("Executables","Knowledge")&&to.substringAfter(':') in creative
}
