package com.smartledger.service

/** Exact app identities, checked against the banks' Google Play listings. */
object AustralianBankParser {
    private val banks = mapOf(
        "com.anz.lotus" to "ANZ Plus",
        "com.commbank.netbank" to "CommBank"
    )
    fun supports(packageName: String): Boolean = packageName in banks

    private const val NUMBER = "(?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d{1,2})?(?!\\d|,\\d|\\.\\d)"
    private val money = Regex(
        "(?:(AUD|USD|NZD|CAD|SGD|HKD|EUR|GBP|CNY)\\s*\\$?|((?:AU|A|US|NZ|CA|C|SG|S|HK)?\\$|€|£))\\s*($NUMBER)",
        RegexOption.IGNORE_CASE
    )
    private val income = Regex("\\b(received|credited|deposited|refund(?:ed)?|paid into)\\b", RegexOption.IGNORE_CASE)
    private val expense = Regex("\\b(spend|spent|paid|sent|transferred|withdrew|withdrawn|charged|debited|purchase|direct debit)\\b", RegexOption.IGNORE_CASE)
    private val excluded = Regex(
        "\\b(declined|failed|unsuccessful|cancelled|canceled|reversed|verification|verify|netcode|otp|passcode|security code|scheduled|upcoming|reminder|due|pending|offer|offers|win)\\b",
        RegexOption.IGNORE_CASE
    )
    private val summary = Regex("\\b(so far|this month|available balance|remaining balance|your balance)\\b", RegexOption.IGNORE_CASE)

    fun parse(title: String, content: String, packageName: String): ParsedPayment? {
        val bank = banks[packageName] ?: return null
        val raw = "$title $content".replace('\u00a0', ' ').trim()
        if (excluded.containsMatchIn(raw)) return null
        // CommBank's official example contains both a purchase and a monthly total.
        val transactionText = summary.find(raw)?.let { raw.substring(0, it.range.first) } ?: raw
        val candidates = money.findAll(transactionText).mapNotNull { hit ->
            val before = transactionText.substring(maxOf(0, hit.range.first - 45), hit.range.first)
            val after = transactionText.substring(hit.range.last + 1).take(55)
            val incomeBefore = income.findAll(before).lastOrNull()
            val expenseBefore = expense.findAll(before).lastOrNull()
            val incoming = when {
                incomeBefore != null && (expenseBefore == null || incomeBefore.range.first > expenseBefore.range.first) -> true
                expenseBefore != null -> false
                Regex("^\\s*(?:has been |was )?(?:received|credited|deposited|refunded|paid into)\\b", RegexOption.IGNORE_CASE).containsMatchIn(after) -> true
                Regex("^\\s*(?:spend|spent|paid|purchase|charged|debited)\\b", RegexOption.IGNORE_CASE).containsMatchIn(after) -> false
                else -> return@mapNotNull null
            }
            Triple(hit, incoming, after)
        }.toList()
        // Multiple candidate transaction amounts need a real template before choosing one.
        if (candidates.size != 1) return null
        val (hit, incoming, after) = candidates.single()
        val amount = hit.groupValues[3].replace(",", "").toDoubleOrNull() ?: return null
        if (!amount.isFinite() || amount <= 0) return null
        val marker = hit.groupValues[1].ifBlank { hit.groupValues[2] }.uppercase()
        val currency = when (marker) {
            "$", "A$", "AU$", "AUD" -> "AUD"
            "US$", "USD" -> "USD"
            "NZ$", "NZD" -> "NZD"
            "C$", "CA$", "CAD" -> "CAD"
            "S$", "SG$", "SGD" -> "SGD"
            "HK$", "HKD" -> "HKD"
            "€", "EUR" -> "EUR"
            "£", "GBP" -> "GBP"
            "CNY" -> "CNY"
            else -> return null
        }
        val merchant = Regex(
            "^(?:\\s*(?:spend|spent|paid|purchase|received))?\\s+(?:at|to|from)\\s+(.+?)(?=\\s+(?:using|with|on|into)\\b|[.!?]|$)",
            RegexOption.IGNORE_CASE
        ).find(after)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() }
        val type = if (incoming) "income" else "expense"
        return ParsedPayment(
            amount = amount, merchant = merchant, paymentMethod = bank,
            notificationKey = "$packageName:${System.currentTimeMillis() / 10000}:$currency:$amount:$type",
            type = type, currency = currency,
            confidence = ParseConfidence.UNCERTAIN,
            requiresConfirmation = true,
            uncertainReason = "澳洲银行通知适配：请核对金额、币种和收支方向",
            rawSnippet = raw.take(500)
        )
    }
}
