package com.evergreenpro.glasslayers.xposed.systemui

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Handler
import android.os.Looper
import android.view.View
import com.evergreenpro.glasslayers.data.source.PrefKeys
import com.evergreenpro.glasslayers.xposed.hook.Guard
import com.evergreenpro.glasslayers.xposed.hook.HookEnv
import com.evergreenpro.glasslayers.xposed.hook.call
import com.evergreenpro.glasslayers.xposed.hook.hookAllAfter
import com.evergreenpro.glasslayers.xposed.hook.hookAllBefore
import com.evergreenpro.glasslayers.xposed.hook.intercept
import com.evergreenpro.glasslayers.xposed.report.HookReporter
import java.lang.reflect.Method
import java.util.WeakHashMap

/**
 * Glass look for the lockscreen clock, applied to whatever clock style is configured (the preconfigured styles
 * and colours from Wallpaper & style), on the lockscreen and in the Wallpaper & style previews.
 *
 * A render effect with a small AGSL shader is put on the whole clock face view. The shader is fed the face's own
 * rendered pixels, so it works for any clock face however it draws (digits, hands, custom views), and it keeps
 * the colour picked in Wallpaper & style because that colour is already in those pixels. From the pixel shapes it
 * builds the glass: a translucent body, a bright rim on the edges facing the light, a darker rim on the far
 * edges, and a soft shadow. Plain transparency makes light digits vanish on a bright wallpaper; the rim and
 * shadow keep the shapes readable on any background. Tint, Rim and Shadow on the clock page drive it.
 *
 * Clocks are found by every route that exists, so no single class has to be present on a given build:
 *  - every method of the clock registry and the clock providers that returns a clock controller (found by return
 *    type, because R8 renames and removes the methods themselves), which covers all faces and the previews;
 *  - `ClockEventController.setClock`, the lockscreen's own clock controller;
 *  - the digit views' own `onDraw`, a last resort for Flex-style digit views.
 * The effect is removed again while the screen is dozing, so the always-on display keeps the stock clock.
 */
object LockscreenClockColor {

    private const val CLOCK_VIEW = "${SystemUiModule.PACKAGE}.customization.clocks.view.DigitalClockTextView"
    private const val CLOCK_REGISTRY = "${SystemUiModule.PACKAGE}.shared.clocks.ClockRegistry"
    private const val CLOCK_PROVIDER = "${SystemUiModule.PACKAGE}.shared.clocks.DefaultClockProvider"
    private const val CLOCK_EVENTS = "com.android.keyguard.ClockEventController"
    private const val CONTROLLER_TYPE = "ClockController"
    private const val GROUP_SUFFIX = "FlexClockViewGroup"
    private val FACE_METHODS = listOf("getSmallClock", "getLargeClock")

    private const val EDGE_PER_HEIGHT = 0.014f
    private const val MIN_EDGE_DP = 1.2f
    private const val MAX_EDGE_DP = 3.2f
    private const val FALLBACK_HEIGHT_DP = 120f
    private const val SHADOW_PER_EDGE = 1.6f
    private const val LIGHT_X = -0.55f
    private const val LIGHT_Y = -0.83f
    private const val MAX_STYLE = 2f
    private const val DOZE_EPSILON = 0.001f
    private const val RECHECK_MS = 700L
    private const val MAX_CENSUS = 12
    private const val MAX_LOGS = 12

    private const val SHADER = """
uniform shader content;
uniform float edge;
uniform float shadowDy;
uniform float opacity;
uniform float2 light;
uniform float rim;
uniform float shadow;

half4 main(float2 p) {
    half4 c = content.eval(p);
    float a = c.a;

    float aL = content.eval(p - float2(edge, 0.0)).a;
    float aR = content.eval(p + float2(edge, 0.0)).a;
    float aU = content.eval(p - float2(0.0, edge)).a;
    float aD = content.eval(p + float2(0.0, edge)).a;
    float2 grad = float2(aR - aL, aD - aU);
    float gl = length(grad);
    float2 outward = gl > 0.001 ? -grad / gl : float2(0.0);
    float facing = dot(outward, light);
    float band = a * clamp(gl * 1.6, 0.0, 1.0);

    float3 src = float3(c.rgb) / max(a, 0.001);
    float3 tint = mix(src, float3(1.0), 0.45);
    float fill = a * opacity;
    float3 rgb = tint * fill;
    float alpha = fill;

    float lit = band * clamp(facing, 0.0, 1.0);
    float dark = band * clamp(-facing, 0.0, 1.0);
    rgb *= (1.0 - 0.45 * dark * rim);
    rgb += float3(lit * 0.9 * rim);
    alpha = clamp(alpha + lit * 0.9 * rim, 0.0, 1.0);

    float sh = content.eval(p - float2(0.0, shadowDy)).a
             + content.eval(p - float2(0.0, shadowDy * 1.7)).a
             + content.eval(p - float2(edge, shadowDy * 1.2)).a;
    sh = sh / 3.0 * (1.0 - a) * 0.38 * shadow;

    float outA = alpha + sh * (1.0 - alpha);
    return half4(half3(clamp(rgb, 0.0, 1.0)), half(clamp(outA, 0.0, 1.0)));
}
"""

