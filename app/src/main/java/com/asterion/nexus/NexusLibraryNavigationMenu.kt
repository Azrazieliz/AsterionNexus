package com.asterion.nexus

/** The sole visible workspace menu. Series is a contextual illustration sort, never a destination. */
internal object NexusLibraryNavigationMenu {
    val choices: List<String> = listOf("Gallery", "Automation", "Astra", "Download")
    fun label(choice: String): String = choice.also{require(it in choices)}
}
