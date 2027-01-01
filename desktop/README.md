# Mnemo Desktop（PC 端）

Grok Bot 式 agent 工作台：左项目/会话、中任务轨迹、右记忆/技能。

## 架构
- `src-tauri/` Tauri 2 壳：拉起 sidecar、托盘常驻、关窗缩托盘
  （托盘菜单可立即 Sleep / 退出）。
- `sidecar/server.py` Python 本地服务（只绑 127.0.0.1:18765），
  真接仓库根 `sea/` 核心：MemoryEngine（remember/recall/
  supersede/sleep）、SkillLibrary（草稿→审核→执行）、
  ReActAgent（轨迹逐条回传）、EvolutionLoop（轨迹收集）。
  定时 Sleep 在 sidecar 内每分钟查表到点执行。
- `ui/index.html` 三栏工作台，全部真调用 sidecar 接口。

## 模型渠道
设置里填 Base URL + 模型名 + Key（OpenAI 兼容）。本地
Gemma 3 1B：用 llama-server / Ollama 起本地端点后填
`http://127.0.0.1:8080/v1`。不内置假模型；未配渠道时
Agent 用规则后端跑通轨迹，界面明说。

## 运行
无壳直跑：`python desktop/sidecar/server.py` 后开
http://127.0.0.1:18765 （需 `pip install -r requirements.txt`）。
Tauri 开发：`cd desktop && npm install && npm run dev`
（需 Rust 工具链）。Windows 打包：GitHub Actions
`desktop-windows.yml` 出 NSIS/MSI，未在 Windows 真机验证。

数据目录默认 `~/.mnemo-desktop`（MNEMO_DESKTOP_DATA 可改）。
