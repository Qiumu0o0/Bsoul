package com.smartledger.data.repository

import com.smartledger.data.db.dao.TransactionDao
import com.smartledger.data.db.dao.CategoryTotal
import com.smartledger.data.db.entity.Transaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import com.smartledger.util.CurrencyManager

@OptIn(ExperimentalCoroutinesApi::class)
class TransactionRepository(
    private val dao: TransactionDao,
    private val selectedCurrency: kotlinx.coroutines.flow.StateFlow<com.smartledger.util.LedgerCurrency> = CurrencyManager.selected
) {

    private fun <T> byCurrency(query: (String) -> Flow<T>): Flow<T> =
        selectedCurrency.flatMapLatest { query(it.name) }

    val allTransactions: Flow<List<Transaction>> = byCurrency { dao.getAll(it) }

    suspend fun insert(transaction: Transaction): Long = dao.insert(transaction)

    suspend fun update(transaction: Transaction) = dao.update(transaction)

    suspend fun delete(transaction: Transaction) = dao.delete(transaction)

    suspend fun getById(id: Long): Transaction? = dao.getById(id)

    suspend fun getByNotificationKey(key: String): Transaction? = dao.getByNotificationKey(key)

    fun getByTimeRange(startTime: Long, endTime: Long): Flow<List<Transaction>> =
        byCurrency { dao.getByTimeRange(startTime, endTime, currency = it) }

    fun getExpenseSum(startTime: Long, endTime: Long, excludeMonthly: Boolean = false): Flow<Double> =
        byCurrency { dao.getExpenseSum(startTime, endTime, excludeMonthly, currency = it) }

    fun getIncomeSum(startTime: Long, endTime: Long): Flow<Double> =
        byCurrency { dao.getIncomeSum(startTime, endTime, currency = it) }

    fun getStatisticalIncomeSum(startTime: Long, endTime: Long): Flow<Double> =
        byCurrency { dao.getStatisticalIncomeSum(startTime, endTime, currency = it) }

    fun getTotalExpenseSum(): Flow<Double> = byCurrency { dao.getTotalExpenseSum(currency = it) }

    fun getTotalIncomeSum(): Flow<Double> = byCurrency { dao.getTotalIncomeSum(currency = it) }

    fun getExpenseByCategory(categoryId: Long, startTime: Long, endTime: Long): Flow<Double> =
        byCurrency { dao.getExpenseByCategory(categoryId, startTime, endTime, currency = it) }

    fun getExpenseGroupByCategory(startTime: Long, endTime: Long, excludeMonthly: Boolean = false): Flow<List<CategoryTotal>> =
        byCurrency { dao.getExpenseGroupByCategory(startTime, endTime, excludeMonthly, currency = it) }

    fun getGroupByCategory(type: String, startTime: Long, endTime: Long, excludeMonthly: Boolean = false): Flow<List<CategoryTotal>> =
        byCurrency { dao.getGroupByCategory(type, startTime, endTime, excludeMonthly, currency = it) }

    fun search(keyword: String): Flow<List<Transaction>> = byCurrency { dao.search(keyword, currency = it) }
}
