package com.aditya.houseledger.android

import android.content.Context
import android.content.Intent
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aditya.houseledger.android.widget.BalanceWidgetUpdater
import com.aditya.houseledger.platform.ExternalActions
import com.aditya.houseledger.widget.BalanceWidgetText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class ExternalEntryPointsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val actions get() = GlobalContext.get().get<ExternalActions>()

    @Test
    fun addActionIsRequestedOnceAndNotAgainOnRotation() {
        ActivityScenario.launch<MainActivity>(MainActivity.addEntryIntent(context)).use { activity ->
            assertTrue(actions.addEntry.value)
            actions.addEntryOpened()
            activity.recreate()
            assertFalse(actions.addEntry.value)
        }
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { assertFalse(actions.addEntry.value) }
    }

    @Test
    fun shortcutAndTileOpenTheApp() {
        assertEquals(MainActivity::class.java.name, context.packageManager.resolveActivity(MainActivity.addEntryIntent(context), 0)!!.activityInfo.name)
        val shortcut = context.getSystemService(android.content.pm.ShortcutManager::class.java).manifestShortcuts.single()
        assertEquals(MainActivity.ACTION_ADD_ENTRY, shortcut.intent!!.action)
    }

    @Test
    fun widgetShowsBalanceAndMasksWhenLocked() {
        fun balance(hidden: Boolean): String {
            var text = ""
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val view = BalanceWidgetUpdater.views(context, BalanceWidgetText.of(44_583_00, hidden, "8:15 pm")).apply(context, FrameLayout(context))
                text = view.findViewById<TextView>(R.id.widget_balance).text.toString()
            }
            return text
        }
        assertEquals("₹44,583", balance(hidden = false))
        assertEquals("₹ ••••", balance(hidden = true))
    }
}
