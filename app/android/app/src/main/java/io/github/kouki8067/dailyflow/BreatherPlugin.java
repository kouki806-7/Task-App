package io.github.kouki8067.dailyflow;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * 息抜き（Notion・respon・写真だけ開ける時間）。
 * 計測中に固定を外して Notion を開き、その間も計測は続ける。
 * Notion・ホーム画面・通知パネル以外のアプリが前に出たら、それを記録して Daily Flow を前に戻す
 * （画面側が、その時刻にさかのぼって計測を一時停止する）。
 * どのアプリが前にあるかは「使用状況へのアクセス」の許可で確かめる。
 *
 * JS: Capacitor.Plugins.Breather
 *   getStatus() → { apps: [{ key, pkg, label }], notionInstalled, usageGranted, active, violation }
 *   openUsageSettings()
 *   openApp({ key })        固定を外して許可したアプリ（notion / respon / photos）を開き、見張りを始める
 *   openNotion()            openApp({ key: 'notion' }) と同じ
 *   stop()                  見張りをやめる（Daily Flow に戻ったとき）
 *   addListener('violation', ({ pkg, app, at }) => ...)
 */
@CapacitorPlugin(name = "Breather")
public class BreatherPlugin extends Plugin {
    static final String NOTION = "notion.id";
    /** 写真: Google フォトを優先し、なければ機種のギャラリー */
    static final String[] PHOTOS = {
        "com.google.android.apps.photos", "com.google.android.apps.photosgo",
        "com.sec.android.gallery3d", "com.miui.gallery", "com.coloros.gallery3d",
        "com.oneplus.gallery", "com.android.gallery3d", "com.sonyericsson.album", "jp.co.sharp.android.gallery"
    };
    /** 許可したアプリから開かれる、写真の選択・ファイル選択・共有・権限の確認などの画面（移っても止めない） */
    static final String[] HELPERS = {
        "com.android.systemui", "com.android.intentresolver",
        "com.google.android.providers.media.module", "com.android.providers.media.module",
        "com.google.android.documentsui", "com.android.documentsui",
        "com.google.android.permissioncontroller", "com.android.permissioncontroller"
    };
    private static final int NOTIFICATION_ID = 2004;
    private static final String CHANNEL = "breather";

    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean active = false;
    private long lastQuery = 0;
    private JSObject violation = null;
    private Set<String> allowed = new HashSet<>();

    private final Runnable watch = new Runnable() {
        @Override public void run() {
            if (!active) return;
            String pkg = latestForeground();
            if (pkg != null && !allowed.contains(pkg)) {
                onViolation(pkg);
                return;
            }
            main.postDelayed(this, 1500);
        }
    };

    private boolean installed(String pkg) {
        try { getContext().getPackageManager().getPackageInfo(pkg, 0); return true; }
        catch (PackageManager.NameNotFoundException e) { return false; }
    }

    /** 起動できるアプリの中から、名前で探す（respon は配布元によって識別名が変わるため） */
    private String findByLabel(java.util.regex.Pattern re) {
        try {
            PackageManager pm = getContext().getPackageManager();
            Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            for (ResolveInfo ri : pm.queryIntentActivities(main, 0)) {
                if (ri.activityInfo == null) continue;
                String lb = String.valueOf(ri.loadLabel(pm));
                if (re.matcher(lb).find() || re.matcher(ri.activityInfo.packageName).find()) return ri.activityInfo.packageName;
            }
        } catch (Exception ignored) { }
        return null;
    }

    /** key → パッケージ名（入っていなければ null） */
    private String resolve(String key) {
        switch (key) {
            case "notion":
                return installed(NOTION) ? NOTION : null;
            case "respon":
                return findByLabel(java.util.regex.Pattern.compile("respon|レスポン", java.util.regex.Pattern.CASE_INSENSITIVE));
            case "photos":
                for (String p : PHOTOS) if (installed(p) && getContext().getPackageManager().getLaunchIntentForPackage(p) != null) return p;
                return findByLabel(java.util.regex.Pattern.compile("^(フォト|写真|ギャラリー|アルバム|Photos|Gallery)$", java.util.regex.Pattern.CASE_INSENSITIVE));
            default:
                return null;
        }
    }

    private com.getcapacitor.JSArray appsList() {
        com.getcapacitor.JSArray arr = new com.getcapacitor.JSArray();
        for (String key : new String[] { "notion", "respon", "photos" }) {
            String pkg = resolve(key);
            if (pkg == null) continue;
            JSObject o = new JSObject();
            o.put("key", key);
            o.put("pkg", pkg);
            o.put("label", label(pkg));
            arr.put(o);
        }
        return arr;
    }

