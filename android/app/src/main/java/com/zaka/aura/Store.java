package com.zaka.aura;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.util.ArrayList;
import java.util.List;

public class Store {
    private final File file;

    public Store(Context ctx) {
        file = new File(ctx.getFilesDir(), "tasks.json");
    }

    public ArrayList<Task> load() {
        ArrayList<Task> list = new ArrayList<Task>();
        if (!file.exists()) return list;
        try {
            FileInputStream in = new FileInputStream(file);
            BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();
            JSONArray arr = new JSONArray(sb.toString());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Task t = new Task();
                t.id = o.optLong("id");
                t.title = o.optString("title");
                t.kind = o.optString("kind", "todo");
                t.time = o.optLong("time", 0L);
                t.priority = o.optInt("priority", 1);
                t.done = o.optBoolean("done", false);
                t.raw = o.optString("raw", "");
                t.confidence = o.optInt("confidence", 0);
                t.createdAt = o.optLong("createdAt", 0L);
                list.add(t);
            }
        } catch (Exception e) {
            // 数据损坏就当空列表，不崩
        }
        return list;
    }

    public void save(List<Task> tasks) {
        try {
            JSONArray arr = new JSONArray();
            for (int i = 0; i < tasks.size(); i++) {
                Task t = tasks.get(i);
                JSONObject o = new JSONObject();
                o.put("id", t.id);
                o.put("title", t.title);
                o.put("kind", t.kind);
                o.put("time", t.time);
                o.put("priority", t.priority);
                o.put("done", t.done);
                o.put("raw", t.raw);
                o.put("confidence", t.confidence);
                o.put("createdAt", t.createdAt);
                arr.put(o);
            }
            FileOutputStream out = new FileOutputStream(file);
            OutputStreamWriter w = new OutputStreamWriter(out, "UTF-8");
            w.write(arr.toString());
            w.close();
        } catch (Exception e) {
            // 忽略
        }
    }
}
