package com.zaka.aura;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;

public class MainActivity extends Activity {

    private static final int REQ_VOICE = 501;
    private static final int REQ_NOTIF = 502;

    private final Engine engine = new Engine();
    private MnemoUi mnemoUi;
    private Store store;
    private ArrayList<Task> tasks = new ArrayList<Task>();

    private LinearLayout listBox;
    private ScrollView scrollView;
    private TextView headerSub;
    private TextView[] tabs = new TextView[4];
    private EditText input;
    private int tab = 0;

    private Engine.Result lastResult;
    private String lastInputText = "";
    private boolean traceOpen = true;
    private boolean lastFromModel = false;
    private boolean thinking = false;

    // ============ lifecycle ============

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new Store(this);
        tasks = store.load();
        mnemoUi = new MnemoUi(this);
        buildUi();
        selectTab(0, false);
        render();
        askNotificationPermission();
        rescheduleAll();

        // 模型已经下好就先在后台加载
        if (LlmBrain.hasModel(this) && !LlmBrain.isReady()) {
            LlmBrain.load(this, new LoadCallback() {
                public void onLoaded(boolean ok) { /* 就绪后 submit 会自动用模型 */ }
            });
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (listBox != null) render();
    }

    // ============ UI ============

    private void buildUi() {
        final int hp = Ui.dp(this, 20);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        root.setFitsSystemWindows(true);

        // ---- header ----
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(hp, Ui.dp(this, 10), hp, Ui.dp(this, 6));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("Aura × Mnemo");
        title.setTextSize(34);
        title.setTextColor(Ui.INK);
        title.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        titleRow.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView chip = new TextView(this);
        chip.setText("⚡ 引擎");
        chip.setTextSize(13);
        chip.setTextColor(Ui.BLUE);
        chip.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 6));
        chip.setBackground(Ui.round(this, Ui.alpha(Ui.BLUE, 0.10f), 14));
        chip.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showEngineDialog(); }
        });
        titleRow.addView(chip);
        header.addView(titleRow);

        headerSub = new TextView(this);
        headerSub.setTextSize(14);
        headerSub.setTextColor(Ui.SUB);
        headerSub.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 12));
        header.addView(headerSub);

        // ---- segmented control ----
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setBackground(Ui.round(this, Ui.FILL, 11));
        int sp = Ui.dp(this, 3);
        seg.setPadding(sp, sp, sp, sp);
        String[] names = {"今日", "待办", "笔记", "全部"};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            TextView t = new TextView(this);
            t.setText(names[i]);
            t.setTextSize(13);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
            t.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { selectTab(idx, true); }
            });
            tabs[i] = t;
            seg.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        segLp.bottomMargin = Ui.dp(this, 4);
        header.addView(seg, segLp);

        // ---- Mnemo 融合入口 ----
        LinearLayout mnemoRow = new LinearLayout(this);
        mnemoRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] mnemoNames = {"🧠 记忆", "🛠 技能", "🤖 Agent", "🧬 进化"};
        for (int i = 0; i < mnemoNames.length; i++) {
            final int idx = i;
            TextView chip2 = new TextView(this);
            chip2.setText(mnemoNames[i]);
            chip2.setTextSize(13);
            chip2.setTextColor(Ui.BLUE);
            chip2.setGravity(Gravity.CENTER);
            chip2.setPadding(Ui.dp(this, 6), Ui.dp(this, 7), Ui.dp(this, 6), Ui.dp(this, 7));
            chip2.setBackground(Ui.round(this, Ui.alpha(Ui.BLUE, 0.10f), 14));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) clp.leftMargin = Ui.dp(this, 8);
            chip2.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (idx == 0) mnemoUi.showMemory();
                    else if (idx == 1) mnemoUi.showSkills();
                    else if (idx == 2) mnemoUi.showAgent();
                    else mnemoUi.showEvolution();
                }
            });
            mnemoRow.addView(chip2, clp);
        }
        LinearLayout.LayoutParams mnemoLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mnemoLp.topMargin = Ui.dp(this, 8);
        mnemoLp.bottomMargin = Ui.dp(this, 4);
        header.addView(mnemoRow, mnemoLp);
        root.addView(header);

        // ---- list ----
        scrollView = new ScrollView(this);
        scrollView.setFillViewport(true);
        scrollView.setClipToPadding(false);
        scrollView.setPadding(hp, Ui.dp(this, 6), hp, 0);
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 20));
        scrollView.addView(listBox, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scrollView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // ---- input bar ----
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(Ui.round(this, Ui.CARD, 24));
        bar.setPadding(Ui.dp(this, 16), Ui.dp(this, 5), Ui.dp(this, 6), Ui.dp(this, 5));
        bar.setElevation(Ui.dp(this, 3));
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.setMargins(hp, 0, hp, Ui.dp(this, 12));

        input = new EditText(this);
        input.setHint("说一件事，比如「明天下午三点开会」");
        input.setHintTextColor(Ui.SUB);
        input.setTextSize(15);
        input.setTextColor(Ui.INK);
        input.setBackground(null);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                    submit();
                    return true;
                }
                return false;
            }
        });
        bar.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView voice = new TextView(this);
        voice.setText("🎤");
        voice.setTextSize(18);
        voice.setGravity(Gravity.CENTER);
        voice.setPadding(Ui.dp(this, 6), Ui.dp(this, 4), Ui.dp(this, 6), Ui.dp(this, 4));
        voice.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startVoice(); }
        });
        bar.addView(voice, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView send = new TextView(this);
        send.setText("↑");
        send.setTextSize(20);
        send.setTextColor(Color.WHITE);
        send.setTypeface(Typeface.DEFAULT_BOLD);
        send.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Ui.BLUE);
        send.setBackground(bg);
        send.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { submit(); }
        });
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 36));
        sendLp.leftMargin = Ui.dp(this, 4);
        bar.addView(send, sendLp);

        root.addView(bar, barLp);
        setContentView(root);
    }

    private void selectTab(int idx, boolean refresh) {
        tab = idx;
        for (int i = 0; i < 4; i++) {
            if (i == tab) {
                tabs[i].setTextColor(Ui.INK);
                tabs[i].setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                tabs[i].setBackground(Ui.round(this, Ui.CARD, 8));
                tabs[i].setElevation(Ui.dp(this, 1));
            } else {
                tabs[i].setTextColor(Ui.SUB);
                tabs[i].setTypeface(Typeface.DEFAULT);
                tabs[i].setBackground(null);
                tabs[i].setElevation(0);
            }
        }
        if (refresh) render();
    }

    private void refreshHeader() {
        Calendar c = Calendar.getInstance();
        String[] wd = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};
        int pending = 0;
        for (int i = 0; i < tasks.size(); i++) {
            Task t = tasks.get(i);
            if (!t.done && (isToday(t.time) || (t.time == 0 && "todo".equals(t.kind)))) pending++;
        }
        String s = (c.get(Calendar.MONTH) + 1) + "月" + c.get(Calendar.DAY_OF_MONTH) + "日 "
                + wd[c.get(Calendar.DAY_OF_WEEK) - 1] + " · 今天有 " + pending + " 件事";
        headerSub.setText(s);
    }

    private void render() {
        refreshHeader();
        listBox.removeAllViews();

        if (thinking) {
            addThinkingCard();
        } else if (lastResult != null && (tab == 0 || tab == 3)) {
            addTraceCard();
        }

        ArrayList<Task> list = new ArrayList<Task>();
        long now = System.currentTimeMillis();
        for (int i = 0; i < tasks.size(); i++) {
            Task t = tasks.get(i);
            if (tab == 0) {
                if (isToday(t.time)
                        || (t.time == 0 && !t.done && "todo".equals(t.kind))
                        || (t.time > 0 && t.time < now && !t.done)) {
                    list.add(t);
                }
            } else if (tab == 1) {
                if ("todo".equals(t.kind) && !t.done) list.add(t);
            } else if (tab == 2) {
                if ("note".equals(t.kind)) list.add(t);
            } else {
                list.add(t);
            }
        }

        Collections.sort(list, new Comparator<Task>() {
            public int compare(Task a, Task b) {
                if (a.done != b.done) return a.done ? 1 : -1;
                long ta = a.time == 0 ? Long.MAX_VALUE : a.time;
                long tb = b.time == 0 ? Long.MAX_VALUE : b.time;
                if (ta != tb) return ta < tb ? -1 : 1;
                return a.createdAt > b.createdAt ? -1 : 1;
            }
        });

        if (list.isEmpty()) addEmptyState();
        else for (int i = 0; i < list.size(); i++) addTaskCard(list.get(i));

        scrollToTop();
    }

    private void scrollToTop() {
        if (scrollView == null) return;
        scrollView.post(new Runnable() {
            public void run() { scrollView.smoothScrollTo(0, 0); }
        });
    }

    private void addThinkingCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.round(this, 0xFFEAF3FF, 16));
        int p = Ui.dp(this, 14);
        card.setPadding(p, Ui.dp(this, 12), p, Ui.dp(this, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Ui.dp(this, 10);
        card.setLayoutParams(lp);

        TextView h = new TextView(this);
        h.setText("⏳ " + LlmBrain.MODEL_NAME + " 正在解析…");
        h.setTextSize(13);
        h.setTextColor(Ui.BLUE);
        h.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        card.addView(h);

        TextView src = new TextView(this);
        src.setText("「" + lastInputText + "」");
        src.setTextSize(13);
        src.setTextColor(Ui.INK);
        src.setPadding(0, Ui.dp(this, 6), 0, 0);
        card.addView(src);

        listBox.addView(card);
    }

    private void addTraceCard() {
        final Engine.Result r = lastResult;
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.round(this, 0xFFEAF3FF, 16));
        int p = Ui.dp(this, 14);
        card.setPadding(p, Ui.dp(this, 12), p, Ui.dp(this, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Ui.dp(this, 10);
        card.setLayoutParams(lp);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        String who = lastFromModel ? LlmBrain.MODEL_NAME + " 本地解析" : "规则引擎解析";
        TextView h1 = new TextView(this);
        h1.setText("⚡ " + who + " · " + Engine.kindLabel(r.kind) + " · 置信度 " + r.confidence + "%");
        h1.setTextSize(13);
        h1.setTextColor(Ui.BLUE);
        h1.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        head.addView(h1, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView h2 = new TextView(this);
        h2.setText(traceOpen ? "收起 ▲" : "展开 ▼");
        h2.setTextSize(12);
        h2.setTextColor(Ui.SUB);
        head.addView(h2);
        card.addView(head);

        if (traceOpen) {
            TextView src = new TextView(this);
            src.setText("「" + lastInputText + "」");
            src.setTextSize(13);
            src.setTextColor(Ui.INK);
            src.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 4));
            card.addView(src);

            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < r.trace.size(); i++) {
                if (i > 0) sb.append("\n");
                sb.append("· ").append(r.trace.get(i));
            }
            TextView body = new TextView(this);
            body.setText(sb.toString());
            body.setTextSize(12.5f);
            body.setTextColor(Ui.SUB);
            body.setLineSpacing(Ui.dp(this, 2), 1f);
            card.addView(body);

            String recallCtx = mnemoUi.mnemo().recallContext(lastInputText);
            if (recallCtx != null && recallCtx.length() > 0) {
                TextView mem = new TextView(this);
                mem.setText("🧠 相关记忆\n" + recallCtx);
                mem.setTextSize(12.5f);
                mem.setTextColor(Ui.SUB);
                mem.setPadding(0, Ui.dp(this, 6), 0, 0);
                card.addView(mem);
            }

            TextView result = new TextView(this);
            result.setText("→ " + r.title + (r.time > 0 ? "   " + r.timeText : ""));
            result.setTextSize(12.5f);
            result.setTextColor(Ui.BLUE);
            result.setPadding(0, Ui.dp(this, 6), 0, 0);
            card.addView(result);
        }

        card.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                traceOpen = !traceOpen;
                render();
            }
        });
        listBox.addView(card);
    }

    private void addTaskCard(final Task t) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(Ui.round(this, Ui.CARD, 18));
        card.setPadding(Ui.dp(this, 14), Ui.dp(this, 13), Ui.dp(this, 14), Ui.dp(this, 13));
        card.setElevation(Ui.dp(this, 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Ui.dp(this, 10);
        card.setLayoutParams(lp);

        View dot = new View(this);
        GradientDrawable dg = new GradientDrawable();
        dg.setShape(GradientDrawable.OVAL);
        dg.setColor(Engine.kindColor(t.kind));
        dot.setBackground(dg);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(Ui.dp(this, 9), Ui.dp(this, 9));
        dotLp.rightMargin = Ui.dp(this, 12);
        card.addView(dot, dotLp);

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText(t.title);
        title.setTextSize(16);
        title.setTextColor(t.done ? Ui.SUB : Ui.INK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        if (t.done) title.setPaintFlags(title.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
        mid.addView(title);

        StringBuilder meta = new StringBuilder();
        if (t.time > 0) {
            meta.append(Engine.fmtTime(t.time, System.currentTimeMillis())).append("  ·  ");
        }
        meta.append(Engine.kindLabel(t.kind));
        if (t.priority == 2) meta.append("  ·  重要");
        if (t.priority == 0) meta.append("  ·  不急");

        TextView sub = new TextView(this);
        sub.setText(meta.toString());
        sub.setTextSize(12.5f);
        sub.setTextColor(Ui.SUB);
        sub.setPadding(0, Ui.dp(this, 3), 0, 0);
        mid.addView(sub);

        card.addView(mid, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView check = new TextView(this);
        check.setText(t.done ? "✓" : "");
        check.setTextSize(14);
        check.setTextColor(Color.WHITE);
        check.setGravity(Gravity.CENTER);
        GradientDrawable cg = new GradientDrawable();
        cg.setShape(GradientDrawable.OVAL);
        cg.setColor(t.done ? Ui.BLUE : Color.TRANSPARENT);
        cg.setStroke(Ui.dp(this, 1.5f), t.done ? Ui.BLUE : 0xFFD1D1D6);
        check.setBackground(cg);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(Ui.dp(this, 26), Ui.dp(this, 26));
        cLp.leftMargin = Ui.dp(this, 10);
        check.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { toggleDone(t); }
        });
        card.addView(check, cLp);

        card.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                confirmDelete(t);
                return true;
            }
        });

        listBox.addView(card);
    }

    private void addEmptyState() {
        TextView tv = new TextView(this);
        String s;
        if (tab == 0) s = "今天还没有安排。\n在下面说一句话试试。";
        else if (tab == 1) s = "没有待办。";
        else if (tab == 2) s = "还没有记东西。";
        else s = "还没有任何事项。";
        tv.setText(s);
        tv.setTextSize(14);
        tv.setTextColor(Ui.SUB);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(0, Ui.dp(this, 70), 0, 0);
        tv.setLineSpacing(Ui.dp(this, 4), 1f);
        listBox.addView(tv);
    }

    // ============ actions ============

    private void submit() {
        final String text = input.getText().toString().trim();
        if (text.length() == 0) return;

        input.setText("");
        hideKeyboard();

        // Mnemo 命令：记住… / 回忆…（注入消毒在 handleCommand 内）
        if (mnemoUi.handleCommand(text)) return;

        if (LlmBrain.isReady()) {
            thinking = true;
            lastInputText = text;
            lastResult = null;
            render();
            LlmBrain.parse(this, text, new BrainCallback() {
                public void onDone(boolean ok, BrainResult result) {
                    thinking = false;
                    if (ok && result != null) applyBrainResult(text, result);
                    else applyRuleResult(text);
                }
            });
        } else {
            applyRuleResult(text);
        }
    }

    private void applyRuleResult(String text) {
        Engine.Result r = engine.parse(text);
        addTask(text, r, false);
    }

    private void applyBrainResult(String text, BrainResult br) {
        Engine.Result r = new Engine.Result();

        String kindWord = br.kind == null ? "" : br.kind;
        if (kindWord.contains("日程")) r.kind = "schedule";
        else if (kindWord.contains("提醒")) r.kind = "reminder";
        else if (kindWord.contains("笔记")) r.kind = "note";
        else r.kind = "todo";

        String title = br.title == null ? "" : br.title.trim();
        if (title.length() == 0) title = engine.parse(text).title;
        r.title = title;

        long tm = 0L;
        String phrase = br.timePhrase == null ? "" : br.timePhrase.trim();
        if (phrase.length() > 0 && !phrase.equals("无") && !phrase.contains("无")) {
            tm = engine.parse(phrase).time;
        }
        if (tm == 0L) tm = engine.parse(text).time;
        r.time = tm;
        if (tm > 0) r.timeText = Engine.fmtTime(tm, System.currentTimeMillis());

        String pri = br.priority == null ? "" : br.priority;
        if (pri.contains("高")) r.priority = 2;
        else if (pri.contains("低")) r.priority = 0;
        else r.priority = 1;

        r.confidence = 90;
        r.trace.add("模型 · " + LlmBrain.MODEL_NAME + "（本地推理）");
        r.trace.add("意图 · " + Engine.kindLabel(r.kind) + " · 标题「" + r.title + "」");
        r.trace.add(r.time > 0 ? "时间 · " + r.timeText : "时间 · 未识别");
        r.trace.add("优先级 · " + (r.priority == 2 ? "高" : r.priority == 0 ? "低" : "普通"));
        r.trace.add("置信度 · " + r.confidence + "%");

        addTask(text, r, true);
    }

    private void addTask(String text, Engine.Result r, boolean fromModel) {
        Task t = new Task();
        t.id = System.currentTimeMillis();
        t.title = r.title;
        t.kind = r.kind;
        t.time = r.time;
        t.priority = r.priority;
        t.raw = text;
        t.confidence = r.confidence;
        t.createdAt = t.id;
        tasks.add(t);

        lastResult = r;
        lastInputText = text;
        traceOpen = true;
        lastFromModel = fromModel;
        thinking = false;

        store.save(tasks);
        mnemoUi.mnemo().onTaskCreated(t.title, t.kind, text, t.time);
        if (t.time > System.currentTimeMillis()) scheduleTask(t);

        int target = (isToday(t.time) || t.time == 0) ? 0 : 3;
        selectTab(target, false);
        render();

        String when = t.time > 0 ? " · " + Engine.fmtTime(t.time, System.currentTimeMillis()) : "";
        Toast.makeText(this, "已加进" + Engine.kindLabel(t.kind) + when, Toast.LENGTH_SHORT).show();
    }

    private void hideKeyboard() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        } catch (Exception e) { /* ignore */ }
    }

    private void toggleDone(Task t) {
        t.done = !t.done;
        if (t.done) cancelTask(t);
        else if (t.time > System.currentTimeMillis()) scheduleTask(t);
        store.save(tasks);
        mnemoUi.mnemo().onTaskDone(t.title, t.done);
        render();
    }

    private void confirmDelete(final Task t) {
        new AlertDialog.Builder(this)
                .setTitle("删除这件事？")
                .setMessage(t.title)
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        cancelTask(t);
                        tasks.remove(t);
                        store.save(tasks);
                        render();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void startVoice() {
        try {
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN");
            i.putExtra(RecognizerIntent.EXTRA_PROMPT, "说出你的安排…");
            startActivityForResult(i, REQ_VOICE);
        } catch (Exception e) {
            Toast.makeText(this, "这台设备上没有语音识别", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VOICE && resultCode == RESULT_OK && data != null) {
            ArrayList<String> list = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (list != null && !list.isEmpty()) {
                input.setText(list.get(0));
                submit();
            }
        }
    }

    // ============ alarms ============

    private PendingIntent alarmIntent(Task t) {
        Intent i = new Intent(this, ReminderReceiver.class);
        i.putExtra("title", t.title);
        i.putExtra("kind", t.kind);
        i.putExtra("id", t.id);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(this, (int) (t.id % 1000000007L), i, flags);
    }

    private void scheduleTask(Task t) {
        try {
            AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
            PendingIntent pi = alarmIntent(t);
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.set(AlarmManager.RTC_WAKEUP, t.time, pi);
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t.time, pi);
            }
        } catch (Exception e) { /* ignore */ }
    }

    private void cancelTask(Task t) {
        try {
            AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
            am.cancel(alarmIntent(t));
        } catch (Exception e) { /* ignore */ }
    }

    private void rescheduleAll() {
        long now = System.currentTimeMillis();
        for (int i = 0; i < tasks.size(); i++) {
            Task t = tasks.get(i);
            if (!t.done && t.time > now) scheduleTask(t);
        }
    }

    private void askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
            } catch (Exception e) { /* ignore */ }
        }
    }

    // ============ engine dialog ============

    private String engineStatusText() {
        if (LlmBrain.isReady()) return "已就绪 · 使用 " + LlmBrain.MODEL_NAME + " 本地推理";
        if (LlmBrain.isLoading()) return "模型加载中…（首次加载要几秒）";
        if (LlmBrain.hasModel(this)) return "模型已下载，等待加载到内存";
        return "模型未下载（约 557 MB，一次下载长期用）";
    }

    private void showEngineDialog() {
        int p = Ui.dp(this, 20);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(p, Ui.dp(this, 8), p, p);

        TextView t1 = new TextView(this);
        t1.setText("本地引擎");
        t1.setTextSize(20);
        t1.setTextColor(Ui.INK);
        t1.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        box.addView(t1);

        TextView t2 = new TextView(this);
        t2.setText("本地大模型 · " + LlmBrain.MODEL_NAME + "（Google Gemma）\nGoogle LiteRT-LM 在手机上直接跑，断网也能用。\n没装模型时自动回落到内置规则引擎。");
        t2.setTextSize(13);
        t2.setTextColor(Ui.SUB);
        t2.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 12));
        box.addView(t2);

        final TextView status = new TextView(this);
        status.setTextSize(14);
        status.setTextColor(Ui.INK);
        status.setPadding(0, 0, 0, Ui.dp(this, 10));
        status.setText(engineStatusText());
        box.addView(status);

        final TextView action = new TextView(this);
        action.setTextSize(15);
        action.setGravity(Gravity.CENTER);
        action.setPadding(0, Ui.dp(this, 11), 0, Ui.dp(this, 11));
        if (LlmBrain.isReady()) {
            action.setText("已就绪");
            action.setTextColor(Ui.SUB);
            action.setBackground(Ui.round(this, Ui.FILL, 12));
        } else if (LlmBrain.isLoading()) {
            action.setText("加载中…");
            action.setTextColor(Ui.SUB);
            action.setBackground(Ui.round(this, Ui.FILL, 12));
        } else if (LlmBrain.hasModel(this)) {
            action.setText("加载模型");
            action.setTextColor(Color.WHITE);
            action.setBackground(Ui.round(this, Ui.BLUE, 12));
        } else {
            action.setText("下载模型（557 MB）");
            action.setTextColor(Color.WHITE);
            action.setBackground(Ui.round(this, Ui.BLUE, 12));
        }
        box.addView(action);

        final AlertDialog dialog = new AlertDialog.Builder(this).setView(box).create();

        action.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (LlmBrain.isReady() || LlmBrain.isLoading()) return;

                if (!LlmBrain.hasModel(MainActivity.this)) {
                    action.setText("下载中 0%");
                    action.setTextColor(Color.WHITE);
                    action.setBackground(Ui.round(MainActivity.this, Ui.SUB, 12));
                    LlmBrain.download(MainActivity.this, new ProgressCallback() {
                        public void onProgress(int pct, long got, long total) {
                            long g = got / 1024 / 1024;
                            long tt = total / 1024 / 1024;
                            action.setText("下载中 " + pct + "%  ·  " + g + "/" + tt + " MB");
                        }
                    }, new DownloadCallback() {
                        public void onDone(boolean ok, String message) {
                            if (ok) {
                                status.setText("下载完成，开始加载…");
                                action.setText("加载模型…");
                                LlmBrain.load(MainActivity.this, new LoadCallback() {
                                    public void onLoaded(boolean loaded) {
                                        if (loaded) {
                                            status.setText("已就绪 · 使用 " + LlmBrain.MODEL_NAME + " 本地推理");
                                            action.setText("已就绪");
                                            action.setBackground(Ui.round(MainActivity.this, Ui.FILL, 12));
                                            action.setTextColor(Ui.SUB);
                                        } else {
                                            status.setText("模型加载失败，继续用规则引擎");
                                            action.setText("重新加载");
                                            action.setTextColor(Color.WHITE);
                                            action.setBackground(Ui.round(MainActivity.this, Ui.BLUE, 12));
                                        }
                                    }
                                });
                            } else {
                                status.setText("下载失败：" + message);
                                action.setText("重新下载");
                                action.setBackground(Ui.round(MainActivity.this, Ui.BLUE, 12));
                            }
                        }
                    });
                } else {
                    action.setText("加载中…");
                    action.setTextColor(Ui.SUB);
                    action.setBackground(Ui.round(MainActivity.this, Ui.FILL, 12));
                    LlmBrain.load(MainActivity.this, new LoadCallback() {
                        public void onLoaded(boolean loaded) {
                            if (loaded) {
                                status.setText("已就绪 · 使用 " + LlmBrain.MODEL_NAME + " 本地推理");
                                action.setText("已就绪");
                            } else {
                                status.setText("模型加载失败，继续用规则引擎");
                                action.setText("重新加载");
                            }
                        }
                    });
                }
            }
        });

        // 规则引擎测试
        final EditText test = new EditText(this);
        test.setHint("输入一句话测试解析，比如：下周三下午三点见客户");
        test.setTextSize(14);
        test.setTextColor(Ui.INK);
        test.setHintTextColor(Ui.SUB);
        test.setBackground(Ui.round(this, Ui.FILL, 10));
        test.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = Ui.dp(this, 18);
        box.addView(test, tLp);

        final TextView out = new TextView(this);
        out.setTextSize(13);
        out.setTextColor(Ui.INK);
        out.setPadding(0, Ui.dp(this, 10), 0, 0);
        out.setText("试试「明天下午三点开会」或者「后天交房租」");
        box.addView(out);

        TextView go = new TextView(this);
        go.setText("解析一下");
        go.setTextSize(15);
        go.setTextColor(Color.WHITE);
        go.setGravity(Gravity.CENTER);
        go.setBackground(Ui.round(this, Ui.BLUE, 12));
        go.setPadding(0, Ui.dp(this, 11), 0, Ui.dp(this, 11));
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gLp.topMargin = Ui.dp(this, 10);
        go.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String s = test.getText().toString().trim();
                if (s.length() == 0) return;
                if (LlmBrain.isReady()) {
                    out.setText("模型解析中…");
                    LlmBrain.parse(MainActivity.this, s, new BrainCallback() {
                        public void onDone(boolean ok, BrainResult r) {
                            if (!ok || r == null) { out.setText("模型输出解析失败"); return; }
                            out.setText("类型 · " + r.kind + "\n标题 · " + r.title
                                    + "\n时间 · " + r.timePhrase + "\n优先级 · " + r.priority);
                        }
                    });
                } else {
                    Engine.Result r = engine.parse(s);
                    StringBuilder sb = new StringBuilder();
                    sb.append("意图 · ").append(Engine.kindLabel(r.kind)).append("\n");
                    sb.append("标题 · ").append(r.title).append("\n");
                    sb.append("时间 · ").append(r.time > 0 ? r.timeText : "未识别").append("\n");
                    sb.append("优先级 · ").append(r.priority == 2 ? "高" : r.priority == 0 ? "低" : "普通").append("\n");
                    sb.append("置信度 · ").append(r.confidence).append("%\n");
                    for (int i = 0; i < r.trace.size(); i++) {
                        sb.append("  · ").append(r.trace.get(i)).append("\n");
                    }
                    out.setText(sb.toString());
                }
            }
        });
        box.addView(go, gLp);

        TextView close = new TextView(this);
        close.setText("关闭");
        close.setTextSize(15);
        close.setTextColor(Ui.BLUE);
        close.setGravity(Gravity.CENTER);
        close.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 4));
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { dialog.dismiss(); }
        });
        box.addView(close);

        dialog.show();
    }

    // ============ helpers ============

    private boolean isToday(long ts) {
        if (ts <= 0) return false;
        Calendar a = Calendar.getInstance();
        Calendar b = Calendar.getInstance();
        b.setTimeInMillis(ts);
        return a.get(Calendar.YEAR) == b.get(Calendar.YEAR)
                && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR);
    }
}
