package dev.gavenda.kozeki.data

import dev.gavenda.kozeki.data.model.Book
import dev.gavenda.kozeki.data.repository.purchasesIn
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PurchasesTest {

    private fun bought(id: String, on: LocalDate?, price: Long? = null, currency: String? = "USD") =
        Book(id = id, title = id, purchasedOn = on, purchasePriceMinor = price, purchaseCurrency = currency)

    private val books = listOf(
        bought("early-march", LocalDate.of(2026, 3, 2), 1299),
        bought("late-march", LocalDate.of(2026, 3, 28), 899),
        bought("march-yen", LocalDate.of(2026, 3, 15), 1500, "JPY"),
        bought("march-unpriced", LocalDate.of(2026, 3, 10)),
        bought("april", LocalDate.of(2026, 4, 1), 500),
        bought("last-march", LocalDate.of(2025, 3, 5), 700),
        bought("never", null),
    )

    @Test
    fun `a month lists every book bought in it, latest first`() {
        val purchases = purchasesIn(books, 2026, 3)

        assertEquals(
            listOf("late-march", "march-yen", "march-unpriced", "early-march"),
            purchases.books.map { it.id },
        )
    }

    @Test
    fun `totals are per currency and leave out books with no price`() {
        val purchases = purchasesIn(books, 2026, 3)

        assertEquals(mapOf("USD" to 2198L, "JPY" to 1500L), purchases.spending)
    }

    @Test
    fun `a year with no month lists the whole year`() {
        val purchases = purchasesIn(books, 2026, null)

        assertEquals(5, purchases.books.size)
        assertEquals("april", purchases.books.first().id)
        assertEquals(mapOf("USD" to 2698L, "JPY" to 1500L), purchases.spending)
    }

    @Test
    fun `a month with nothing bought is empty`() {
        val purchases = purchasesIn(books, 2026, 5)

        assertTrue(purchases.books.isEmpty())
        assertTrue(purchases.spending.isEmpty())
    }
}
