package com.kaiser.rivet.browser

/** A successful paint ends the incident. Another blank alone must not start a reload loop. */
class PaintWatchdog {
    enum class Directive { None, Arm, Restart, Stop }

    private var armed: String? = null
    private var restarted = false

    fun onPageFinished(url: String): Directive {
        if (url.isBlank() || url == "about:blank") return Directive.None
        if (url != armed) restarted = false
        armed = url
        return Directive.Arm
    }

    fun onSample(url: String, verdict: PaintVerdict): Directive {
        if (url != armed) return Directive.None
        if (verdict == PaintVerdict.Painted) restarted = false
        if (verdict == PaintVerdict.Painted || verdict == PaintVerdict.Unknown) return Directive.None
        if (restarted) return Directive.Stop
        restarted = true
        return Directive.Restart
    }

    internal fun reset() {
        armed = null
        restarted = false
    }
}
