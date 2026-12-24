package com.aditya.houseledger.android.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import android.util.Log
import android.widget.RemoteViews
import com.aditya.houseledger.android.MainActivity
import com.aditya.houseledger.android.R
import com.aditya.houseledger.android.work.awaitCurrent
import com.aditya.houseledger.platform.DeviceSettings
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.AuthGateway
import com.aditya.houseledger.session.SessionManager
import com.aditya.houseledger.widget.BalanceWidgetText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import java.util.Date

/** The home-screen widget: total balance and a + button. Android asks for an update every 30 minutes and after a restart. */
class BalanceWidget : AppWidgetProvider(), KoinComponent {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val done = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                withTimeoutOrNull(8_000) { get<BalanceWidgetUpdater>().refresh() } // Android allows a receiver 10 s
            } finally {
                done.finish()
            }
        }
    }
}

/** Keeps the widget in step with the entries, the signed-in account and the app lock. */
class BalanceWidgetUpdater(
    private val context: Context,
    private val sessions: SessionManager,
    private val auth: AuthGateway,
    private val settings: DeviceSettings,
) {
    private val manager = AppWidgetManager.getInstance(context)
    private val component = ComponentName(context, BalanceWidget::class.java)

    suspend fun refresh() = quietly {
        val session = sessions.awaitCurrent(auth)
        if (session != null) draw(session, settings.lockEnabled.first()) else if (auth.user.value == null) show(BalanceWidgetText.SIGNED_OUT)
    }

    @OptIn(FlowPreview::class)
    suspend fun watch() = combine(auth.user, sessions.current, settings.lockEnabled) { user, session, hidden -> Triple(user, session, hidden) }
        .collectLatest { (user, session, hidden) ->
            quietly {
                if (user == null) show(BalanceWidgetText.SIGNED_OUT)
                // Signed in with the account still opening: what the widget shows now stays.
                else if (session != null) {
                    draw(session, hidden)
                    session.ledger.observeChanges().debounce(2_000).collect { draw(session, hidden) }
                }
            }
        }

    private suspend fun draw(session: AccountSession, hidden: Boolean) {
        if (manager.getAppWidgetIds(component).isEmpty()) return
        show(BalanceWidgetText.of(session.ledger.totalBalance(), hidden, DateFormat.getTimeFormat(context).format(Date())))
    }

    private fun show(text: BalanceWidgetText) = manager.updateAppWidget(component, views(context, text))

    private suspend fun quietly(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("BalanceWidget", "Widget not updated", e) // for example the account was closed meanwhile; the next change tries again
        }
    }

    companion object {
        fun views(context: Context, text: BalanceWidgetText) = RemoteViews(context.packageName, R.layout.balance_widget).apply {
            setTextViewText(R.id.widget_label, text.label)
            setTextViewText(R.id.widget_balance, text.balance)
            setTextViewText(R.id.widget_detail, text.detail)
            setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(context, 1, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            setOnClickPendingIntent(R.id.widget_add, MainActivity.addEntryPendingIntent(context))
        }
    }
}
