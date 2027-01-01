# Aura × Mnemo — 本地 AI 个人助理（Android）

Aura（手机端入口：一句话变事项）与 Mnemo-Sonnet（记忆驱动的自我进化 Agent）
的全部融合版。mnemo 的 Python 模块逐个用 Kotlin 重写进本工程，
全部在手机离线运行，不依赖服务器。

一句话说你要干嘛（「明天下午三点开会」「后天交房租」「提醒我今晚八点吃药」），
解析成**日程 / 待办 / 提醒 / 笔记**，到点弹通知；同时这句话自动进记忆，
之后能回忆、能改口、能被 Agent 用上。

## 模型（明说：不是真内置）

| | |
|---|---|
| 模型 | Gemma 3 1B（Google 开源，Gemma Terms of Use，`litert-community/Gemma3-1B-IT`） |
| 文件 | `gemma3-1b-it-int4.litertlm` · 约 557 MiB |
| 运行时 | Google LiteRT-LM `litertlm-android:0.21.0` |
| SHA-256 | `1325ae366d31950f137c9c357b9fa89448b176d76998180c08ceaca78bba98be`（下载后校验） |
| 下载地址 | https://huggingface.co/lotapa/gemma3-1b-it-int4.litertlm/resolve/main/gemma3-1b-it-int4.litertlm |
| 备用地址 | https://huggingface.co/cuesetac/gemma-3-1b-it-litertlm/resolve/main/Gemma3-1B-IT_multi-prefill-seq_q4_ekv4096.litertlm |

**模型不在安装包里**：首次使用点右上角「⚡ 引擎」→「下载模型（557 MB）」，
下载完校验 SHA-256 并自动加载，之后离线推理、不花 token。
模型没下载/没就绪时，事项解析走中文规则引擎，Agent 走规则规划器兜底，
功能照样能用（覆盖面见下）。

## 融合了什么（逐模块）

mnemo 源码在 `app/src/main/java/com/zaka/aura/mnemo/`，与 Python 版 `sea/` 一一对应：

| Python 模块 | Kotlin 文件 | 内容 |
|---|---|---|
| `sea/types.py` | `Types.kt` | 事件流/轨迹/记忆/技能/时序事实，含时间锚、冲突标记、技能置信度 |
| `sea/memory/embedder.py` | `Embedder.kt` | 哈希嵌入（与 Python 同 token、同 MD5 映射）；sentence-transformers 安卓无运行时，回退哈希 |
| `sea/memory/vector_index.py` | `Memory.kt` | 向量索引（持久化改 JSON，ids/mat 同构校验保留） |
| `sea/memory/temporal_graph.py` | `Memory.kt` | 双时序图谱：同主体+谓词旧事实失效不删除 |
| `sea/memory/sleep.py` | `Memory.kt` | Memory Sleep：L1 精确重复+TTL 过期、L2 相似聚类，归档不删除 |
| `sea/memory/memory_engine.py` | `Memory.kt` | 四层记忆（工作/情景/语义/程序）：remember/recall/supersede/sleep/export，降级词检索不丢数据 |
| `sea/memory/skill_library.py` | `Skills.kt` | 技能库：草稿待审→验证→上线、低成功率退休、检索、执行记成功/失败 |
| `sea/guard.py` | `Guard.kt` | 注入消毒、熔断器、步数/字符预算、断点 checkpoint |
| `sea/util.py`（safe_eval） | `Expr.kt` | 受限表达式/语句解释器（技能执行边界，见下） |
| `sea/agent/tools.py` | `Tools.kt` | 工具注册表+参数白名单+输出消毒：calculator/expr_exec/file_read/file_write/search/memory_search/memory_remember，文件限定 App 私有工作区 |
| `sea/agent/prompts.py`+`react.py` | `Agent.kt` | ReAct：思考→行动→观察→反思→轨迹落盘沉淀；技能高置信路由；预算+熔断接入 |
| `sea/model/base.py`+`mock.py`+`cascade.py` 规则层 | `Model.kt` | ModelBackend 抽象、extractJson、规则规划器兜底 |
| `sea/evolution/` | `Evolution.kt` | 轨迹收集、SFT 数据构建/导出 JSONL、黄金集评测、promote/rollback/circuit_break 判定 |
| `sea/orch/` | `Orch.kt` | DAG 任务、拓扑序真执行编排器（环/未知依赖报错、不假报完成）、工作区隔离 |
| `sea/fusion/fused_agent.py` | `Fusion.kt` | 融合门面：Gemma 本地后端×Agent×记忆×进化；teach 双写；夜间流水线 |

