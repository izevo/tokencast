#!/usr/bin/env python3
"""
TokenCast phone-server test harness. Runs on the laptop, talks to the phone over Wi-Fi.

  python3 bench.py --base http://PHONE_IP:8080 --key sk-tc-...            # API tests only
  python3 bench.py --base ... --key ... --adb SERIAL --models a,b --minutes 25   # full matrix

With --adb the script also restarts the server with each model / speed-boost setting
and records the phone's temperature, thermal state and big-core clock over time.
Results: results/<timestamp>.json and a printed summary.
"""
import argparse, json, os, re, subprocess, sys, tempfile, textwrap, time, urllib.request, urllib.error

A = None
LOG = []

def say(*a):
    s = " ".join(str(x) for x in a)
    print(time.strftime("%H:%M:%S"), s, flush=True)

# ---------------- HTTP ----------------

def req(path, body=None, key="__default__", timeout=600, stream=False):
    key = A.key if key == "__default__" else key
    h = {"Content-Type": "application/json"}
    if key: h["Authorization"] = "Bearer " + key
    r = urllib.request.Request(A.base + path, data=json.dumps(body).encode() if body is not None else None, headers=h)
    try:
        resp = urllib.request.urlopen(r, timeout=timeout)
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode(errors="replace")
    if stream: return resp.status, resp
    return resp.status, json.loads(resp.read().decode() or "null")

def chat(messages, max_tokens=256, tools=None, temperature=0.2, **extra):
    body = {"model": A.model or "x", "messages": messages, "max_tokens": max_tokens, "temperature": temperature,
            "chat_template_kwargs": {"enable_thinking": False}}
    if tools: body["tools"] = tools
    body.update(extra)
    t0 = time.time()
    code, r = req("/v1/chat/completions", body)
    wall = time.time() - t0
    if code != 200: raise RuntimeError(f"HTTP {code}: {str(r)[:300]}")
    t = r.get("timings", {})
    return r, {"wall_s": round(wall, 2), "prompt_n": t.get("prompt_n"), "prompt_tps": t.get("prompt_per_second"),
               "gen_n": t.get("predicted_n"), "gen_tps": t.get("predicted_per_second"),
               "draft_n": t.get("draft_n"), "draft_accepted": t.get("draft_n_accepted")}

def ttft(prompt, max_tokens=64):
    body = {"model": A.model or "x", "messages": [{"role": "user", "content": prompt}], "max_tokens": max_tokens,
            "stream": True, "chat_template_kwargs": {"enable_thinking": False}}
    t0 = time.time(); code, resp = req("/v1/chat/completions", body, stream=True)
    if code != 200: return None
    first = None
    for line in resp:
        if line.startswith(b"data: ") and b'"content"' in line and first is None:
            first = time.time() - t0
        if line.strip() == b"data: [DONE]": break
    return round(first, 2) if first else None

def wait_ready(timeout=240):
    t0 = time.time()
    while time.time() - t0 < timeout:
        try:
            code, _ = req("/health", key=None, timeout=3)
            if code == 200: return round(time.time() - t0, 1)
        except Exception: pass
        time.sleep(1)
    raise RuntimeError("server did not come up")

# ---------------- phone (adb) ----------------

def adb(*args):
    return subprocess.run(["adb", "-s", A.adb, *args], capture_output=True, text=True, timeout=30).stdout

def phone_stats():
    if not A.adb: return {}
    s = {}
    try:
        b = adb("shell", "dumpsys", "battery")
        m = re.search(r"temperature: (\d+)", b); s["battery_c"] = int(m.group(1)) / 10 if m else None
        m = re.search(r"level: (\d+)", b); s["battery_pct"] = int(m.group(1)) if m else None
        t = adb("shell", "dumpsys", "thermalservice")
        m = re.search(r"Thermal Status: (\d+)", t); s["thermal_status"] = int(m.group(1)) if m else None
        f = adb("shell", "cat /sys/devices/system/cpu/cpu7/cpufreq/scaling_cur_freq").strip()
        s["cpu7_mhz"] = int(f) // 1000 if f.isdigit() else None
    except Exception as e:
        s["err"] = str(e)
    return s

