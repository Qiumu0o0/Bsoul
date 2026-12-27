"""Exercise the actual Room SQL and migration statements using an in-memory SQLite DB."""

import re
import sqlite3
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app/src/main/java/com/smartledger"


def queries(name):
    source = (JAVA / f"data/db/dao/{name}.kt").read_text(encoding="utf-8")
    return {
        name: triple or single
        for triple, single, name in re.findall(
            r'@Query\((?:"""(.*?)"""|"([^"]*)")\)\s*(?:suspend )?fun (\w+)', source, re.S
        )
    }


class CurrencyDataTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.db.executescript("""
            CREATE TABLE transactions (id INTEGER PRIMARY KEY, amount REAL, type TEXT,
                categoryId INTEGER, transactionTime INTEGER, merchant TEXT, note TEXT,
                excludeFromMonthlyStatistics INTEGER NOT NULL DEFAULT 0);
            CREATE TABLE categories (id INTEGER PRIMARY KEY, name TEXT);
            CREATE TABLE budgets (id INTEGER PRIMARY KEY, yearMonth TEXT, totalExpenseLimit REAL);
            INSERT INTO categories VALUES (1, 'Food');
            INSERT INTO categories VALUES (2, '退款');
            INSERT INTO transactions VALUES (1, 20, 'expense', 1, 100, 'TEST', 'keyword', 0);
            INSERT INTO budgets VALUES (1, '2026-12', 500);
        """)
        source = (JAVA / "data/db/AppDatabase.kt").read_text(encoding="utf-8")
        migrations = re.findall(r'db.execSQL\("(ALTER TABLE [^"]*ADD COLUMN currency[^"]*)"\)', source)
        self.assertEqual(len(migrations), 2)
        for sql in migrations:
            self.db.execute(sql)
        self.db.executescript("""
            INSERT INTO transactions VALUES (2, 20, 'expense', 1, 100, 'TEST', 'keyword', 0, 'AUD');
            INSERT INTO transactions VALUES (3, 80, 'expense', 1, 100, 'TEST', '', 1, 'AUD');
            INSERT INTO transactions VALUES (4, 100, 'income', 1, 100, 'TEST', '', 0, 'AUD');
            INSERT INTO transactions VALUES (5, 5, 'income', 2, 100, 'TEST', '', 0, 'AUD');
            INSERT INTO transactions VALUES (6, 200, 'expense', 1, 300, 'TEST', '', 0, 'AUD');
            INSERT INTO budgets VALUES (2, '2026-12', 700, 'AUD');
        """)
        self.sql = queries("TransactionDao")
        self.params = dict(startTime=0, endTime=200, currency="AUD", excludeMonthly=1,
                           type="expense", keyword="keyword", categoryId=1)

    def tearDown(self):
        self.db.close()

    def run_query(self, name, **params):
        return self.db.execute(self.sql[name], self.params | params).fetchall()

    def test_old_data_defaults_to_cny(self):
        self.assertEqual(self.db.execute("SELECT currency FROM transactions WHERE id=1").fetchone(), ("CNY",))
        self.assertEqual(self.db.execute("SELECT currency FROM budgets WHERE id=1").fetchone(), ("CNY",))

    def test_period_and_lifetime_expenses_are_separate(self):
        self.assertEqual(self.run_query("getExpenseSum"), [(20,)])
        self.assertEqual(self.run_query("getExpenseSum", excludeMonthly=0), [(100,)])
        self.assertEqual(self.run_query("getTotalExpenseSum"), [(300,)])
        self.assertEqual(self.run_query("getTotalExpenseSum", currency="CNY"), [(20,)])

    def test_category_totals_and_refund_rule(self):
        self.assertEqual(self.run_query("getExpenseGroupByCategory"), [(1, 20)])
        self.assertEqual(self.run_query("getGroupByCategory"), [(1, 20)])
        self.assertEqual(self.run_query("getIncomeSum"), [(105,)])
        self.assertEqual(self.run_query("getStatisticalIncomeSum"), [(100,)])
        self.assertEqual(self.run_query("getGroupByCategory", type="income"), [(1, 100)])

    def test_search_note_cannot_leak_other_currency(self):
        self.assertEqual([row[0] for row in self.run_query("search")], [2])

    def test_currency_scoped_lists_and_dedup_candidates(self):
        self.assertEqual(len(self.run_query("getByTimeRange")), 4)
        self.assertEqual(len(self.run_query("getByTimeRangeOnce")), 4)
        self.assertEqual(len(self.run_query("getByTimeRangeOnce", currency="CNY")), 1)
        self.assertEqual(len(self.run_query("getAll", currency=None)), 6)

    def test_budget_is_selected_by_month_and_currency(self):
        sql = queries("BudgetDao")["getBudgetByMonth"]
        for currency, expected in [("CNY", 500), ("AUD", 700)]:
            row = self.db.execute(sql, dict(yearMonth="2026-12", currency=currency)).fetchone()
            self.assertEqual(row[2], expected)


if __name__ == "__main__":
    unittest.main()
