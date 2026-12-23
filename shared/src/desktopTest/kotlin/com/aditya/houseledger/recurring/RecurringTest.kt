@file:OptIn(ExperimentalTestApi::class)

package com.aditya.houseledger.recurring

import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runComposeUiTest
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.RecurringFrequency
import com.aditya.houseledger.data.RecurringMode
import com.aditya.houseledger.data.entities.RecurringRuleEntity
import com.aditya.houseledger.data.entities.SyncStateEntity
import com.aditya.houseledger.entries.InvalidEntry
import com.aditya.houseledger.onboarding.HOUSEHOLD_REGISTERED_KEY
import com.aditya.houseledger.platform.Notifier
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.addOneEntry
import com.aditya.houseledger.session.testSessionManager
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.testing.noonIst
import com.aditya.houseledger.ui.health.HealthHarness
import com.aditya.houseledger.ui.health.QuietPlatform
import com.aditya.houseledger.ui.recurring.RecurringRoute
import com.aditya.houseledger.ui.recurring.RecurringViewModel
import com.aditya.houseledger.ui.theme.HouseLedgerTheme
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FakeNotifier : Notifier {
    val due = mutableListOf<String>()
    val budgets = mutableListOf<String>()
    var permissionAsked = 0
    override fun recurringDue(rule: RecurringRuleEntity, period: String) { due += "${rule.payee} $period" }
    override fun budgetThreshold(category: String, percent: Int, spentPaise: Long, limitPaise: Long) { budgets += "$category $percent" }
    override fun askPermission() { permissionAsked++ }
}

class RecurringTest : HealthHarness() {
    private val notes = FakeNotifier()
    private fun day(s: String) = LocalDate.parse(s)
    private fun materializer(s: AccountSession) = RecurringMaterializer(s, notes, fixtureZone)

    private suspend fun AccountSession.draft(name: String, dayNumber: Int = 1, mode: RecurringMode = RecurringMode.AUTO, frequency: RecurringFrequency = RecurringFrequency.MONTHLY) =
        RecurringDraft(
            EntryKind.EXPENSE, 1_500_000, db.walletDao().getAll().first().id, categoryId = db.categoryDao().getAll().first { it.name == "Rent" }.id,
            payee = name, frequency = frequency, day = dayNumber, mode = mode,
        )

    private suspend fun AccountSession.dates() =
        db.entryDao().getAll().filter { it.recurringRuleId != null && it.sync.deletedAt == null }.map { it.occurredDate }.sorted()

    private suspend fun AccountSession.rule(id: String) = db.recurringRuleDao().getById(id)!!

    @Test fun recurringEdgeCases(): Unit = runBlocking {
        val s = session(); val m = materializer(s)
        val id = RecurringRepository(s).add(s.draft("Rent", 31), day("2027-01-05"))
        assertEquals("2027-01-31", s.rule(id).nextDueDate)
        assertEquals(0, m.run(day("2027-01-30")).added)
        assertEquals(1, m.run(day("2027-01-31")).added)
        assertEquals(0, m.run(day("2027-01-31")).added)
        s.entries.softDelete("$id:2027-01")
        // The phone was off until 1 April: February and March are added once each, January stays deleted.
        assertEquals(2, m.run(day("2027-04-01")).added)
        assertEquals(listOf("2027-02-28", "2027-03-31"), s.dates())
        assertEquals("2027-04-30", s.rule(id).nextDueDate)
        // Even a rule sent back in time (an older copy arriving by sync) brings nothing back.
        s.db.recurringRuleDao().upsert(s.rule(id).copy(nextDueDate = "2027-01-31"))
        assertEquals(0, m.run(day("2027-04-01")).added)
        assertEquals("2027-04-30", s.rule(id).nextDueDate)
        assertEquals(day("2028-02-29"), RecurringSchedule.next(s.rule(id), day("2028-01-31")))
    }

