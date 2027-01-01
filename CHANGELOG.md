# Changelog

## 未发布（PC 端）

- 新增 PC 端 `desktop/`：Tauri 2 壳 + Python sidecar 本地
  服务真接 sea 核心，三栏工作台（会话/轨迹/记忆技能），
  托盘常驻 + 定时 Sleep，模型渠道可配（本地 Gemma 端点/
  自填 Key，未配规则后端明说）。CI 出 Windows NSIS/MSI。
  sidecar 冒烟测试与界面截图验收通过；**未在 Windows
  真机验证**，版本号待定。

## 0.3.0（2026-12-31 大更新）

大白话版：Mnemo 长出了手机端。Aura 的一句话事项入口与
Mnemo 的记忆/技能/Agent/进化全套融合，离线跑在手机上。

- 新增安卓端 `android/`（Aura 融合）：一句话 → 日程/待办/
  提醒/笔记，到点通知；加事项自动进记忆并写时序事实，
  完成记状态，解析卡显示 recall。
- 模型 Google Gemma 3 1B（Gemma Terms of Use），Google
  LiteRT-LM 本地推理；**首次下载约 557MB、SHA256 校验、
  非真内置**，下载后离线；未下载时中文规则引擎兜底。
- Mnemo 全模块 Kotlin 重写（新增约 2551 行）：四层记忆/
  向量索引/双时序图谱/Sleep L1+L2/supersede、技能草稿
  待审→验证上线→低成功率退休、Guard 注入消毒+熔断+预算、
  工具白名单+工作区隔离、ReAct Agent+反思+技能路由、
  进化 SFT 导出/黄金集/promote-rollback、DAG 编排真执行。
- 边界明说：技能代码是受限 DSL 不是 Python（无 import/
  文件/网络/循环，越界报错）；云端 API 后端与真训练未进
  安卓端（SFT 导出 JSONL 去电脑训）。
- 验证：全源码 kotlinc 编译通过，核心逻辑 JVM 自测 24 项
  全过；**未真机验证**，assembleDebug 全量打包未在本机完成。
- 版本号同步：`sea/__init__.py` 0.3.0，安卓 versionName 0.3.0。

## 0.2.0（2026-12-28 大更新）

大白话版：记忆不再越记越乱，技能不再没审就上线，工具返回的
「命令」不再当真命令，成绩不再自己出题自己考。

- 沙箱逃逸修复确认已在仓（run_isolated 隔离子进程 + 逃逸回归测试），
  本次复核通过，未重复合入。
- 记忆层：时间锚（相对日期按原消息时间算）、冲突标记
  current/superseded（旧的不删、查的时候只给新的）、Memory Sleep
  L1/L2 整理（去重/TTL 过期/相似合并，归档不删除）、embedder
  挂了文本照存+中文词检索兜底且状态可见、全量导出靠条数验收。
- 技能学习闭环：新技能先草稿待审、验证过了才上线、成败计数、
  样本够且成功率 <30% 自动退休（保留记录）。
- 护栏 `sea/guard.py`：熔断、步数/字符预算、工具输出消毒
  （注入文本拦截，已接进 run_tool）、常驻断点 checkpoint。
- 留出集评估 `scripts/eval_holdout.py`：24 道新题不调参直跑，
  mock planner 口径 21/24 = 87.5%（失败 3 题原样保留，
  不针对留出集调参；真实 LLM planner 成绩需接 API 另测）。
- 测试 22 → 30 项全绿。

## 2026-12-21 大更新

安全与正确性修复（审计发现 50 余处，逐项修复并加回归测试）：

- 工具层：参数白名单（拒绝注入 `root`）、路径 realpath 越界校验、文件读写限额；`fresh_workspace` 默认关且删除前校验；`safe_exec` 真超时、`safe_eval` 幂量级上限。
- 记忆层：损坏 JSON 隔离备份不静默覆盖、原子写；向量索引维度校验；技能库补 `add()`、中文搜索、validate/execute 真判失败；recall 合并情景+语义层并设阈值。
- 级联：硬特征不再劫持搜索任务、参数整串提取、calculator 负号/千分位/年份跳过、observation 后收尾、工具白名单校验、file_write 内容提取。
- 模型层：未知 kind 报错不静默降级 Mock；API 超时/状态码/content 空值处理；numpy 模型防 NaN、保存建目录、`allow_pickle=False` 加载。
- 编排层：Workspace 路径逃逸与危险根目录拒绝；Orchestrator 真拓扑执行，环/未知依赖报错，不再假报完成。
- 进化层：SFT 样本过滤与协议 JSON 统一（`final` 键）；评测逐题隔离异常；持平不再晋升；旧 sft.jsonl 失效处理。
- 新增 `tests/test_regressions.py`（12 项回归测试），CI 同步运行。
