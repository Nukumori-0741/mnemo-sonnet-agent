package com.zaka.aura;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Aura 内置引擎：中文自然语言 -> 结构化事项。
 * 全本地规则 + 打分，不联网、不依赖外部模型。
 */
public class Engine {

    public static class Result {
        public String title = "";
        public String kind = "todo";
        public long time = 0L;
        public int priority = 1;
        public int confidence = 60;
        public String timeText = "";
        public List<String> trace = new ArrayList<String>();
        public List<String> hits = new ArrayList<String>();
    }

    static class Slot {
        boolean hasDate = false;
        int dayOffset = 0;
        int month = -1;
        int day = -1;
        int weekday = -1;
        boolean nextWeek = false;
        boolean hasTime = false;
        int hour = -1;
        int minute = 0;
        boolean relative = false;
        long relativeMs = 0L;
        String period = null;
    }

    private static final Pattern RE_MD = Pattern.compile("(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*[日号]?");
    private static final Pattern RE_WEEK = Pattern.compile("(下下|下|这|本)?\\s*(?:周|星期|礼拜)\\s*([一二三四五六日天1-7])");
    private static final Pattern RE_DAYWORD = Pattern.compile("大后天|后天|明天|明日|明儿|明早|明晚|今早|今晚|今天|今日|昨天|前天|周末");
    private static final Pattern RE_DAYNUM = Pattern.compile("(?<![\\d月])(\\d{1,2})\\s*[号日]");
    private static final Pattern RE_TIME = Pattern.compile(
            "(上午|早上|早晨|凌晨|中午|下午|傍晚|晚上|夜里|晚|早)?\\s*" +
            "([0-9]{1,2}|[一二三四五六七八九十]{1,3})\\s*(?:[:：]|点|时)\\s*" +
            "(半|一刻|三刻|[0-9]{1,2}|[一二三四五六七八九十]{1,3})?\\s*分?");
    private static final Pattern RE_PERIOD = Pattern.compile("上午|早上|早晨|凌晨|中午|下午|傍晚|晚上|夜里");
    private static final Pattern RE_RELATIVE = Pattern.compile(
            "([0-9]{1,3}|半|一|两|几)\\s*个?\\s*(分钟|小时|钟头|天|周|星期|礼拜)\\s*(?:后|之后|以后)");
    private static final Pattern RE_RELATIVE_SOFT = Pattern.compile("一会儿|待会|稍后|等会|过会");

    private static final String[] KIND_SCHEDULE = {
            "会议", "开会", "例会", "面谈", "面试", "上课", "讲课", "听课", "看病", "看医生", "复诊", "吃饭", "聚餐",
            "约会", "约", "出发", "航班", "高铁", "火车", "飞机", "电影", "讲座", "考试", "汇报", "演示", "答辩",
            "健身", "生日", "婚礼", "活动", "发布会", "见客户", "见朋友", "体检", "剪头", "取货", "报名"
    };
    private static final String[] KIND_REMINDER = {"提醒", "叫我", "叫醒", "闹钟", "别忘", "别忘了", "记得", "惦记"};
    private static final String[] KIND_TODO = {
            "待办", "要做", "需要", "完成", "买", "交", "发", "写", "做", "修", "改", "打", "准备", "预约",
            "联系", "回复", "检查", "洗", "整理", "提交", "打印", "寄", "还", "续费", "缴", "订"
    };
    private static final String[] KIND_NOTE = {"记一下", "记下", "记住", "笔记", "备忘", "记录", "想到", "灵感"};

    private static final String[] HIGH_WORDS = {
            "紧急", "马上", "立刻", "立即", "尽快", "重要", "必须", "务必", "一定要", "千万别忘", "最高优先级", "urgent", "asap", "!!", "！！"
    };
    private static final String[] LOW_WORDS = {"有空", "闲了", "改天", "随便", "不急", "想起来", "maybe"};

    private static final String[] FILLER = {
            "帮我", "给我", "提醒我一下", "提醒我", "提醒", "记得", "别忘了", "别忘", "我要", "我想", "我得", "我需要",
            "记一下", "记下", "记录一下", "记录", "添加", "新增", "待办", "任务", "日程", "安排", "一下"
    };

