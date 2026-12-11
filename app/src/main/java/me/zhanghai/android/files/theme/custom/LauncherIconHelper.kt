/*
 * Copyright (c) 2026 Filetalino
 */

package me.zhanghai.android.files.theme.custom

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * Dynamically switches the Filetalino launcher icon via activity-aliases to match
 * the user's selected accent color (Settings.THEME_COLOR).
 */
object LauncherIconHelper {
    private val ALIAS_MAP: Map<ThemeColor, String> = mapOf(
        ThemeColor.COLOR_PRIMARY to "me.zhanghai.android.files.launcher.ColorPrimary",
        ThemeColor.MATERIAL_RED to "me.zhanghai.android.files.launcher.MaterialRed",
        ThemeColor.MATERIAL_PINK to "me.zhanghai.android.files.launcher.MaterialPink",
        ThemeColor.MATERIAL_PURPLE to "me.zhanghai.android.files.launcher.MaterialPurple",
        ThemeColor.MATERIAL_DEEP_PURPLE to "me.zhanghai.android.files.launcher.MaterialDeepPurple",
        ThemeColor.MATERIAL_INDIGO to "me.zhanghai.android.files.launcher.MaterialIndigo",
        ThemeColor.MATERIAL_BLUE to "me.zhanghai.android.files.launcher.MaterialBlue",
        ThemeColor.MATERIAL_LIGHT_BLUE to "me.zhanghai.android.files.launcher.MaterialLightBlue",
        ThemeColor.MATERIAL_CYAN to "me.zhanghai.android.files.launcher.MaterialCyan",
        ThemeColor.MATERIAL_TEAL to "me.zhanghai.android.files.launcher.MaterialTeal",
        ThemeColor.MATERIAL_GREEN to "me.zhanghai.android.files.launcher.MaterialGreen",
        ThemeColor.MATERIAL_LIGHT_GREEN to "me.zhanghai.android.files.launcher.MaterialLightGreen",
        ThemeColor.MATERIAL_LIME to "me.zhanghai.android.files.launcher.MaterialLime",
        ThemeColor.MATERIAL_YELLOW to "me.zhanghai.android.files.launcher.MaterialYellow",
        ThemeColor.MATERIAL_AMBER to "me.zhanghai.android.files.launcher.MaterialAmber",
        ThemeColor.MATERIAL_ORANGE to "me.zhanghai.android.files.launcher.MaterialOrange",
        ThemeColor.MATERIAL_DEEP_ORANGE to "me.zhanghai.android.files.launcher.MaterialDeepOrange",
        ThemeColor.MATERIAL_BROWN to "me.zhanghai.android.files.launcher.MaterialBrown",
        ThemeColor.MATERIAL_GREY to "me.zhanghai.android.files.launcher.MaterialGrey",
        ThemeColor.MATERIAL_BLUE_GREY to "me.zhanghai.android.files.launcher.MaterialBlueGrey"
    )

    fun sync(context: Context, themeColor: ThemeColor) {
        try {
            val pm = context.packageManager
            val pkg = context.packageName
            val targetAlias = ALIAS_MAP[themeColor] ?: ALIAS_MAP.getValue(ThemeColor.COLOR_PRIMARY)
            val targetComponent = ComponentName(pkg, targetAlias)

            // Skip work if target is already enabled and all others are disabled.
            val targetState = pm.getComponentEnabledSetting(targetComponent)
            val isTargetDefaultEnabled = themeColor == ThemeColor.COLOR_PRIMARY &&
                targetState == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            val targetAlreadyActive = targetState == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
                isTargetDefaultEnabled
            if (targetAlreadyActive) {
                val anyOtherActive = ALIAS_MAP.values.any { alias ->
                    if (alias == targetAlias) return@any false
                    val state = pm.getComponentEnabledSetting(ComponentName(pkg, alias))
                    state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
                        (alias == ALIAS_MAP[ThemeColor.COLOR_PRIMARY] &&
                            state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
                }
                if (!anyOtherActive) return
            }

            // Enable target alias first so the launcher icon never disappears.
            pm.setComponentEnabledSetting(
                targetComponent,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )

            for (alias in ALIAS_MAP.values) {
                if (alias == targetAlias) continue
                val component = ComponentName(pkg, alias)
                val state = pm.getComponentEnabledSetting(component)
                if (state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
                    pm.setComponentEnabledSetting(
                        component,
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP
                    )
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
