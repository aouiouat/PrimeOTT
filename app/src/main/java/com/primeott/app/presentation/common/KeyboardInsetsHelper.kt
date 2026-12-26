package com.primeott.app.presentation.common

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.EditText
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * KeyboardInsetsHelper — حل موحّد وجذري لمشكلة تداخل لوحة المفاتيح (IME) مع حقول الإدخال
 * في جميع شاشات التطبيق والنوافذ السفلية (BottomSheetDialog) على أندرويد 7–15 بدون Double-Padding.
 *
 * يجمع بين WindowInsetsCompat.Type.ime() و OnGlobalLayoutListener (getWindowVisibleDisplayFrame)
 * لضمان رصد فتح/إغلاق الكيبورد بنسبة 100% على كل إصدارات أندرويد وواجهات الشركات (MIUI / OneUI / ColorOS).
 */
object KeyboardInsetsHelper {

    data class ImeState(
        val visible: Boolean,
        val imeHeightPx: Int,
        val visibleHeightPx: Int,
        val visibleBottomPx: Int
    )

    /**
     * Dual-signal IME observer (WindowInsets + GlobalLayout visible-frame fallback).
     * Automatically cleans up its OnGlobalLayoutListener when [observeView] detaches.
     */
    fun attachRobustImeObserver(
        observeView: View,
        paddingTarget: View? = observeView,
        applySafeBottomPadding: Boolean = true,
        onImeStateChanged: ((ImeState) -> Unit)? = null
    ) {
        val basePaddingLeft = paddingTarget?.paddingLeft ?: 0
        val basePaddingTop = paddingTarget?.paddingTop ?: 0
        val basePaddingRight = paddingTarget?.paddingRight ?: 0
        val basePaddingBottom = paddingTarget?.paddingBottom ?: 0

        var lastInsetImeBottom = 0
        var lastInsetSysBottom = 0
        var lastInsetVisible = false
        var lastEmittedVisible: Boolean? = null
        var lastEmittedVisibleHeight = -1
        var lastEmittedImeHeight = -1

        val visibleRect = Rect()
        val loc = IntArray(2)

        fun evaluateAndDispatch() {
            val root = observeView.rootView ?: return
            val rootH = root.height
            if (rootH <= 0) return

            observeView.getWindowVisibleDisplayFrame(visibleRect)
            val frameHiddenBottom = (rootH - visibleRect.bottom).coerceAtLeast(0)
            val thresholdPx = (rootH * 0.13f).toInt().coerceAtLeast((110 * observeView.resources.displayMetrics.density).toInt())

            val frameImeVisible = frameHiddenBottom > thresholdPx
            val imeVisible = lastInsetVisible || frameImeVisible
            val imeHeightPx = if (imeVisible) {
                maxOf(lastInsetImeBottom, (frameHiddenBottom - lastInsetSysBottom).coerceAtLeast(0))
            } else {
                0
            }

            if (applySafeBottomPadding && paddingTarget != null && paddingTarget.visibility == View.VISIBLE) {
                val neededExtraBottom = if (imeVisible && imeHeightPx > 0) {
                    computeExactOverlap(paddingTarget, visibleRect.bottom, rootH, lastInsetImeBottom, imeHeightPx, loc)
                } else {
                    0
                }
                if (paddingTarget.paddingBottom != basePaddingBottom + neededExtraBottom) {
                    paddingTarget.setPadding(
                        basePaddingLeft,
                        basePaddingTop,
                        basePaddingRight,
                        basePaddingBottom + neededExtraBottom
                    )
                }
            } else if (applySafeBottomPadding && paddingTarget != null && !imeVisible) {
                if (paddingTarget.paddingBottom != basePaddingBottom) {
                    paddingTarget.setPadding(basePaddingLeft, basePaddingTop, basePaddingRight, basePaddingBottom)
                }
            }

            val visH = visibleRect.height().coerceAtLeast(0)
            if (lastEmittedVisible != imeVisible ||
                kotlin.math.abs(lastEmittedVisibleHeight - visH) > 8 ||
                kotlin.math.abs(lastEmittedImeHeight - imeHeightPx) > 8
            ) {
                lastEmittedVisible = imeVisible
                lastEmittedVisibleHeight = visH
                lastEmittedImeHeight = imeHeightPx
                onImeStateChanged?.invoke(
                    ImeState(
                        visible = imeVisible,
                        imeHeightPx = imeHeightPx,
                        visibleHeightPx = visH,
                        visibleBottomPx = visibleRect.bottom
                    )
                )
            }
        }

        ViewCompat.setOnApplyWindowInsetsListener(observeView) { _, insets ->
            val imeInsets = insets.getInsets(WindowInsetsCompat.Type.ime())
            val sysInsets = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            lastInsetImeBottom = imeInsets.bottom
            lastInsetSysBottom = sysInsets.bottom
            lastInsetVisible = insets.isVisible(WindowInsetsCompat.Type.ime()) ||
                imeInsets.bottom > sysInsets.bottom + 80
            evaluateAndDispatch()
            insets
        }

        val globalLayoutListener = ViewTreeObserver.OnGlobalLayoutListener {
            evaluateAndDispatch()
        }

        observeView.viewTreeObserver.addOnGlobalLayoutListener(globalLayoutListener)
        observeView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                ViewCompat.requestApplyInsets(v)
                v.post { evaluateAndDispatch() }
            }