def restart(model, spec):
    say(f"restart server: model={model} speed_boost={spec}")
    adb("shell", "am", "start-foreground-service", "-n", "dev.tokencast/.ServerService", "-a", "dev.tokencast.START",
        "--es", "model", model, "--es", "key", A.key, "--ez", "spec", "true" if spec else "false",
        "--ez", "lan", "true", "--ei", "threads", str(A.threads), "--ei", "ctx", str(A.ctx))
    t0 = time.time()
    while time.time() - t0 < 15:  # wait for the old server to go away first
        try:
            if req("/health", key=None, timeout=2)[0] != 200: break
        except Exception: break
        time.sleep(0.3)
    wait_ready(); ready = round(time.time() - t0, 1)
    say(f"  ready after {ready}s")
    return ready

# ---------------- tests ----------------

CODE_FILE = textwrap.dedent('''\
    import json
    from dataclasses import dataclass, field


    @dataclass
    class Item:
        name: str
        price: float
        qty: int = 1


    @dataclass
    class Cart:
        items: list = field(default_factory=list)
        discount: float = 0.0

        def add(self, name, price, qty=1):
            for it in self.items:
                if it.name == name:
                    it.qty += qty
                    return it
            item = Item(name, price, qty)
            self.items.append(item)
            return item

        def remove(self, name):
            self.items = [i for i in self.items if i.name != name]

        def subtotal(self):
            return sum(i.price for i in self.items)

        def total(self):
            sub = self.subtotal()
            return round(sub - sub * self.discount, 2)

        def to_json(self):
            return json.dumps({"items": [i.__dict__ for i in self.items], "discount": self.discount})


    def load(text):
        data = json.loads(text)
        cart = Cart(discount=data.get("discount", 0.0))
        for i in data["items"]:
            cart.add(i["name"], i["price"], i["qty"])
        return cart
    ''')

TEST_FILE = textwrap.dedent('''\
    from cart import Cart, load

    c = Cart()
    c.add("pen", 2.0, 3)
    c.add("book", 10.0)
    assert c.subtotal() == 16.0, c.subtotal()
    c.discount = 0.25
    assert c.total() == 12.0, c.total()
    c2 = load(c.to_json())
    assert c2.total() == 12.0
    c.remove("pen")
    assert c.subtotal() == 10.0
    print("ALL TESTS PASSED")
    ''')

def test_auth():
    out = {}
    out["no_key"] = req("/v1/models", key=None)[0]
    out["wrong_key"] = req("/v1/models", key="sk-wrong-key-123456")[0]
    code, r = req("/v1/models")
    out["right_key"] = code
    out["models"] = [m.get("id") for m in (r.get("data") or [])] if code == 200 else None
    out["chat_no_key"] = req("/v1/chat/completions", {"messages": [{"role": "user", "content": "hi"}], "max_tokens": 4}, key=None)[0]
    return out

def test_short_chat(n=3):
    rs = []
    for i in range(n):
        _, m = chat([{"role": "user", "content": "Explain in about 120 words why the sky is blue."}], max_tokens=180)
        rs.append(m)
    return rs

def test_prefill():
    rs = []
    para = "The quick brown fox jumps over the lazy dog while the engineer reviews the pull request. "
    for reps in (20, 80, 200):
        _, m = chat([{"role": "user", "content": para * reps + "\nSummarise the text above in one sentence."}], max_tokens=40)
        m["approx_prompt_words"] = reps * len(para.split()); rs.append(m)
    return rs

def test_code_edit():
    """Copy-heavy: rewrite the whole file with one fix. This is where speed boost should help."""
    prompt = ("Here is cart.py:\n```python\n" + CODE_FILE + "```\n"
              "Bug: subtotal() ignores qty. Output the COMPLETE corrected file in one ```python block, nothing else.")
    r, m = chat([{"role": "user", "content": prompt}], max_tokens=700, temperature=0)
    txt = r["choices"][0]["message"].get("content") or ""
    code = re.search(r"```(?:python)?\n(.*?)```", txt, re.S)
    m["fixed"] = False
    if code:
        d = tempfile.mkdtemp(prefix="tokencast-edit-")
        open(os.path.join(d, "cart.py"), "w").write(code.group(1)); open(os.path.join(d, "test_cart.py"), "w").write(TEST_FILE)
        pr = subprocess.run([sys.executable, "test_cart.py"], cwd=d, capture_output=True, text=True, timeout=30)
        m["fixed"] = "ALL TESTS PASSED" in pr.stdout
    return m

