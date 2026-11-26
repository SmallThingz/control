package dev.aicore.app.phone.mcp

/** Keep the existing wire-byte ceiling as well as the display-character limit. */
internal const val ANDROID_MCP_DESCRIPTION_MAX_CHARACTERS = 500
private const val MAX_DESCRIPTION_BYTES = 512
private const val MAX_DESCRIPTION_INPUT_UNITS = 4096

/** Plain text, capped in Unicode code points; inspect only a bounded resource prefix without copying it. */
internal fun normalizeAndroidMcpDescription(value: CharSequence): String {
    val result = StringBuilder(minOf(value.length, ANDROID_MCP_DESCRIPTION_MAX_CHARACTERS))
    val inputEnd = minOf(value.length, MAX_DESCRIPTION_INPUT_UNITS)
    var bytes = 0
    var characters = 0
    var index = 0
    var space = false
    var hasContent = false
    while (index < inputEnd && characters < ANDROID_MCP_DESCRIPTION_MAX_CHARACTERS) {
        val first = value[index]
        val codePoint = if (Character.isHighSurrogate(first) && index + 1 < inputEnd &&
            Character.isLowSurrogate(value[index + 1])) Character.toCodePoint(first, value[index + 1]) else first.code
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
        if (bytes + separatorBytes + size > MAX_DESCRIPTION_BYTES ||
            characters + separatorBytes + 1 > ANDROID_MCP_DESCRIPTION_MAX_CHARACTERS) break
        if (space) result.append(' ')
        result.appendCodePoint(codePoint)
        // Keep format characters in meaningful text (including script/emoji joiners),
        // but let format-only metadata use the caller's empty-description fallback.
        if (Character.getType(codePoint) != Character.FORMAT.toInt()) hasContent = true
        bytes += separatorBytes + size
        characters += separatorBytes + 1
        space = false
    }
    return if (hasContent) result.toString() else ""
}