            override fun onViewDetachedFromWindow(v: View) {
                if (v.viewTreeObserver.isAlive) {
                    v.viewTreeObserver.removeOnGlobalLayoutListener(globalLayoutListener)
                }
            }
        })

        if (observeView.isAttachedToWindow) {
            ViewCompat.requestApplyInsets(observeView)
            observeView.post { evaluateAndDispatch() }
        }
    }

    /**
     * Backwards-compatible wrapper used by MainActivity, LoginActivity, RegisterActivity, ProfileSettingsActivity.
     */
    fun attachImeListener(
        targetView: View,
        applySafeBottomPadding: Boolean = true,
        onImeChanged: ((imeVisible: Boolean, imeHeightPx: Int) -> Unit)? = null
    ) {
        attachRobustImeObserver(
            observeView = targetView,
            paddingTarget = if (applySafeBottomPadding) targetView else null,
            applySafeBottomPadding = applySafeBottomPadding
        ) { state ->
            onImeChanged?.invoke(state.visible, state.imeHeightPx)
        }
    }

    /**
     * Computes exact bottom overlap between [view]'s outer bottom edge and the top of the IME.
     * - When adjustResize already resized the window cleanly, outerBottom <= visibleBottom => returns 0 (no double gap).
     * - When the window was NOT shrunk (edge-to-edge Android 15 / BottomSheetDialog / OEM quirks), returns exact overlap.
     */
    private fun computeExactOverlap(
        view: View,
        visibleBottomPx: Int,
        rootH: Int,
        rawImeBottom: Int,
        fallbackImePx: Int,
        locBuf: IntArray
    ): Int {
        if (view.height <= 0) return fallbackImePx
        view.getLocationOnScreen(locBuf)
        val viewOuterBottomOnScreen = locBuf[1] + view.height
        if (visibleBottomPx > 0) {
            val overlap = (viewOuterBottomOnScreen - visibleBottomPx).coerceAtLeast(0)
            val maxBound = maxOf(rawImeBottom, fallbackImePx)
            return overlap.coerceAtMost(maxBound)
        }
        view.getLocationInWindow(locBuf)
        val viewBottomWin = locBuf[1] + view.height
        val visibleAboveIme = rootH - rawImeBottom
        return (viewBottomWin - visibleAboveIme).coerceIn(0, maxOf(rawImeBottom, fallbackImePx))
    }

    /**
     * For scrollable screens (LoginActivity, RegisterActivity, ProfileSettingsActivity):
     * applies safe IME bottom clearance on [scrollContent] and smoothly scrolls any focused
     * EditText + the action button beneath it into view above the keyboard.
     */
    fun attachScrollableImeSupport(scrollContainer: View?, scrollContent: View?) {
        if (scrollContent == null) return
        val density = scrollContent.resources.displayMetrics.density
        val extraClearancePx = (72 * density).toInt()

        attachImeListener(scrollContent, applySafeBottomPadding = true) { imeVisible, _ ->
            if (imeVisible) {
                scrollContent.postDelayed({
                    val focused = scrollContent.findFocus()
                    if (focused is EditText) {
                        val rect = Rect(0, 0, focused.width, focused.height + extraClearancePx)
                        focused.requestRectangleOnScreen(rect, false)
                    }
                }, 90L)
            }
        }

        if (scrollContainer is ViewGroup) {
            scrollContainer.viewTreeObserver.addOnGlobalFocusChangeListener { _, newFocus ->
                if (newFocus is EditText) {
                    newFocus.postDelayed({
                        val rect = Rect(0, 0, newFocus.width, newFocus.height + extraClearancePx)
                        newFocus.requestRectangleOnScreen(rect, false)
                    }, 120L)
                }
            }
        }
    }

    /**
     * Configures any BottomSheetDialog containing EditText fields (FriendsBottomSheet,
     * WatchRoomDialogs, Forgot Password, Edit Profile, Change Password) so the keyboard
     * smoothly lifts the input & submit button above the IME on all Android versions.
     */
    fun configureBottomSheetForKeyboard(sheet: BottomSheetDialog, contentRoot: View) {
        @Suppress("DEPRECATION")
        sheet.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
        )
        val density = contentRoot.resources.displayMetrics.density
        val extraClearancePx = (56 * density).toInt()

        attachRobustImeObserver(
            observeView = contentRoot,
            paddingTarget = contentRoot,
            applySafeBottomPadding = true
        ) { state ->
            if (state.visible) {
                contentRoot.postDelayed({
                    val focused = contentRoot.findFocus()
                    if (focused is EditText) {
                        val rect = Rect(0, 0, focused.width, focused.height + extraClearancePx)
                        focused.requestRectangleOnScreen(rect, false)
                    }
                }, 80L)
            }
        }
    }
}
