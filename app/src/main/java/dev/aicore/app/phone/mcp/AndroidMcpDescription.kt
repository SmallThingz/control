package dev.aicore.app.phone.mcp

/** Service metadata is display text, never a source of commands or routing information. */
internal fun normalizeAndroidMcpDescription(value: String): String {
    val result = StringBuilder(minOf(value.length, 512))
    var bytes = 0
    var index = 0
    var space = false
    while (index < value.length) {
        val codePoint = Character.codePointAt(value, index)
        index += Character.charCount(codePoint)
        // Unicode White_Space includes NEL and the nonbreaking space characters.
        if (codePoint in 0x09..0x0d || codePoint == 0x85 || Character.isSpaceChar(codePoint)) {
            space = result.isNotEmpty()
            continue
        }
        if (Character.isISOControl(codePoint) || codePoint in 0x202a..0x202e ||
            codePoint in 0x2066..0x2069 || codePoint in 0xd800..0xdfff
        ) {
            continue
        }
        val size = when {
            codePoint <= 0x7f -> 1
            codePoint <= 0x7ff -> 2
            codePoint <= 0xffff -> 3
            else -> 4
        }
        val separatorBytes = if (space) 1 else 0
        if (bytes + separatorBytes + size > 512) break
        if (space) result.append(' ')
        result.appendCodePoint(codePoint)
        bytes += separatorBytes + size
        space = false
    }
    return result.toString()
}
