package com.smartledger.service

import org.junit.Assert.*
import org.junit.Test

class AustralianBankParserTest {
    private fun parse(text: String, pkg: String = "com.commbank.netbank") =
        NotificationParser.parse("", text, pkg)

    @Test fun officialCommBankExampleDoesNotUseMonthlyTotal() {
        // Official illustrative iOS screenshot; not a claim about all Android versions.
        val result = parse("\$15 spend at Sandwich Co. So far this month you've spent \$40 on Food.")!!
        assertEquals(15.0, result.amount, 0.001)
        assertEquals("AUD", result.currency)
        assertEquals("expense", result.type)
        assertEquals("Sandwich Co", result.merchant)
        assertTrue(result.requiresConfirmation)
    }

    @Test fun syntheticAnzPurchaseRequiresConfirmation() {
        val result = parse("You spent A\$1,234.50 at TEST SHOP with your card.", "com.anz.lotus")!!
        assertEquals(1234.5, result.amount, 0.001)
        assertEquals("ANZ Plus", result.paymentMethod)
        assertEquals("AUD", result.currency)
        assertEquals("TEST SHOP", result.merchant)
        assertTrue(result.requiresConfirmation)
    }

    @Test fun syntheticIncomeAndRefund() {
        for (text in listOf("You received AUD 100.00 from TEST PERSON", "Refund of \$20.00 from TEST SHOP")) {
            assertEquals("income", parse(text)!!.type)
        }
    }

    @Test fun punctuationAfterAmountIsNotPartOfTheNumber() {
        assertEquals(100.0, parse("You received AUD 100.00.")!!.amount, 0.001)
        assertEquals("expense", parse("You transferred A\$20.00 to TEST PERSON.")!!.type)
    }

    @Test fun explicitForeignCurrencyIsNotChangedToAud() {
        assertEquals("USD", parse("You spent US\$12.50 at TEST SHOP")!!.currency)
        assertEquals("EUR", parse("You paid EUR 12.50 to TEST SHOP")!!.currency)
    }

    @Test fun balanceSecurityFailedAndScheduledMessagesAreIgnored() {
        for (text in listOf("Available balance: \$500.00", "Your NetCode is 123456 for a payment of \$50.00",
            "You spent \$20.00 at TEST SHOP. Transaction declined", "Scheduled payment of \$20.00",
            "You could win \$100", "Your payment of \$20.00 is pending")) {
            assertNull(text, parse(text))
        }
    }

    @Test fun unknownOrLookalikePackageIsNotTrusted() {
        assertNull(AustralianBankParser.parse("", "You spent \$20 at TEST SHOP", "com.commbank.netbank.fake"))
    }

    @Test fun ambiguousAmountsAndMalformedNumbersAreIgnored() {
        for (text in listOf("You spent \$20 and paid \$30", "You spent \$12.345 at TEST SHOP", "You spent \$1,23 at TEST SHOP")) {
            assertNull(text, parse(text))
        }
    }

    @Test fun existingChinesePaymentRemainsCny() {
        val result = NotificationParser.parse("", "已支付¥15.00", "com.tencent.mm")!!
        assertEquals("CNY", result.currency)
        assertEquals("expense", result.type)
    }
}
