package com.aditya.houseledger.data

import androidx.room.TypeConverter

enum class EntryKind { EXPENSE, INCOME, TRANSFER, ADJUSTMENT }
enum class WalletKind { CASH, BANK, UPI, CARD, OTHER }
enum class CategoryKind { EXPENSE, INCOME, BOTH }
enum class MemberRole { OWNER, MEMBER }
enum class HistoryReason { EDIT, DELETE, UNDELETE, REMOTE_OVERWRITE, RESTORE, LEGACY_IMPORT, IMPORT_CLASH }
enum class RecurringFrequency { MONTHLY, WEEKLY }
enum class RecurringMode { AUTO, ASK }

/** Enums are stored by [Enum.name], so reordering or adding values never corrupts existing rows. */
class Converters {
    @TypeConverter fun entryKindToString(v: EntryKind): String = v.name
    @TypeConverter fun stringToEntryKind(s: String): EntryKind = EntryKind.valueOf(s)
    @TypeConverter fun walletKindToString(v: WalletKind): String = v.name
    @TypeConverter fun stringToWalletKind(s: String): WalletKind = WalletKind.valueOf(s)
    @TypeConverter fun categoryKindToString(v: CategoryKind): String = v.name
    @TypeConverter fun stringToCategoryKind(s: String): CategoryKind = CategoryKind.valueOf(s)
    @TypeConverter fun memberRoleToString(v: MemberRole): String = v.name
    @TypeConverter fun stringToMemberRole(s: String): MemberRole = MemberRole.valueOf(s)
    @TypeConverter fun historyReasonToString(v: HistoryReason): String = v.name
    @TypeConverter fun stringToHistoryReason(s: String): HistoryReason = HistoryReason.valueOf(s)
    @TypeConverter fun recurringFrequencyToString(v: RecurringFrequency): String = v.name
    @TypeConverter fun stringToRecurringFrequency(s: String): RecurringFrequency = RecurringFrequency.valueOf(s)
    @TypeConverter fun recurringModeToString(v: RecurringMode): String = v.name
    @TypeConverter fun stringToRecurringMode(s: String): RecurringMode = RecurringMode.valueOf(s)
}
