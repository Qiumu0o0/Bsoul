# Australian bank notification support

## Sources and evidence

- [ANZ Plus notification settings](https://www.anz.com.au/plus/support/profile-security/notifications-and-marketing/push-notifications/) confirms card purchases, incoming payments and outgoing scheduled payments can generate notifications, with amounts in previews. It does not publish a fixed notification-text template.
- [CommBank transaction notifications](https://www.commbank.com.au/digital-banking/transaction-notifications.html) includes an [illustrative iOS screenshot](https://www.commbank.com.au/content/dam/commbank-assets/digital-banking/2025/screen6_transaction-notifications.png). It contains a transaction amount followed by a monthly category total. Only the transaction amount is a ledger entry. This screenshot does not establish every Android notification format.
- Verified app identities: [ANZ Plus](https://play.google.com/store/apps/details?id=com.anz.lotus), [CommBank](https://play.google.com/store/apps/details?id=com.commbank.netbank).

## Current implementation boundary

Recognition is limited to the two exact package names. English amount/direction patterns beyond the official CommBank screenshot are candidate patterns exercised with synthetic tests. Every recognized Australian-bank notification requires confirmation, including its currency, before writing a transaction. This does not depend on the setting that allows uncertain domestic notifications to be saved automatically.

Bare dollar signs from these Australian apps are proposed as AUD; explicit supported currency markers override that proposal. Unrecognized formats, multiple transaction amounts, hidden amounts, security codes, failed transactions and future-payment reminders are ignored. Notification group summaries are skipped; individual notifications are processed.

This version supports app push notifications, not Australian bank SMS or direct access to bank accounts. Real Android notifications are still needed to expand or certify template coverage.

## Currency ledgers

The top selector switches among CNY, AUD, USD, NZD, HKD, SGD, CAD, EUR and GBP. Transactions, income/expense totals, category statistics, monthly exclusions, budgets, opening balances and search are scoped to the selected currency. There is no exchange-rate conversion or combined sum across currencies.

Existing transactions and budgets migrate to CNY. CSV exports/backups preserve each record's currency; CSVs from older versions without a currency column restore as CNY.
