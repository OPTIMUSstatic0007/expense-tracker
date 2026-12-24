@file:OptIn(ExperimentalUuidApi::class)

package com.aditya.houseledger.household

import com.aditya.houseledger.backup.points.PointKind
import com.aditya.houseledger.data.MemberRole
import com.aditya.houseledger.data.entities.EntryTagEntity
import com.aditya.houseledger.data.entities.HouseholdEntity
import com.aditya.houseledger.data.entities.SyncStateEntity
import com.aditya.houseledger.entries.InvalidEntry
import com.aditya.houseledger.entries.writeTx
import com.aditya.houseledger.money.toOccurredDate
import com.aditya.houseledger.onboarding.HouseholdOnboarding
import com.aditya.houseledger.onboarding.registeredHouseholdId
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.sync.CloudCollection
import com.aditya.houseledger.sync.CloudError
import com.aditya.houseledger.sync.CloudMapping
import com.aditya.houseledger.sync.Invite
import com.aditya.houseledger.sync.RemoteDoc
import com.aditya.houseledger.sync.RemoteMember
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

const val MAX_HOUSEHOLD_NAME = 40

/** What the user sees before joining. [bringsData] is true when they have anything to bring along, not only entries. */
data class JoinPreview(val householdName: String, val ownerName: String, val myLiveEntries: Int, val bringsData: Boolean)

enum class JoinMode { MOVE_EMPTY, MERGE }

/** The cloud side worked, but the rest did not finish; [cause] says why. The next sign-in run or another try completes it. */
class HalfDone(cause: Throwable) : Exception(cause.message, cause)

/** UUIDs come from the system's secure source; the last byte of a random one is all random, and 32 divides 256. */
private fun secureRandom(bound: Int): Int = (Uuid.random().toByteArray()[15].toInt() and 0xFF) % bound

/** Not the owner's blue, so a new member can be told apart. */
private val MEMBER_COLOURS = listOf(0xFFD81B60L, 0xFF00897BL, 0xFFF4511EL, 0xFF8E24AAL, 0xFF6D4C41L, 0xFF3949ABL)

