package com.smartledger.data.repository

import com.smartledger.data.db.dao.TransactionDao
import com.smartledger.util.LedgerCurrency
import java.lang.reflect.Proxy
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test

class CurrencyRepositoryTest {
    @Test fun existingSubscriptionChangesCurrency() = runBlocking {
        val currency = MutableStateFlow(LedgerCurrency.CNY)
        val dao = Proxy.newProxyInstance(TransactionDao::class.java.classLoader,
            arrayOf(TransactionDao::class.java)) { _, method, args ->
            check(method.name == "getTotalExpenseSum")
            flowOf(if (args!![0] == "CNY") 10.0 else 25.0)
        } as TransactionDao
        val repo = TransactionRepository(dao, currency)
        val first = CompletableDeferred<Unit>()
        val values = mutableListOf<Double>()
        val subscription = launch {
            repo.getTotalExpenseSum().take(2).collect {
                values += it
                first.complete(Unit)
            }
        }
        withTimeout(5000) { first.await() }
        currency.value = LedgerCurrency.AUD
        withTimeout(5000) { subscription.join() }
        assertEquals(listOf(10.0, 25.0), values)
    }
}