TOOLS = [
    {"type": "function", "function": {"name": "read_file", "description": "Read a file from the project",
        "parameters": {"type": "object", "properties": {"path": {"type": "string"}}, "required": ["path"]}}},
    {"type": "function", "function": {"name": "replace_in_file", "description": "Replace an exact snippet of text in a file with new text",
        "parameters": {"type": "object", "properties": {"path": {"type": "string"}, "old": {"type": "string"}, "new": {"type": "string"}},
                       "required": ["path", "old", "new"]}}},
    {"type": "function", "function": {"name": "run_tests", "description": "Run the project's tests and return the output",
        "parameters": {"type": "object", "properties": {}}}},
    {"type": "function", "function": {"name": "done", "description": "Call when the task is finished",
        "parameters": {"type": "object", "properties": {"summary": {"type": "string"}}, "required": ["summary"]}}},
]

def test_tool_calls(n=5):
    """Same vague request, once letting the model choose (auto) and once forcing a tool call (required)."""
    out = {}
    for mode in ("auto", "required"):
        ok = 0
        for i in range(n):
            r, m = chat([{"role": "system", "content": "You are a coding agent. Use tools."},
                         {"role": "user", "content": "Open cart.py so we can look at it."}], max_tokens=120, tools=TOOLS,
                        temperature=0.3, tool_choice=mode)
            tc = r["choices"][0]["message"].get("tool_calls") or []
            ok += bool(tc) and tc[0]["function"]["name"] == "read_file" and "cart.py" in tc[0]["function"].get("arguments", "")
        out[mode] = ok
    out["of"] = n
    return out

def test_agent(max_steps=12):
    """Real mini agent loop: the model must find and fix the bug using tools; tests decide success."""
    d = tempfile.mkdtemp(prefix="tokencast-agent-")
    open(os.path.join(d, "cart.py"), "w").write(CODE_FILE)
    open(os.path.join(d, "test_cart.py"), "w").write(TEST_FILE)
    msgs = [{"role": "system", "content": "You are a coding agent working in a small Python project (cart.py, test_cart.py). "
             "Every reply must be exactly one tool call. Read files before editing. Fix bugs with replace_in_file using exact text copied from the file. "
             "Run tests after changes. Call done when tests pass."},
            {"role": "user", "content": "The tests in test_cart.py fail. Find the bug in cart.py and fix it."}]
    t0 = time.time(); steps = []; passed = False
    for step in range(max_steps):
        r, m = chat(msgs, max_tokens=400, tools=TOOLS, temperature=0.2, tool_choice="required")
        msg = r["choices"][0]["message"]; steps.append(m)
        calls = msg.get("tool_calls") or []
        msgs.append({"role": "assistant", "content": msg.get("content") or "", **({"tool_calls": calls} if calls else {})})
        if not calls or any(c["function"]["name"] == "done" for c in calls):
            break
        for c in calls:
            name = c["function"]["name"]
            try: args = json.loads(c["function"].get("arguments") or "{}")
            except Exception: args = {}
            if name == "read_file":
                p = os.path.join(d, os.path.basename(args.get("path", "")))
                out = open(p).read() if os.path.exists(p) else "error: no such file"
            elif name == "replace_in_file":
                p = os.path.join(d, os.path.basename(args.get("path", "")))
                src = open(p).read() if os.path.exists(p) else ""
                if args.get("old") and args["old"] in src:
                    open(p, "w").write(src.replace(args["old"], args.get("new", ""), 1)); out = "ok, replaced"
                else: out = "error: old text not found exactly"
            elif name == "run_tests":
                pr = subprocess.run([sys.executable, "test_cart.py"], cwd=d, capture_output=True, text=True, timeout=30)
                out = (pr.stdout + pr.stderr)[-800:]
                if "ALL TESTS PASSED" in pr.stdout: passed = True
            elif name == "done": out = "ok"
            else: out = "error: unknown tool"
            msgs.append({"role": "tool", "tool_call_id": c.get("id", "0"), "content": out})
        if passed: break
    pr = subprocess.run([sys.executable, "test_cart.py"], cwd=d, capture_output=True, text=True, timeout=30)
    passed = "ALL TESTS PASSED" in pr.stdout
    return {"passed": passed, "steps": len(steps), "seconds": round(time.time() - t0, 1),
            "avg_gen_tps": round(sum((s["gen_tps"] or 0) for s in steps) / max(len(steps), 1), 1), "step_metrics": steps}

