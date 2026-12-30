package ro.mbyte.sofalog.donate

import org.junit.Assert.assertEquals
import org.junit.Test

class DonateModelTest {
    private fun option(product: DonateProduct, micros: Long) = DonateOption(product, "€${micros / 1_000_000}", micros)

    @Test
    fun `options split into monthly and one-time, cheapest first`() {
        val state = storeStateOf(
            listOf(
                option(DonateProduct.PASTRY, 5_000_000),
                option(DonateProduct.MONTH, 30_000_000),
                option(DonateProduct.ESPRESSO, 1_000_000),
                option(DonateProduct.ROUND, 10_000_000),
                option(DonateProduct.BIG_COFFEE, 3_000_000),
            ),
            failed = false,
            unavailable = false,
        ) as StoreState.Ready
        assertEquals(listOf(DonateProduct.ESPRESSO, DonateProduct.BIG_COFFEE, DonateProduct.PASTRY), state.monthly.map { it.product })
        assertEquals(listOf(DonateProduct.ROUND, DonateProduct.MONTH), state.once.map { it.product })
    }

    @Test
    fun `an answer with no products is told apart from no answer and from no store`() {
        assertEquals(StoreState.Empty, storeStateOf(emptyList(), failed = false, unavailable = false))
        assertEquals(StoreState.NoResponse, storeStateOf(emptyList(), failed = true, unavailable = false))
        assertEquals(StoreState.Unavailable, storeStateOf(emptyList(), failed = true, unavailable = true))
    }

    @Test
    fun `options that did arrive are shown even when the other list failed`() {
        val state = storeStateOf(listOf(option(DonateProduct.ROUND, 10_000_000)), failed = true, unavailable = false)
        assertEquals(StoreState.Ready(emptyList(), listOf(option(DonateProduct.ROUND, 10_000_000))), state)
    }

    @Test
    fun `your support names the price when known and says when auto-renew is off`() {
        assertEquals("You are supporting Sofalog with €3 a month. Thank you.", supportText(Support(DonateProduct.BIG_COFFEE, true), "€3"))
        assertEquals("You are supporting Sofalog every month. Thank you.", supportText(Support(DonateProduct.BIG_COFFEE, true), null))
        assertEquals(
            "Auto-renew is off — your support runs until the end of the current period. Thank you for it.",
            supportText(Support(DonateProduct.BIG_COFFEE, false), "€3"),
        )
    }

    @Test
    fun `a monthly option's subtitle follows the active support`() {
        val support = Support(DonateProduct.BIG_COFFEE, true)
        assertEquals("A small one, every month", monthlySubtitle(DonateProduct.ESPRESSO, null))
        assertEquals("Your current support", monthlySubtitle(DonateProduct.BIG_COFFEE, support))
        assertEquals("Cancel your current support first to switch", monthlySubtitle(DonateProduct.ESPRESSO, support))
        val cancelled = Support(DonateProduct.BIG_COFFEE, false)
        assertEquals("Your current support", monthlySubtitle(DonateProduct.BIG_COFFEE, cancelled))
        assertEquals("Available when your current support ends", monthlySubtitle(DonateProduct.ESPRESSO, cancelled))
    }

    @Test
    fun `a monthly option can be bought only once the store said there is no subscription`() {
        assertEquals(false, DonateState().canSubscribe)
        assertEquals(true, DonateState(supportKnown = true).canSubscribe)
        assertEquals(false, DonateState(supportKnown = true, support = Support(DonateProduct.ESPRESSO, true)).canSubscribe)
    }

    @Test
    fun `product ids are unique and found by id`() {
        assertEquals(DonateProduct.entries.size, DonateProduct.entries.map { it.id }.toSet().size)
        assertEquals(DonateProduct.MONTH, DonateProduct.of("coffee_once_month"))
        assertEquals(null, DonateProduct.of("something_else"))
    }
}
