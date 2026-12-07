package ru.onlineproxy.kotlin

import kotlinx.coroutines.test.runTest
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** `client.account` through a fake transport with the captures as answers. */
class AccountTest {
    @Test
    fun paymentGetsAmountsAreExactNumbersBonusMayBeNull() =
        runTest {
            val f = Fake().fixture("get_api_v1_user_payment_200")
            val balances = f.client.account.payment()
            assertRoundTrip(Balances.serializer(), Fake.fixtureData("get_api_v1_user_payment_200"))
            assertEquals(BigDecimal("97.5"), balances.payment!!.balance)
            assertEquals(BigDecimal("2.5"), balances.payment.spent)
            assertEquals(BigDecimal.ZERO, balances.payment.incomeUsd)
            assertNull(balances.bonus)
            assertEquals("v1/user/payment", Fake.path(f.last()))
        }

    @Test
    fun checkBalanceGetsPriceAndCount() =
        runTest {
            val f =
                Fake()
                    .fixture("get_api_v1_user_payment_check-balance_200")
                    .fixture("get_api_v1_user_payment_check-balance_422", 422)
            val check = f.client.account.checkBalance("1.00", 1)
            assertEquals(true, check.enough)
            assertEquals("0.00", check.lack)
            assertEquals("96.50", check.balanceLeft)
            assertEquals("v1/user/payment/check-balance", Fake.path(f.calls[0]))
            assertEquals(listOf("price" to "1.00", "count" to "1"), Fake.query(f.calls[0]))
            val e = assertFailsWith<ValidationException> { f.client.account.checkBalance("", 0) }
            assertEquals(listOf("The count field is required."), e.errors["count"])
        }

    @Test
    fun periodsGetUnwrapped() =
        runTest {
            val f = Fake().fixture("get_api_v1_config_periods_200")
            assertEquals(listOf(1, 7, 14), f.client.account.periods())
            assertEquals("v1/config/periods", Fake.path(f.last()))
        }

    @Test
    fun feeGetsPercentANumberMinAString() =
        runTest {
            val f = Fake().fixture("get_api_v1_config_fee_200")
            assertEquals(Fee(BigDecimal(30), "0.30"), f.client.account.fee())
            assertEquals("v1/config/fee", Fake.path(f.last()))
        }
}
