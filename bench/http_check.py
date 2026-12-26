"""Checks Chat Completions, speech and embeddings of Nimbus AI on a connected phone. Exits with 1 if a check fails.

    uv run python bench/http_check.py --speech a.wav "words in a" --speech b.wav "words in b" [--dev]
"""
import argparse
import base64
import json
import time
import urllib.error
import urllib.request

from responses_check import BASE, call, connect

failures = 0


def report(name: str, passed: bool, detail: object) -> None:
    global failures
    failures += not passed
    print(f"{'pass' if passed else 'FAIL'}  {name}: {detail}")


def error_of(token: str, path: str, body: dict) -> tuple[int, str]:
    request = urllib.request.Request(BASE + path, data=json.dumps(body).encode(), headers={
        "Authorization": f"Bearer {token}", "Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            return response.status, ""
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read())["error"]["code"]


def chat(token: str, content: object, **extra: object) -> dict:
    return call("POST", "/v1/chat/completions", token, {"messages": [{"role": "user", "content": content}], "temperature": 0, **extra})


def streamed_chat(token: str, prompt: str, limit: int) -> tuple[str, str | None]:
    body = {"messages": [{"role": "user", "content": prompt}], "temperature": 0, "max_tokens": limit, "stream": True}
    request = urllib.request.Request(BASE + "/v1/chat/completions", data=json.dumps(body).encode(), headers={
        "Authorization": f"Bearer {token}", "Content-Type": "application/json"})
    text, finish = "", None
    with urllib.request.urlopen(request, timeout=180) as response:
        for raw in response:
            line = raw.decode().strip()
            if line.startswith("data:") and line != "data: [DONE]":
                for choice in json.loads(line[5:]).get("choices", []):
                    text += choice["delta"].get("content") or ""
                    finish = choice.get("finish_reason") or finish
    return text, finish


def speech_part(path: str) -> dict:
    with open(path, "rb") as file:
        return {"type": "input_audio", "input_audio": {"data": base64.b64encode(file.read()).decode(), "format": "wav"}}


def heard(text: str, words: str) -> bool:
    return all(word in text.lower() for word in words.lower().split())


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--speech", nargs=2, action="append", default=[], metavar=("WAV", "WORDS"))
    parser.add_argument("--dev", action="store_true")
    options = parser.parse_args()
    token = connect()

    status = call("GET", "/v1/nimbus/status", token)
    report("status", bool(status.get("modelId")), {key: status.get(key) for key in ("modelId", "loaded", "contextTokens")})
    report("wrong token", error_of("wrong", "/v1/chat/completions", {"messages": []})[0] == 401, "401 expected")

    reply = chat(token, "Say hello.", max_tokens=32)["choices"][0]
    report("short answer", reply["finish_reason"] == "stop", (reply["finish_reason"], reply["message"]["content"]))
    count = "Count from 1 to 200. Write every number."
    reply = chat(token, count, max_tokens=32)["choices"][0]
    report("cut-off answer", reply["finish_reason"] == "length", (reply["finish_reason"], reply["message"]["content"]))
    text, finish = streamed_chat(token, count, 32)
    report("cut-off stream", finish == "length" and text.startswith("1"), (finish, text))
    cut = call("POST", "/v1/responses", token, {"input": count, "max_output_tokens": 32, "temperature": 0})
    report("cut-off response", cut["status"] == "incomplete" and cut["incomplete_details"]["reason"] == "max_output_tokens", (cut["status"], cut["incomplete_details"]))
    call("DELETE", f"/v1/responses/{cut['id']}", token)

    question = {"type": "input_text", "text": "Write down the exact words that are spoken."}
    for path, words in options.speech:
        reply = chat(token, [speech_part(path), {"type": "text", "text": question["text"]}], max_tokens=48)["choices"][0]["message"]["content"]
        report(f"speech: {words}", heard(reply, words), repr(reply))
    if options.speech:
        path, words = options.speech[0]
        first = call("POST", "/v1/responses", token, {"temperature": 0, "max_output_tokens": 48, "input": [{"role": "user", "content": [
            speech_part(path), {"type": "input_text", "text": "Listen to this recording. Say only OK."}]}]})
        chat(token, "Say hello.", max_tokens=16)
        began = time.monotonic()
        again = call("POST", "/v1/responses", token, {"previous_response_id": first["id"], "input": [{"role": "user", "content": question["text"]}]})
        report("speech after another chat", heard(again["output_text"], words), (repr(again["output_text"]), f"{time.monotonic() - began:.1f} s"))
        call("DELETE", f"/v1/responses/{again['id']}", token)

    vectors = [item["embedding"] for item in call("POST", "/v1/embeddings", token, {
        "model": "embeddinggemma-2-text-270m", "input": ["I bought coffee", "I paid for an espresso", "The train is late"]})["data"]]

    def likeness(a: list[float], b: list[float]) -> float:
        return sum(x * y for x, y in zip(a, b)) / (sum(x * x for x in a) * sum(y * y for y in b)) ** 0.5

    near, far = likeness(vectors[0], vectors[1]), likeness(vectors[0], vectors[2])
    report("embeddings", near > far, f"{len(vectors[0])} numbers; coffee and espresso {near:.2f}, coffee and train {far:.2f}")
    raise SystemExit(failures > 0)


if __name__ == "__main__":
    main()
