---
name: fx-normalize
description: How prices in different currencies are converted to the traveller's home currency.
---
# Currency normalisation

Conversion is done by code, not by you. Never convert a price yourself.

- Rates come from the `fx_rates.py` script, fetched once per run.
- A price paid in a currency other than the home currency gets a card foreign-transaction fee added.
- All totals you are shown are already in the home currency with that fee included.
