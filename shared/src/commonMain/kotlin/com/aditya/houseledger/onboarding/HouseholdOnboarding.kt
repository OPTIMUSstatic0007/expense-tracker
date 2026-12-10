package com.aditya.houseledger.onboarding

import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.MemberRole
import com.aditya.houseledger.data.entities.SyncStateEntity
import com.aditya.houseledger.household.HouseholdBootstrap
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.sync.CloudCollection
import com.aditya.houseledger.sync.CloudStore
import com.aditya.houseledger.sync.RemoteHousehold
import com.aditya.houseledger.sync.RemoteMember
import com.aditya.houseledger.sync.UserProfile

sealed interface OnboardingResult {
    val hid: String

    /** This device already had a household. */
    data class Existing(override val hid: String) : OnboardingResult

    /** The cloud already had the user's household (a reinstall or a new phone); its data arrives on the next sync. */
    data class Adopted(override val hid: String) : OnboardingResult

    /** A brand new household, now registered in the cloud; its defaults push on the next sync. */
    data class Created(override val hid: String) : OnboardingResult
}

private const val OWNER_COLOUR = 0xFF1E88E5L

/** Decides on sign-in whether to keep the local household, adopt the user's cloud household, or create one. */
class HouseholdOnboarding(
    private val db: HouseLedgerDatabase,
    private val cloud: CloudStore,
    private val bootstrap: HouseholdBootstrap,
    private val clock: Clock,
) {
    suspend fun resolve(user: SignedInUser): OnboardingResult {
        db.householdDao().firstId()?.let { return OnboardingResult.Existing(it) }

        val remote = cloud.readUserProfile(user.uid)?.householdId?.let { cloud.readHousehold(it) }
        if (remote != null && remote.members.any { it.uid == user.uid }) {
            bootstrap.adopt(remote)
            // Pull everything from scratch; stale cursors from an earlier install must not hide documents.
            CloudCollection.entries.forEach { db.syncStateDao().upsert(SyncStateEntity("sync.cursor.${it.path}", "0")) }
            return OnboardingResult.Adopted(remote.id)
        }

        val hid = bootstrap.ensure(user)
        val now = clock.nowMs()
        val owner = RemoteMember(user.uid, user.displayName, OWNER_COLOUR, MemberRole.OWNER, now)
        cloud.createHousehold(RemoteHousehold(hid, "${user.displayName}'s home", user.uid, listOf(owner), now))
        cloud.writeUserProfile(UserProfile(user.uid, user.displayName, hid, now))
        return OnboardingResult.Created(hid)
    }
}
