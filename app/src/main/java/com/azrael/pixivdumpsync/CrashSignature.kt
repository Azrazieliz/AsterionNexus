package com.azrael.pixivdumpsync

/** Export code identities only. Exception messages can contain owner URLs,
 * document names or credentials and are deliberately never included. */
internal object CrashSignature {
    fun parse(text: String): Map<String, List<String>> {
        val classes = Regex("(?m)^(?:Caused by: |Suppressed: )?((?:[A-Za-z_$][A-Za-z0-9_$]*\\.)+[A-Za-z_$][A-Za-z0-9_$]*(?:Exception|Error))(?=[:\\s]|$)")
            .findAll(text).map { it.groupValues[1].take(120) }.distinct().take(3).toList()
        val frames = Regex("(?m)^\\s*at ((?:com\\.(?:asterion|azrael|ailm|openlocal\\.office\\.core)|androidx|android\\.(?:graphics|media|view|os)|java\\.lang|dalvik\\.system)\\.[A-Za-z0-9_.$]+)\\(([A-Za-z0-9_.$]+\\.(?:kt|java):[0-9]+|Native Method|Unknown Source)\\)")
            .findAll(text).map { it.groupValues[1] + "(" + it.groupValues[2] + ")" }
            .map { it.take(180) }.distinct().take(3).toList()
        return mapOf("exception_classes" to classes, "code_frames" to frames)
    }
}
