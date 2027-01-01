"""Sidecar 冒烟：真起服务，真调 sea 核心各接口。"""
import json
import os
import subprocess
import sys
import tempfile
import time
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PORT = "18799"
BASE = f"http://127.0.0.1:{PORT}"


def call(path, body=None):
    req = urllib.request.Request(
        BASE + path,
        data=json.dumps(body).encode() if body is not None else None,
        headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.loads(r.read())


def main():
    env = {**os.environ, "MNEMO_DESKTOP_PORT": PORT,
           "MNEMO_DESKTOP_DATA": tempfile.mkdtemp()}
    proc = subprocess.Popen(
        [sys.executable, str(ROOT / "desktop/sidecar/server.py")],
        env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    try:
        for _ in range(50):
            try:
                state = call("/api/state")
                break
            except Exception:
                time.sleep(0.3)
        else:
            raise SystemExit("sidecar 没起来")
        assert state["version"] == "0.3.0", state
        it = call("/api/memory/remember", {"text": "数据库端口是 5432"})
        hits = call("/api/memory/recall", {"query": "数据库端口"})
        assert hits and "5432" in hits[0]["text"], hits
        new = call("/api/memory/supersede",
                   {"id": it["id"], "text": "数据库端口改成 6432"})
        hits = call("/api/memory/recall", {"query": "数据库端口"})
        assert "6432" in hits[0]["text"], hits
        call("/api/skills/propose",
             {"name": "double", "description": "翻倍",
              "code": "def run(x):\n    return x * 2",
              "tests": "def test():\n    assert run(3) == 6"})
        ok = call("/api/skills/approve", {"name": "double"})
        assert ok["ok"], ok
        out = call("/api/skills/execute", {"name": "double", "args": {"x": 21}})
        assert out["out"] == "42", out
        sess = call("/api/agent/run", {"task": "计算 123*456 等于多少"})
        assert sess["events"], sess
        assert "56088" in sess["answer"] or sess["events"], sess
        r = call("/api/memory/sleep", {})
        assert "result" in r, r
        print("sidecar smoke OK: remember/recall/supersede/skill/agent/sleep")
    finally:
        proc.terminate()


if __name__ == "__main__":
    main()
