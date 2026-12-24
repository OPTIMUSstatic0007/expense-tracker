package com.aditya.houseledger.onboarding

import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.MemberRole
import com.aditya.houseledger.data.entities.SyncStateEntity
import com.aditya.houseledger.household.HouseholdBootstrap
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.sync.CloudCollection
import com.aditya.houseledger.sync.CloudError
import com.aditya.houseledger.sync.CloudStore
import com.aditya.houseledger.sync.RemoteHousehold
import com.aditya.houseledger.sync.RemoteMember
import com.aditya.houseledger.sync.UserProfile

sealed interface OnboardingResult {
    val hid: String

    /** This device already had a household (registered in the cloud now, if an earlier run could not finish that). */
    data class Existing(override val hid: String) : OnboardingResult

    /** The cloud already had the user's household (a reinstall or a new phone); its data arrives on the next sync. */
    data class Adopted(override val hid: String) : OnboardingResult

    /** A brand new household, now registered in the cloud; its defaults push on the next sync. */
    data class Created(override val hid: String) : OnboardingResult
}

/**
 * sync_state key whose value is the household id once the household doc and the user's profile (pointing at it) are
 * both confirmed by the server. Until then nothing syncs: see [registeredHouseholdId].
 */
const val HOUSEHOLD_REGISTERED_KEY = "household.registered"

/** Thrown by the sync engine's household lookup while the local household is not registered in the cloud yet. */
class HouseholdNotRegisteredException : IllegalStateException("household not registered in the cloud yet")

/** The local household id, or null while there is none or it is not registered in the cloud yet. */
suspend fun HouseLedgerDatabase.registeredHouseholdId(): String? {
    val hid = householdDao().firstId() ?: return null
    return hid.takeIf { syncStateDao().getByKey(HOUSEHOLD_REGISTERED_KEY)?.value == it }
}

private const val OWNER_COLOUR = 0xFF1E88E5L

/**
 * Decides on sign-in whether to keep the local household, adopt the user's cloud household, or create one.
 *
 * Order for a new household: the local household and its defaults are created first (all-or-nothing), then the cloud
 * household doc, then the user profile, then the [HOUSEHOLD_REGISTERED_KEY] flag. The sync engine refuses to run
 * before the flag is set, so the dirty defaults never push to a household doc that does not exist yet. If any cloud
 * step fails, the next run finds the local household without the flag and repeats the registration; both cloud
 * writes are safe to repeat.
 */
class HouseholdOnboarding(
    private val db: HouseLedgerDatabase,
    private val cloud: CloudStore,
    private val bootstrap: HouseholdBootstrap,
    private val clock: Clock,
) {
    suspend fun resolve(user: SignedInUser): OnboardingResult {
        db.householdDao().firstId()?.let { hid ->
            if (db.registeredHouseholdId() == null) register(hid, user)
            return OnboardingResult.Existing(hid)
        }

        val remote = cloud.readUserProfile(user.uid)?.householdId?.let { hid ->
            // Removed from it while away: start afresh, like someone without a household.
            try { cloud.readHousehold(hid) } catch (e: CloudError.NotAMember) { null }
        }
        if (remote != null && remote.members.any { it.uid == user.uid }) {
            bootstrap.adopt(remote)
            // Pull everything from scratch; stale cursors from an earlier install must not hide documents.
            CloudCollection.entries.forEach { db.syncStateDao().upsert(SyncStateEntity("sync.cursor.${it.path}", "0")) }
            // The household doc exists and the profile already points at it.
            markRegistered(remote.id)
            return OnboardingResult.Adopted(remote.id)
        }

        val hid = bootstrap.ensure(user)
        register(hid, user)
        return OnboardingResult.Created(hid)
    }

    /**
     * Writes the household doc and then the profile for the local household [hid], and only then sets the flag.
     * Built from the local rows, so a repeat writes the same values. A household owned by someone else exists
     * in the cloud already (it was adopted or joined), so there only the profile is pointed at it.
     */
    private suspend fun register(hid: String, user: SignedInUser) {
        val household = db.householdDao().getById(hid) ?: error("household $hid vanished")
        if (household.ownerUid != user.uid) {
            cloud.writeUserProfile(UserProfile(user.uid, user.displayName, hid, clock.nowMs()))
            markRegistered(hid)
            return
        }
        val ownerRow = db.memberDao().getById(hid, user.uid)
        val owner = RemoteMember(
            uid = user.uid,
            name = ownerRow?.displayName ?: user.displayName,
            colour = ownerRow?.colour ?: OWNER_COLOUR,
            role = MemberRole.OWNER,
            joinedAt = ownerRow?.joinedAt ?: household.createdAt,
        )
        cloud.createHousehold(RemoteHousehold(hid, household.name, user.uid, listOf(owner), household.createdAt))
        cloud.writeUserProfile(UserProfile(user.uid, user.displayName, hid, clock.nowMs()))
        markRegistered(hid)
    }

    private suspend fun markRegistered(hid: String) {
        db.syncStateDao().upsert(SyncStateEntity(HOUSEHOLD_REGISTERED_KEY, hid))
    }
}
