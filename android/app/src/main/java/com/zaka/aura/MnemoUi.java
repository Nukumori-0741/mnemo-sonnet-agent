package com.zaka.aura;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.zaka.aura.mnemo.AuraMnemo;
import com.zaka.aura.mnemo.Expr;
import com.zaka.aura.mnemo.MemoryItem;
import com.zaka.aura.mnemo.MemoryLayer;
import com.zaka.aura.mnemo.Recalled;
import com.zaka.aura.mnemo.Skill;
import com.zaka.aura.mnemo.Trajectory;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import kotlin.Pair;

/** Mnemo 融合 UI：记忆 / 技能 / Agent / 进化，全部真接 AuraMnemo 流程。 */
public class MnemoUi {

    private final Activity act;
    private final AuraMnemo mnemo;

    public MnemoUi(Activity act) {
        this.act = act;
        this.mnemo = AuraMnemo.get(act);
    }

    public AuraMnemo mnemo() { return mnemo; }

    private TextView text(String s, float size) {
        TextView tv = new TextView(act);
        tv.setText(s);
        tv.setTextSize(size);
        tv.setTextColor(Ui.INK);
        tv.setPadding(Ui.dp(act, 20), Ui.dp(act, 6), Ui.dp(act, 20), Ui.dp(act, 6));
        return tv;
    }

