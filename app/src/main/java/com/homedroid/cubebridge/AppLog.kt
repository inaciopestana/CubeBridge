package com.homedroid.cubebridge

import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

object AppLog {
    private val buf = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Synchronized
    fun add(msg: String) {
        buf.addLast(fmt.format(Date()) + "  " + msg)
        while (buf.size > 80) buf.removeFirst()
    }

    /** Mais recentes primeiro. */
    @Synchronized
    fun dump(): String = buf.toList().asReversed().joinToString("\n")
}
