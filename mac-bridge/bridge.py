#!/usr/bin/env python3
"""
FlipCharm <-> MacBook Antigravity Bridge Server (v8.2, zero external pip deps).
- Dual access: USB reverse (127.0.0.1:8765), LAN Wi-Fi, and Tailscale (100.x.x.x:8765) for outside-home control.
- Proactive Push & Human-in-the-Loop Approvals via ntfy.sh + /events + /approve.
- Structured Voice Capture (/capture) -> Markdown notes with action items + Active Memory (/memory).
"""
import json
import os
import secrets
import socket
import subprocess
import threading
import time
import urllib.error
import urllib.request
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

LS_ADDR = os.environ.get("ANTIGRAVITY_LS_ADDRESS", "").strip()
CSRF_TOKEN = os.environ.get("ANTIGRAVITY_CSRF_TOKEN", "").strip()
BRAIN_DIR = Path.home() / ".gemini" / "antigravity" / "brain"
BASE_DIR = Path("/Users/ady/.gemini/antigravity/scratch/flip-charm")
MEMO_FILE = BASE_DIR / "mac_memos.md"
NOTES_DIR = BASE_DIR / "mac-bridge" / "notes"
MEMORY_FILE = BASE_DIR / "mac-bridge" / "active_memory.json"
CONFIG_FILE = Path.home() / ".flipcharm_bridge.json"
PORT = int(os.environ.get("FLIPCHARM_BRIDGE_PORT", "8765"))

STATE_LOCK = threading.Lock()
EVENTS = []  # [{"id": int, "ts": str, "title": str, "message": str, "requireApproval": bool, "requestId": str}]
NEXT_EVENT_ID = 1
APPROVALS = {}  # request_id -> {"title", "message", "status": "pending"|"approved"|"rejected", "ts"}


def load_or_create_config() -> dict:
    cfg = {}
    if CONFIG_FILE.exists():
        try:
            cfg = json.loads(CONFIG_FILE.read_text(encoding="utf-8"))
        except Exception:
            cfg = {}
    if not cfg.get("ntfy_topic"):
        cfg["ntfy_topic"] = f"flipcharm-{secrets.token_hex(5)}"
    if not cfg.get("digest_time"):
        cfg["digest_time"] = "08:00"
    if not cfg.get("digest_city"):
        cfg["digest_city"] = "Seoul"
    try:
        CONFIG_FILE.write_text(json.dumps(cfg, indent=2, ensure_ascii=False), encoding="utf-8")
    except Exception:
        pass
    return cfg


BRIDGE_CFG = load_or_create_config()
NTFY_TOPIC = os.environ.get("FLIPCHARM_NTFY_TOPIC", BRIDGE_CFG.get("ntfy_topic", "")).strip()
DIGEST_TIME = str(BRIDGE_CFG.get("digest_time", "08:00")).strip()
LAST_DIGEST_DATE = ""


def detect_tailscale_ip() -> str:
    for cmd in (
        ["/Applications/Tailscale.app/Contents/MacOS/Tailscale", "ip", "-4"],
        ["tailscale", "ip", "-4"],
    ):
        try:
            out = subprocess.check_output(cmd, stderr=subprocess.DEVNULL, text=True, timeout=2.0).strip()
            for line in out.splitlines():
                line = line.strip()
                if line.startswith("100."):
                    return line
        except Exception:
            continue
    return ""


def detect_lan_ip() -> str:
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        ip = s.getsockname()[0]
        s.close()
        return ip
    except Exception:
        return "172.30.1.91"


def load_memory() -> dict:
    if MEMORY_FILE.exists():
        try:
            return json.loads(MEMORY_FILE.read_text(encoding="utf-8"))
        except Exception:
            pass
    return {"recent_tasks": [], "recent_notes": [], "open_todos": []}


def save_memory(mem: dict):
    MEMORY_FILE.parent.mkdir(parents=True, exist_ok=True)
    MEMORY_FILE.write_text(json.dumps(mem, indent=2, ensure_ascii=False), encoding="utf-8")


