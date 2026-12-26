"""Checks the Responses API of Nimbus AI on a connected phone.

Uses the token of the Nimbus Bench app (grant it with: adb shell am start -n
com.nimbus.ai.bench/.BenchActivity --es requestAccess CHAT,SESSIONS).

    uv run python bench/responses_check.py [--dev]

With --dev it checks Nimbus AI Dev through Nimbus Bench Dev.
"""
import argparse
import json
import subprocess
import sys
import urllib.error
import urllib.request

PORT, CLIENT = (8766, "com.nimbus.ai.bench.dev") if "--dev" in sys.argv else (8765, "com.nimbus.ai.bench")
BASE = f"http://127.0.0.1:{PORT}"
TOOLS = [
    {"type": "function", "name": "add_expense", "description": "Prepare an expense card for the user to save.",
     "parameters": {"type": "object", "properties": {"amount": {"type": "number"}, "category": {"type": "string"},
                                                     "account": {"type": "string"}, "note": {"type": "string"}},
                    "required": ["amount", "account"]}},
    {"type": "function", "name": "spending_summary", "description": "Total spending for a period.",
     "parameters": {"type": "object", "properties": {"period": {"type": "string", "enum": ["today", "this_month"]}},
                    "required": ["period"]}},
]
INSTRUCTIONS = "You are a finance assistant. Use the tools when they help. Answer in one short sentence."


def adb(*args: str) -> str:
    return subprocess.run(["adb", *args], check=True, capture_output=True, text=True).stdout


def call(method: str, path: str, token: str, body: dict | None = None, stream: bool = False):
    data = json.dumps(body).encode() if body is not None else None
    request = urllib.request.Request(BASE + path, data=data, method=method, headers={
        "Authorization": f"Bearer {token}", "Content-Type": "application/json"})
    try:
        response = urllib.request.urlopen(request, timeout=180)
    except urllib.error.HTTPError as error:
        if method == "POST" and body and "previous_response_id" in body and body.get("input") == "hi":
            raise
        raise SystemExit(f"{method} {path} -> {error.code}: {error.read().decode()}")
    with response:
        if not stream:
            return json.loads(response.read())
        deltas, completed = [], None
        for raw in response:
            line = raw.decode().strip()
            if not line.startswith("data:") or line == "data: [DONE]":
                continue
            event = json.loads(line[5:])
            if event.get("type") == "response.output_text.delta":
                deltas.append(event["delta"])
            elif event.get("type") == "response.completed":
                completed = event["response"]
            elif event.get("type") == "error":
                raise RuntimeError(event)
        return completed, "".join(deltas)


def connect() -> str:
    """Opens the port over adb and returns the test client's own token."""
    adb("forward", f"tcp:{PORT}", f"tcp:{PORT}")
    return adb("shell", "run-as", CLIENT, "cat", "files/token.txt").strip()


def summary(response: dict) -> str:
    calls = [f"{item['name']}({item['arguments']})" for item in response["output"] if item["type"] == "function_call"]
    nimbus = response.get("nimbus", {})
    usage = response["usage"]
    return (f"{nimbus.get('backend')} · {nimbus.get('generation_ms')} ms · in {usage['input_tokens']} "
            f"(cached {usage['input_tokens_details']['cached_tokens']}) out {usage['output_tokens']} · "
            + (f"calls {calls}" if calls else f"text {response['output_text']!r}"))


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--dev", action="store_true", help="check Nimbus AI Dev")
    parser.parse_args()
    model: dict = {}
    token = connect()
    models = call("GET", "/v1/models", token)
    print("models:", [m["id"] for m in models["data"]])

    first = call("POST", "/v1/responses", token, {
        **model, "instructions": INSTRUCTIONS, "tools": TOOLS, "temperature": 0,
        "input": [{"role": "user", "content": "Accounts: Bank, Cash. Currency: EUR."},
                  {"role": "user", "content": "I paid 4 euros for coffee from my Bank account."}]})
    print("1 tool call  :", summary(first))
    fc = next(item for item in first["output"] if item["type"] == "function_call")

    second = call("POST", "/v1/responses", token, {
        "previous_response_id": first["id"],
        "input": [{"type": "function_call_output", "call_id": fc["call_id"], "output": json.dumps({"card": "ready", "saved": False})}]})
    print("2 tool result:", summary(second))

    third, streamed = call("POST", "/v1/responses", token, {
        "previous_response_id": second["id"], "stream": True,
        "input": [{"role": "user", "content": "How much did I spend this month?"}]}, stream=True)
    print("3 streamed   :", summary(third), "| deltas match:", streamed.strip() == third["output_text"].strip() or not third["output_text"])
    calls = [item for item in third["output"] if item["type"] == "function_call"]
    if calls:
        fourth, streamed = call("POST", "/v1/responses", token, {
            "previous_response_id": third["id"], "stream": True,
            "input": [{"type": "function_call_output", "call_id": calls[0]["call_id"], "output": json.dumps({"total": "312.40 EUR", "entries": 17})}]}, stream=True)
        print("4 streamed   :", summary(fourth), "| deltas:", repr(streamed))
        third = fourth

    plain = call("POST", "/v1/responses", token, {**model, "instructions": INSTRUCTIONS, "input": "What is compound interest?"})
    print("5 no tools   :", summary(plain))

    try:
        call("POST", "/v1/responses", token, {"previous_response_id": first["id"], "input": "hi"})
        print("6 stale id   : ACCEPTED (wrong)")
    except urllib.error.HTTPError as error:
        print("6 stale id   :", error.code, json.loads(error.read())["error"]["code"])

    print("7 delete     :", call("DELETE", f"/v1/responses/{third['id']}", token))
    call("DELETE", f"/v1/responses/{plain['id']}", token)


if __name__ == "__main__":
    main()
