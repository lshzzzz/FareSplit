---
name: flight-search
description: How to price a route with the pricing tools and choose between the options they return.
---
# Flight search

You price ONE market (point of sale). The tools already know your market, the routes and the dates.

1. For each route, call `priceMultiCity(routeId)` once. It prices the whole trip as a single ticket.
2. For each route, call `priceOneWay(routeId, legNumber)` once per leg. It prices that leg as a separate ticket.
3. Never repeat a call you already made. Results do not change.
4. Each result line starts with a quote id, for example `SG-R1-L2-1`. Quote ids are the only thing you report.

Choosing an option for a leg:
- Default to the cheapest.
- Prefer a slightly dearer option (within 5%) when it is nonstop or more than 4 hours shorter.
- Avoid options with 2 or more stops unless nothing else exists.

If a tool returns `NO_RESULTS` or an error, leave that quote out. Do not guess. If a tool says the budget is
exhausted, stop calling tools and answer with what you have.
