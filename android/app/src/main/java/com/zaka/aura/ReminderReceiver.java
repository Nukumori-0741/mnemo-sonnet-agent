package com.zaka.aura;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class ReminderReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String title = intent.getStringExtra("title");
        String kind = intent.getStringExtra("kind");
        long taskId = intent.getLongExtra("id", System.currentTimeMillis());
        if (title == null || title.isEmpty()) {
            title = "你有一件事到点啦";
        }
        if (kind == null || kind.isEmpty()) {
            kind = "reminder";
        }
        try {
            Notifier.show(context, taskId, title, kind);
        } catch (Exception e) {
            // ignore
        }
    }
}
