package com.aditya.houseledger.android.cloud

import com.aditya.houseledger.legacy.LegacyTransaction
import com.aditya.houseledger.sync.CloudCollection
import com.aditya.houseledger.sync.Invite
import com.aditya.houseledger.sync.RemoteMember
import com.aditya.houseledger.sync.CloudStore
import com.aditya.houseledger.sync.PushOutcome
import com.aditya.houseledger.sync.RemoteDoc
import com.aditya.houseledger.sync.RemoteHousehold
import com.aditya.houseledger.sync.UserProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject

/** Stand-in until the Firestore-backed store exists. Every call fails loudly. */
class UnconfiguredCloudStore : CloudStore {
    private fun fail(): Nothing = throw IllegalStateException("cloud not configured yet")

    override suspend fun push(
        hid: String, collection: CloudCollection, id: String, fields: JsonObject, remoteWins: (RemoteDoc) -> Boolean,
    ): PushOutcome = fail()

    override suspend fun pullSince(hid: String, collection: CloudCollection, sinceMs: Long): List<RemoteDoc> = fail()
    override fun changes(hid: String): Flow<Unit> = fail()
    override suspend fun readHousehold(hid: String): RemoteHousehold? = fail()
    override suspend fun createHousehold(h: RemoteHousehold) = fail()
    override suspend fun readUserProfile(uid: String): UserProfile? = fail()
    override suspend fun writeUserProfile(p: UserProfile) = fail()
    override suspend fun countLive(hid: String, collection: CloudCollection): Long = fail()
    override suspend fun createInvite(invite: Invite): Boolean = fail()
    override suspend fun readInvite(code: String): Invite? = fail()
    override suspend fun deleteInvite(code: String) = fail()
    override suspend fun joinHousehold(hid: String, code: String, me: RemoteMember) = fail()
    override suspend fun removeMember(hid: String, uid: String) = fail()
    override suspend fun renameHousehold(hid: String, name: String) = fail()
    override suspend fun readLegacyTransactions(uid: String): List<LegacyTransaction> = fail()
}