def record_task_memory(title: str, summary: str):
    with STATE_LOCK:
        mem = load_memory()
        tasks = mem.get("recent_tasks", [])
        tasks.insert(0, {
            "ts": datetime.now().strftime("%m/%d %H:%M"),
            "title": title[:60],
            "summary": summary[:220],
        })
        mem["recent_tasks"] = tasks[:6]
        save_memory(mem)


def build_memory_briefing() -> dict:
    with STATE_LOCK:
        mem = load_memory()
    lines = []
    tasks = mem.get("recent_tasks", [])
    todos = mem.get("open_todos", [])
    notes = mem.get("recent_notes", [])
    if tasks:
        t0 = tasks[0]
        lines.append(f"최근 맥북 작업({t0['ts']}): {t0['title']} -> {t0['summary'][:100]}")
    if todos:
        lines.append("열린 할 일: " + "; ".join(todos[:5]))
    if notes:
        lines.append("최근 메모: " + "; ".join(f"{n['title']}({n['ts']})" for n in notes[:3]))
    briefing = " | ".join(lines)
    latest_result = ""
    if tasks:
        latest_result = f"{tasks[0]['title']}: {tasks[0]['summary'][:90]}"
    elif notes:
        latest_result = f"메모: {notes[0]['title']}"
    return {
        "ok": True,
        "briefing": briefing[:550],
        "latestResult": latest_result,
        "openTodosCount": len(todos),
        "memory": mem,
    }


def push_proactive_event(title: str, message: str, require_approval: bool = False, request_id: str = "") -> dict:
    global NEXT_EVENT_ID
    ts = datetime.now().strftime("%H:%M")
    if require_approval and not request_id:
        request_id = f"req-{secrets.token_hex(4)}"
    with STATE_LOCK:
        ev = {
            "id": NEXT_EVENT_ID,
            "ts": ts,
            "title": title,
            "message": message,
            "requireApproval": require_approval,
            "requestId": request_id,
        }
        NEXT_EVENT_ID += 1
        EVENTS.append(ev)
        if len(EVENTS) > 30:
            del EVENTS[:-30]
        if require_approval and request_id:
            APPROVALS[request_id] = {
                "requestId": request_id,
                "title": title,
                "message": message,
                "status": "pending",
                "ts": ts,
            }

    # Fire-and-forget push to ntfy.sh so Watch/Flip gets it even outside home Wi-Fi
    if NTFY_TOPIC:
        threading.Thread(target=_send_ntfy, args=(ev,), daemon=True).start()
    return ev


def _send_ntfy(ev: dict):
    try:
        payload = json.dumps(ev, ensure_ascii=False).encode("utf-8")
        req = urllib.request.Request(
            f"https://ntfy.sh/{NTFY_TOPIC}",
            data=payload,
            method="POST",
            headers={
                "Title": ev["title"].encode("utf-8").decode("latin-1", errors="ignore") or "FlipCharm",
                "Priority": "high" if ev.get("requireApproval") else "default",
                "Tags": "robot" if not ev.get("requireApproval") else "warning",
            },
        )
        with urllib.request.urlopen(req, timeout=6.0) as resp:
            resp.read()
    except Exception as e:
        print(f"[FlipCharm-Bridge] ntfy push warning: {e}", flush=True)


