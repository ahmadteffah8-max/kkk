package com.nexa.files.vault

object PasswordRules {
    /** 0 = too weak (rejected), 1 = ok, 2 = strong */
    fun score(p: CharArray): Int {
        if (p.size < 10) return 0
        var classes = 0
        if (p.any { it.isLowerCase() }) classes++
        if (p.any { it.isUpperCase() }) classes++
        if (p.any { it.isDigit() }) classes++
        if (p.any { !it.isLetterOrDigit() }) classes++
        val common = setOf("password", "12345678", "qwertyuiop", "1234567890", "azertyuiop")
        if (common.any { String(p).lowercase().contains(it) }) return 0
        return when {
            classes < 3 -> 0
            p.size >= 14 && classes == 4 -> 2
            else -> 1
        }
    }
}
