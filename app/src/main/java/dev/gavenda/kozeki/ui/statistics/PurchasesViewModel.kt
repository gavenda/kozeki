package dev.gavenda.kozeki.ui.statistics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.gavenda.kozeki.data.model.Purchases
import dev.gavenda.kozeki.data.repository.StatsRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/** The books bought in [year], or only in its [month] (1 for January) when one is given. */
class PurchasesViewModel(
    val year: Int,
    val month: Int?,
    stats: StatsRepository,
) : ViewModel() {

    /** Null until the library has been read. */
    val purchases: StateFlow<Purchases?> = stats.observePurchases(year, month)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}