    public Result parse(String input) {
        Result r = new Result();
        String text = input == null ? "" : input.trim();
        r.title = text;
        if (text.isEmpty()) {
            r.trace.add("输入为空，什么都没解析到");
            return r;
        }

        List<int[]> spans = new ArrayList<int[]>();
        Slot s = new Slot();

        // ---------- 1. 日期 ----------
        Matcher m = RE_MD.matcher(text);
        if (m.find()) {
            s.hasDate = true;
            s.month = Integer.parseInt(m.group(1));
            s.day = Integer.parseInt(m.group(2));
            spans.add(new int[]{m.start(), m.end()});
        }

        if (!s.hasDate) {
            m = RE_WEEK.matcher(text);
            if (m.find()) {
                s.hasDate = true;
                s.weekday = weekdayOf(m.group(2));
                s.nextWeek = "下".equals(m.group(1)) || "下下".equals(m.group(1));
                spans.add(new int[]{m.start(), m.end()});
            }
        }

        if (!s.hasDate) {
            m = RE_DAYWORD.matcher(text);
            if (m.find()) {
                String w = m.group();
                spans.add(new int[]{m.start(), m.end()});
                if (w.equals("大后天")) { s.hasDate = true; s.dayOffset = 3; }
                else if (w.equals("后天")) { s.hasDate = true; s.dayOffset = 2; }
                else if (w.equals("明天") || w.equals("明日") || w.equals("明儿")) { s.hasDate = true; s.dayOffset = 1; }
                else if (w.equals("明早")) { s.hasDate = true; s.dayOffset = 1; s.period = "早上"; }
                else if (w.equals("明晚")) { s.hasDate = true; s.dayOffset = 1; s.period = "晚上"; }
                else if (w.equals("今早")) { s.hasDate = true; s.dayOffset = 0; s.period = "早上"; }
                else if (w.equals("今晚")) { s.hasDate = true; s.dayOffset = 0; s.period = "晚上"; }
                else if (w.equals("今天") || w.equals("今日")) { s.hasDate = true; s.dayOffset = 0; }
                else if (w.equals("昨天")) { s.hasDate = true; s.dayOffset = -1; }
                else if (w.equals("前天")) { s.hasDate = true; s.dayOffset = -2; }
                else if (w.equals("周末")) { s.hasDate = true; s.weekday = Calendar.SATURDAY; }
            }
        }

        if (!s.hasDate) {
            m = RE_DAYNUM.matcher(text);
            if (m.find()) {
                s.hasDate = true;
                s.day = Integer.parseInt(m.group(1));
                s.month = Calendar.getInstance().get(Calendar.MONTH) + 1;
                spans.add(new int[]{m.start(), m.end()});
            }
        }

        // ---------- 2. 时刻 ----------
        m = RE_TIME.matcher(text);
        if (m.find()) {
            int h = parseNum(m.group(2));
            if (h >= 0 && h <= 24) {
                s.hasTime = true;
                s.hour = h == 24 ? 0 : h;
                s.minute = 0;
                String mm = m.group(3);
                if (mm != null && !mm.isEmpty()) {
                    if (mm.equals("半")) s.minute = 30;
                    else if (mm.equals("一刻")) s.minute = 15;
                    else if (mm.equals("三刻")) s.minute = 45;
                    else {
                        int v = parseNum(mm);
                        if (v >= 0 && v < 60) s.minute = v;
                    }
                }
                s.period = m.group(1) != null ? m.group(1) : s.period;
                spans.add(new int[]{m.start(), m.end()});
            }
        }

        if (s.period == null) {
            m = RE_PERIOD.matcher(text);
            if (m.find()) {
                s.period = m.group();
                spans.add(new int[]{m.start(), m.end()});
            }
        }

        // ---------- 3. 相对时间 ----------
        m = RE_RELATIVE.matcher(text);
        if (m.find()) {
            int n = parseNum(m.group(1));
            String unit = m.group(2);
            long ms = 0;
            if (unit.equals("分钟")) ms = n * 60L * 1000L;
            else if (unit.equals("小时") || unit.equals("钟头")) ms = n * 3600L * 1000L;
            else if (unit.equals("天")) ms = n * 86400L * 1000L;
            else ms = n * 7L * 86400L * 1000L;
            s.relative = true;
            s.relativeMs = ms;
            s.hasTime = true;
            s.hasDate = true;
            spans.add(new int[]{m.start(), m.end()});
        } else if (RE_RELATIVE_SOFT.matcher(text).find()) {
            m = RE_RELATIVE_SOFT.matcher(text);
            m.find();
            s.relative = true;
            s.relativeMs = 30L * 60L * 1000L;
            s.hasTime = true;
            s.hasDate = true;
            spans.add(new int[]{m.start(), m.end()});
        }

        // ---------- 4. 算时间戳 ----------
        Calendar now = Calendar.getInstance();
        if (s.relative) {
            r.time = now.getTimeInMillis() + s.relativeMs;
        } else if (s.hasDate || s.hasTime) {
            r.time = computeTime(now, s);
        }

        // ---------- 5. 意图识别 ----------
        String hit = null;
        if (matchesAny(text, KIND_NOTE)) {
            r.kind = "note";
            hit = firstMatch(text, KIND_NOTE);
        } else if (matchesAny(text, KIND_REMINDER)) {
            r.kind = "reminder";
            hit = firstMatch(text, KIND_REMINDER);
        } else if (s.hasTime) {
            String sh = firstMatch(text, KIND_SCHEDULE);
            if (sh != null) { r.kind = "schedule"; hit = sh; }
            else {
                String th = firstMatch(text, KIND_TODO);
                if (th != null) { r.kind = "todo"; hit = th; }
                else { r.kind = "schedule"; hit = "有时间没关键词"; }
            }
        } else {
            String th = firstMatch(text, KIND_TODO);
            r.kind = "todo";
            hit = th != null ? th : "默认待办";
        }
        if (hit != null && !hit.equals("默认待办") && !hit.equals("有时间没关键词")) r.hits.add(hit);

        // ---------- 6. 优先级 ----------
        String hi = firstMatch(text, HIGH_WORDS);
        String lo = firstMatch(text, LOW_WORDS);
        if (hi != null) { r.priority = 2; r.hits.add("优先级词:" + hi); }
        else if (lo != null) { r.priority = 0; r.hits.add("优先级词:" + lo); }

        // ---------- 7. 标题 ----------
        r.title = cleanTitle(text, spans);
        if (r.title.isEmpty()) r.title = text;

        // ---------- 8. 时间文案 ----------
        if (r.time > 0) r.timeText = fmtTime(r.time, now.getTimeInMillis());

        // ---------- 9. 置信度 + 思考过程 ----------
        int conf = 46;
        if (s.hasDate) conf += 14;
        if (s.hasTime) conf += 16;
        if (s.relative) conf += 6;
        if (hit != null && !hit.equals("默认待办") && !hit.equals("有时间没关键词")) conf += 14;
        if (hi != null || lo != null) conf += 4;
        if (r.title.length() >= 2 && r.title.length() < text.length()) conf += 4;
        if (conf > 99) conf = 99;
        r.confidence = conf;

        r.trace.add("意图 · " + kindLabel(r.kind) + (r.hits.isEmpty() ? "" : "（" + r.hits.get(0) + "）"));
        if (r.time > 0) r.trace.add("时间 · " + r.timeText);
        else r.trace.add("时间 · 未识别到，按待办处理");
        r.trace.add("优先级 · " + (r.priority == 2 ? "高" : r.priority == 0 ? "低" : "普通"));
        r.trace.add("置信度 · " + r.confidence + "%");

        return r;
    }

