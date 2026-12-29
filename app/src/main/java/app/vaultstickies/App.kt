package app.vaultstickies

import android.app.Application
import android.content.res.Configuration
import android.os.Build
import app.vaultstickies.remind.Reminders
import app.vaultstickies.sync.CloudSync
import app.vaultstickies.ui.AppTheme
import app.vaultstickies.widget.Widgets

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        AppTheme.load(this)
        CloudSync.init(this)
        Reminders.init(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Before Android 12 a widget doesn't switch to dark by itself.
        if (Build.VERSION.SDK_INT < 31) Widgets.refreshSoon(this)
    }
}