    @Test fun weeklyPeriodsUseIsoWeeks(): Unit = runBlocking {
        val s = session()
        val id = RecurringRepository(s).add(s.draft("Milk", 7, frequency = RecurringFrequency.WEEKLY), day("2026-12-31"))
        val rule = s.rule(id)
        assertEquals("2026-W53", RecurringSchedule.periodOf(rule, day("2026-12-31")))
        assertEquals("2026-W53", RecurringSchedule.periodOf(rule, day("2027-01-03")))
        assertEquals("2027-W01", RecurringSchedule.periodOf(rule, day("2027-01-04")))
        assertEquals("2027-01-03", rule.nextDueDate)
        assertEquals(2, materializer(s).run(day("2027-01-10")).added)
        assertEquals(listOf("2027-01-03", "2027-01-10"), s.dates())
    }

    @Test fun askRuleNotifiesOnceAndWaits(): Unit = runBlocking {
        val s = session(); val m = materializer(s)
        val id = RecurringRepository(s).add(s.draft("Gas", 5, RecurringMode.ASK), day("2027-01-01"))
        assertEquals(MaterializeReport(0, 1), m.run(day("2027-01-05")))
        assertEquals(MaterializeReport(0, 0), m.run(day("2027-01-06")))
        assertEquals(listOf("Gas 2027-01"), notes.due)
        assertEquals("2027-01-05", s.rule(id).nextDueDate)
        assertTrue(m.confirm(id, "2027-01"))
        assertFalse(m.confirm(id, "2027-01")) // a second tap
        assertEquals(listOf("2027-01-05"), s.dates())
        m.run(day("2027-02-05"))
        assertTrue(m.skip(id, "2027-02"))
        assertEquals(listOf("2027-01-05"), s.dates())
        assertEquals("2027-03-05", s.rule(id).nextDueDate)
    }

    @Test fun pausedRuleDoesNothingAndResumesFromToday(): Unit = runBlocking {
        val s = session(); val repo = RecurringRepository(s)
        val id = repo.add(s.draft("Gym", 10), day("2027-01-01"))
        repo.pause(id)
        assertEquals(0, materializer(s).run(day("2027-03-20")).added)
        repo.resume(id, day("2027-03-20"))
        assertEquals(0, materializer(s).run(day("2027-03-20")).added)
        assertEquals("2027-04-10", s.rule(id).nextDueDate)
        repo.remove(id)
        assertEquals(0, materializer(s).run(day("2027-05-20")).added)
        assertNotNull(s.rule(id).sync.deletedAt)
    }

    @Test fun badRulesAreRefusedInPlainWords(): Unit = runBlocking {
        val s = session(); val repo = RecurringRepository(s); val good = s.draft("Rent"); val today = day("2027-01-01")
        for ((bad, words) in listOf(
            good.copy(amountPaise = 0) to "amount", good.copy(day = 32) to "1 to 31", good.copy(categoryId = null) to "category",
            good.copy(walletId = "") to "wallet", good.copy(kind = EntryKind.TRANSFER, toWalletId = good.walletId) to "different wallet",
        )) assertTrue(words in assertFailsWith<InvalidEntry> { repo.add(bad, today) }.reason)
        assertTrue(s.db.recurringRuleDao().getAll().isEmpty())
    }

    /** Two phones of one account, with separate databases and one cloud. */
    private fun twoPhones(block: suspend (AccountSession, AccountSession, FixedClock) -> Unit) = runBlocking {
        val a = session(); a.addOneEntry(); a.engine.syncOnce()
        val otherDir = Files.createTempDirectory("second-phone").toFile()
        val otherClock = FixedClock(clock.now)
        val other = testSessionManager(otherDir, otherClock, cloud)
        try {
            val b = other.signIn(a.user)
            b.bootstrap.adopt(cloud.readHousehold(a.db.householdDao().firstId()!!) ?: com.aditya.houseledger.sync.RemoteHousehold(
                a.db.householdDao().firstId()!!, "Home", a.user.uid,
                listOf(com.aditya.houseledger.sync.RemoteMember(a.user.uid, "Asha", 1, com.aditya.houseledger.data.MemberRole.OWNER, 1)), 1,
            ))
            b.db.syncStateDao().upsert(SyncStateEntity(HOUSEHOLD_REGISTERED_KEY, a.db.householdDao().firstId()!!))
            b.engine.syncOnce()
            block(a, b, otherClock)
        } finally {
            other.signOut(); otherDir.deleteRecursively()
        }
    }

