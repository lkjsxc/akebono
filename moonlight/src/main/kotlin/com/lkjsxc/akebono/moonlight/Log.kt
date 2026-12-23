package com.lkjsxc.akebono.moonlight

/** Never receives keys, PINs or typed text. */
object Log {
    @Volatile var info: (String) -> Unit = {}
}
