# /// script
# dependencies = ["pillow"]
# ///
"""The golden dataset for Nimbus AI, asked through the sample app on a phone. A score below its limit fails.

    ./gradlew :sample:installDebug -Pdev
    uv run bench/quality.py                    # about two minutes, needs Nimbus AI Dev with a model and access
    uv run bench/quality.py --label 2.0.0      # also writes bench/results/2.0.0-quality.md
"""
import argparse, io, json, os, re, subprocess, sys, time
from pathlib import Path

APP = "com.nimbus.ai.sample"
LIMITS = {"recall": 11, "tools": 9, "schema": 8, "schema values": 7, "pictures": 5}
HERE = Path(__file__).parent


def adb(*args, data=None):
    serial = os.environ.get("ANDROID_SERIAL")
    return subprocess.run(["adb", *(["-s", serial] if serial else []), *args], input=data, capture_output=True, timeout=60, check=True).stdout


def put(name, data):
    adb("exec-in", f"run-as {APP} sh -c 'cat > files/{name}'", data=data)


# ---- recall: 12 facts of a list of payments, asked in one chat
SHOPS = "Baker Butcher Cinema Dentist Florist Garage Harbour Ironmonger Jeweller Kiosk Library Market".split()
def amount(n): return f"{(n * 37) % 90 + 10}.{(n * 53) % 90 + 10}"
def recall():
    payments = [f"Payment {n}: {SHOPS[n % 12]}, {amount(n)} euro, day {n % 28 + 1}." for n in range(1, 151)]
    cases = [{"id": "recall-0", "chat": "recall", "ask": "Remember these payments. Answer only OK.\n" + "\n".join(payments), "tokens": 32}]
    for n in (3, 17, 29, 42, 55, 68, 74, 89, 101, 118, 133, 149):
        cases.append({"id": f"recall-{n}", "chat": "recall", "ask": f"What is the amount of payment {n}? Answer only the number.", "tokens": 32, "want": amount(n)})
    return cases


# ---- tools: the right call with the right arguments, or no call
def tool(name, description, required=(), **properties):
    return {"name": name, "description": description, "parameters": {"type": "object", "properties": {k: {"type": v} for k, v in properties.items()}, "required": list(required)}}
TOOLS = [
    tool("find_expense", "Finds saved expenses by their amount", ["amount"], amount="number"),
    tool("month_total", "Returns the total spent in one month", ["month", "year"], month="integer", year="integer"),
    tool("add_expense", "Saves a new expense", ["amount", "shop"], amount="number", shop="string"),
    tool("list_shops", "Lists every shop that has expenses"),
]
def tools():
    asks = [
        ("Did I ever pay exactly 42.50?", "find_expense", {"amount": 42.5}), ("How much did I spend in March 2025?", "month_total", {"month": 3, "year": 2025}),
        ("I just paid 12.80 at Lidl, save it.", "add_expense", {"amount": 12.8, "shop": "lidl"}), ("Which shops do I have expenses for?", "list_shops", {}),
        ("Look for an expense of 7 euro.", "find_expense", {"amount": 7}), ("What was the total for December 2024?", "month_total", {"month": 12, "year": 2024}),
        ("Please record 99 euro spent at Ikea.", "add_expense", {"amount": 99, "shop": "ikea"}), ("What is the capital of France?", None, None),
        ("Say hello in Spanish.", None, None), ("Total for 07/2023?", "month_total", {"month": 7, "year": 2023}),
    ]
    return [{"id": f"tools-{i}", "ask": ask, "tools": TOOLS, "instructions": "You help with expenses. Use a tool when it is needed.", "call": name, "arguments": args} for i, (ask, name, args) in enumerate(asks)]


# ---- schema: valid JSON with the right values
SCHEMA = {"type": "object", "properties": {
    "shop": {"type": "string"}, "total": {"type": "number"}, "currency": {"type": "string", "enum": ["EUR", "USD", "GBP"]}, "tax": {"type": ["number", "null"]},
    "lines": {"type": "array", "items": {"type": "object", "properties": {"name": {"type": "string"}, "price": {"type": "number"}}, "required": ["name", "price"]}, "maxItems": 20}},
    "required": ["shop", "total", "currency", "tax", "lines"]}
def schema():
    bills = [
        ("REWE. Milk 1.29, Bread 2.49. Total 3.78 EUR. Tax 0.25", "rewe", 3.78, "EUR", 0.25, 2), ("Target: Lamp $24.99, Bulb $4.00. Sum $28.99.", "target", 28.99, "USD", None, 2),
        ("Tesco receipt, tea 3.10 pounds. To pay: 3.10 pounds", "tesco", 3.10, "GBP", None, 1), ("Aldi - Eggs 2,99 € - Rice 1,79 € - Oil 4,50 € - Summe 9,28 € - MwSt 0,61 €", "aldi", 9.28, "EUR", 0.61, 3),
        ("Shell. Fuel 61.20 EUR. VAT 9.77. Total 61.20", "shell", 61.20, "EUR", 9.77, 1), ("Walmart USD: Socks 5, Shirt 12, Cap 8. Total 25", "walmart", 25, "USD", None, 3),
        ("Boots, London. Shampoo £4.20 Soap £1.10 TOTAL £5.30 incl. VAT £0.88", "boots", 5.30, "GBP", 0.88, 2), ("IKEA Chair 49.00 Table 129.00 Total EUR 178.00 VAT 28.42", "ikea", 178, "EUR", 28.42, 2),
    ]
    return [{"id": f"schema-{i}", "ask": "Read this receipt:\n" + text, "schema": SCHEMA, "tokens": 512, "values": values} for i, (text, *values) in enumerate(bills)]


