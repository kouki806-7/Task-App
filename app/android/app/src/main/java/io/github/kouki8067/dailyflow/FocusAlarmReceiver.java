package io.github.kouki8067.dailyflow;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

/**
 * 【集中】の予定が始まる時刻に呼ばれ、Daily Flow を開く。
 * 開いたあとは画面側（app.js）が予定名で計測を始め、画面を固定する。
 * 自分で開けなかったとき（画面が消えている・Android の制限など）に備えて、
 * タップで開ける通知も出す（画面が消えていれば全画面で表示される）。
 */
public class FocusAlarmReceiver extends BroadcastReceiver {
    static final String CHANNEL = "focus_start";
    static final int NOTIFICATION_ID = 2003;

    @Override
    public void onReceive(Context ctx, Intent intent) {
        String title = intent.getStringExtra("title");
        if (title == null || title.isEmpty()) title = "集中の予定";

        Intent open = new Intent(ctx, MainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try { ctx.startActivity(open); } catch (Exception ignored) { }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationManager nm = ctx.getSystemService(NotificationManager.class);
                if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
                    NotificationChannel ch = new NotificationChannel(CHANNEL, "予定で自動集中", NotificationManager.IMPORTANCE_HIGH);
                    ch.setDescription("【集中】の予定が始まったときに Daily Flow を開くための通知");
                    nm.createNotificationChannel(ch);
                }
            }
            PendingIntent pi = PendingIntent.getActivity(ctx, 3, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            NotificationCompat.Builder b = new NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_timer)
                .setContentTitle("集中の時間です")
                .setContentText("「" + title + "」— タップして計測を始める")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setAutoCancel(true)
                .setTimeoutAfter(15 * 60 * 1000)
                .setColor(0xFFF97316)
                .setContentIntent(pi)
                .setFullScreenIntent(pi, true);
            NotificationManagerCompat.from(ctx).notify(NOTIFICATION_ID, b.build());
        } catch (SecurityException ignored) {
            // 通知が許可されていない
        }
    }
}
