package com.example.jobwidget.ui

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

object EdgeToEdgeUtils {

    @Suppress("DEPRECATION")
    fun setup(
        activity: Activity,
        topBar: View,
        bottomView: View? = null,
        floatingMarginView: View? = null
    ) {
        val window = activity.window
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        val nightMode = (activity.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !nightMode
            isAppearanceLightNavigationBars = !nightMode
        }

        val topBaseLeft = topBar.paddingLeft
        val topBaseTop = topBar.paddingTop
        val topBaseRight = topBar.paddingRight
        val topBaseBottom = topBar.paddingBottom

        val bottomBaseLeft = bottomView?.paddingLeft ?: 0
        val bottomBaseTop = bottomView?.paddingTop ?: 0
        val bottomBaseRight = bottomView?.paddingRight ?: 0
        val bottomBaseBottom = bottomView?.paddingBottom ?: 0

        val fabBaseBottomMargin =
            (floatingMarginView?.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0

        val contentView = activity.findViewById<View>(android.R.id.content) ?: window.decorView

        ViewCompat.setOnApplyWindowInsetsListener(contentView) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )

            topBar.setPadding(
                topBaseLeft + bars.left,
                topBaseTop + bars.top,
                topBaseRight + bars.right,
                topBaseBottom
            )

            if (bottomView != null) {
                val sameRoot = bottomView === topBar.parent
                bottomView.setPadding(
                    if (sameRoot) bottomBaseLeft else bottomBaseLeft + bars.left,
                    bottomBaseTop,
                    if (sameRoot) bottomBaseRight else bottomBaseRight + bars.right,
                    bottomBaseBottom + bars.bottom
                )
            }

            if (floatingMarginView != null) {
                val lp = floatingMarginView.layoutParams as? ViewGroup.MarginLayoutParams
                if (lp != null) {
                    lp.bottomMargin = fabBaseBottomMargin + bars.bottom
                    floatingMarginView.layoutParams = lp
                }
            }

            insets
        }
        ViewCompat.requestApplyInsets(contentView)
    }
}
