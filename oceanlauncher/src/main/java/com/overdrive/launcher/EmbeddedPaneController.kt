package com.overdrive.launcher

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.MotionEvent
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import com.overdrive.rails.RailsClient
import com.overdrive.rails.panes.IPaneCallback
import com.overdrive.rails.panes.IRailsPanes
import com.overdrive.rails.panes.PaneApp
import com.overdrive.rails.panes.PaneSpec
import com.overdrive.rails.panes.PaneState
import com.overdrive.rails.panes.PaneSurface
import com.overdrive.rails.panes.PanesContract
import com.overdrive.rails.panes.TouchBatch
import java.util.concurrent.Executors

/** A SurfaceView that hosts a core pane layer (reparented under our SurfaceControl). */
class PaneSurfaceView(context: Context) : SurfaceView(context), SurfaceHolder.Callback {
    var onSurfaceAvailable: (() -> Unit)? = null
    var onSurfaceLost: (() -> Unit)? = null

    init {
        holder.addCallback(this)
        holder.setFormat(PixelFormat.RGBA_8888)
    }

    override fun surfaceCreated(h: SurfaceHolder) { onSurfaceAvailable?.invoke() }
    override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) { onSurfaceAvailable?.invoke() }
    override fun surfaceDestroyed(h: SurfaceHolder) { onSurfaceLost?.invoke() }
}

/**
 * Client side of the core "panes" rails extension (PanesContract): opens panes, reparents the
 * core SurfaceControl layers under our PaneSurfaceViews, scales them into the tile, and forwards touches.
 */
