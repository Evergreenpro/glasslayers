package com.evergreenpro.glasslayers.xposed.systemui

import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.core.graphics.ColorUtils
import com.evergreenpro.glasslayers.data.source.PrefKeys
import com.evergreenpro.glasslayers.xposed.hook.Guard
import com.evergreenpro.glasslayers.xposed.hook.HookEnv
import com.evergreenpro.glasslayers.xposed.hook.hookAll
import com.evergreenpro.glasslayers.xposed.hook.hookAllBefore
import com.evergreenpro.glasslayers.xposed.hook.intercept
import com.evergreenpro.glasslayers.xposed.hook.proceedWithArgs
import com.evergreenpro.glasslayers.xposed.report.HookReporter
import java.lang.reflect.Method
import java.util.WeakHashMap

/**
 * "Colour glass" style of the lockscreen clock, an alternative to the liquid glass one in [LockscreenClockGlass].
 *
 * The digits keep whatever colour was picked in Wallpaper & style and are drawn translucent, so the wallpaper
 * shows through them. Two independent mechanisms, so it still works when one of them can't be reached:
 *  - the digit views are found from their own `onDraw` (a real, overridable method) and get a layer opacity from
 *    the shared underlay, which does not depend on how the clock applies its colour;
 *  - the colour handed to `DigitalClockTextView.updateColor` is made a touch lighter when it is a light colour.
 * Both fade back to the stock look with the doze amount, so the always-on display is untouched.
 *
 * It also writes the clock-looking view classes it sees to the report, so a clock that is not affected can be
 * identified from an exported report.
 */
object LockscreenClockColor {

    private const val CLOCK_VIEW = "${SystemUiModule.PACKAGE}.customization.clocks.view.DigitalClockTextView"
    private const val UPDATE_COLOR = "updateColor"
    private const val LIGHTEN = 0.25f
    private const val MAX_CENSUS = 12
    private const val MAX_COLOUR_LOGS = 3

    // The colours exactly as the theme supplied them, so a settings change can re-apply them straight away.
    private val originals = WeakHashMap<Any, IntArray>()
    private val censusSeen = HashSet<String>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var colourLogs = 0

    private val updateColorMethod: Method? by lazy {
        Guard.run("LockscreenClockColor.method", null as Method?) {
            val int = Int::class.javaPrimitiveType
            HookEnv.findClass(CLOCK_VIEW)?.getDeclaredMethod(UPDATE_COLOR, int, int)?.apply { isAccessible = true }
        }
    }

    fun install(): Int {
        // Wallpaper & style bundles the same clock for its preview; every other app has no clock, so hook nothing.
        val clockClass = HookEnv.findClass(CLOCK_VIEW) ?: return 0
        var hooks = 0

        hooks += clockClass.hookAll(UPDATE_COLOR) { chain ->
            val lockscreen = chain.args.getOrNull(0) as? Int
            val aod = chain.args.getOrNull(1) as? Int
            val view = chain.thisObject
            if (lockscreen == null || aod == null || view == null) return@hookAll chain.proceed()
            originals[view] = intArrayOf(lockscreen, aod)
            if (!GlassConfig.lockscreenClockColorActive) return@hookAll chain.proceed()
            val glass = lighten(lockscreen)
            noteColour(lockscreen, glass)
            chain.proceedWithArgs { args -> args[0] = glass }
        }

        hooks += clockClass.hookAllBefore("onDraw") { chain ->
            val view = chain.thisObject as? View ?: return@hookAllBefore
            if (!ViewGlassUnderlay.isAttached(view)) Guard.run("LockscreenClockColor.attach", Unit) { attach(view) }
        }

        hooks += installCensus()
        HookReporter.log("LockscreenClockColor installed, hooks=$hooks")
        return hooks
    }

    /** Re-applies the stored colours and redraws, so a style, toggle or opacity change shows immediately. */
    fun refresh() {
        mainHandler.post {
            val method = updateColorMethod
            originals.entries.toList().forEach { (view, colors) ->
                Guard.run("LockscreenClockColor.refresh", Unit) {
                    method?.invoke(view, colors[0], colors[1])
                    (view as? View)?.invalidate()
                }
            }
        }
    }

    private fun attach(view: View) {
        ViewGlassUnderlay.attach(
            view,
            PrefKeys.LOCKSCREEN_CLOCK,
            { GlassConfig.lockscreenClockColorActive },
            { 1f },
            glass = false,
            contentAlpha = ::opacity
        )
        HookReporter.log("LockscreenClockColor attached ${view.javaClass.simpleName} ${view.width}x${view.height}")
        mainHandler.post { view.invalidate() }
    }

    // The tint slider is the digit opacity; it eases back to fully opaque as the screen goes to the always-on display.
    private fun opacity(): Float {
        val tint = GlassConfig.lockscreenClockTint.coerceIn(0f, 1f)
        return 1f - (1f - tint) * (1f - DozeTracker.dozeAmount.coerceIn(0f, 1f))
    }

    private fun lighten(color: Int): Int =
        if (ColorUtils.calculateLuminance(color) > 0.5) ColorUtils.blendARGB(color, Color.WHITE, LIGHTEN) else color

    private fun noteColour(from: Int, to: Int) {
        if (colourLogs >= MAX_COLOUR_LOGS) return
        colourLogs++
        HookReporter.log("LockscreenClockColor colour %08X -> %08X".format(from, to))
    }

    private fun installCensus(): Int {
        val method = Guard.run("LockscreenClockColor.census", null as Method?) {
            View::class.java.getDeclaredMethod("onAttachedToWindow")
        } ?: return 0
        val hook = method.intercept { chain ->
            val result = chain.proceed()
            if (censusSeen.size < MAX_CENSUS) {
                val name = chain.thisObject?.javaClass?.name
                if (name != null && name.contains("Clock", ignoreCase = true) && censusSeen.add(name)) {
                    HookReporter.log("LockscreenClockColor census: $name")
                }
            }
            result
        }
        return if (hook != null) 1 else 0
    }
}
