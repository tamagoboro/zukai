package com.tamagoboro.zukai

import android.app.Application
import com.google.android.material.color.DynamicColors

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReport.install(this)
        try {
            DynamicColors.applyToActivitiesIfAvailable(this)
        } catch (e: Exception) {
            CrashReport.save(this, "テーマの設定", e)
        }
    }
}
