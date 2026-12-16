package com.example.jobwidget

import android.app.Application
import com.example.jobwidget.data.AppPreferences

class JobWidgetApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppPreferences.applySavedTheme(this)
    }
}
