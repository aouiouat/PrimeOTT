package com.primeott.app.presentation.common

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * KeyboardInsetsHelper — حل موحّد ودقيق لمشكلة تداخل لوحة المفاتيح (IME) مع حقول الإدخال
 * في جميع شاشات التطبيق والنوافذ السفلية (BottomSheetDialog) على أندرويد 7–15 بدون Double-Padding.
 */
object KeyboardInsetsHelper {

    /**
     * Listens to WindowInsetsCompat.Type.ime() on [targetView], applies safe non-double-counted
     * bottom padding when [applySafeBottomPadding] is true, and notifies [onImeChanged].
     */
    fun attachImeListener(
        targetView: View,
        applySafeBottomPadding: Boolean = true,
        onImeChanged: ((imeVisible: Boolean, imeHeightPx: Int) -> Unit)? = null
    ) {
        val basePaddingLeft = targetView.paddingLeft
        val basePaddingTop = targetView.paddingTop
        val basePaddingRight = targetView.paddingRight
        val basePaddingBottom = targetView.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(targetView) { v, insets ->
            val imeInsets = insets.getInsets(WindowInsetsCompat.Type.ime())
            val sysInsets = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime()) || imeInsets.bottom > sysInsets.bottom + 80
            val effectiveImeBottom = (imeInsets.bottom - sysInsets.bottom).coerceAtLeast(0)

            if (applySafeBottomPadding) {
                val neededExtraBottom = if (imeVisible && imeInsets.bottom > 0) {
                    computeNonDoubleCountedOverlap(v, imeInsets.bottom, effectiveImeBottom)
                } else {
                    0
                }
                if (v.paddingBottom != basePaddingBottom + neededExtraBottom) {
                    v.setPadding(basePaddingLeft, basePaddingTop, basePaddingRight, basePaddingBottom + neededExtraBottom)
                }
            }

            onImeChanged?.invoke(imeVisible, imeInsets.bottom)
            insets
        }

        if (targetView.isAttachedToWindow) {
            ViewCompat.requestApplyInsets(targetView)
        } else {
            targetView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.removeOnAttachStateChangeListener(this)
                    ViewCompat.requestApplyInsets(v)
                }
                override fun onViewDetachedFromWindow(v: View) {}
            })
        }
    }

    /**
     * Computes exact bottom padding needed so we lift the view above the IME if adjustResize did NOT
     * already shrink the window (e.g. Android 15 edge-to-edge or BottomSheetDialog), while returning
     * 0 when adjustResize already resized the window cleanly (preventing huge double-padding gaps).
     */
    private fun computeNonDoubleCountedOverlap(view: View, rawImeBottom: Int, effectiveImeBottom: Int): Int {
        val root = view.rootView ?: return effectiveImeBottom
        val rootH = root.height
        if (rootH <= 0 || view.height <= 0) return effectiveImeBottom

        val loc = IntArray(2)
        view.getLocationInWindow(loc)
        val viewBottom = loc[1] + view.height
        val visibleAboveIme = rootH - rawImeBottom
        val overlap = (viewBottom - visibleAboveIme).coerceAtLeast(0)

        // If the view's current bottom (ignoring our previous extra padding) is already above visibleAboveIme,
        // adjustResize already handled it cleanly.
        return overlap.coerceAtMost(rawImeBottom)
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

        // Also ensure tapping any EditText keeps it comfortably visible even when IME is already open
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
        val baseLeft = contentRoot.paddingLeft
        val baseTop = contentRoot.paddingTop
        val baseRight = contentRoot.paddingRight
        val baseBottom = contentRoot.paddingBottom
        val density = contentRoot.resources.displayMetrics.density
        val extraClearancePx = (56 * density).toInt()

        ViewCompat.setOnApplyWindowInsetsListener(contentRoot) { v, insets ->
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val sysBottom = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime()) || imeBottom > sysBottom + 80

            val extraBottom = if (imeVisible && imeBottom > 0) {
                computeNonDoubleCountedOverlap(v, imeBottom, (imeBottom - sysBottom).coerceAtLeast(0))
            } else {
                0
            }
            if (v.paddingBottom != baseBottom + extraBottom) {
                v.setPadding(baseLeft, baseTop, baseRight, baseBottom + extraBottom)
            }
            if (imeVisible) {
                v.postDelayed({
                    val focused = v.findFocus()
                    if (focused is EditText) {
                        val rect = Rect(0, 0, focused.width, focused.height + extraClearancePx)
                        focused.requestRectangleOnScreen(rect, false)
                    }
                }, 80L)
            }
            insets
        }
        contentRoot.post { ViewCompat.requestApplyInsets(contentRoot) }
    }
}
