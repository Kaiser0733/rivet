package com.kaiser.rivet.ui.chat

// The reference filter removes complete images first, then an unfinished image at the
// end. The deletion can itself join "!" and "[". Track those two passes separately.
internal class StreamingImages(private val out: StringBuilder) {
    private var complete = ImageSyntax()
    private var unfinished = ImageSyntax()
    private var position = 0
    private var sawBang = false
    var changedFrom = 0

    internal class Checkpoint(
        val length: Int, val position: Int, val complete: ImageSyntax, val unfinished: ImageSyntax,
    )

    fun checkpoint() = Checkpoint(out.length, position, complete.copy(), unfinished.copy())

    fun restore(checkpoint: Checkpoint) {
        truncate(checkpoint.length)
        position = checkpoint.position
        complete = checkpoint.complete
        unfinished = checkpoint.unfinished
    }

    fun append(c: Char) {
        if (!sawBang && c != '!') {
            position++
            out.append(c)
            return
        }
        sawBang = true
        val mark = if (c == '!') ImageStart(position, out.length, unfinished.copy()) else null
        position++
        val matched = complete.step(c, mark)
        if (matched == null) {
            unfinished.step(c, if (c == '!') ImageStart(out.length) else null)
            out.append(c)
        } else {
            truncate(matched.output)
            unfinished = matched.before!!.copy()
            // An angle URL may contain ')'. If the bare URL matched first, the angle
            // alternative can still win later at the same start.
            complete.discardAfter(matched.at)
        }
    }

    fun visibleEnd(): Int {
        val end = unfinished.pending()?.at ?: out.length
        return if (end > 0 && out[end - 1] == '!') end - 1 else end
    }

    private fun truncate(length: Int) {
        changedFrom = minOf(changedFrom, length)
        out.setLength(length)
    }
}

internal class ImageStart(val at: Int, val output: Int = at, val before: ImageSyntax? = null)

// Viable starts of ![alt](url) and ![alt](<url>). Starts in the same state need
// the same remaining characters, so only their leftmost one can win.
internal data class ImageSyntax(
    private var bang: ImageStart? = null,
    private var alt: ImageStart? = null,
    private var closeBracket: ImageStart? = null,
    private var openParen: ImageStart? = null,
    private var bare: ImageStart? = null,
    private var angle: ImageStart? = null,
    private var closeAngle: ImageStart? = null,
) {
    fun step(c: Char, here: ImageStart?): ImageStart? {
        val match = if (c == ')') earlier(bare, closeAngle) else null
        closeAngle = if (c == '>') angle else null
        angle = when (c) {
            '<' -> openParen
            '>', '\r', '\n' -> null
            else -> angle
        }
        bare = if ((openParen == null && bare == null) || c == '(' || c == ')' || urlWhitespace(c)) null
            else earlier(bare, openParen)
        openParen = if (c == '(') closeBracket else null
        closeBracket = if (c == ']') alt else null
        alt = when (c) {
            ']', '\r', '\n' -> null
            '[' -> earlier(alt, bang)
            else -> alt
        }
        bang = here
        return match
    }

    fun pending(): ImageStart? =
        earlier(earlier(alt, closeBracket), earlier(openParen, earlier(bare, earlier(angle, closeAngle))))

    fun discardAfter(at: Int) {
        // At a closing ')' the only states that can still be live are a label and
        // an angle URL containing that character.
        if ((alt?.at ?: -1) > at) alt = null
        if ((angle?.at ?: -1) > at) angle = null
    }

    private fun earlier(a: ImageStart?, b: ImageStart?): ImageStart? =
        if (a == null || (b != null && b.at < a.at)) b else a
}

// Java and Android's regex engines need not agree on Unicode \s. Use the reference
// expression for non-ASCII whitespace, not Kotlin's broader isWhitespace().
private val regexSpace = Regex("""\s""")
private fun urlWhitespace(c: Char): Boolean = when {
    c <= ' ' -> c == ' ' || c in '\t'..'\r'
    c < '\u0080' -> false
    c == '\u0085' || c.isWhitespace() -> regexSpace.matches(c.toString())
    else -> false
}
