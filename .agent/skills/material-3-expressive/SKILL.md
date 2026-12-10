---
name: material-3-expressive
description: Material 3 Expressive (M3E) design system rules for Android Views (MDC 1.14+) and Compose. Apply for all UI, theme, shape, typography, list, button, and motion updates in this repository.
---

# Material 3 Expressive Design Rules (MDC-Android 1.14+)

## 1. Theme Foundation
- Always inherit from `Theme.Material3Expressive.DynamicColors.DayNight.NoActionBar` (and `Theme.Material3Expressive.DynamicColors.Dark.NoActionBar` for immersive media viewers).
- Use Material You Dynamic Color tonal surface hierarchy (`colorSurface`, `colorSurfaceContainerLowest` through `colorSurfaceContainerHighest`, `colorSecondaryContainer`) instead of flat hardcoded grays.

## 2. Expressive Shapes & Segmented Lists
- Use expressive rounded shapes (`14dp` small, `20dp` medium, `28dp` large/sheets/bars) and shape morphing on state changes (e.g., pressed/selected items morph corner radius).
- Use **M3 Expressive Segmented Lists**: list rows sit in `colorSurfaceContainerLow` / `colorSurfaceContainer` tonal containers with `12dp` horizontal inset, `2dp` vertical gap, `24dp` outer corners (first/last items), and `8dp` inner corners.
- Leading icons sit inside expressive tonal squircles (`14dp` corners, `colorSecondaryContainer` tint) for rapid scannability.

## 3. Emphasized Typography
- Use bold/emphasized display and title weights (`TextAppearance.Material3Expressive.*` / semibold headings) for top app bar titles, sheet headers, and primary labels, paired with restrained `onSurfaceVariant` metadata.

## 4. Floating Chrome & FAB Ergonomics
- Floating bottom navigation bars / toolbars sit above gesture navigation insets with `28dp` pill corners and subtle frosted translucency.
- Primary FAB / SpeedDial MUST ALWAYS sit cleanly above any floating bottom navigation bar (`bottomNav.height + bottomMargin + 16dp` clearance) with zero overlap, and scrollable lists must add matching bottom padding.

## 5. Physics-Based Spring Motion
- Use **Spatial Springs** (`SpringForce.DAMPING_RATIO_LOW_BOUNCY`, `STIFFNESS_MEDIUM`) for position, scale, and bounce feedback on interactive controls.
- Use **Effects Springs** (critically damped, zero bounce) for opacity and color transitions.
- Always respect Android **Remove animations** (`MotionHelper.isReducedMotionEnabled`), falling back to instant cuts or `<= 120 ms` fades.
