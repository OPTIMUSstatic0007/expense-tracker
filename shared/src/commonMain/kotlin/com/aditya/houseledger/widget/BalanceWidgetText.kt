package com.aditya.houseledger.widget

import com.aditya.houseledger.money.formatInr
import com.aditya.houseledger.ui.APP_NAME

/** The words on the home-screen widget. */
data class BalanceWidgetText(val label: String, val balance: String, val detail: String) {
    companion object {
        val SIGNED_OUT = BalanceWidgetText(APP_NAME, "Sign in", "Open the app to sign in")

        /** With the app lock on, the home screen must not show the amount either. */
        fun of(balancePaise: Long, hidden: Boolean, time: String) =
            BalanceWidgetText("Total balance", if (hidden) "₹ ••••" else formatInr(balancePaise), "Updated $time")
    }
}
