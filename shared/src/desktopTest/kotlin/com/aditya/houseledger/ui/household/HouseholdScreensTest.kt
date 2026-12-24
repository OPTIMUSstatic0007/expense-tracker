@file:OptIn(ExperimentalTestApi::class)

package com.aditya.houseledger.ui.household

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runComposeUiTest
import com.aditya.houseledger.data.MemberRole
import com.aditya.houseledger.household.HouseholdService
import com.aditya.houseledger.household.INVITE_VALID_MS
import com.aditya.houseledger.household.JoinMode
import com.aditya.houseledger.onboarding.HouseholdOnboarding
import com.aditya.houseledger.platform.LocalTextSharer
import com.aditya.houseledger.platform.TextSharer
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.sync.CloudError
import com.aditya.houseledger.sync.FakeOp
import com.aditya.houseledger.sync.Invite
import com.aditya.houseledger.sync.RemoteHousehold
import com.aditya.houseledger.sync.RemoteMember
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.testing.noonIst
import com.aditya.houseledger.ui.health.HealthHarness
import com.aditya.houseledger.ui.health.QuietPlatform
import com.aditya.houseledger.ui.theme.HouseLedgerTheme
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HouseholdScreensTest : HealthHarness() {
    private val shared = mutableListOf<String>()

    /** Asha, set up in the cloud. The other household there belongs to Bina, with code AB3X9K. */
    private fun ready(): AccountSession = runBlocking {
        val s = sessions.signIn(SignedInUser("uA", "Asha", null))
        HouseholdOnboarding(s.db, cloud, s.bootstrap, clock).resolve(s.user)
        s.engine.syncOnce()
        cloud.createHousehold(RemoteHousehold("other", "Bina's home", "uB", listOf(RemoteMember("uB", "Bina", 1, MemberRole.OWNER, 1)), 1))
        cloud.createInvite(Invite("AB3X9K", "other", "uB", clock.now + INVITE_VALID_MS, "Bina's home", "Bina"))
        s
    }

    private fun ComposeUiTest.household(s: AccountSession) {
        val v = vm(HouseholdViewModel::class) { HouseholdViewModel(s) }
        setContent {
            HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) {
                CompositionLocalProvider(LocalTextSharer provides TextSharer { shared += it }) { HouseholdRoute(v, onJoin = {}) }
            }
        }
        waitForTag("household-name")
    }

    private var joined = false
    private fun ComposeUiTest.join(s: AccountSession) {
        val v = vm(JoinViewModel::class) { JoinViewModel(s) }
        setContent { HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) { JoinRoute(v, onBackUp = {}, onJoined = { joined = true }) } }
        waitForTag("join-code")
    }

    @Test fun ownerInvitesAndShares() = runComposeUiTest {
        household(ready())
        onNodeWithTag("household-invite").performScrollTo().performClick()
        waitForTag("invite-code")
        onNodeWithTag("invite-share").performClick()
        val code = Regex("code (\\w{6}) ").find(shared.single())!!.groupValues[1]
        assertEquals("Join my Gharly household with code $code (valid for 48 hours)", shared.single())
        onNodeWithTag("invite-code").assertTextContains(code)
        onNodeWithTag("invite-close").performClick()
        waitFor("the invite to close") { !has("invite-code") }
    }

    @Test fun ownerRenamesAndRemoves() = runComposeUiTest {
        val s = ready()
        runBlocking {
            val invite = HouseholdService(s).invite()
            cloud.joinHousehold(invite.hid, invite.code, RemoteMember("uC", "Chitra", 5, MemberRole.MEMBER, 9))
        }
        household(s)
        waitForTag("remove-Chitra")
        assertTrue(!has("remove-Asha"))
        onNodeWithTag("household-rename").performClick()
        waitForTag("rename-field")
        onNodeWithTag("rename-field").performTextReplacement("Our flat")
        onNodeWithTag("rename-save").performClick()
        waitFor("the new name") { onAllNodesWithText("Our flat").fetchSemanticsNodes().size == 1 && !has("rename-field") }
        onNodeWithTag("remove-Chitra").performClick()
        waitForTag("confirm-yes")
        onNodeWithTag("confirm-yes").performClick()
        waitFor("Chitra to be gone") { !has("member-Chitra") }
    }

    @Test fun onlyOwnerSeesInviteAndRemove() = runComposeUiTest {
        val s = ready()
        runBlocking { HouseholdService(s).join("AB3X9K", JoinMode.MOVE_EMPTY) }
        household(s)
        waitForTag("member-Bina")
        assertTrue(!has("household-invite") && !has("household-rename") && !has("remove-Bina"))
    }

    @Test fun joiningEmptyHanded() = runComposeUiTest {
        val s = ready()
        join(s)
        onNodeWithTag("join-code").performTextInput("ab0")
        onNodeWithTag("join-check").performClick()
        waitForTag("join-error")
        onNodeWithTag("join-error").assertTextContains("That code isn't valid", substring = true)
        onNodeWithTag("join-code").performTextReplacement("ab3-x9k")
        onNodeWithTag("join-check").performClick()
        waitForTag("join-confirm")
        onNodeWithText("Join Bina's home").assertExists()
        assertTrue(!has("join-backup"))
        onNodeWithTag("join-confirm").performScrollTo().performClick()
        waitFor("the join") { joined }
        assertEquals("other", runBlocking { s.db.householdDao().firstId() })
    }

    @Test fun joiningWithEntriesOffersABackupAndMerges() = runComposeUiTest {
        val s = ready()
        runBlocking { s.addExpense("one"); s.addExpense("two") }
        join(s)
        onNodeWithTag("join-code").performTextInput("AB3X9K")
        onNodeWithTag("join-check").performClick()
        waitForTag("join-count")
        onNodeWithTag("join-count").assertTextContains("You have 2 entries", substring = true)
        assertTrue(has("join-backup"))
        onNodeWithText("Merge them into Bina's home").performScrollTo().performClick()
        waitFor("the join") { joined }
        assertEquals(2, cloud.writes.count { it.hid == "other" && it.collection == com.aditya.houseledger.sync.CloudCollection.ENTRIES })
    }

    @Test fun expiredCodeMessage() = runComposeUiTest {
        val s = ready()
        clock.now += INVITE_VALID_MS
        join(s)
        onNodeWithTag("join-code").performTextInput("AB3X9K")
        onNodeWithTag("join-check").performClick()
        waitForTag("join-error")
        onNodeWithTag("join-error").assertTextContains("That code has expired. Ask for a new one.")
    }

    @Test fun removedPersonStartsAgain() = runComposeUiTest {
        val s = ready()
        runBlocking {
            s.addExpense("mine")
            cloud.failNextOp(FakeOp.READ_HOUSEHOLD, CloudError.NotAMember())
            runCatching { s.engine.syncOnce() }
        }
        val old = runBlocking { s.db.householdDao().firstId() }
        val v = vm(RemovedViewModel::class) { RemovedViewModel(s) }
        setContent { HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) { RemovedFromHouseholdScreen(v, onBackUp = {}) } }
        waitFor("the name") { onAllNodesWithText("You're no longer a member of Asha's home.").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("removed-start-own").performClick()
        waitFor("the new household") { !s.membershipLost.value && runBlocking { s.db.householdDao().firstId() } != old }
        assertEquals(1, runBlocking { s.db.ledgerDao().liveEntryCount() })
    }

    @Test fun theEndOfAnInviteIsReadable() {
        assertEquals("10 Dec, 12:00 pm", inviteEnds(noonIst("2026-12-10"), fixtureZone))
        assertEquals("11 Dec, 12:05 am", inviteEnds(noonIst("2026-12-10") + 12 * 3_600_000 + 5 * 60_000, fixtureZone))
    }
}