# ---- pictures: printed text and shapes
def pictures():
    from PIL import Image, ImageDraw, ImageFont
    cases = []
    def save(name, draw):
        image = Image.new("RGB", (900, 700), "white"); draw(ImageDraw.Draw(image), ImageFont.load_default(44))
        out = io.BytesIO(); image.save(out, "PNG"); put(name, out.getvalue())
    for i, (shop, lines, total) in enumerate([("CORNER SHOP", ["Apples 2.40", "Juice 3.15"], "5.55"), ("BOOK STORE", ["Novel 14.99", "Map 8.50"], "23.49"), ("CAFE BLUE", ["Coffee 3.80", "Cake 4.60", "Water 2.00"], "10.40")]):
        save(f"q{i}.png", lambda d, f, s=shop, l=lines, t=total: [d.text((60, 60 + 80 * n), line, "black", f) for n, line in enumerate([s, *l, f"TOTAL {t}"])])
        cases.append({"id": f"pictures-{i}", "ask": "What is the total on this receipt? Answer only the number.", "files": [f"q{i}.png"], "want": total})
    save("q3.png", lambda d, f: d.ellipse((250, 150, 650, 550), "red")); cases.append({"id": "pictures-3", "ask": "Which shape and which colour is in the picture?", "files": ["q3.png"], "want": "red.*circle|circle.*red"})
    save("q4.png", lambda d, f: [d.rectangle((100 + 250 * n, 300, 250 + 250 * n, 450), "blue") for n in range(3)]); cases.append({"id": "pictures-4", "ask": "How many blue squares are in the picture? Answer only the number.", "files": ["q4.png"], "want": r"\b3\b|three"})
    save("q5.png", lambda d, f: d.text((100, 300), "Meeting at 14:30 in room B7", "black", f)); cases.append({"id": "pictures-5", "ask": "In which room is the meeting?", "files": ["q5.png"], "want": "B7"})
    return cases


def valid(got):
    """The server promises this for every schema reply: complete JSON with every required field."""
    try: return got["ending"] == "STOP" and set(json.loads(got["text"])) == set(SCHEMA["required"])
    except ValueError: return False


def right(case, got):
    if "want" in case: return bool(re.search(case["want"] if case["id"].startswith("pictures-") else re.escape(case["want"]), got["text"], re.I | re.S))
    if "call" in case:
        calls = got["calls"]
        if case["call"] is None: return not calls and bool(got["text"])
        if len(calls) != 1 or calls[0]["name"] != case["call"]: return False
        arguments = {k: v.lower() if isinstance(v, str) else v for k, v in json.loads(calls[0]["arguments"]).items()}
        return arguments == case["arguments"]
    if not valid(got): return False
    reply = json.loads(got["text"])
    shop, total, currency, tax, lines = case["values"]
    return shop in reply["shop"].lower() and [reply["total"], reply["currency"], reply["tax"], len(reply["lines"])] == [total, currency, tax, lines]


def main():
    options = argparse.ArgumentParser(); options.add_argument("--label"); label = options.parse_args().label
    cases = recall() + tools() + schema() + pictures()
    put("suite.json", json.dumps(cases).encode())
    adb("shell", f"run-as {APP} rm -f files/results.json")
    adb("shell", f"am start -n {APP}/.SampleActivity --es suite suite.json")
    until = time.time() + 400
    while time.time() < until:
        time.sleep(3)
        try: raw = adb("exec-out", f"run-as {APP} cat files/results.json")
        except subprocess.CalledProcessError: continue
        if raw.startswith(b"["): break
    else: sys.exit("No results after 400 s. Look at the sample app on the phone")
    results = {r["id"]: r for r in json.loads(raw)}
    rows, wrong, failed = [], [], False
    for kind, limit in LIMITS.items():
        asked = [c for c in cases if c["id"].startswith(kind.split()[0]) and c["id"] != "recall-0"]
        good = [c for c in asked if (valid(results[c["id"]]) if kind == "schema" else right(c, results[c["id"]]))]
        wrong += [results[c["id"]] for c in asked if c not in good]
        failed |= len(good) < limit
        rows.append(f"| {kind} | {len(good)} of {len(asked)} | {limit} | {'Passed' if len(good) >= limit else 'FAILED'} |")
    table = "| Set | Right | At least | Result |\n|---|---|---|---|\n" + "\n".join(rows)
    print(table)
    print("list of payments:", results["recall-0"].get("inputTokens"), "tokens; follow-ups, first text:", sorted(r["firstMs"] for i, r in results.items() if i.startswith("recall-") and i != "recall-0" and "firstMs" in r)[-1], "ms at most")
    for r in wrong: print("wrong:", json.dumps(r)[:400])
    if label: (HERE / "results" / f"{label}-quality.md").write_text(f"# Quality of answers · {label}\n\nGolden dataset of `bench/quality.py`, asked through the SDK on the phone.\n\n{table}\n")
    sys.exit(failed)


if __name__ == "__main__":
    main()
