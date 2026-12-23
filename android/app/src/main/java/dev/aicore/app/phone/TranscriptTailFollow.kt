package dev.aicore.app.phone

/** Maintains the reading position across transcript changes and viewport relayout. */
internal class TranscriptTailFollow {
    var isFollowing = true
        private set

    fun restore(follow: Boolean) { isFollowing = follow }

    fun userScrolled(atTail: Boolean, towardHistory: Boolean) {
        // A scroll toward the tail can land short if new commands arrive during the gesture.
        if (atTail || towardHistory) isFollowing = atTail
    }

    fun commandOpened(isLatest: Boolean) {
        if (!isLatest) isFollowing = false
    }

    fun canFollow(interacting: Boolean, readingRow: Boolean): Boolean =
        isFollowing && !interacting && !readingRow
}
