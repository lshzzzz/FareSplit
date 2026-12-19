#!/usr/bin/env python3
"""FX skill script. Prints {"base", "rates": {CUR: units of CUR per 1 base}, "source", "error"}."""
import argparse
import json
import sys
import urllib.request

SAMPLE_PER_USD = {"USD": 1, "SGD": 1.34, "JPY": 152, "KRW": 1380, "MYR": 4.4, "THB": 35, "IDR": 15900, "PHP": 57,
                  "VND": 25200, "HKD": 7.8, "TWD": 32, "CNY": 7.2, "INR": 84, "LKR": 300, "AED": 3.67, "QAR": 3.64,
                  "TRY": 34, "GBP": 0.79, "EUR": 0.93, "CHF": 0.88, "AUD": 1.52, "NZD": 1.66, "CAD": 1.38}


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--base", required=True)
    p.add_argument("--sample", action="store_true")
    p.add_argument("--response-file", help="raw open.er-api.com response fetched by the app; parse it instead of calling the API")
    a = p.parse_args()
    try:
        if a.sample:
            base = SAMPLE_PER_USD[a.base]
            out = {"base": a.base, "rates": {c: v / base for c, v in SAMPLE_PER_USD.items()}, "source": "sample"}
        else:
            if a.response_file:
                with open(a.response_file, encoding="utf-8") as f:
                    data = json.load(f)
            else:
                with urllib.request.urlopen("https://open.er-api.com/v6/latest/" + a.base, timeout=30) as resp:
                    data = json.load(resp)
            if data.get("result") != "success":
                raise RuntimeError(str(data)[:200])
            out = {"base": a.base, "rates": data["rates"], "source": "open.er-api.com"}
        out["error"] = None
    except Exception as e:
        out = {"base": a.base, "rates": {}, "source": "none", "error": "%s: %s" % (type(e).__name__, e)}
    json.dump(out, sys.stdout)


if __name__ == "__main__":
    main()
