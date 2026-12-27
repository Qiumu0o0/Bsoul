package com.smartledger.data.db.dao

import androidx.room.*
import com.smartledger.data.db.entity.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface TransactionDao {

    @Insert
    suspend fun insert(transaction: Transaction): Long

    @Update
    suspend fun update(transaction: Transaction)

    @Delete
    suspend fun delete(transaction: Transaction)

    @Query("SELECT * FROM transactions WHERE (:currency IS NULL OR currency = :currency) ORDER BY transactionTime DESC")
    fun getAll(currency: String? = null): Flow<List<Transaction>>

    @Query("SELECT * FROM transactions WHERE id = :id")
    suspend fun getById(id: Long): Transaction?

    @Query("SELECT * FROM transactions WHERE notificationKey = :key LIMIT 1")
    suspend fun getByNotificationKey(key: String): Transaction?

    @Query("SELECT * FROM transactions WHERE (:currency IS NULL OR currency = :currency) AND transactionTime BETWEEN :startTime AND :endTime ORDER BY transactionTime DESC")
    fun getByTimeRange(startTime: Long, endTime: Long, currency: String? = null): Flow<List<Transaction>>

    @Query("SELECT * FROM transactions WHERE (:currency IS NULL OR currency = :currency) AND transactionTime BETWEEN :startTime AND :endTime ORDER BY transactionTime DESC")
    suspend fun getByTimeRangeOnce(startTime: Long, endTime: Long, currency: String? = null): List<Transaction>

    @Query("SELECT COALESCE(SUM(amount), 0) FROM transactions WHERE currency = :currency AND type = 'expense' AND (:excludeMonthly = 0 OR excludeFromMonthlyStatistics = 0) AND transactionTime BETWEEN :startTime AND :endTime")
    fun getExpenseSum(startTime: Long, endTime: Long, excludeMonthly: Boolean = false, currency: String = "CNY"): Flow<Double>

    @Query("SELECT COALESCE(SUM(amount), 0) FROM transactions WHERE currency = :currency AND type = 'income' AND transactionTime BETWEEN :startTime AND :endTime")
    fun getIncomeSum(startTime: Long, endTime: Long, currency: String = "CNY"): Flow<Double>

    @Query("""SELECT COALESCE(SUM(t.amount), 0)
        FROM transactions t
        LEFT JOIN categories c ON t.categoryId = c.id
        WHERE t.currency = :currency AND t.type = 'income'
          AND t.transactionTime BETWEEN :startTime AND :endTime
          AND (c.name IS NULL OR c.name != '退款')""")
    fun getStatisticalIncomeSum(startTime: Long, endTime: Long, currency: String = "CNY"): Flow<Double>

    /** 全部支出合计（不限月份） */
    @Query("SELECT COALESCE(SUM(amount), 0) FROM transactions WHERE currency = :currency AND type = 'expense'")
    fun getTotalExpenseSum(currency: String = "CNY"): Flow<Double>

    /** 全部收入合计（不限月份） */
    @Query("SELECT COALESCE(SUM(amount), 0) FROM transactions WHERE currency = :currency AND type = 'income'")
    fun getTotalIncomeSum(currency: String = "CNY"): Flow<Double>

    @Query("SELECT COALESCE(SUM(amount), 0) FROM transactions WHERE currency = :currency AND type = 'expense' AND categoryId = :categoryId AND transactionTime BETWEEN :startTime AND :endTime")
    fun getExpenseByCategory(categoryId: Long, startTime: Long, endTime: Long, currency: String = "CNY"): Flow<Double>

    @Query("SELECT categoryId, SUM(amount) as total FROM transactions WHERE currency = :currency AND type = 'expense' AND (:excludeMonthly = 0 OR excludeFromMonthlyStatistics = 0) AND transactionTime BETWEEN :startTime AND :endTime GROUP BY categoryId ORDER BY total DESC")
    fun getExpenseGroupByCategory(startTime: Long, endTime: Long, excludeMonthly: Boolean = false, currency: String = "CNY"): Flow<List<CategoryTotal>>

    @Query("""SELECT t.categoryId, SUM(t.amount) as total
        FROM transactions t
        LEFT JOIN categories c ON t.categoryId = c.id
        WHERE t.currency = :currency AND t.type = :type
          AND (:excludeMonthly = 0 OR t.type != 'expense' OR t.excludeFromMonthlyStatistics = 0)
          AND t.transactionTime BETWEEN :startTime AND :endTime
          AND (:type != 'income' OR c.name IS NULL OR c.name != '退款')
        GROUP BY t.categoryId
        ORDER BY total DESC""")
    fun getGroupByCategory(type: String, startTime: Long, endTime: Long, excludeMonthly: Boolean = false, currency: String = "CNY"): Flow<List<CategoryTotal>>

    @Query("SELECT * FROM transactions WHERE currency = :currency AND (merchant LIKE '%' || :keyword || '%' OR note LIKE '%' || :keyword || '%') ORDER BY transactionTime DESC")
    fun search(keyword: String, currency: String = "CNY"): Flow<List<Transaction>>

    @Query("SELECT COUNT(*) FROM transactions")
    suspend fun getCount(): Int

    @Query("SELECT MIN(transactionTime) FROM transactions")
    suspend fun getFirstTransactionTime(): Long?
}

data class CategoryTotal(
    val categoryId: Long?,
    val total: Double
)
