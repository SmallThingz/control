package dev.aicore.app.phone

/** Maintains the reading position across transcript changes and viewport relayout. */
internal class TranscriptTailFollow {
    var isFollowing = true
        private set

    fun restore(follow: Boolean) { isFollowing = follow }

    fun userScrolled(atTail: Boolean) { isFollowing = atTail }

    fun beforeContentChange(atTail: Boolean, settled: Boolean = true) {
        if (settled && !atTail) isFollowing = false
    }

    fun canFollow(interacting: Boolean, readingRow: Boolean): Boolean =
        isFollowing && !interacting && !readingRow
}