/** Inviting, joining, leaving behind and starting again. */
class HouseholdService(
    private val session: AccountSession,
    private val random: (Int) -> Int = ::secureRandom,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
) {
    private val db get() = session.db
    private val cloud get() = session.cloud
    private val uid get() = session.user.uid
    private val onboarding = HouseholdOnboarding(session.db, session.cloud, session.bootstrap, session.clock)

    private suspend fun household(): HouseholdEntity =
        db.householdDao().firstId()?.let { db.householdDao().getById(it) } ?: error("No household yet")

    private suspend fun ownHousehold(): HouseholdEntity =
        household().also { if (it.ownerUid != uid) throw InvalidEntry("Only the owner of the household can do that.") }

    suspend fun invite(): Invite {
        val home = ownHousehold()
        val name = db.memberDao().getById(home.id, uid)?.displayName ?: session.user.displayName
        repeat(MAX_CODES) {
            val invite = Invite(InviteCodes.generate(random), home.id, uid, session.clock.nowMs() + INVITE_VALID_MS, home.name, name)
            if (cloud.createInvite(invite)) return invite
        }
        error("no free invite code after $MAX_CODES tries")
    }

    suspend fun rename(name: String) {
        val clean = name.trim().take(MAX_HOUSEHOLD_NAME)
        if (clean.isEmpty()) throw InvalidEntry("Give the household a name.")
        cloud.renameHousehold(ownHousehold().id, clean)
        session.engine.refreshHousehold()
    }

    suspend fun removeMember(member: String) {
        val home = ownHousehold()
        if (member == uid) throw InvalidEntry("You can't remove yourself.")
        cloud.removeMember(home.id, member)
        session.engine.refreshHousehold()
    }

    /** Throws [CloudError.InviteNotFound], [CloudError.InviteExpired], or [InvalidEntry] when joining makes no sense. */
    suspend fun previewJoin(code: String): JoinPreview {
        val invite = usableInvite(code)
        return JoinPreview(
            invite.householdName, invite.ownerName, db.ledgerDao().liveEntryCount(),
            bringsData = db.ledgerDao().liveEntryCount() > 0 ||
                db.recurringRuleDao().getAll().any { it.sync.deletedAt == null } || db.budgetDao().getAll().any { it.sync.deletedAt == null },
        )
    }

    private suspend fun usableInvite(code: String): Invite {
        val invite = cloud.readInvite(code) ?: throw CloudError.InviteNotFound()
        if (invite.expiresAt <= session.clock.nowMs()) throw CloudError.InviteExpired()
        val home = household()
        val out = session.membershipLost.value
        if (invite.hid == home.id && !out && db.registeredHouseholdId() != null) throw InvalidEntry("You're already in this household.")
        // Leaving them behind would leave a household that nobody can manage.
        if (!out && home.ownerUid == uid && db.memberDao().getAll().any { it.householdId == home.id && it.uid != uid }) {
            throw InvalidEntry("Other people are in your household. Remove them first, then join another one.")
        }
        return invite
    }

    /**
     * Joins the household of [code]. [JoinMode.MERGE] brings everything along; [JoinMode.MOVE_EMPTY] is refused when there
     * are entries. Until the cloud has accepted the join, nothing on this phone changes. After that it runs to the end even
     * if the screen goes away; a failure then is a [HalfDone], and joining again with the same code picks it up.
     */
    suspend fun join(code: String, mode: JoinMode) {
        val invite = usableInvite(code)
        if (invite.hid == household().id && !session.membershipLost.value) {
            // An earlier try got as far as this phone; only the profile and the sync are left.
            withContext(NonCancellable) { halfDone { finish() } }
            return
        }
        if (mode == JoinMode.MOVE_EMPTY && db.ledgerDao().liveEntryCount() > 0) throw InvalidEntry("You have entries. Merge them instead.")
        sendWhatIsWaiting()
        session.points.create(PointKind.BEFORE_ACTION, "before joining ${invite.householdName}")
        val old = household()
        val name = db.memberDao().getById(old.id, uid)?.displayName ?: session.user.displayName
        val colour = MEMBER_COLOURS[(uid.hashCode() and Int.MAX_VALUE) % MEMBER_COLOURS.size]
        withContext(NonCancellable) {
            cloud.joinHousehold(invite.hid, code, RemoteMember(uid, name, colour, MemberRole.MEMBER, session.clock.nowMs()))
            halfDone {
                session.engine.switchHousehold { moveInto(invite.hid, mode) }
                finish()
            }
        }
    }

    /** After being removed: a household of one's own with everything that is on this phone. */
    suspend fun startOwn() {
        // Fails here, before anything changes, when there is no connection.
        cloud.readUserProfile(uid)
        session.points.create(PointKind.BEFORE_ACTION, "before starting your own household")
        withContext(NonCancellable) {
            session.engine.switchHousehold {
                db.writeTx {
                    val mine = readAll()
                    val hasWallets = mine.wallets.any { it.sync.deletedAt == null }
                    wipe()
                    val hid = session.bootstrap.ensure(session.user, defaults = !hasWallets)
                    write(HouseholdMerge.plan(mine, readAll(), target(hid)))
                    resetCursors()
                }
            }
            halfDone { finish() }
        }
    }

    private suspend fun moveInto(hid: String, mode: JoinMode) {
        val remote = cloud.readHousehold(hid) ?: error("the household is gone")
        val theirs = download(hid)
        db.writeTx {
            // Read here, so an entry added a moment ago is not left behind.
            val mine = readAll()
            val bring = mode == JoinMode.MERGE || mine.entries.any { it.sync.deletedAt == null }
            val plan = if (bring) HouseholdMerge.plan(mine, theirs, target(hid)) else HouseholdData()
            wipe()
            session.bootstrap.adopt(remote)
            write(theirs)
            write(plan)
            resetCursors()
        }
    }

    /** Points the profile at the new household, which also lets sync run again, and syncs. */
    private suspend fun finish() {
        onboarding.resolve(session.user)
        session.engine.syncOnce()
    }

    private suspend fun halfDone(block: suspend () -> Unit) = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw HalfDone(e)
    }

    /** The household being left should have everything in the cloud. Someone who was removed can't send any more. */
    private suspend fun sendWhatIsWaiting() {
        if (session.membershipLost.value) return
        try {
            session.engine.syncOnce()
        } catch (e: CloudError.NotAMember) {
            // Just found out; joining is still fine.
        }
    }

    private fun target(hid: String): MergeTarget {
        val now = session.clock.nowMs()
        return MergeTarget(hid, uid, now, toOccurredDate(now, zone), session.ids::newId)
    }

    private suspend fun readAll() = HouseholdData(
        entries = db.entryDao().getAll(),
        tagsOf = db.entryTagDao().getAll().groupBy({ it.entryId }, { it.tagId }),
        wallets = db.walletDao().getAll(), categories = db.categoryDao().getAll(), tags = db.tagDao().getAll(),
        budgets = db.budgetDao().getAll(), rules = db.recurringRuleDao().getAll(),
    )

    /** A document that can't be read is left out here; the next sync meets it again and records it. */
    private suspend fun download(hid: String): HouseholdData {
        suspend fun <T> read(c: CloudCollection, decode: (String, RemoteDoc) -> T): List<T> = cloud.pullSince(hid, c, 0L).mapNotNull { doc ->
            try { decode(hid, doc) } catch (e: IllegalArgumentException) { null }
        }
        val entries = read(CloudCollection.ENTRIES, CloudMapping::entryFromDoc)
        return HouseholdData(
            entries = entries.map { it.first },
            tagsOf = entries.associate { (e, tags) -> e.id to tags },
            wallets = read(CloudCollection.WALLETS, CloudMapping::walletFromDoc),
            categories = read(CloudCollection.CATEGORIES, CloudMapping::categoryFromDoc),
            tags = read(CloudCollection.TAGS, CloudMapping::tagFromDoc),
            budgets = read(CloudCollection.BUDGETS, CloudMapping::budgetFromDoc),
            rules = read(CloudCollection.RECURRING, CloudMapping::recurringFromDoc),
        )
    }

    private suspend fun write(data: HouseholdData) {
        data.wallets.forEach { db.walletDao().upsert(it) }
        data.categories.forEach { db.categoryDao().upsert(it) }
        data.tags.forEach { db.tagDao().upsert(it) }
        data.budgets.forEach { db.budgetDao().upsert(it) }
        data.rules.forEach { db.recurringRuleDao().upsert(it) }
        data.entries.forEach { e ->
            db.entryDao().upsert(e)
            db.entryTagDao().deleteByEntry(e.id)
            data.tagsOf[e.id].orEmpty().distinct().forEach { db.entryTagDao().insert(EntryTagEntity(e.id, it)) }
        }
    }

    private suspend fun wipe() = with(db.householdMoveDao()) {
        clearEntryTags(); clearHistory(); clearEntries(); clearRecurring(); clearBudgets(); clearTags()
        clearCategories(); clearWallets(); clearMembers(); clearHouseholds(); clearFailures()
    }

    private suspend fun resetCursors() =
        CloudCollection.entries.forEach { db.syncStateDao().upsert(SyncStateEntity("sync.cursor.${it.path}", "0")) }

    private companion object {
        const val MAX_CODES = 5
    }
}
