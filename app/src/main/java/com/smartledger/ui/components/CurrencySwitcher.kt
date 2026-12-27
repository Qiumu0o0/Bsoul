package com.smartledger.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.smartledger.ui.theme.LocalLedgerCurrency
import com.smartledger.ui.theme.SmartLedgerColors
import com.smartledger.util.CurrencyManager
import com.smartledger.util.LedgerCurrency

@Composable
fun CurrencySwitcher(enabled: Boolean = true) {
    val context = LocalContext.current
    val currency = LocalLedgerCurrency.current
    Row(
        modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text("${currency.label}账本", color = SmartLedgerColors.fgSecondary,
            style = MaterialTheme.typography.labelLarge)
        CurrencyPicker(currency, { CurrencyManager.select(context, it) }, enabled)
    }
}

@Composable
fun CurrencyPicker(currency: LedgerCurrency, onSelected: (LedgerCurrency) -> Unit, enabled: Boolean = true) {
    var expanded by remember { mutableStateOf(false) }
    Box {
            TextButton(enabled = enabled, onClick = { expanded = true }) {
                Text("${currency.name} ${currency.symbol} ▾")
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                LedgerCurrency.entries.forEach { option ->
                    DropdownMenuItem(
                        text = { Text("${option.name} · ${option.label}${if (option == currency) " ✓" else ""}") },
                        onClick = {
                            onSelected(option)
                            expanded = false
                        }
                    )
                }
            }
    }
}