    // View -> whether our effect is currently on it. Weak, so views that go away are forgotten.
    private val managed = WeakHashMap<View, Boolean>()
    private val digitRoots = WeakHashMap<View, View>()
    private val heights = WeakHashMap<View, Int>()
    private val censusSeen = HashSet<String>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var logs = 0

    fun install(): Int {
        val clockClass = HookEnv.findClass(CLOCK_VIEW)
        val factories = listOf(CLOCK_REGISTRY, CLOCK_PROVIDER).mapNotNull { HookEnv.findClass(it) }
        val events = HookEnv.findClass(CLOCK_EVENTS)
        // Every other app has no clock at all, so hook nothing there.
        if (clockClass == null && factories.isEmpty() && events == null) return 0
        var hooks = 0

        hooks += factories.sumOf { hookControllerFactories(it) }

        hooks += events.hookAllAfter("setClock") { chain, _ ->
            val clock = chain.args.getOrNull(0) ?: return@hookAllAfter
            Guard.run("LockscreenClockColor.setClock", Unit) { watchClock(clock) }
        }

        hooks += clockClass.hookAllBefore("onDraw") { chain ->
            val digit = chain.thisObject as? View ?: return@hookAllBefore
            val root = digitRoots.getOrPut(digit) { clockRoot(digit) }
            if (!managed.containsKey(root)) Guard.run("LockscreenClockColor.onDraw", Unit) { watch(root) }
        }

        hooks += installCensus()
        DozeTracker.addAmountListener(::onDozeChanged)
        HookReporter.log("LockscreenClockColor installed, hooks=$hooks")
        return hooks
    }

    /** Re-applies the effect to every clock so a toggle, tint, rim or shadow change shows immediately. */
    fun refresh() {
        mainHandler.post { managed.keys.toList().forEach { update(it, force = true) } }
    }

    private fun onDozeChanged() {
        mainHandler.post { managed.keys.toList().forEach { update(it, force = false) } }
    }

    // Any method that hands back a clock controller creates a clock, whatever R8 called it.
    private fun hookControllerFactories(type: Class<*>): Int = Guard.run("LockscreenClockColor.factories", 0) {
        type.declaredMethods
            .filter { !it.isSynthetic && !it.isBridge && it.returnType.name.endsWith(CONTROLLER_TYPE) }
            .count { method ->
                method.intercept { chain ->
                    val result = chain.proceed()
                    if (result != null) Guard.run("LockscreenClockColor.factory", Unit) { watchClock(result) }
                    result
                } != null
            }
    }

    // The face views may be created a moment after the controller, so look again shortly afterwards.
    private fun watchClock(clock: Any) {
        watchFaces(clock)
        mainHandler.postDelayed({ Guard.run("LockscreenClockColor.recheck", Unit) { watchFaces(clock) } }, RECHECK_MS)
    }

    private fun watchFaces(clock: Any) {
        FACE_METHODS.forEach { method ->
            val face = clock.call(method) ?: return@forEach
            (face.call("getView") as? View)?.let(::watch)
        }
    }

    // The large clock draws its digits by hand inside a group view, so the effect belongs on that group.
    private fun clockRoot(digit: View): View {
        val parent = digit.parent as? View
        return if (parent != null && parent.javaClass.name.endsWith(GROUP_SUFFIX)) parent else digit
    }

    private fun watch(view: View) {
        if (managed.containsKey(view)) return
        managed[view] = false
        view.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            // The rim and shadow widths follow the clock's size, so a new size needs a new effect.
            if (managed[v] == true && heights.put(v, v.height) != v.height) mainHandler.post { update(v, force = true) }
        }
        if (logs++ < MAX_LOGS) HookReporter.log("LockscreenClockColor watching ${view.javaClass.name} ${view.width}x${view.height}")
        mainHandler.post { update(view, force = true) }
    }

    private fun update(view: View, force: Boolean) {
        val want = GlassConfig.lockscreenClockColorActive && DozeTracker.dozeAmount <= DOZE_EPSILON
        val on = managed[view] == true
        if (want) {
            if (on && !force) return
            Guard.run("LockscreenClockColor.apply", Unit) { view.setRenderEffect(effectFor(view)) }
            managed[view] = true
        } else if (on) {
            view.setRenderEffect(null)
            managed[view] = false
        }
    }

    private fun effectFor(view: View): RenderEffect {
        val density = view.resources.displayMetrics.density
        val height = if (view.height > 0) view.height.toFloat() else FALLBACK_HEIGHT_DP * density
        val edge = (height * EDGE_PER_HEIGHT).coerceIn(MIN_EDGE_DP * density, MAX_EDGE_DP * density)
        val style = GlassConfig.surface(PrefKeys.LOCKSCREEN_CLOCK).style
        val shader = RuntimeShader(SHADER).apply {
            setFloatUniform("edge", edge)
            setFloatUniform("shadowDy", edge * SHADOW_PER_EDGE)
            setFloatUniform("opacity", GlassConfig.lockscreenClockTint.coerceIn(0f, 1f))
            setFloatUniform("light", LIGHT_X, LIGHT_Y)
            setFloatUniform("rim", style.rim.coerceIn(0f, MAX_STYLE))
            setFloatUniform("shadow", style.shadow.coerceIn(0f, MAX_STYLE))
        }
        return RenderEffect.createRuntimeShaderEffect(shader, "content")
    }

    // Writes the clock-looking view classes it sees to the report, so a clock that isn't affected can be identified.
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
