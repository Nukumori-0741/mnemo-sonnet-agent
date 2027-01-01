"""Mnemo Desktop sidecar：本地 HTTP 服务，真接 sea/ 核心。

只绑 127.0.0.1。Tauri 壳启动时拉起本进程，前端经 HTTP 调用；
无壳时也可直接 `python desktop/sidecar/server.py` 后浏览器打开。
数据目录：MNEMO_DESKTOP_DATA 环境变量，默认 ~/.mnemo-desktop
模型渠道：settings.json 里配 base_url/model/api_key（OpenAI 兼容，
本地 Gemma 走 llama-server/Ollama 等本地端点）；未配时用规则/Mock
后端跑通 Agent 轨迹，UI 明说，不假装有模型。
"""
from __future__ import annotations

import json
import os
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]  # 仓库根，sea/ 在此
sys.path.insert(0, str(ROOT))
UI_DIR = Path(__file__).resolve().parents[1] / "ui"
DATA = Path(os.environ.get("MNEMO_DESKTOP_DATA",
                           Path.home() / ".mnemo-desktop"))
PORT = int(os.environ.get("MNEMO_DESKTOP_PORT", "18765"))

from sea.agent.react import ReActAgent          # noqa: E402
from sea.evolution.loop import EvolutionLoop    # noqa: E402
from sea.guard import sanitize_tool_output      # noqa: E402
from sea.memory.memory_engine import MemoryEngine  # noqa: E402
from sea.model.api import APIBackend            # noqa: E402
from sea.model.base import MockBackend          # noqa: E402
from sea.types import Skill                     # noqa: E402

_lock = threading.Lock()
_mem = MemoryEngine(root=str(DATA / "memory"))
_evo = EvolutionLoop(root=str(DATA / "evolution"))
_sessions_path = DATA / "sessions.json"
_settings_path = DATA / "settings.json"
DATA.mkdir(parents=True, exist_ok=True)


def _load_json(p: Path, default):
    try:
        return json.loads(p.read_text(encoding="utf-8"))
    except Exception:
        return default


def _save_json(p: Path, obj):
    p.write_text(json.dumps(obj, ensure_ascii=False, indent=1),
                 encoding="utf-8")


def settings():
    return _load_json(_settings_path, {
        "base_url": "", "model": "", "api_key": "",
        "sleep_time": "03:00", "sleep_enabled": True})


def backend():
    s = settings()
    if s.get("base_url") and s.get("model"):
        return APIBackend(model=s["model"], api_key=s.get("api_key") or None,
                          base_url=s["base_url"]), "api"
    return MockBackend(), "mock（未配模型渠道，规则后端）"


def item_dict(it):
    return {"id": it.id, "text": it.text, "layer": it.layer.value,
            "kind": it.kind, "salience": it.salience,
            "ts": it.ts, "status": getattr(it, "status", "current")}


def skill_dict(sk):
    return {"name": sk.name, "description": sk.description,
            "status": getattr(sk, "status", "active"),
            "success": sk.success, "failure": sk.failure}


def state():
    _, bname = backend()
    sessions = _load_json(_sessions_path, [])
    skills = []
    try:
        skills = [skill_dict(s) for s in _mem.skills.skills.values()] \
            if hasattr(_mem.skills, "skills") else []
    except Exception:
        skills = []
    return {"version": "0.3.0", "backend": bname,
            "memory_count": len(_mem.items),
            "memories": [item_dict(i) for i in
                         list(_mem.items.values())[-50:]][::-1],
            "skills": skills,
            "sessions": sessions[-30:][::-1],
            "settings": {**settings(), "api_key": "•••" if settings().get("api_key") else ""}}


