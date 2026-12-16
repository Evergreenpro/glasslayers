package com.evergreenpro.glasslayers.xposed.systemui

import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View
import com.evergreenpro.glasslayers.data.source.PrefKeys
import com.evergreenpro.glasslayers.xposed.hook.Guard
import com.evergreenpro.glasslayers.xposed.hook.HookEnv
import com.evergreenpro.glasslayers.xposed.hook.field
import com.evergreenpro.glasslayers.xposed.hook.intercept
import com.evergreenpro.glasslayers.xposed.report.HookReporter
import java.util.WeakHashMap

/**
 * Glass for the system biometric prompt, the fingerprint / face sheet that apps like banking apps and the Play
 * Store open through `BiometricPrompt` (it is drawn by SystemUI, not by those apps).
 *
 * `AuthContainerView` owns a plain `panel` view that is the card behind the icon, title and buttons. That card gets
 * live glass tinted with its own surface colour, and its stock fill is faded out so the glass shows instead.
 * The title, icon and buttons are separate views and keep their stock look.
 */
object BiometricPromptGlass {

    private const val CONTAINER = "${SystemUiModule.PACKAGE}.biometrics.AuthContainerView"
    private const val PANEL_FIELD = "mPanelView"
    private const val FALLBACK_RADIUS_DP = 28f

    // One carrier per panel: the underlay rewrites its alpha, and it also carries the glass shape.
    private val carriers = WeakHashMap<View, GradientDrawable>()
    private val outline = Outline()

    fun install(): Int {
        val hooks = HookEnv.findClass(CONTAINER)
            ?.declaredConstructors
            ?.count { constructor ->
                constructor.intercept { chain ->
                    val result = chain.proceed()
                    val panel = chain.thisObject.field(PANEL_FIELD) as? View
                    if (panel != null) Guard.run("BiometricPromptGlass.attach", Unit) { attach(panel) }
                    result
                } != null
            }
            ?: 0
        HookReporter.log("BiometricPromptGlass installed, hooks=$hooks")
        return hooks
    }

    private fun attach(panel: View) {
        if (ViewGlassUnderlay.isAttached(panel)) return
        ViewGlassUnderlay.attach(
            panel,
            PrefKeys.BIOMETRIC_PROMPT,
            { GlassConfig.biometricPromptActive },
            { GlassConfig.biometricPromptTint },
            tintInGlass = true,
            source = ::carrier,
            contentAlpha = { 0f }
        )
    }

    private fun carrier(panel: View): Drawable {
        val drawable = carriers.getOrPut(panel) { GradientDrawable().apply { setColor(surfaceColor(panel)) } }
        val radius = cornerRadius(panel)
        if (drawable.cornerRadius != radius) drawable.cornerRadius = radius
        return drawable
    }

    // The card's own surface colour, so light and dark themes both come out right.
    private fun surfaceColor(panel: View): Int {
        when (val background = panel.background) {
            is ColorDrawable -> return background.color or OPAQUE
            is GradientDrawable -> background.color?.defaultColor?.let { return it or OPAQUE }
        }
        val value = TypedValue()
        if (panel.context.theme.resolveAttribute(android.R.attr.colorBackground, value, true) &&
            value.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT
        ) {
            return value.data or OPAQUE
        }
        return Color.WHITE
    }

    // The card is rounded by an outline provider that only has real bounds after layout, so read it at draw time.
    private fun cornerRadius(panel: View): Float {
        outline.setEmpty()
        panel.outlineProvider?.getOutline(panel, outline)
        return outline.radius.takeIf { it > 0f } ?: (FALLBACK_RADIUS_DP * panel.resources.displayMetrics.density)
    }

    private const val OPAQUE = 0xFF000000.toInt()
}
