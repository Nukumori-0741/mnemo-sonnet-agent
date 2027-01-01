package com.zaka.aura;

public class Task {
    public long id;
    public String title = "";
    public String kind = "todo";   // schedule | todo | reminder | note
    public long time = 0L;         // 0 = 无时间
    public int priority = 1;       // 0 低 / 1 普通 / 2 高
    public boolean done = false;
    public String raw = "";
    public int confidence = 0;
    public long createdAt = 0L;
}