def run_agent(task: str):
    be, bname = backend()
    agent = ReActAgent(be, memory=_mem, name="desktop")
    traj = agent.run(task)
    events = []
    for e in getattr(traj, "events", []):
        events.append({"type": getattr(e.type, "value", str(e.type)),
                       "content": str(getattr(e, "content", ""))[:2000]})
    answer = getattr(traj, "final_answer", "") or getattr(traj, "answer", "")
    score = getattr(traj, "score", None)
    sess = {"id": getattr(traj, "id", str(int(time.time()))),
            "task": task, "answer": str(answer), "score": score,
            "backend": bname, "events": events, "ts": time.time()}
    sessions = _load_json(_sessions_path, [])
    sessions.append(sess)
    _save_json(_sessions_path, sessions[-100:])
    try:
        _evo.collect_trajectories([traj])
    except Exception:
        pass
    return sess


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def _send(self, code, body, ctype="application/json; charset=utf-8"):
        data = body if isinstance(body, bytes) else \
            json.dumps(body, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if self.path in ("/", "/index.html"):
            f = UI_DIR / "index.html"
            return self._send(200, f.read_bytes(),
                              "text/html; charset=utf-8")
        if self.path == "/api/state":
            with _lock:
                return self._send(200, state())
        return self._send(404, {"error": "not found"})

    def do_POST(self):
        try:
            n = int(self.headers.get("Content-Length", 0))
            req = json.loads(self.rfile.read(n) or b"{}")
        except Exception:
            req = {}
        p = self.path
        try:
            with _lock:
                if p == "/api/memory/remember":
                    text = sanitize_tool_output(str(req.get("text", "")))
                    it = _mem.remember(text)
                    return self._send(200, item_dict(it))
                if p == "/api/memory/recall":
                    hits = _mem.recall(str(req.get("query", "")), top_k=8)
                    return self._send(200, [
                        {"score": h.score, **item_dict(h.item)}
                        for h in hits])
                if p == "/api/memory/supersede":
                    it = _mem.supersede(str(req["id"]),
                                        str(req.get("text", "")))
                    return self._send(200, item_dict(it))
                if p == "/api/memory/sleep":
                    return self._send(200, {"result": str(_mem.sleep())})
                if p == "/api/skills/propose":
                    sk = Skill(name=str(req["name"]),
                               description=str(req.get("description", "")),
                               code=str(req.get("code", "")),
                               tests=str(req.get("tests", "")))
                    _mem.skills.propose_draft(sk)
                    return self._send(200, skill_dict(sk))
                if p == "/api/skills/approve":
                    ok, msg = _mem.skills.approve(str(req["name"]))
                    return self._send(200, {"ok": ok, "msg": msg})
                if p == "/api/skills/reject":
                    return self._send(200,
                                      {"ok": _mem.skills.reject(str(req["name"]))})
                if p == "/api/skills/execute":
                    out, msg = _mem.skills.execute(
                        str(req["name"]), **(req.get("args") or {}))
                    return self._send(200, {"out": str(out), "msg": msg})
                if p == "/api/agent/run":
                    return self._send(200, run_agent(str(req.get("task", ""))))
                if p == "/api/evolution/sft":
                    trajs = _evo.collect_trajectories([])
                    return self._send(200, {"collected": len(trajs)})
                if p == "/api/settings":
                    cur = settings()
                    for k in ("base_url", "model", "sleep_time"):
                        if k in req:
                            cur[k] = str(req[k])
                    if req.get("api_key"):
                        cur["api_key"] = str(req["api_key"])
                    if "sleep_enabled" in req:
                        cur["sleep_enabled"] = bool(req["sleep_enabled"])
                    _save_json(_settings_path, cur)
                    return self._send(200, {"ok": True})
            return self._send(404, {"error": "not found"})
        except Exception as e:  # 如实报错，不吞
            return self._send(500, {"error": f"{type(e).__name__}: {e}"})


def _sleep_scheduler():
    """定时 sleep：每分钟查一次，到点跑记忆整理（托盘常驻时生效）。"""
    last = ""
    while True:
        time.sleep(60)
        s = settings()
        if not s.get("sleep_enabled", True):
            continue
        now = time.strftime("%H:%M")
        today = time.strftime("%Y-%m-%d")
        if now == s.get("sleep_time", "03:00") and last != today:
            last = today
            with _lock:
                try:
                    _mem.sleep()
                except Exception as e:
                    print(f"[sleep] {e}", file=sys.stderr)


if __name__ == "__main__":
    threading.Thread(target=_sleep_scheduler, daemon=True).start()
    srv = ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
    print(f"mnemo-desktop sidecar http://127.0.0.1:{PORT} data={DATA}",
          flush=True)
    srv.serve_forever()
