package h.Hchat.ui.miuix

import android.os.Looper
import android.view.View
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry

internal class EmbeddedComposeRuntime(
    private val lifecycle: Lifecycle
) : View.OnAttachStateChangeListener {
    private var installedView: ComposeView? = null
    private var recomposer: Recomposer? = null
    private var needsReinstall = false

    fun install(view: ComposeView) {
        checkMainThread()
        val viewChanged = installedView !== view
        if (viewChanged) {
            installedView?.removeOnAttachStateChangeListener(this)
            installedView = view
            view.addOnAttachStateChangeListener(this)
        }
        if (viewChanged || recomposer == null || needsReinstall) {
            installFresh(view)
        }
        syncVisibility(view)
    }

    fun syncVisibility(host: View) {
        if (Looper.myLooper() != Looper.getMainLooper()) return
        val registry = lifecycle as? LifecycleRegistry ?: return
        val current = registry.currentState
        if (current == Lifecycle.State.DESTROYED || !current.isAtLeast(Lifecycle.State.CREATED)) return
        val target = when {
            !host.isAttachedToWindow || host.windowVisibility != View.VISIBLE || host.visibility == View.GONE ->
                Lifecycle.State.CREATED
            host.isShown -> Lifecycle.State.RESUMED
            host.measuredWidth > 0 && host.measuredHeight > 0 -> Lifecycle.State.CREATED
            else -> Lifecycle.State.STARTED
        }
        if (current != target) {
            registry.currentState = target
        }
    }

    fun destroy() {
        checkMainThread()
        installedView?.removeOnAttachStateChangeListener(this)
        installedView = null
        recomposer?.cancel()
        recomposer = null
        needsReinstall = false
    }

    override fun onViewAttachedToWindow(view: View) {
        if (view !== installedView) return
        if (needsReinstall || recomposer == null) {
            installFresh(view as ComposeView)
        }
        syncVisibility(view)
    }

    override fun onViewDetachedFromWindow(view: View) {
        if (view !== installedView) return
        val registry = lifecycle as? LifecycleRegistry
        if (registry != null &&
            registry.currentState != Lifecycle.State.DESTROYED &&
            registry.currentState.isAtLeast(Lifecycle.State.STARTED)
        ) {
            registry.currentState = Lifecycle.State.CREATED
        }
        (view as ComposeView).disposeComposition()
        recomposer?.cancel()
        recomposer = null
        needsReinstall = true
    }

    private fun installFresh(view: ComposeView) {
        recomposer?.cancel()
        val next = view.createLifecycleAwareWindowRecomposer(lifecycle = lifecycle)
        recomposer = next
        needsReinstall = false
        view.setParentCompositionContext(next)
    }

    private fun checkMainThread() {
        check(Looper.myLooper() == Looper.getMainLooper())
    }
}