class EmbeddedPaneController(
    private val context: Context,
    private val rails: RailsClient,
    private val onState: (String, PaneState?) -> Unit
) {
    inner class Slot(val key: String, val view: PaneSurfaceView) {
        @Volatile var paneId: Int = -1
        @Volatile var desiredApp: PaneApp? = null
        @Volatile var active: Boolean = false
        @Volatile var backdrop: Int = Color.BLACK
        @Volatile var surface: PaneSurface? = null
        @Volatile var appliedGeneration: Int = -1
        @Volatile var appliedControl: SurfaceControl? = null
        @Volatile var parentReady: Boolean = false
        @Volatile var openedW: Int = 0
        @Volatile var openedH: Int = 0
        @Volatile var openedDpi: Int = 0
        @Volatile var launchedPkg: String? = null
        @Volatile var layerW: Float = 0f
        @Volatile var layerH: Float = 0f
        @Volatile var left: Float = 0f
        @Volatile var top: Float = 0f
        @Volatile var scale: Float = 1f
        @Volatile var failed: Boolean = false
        @Volatile var failNotified: Boolean = false
        @Volatile var lastState: PaneState? = null
        @Volatile var retries: Int = 0
    }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val slots = LinkedHashMap<String, Slot>()
    /** Surfaces that arrived before openSlot stored the pane id (main thread only). */
    private val pendingSurfaces = HashMap<Int, PaneSurface>()
    @Volatile private var panes: IRailsPanes? = null
    @Volatile private var attached = false

    private val callback = object : IPaneCallback.Stub() {
        override fun onSurface(surface: PaneSurface?) {
            main.post { handleSurface(surface) }
        }

        override fun onState(state: PaneState?) {
            main.post { handleState(state) }
        }

        override fun onFrame(paneId: Int, generation: Int) {
            main.post { handleFrame(paneId) }
        }
    }

    private val extensionListener = RailsClient.ExtensionListener { _, binder ->
        if (binder == null) {
            panes = null
            attached = false
            for (slot in slots.values) {
                slot.paneId = -1
                slot.appliedControl = null
                slot.appliedGeneration = -1
                slot.surface = null
                slot.parentReady = false
                slot.launchedPkg = null
            }
            return@ExtensionListener
        }
        if (Build.VERSION.SDK_INT < 29) return@ExtensionListener
        val p = IRailsPanes.Stub.asInterface(binder)
        panes = p
        io.execute {
            val st = try {
                p.attach(callback, PanesContract.VERSION)
            } catch (t: Throwable) {
                -1
            }
            attached = st == PanesContract.OK
            if (attached) {
                try { p.setFidelity(PanesContract.FIDELITY_FULL) } catch (_: Throwable) {}
                main.post {
                    for (slot in slots.values) {
                        if (slot.active && slot.desiredApp != null) ensureSlot(slot)
                    }
                }
            }
        }
    }

    init {
        rails.addExtensionListener(PanesContract.EXTENSION, extensionListener)
    }

    fun register(slot: Slot) {
        slots[slot.key] = slot
        val v = slot.view
        v.onSurfaceAvailable = {
            slot.parentReady = true
            main.post {
                slot.appliedGeneration = -1
                slot.appliedControl = null
                tryApplySurface(slot)
            }
        }
        v.onSurfaceLost = {
            slot.parentReady = false
            main.post {
                if (Build.VERSION.SDK_INT >= 29) {
                    val ctrl = slot.appliedControl
                    if (ctrl != null) {
                        try {
                            val tx = SurfaceControl.Transaction()
                            tx.reparent(ctrl, null)
                            tx.apply()
                        } catch (_: Throwable) {
                        }
                    }
                }
                slot.appliedControl = null
                slot.appliedGeneration = -1
            }
        }
        v.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) main.post { onSlotResized(slot) }
        }
        v.setOnTouchListener { _, event -> forwardTouch(slot, event) }
    }

    fun destroy() {
        rails.removeExtensionListener(PanesContract.EXTENSION, extensionListener)
        releaseAll(PanesContract.RELEASE_KEEP_APP)
        io.shutdownNow()
    }

    /** Releases one slot's pane and forgets it, e.g. when the home rebuilds its pane view. */
    fun unregister(slot: Slot) {
        if (slots[slot.key] === slot) slots.remove(slot.key)
        val id = slot.paneId
        slot.paneId = -1
        slot.active = false
        slot.desiredApp = null
        slot.launchedPkg = null
        slot.surface = null
        slot.appliedGeneration = -1
        slot.appliedControl = null
        slot.parentReady = false
        if (id > 0) io.execute { try { panes?.release(id, PanesContract.RELEASE_KEEP_APP) } catch (_: Throwable) {} }
    }

    fun setBackdrop(slot: Slot, color: Int) {
        slot.backdrop = color
        slot.view.setBackgroundColor(color)
        val id = slot.paneId
        if (id > 0) io.execute { try { panes?.setBackdrop(id, color) } catch (_: Throwable) {} }
    }

    fun setSlot(slot: Slot, app: PaneApp?, backdrop: Int) {
        slot.backdrop = backdrop
        slot.view.setBackgroundColor(backdrop)
        if (app == null) {
            slot.desiredApp = null
            slot.active = false
            slot.view.visibility = View.GONE
            val id = slot.paneId
            if (id > 0) io.execute { try { panes?.setShown(id, false) } catch (_: Throwable) {} }
            return
        }
        val changed = slot.desiredApp?.packageName != app.packageName ||
            slot.desiredApp?.className != app.className ||
            slot.desiredApp?.flags != app.flags ||
            slot.desiredApp?.fit != app.fit || !slot.active
        slot.desiredApp = app
        slot.active = true
        slot.view.visibility = View.VISIBLE
        if (changed) {
            slot.failed = false
            slot.failNotified = false
            slot.retries = 0
            slot.launchedPkg = null
            ensureSlot(slot)
            main.postDelayed({
                if (slot.active && slot.desiredApp?.packageName == app.packageName &&
                    slot.appliedGeneration < 0 && !slot.failed
                ) {
                    reportFailed(slot, "no pane frame in time")
                }
            }, 12_000L)
        } else if (slot.paneId <= 0 && attached && panes != null) {
            ensureSlot(slot)
        }
    }

    private fun ensureSlot(slot: Slot) {
        if (Build.VERSION.SDK_INT < 29) {
            reportFailed(slot, "panes need Android 10")
            return
        }
        if (!slot.active || slot.desiredApp == null) return
        val w = slot.view.width
        val h = slot.view.height
        if (w <= 0 || h <= 0) return
        val dpi = context.resources.displayMetrics.densityDpi
        if (!attached || panes == null) return
        val id = slot.paneId
        if (id <= 0) {
            openSlot(slot, w, h, dpi)
        } else {
            if (w != slot.openedW || h != slot.openedH || dpi != slot.openedDpi) {
                slot.openedW = w
                slot.openedH = h
                slot.openedDpi = dpi
                io.execute { try { panes?.resize(id, w, h, dpi) } catch (_: Throwable) {} }
            }
            launchAndShow(slot, id)
        }
    }

    private fun openSlot(slot: Slot, w: Int, h: Int, dpi: Int) {
        val app = slot.desiredApp ?: return
        val key = slot.key
        val backdrop = slot.backdrop
        slot.openedW = w
        slot.openedH = h
        slot.openedDpi = dpi
        io.execute {
            val p = panes ?: return@execute
            val id = try {
                p.open(PaneSpec(key, w, h, dpi, 0, backdrop))
            } catch (t: Throwable) {
                -PanesContract.ERR_UNAVAILABLE
            }
            if (id <= 0) {
                main.post { reportFailed(slot, "pane open error $id") }
                return@execute
            }
            slot.paneId = id
            main.post { consumePendingSurface(slot, id) }
            try { p.launch(id, app) } catch (_: Throwable) {}
            slot.launchedPkg = app.packageName
            try { p.setShown(id, true) } catch (_: Throwable) {}
        }
    }

    private fun consumePendingSurface(slot: Slot, paneId: Int) {
        if (slot.paneId != paneId) return
        val s = pendingSurfaces.remove(paneId) ?: return
        if (slot.surface == null) {
            slot.surface = s
            tryApplySurface(slot)
        }
    }

    private fun launchAndShow(slot: Slot, id: Int) {
        val app = slot.desiredApp ?: return
        if (slot.launchedPkg != app.packageName) {
            slot.launchedPkg = app.packageName
            io.execute { try { panes?.launch(id, app) } catch (_: Throwable) {} }
        }
        io.execute { try { panes?.setShown(id, slot.active) } catch (_: Throwable) {} }
    }

    private fun onSlotResized(slot: Slot) {
        if (!slot.active || slot.desiredApp == null) return
        val w = slot.view.width
        val h = slot.view.height
        if (w <= 0 || h <= 0) return
        if (attached && panes != null && slot.paneId > 0) {
            val id = slot.paneId
            val dpi = context.resources.displayMetrics.densityDpi
            if (w != slot.openedW || h != slot.openedH || dpi != slot.openedDpi) {
                slot.openedW = w
                slot.openedH = h
                slot.openedDpi = dpi
                io.execute { try { panes?.resize(id, w, h, dpi) } catch (_: Throwable) {} }
            }
        } else if (attached) {
            ensureSlot(slot)
        }
        if (slot.appliedControl != null) recomputeGeometry(slot)
        else if (slot.surface != null) tryApplySurface(slot)
    }

    private fun slotById(paneId: Int): Slot? = slots.values.firstOrNull { it.paneId == paneId }

    private fun handleSurface(s: PaneSurface?) {
        if (s == null) return
        val slot = slotById(s.paneId)
        if (slot == null) {
            // openSlot's binder reply and this one-way callback race: the pane id may not be stored yet.
            pendingSurfaces[s.paneId] = s
            if (pendingSurfaces.size > 8) pendingSurfaces.clear()
            return
        }
        slot.surface = s
        tryApplySurface(slot)
    }

    private fun handleFrame(paneId: Int) {
        val slot = slotById(paneId) ?: return
        tryApplySurface(slot)
    }

    private fun handleState(s: PaneState?) {
        if (s == null) return
        val slot = slotById(s.paneId)
        if (slot != null) {
            slot.lastState = s.copy()
            if (s.phase == PanesContract.PHASE_RUNNING) {
                slot.failed = false
                slot.failNotified = false
                slot.retries = 0
            }
        }
        onState(slot?.key ?: "", s)
        if (slot != null && (s.phase == PanesContract.PHASE_FAILED ||
                s.phase == PanesContract.PHASE_REFUSED || s.phase == PanesContract.PHASE_ENDED)
        ) {
            if (slot.appliedGeneration < 0) {
                reportFailed(slot, "phase ${PanesContract.phaseName(s.phase)} reason ${PanesContract.reasonName(s.reason)}")
            }
            // A transient end/failure of a normal app can be recovered by launching it again.
            if (slot.active && slot.retries < 2 && (s.phase == PanesContract.PHASE_ENDED || s.phase == PanesContract.PHASE_FAILED)) {
                slot.retries++
                slot.launchedPkg = null
                main.postDelayed({
                    if (slot.active && slot.desiredApp != null && attached) ensureSlot(slot)
                }, 1_500L)
            }
        }
    }

    private fun clearFailedOnFrame(slot: Slot) {
        if (!slot.failed && !slot.failNotified) return
        slot.failed = false
        slot.failNotified = false
        slot.retries = 0
        // Let the home show the pane again (a late first frame recovered it).
        val st = (slot.lastState?.copy() ?: PaneState()).apply {
            paneId = slot.paneId
            phase = PanesContract.PHASE_RUNNING
            reason = PanesContract.REASON_NONE
        }
        onState(slot.key, st)
    }

    private fun reportFailed(slot: Slot, why: String) {
        if (slot.failed && slot.failNotified) return
        slot.failed = true
        Log.w("OceanPanes", "slot ${slot.key} failed: $why")
        if (!slot.failNotified) {
            slot.failNotified = true
            onState(slot.key, null)
        }
    }

    private fun recomputeGeometry(slot: Slot) {
        if (Build.VERSION.SDK_INT < 29) return
        val s = slot.surface ?: return
        val ctrl = slot.appliedControl ?: return
        val vw = slot.view.width.toFloat()
        val vh = slot.view.height.toFloat()
        if (vw <= 0f || vh <= 0f || s.width <= 0 || s.height <= 0) return
        val sc = minOf(1f, vw / s.width.toFloat(), vh / s.height.toFloat())
        val l = (vw - s.width * sc) / 2f
        val t = (vh - s.height * sc) / 2f
        slot.scale = sc
        slot.left = l
        slot.top = t
        try {
            val tx = SurfaceControl.Transaction()
            tx.setPosition(ctrl, l, t)
            tx.setScale(ctrl, sc, sc)
            tx.apply()
        } catch (_: Throwable) {
        }
    }

    private fun tryApplySurface(slot: Slot) {
        if (Build.VERSION.SDK_INT < 29) return
        val s = slot.surface ?: return
        val ctrl = s.control ?: return
        if (!slot.parentReady) return
        if (slot.appliedGeneration == s.generation && slot.appliedControl === ctrl) return
        val parent = try {
            slot.view.getSurfaceControl()
        } catch (_: Throwable) {
            null
        } ?: return
        val vw = slot.view.width.toFloat()
        val vh = slot.view.height.toFloat()
        if (vw <= 0f || vh <= 0f || s.width <= 0 || s.height <= 0) return
        val sc = minOf(1f, vw / s.width.toFloat(), vh / s.height.toFloat())
        val l = (vw - s.width * sc) / 2f
        val t = (vh - s.height * sc) / 2f
        try {
            val tx = SurfaceControl.Transaction()
            val old = slot.appliedControl
            if (old != null && old !== ctrl) {
                try { tx.reparent(old, null) } catch (_: Throwable) {}
            }
            tx.reparent(ctrl, parent)
            tx.setLayer(ctrl, 0x7fffffff)
            tx.setPosition(ctrl, l, t)
            tx.setScale(ctrl, sc, sc)
            tx.setVisibility(ctrl, true)
            tx.apply()
            slot.appliedControl = ctrl
            slot.appliedGeneration = s.generation
            slot.layerW = s.width.toFloat()
            slot.layerH = s.height.toFloat()
            slot.left = l
            slot.top = t
            slot.scale = sc
            clearFailedOnFrame(slot)
        } catch (t: Throwable) {
            reportFailed(slot, "apply: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun forwardTouch(slot: Slot, event: MotionEvent): Boolean {
        val id = slot.paneId
        if (id <= 0 || !slot.active) return false
        val sc = if (slot.scale > 0f) slot.scale else 1f
        val lw = slot.layerW
        val lh = slot.layerH
        val left = slot.left
        val top = slot.top
        fun mapX(v: Float): Float {
            val x = (v - left) / sc
            return if (lw > 0f) x.coerceIn(0f, lw) else x
        }
        fun mapY(v: Float): Float {
            val y = (v - top) / sc
            return if (lh > 0f) y.coerceIn(0f, lh) else y
        }
        val n = event.pointerCount
        val b = TouchBatch()
        b.action = event.actionMasked
        b.actionIndex = event.actionIndex
        b.downTime = event.downTime
        if (!b.pointers(n)) return true
        for (i in 0 until n) {
            b.ids[i] = event.getPointerId(i)
            b.toolTypes[i] = event.getToolType(i)
        }
        for (h in 0 until event.historySize) {
            val s = b.sample(event.getHistoricalEventTime(h))
            if (s >= 0) {
                for (i in 0 until n) {
                    b.set(s, i, mapX(event.getHistoricalX(i, h)), mapY(event.getHistoricalY(i, h)), event.getHistoricalPressure(i, h))
                }
            }
        }
        val s = b.sample(event.eventTime)
        if (s >= 0) {
            for (i in 0 until n) {
                b.set(s, i, mapX(event.getX(i)), mapY(event.getY(i)), event.getPressure(i))
            }
        }
        if (!b.valid()) return true
        io.execute {
            try {
                panes?.touch(id, b)
            } catch (_: Throwable) {
            }
        }
        return true
    }

    fun releaseAll(mode: Int) {
        for (slot in slots.values) {
            val id = slot.paneId
            slot.paneId = -1
            slot.active = false
            slot.desiredApp = null
            slot.launchedPkg = null
            slot.surface = null
            slot.appliedGeneration = -1
            slot.appliedControl = null
            slot.parentReady = false
            slot.view.visibility = View.GONE
            if (id > 0) io.execute { try { panes?.release(id, mode) } catch (_: Throwable) {} }
        }
    }
}