砍掉的（及原因）：

- `sea/model/api.py` 云端 API 后端 —— 与离线定位冲突。
- `sea/model/numpy_lm.py`/`numpy_backend.py` 自研 numpy 语言模型 —— 安卓已有真模型 Gemma 3 1B 替代。
- `sea/model/cascade.py` 的 formatter 二段模型 —— 1B 单模型直出协议 JSON，规则层保留为兜底。
- 真训练 —— 手机无 GPU/训练框架；SFT 数据导出 JSONL，拿去电脑训。promote/rollback 判定逻辑保留。
- `python_exec` —— 改 `expr_exec` 受限表达式。**技能代码不是 Python**：
  是受限 DSL（算术/比较/逻辑/三元/赋值/return/assert + 内置函数），
  无 import、无文件/网络、无循环、无函数定义。越界直接报错记 failure，不假装能跑任意 Python。

## UI 流程（真接，不是摆设）

- 顶部四个入口：🧠 记忆 / 🛠 技能 / 🤖 Agent / 🧬 进化。
- 加事项自动进情景+语义记忆并写时序事实；完成事项记情景记忆+状态事实；
  解析卡片下方显示 recall 到的相关记忆。
- 输入框命令：`记住 数据库是 6432`（事实双写）、`回忆 数据库`（recall 弹窗）。
  输入先过注入消毒。
- 记忆页：四层统计、点一条改口（supersede）、教事实、Sleep 整理。
- 技能页：新建草稿（代码+测试）→ 审核上线（真跑测试）/驳回 → 执行（输入 x）。
- Agent 页：输入任务真跑 ReAct，显示答案+完整轨迹；模型就绪用 Gemma，
  未就绪规则兜底（覆盖计算/查概念/查记忆/记住，明说边界）。
- 进化页：夜间流水线（DAG 编排 Sleep→技能退休→SFT 导出）、黄金集评测。

数据全在手机本地：`filesDir/tasks.json`、`filesDir/mnemo/`（记忆/技能/轨迹/进化/工作区）。

## 构建

Android Studio 打开本目录直接 Run，或：

```bash
echo "sdk.dir=/path/to/Android/Sdk" > local.properties
./gradlew assembleDebug
```

需要 Android SDK（platform 35、build-tools 35.0.0）、JDK 17。
AGP 8.13.2 · Kotlin 2.4.0 · compileSdk/targetSdk 35 · minSdk 26（Android 8.0+）。
唯一第三方依赖 `litertlm-android:0.21.0`，界面原生控件手写，无 UI 库。

## 验证状态（诚实）

- Kotlin/Java 全源码编译通过（kotlinc 2.4.0 + android-35 + litertlm classes.jar，
  79 个 class，1 个无害 warning）。
- mnemo 核心逻辑 JVM 自测 24 项全过：supersede 只召回新版、Sleep 去重、
  技能草稿不可执行/验证上线/坏技能不批准、注入消毒、表达式、工具白名单、
  文件越界拒绝、ReAct 计算与查概念、进化判定三态、SFT 样本、DAG 顺序与环检测、
  持久化重开。测试中抓到并修了规则后端观察被提示顶掉导致无限调工具的 bug。
- **未真机验证**：界面、Gemma 模型下载/加载/推理、通知、语音都没在真机跑过。
  本机 Gradle 守护进程连不上，`assembleDebug` 全量打包未在本机完成；
  Android Studio 里打开应可直接编译，如有问题回来说。
