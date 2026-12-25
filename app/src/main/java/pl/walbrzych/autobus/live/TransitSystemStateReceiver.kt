package pl.ruby.lubiechowlabs.autobus.live

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import pl.ruby.lubiechowlabs.autobus.widget.DepartureWidgetProvider
import pl.ruby.lubiechowlabs.autobus.widget.DeparturesWidgetProvider
import pl.ruby.lubiechowlabs.autobus.widget.FavoriteDeparturesWidgetProvider
import pl.ruby.lubiechowlabs.autobus.widget.LineDeparturesWidgetProvider

/** Rebuilds local update schedules after reboot, a clock change or an app update. */
class TransitSystemStateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_DATE_CHANGED -> Unit
            else -> return
        }
        DepartureWidgetProvider.requestRefresh(context)
        DeparturesWidgetProvider.requestRefresh(context)
        LineDeparturesWidgetProvider.requestRefresh(context)
        FavoriteDeparturesWidgetProvider.requestRefresh(context)
        DepartureLiveUpdateManager.restore(context)
    }
}
