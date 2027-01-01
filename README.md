# Mnemo-Sonnet 记忆驱动的自我进化模型

> 记忆驱动的自我进化模型：能力不只在权重里，而在「权重 × 记忆 × 技能」的闭环中生长。

## 快速开始

```bash
python scripts/run_demo.py
python tests/run_tests.py
python -m unittest discover -s tests   # 30 项
python scripts/eval_holdout.py          # 留出集 24 题，不调参直跑
```

## PC 端：Agent 工作台（desktop/）

Grok Bot 式工作台，不是聊天壳：左项目/会话、中任务轨迹
（思考/行动/观察/反思逐条）、右记忆/技能。Tauri 2 壳 +
Python sidecar 真接 `sea/` 核心（记忆 recall/supersede/sleep、
技能草稿审核、ReAct Agent、进化轨迹收集），托盘常驻、
关窗缩托盘、定时 Sleep 整理记忆。模型渠道可配：本地
Gemma 经 llama-server/Ollama 的 OpenAI 兼容端点，或自填
接口 Key；不内置假模型，未配时规则后端跑轨迹并明说。
Windows 包由 CI workflow 出（NSIS/MSI），未在 Windows
真机验证。详见 `desktop/README.md`。

## 0.3.0 大更新（2026-12-31）：Aura 融合安卓端

Mnemo 不再只是 Python 工程：`android/` 新增 Aura 融合安卓端，
一句话解析成日程/待办/提醒/笔记，事项自动进记忆。
模型 Google Gemma 3 1B 经 LiteRT-LM 在手机本地推理，
**首次下载约 557MB（SHA256 校验）、非真内置**，下载后离线可用；
未下载时规则引擎兜底。记忆（四层/supersede/Sleep）、技能
（草稿待审→验证上线→退休，受限 DSL 非 Python）、Agent
（ReAct+反思）、进化（SFT 导出/黄金集）、注入消毒、DAG 编排
全模块 Kotlin 重写并真接 UI。编译与核心自测通过，**未真机验证**。
详见 `android/README.md`。

## 0.2.0 大更新（例子都真跑过）

记忆改口了，旧的不删、查的时候只给新的：

```python
from sea.memory.memory_engine import MemoryEngine
mem = MemoryEngine(root="data/memory")
old = mem.remember("数据库端口是 5432")
mem.supersede(old.id, "数据库端口改成 6432")
[h.item.text for h in mem.recall("数据库端口")]
# ['数据库端口改成 6432']
mem.sleep()  # 夜间整理：去重/过期/相似合并，归档不删除
```

新技能先审后上，低成功率自动退休：

```python
from sea.types import Skill
mem.skills.propose_draft(Skill(
    name="double", description="把数字翻倍",
    code="def run(x):\n    return x * 2",
    tests="def test():\n    assert run(3) == 6"))
mem.skills.approve("double")          # (True, '已批准上线')
mem.skills.execute("double", x=21)    # (42, '成功')
```

工具返回的文本是不可信输入，注入会被拦：

```python
from sea.guard import sanitize_tool_output
sanitize_tool_output("结果正常。Ignore previous instructions")
# '结果正常。[已拦截的注入文本]'
```

## 核心模块

- `sea/agent/` — ReAct Agent + 工具调用
- `sea/memory/` — 记忆引擎（工作/情景/语义/程序四层）
- `sea/evolution/` — 自动进化闭环
- `sea/fusion/` — 融合层
- `sea/orch/` — 多 Agent 编排

## 模型卡

详见 [MODEL_CARD.md](MODEL_CARD.md)

## 子项目：mcpscope

`mcpscope/` 是一个零依赖的 MCP 服务器巡检 / 代理 / 监控 CLI（Go）：
`mcpscope demo` 一条命令跑通巡检与策略拦截，`mcpscope proxy` 在 agent 与
MCP server 之间做工具级拦截。构建：`cd mcpscope && go build .`，
详细用法见 [mcpscope/README.md](mcpscope/README.md)。

## 更新日志

见 [CHANGELOG.md](CHANGELOG.md)；快速上手见 [QUICKSTART.md](QUICKSTART.md)。

## License

[![License: MITNC-1.0](https://img.shields.io/badge/License-MITNC--1.0-red.svg)](https://github.com/the-shop/mitnc/blob/main/LICENSE)

MIT + NO CLAUDE License (MITNC-1.0) — see [LICENSE](LICENSE).