    @Test fun twoDevicesSamePeriodOneEntry() = twoPhones { a, b, _ ->
        val id = RecurringRepository(a).add(a.draft("Rent", 15), day("2026-12-10"))
        a.engine.syncOnce(); b.engine.syncOnce()
        assertEquals("2026-12-15", b.rule(id).nextDueDate)
        materializer(a).run(day("2026-12-15")); materializer(b).run(day("2026-12-15"))
        a.engine.syncOnce(); b.engine.syncOnce(); a.engine.syncOnce()
        for (s in listOf(a, b)) {
            assertEquals(listOf("2026-12-15"), s.dates())
            assertNotNull(s.db.entryDao().getById("$id:2026-12"))
            assertEquals("2027-01-15", s.rule(id).nextDueDate)
        }
    }

    /** The second phone was offline while the first one's owner corrected the entry and the rule, and deleted another entry. */
    @Test fun aLateAutomaticEntryNeverBeatsAPersonsEdit() = twoPhones { a, b, otherClock ->
        val repo = RecurringRepository(a)
        val rent = repo.add(a.draft("Rent", 15), day("2026-12-10"))
        val milk = repo.add(a.draft("Milk", 15), day("2026-12-10"))
        a.engine.syncOnce(); b.engine.syncOnce()

        clock.now = noonIst("2026-12-15")
        materializer(a).run(day("2026-12-15"))
        a.entries.update(a.db.entryDao().getById("$rent:2026-12")!!.copy(amountPaise = 1_600_000))
        a.entries.softDelete("$milk:2026-12")
        repo.update(rent, a.draft("Rent", 15).copy(amountPaise = 1_600_000), day("2026-12-15"))
        a.engine.syncOnce()

        otherClock.now = noonIst("2026-12-17")
        materializer(b).run(day("2026-12-17"))
        b.engine.syncOnce(); a.engine.syncOnce(); b.engine.syncOnce()
        for (s in listOf(a, b)) {
            assertEquals(1_600_000, s.db.entryDao().getById("$rent:2026-12")!!.amountPaise)
            assertNotNull(s.db.entryDao().getById("$milk:2026-12")!!.sync.deletedAt)
            assertEquals(1_600_000, s.rule(rent).amountPaise)
        }
    }

    @Test fun screenAddsARuleDueTodayAndAnswersOneThatAsks() = runComposeUiTest {
        val s = session() // 10 December 2026
        val gas = runBlocking { RecurringRepository(s).add(s.draft("Gas", 5, RecurringMode.ASK), day("2026-12-01")) }
        setContent {
            HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) {
                val v = remember { vm(RecurringViewModel::class) { RecurringViewModel(s, notes, fixtureZone) } }
                RecurringRoute(v)
            }
        }
        waitForTag("due-add-Gas")
        onNodeWithTag("due-add-Gas").performClick()
        waitFor("the answered item to go") { !has("due-add-Gas") }
        assertNotNull(runBlocking { s.db.entryDao().getById("$gas:2026-12") })

        onNodeWithTag("recurring-add").performClick()
        onNodeWithTag("recurring-save").performClick()
        waitForTag("recurring-form-error")
        onNodeWithTag("recurring-amount").performScrollTo().performTextReplacement("15,000")
        onNodeWithTag("recurring-payee").performScrollTo().performTextReplacement("Flat")
        val rent = runBlocking { s.db.categoryDao().getAll().first { it.name == "Rent" } }
        onNodeWithTag("rc-${"${rent.emoji} Rent".trim()}").performScrollTo().performClick()
        onNodeWithTag("recurring-day").performScrollTo().performTextReplacement("10")
        onNodeWithTag("recurring-save").performClick()
        waitForTag("rule-Flat")
        waitFor("today's entry") { runBlocking { s.dates() } == listOf("2026-12-05", "2026-12-10") }
        assertEquals(1, notes.permissionAsked)
        // Flat moves below Gas once its next date is January; a tap while the row moves is lost.
        fun top(tag: String) = onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.top
        waitFor("the rows to settle") { top("rule-pause-Flat") > top("rule-pause-Gas") }
        onNodeWithTag("rule-pause-Flat").performClick()
        waitForTag("rule-resume-Flat")
    }
}
