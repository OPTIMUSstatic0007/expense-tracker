package com.aditya.houseledger.legacy

import com.aditya.houseledger.data.WalletKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PaymentTextMapperTest {
    @Test
    fun mapsKnownTexts() {
        assertEquals(WalletKind.UPI, PaymentTextMapper.walletKindFor("GPay"))
        assertEquals(WalletKind.CASH, PaymentTextMapper.walletKindFor(" Cash "))
        assertEquals(WalletKind.CARD, PaymentTextMapper.walletKindFor("Debit Card"))
        assertEquals(WalletKind.BANK, PaymentTextMapper.walletKindFor("NEFT"))
        assertEquals(WalletKind.UPI, PaymentTextMapper.walletKindFor("Phone Pe"))
        assertEquals(WalletKind.BANK, PaymentTextMapper.walletKindFor("Net Banking"))
    }

    @Test
    fun blankAndUnknownAreNull() {
        assertNull(PaymentTextMapper.walletKindFor(""))
        assertNull(PaymentTextMapper.walletKindFor("   "))
        assertNull(PaymentTextMapper.walletKindFor("Mom"))
    }
}