    // ================= helpers =================

    public static String kindLabel(String kind) {
        if ("schedule".equals(kind)) return "日程";
        if ("reminder".equals(kind)) return "提醒";
        if ("note".equals(kind)) return "笔记";
        return "待办";
    }

    public static int kindColor(String kind) {
        if ("schedule".equals(kind)) return Ui.BLUE;
        if ("reminder".equals(kind)) return Ui.ORANGE;
        if ("note".equals(kind)) return Ui.PURPLE;
        return Ui.GREEN;
    }

    private static long computeTime(Calendar now, Slot s) {
        Calendar c = (Calendar) now.clone();
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);

        if (s.month > 0 && s.day > 0) {
            c.set(Calendar.MONTH, s.month - 1);
            c.set(Calendar.DAY_OF_MONTH, Math.min(s.day, c.getActualMaximum(Calendar.DAY_OF_MONTH)));
            if (c.getTimeInMillis() < now.getTimeInMillis() - 86400000L) c.add(Calendar.YEAR, 1);
        } else if (s.weekday > 0) {
            int today = c.get(Calendar.DAY_OF_WEEK);
            int diff = (s.weekday - today + 7) % 7;
            if (s.nextWeek) diff = diff + 7;
            c.add(Calendar.DAY_OF_MONTH, diff);
        } else if (s.hasDate) {
            c.add(Calendar.DAY_OF_MONTH, s.dayOffset);
        }

