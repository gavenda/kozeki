package dev.gavenda.kozeki.ui.statistics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gavenda.kozeki.R
import dev.gavenda.kozeki.data.model.Book
import dev.gavenda.kozeki.data.model.Purchases
import dev.gavenda.kozeki.data.repository.purchasesIn
import dev.gavenda.kozeki.ui.PreviewData
import dev.gavenda.kozeki.ui.ScreenPreviews
import dev.gavenda.kozeki.ui.components.BookCover
import dev.gavenda.kozeki.ui.components.HaloLoadingIndicator
import dev.gavenda.kozeki.ui.formatDate
import dev.gavenda.kozeki.ui.formatMonth
import dev.gavenda.kozeki.ui.formatPrice
import dev.gavenda.kozeki.ui.koinViewModel
import dev.gavenda.kozeki.ui.purchasesViewModel
import dev.gavenda.kozeki.ui.theme.AppTheme
import java.time.YearMonth

/** The books bought in [year], or only in its [month] (1 for January), reached from the spending chart. */
@Composable
fun PurchasesScreen(
    year: Int,
    month: Int?,
    onBack: () -> Unit,
    onOpenBook: (String) -> Unit,
    viewModel: PurchasesViewModel = koinViewModel(key = "purchases-$year-$month") { purchasesViewModel(year, month) },
) {
    val purchases by viewModel.purchases.collectAsStateWithLifecycle()
    PurchasesContent(
        title = month?.let { formatMonth(YearMonth.of(year, it)) } ?: year.toString(),
        purchases = purchases,
        onBack = onBack,
        onBookClick = { onOpenBook(it.id) },
    )
}

@Composable
fun PurchasesContent(
    title: String,
    purchases: Purchases?,
    onBack: () -> Unit,
    onBookClick: (Book) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painterResource(R.drawable.arrow_back_48px),
                            contentDescription = stringResource(R.string.action_back),
                            modifier = Modifier.size(24.dp),
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { innerPadding ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            if (purchases == null) {
                HaloLoadingIndicator(Modifier.padding(innerPadding).padding(top = 48.dp))
                return@Box
            }
            LazyColumn(
                modifier = Modifier.widthIn(max = 840.dp).fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = innerPadding.calculateTopPadding(),
                    bottom = innerPadding.calculateBottomPadding() + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "purchases-total") { PurchasesTotal(purchases, Modifier.padding(bottom = 8.dp)) }
                items(purchases.books, key = { it.id }) { book ->
                    PurchaseRow(book, onClick = { onBookClick(book) })
                }
            }
        }
    }
}

/** What the period's purchases cost, per currency, over how many books they were. */
@Composable
private fun PurchasesTotal(purchases: Purchases, modifier: Modifier = Modifier) {
    ChartCard(stringResource(R.string.stats_spending), modifier) {
        purchases.spending.forEach { (currency, total) ->
            Text(
                text = formatPrice(total, currency.ifEmpty { null }),
                style = MaterialTheme.typography.headlineMediumEmphasized,
            )
        }
        val count = purchases.books.size
        Text(
            text = if (count == 0) {
                stringResource(R.string.stats_purchases_empty)
            } else {
                pluralStringResource(R.plurals.book_count, count, count)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A book bought in the period: when and where, and what it cost when that is on record. */
@Composable
private fun PurchaseRow(book: Book, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BookCover(book, Modifier.width(40.dp), showTitleOnPlaceholder = false)
            Column(Modifier.weight(1f)) {
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = listOfNotNull(book.purchasedOn?.let(::formatDate), book.purchaseLocation?.ifBlank { null })
                        .joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            book.purchasePriceMinor?.let { price ->
                Text(formatPrice(price, book.purchaseCurrency), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@ScreenPreviews
@Composable
private fun PurchasesPreview() {
    val books = PreviewData.books.filter { it.purchasedOn != null }
    val month = YearMonth.from(books.first().purchasedOn)
    AppTheme {
        PurchasesContent(
            title = formatMonth(month),
            purchases = purchasesIn(books, month.year, month.monthValue),
            onBack = {},
            onBookClick = {},
        )
    }
}
