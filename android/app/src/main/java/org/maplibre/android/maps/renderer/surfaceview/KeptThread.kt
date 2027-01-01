package org.maplibre.android.maps.renderer.surfaceview

import android.view.View
import org.maplibre.android.maps.renderer.MapRenderer

// In MapLibre's own package, as what's needed of its surface view is only seen there.
//
// MapLibre's surface view ends the map's drawing thread, and all the map has on the graphics chip with it, whenever the view
// leaves the window; its TextureView doesn't. Kav hands one map from page to page (MapPool), and each had to make all of it
// again: Home's map came a second late after a trip's page. The view is given a stand-in for the thread, which passes
// everything on to it but never counts as running, so it isn't ended. Returns what ends it, for when the map is closed.
internal fun MapLibreSurfaceView.keepThread(): () -> Unit {
    val thread = renderThread
    val left = detachedListener
    renderThread = StandIn(renderThreadManager, thread)
    detachedListener = MapLibreSurfaceView.OnSurfaceViewDetachedListener { }
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {}
        // Else it starts another thread as it's back in the window.
        override fun onViewDetachedFromWindow(v: View) { detached = false }
    })
    return { left?.onSurfaceViewDetached(); thread.requestExitAndWait() }
}

private class StandIn(private val manager: MapLibreSurfaceView.RenderThreadManager, private val thread: MapLibreSurfaceView.RenderThread) :
    MapLibreSurfaceView.RenderThread(manager) {
    override fun guardedRun() {}
    override fun ableToDraw() = thread.ableToDraw()
    override fun setRenderingRefreshMode(mode: MapRenderer.RenderingRefreshMode) = thread.setRenderingRefreshMode(mode)
    override fun getRenderingRefreshMode(): MapRenderer.RenderingRefreshMode = thread.renderingRefreshMode
    override fun requestRender() = thread.requestRender()
    override fun requestRenderAndNotify(finishDrawing: Runnable?) = thread.requestRenderAndNotify(finishDrawing)
    override fun surfaceCreated() = thread.surfaceCreated()
    // The next surface can have another size: as with a new thread, nothing is drawn until it's told.
    override fun surfaceDestroyed() {
        thread.surfaceDestroyed()
        synchronized(manager) { thread.width = 0; thread.height = 0 }
    }
    override fun onPause() = thread.onPause()
    override fun onResume() = thread.onResume()
    override fun onWindowResize(w: Int, h: Int) = thread.onWindowResize(w, h)
    override fun requestExitAndWait() = thread.requestExitAndWait()
    override fun queueEvent(r: Runnable) = thread.queueEvent(r)
    override fun waitForEmpty() = thread.waitForEmpty()
}