        if (s.hasTime) {
            int h = s.hour;
            if (s.period != null) {
                if (s.period.startsWith("下午") || s.period.startsWith("傍晚") || s.period.startsWith("晚上") || s.period.startsWith("夜") || s.period.equals("晚")) {
                    if (h < 12) h += 12;
                } else if (s.period.startsWith("中午")) {
                    if (h < 12) h = 12;
                } else if (s.period.startsWith("凌晨")) {
                    if (h == 12) h = 0;
                }
            }
            c.set(Calendar.HOUR_OF_DAY, h);
            c.set(Calendar.MINUTE, s.minute);
            if (!s.hasDate && c.getTimeInMillis() <= now.getTimeInMillis()) {
                c.add(Calendar.DAY_OF_MONTH, 1);
            }
        } else {
            // 只有日期没时刻：默认 09:00
            c.set(Calendar.HOUR_OF_DAY, 9);
            c.set(Calendar.MINUTE, 0);
            if (c.getTimeInMillis() < now.getTimeInMillis()) c.add(Calendar.DAY_OF_MONTH, 1);
        }
        return c.getTimeInMillis();
    }

    private static int weekdayOf(String ch) {
        if (ch == null) return -1;
        switch (ch) {
            case "一": case "1": return Calendar.MONDAY;
            case "二": case "2": return Calendar.TUESDAY;
            case "三": case "3": return Calendar.WEDNESDAY;
            case "四": case "4": return Calendar.THURSDAY;
            case "五": case "5": return Calendar.FRIDAY;
            case "六": case "6": return Calendar.SATURDAY;
            case "日": case "天": case "7": return Calendar.SUNDAY;
            default: return -1;
        }
    }

    private static int parseNum(String s) {
        if (s == null || s.isEmpty()) return -1;
        boolean allDigit = true;
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) { allDigit = false; break; }
        }
        if (allDigit) return Integer.parseInt(s);

        int val = 0;
        int i = 0;
        if (s.startsWith("十")) { val = 10; i = 1; }
        String digits = "零一二三四五六七八九";
        for (; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '十') {
                if (val == 0) val = 10;
                else if (val == 1 || val == 2 || val == 3) val = val * 10;
            } else {
                int d = digits.indexOf(ch);
                if (d < 0) return -1;
                val = val + d;
            }
        }
        return val;
    }

    private static boolean matchesAny(String text, String[] words) {
        return firstMatch(text, words) != null;
    }

    private static String firstMatch(String text, String[] words) {
        for (int i = 0; i < words.length; i++) {
            if (text.contains(words[i])) return words[i];
        }
        return null;
    }

    private static String cleanTitle(String text, List<int[]> spans) {
        char[] chars = text.toCharArray();
        for (int i = 0; i < spans.size(); i++) {
            int[] sp = spans.get(i);
            for (int j = sp[0]; j < sp[1] && j < chars.length; j++) chars[j] = ' ';
        }
        String t = new String(chars);
        for (int i = 0; i < FILLER.length; i++) {
            t = t.replace(FILLER[i], " ");
        }
        t = t.replaceAll("[，,。.、；;：:]+", " ");
        t = t.replaceAll("\\s+", " ").trim();
        if (t.startsWith("在") && t.length() > 1) t = t.substring(1).trim();
        if (t.startsWith("的") && t.length() > 1) t = t.substring(1).trim();
        return t;
    }

    public static String fmtTime(long ts, long nowTs) {
        Calendar a = Calendar.getInstance();
        a.setTimeInMillis(nowTs);
        Calendar b = Calendar.getInstance();
        b.setTimeInMillis(ts);
        int da = dayIndex(a);
        int db = dayIndex(b);
        int diff = db - da;
        String hm = String.format(Locale.CHINA, "%02d:%02d", b.get(Calendar.HOUR_OF_DAY), b.get(Calendar.MINUTE));
        if (diff == 0) return "今天 " + hm;
        if (diff == 1) return "明天 " + hm;
        if (diff == 2) return "后天 " + hm;
        if (diff == -1) return "昨天 " + hm;
        String[] wd = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};
        return (b.get(Calendar.MONTH) + 1) + "月" + b.get(Calendar.DAY_OF_MONTH) + "日 " + wd[b.get(Calendar.DAY_OF_WEEK) - 1] + " " + hm;
    }

    private static int dayIndex(Calendar c) {
        return c.get(Calendar.YEAR) * 400 + c.get(Calendar.MONTH) * 31 + c.get(Calendar.DAY_OF_MONTH);
    }
}
