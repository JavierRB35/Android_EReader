package com.javierrb35.bibliotecaia.ui

/**
 * What the reader is told when something fails (revisión UX 1.0). The app's own
 * checks already explain themselves in Spanish and are shown as written; anything
 * else (a system or library exception: paths, class names, error codes) is replaced
 * by a sentence that says what happened, and its detail goes to the log.
 */
object UserMessage {
    private val TECHNICAL = Regex(
        "Exception|Error:|content://|file://|/data/|/storage/|errno|\\bE[A-Z]{4,}\\b|java\\.|kotlin\\.|android\\.|androidx\\.|" +
            "SQLITE|SQLite|\\bnull\\b|\\bfailed\\b|\\bFailed\\b|Permission Denial|\\{|\\}|\\bat [a-z]+\\.")

    fun of(error: Throwable, fallback: String): String {
        val text = error.message?.trim().orEmpty()
        if (authored(error) && readable(text)) return text
        runCatching { android.util.Log.w("BibliotecaIA", fallback, error) }
        return fallback
    }

    /** Thrown by this app's own `error()`/`require()` checks or by one of its exception types. */
    private fun authored(error: Throwable) =
        error.javaClass == IllegalStateException::class.java ||
            error.javaClass == IllegalArgumentException::class.java ||
            error.javaClass.name.startsWith("com.javierrb35.")

    internal fun readable(text: String) =
        text.length in 8..600 && text.contains(' ') && !TECHNICAL.containsMatchIn(text)
}
