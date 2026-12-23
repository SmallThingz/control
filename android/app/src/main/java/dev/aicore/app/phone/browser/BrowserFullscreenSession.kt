package dev.aicore.app.phone.browser

internal class BrowserFullscreenSession<Owner : Any>(private val restore: () -> Unit) {
    private class Presentation<Owner>(val owner: Owner, val exit: () -> Unit)

    private var active: Presentation<Owner>? = null
    private var dismissing = false
    val isShowing: Boolean get() = active != null

    fun show(owner: Owner, admitted: Boolean, exit: () -> Unit): Boolean {
        if (!admitted || active != null || dismissing) {
            exit()
            return false
        }
        active = Presentation(owner, exit)
        return true
    }

    fun navigationStarted(owner: Owner, sameDocument: Boolean) {
        if (!sameDocument) dismiss(owner)
    }

    fun dismiss(owner: Owner? = null, requestExit: Boolean = true): Boolean {
        val current = active ?: return false
        if (owner != null && owner !== current.owner) return false
        active = null
        dismissing = true
        try {
            try {
                restore()
            } finally {
                if (requestExit) current.exit()
            }
        } finally {
            dismissing = false
        }
        return true
    }
}