def test_sustained(minutes):
    rs = []; t_end = time.time() + minutes * 60; t0 = time.time()
    while time.time() < t_end:
        _, m = chat([{"role": "user", "content": "Write a detailed 300-word story about a robot learning to paint."}], max_tokens=300, temperature=0.8)
        m["t_min"] = round((time.time() - t0) / 60, 2); m.update(phone_stats()); rs.append(m)
        say(f"  sustained t={m['t_min']}min gen={m['gen_tps']:.1f} tok/s  temp={m.get('battery_c')}C thermal={m.get('thermal_status')} cpu7={m.get('cpu7_mhz')}MHz")
    return rs

def run_suite(label, quick):
    say(f"== suite: {label}")
    res = {"label": label, "phone_before": phone_stats()}
    res["ttft_s"] = ttft("Say hello in five words."); say("  first-token latency", res["ttft_s"], "s")
    res["short_chat"] = test_short_chat(2 if quick else 3)
    say("  chat gen tok/s:", [round(m["gen_tps"], 1) for m in res["short_chat"]])
    res["prefill"] = test_prefill(); say("  prompt tok/s:", [(m["prompt_n"], round(m["prompt_tps"], 1)) for m in res["prefill"]])
    res["code_edit"] = test_code_edit(); say("  code edit:", {k: res["code_edit"][k] for k in ("gen_n", "gen_tps", "draft_n", "draft_accepted", "fixed", "wall_s")})
    res["tool_calls"] = test_tool_calls(3 if quick else 5); say(f"  valid tool calls: model-chooses {res['tool_calls']['auto']}/{res['tool_calls']['of']}, forced {res['tool_calls']['required']}/{res['tool_calls']['of']}")
    if not quick:
        res["agent"] = test_agent(); say("  agent:", {k: res["agent"][k] for k in ("passed", "steps", "seconds", "avg_gen_tps")})
    res["phone_after"] = phone_stats()
    return res

def main():
    global A
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", required=True); ap.add_argument("--key", required=True)
    ap.add_argument("--adb"); ap.add_argument("--models", default="")
    ap.add_argument("--model", default=""); ap.add_argument("--minutes", type=float, default=0)
    ap.add_argument("--threads", type=int, default=2); ap.add_argument("--ctx", type=int, default=4096)
    ap.add_argument("--quick", action="store_true"); ap.add_argument("--no-spec-matrix", action="store_true")
    A = ap.parse_args(); A.base = A.base.rstrip("/").removesuffix("/v1")
    out = {"started": time.strftime("%Y-%m-%d %H:%M:%S"), "base": A.base, "suites": []}
    models = [m for m in A.models.split(",") if m]
    if A.adb and models:
        for i, model in enumerate(models):
            for spec in ([False] if A.no_spec_matrix else [False, True]):
                out.setdefault("load_s", {})[f"{model} spec={spec}"] = restart(model, spec)
                A.model = model
                s = run_suite(f"{model} | speed boost {'on' if spec else 'off'}", A.quick)
                if i == 0 and not spec: s["auth"] = test_auth(); say("  auth:", s["auth"])
                out["suites"].append(s)
        if A.minutes:
            restart(models[0], False); A.model = models[0]
            say(f"== sustained {A.minutes} min on {models[0]}")
            out["sustained"] = {"model": models[0], "runs": test_sustained(A.minutes)}
    else:
        wait_ready()
        s = run_suite("current server", A.quick); s["auth"] = test_auth(); say("  auth:", s["auth"]); out["suites"].append(s)
        if A.minutes: out["sustained"] = {"model": A.model, "runs": test_sustained(A.minutes)}
    out["finished"] = time.strftime("%Y-%m-%d %H:%M:%S")
    os.makedirs("results", exist_ok=True)
    path = os.path.join("results", time.strftime("%Y%m%d-%H%M%S") + ".json")
    json.dump(out, open(path, "w"), indent=1); say("saved", path)

if __name__ == "__main__":
    main()