def call_ag_api(method: str, payload: dict, timeout: float = 15.0) -> dict:
    if not LS_ADDR or not CSRF_TOKEN:
        raise RuntimeError("ANTIGRAVITY_LS_ADDRESS or ANTIGRAVITY_CSRF_TOKEN not set")
    url = f"http://{LS_ADDR}/product.v1.ConversationService/{method}"
    data = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=data,
        method="POST",
        headers={
            "Content-Type": "application/json",
            "Connect-Protocol-Version": "1",
            "x-antigravity-csrf-token": CSRF_TOKEN,
        },
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def extract_latest_reply(conv_id: str) -> str:
    transcript = BRAIN_DIR / conv_id / ".system_generated" / "logs" / "transcript.jsonl"
    if not transcript.exists():
        return ""
    last_planner = ""
    last_fallback = ""
    try:
        with transcript.open("r", encoding="utf-8", errors="ignore") as f:
            for line in f:
                line = line.strip()
                if not line:
                    continue
                try:
                    obj = json.loads(line)
                except Exception:
                    continue
                src = str(obj.get("source", "")).upper()
                typ = str(obj.get("type", "")).upper()
                content = obj.get("content")
                if src == "MODEL" and typ == "PLANNER_RESPONSE" and isinstance(content, str) and content.strip():
                    last_planner = content.strip()
                elif src == "MODEL" and isinstance(content, str) and content.strip() and typ != "GENERIC":
                    last_fallback = content.strip()
    except Exception:
        pass
    return last_planner or last_fallback


def fetch_seoul_weather_short() -> str:
    try:
        url = "https://api.open-meteo.com/v1/forecast?latitude=37.5665&longitude=126.9780&current=temperature_2m,weather_code&daily=temperature_2m_max,temperature_2m_min&timezone=Asia%2FSeoul&forecast_days=1"
        with urllib.request.urlopen(url, timeout=4.0) as resp:
            d = json.loads(resp.read().decode("utf-8"))
        cur = d.get("current", {})
        daily = d.get("daily", {})
        t = cur.get("temperature_2m")
        tmax = (daily.get("temperature_2m_max") or [None])[0]
        tmin = (daily.get("temperature_2m_min") or [None])[0]
        if t is not None and tmax is not None and tmin is not None:
            return f"서울 현재 {t:.0f}°C (최저 {tmin:.0f}° / 최고 {tmax:.0f}°)"
    except Exception:
        pass
    return ""


def build_daily_digest_text() -> str:
    parts = []
    w = fetch_seoul_weather_short()
    if w:
        parts.append(f"🌤 {w}")
    with STATE_LOCK:
        mem = load_memory()
    todos = mem.get("open_todos", [])
    if todos:
        parts.append("📝 할 일: " + ", ".join(todos[:3]))
    else:
        parts.append("📝 열린 할 일 없음")
    tasks = mem.get("recent_tasks", [])
    if tasks:
        parts.append(f"🖥 최근 맥북: {tasks[0]['title']}")
    return "\n".join(parts)


def daily_digest_scheduler():
    global LAST_DIGEST_DATE
    while True:
        time.sleep(30.0)
        try:
            now = datetime.now()
            today = now.strftime("%Y-%m-%d")
            hhmm = now.strftime("%H:%M")
            if hhmm == DIGEST_TIME and LAST_DIGEST_DATE != today:
                LAST_DIGEST_DATE = today
                msg = build_daily_digest_text()
                push_proactive_event(
                    title=f"☀️ 오늘의 브리핑 ({now.strftime('%m/%d')})",
                    message=msg,
                    require_approval=False,
                )
        except Exception:
            continue


def watch_long_task(cid: str, title: str):
    """Watches an ongoing Antigravity task and proactively pushes completion to Watch/Flip."""
    deadline = time.time() + 600.0
    while time.time() < deadline:
        time.sleep(4.0)
        try:
            g = call_ag_api("GetConversation", {"conversationId": cid})
            st = g.get("state", {})
            if st.get("runState") == "RUN_STATE_IDLE":
                reply = extract_latest_reply(cid) or st.get("summary", "") or "작업을 완료했습니다."
                short_reply = reply[:200] + ("…" if len(reply) > 200 else "")
                record_task_memory(title, short_reply)
                push_proactive_event(
                    title=f"맥북 작업 완료: {title[:22]}",
                    message=short_reply,
                    require_approval=False,
                )
                return
        except Exception:
            continue


