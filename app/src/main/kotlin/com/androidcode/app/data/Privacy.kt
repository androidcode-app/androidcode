package com.androidcode.app.data

object Privacy {
    private val v4 = Regex("""(?<![\w.])(?:\d{1,3}\.){3}\d{1,3}(?::\d{1,5})?(?![\w.])""")
    private val v6 = Regex("""(?<![\w:])(?=[0-9a-fA-F:]*::|(?:[0-9a-fA-F]{1,4}:){3})(?:[0-9a-fA-F]{0,4}:){2,7}[0-9a-fA-F]{0,4}(?![\w:])""")
    const val HIDDEN = "•••••"

    fun has(text: String?) = text != null && (v4.containsMatchIn(text) || v6.containsMatchIn(text))

    fun mask(text: String?, show: Boolean): String {
        if (text == null) return ""
        if (show) return text
        return v6.replace(v4.replace(text, HIDDEN), HIDDEN)
    }
}
