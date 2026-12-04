package com.javierrb35.bibliotecaia.data

/** Estimated movement over stable text coordinates, not pages read or comprehension.
 * Section identity is hashed; neither book text nor a locator is persisted here. */
data class ReadingAdvanceEvidence(val sectionKey: String, val from: Int, val until: Int) {
    init {
        require(sectionKey.matches(Regex("[a-f0-9]{64}")) && from >= 0 && until > from)
    }
    fun encode(): String = "$sectionKey:$from:$until"
    companion object {
        fun decode(value: String): ReadingAdvanceEvidence {
            require(value.length <= 88)
            val pieces = value.split(':')
            require(pieces.size == 3)
            return ReadingAdvanceEvidence(pieces[0], pieces[1].toInt(), pieces[2].toInt())
                .also { require(it.encode() == value) }
        }
    }
}
