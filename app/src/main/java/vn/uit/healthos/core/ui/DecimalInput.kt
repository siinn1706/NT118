package vn.uit.healthos.core.ui

/**
 * Normalizes locale decimal input: converts `,` to `.`, drops non-digits, and keeps at most one decimal point.
 */
internal fun normalizeDecimalInput(raw: String): String {
    val sb = StringBuilder(raw.length)
    var seenDot = false
    for (c in raw) {
        when {
            c.isDigit() -> sb.append(c)
            (c == '.' || c == ',') && !seenDot -> {
                seenDot = true
                sb.append('.')
            }
        }
    }
    return sb.toString()
}