class BridgeHandler(BaseHTTPRequestHandler):
    def _send_json(self, code: int, obj: dict):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _read_json(self) -> dict:
        length = int(self.headers.get("Content-Length", "0") or "0")
        raw = self.rfile.read(length) if length > 0 else b"{}"
        return json.loads(raw.decode("utf-8") or "{}")

    def log_message(self, fmt, *args):
        print(f"[FlipCharm-Bridge] {self.address_string()} - {fmt % args}", flush=True)

    def do_GET(self):
        parsed = urlparse(self.path)
        path = parsed.path

        if path in ("/ping", "/config"):
            ts_ip = detect_tailscale_ip()
            lan_ip = detect_lan_ip()
            self._send_json(200, {
                "ok": True,
                "host": "MacBook",
                "lsReady": bool(LS_ADDR and CSRF_TOKEN),
                "lanUrl": f"http://{lan_ip}:{PORT}",
                "tailscaleIp": ts_ip,
                "tailscaleUrl": f"http://{ts_ip}:{PORT}" if ts_ip else "",
                "ntfyTopic": NTFY_TOPIC,
            })
            return

        if path == "/memory":
            self._send_json(200, build_memory_briefing())
            return

        if path == "/events":
            qs = parse_qs(parsed.query)
            since = int((qs.get("since") or ["0"])[0] or "0")
            with STATE_LOCK:
                items = [e for e in EVENTS if e["id"] > since]
                latest_id = NEXT_EVENT_ID - 1
            self._send_json(200, {"ok": True, "latestId": latest_id, "events": items})
            return

        if path == "/pending":
            with STATE_LOCK:
                items = list(APPROVALS.values())
            self._send_json(200, {"ok": True, "approvals": items})
            return

        if path == "/status":
            try:
                res = call_ag_api("ListConversations", {"pageSize": 5, "tags": ["flipcharm"]})
                convs = res.get("conversations", [])
                if not convs:
                    self._send_json(200, {"ok": True, "summary": "아직 맥북 Antigravity에 보낸 FlipCharm 작업이 없습니다."})
                    return
                latest = convs[0]
                cid = latest.get("id", "")
                state = latest.get("state", {})
                run_state = state.get("runState", "RUN_STATE_IDLE")
                title = latest.get("annotations", {}).get("title") or state.get("summary") or "최근 작업"
                if run_state == "RUN_STATE_RUNNING":
                    self._send_json(200, {
                        "ok": True,
                        "status": "running",
                        "conversationId": cid,
                        "summary": f"맥북에서 '{title}' 작업을 아직 진행 중입니다.",
                    })
                    return
                reply = extract_latest_reply(cid)
                if len(reply) > 350:
                    reply = reply[:350] + "…"
                if reply:
                    record_task_memory(title, reply)
                summary = f"맥북 '{title}' 작업이 완료되었습니다. {reply}" if reply else f"맥북 '{title}' 작업이 완료되었습니다."
                self._send_json(200, {
                    "ok": True,
                    "status": "done",
                    "conversationId": cid,
                    "summary": summary,
                })
            except Exception as e:
                self._send_json(500, {"ok": False, "error": str(e)})
            return

        self._send_json(404, {"ok": False, "error": "Not found"})

    def do_POST(self):
        parsed = urlparse(self.path)
        path = parsed.path

        if path == "/memo":
            try:
                body = self._read_json()
                text = str(body.get("text", "")).strip()
                if not text:
                    self._send_json(400, {"ok": False, "error": "empty memo"})
                    return
                ts = datetime.now().strftime("%Y-%m-%d %H:%M")
                MEMO_FILE.parent.mkdir(parents=True, exist_ok=True)
                with MEMO_FILE.open("a", encoding="utf-8") as f:
                    f.write(f"- [{ts}] {text}\n")
                with STATE_LOCK:
                    mem = load_memory()
                    notes = mem.get("recent_notes", [])
                    notes.insert(0, {"ts": datetime.now().strftime("%m/%d %H:%M"), "title": text[:40], "category": "memo"})
                    mem["recent_notes"] = notes[:8]
                    save_memory(mem)
                self._send_json(200, {"ok": True, "reply": f"맥북 메모장에 저장했습니다: {text}"})
            except Exception as e:
                self._send_json(500, {"ok": False, "error": str(e)})
            return

        if path == "/capture":
            try:
                body = self._read_json()
                title = str(body.get("title", "")).strip() or "음성 캡처"
                content = str(body.get("content", "")).strip()
                category = str(body.get("category", "idea")).strip() or "idea"
                raw_actions = body.get("action_items", [])
                if isinstance(raw_actions, str):
                    actions = [a.strip() for a in raw_actions.replace("\n", ",").split(",") if a.strip()]
                elif isinstance(raw_actions, list):
                    actions = [str(a).strip() for a in raw_actions if str(a).strip()]
                else:
                    actions = []

                now = datetime.now()
                day_file = NOTES_DIR / f"{now.strftime('%Y-%m-%d')}.md"
                NOTES_DIR.mkdir(parents=True, exist_ok=True)
                block = [
                    f"\n## [{now.strftime('%H:%M')}] {title} `#{category}`",
                ]
                if content:
                    block.append(content)
                if actions:
                    block.append("\n### Action Items")
                    for a in actions:
                        block.append(f"- [ ] {a}")
                block.append("")
                with day_file.open("a", encoding="utf-8") as f:
                    f.write("\n".join(block) + "\n")

                with STATE_LOCK:
                    mem = load_memory()
                    notes = mem.get("recent_notes", [])
                    notes.insert(0, {
                        "ts": now.strftime("%m/%d %H:%M"),
                        "title": title[:50],
                        "category": category,
                    })
                    mem["recent_notes"] = notes[:8]
                    if actions:
                        todos = mem.get("open_todos", [])
                        for a in reversed(actions):
                            todos.insert(0, a[:80])
                        mem["open_todos"] = todos[:10]
                    save_memory(mem)

                todo_msg = f" 할 일 {len(actions)}건도 정리해 뒀어요." if actions else ""
                self._send_json(200, {
                    "ok": True,
                    "file": str(day_file),
                    "reply": f"맥북 노트에 '{title}' 항목으로 깔끔하게 정리해 저장했어요.{todo_msg}",
                })
            except Exception as e:
                self._send_json(500, {"ok": False, "error": str(e)})
            return

        if path == "/notify":
            try:
                body = self._read_json()
                title = str(body.get("title", "FlipCharm 알림")).strip()
                message = str(body.get("message", "")).strip()
                req_app = bool(body.get("require_approval", False))
                req_id = str(body.get("request_id", "")).strip()
                ev = push_proactive_event(title, message, req_app, req_id)
                self._send_json(200, {"ok": True, "event": ev, "ntfyTopic": NTFY_TOPIC})
            except Exception as e:
                self._send_json(500, {"ok": False, "error": str(e)})
            return

        if path == "/digest":
            try:
                now = datetime.now()
                msg = build_daily_digest_text()
                ev = push_proactive_event(
                    title=f"☀️ FlipCharm 브리핑 ({now.strftime('%m/%d %H:%M')})",
                    message=msg,
                    require_approval=False,
                )
                self._send_json(200, {"ok": True, "event": ev, "message": msg})
            except Exception as e:
                self._send_json(500, {"ok": False, "error": str(e)})
            return

        if path == "/approve":
            try:
                body = self._read_json()
                req_id = str(body.get("request_id", "")).strip()
                decision = str(body.get("decision", "approved")).strip().lower()
                if decision not in ("approved", "rejected", "approve", "reject"):
                    decision = "approved"
                norm = "approved" if decision.startswith("approve") else "rejected"
                with STATE_LOCK:
                    if req_id in APPROVALS:
                        APPROVALS[req_id]["status"] = norm
                        APPROVALS[req_id]["decidedAt"] = datetime.now().strftime("%H:%M:%S")
                    else:
                        APPROVALS[req_id or "latest"] = {
                            "requestId": req_id or "latest",
                            "status": norm,
                            "decidedAt": datetime.now().strftime("%H:%M:%S"),
                        }
                self._send_json(200, {"ok": True, "requestId": req_id, "status": norm})
            except Exception as e:
                self._send_json(500, {"ok": False, "error": str(e)})
            return

        if path == "/ask":
            try:
                body = self._read_json()
                prompt = str(body.get("prompt", "")).strip()
                wait_sec = float(body.get("wait_sec", 18.0))
                if not prompt:
                    self._send_json(400, {"ok": False, "error": "empty prompt"})
                    return

                short_title = "FlipCharm: " + (prompt[:28] + ("…" if len(prompt) > 28 else ""))
                wrapped_prompt = (
                    "[갤럭시 워치/플립 FlipCharm 음성 요청]\n"
                    "사용자가 워치 또는 커버 화면에서 음성으로 요청했습니다. "
                    "필요한 작업을 직접 수행한 뒤, 음성으로 읽기 좋게 마크다운/기호 없이 자연스러운 한국어 2~3문장으로 핵심 결과를 답변해 주세요.\n\n"
                    f"요청: {prompt}"
                )
                created = call_ag_api(
                    "CreateConversation",
                    {
                        "title": short_title,
                        "model": "flash",
                        "tags": ["flipcharm"],
                        "prompt": [{"text": wrapped_prompt}],
                    },
                )
                conv = created.get("conversation", {})
                cid = conv.get("id", "")
                if not cid:
                    self._send_json(500, {"ok": False, "error": "Failed to create conversation"})
                    return

                deadline = time.time() + max(2.0, min(25.0, wait_sec))
                time.sleep(1.5)
                while time.time() < deadline:
                    g = call_ag_api("GetConversation", {"conversationId": cid})
                    st = g.get("state", {})
                    if st.get("runState") == "RUN_STATE_IDLE":
                        reply = extract_latest_reply(cid)
                        if reply:
                            if len(reply) > 380:
                                reply = reply[:380] + "…"
                            record_task_memory(short_title, reply)
                            self._send_json(200, {
                                "ok": True,
                                "status": "done",
                                "conversationId": cid,
                                "reply": reply,
                            })
                            return
                        summary = st.get("summary", "")
                        final_r = f"맥북에서 작업을 마쳤습니다. {summary}".strip()
                        record_task_memory(short_title, final_r)
                        self._send_json(200, {
                            "ok": True,
                            "status": "done",
                            "conversationId": cid,
                            "reply": final_r,
                        })
                        return
                    time.sleep(1.2)

                # Long-running task: watch in background & proactively push to Watch when finished!
                threading.Thread(target=watch_long_task, args=(cid, short_title), daemon=True).start()
                self._send_json(200, {
                    "ok": True,
                    "status": "running",
                    "conversationId": cid,
                    "reply": "맥북 Antigravity에서 작업을 시작했어요. 끝나면 워치로 완료 알림을 바로 보내드릴게요!",
                })
            except Exception as e:
                self._send_json(500, {"ok": False, "error": str(e)})
            return

        self._send_json(404, {"ok": False, "error": "Not found"})


if __name__ == "__main__":
    ts_ip = detect_tailscale_ip()
    threading.Thread(target=daily_digest_scheduler, daemon=True).start()
    print(f"[FlipCharm-Bridge] Listening on 0.0.0.0:{PORT} -> Antigravity LS {LS_ADDR}", flush=True)
    print(f"[FlipCharm-Bridge] LAN={detect_lan_ip()} | Tailscale={ts_ip or 'stopped'} | ntfy={NTFY_TOPIC} | digest={DIGEST_TIME}", flush=True)
    server = ThreadingHTTPServer(("0.0.0.0", PORT), BridgeHandler)
    server.serve_forever()
