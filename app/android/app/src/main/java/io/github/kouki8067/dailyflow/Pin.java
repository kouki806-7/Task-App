package io.github.kouki8067.dailyflow;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.getcapacitor.Plugin;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 設定画面（通知へのアクセス・使用状況へのアクセスなど）を開く前に、画面の固定を外す。
 * 固定中は設定アプリを開けないため。計測はそのまま（画面側が戻ってきたら固定し直す）。
 */
final class Pin {
    private Pin() { }

    static boolean isPinned(Context ctx) {
        ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
        return am != null && am.getLockTaskModeState() != ActivityManager.LOCK_TASK_MODE_NONE;
    }

    /** 固定を外して、外れるまで（最大 1.5 秒）待つ。固定していなければ何もしない */
    static void release(Plugin p) {
        Context ctx = p.getContext();
        Activity act = p.getActivity();
        if (act == null || !isPinned(ctx)) return;
        CountDownLatch latch = new CountDownLatch(1);
        Runnable stop = () -> { try { act.stopLockTask(); } catch (Exception ignored) { } finally { latch.countDown(); } };
        if (Looper.myLooper() == Looper.getMainLooper()) stop.run();
        else new Handler(Looper.getMainLooper()).post(stop);
        try {
            latch.await(1500, TimeUnit.MILLISECONDS);
            for (int i = 0; i < 15 && isPinned(ctx); i++) Thread.sleep(100);
        } catch (InterruptedException ignored) { }
    }
}
