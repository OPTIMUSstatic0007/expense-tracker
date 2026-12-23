package com.aditya.houseledger.android.platform

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import com.aditya.houseledger.android.MainActivity
import com.aditya.houseledger.android.R
import com.aditya.houseledger.android.work.RecurringActionReceiver
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.entities.RecurringRuleEntity
import com.aditya.houseledger.money.formatInr
import com.aditya.houseledger.platform.Notifier

/** System notifications. Without the permission Android drops them, and the app's own screens still show everything. */
class AndroidNotifier(context: Context) : Notifier {
    private val context = context.applicationContext
    private val manager = context.getSystemService(NotificationManager::class.java)
    private var permission: ActivityResultLauncher<String>? = null

    /** Call from the activity's onCreate; the registration ends with that activity. */
    fun attach(activity: ComponentActivity) {
        permission = activity.activityResultRegistry.register("houseledger.notifications", activity, ActivityResultContracts.RequestPermission()) { }
    }

    override fun askPermission() {
        if (Build.VERSION.SDK_INT < 33) return
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        try {
            permission?.launch(Manifest.permission.POST_NOTIFICATIONS)
        } catch (e: IllegalStateException) {
            // The activity is gone; the next save asks again.
        }
    }

    override fun recurringDue(rule: RecurringRuleEntity, period: String) {
        val name = rule.payee.ifBlank { rule.note }.ifBlank {
            when (rule.kind) {
                EntryKind.INCOME -> "Recurring income"
                EntryKind.TRANSFER -> "Recurring transfer"
                else -> "Recurring expense"
            }
        }
        val tag = "${rule.id}:$period"
        val notification = builder(RECURRING, "Recurring entries", "$name, ${formatInr(rule.amountPaise)}", "Due now. Add it to your entries?")
            .addAction(action("Add", RecurringActionReceiver.ADD, rule.id, period))
            .addAction(action("Skip", RecurringActionReceiver.SKIP, rule.id, period))
            .build()
        manager.notify(tag, RECURRING_ID, notification)
    }

    fun cancelRecurring(ruleId: String, period: String) = manager.cancel("$ruleId:$period", RECURRING_ID)

    override fun budgetThreshold(category: String, percent: Int, spentPaise: Long, limitPaise: Long) {
        val title = if (percent >= 100) "$category budget is used up" else "$category budget is $percent% used"
        manager.notify("$category:$percent", BUDGET_ID, builder(BUDGETS, "Budgets", title, "${formatInr(spentPaise)} of ${formatInr(limitPaise)} spent this month").build())
    }

    private fun builder(channel: String, channelName: String, title: String, text: String): Notification.Builder {
        manager.createNotificationChannel(NotificationChannel(channel, channelName, NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_notification).setContentTitle(title).setContentText(text)
            .setContentIntent(open).setAutoCancel(true)
    }

    private fun action(label: String, action: String, ruleId: String, period: String): Notification.Action {
        // The data URI makes each rule and period its own PendingIntent; extras alone would be shared.
        val intent = Intent(context, RecurringActionReceiver::class.java).setAction(action)
            .setData(android.net.Uri.fromParts("recurring", "$ruleId:$period", null))
            .putExtra(RecurringActionReceiver.RULE, ruleId).putExtra(RecurringActionReceiver.PERIOD, period)
        return Notification.Action.Builder(null, label, PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)).build()
    }

    private companion object {
        const val RECURRING = "recurring"
        const val BUDGETS = "budgets"
        const val RECURRING_ID = 41
        const val BUDGET_ID = 42
    }
}
