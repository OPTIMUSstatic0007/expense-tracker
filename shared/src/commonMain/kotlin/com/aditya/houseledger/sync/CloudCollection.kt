package com.aditya.houseledger.sync

/** The synced subcollections of `households/{hid}`; [path] is the Firestore collection name. */
enum class CloudCollection(val path: String) {
    ENTRIES("entries"),
    WALLETS("wallets"),
    CATEGORIES("categories"),
    TAGS("tags"),
    BUDGETS("budgets"),
    RECURRING("recurring"),
}
