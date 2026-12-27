package com.smartledger.util

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class LedgerCurrency(val symbol: String, val label: String) {
    CNY("¥", "人民币"), AUD("A$", "澳元"), USD("US$", "美元"),
    NZD("NZ$", "新西兰元"), HKD("HK$", "港币"), SGD("S$", "新加坡元"),
    CAD("C$", "加元"), EUR("€", "欧元"), GBP("£", "英镑");

    companion object {
        fun fromCode(code: String): LedgerCurrency = entries.firstOrNull { it.name == code } ?: CNY
    }
}

object CurrencyManager {
    private val current = MutableStateFlow(LedgerCurrency.CNY)
    val selected = current.asStateFlow()

    fun init(context: Context) {
        val code = context.getSharedPreferences("smart_ledger", Context.MODE_PRIVATE)
            .getString("ledger_currency", "CNY").orEmpty()
        current.value = LedgerCurrency.fromCode(code)
    }

    fun select(context: Context, currency: LedgerCurrency) {
        context.getSharedPreferences("smart_ledger", Context.MODE_PRIVATE)
            .edit().putString("ledger_currency", currency.name).apply()
        current.value = currency
    }
}