    private EditText field(String hint, boolean multi) {
        EditText et = new EditText(act);
        et.setHint(hint);
        et.setTextSize(14);
        if (multi) {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            et.setMinLines(2);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(Ui.dp(act, 20), Ui.dp(act, 4), Ui.dp(act, 20), Ui.dp(act, 4));
        et.setLayoutParams(lp);
        return et;
    }

    private ScrollView scroll(LinearLayout box) {
        ScrollView sv = new ScrollView(act);
        sv.addView(box);
        return sv;
    }

    private LinearLayout box() {
        LinearLayout b = new LinearLayout(act);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setPadding(0, Ui.dp(act, 8), 0, Ui.dp(act, 8));
        return b;
    }

    private void toast(String s) { Toast.makeText(act, s, Toast.LENGTH_LONG).show(); }

    // ================= 记忆 =================

    public void showMemory() {
        LinearLayout b = box();
        b.addView(text(mnemo.statsText(), 13));
        b.addView(text("点一条记忆可以改口（supersede：旧的不删、查的时候只给新的）。", 12));

        final List<MemoryItem> current = new ArrayList<>();
        for (MemoryItem it : mnemo.getMemory().getItems().values()) {
            if ("current".equals(it.getStatus())) current.add(it);
        }
        current.sort((x, y) -> Double.compare(y.getTs(), x.getTs()));
        for (int i = 0; i < Math.min(current.size(), 50); i++) {
            final MemoryItem it = current.get(i);
            TextView row = text("[" + it.getLayer().getV() + "/" + it.getKind() + "] " + it.getText(), 13);
            row.setOnClickListener(v -> supersedeDialog(it));
            b.addView(row);
        }
        if (current.isEmpty()) b.addView(text("还没有记忆。加个事项，或在下面说「记住 …」。", 13));

        new AlertDialog.Builder(act)
                .setTitle("🧠 记忆（四层）")
                .setView(scroll(b))
                .setPositiveButton("教一条事实", (d, w) -> teachDialog())
                .setNeutralButton("夜间整理 Sleep", (d, w) -> {
                    JSONObject r = mnemo.getMemory().sleep();
                    toast("整理完成：重复归档 " + r.optInt("l1_duplicates")
                            + "，过期 " + r.optInt("l1_expired")
                            + "，相似合并 " + r.optInt("l2_merged")
                            + "，保留 " + r.optInt("kept"));
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void supersedeDialog(final MemoryItem old) {
        final EditText et = field("改成什么？", false);
        et.setText(old.getText());
        new AlertDialog.Builder(act)
                .setTitle("改口这条记忆")
                .setMessage("旧：「" + old.getText() + "」\n旧条目不删，标记 superseded，之后 recall 只给新的。")
                .setView(et)
                .setPositiveButton("改口", (d, w) -> {
                    String nt = et.getText().toString().trim();
                    if (nt.isEmpty()) return;
                    mnemo.getMemory().supersede(old.getId(), nt);
                    toast("已改口");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void teachDialog() {
        LinearLayout b = box();
        final EditText subj = field("主体，如：数据库", false);
        final EditText pred = field("谓词，如：端口", false);
        final EditText obj = field("客体，如：6432", false);
        b.addView(subj); b.addView(pred); b.addView(obj);
        new AlertDialog.Builder(act)
                .setTitle("教一条事实（图谱+语义双写）")
                .setView(scroll(b))
                .setPositiveButton("记住", (d, w) -> {
                    try {
                        String t = mnemo.fused().teach(
                                subj.getText().toString(), pred.getText().toString(), obj.getText().toString());
                        toast("已记住：" + t);
                    } catch (Exception e) {
                        toast(e.getMessage());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 输入框命令：记住 X / 回忆 X。返回 true 表示已处理，不再建事项。 */
    public boolean handleCommand(String rawText) {
        String text = com.zaka.aura.mnemo.GuardKt.sanitizeToolOutput(rawText, 8000).trim();
        if (text.startsWith("记住")) {
            String body = text.substring(2).trim();
            if (body.isEmpty()) return false;
            // 「记住 A是B」拆成事实双写；拆不了就整句语义记忆
            int idx = body.indexOf("是");
            if (idx > 0 && idx < body.length() - 1) {
                try {
                    mnemo.fused().teach(body.substring(0, idx).trim(), "是", body.substring(idx + 1).trim());
                    toast("已记住：" + body);
                    return true;
                } catch (Exception ignored) { }
            }
            mnemo.getMemory().remember(body, MemoryLayer.SEMANTIC, "note", 0.8,
                    new JSONObject(), null, "", "", null);
            toast("已记住：" + body);
            return true;
        }
        if (text.startsWith("回忆") || text.startsWith("查记忆")) {
            String q = text.replaceFirst("^(回忆|查记忆)", "").trim();
            List<Recalled> hits = mnemo.getMemory().recall(q.isEmpty() ? text : q, 8);
            StringBuilder sb = new StringBuilder();
            if (hits.isEmpty()) sb.append("没想起来相关的。");
            for (Recalled h : hits) {
                sb.append("· [").append(h.getItem().getKind()).append("] ")
                        .append(h.getItem().getText())
                        .append("  (").append(String.format("%.2f", h.getScore())).append(")\n");
            }
            new AlertDialog.Builder(act)
                    .setTitle("🧠 回忆「" + q + "」")
                    .setMessage(sb.toString().trim())
                    .setPositiveButton("好", null)
                    .show();
            return true;
        }
        return false;
    }

    // ================= 技能 =================

    public void showSkills() {
        LinearLayout b = box();
        b.addView(text("技能代码是受限表达式 DSL（不是 Python）：如 x * 2、"
                + "y = x + 1 后 return y。测试写 assert run(3) == 6。"
                + "新技能先草稿待审，验证通过才上线；成功率太低自动退休。", 12));
        final List<Skill> all = new ArrayList<>(mnemo.getMemory().getSkills().getSkills().values());
        for (final Skill s : all) {
            String label = s.getName() + "  [" + s.getStatus() + " v" + s.getVersion()
                    + " 成功" + s.getSuccess() + "/失败" + s.getFailure()
                    + " 置信" + String.format("%.2f", s.getConfidence()) + "]\n"
                    + s.getDescription() + "\n代码：" + s.getCode();
            TextView row = text(label, 13);
            row.setOnClickListener(v -> skillActionDialog(s));
            b.addView(row);
        }
        if (all.isEmpty()) b.addView(text("还没有技能。点下面新建一个草稿。", 13));

        new AlertDialog.Builder(act)
                .setTitle("🛠 技能库（程序层记忆）")
                .setView(scroll(b))
                .setPositiveButton("新建技能草稿", (d, w) -> proposeSkillDialog())
                .setNegativeButton("关闭", null)
                .show();
    }

    private void skillActionDialog(final Skill s) {
        List<String> actions = new ArrayList<>();
        if ("draft".equals(s.getStatus())) { actions.add("审核上线（跑测试）"); actions.add("驳回"); }
        if ("active".equals(s.getStatus())) actions.add("执行（输入 x）");
        actions.add("验证测试");
        new AlertDialog.Builder(act)
                .setTitle(s.getName())
                .setItems(actions.toArray(new String[0]), (d, which) -> {
                    String a = actions.get(which);
                    if (a.startsWith("审核")) {
                        Pair<Boolean, String> r = mnemo.getMemory().getSkills().approve(s.getName());
                        toast(r.getSecond());
                    } else if (a.equals("驳回")) {
                        toast(mnemo.getMemory().getSkills().reject(s.getName()) ? "已驳回" : "驳回失败");
                    } else if (a.startsWith("执行")) {
                        executeSkillDialog(s);
                    } else {
                        Pair<Boolean, String> r = mnemo.getMemory().getSkills().validate(s);
                        toast((r.getFirst() ? "✓ " : "✗ ") + r.getSecond());
                    }
                })
                .show();
    }

    private void executeSkillDialog(final Skill s) {
        final EditText et = field("x 的值（数字或文字）", false);
        new AlertDialog.Builder(act)
                .setTitle("执行 " + s.getName())
                .setView(et)
                .setPositiveButton("执行", (d, w) -> {
                    String v = et.getText().toString().trim();
                    Map<String, Object> kwargs = new HashMap<>();
                    try { kwargs.put("x", Double.parseDouble(v)); }
                    catch (Exception e) { kwargs.put("x", v); }
                    Pair<Object, String> r = mnemo.getMemory().getSkills().execute(s.getName(), kwargs);
                    toast(r.getFirst() != null
                            ? "结果：" + Expr.INSTANCE.format(r.getFirst())
                            : "失败：" + r.getSecond());
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void proposeSkillDialog() {
        LinearLayout b = box();
        final EditText name = field("技能名，如：翻倍", false);
        final EditText desc = field("描述，如：把数字翻倍", false);
        final EditText code = field("代码（DSL），如：x * 2", true);
        final EditText tests = field("测试，如：assert run(21) == 42", true);
        b.addView(name); b.addView(desc); b.addView(code); b.addView(tests);
        new AlertDialog.Builder(act)
                .setTitle("新建技能草稿（先审后上）")
                .setView(scroll(b))
                .setPositiveButton("提交草稿", (d, w) -> {
                    try {
                        Skill s = new Skill(name.getText().toString().trim(),
                                desc.getText().toString().trim(),
                                code.getText().toString().trim(),
                                "", "", tests.getText().toString().trim(),
                                "", 1, 0, 0, new ArrayList<>(),
                                com.zaka.aura.mnemo.TypesKt.newId("skill"),
                                System.currentTimeMillis() / 1000.0, "draft");
                        mnemo.getMemory().getSkills().proposeDraft(s);
                        toast("草稿已提交，点技能审核上线");
                    } catch (Exception e) {
                        toast(e.getMessage());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ================= Agent =================

    public void showAgent() {
        LinearLayout b = box();
        b.addView(text("后端：" + mnemo.backendName()
                + "\nReAct：思考→调工具（计算/查概念/查记忆/读写工作区文件）→观察→作答，"
                + "轨迹落盘并沉淀为情景记忆。技能高置信时直接路由执行。", 12));
        final EditText task = field("任务，如：计算 (12+8)*3 等于多少？", true);
        b.addView(task);
        new AlertDialog.Builder(act)
                .setTitle("🤖 Agent（ReAct）")
                .setView(scroll(b))
                .setPositiveButton("运行", (d, w) -> {
                    final String t = task.getText().toString().trim();
                    if (t.isEmpty()) return;
                    toast("运行中…");
                    new Thread(() -> {
                        String out;
                        try {
                            Trajectory traj = mnemo.fused().getAgent().run(t, null, null);
                            StringBuilder sb = new StringBuilder();
                            sb.append(traj.getFinalAnswer()).append("\n\n— 轨迹 —\n");
                            for (com.zaka.aura.mnemo.Event e : traj.getEvents()) {
                                sb.append("· ").append(e.getType().getV()).append(" ")
                                        .append(e.getContent().toString()).append("\n");
                            }
                            out = sb.toString();
                        } catch (Exception e) {
                            out = "运行失败：" + e.getMessage();
                        }
                        final String result = out;
                        act.runOnUiThread(() -> new AlertDialog.Builder(act)
                                .setTitle("🤖 Agent 结果")
                                .setMessage(result)
                                .setPositiveButton("好", null)
                                .show());
                    }).start();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ================= 进化 =================

    public void showEvolution() {
        LinearLayout b = box();
        b.addView(text(mnemo.statsText(), 13));
        b.addView(text("进化闭环：轨迹收集（成功且高分）→ SFT 数据导出 JSONL（手机不真训练，"
                + "拿去电脑训）→ 黄金集 A/B 评测 → promote/rollback 判定。"
                + "夜间流水线用 DAG 编排：Sleep 整理 → 技能退休 → SFT 导出。", 12));
        new AlertDialog.Builder(act)
                .setTitle("🧬 进化闭环")
                .setView(scroll(b))
                .setPositiveButton("夜间流水线", (d, w) -> {
                    try { toast(mnemo.nightlyPipeline()); }
                    catch (Exception e) { toast("流水线失败：" + e.getMessage()); }
                })
                .setNeutralButton("黄金集评测", (d, w) -> {
                    toast("评测中…");
                    new Thread(() -> {
                        String r;
                        try { r = mnemo.runGoldenEval(); }
                        catch (Exception e) { r = "评测失败：" + e.getMessage(); }
                        final String result = r;
                        act.runOnUiThread(() -> toast(result));
                    }).start();
                })
                .setNegativeButton("关闭", null)
                .show();
    }
}
