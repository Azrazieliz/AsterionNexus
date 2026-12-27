package com.asterion.nexus

/** Top-level Library navigation is deliberately distinct from file actions
 * and workspace tools. Legacy saved sections never add another menu item. */
internal object NexusLibraryNavigationMenu {
    val choices: List<String> = listOf("Home", "Folders", "Series")
    fun label(choice: String): String = when (choice) {
        "Home" -> "Home"
        "Folders" -> "Folders"
        "Series" -> "Series"
        else -> error("Unknown Library navigation choice")
    }
}