    private boolean usageGranted() {
        try {
            AppOpsManager ops = (AppOpsManager) getContext().getSystemService(Context.APP_OPS_SERVICE);
            int mode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                ? ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), getContext().getPackageName())
                : ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), getContext().getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Exception e) {
            return false;
        }
    }

    /** 見張りを始めてから前に出たアプリのうち、いちばん新しいもの */
    private String latestForeground() {
        try {
            UsageStatsManager usm = (UsageStatsManager) getContext().getSystemService(Context.USAGE_STATS_SERVICE);
            long now = System.currentTimeMillis();
            UsageEvents ev = usm.queryEvents(lastQuery - 2000, now);
            lastQuery = now;
            String last = null;
            UsageEvents.Event e = new UsageEvents.Event();
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e);
                if (e.getEventType() == UsageEvents.Event.ACTIVITY_RESUMED) last = e.getPackageName();
            }
            return last;
        } catch (Exception e) {
            return null;
        }
    }

    private String label(String pkg) {
        try {
            PackageManager pm = getContext().getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            return String.valueOf(pm.getApplicationLabel(ai));
        } catch (Exception e) {
            return pkg;
        }
    }

    /** Notion・respon・写真・Daily Flow・ホーム画面・通知パネル・写真やファイルの選択画面は移ってもよい */
    private Set<String> buildAllowed() {
        Set<String> s = new HashSet<>(Arrays.asList(getContext().getPackageName()));
        s.addAll(Arrays.asList(HELPERS));
        for (String key : new String[] { "notion", "respon", "photos" }) {
            String p = resolve(key);
            if (p != null) s.add(p);
        }
        try {
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            for (ResolveInfo ri : getContext().getPackageManager().queryIntentActivities(home, 0)) {
                if (ri.activityInfo != null) s.add(ri.activityInfo.packageName);
            }
        } catch (Exception ignored) { }
        return s;
    }

    private void onViolation(String pkg) {
        active = false;
        violation = new JSObject();
        violation.put("pkg", pkg);
        violation.put("app", label(pkg));
        violation.put("at", System.currentTimeMillis());
        // Daily Flow を前に戻す（戻れなければ通知から）
        Activity act = getActivity();
        try {
            Intent back = new Intent(getContext(), MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            getContext().startActivity(back);
        } catch (Exception ignored) { }
        try {
            ActivityManager am = (ActivityManager) getContext().getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null && act != null) am.moveTaskToFront(act.getTaskId(), 0);
        } catch (Exception ignored) { }
        postNotification(label(pkg));
        if (Trusted.isTrusted(this)) notifyListeners("violation", violation);
    }

    private void postNotification(String app) {
        Context ctx = getContext();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationManager nm = ctx.getSystemService(NotificationManager.class);
                if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
                    NotificationChannel ch = new NotificationChannel(CHANNEL, "息抜き", NotificationManager.IMPORTANCE_HIGH);
                    ch.setDescription("許可していないアプリを開いて計測を止めたときの通知");
                    nm.createNotificationChannel(ch);
                }
            }
            Intent back = new Intent(ctx, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(ctx, 4, back, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            NotificationCompat.Builder b = new NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_timer)
                .setContentTitle("計測を一時停止しました")
                .setContentText("許可していないアプリ（" + app + "）を開いたため。タップで Daily Flow に戻る")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setTimeoutAfter(30 * 60 * 1000)
                .setColor(0xFFF97316)
                .setContentIntent(pi);
            NotificationManagerCompat.from(ctx).notify(NOTIFICATION_ID, b.build());
        } catch (SecurityException ignored) { }
    }

    @Override
    protected void handleOnResume() {
        // Daily Flow に戻ってきたら見張りは終わり（違反の記録は画面側が受け取るまで残す）
        active = false;
        main.removeCallbacks(watch);
        try { NotificationManagerCompat.from(getContext()).cancel(NOTIFICATION_ID); } catch (Exception ignored) { }
    }

    @PluginMethod
    public void getStatus(PluginCall call) {
        if (!Trusted.check(this, call)) return;
        JSObject r = new JSObject();
        com.getcapacitor.JSArray apps = appsList();
        r.put("apps", apps);
        r.put("notionInstalled", installed(NOTION));
        r.put("usageGranted", usageGranted());
        r.put("active", active);
        r.put("violation", violation == null ? JSObject.NULL : violation);
        // 一度渡した違反の記録は消す
        violation = null;
        call.resolve(r);
    }

    @PluginMethod
    public void openUsageSettings(PluginCall call) {
        if (!Trusted.check(this, call)) return;
        Pin.release(this);   // 固定中は設定画面を開けないので外す（計測は続く。戻ったら画面側が固定し直す）
        try {
            Intent i = new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) i.setData(Uri.parse("package:" + getContext().getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { getContext().startActivity(i); }
            catch (Exception e) {
                getContext().startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
            call.resolve();
        } catch (Exception e) {
            call.reject("設定画面を開けませんでした");
        }
    }

    @PluginMethod
    public void openNotion(PluginCall call) {
        if (!Trusted.check(this, call)) return;
        openKey("notion", call);
    }

    @PluginMethod
    public void openApp(PluginCall call) {
        if (!Trusted.check(this, call)) return;
        openKey(call.getString("key", ""), call);
    }

    private void openKey(String key, PluginCall call) {
        String pkg = resolve(key);
        if (pkg == null) { call.reject("アプリが入っていません", "NOT_INSTALLED"); return; }
        if (!usageGranted()) { call.reject("使用状況へのアクセスが許可されていません", "NO_USAGE"); return; }
        Intent launch = getContext().getPackageManager().getLaunchIntentForPackage(pkg);
        Activity act = getActivity();
        if (launch == null || act == null) { call.reject("アプリを開けませんでした"); return; }
        main.post(() -> {
            try {
                ActivityManager am = (ActivityManager) getContext().getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null && am.getLockTaskModeState() != ActivityManager.LOCK_TASK_MODE_NONE) act.stopLockTask();
            } catch (Exception ignored) { }
            main.postDelayed(() -> {
                try {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    getContext().startActivity(launch);
                } catch (Exception e) {
                    call.reject("アプリを開けませんでした");
                    return;
                }
                allowed = buildAllowed();
                violation = null;
                lastQuery = System.currentTimeMillis();
                active = true;
                main.removeCallbacks(watch);
                // アプリが前に出るまで少し待ってから見張りを始める
                main.postDelayed(watch, 2000);
                call.resolve();
            }, 400);
        });
    }

    @PluginMethod
    public void stop(PluginCall call) {
        if (!Trusted.check(this, call)) return;
        active = false;
        main.removeCallbacks(watch);
        call.resolve();
    }
}
