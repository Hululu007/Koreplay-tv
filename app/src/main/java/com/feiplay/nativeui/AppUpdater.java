package com.feiplay.nativeui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 应用内更新（自愿）：启动后台查 GitHub 最新 Release，有新版才弹窗显更新日志；
 * 弹窗可关闭/稍后，不强制、不自动下载，必须用户点「立即更新」才下载安装。
 * 设置-关于里可手动检查（手动查不受「稍后」记录影响）。
 *
 * 版本口径：内部 versionName 与 Release 标签对齐（本包 1.6.3 = v1.6.3 内容），
 * 按语义版本逐段比较，远程 <= 当前一律不报更新，杜绝自己误报自己。
 */
final class AppUpdater {
    private static final String API_LATEST =
            "https://api.github.com/repos/wentuo121/FeiPlay-TV/releases/latest";
    // 国内直连 GitHub 慢/不通：镜像前缀兜底（下载与接口都试），直连排最后。
    // 镜像只当传输通道：下完核大小、包名、版本号，接口给了 sha256 还核摘要，
    // 签名不一致系统安装器也会拦，不会装进来路不明的包。
    private static final String[] MIRRORS = {
            "https://gh-proxy.com/",
            "https://ghfast.top/",
            "https://mirror.ghproxy.com/",
            "",
    };
    private static final String PREFS = "app_updater";
    private static final String KEY_SKIPPED = "skipped_version";

    private static boolean checking = false;
    private static boolean downloading = false;
    private static volatile boolean cancelDownload = false;

    private AppUpdater() {}

    private static final class Release {
        String version;      // 1.6.4（不带 v）
        String notes;        // 更新日志原文
        String apkUrl;
        long apkSize;
        String sha256;       // 可空
    }

    /** manual=true：设置里手动检查，结果如何都给反馈；false：启动自动查，静默。 */
    static void check(Activity act, boolean manual) {
        if (act == null || act.isFinishing() || checking || downloading) return;
        checking = true;
        if (manual) toast(act, "正在检查更新…");
        new Thread(() -> {
            Release rel = null;
            String error = null;
            try {
                rel = fetchLatest();
            } catch (Throwable e) {
                error = e.getMessage();
            }
            final Release found = rel;
            final String err = error;
            act.runOnUiThread(() -> {
                checking = false;
                if (act.isFinishing()) return;
                if (found == null) {
                    if (manual) toast(act, "检查更新失败，网络不通或 GitHub 暂时连不上"
                            + (err == null || err.isEmpty() ? "" : "（" + err + "）"));
                    return;
                }
                String current = currentVersion(act);
                if (compareVersion(found.version, current) <= 0) {
                    if (manual) toast(act, "已是最新版 v" + current);
                    return;
                }
                if (!manual && found.version.equals(
                        prefs(act).getString(KEY_SKIPPED, ""))) {
                    return; // 这一版用户点过稍后，启动不再打扰；手动查仍会弹
                }
                showUpdateDialog(act, current, found);
            });
        }, "app-update-check").start();
    }

    // ------------------------------------------------------------ 查最新版

    private static Release fetchLatest() throws Exception {
        Exception last = null;
        for (String mirror : MIRRORS) {
            try {
                String body = httpGetText(mirror + API_LATEST, 8000, 12000);
                JSONObject json = new JSONObject(body);
                if (json.optBoolean("draft", false)
                        || json.optBoolean("prerelease", false)) {
                    throw new Exception("最新发布是草稿/预发布，已跳过");
                }
                Release rel = new Release();
                rel.version = normalizeVersion(json.optString("tag_name", ""));
                if (rel.version.isEmpty()) throw new Exception("发布标签不是版本号");
                rel.notes = json.optString("body", "").trim();
                JSONArray assets = json.optJSONArray("assets");
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject a = assets.optJSONObject(i);
                        if (a == null) continue;
                        String name = a.optString("name", "");
                        if (!name.toLowerCase(Locale.ROOT).endsWith(".apk")) continue;
                        rel.apkUrl = a.optString("browser_download_url", "");
                        rel.apkSize = a.optLong("size", 0);
                        String digest = a.optString("digest", "");
                        if (digest.startsWith("sha256:")) {
                            rel.sha256 = digest.substring("sha256:".length()).trim();
                        }
                        if (name.startsWith("FeiPlay")) break;
                    }
                }
                if (rel.apkUrl == null || rel.apkUrl.isEmpty()) {
                    throw new Exception("这一版没有安装包附件");
                }
                return rel;
            } catch (Exception e) {
                last = e;
            }
        }
        throw last == null ? new Exception("连不上 GitHub") : last;
    }

    private static String httpGetText(String url, int connectMs, int readMs)
            throws Exception {
        HttpURLConnection conn = open(url, connectMs, readMs);
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
            try (InputStream in = conn.getInputStream();
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > 1024 * 1024) throw new Exception("响应过大");
                }
                return out.toString("UTF-8");
            }
        } finally {
            conn.disconnect();
        }
    }

    private static HttpURLConnection open(String url, int connectMs, int readMs)
            throws Exception {
        HttpURLConnection conn =
                (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(connectMs);
        conn.setReadTimeout(readMs);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "FeiPlay-TV");
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        return conn;
    }

    // ------------------------------------------------------------ 版本比较

    static String currentVersion(Context ctx) {
        try {
            PackageInfo info = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0);
            if (info.versionName != null && !info.versionName.isEmpty()) {
                return normalizeVersion(info.versionName);
            }
        } catch (Throwable ignored) {}
        return "0";
    }

    /** "v1.6.3" / "1.6.3" -> "1.6.3"；非数字段截掉（如 1.6.3-beta -> 1.6.3）。 */
    static String normalizeVersion(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        StringBuilder out = new StringBuilder();
        for (String part : s.split("\\.")) {
            String digits = part.replaceAll("[^0-9].*$", "");
            if (digits.isEmpty()) break;
            if (out.length() > 0) out.append('.');
            out.append(Integer.parseInt(digits));
        }
        return out.toString();
    }

    /** 逐段比数字：a>b 返回正，a<b 返回负，相等 0。段数不同补 0。 */
    static int compareVersion(String a, String b) {
        String[] pa = normalizeVersion(a).split("\\.");
        String[] pb = normalizeVersion(b).split("\\.");
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            int va = i < pa.length && !pa[i].isEmpty() ? Integer.parseInt(pa[i]) : 0;
            int vb = i < pb.length && !pb[i].isEmpty() ? Integer.parseInt(pb[i]) : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    // ------------------------------------------------------------ 弹窗

    private static Dialog baseDialog(Activity act, LinearLayout panel, int widthDp) {
        Dialog dialog = new Dialog(act);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(panel);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawableResource(android.R.color.transparent);
            win.setLayout(Ui.dp(act, widthDp), ViewGroup.LayoutParams.WRAP_CONTENT);
            win.setGravity(Gravity.CENTER);
        }
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);
        return dialog;
    }

    private static LinearLayout panel(Activity act) {
        LinearLayout panel = new LinearLayout(act);
        panel.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(act, 28);
        panel.setPadding(pad, Ui.dp(act, 24), pad, Ui.dp(act, 24));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Ui.PANEL);
        bg.setCornerRadius(Ui.dp(act, 18));
        bg.setStroke(Ui.dp(act, 1), Color.argb(90, 255, 255, 255));
        panel.setBackground(bg);
        return panel;
    }

    private static void addText(Activity act, LinearLayout parent, String text,
                                float sp, int color, boolean bold, int topDp) {
        TextView tv = Ui.text(act, text, sp, color);
        if (bold) tv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(act, topDp);
        parent.addView(tv, lp);
    }

    private static Button addButtonRow(Activity act, LinearLayout parent,
                                       String[] labels, Runnable[] actions) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Button first = null;
        for (int i = 0; i < labels.length; i++) {
            Button btn = Ui.capsule(act, labels[i]);
            final Runnable action = actions[i];
            btn.setOnClickListener(v -> { if (action != null) action.run(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, Ui.dp(act, 48), 1f);
            if (i > 0) lp.leftMargin = Ui.dp(act, 14);
            row.addView(btn, lp);
            if (first == null) first = btn;
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(act, 20);
        parent.addView(row, lp);
        return first;
    }

    private static void showUpdateDialog(Activity act, String current, Release rel) {
        LinearLayout panel = panel(act);
        addText(act, panel, "发现新版本 v" + rel.version, 24, Ui.TEXT, true, 0);
        String size = rel.apkSize > 0
                ? String.format(Locale.ROOT, " · 约 %.1f MB", rel.apkSize / 1048576.0)
                : "";
        addText(act, panel, "当前版本 v" + current + size + "，更新不更新你说了算。",
                14, Ui.MUTED, false, 8);

        String notes = cleanNotes(rel.notes);
        ScrollView scroll = new ScrollView(act);
        scroll.setFocusable(false);
        TextView body = Ui.text(act,
                notes.isEmpty() ? "这一版没有写更新日志。" : notes, 15, Ui.TEXT);
        body.setLineSpacing(0, 1.35f);
        scroll.addView(body);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(act, 220));
        slp.topMargin = Ui.dp(act, 14);
        panel.addView(scroll, slp);

        final Dialog[] holder = new Dialog[1];
        Button updateBtn = addButtonRow(act, panel,
                new String[]{"立即更新", "稍后再说", "关闭"},
                new Runnable[]{
                        () -> {
                            holder[0].dismiss();
                            startDownload(act, rel);
                        },
                        () -> {
                            prefs(act).edit().putString(KEY_SKIPPED, rel.version)
                                    .apply();
                            holder[0].dismiss();
                            toast(act, "好，这一版不再提醒；想更新去设置-关于里手动检查。");
                        },
                        () -> holder[0].dismiss(),
                });
        Dialog dialog = baseDialog(act, panel, 640);
        holder[0] = dialog;
        dialog.show();
        // 焦点落「立即更新」，左右键在三颗之间走，返回键直接关（不更新）
        updateBtn.post(updateBtn::requestFocus);
    }

    /** 更新日志去掉 Markdown 记号，纯文本显示。 */
    private static String cleanNotes(String notes) {
        if (notes == null) return "";
        StringBuilder out = new StringBuilder();
        for (String line : notes.split("\n")) {
            String s = line.trim()
                    .replaceAll("^#{1,6}\\s*", "")
                    .replaceAll("^[-*]\\s+", "· ")
                    .replace("**", "")
                    .replace("`", "");
            if (out.length() > 0) out.append('\n');
            out.append(s);
        }
        return out.toString().trim();
    }

    // ------------------------------------------------------------ 下载安装

    private static void startDownload(Activity act, Release rel) {
        if (downloading) return;
        downloading = true;
        cancelDownload = false;

        LinearLayout panel = panel(act);
        addText(act, panel, "正在下载 v" + rel.version, 22, Ui.TEXT, true, 0);
        TextView status = Ui.text(act, "连接中…", 14, Ui.MUTED);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        stlp.topMargin = Ui.dp(act, 10);
        panel.addView(status, stlp);
        ProgressBar bar = new ProgressBar(act, null,
                android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgress(0);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(act, 10));
        blp.topMargin = Ui.dp(act, 14);
        panel.addView(bar, blp);

        final Dialog[] holder = new Dialog[1];
        Button cancelBtn = addButtonRow(act, panel,
                new String[]{"取消下载"},
                new Runnable[]{() -> {
                    cancelDownload = true;
                    holder[0].dismiss();
                }});
        Dialog dialog = baseDialog(act, panel, 560);
        holder[0] = dialog;
        dialog.setCancelable(false); // 下载中返回键不误关，用「取消下载」
        dialog.show();
        cancelBtn.post(cancelBtn::requestFocus);

        new Thread(() -> {
            File apk = null;
            String error = null;
            try {
                apk = downloadApk(act, rel, (done, total) ->
                        act.runOnUiThread(() -> {
                            if (!dialog.isShowing()) return;
                            if (total > 0) {
                                int pct = (int) (done * 100 / total);
                                bar.setProgress(pct);
                                status.setText(String.format(Locale.ROOT,
                                        "已下载 %.1f / %.1f MB（%d%%）",
                                        done / 1048576.0, total / 1048576.0, pct));
                            } else {
                                status.setText(String.format(Locale.ROOT,
                                        "已下载 %.1f MB", done / 1048576.0));
                            }
                        }));
            } catch (Throwable e) {
                error = e.getMessage();
            }
            final File doneFile = apk;
            final String err = error;
            act.runOnUiThread(() -> {
                downloading = false;
                if (dialog.isShowing()) dialog.dismiss();
                if (act.isFinishing()) return;
                if (cancelDownload) {
                    toast(act, "已取消下载，没有更新。");
                    return;
                }
                if (doneFile == null) {
                    toast(act, "下载失败，镜像和直连都没下完"
                            + (err == null || err.isEmpty() ? "" : "（" + err + "）")
                            + "。稍后再试，或去项目主页手动下载。");
                    return;
                }
                install(act, doneFile, rel);
            });
        }, "app-update-download").start();
    }

    private interface Progress {
        void onProgress(long done, long total);
    }

    private static File downloadApk(Activity act, Release rel, Progress progress)
            throws Exception {
        File dir = new File(act.getCacheDir(), "update");
        if (!dir.exists()) dir.mkdirs();
        File part = new File(dir, "FeiPlay-v" + rel.version + ".apk.part");
        File apk = new File(dir, "FeiPlay-v" + rel.version + ".apk");

        List<String> urls = new ArrayList<>();
        for (String mirror : MIRRORS) urls.add(mirror + rel.apkUrl);

        Exception last = null;
        for (String url : urls) {
            if (cancelDownload) throw new Exception("已取消");
            try {
                downloadOne(url, part, rel.apkSize, progress);
                verifyApk(act, part, rel);
                if (apk.exists()) apk.delete();
                if (!part.renameTo(apk)) throw new Exception("保存安装包失败");
                return apk;
            } catch (Exception e) {
                last = e;
                if (part.exists()) part.delete();
                if (cancelDownload) throw e;
            }
        }
        throw last == null ? new Exception("下载失败") : last;
    }

    private static void downloadOne(String url, File part, long expectSize,
                                    Progress progress) throws Exception {
        HttpURLConnection conn = open(url, 10000, 30000);
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
            long total = conn.getContentLengthLong();
            if (total <= 0) total = expectSize;
            long done = 0;
            long lastReport = 0;
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(part)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancelDownload) throw new Exception("已取消");
                    out.write(buf, 0, n);
                    done += n;
                    long now = System.currentTimeMillis();
                    if (now - lastReport >= 200) {
                        lastReport = now;
                        progress.onProgress(done, total);
                    }
                }
            }
            progress.onProgress(done, total);
            if (expectSize > 0 && done != expectSize) {
                throw new Exception("下载不完整（" + done + "/" + expectSize + "）");
            }
        } finally {
            conn.disconnect();
        }
    }

    /** 下完先核：包名对、版本号比当前新、接口给了 sha256 就核摘要。 */
    private static void verifyApk(Activity act, File file, Release rel)
            throws Exception {
        PackageInfo info = act.getPackageManager()
                .getPackageArchiveInfo(file.getAbsolutePath(), 0);
        if (info == null) throw new Exception("安装包损坏");
        if (!act.getPackageName().equals(info.packageName)) {
            throw new Exception("安装包包名不对，已丢弃");
        }
        if (compareVersion(info.versionName, currentVersion(act)) <= 0) {
            throw new Exception("下到的不是新版，已丢弃");
        }
        if (rel.sha256 != null && !rel.sha256.isEmpty()) {
            String actual = sha256(file);
            if (!actual.equalsIgnoreCase(rel.sha256)) {
                throw new Exception("安装包校验没过，已丢弃");
            }
        }
    }

    private static String sha256(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder out = new StringBuilder();
        for (byte b : md.digest()) out.append(String.format(Locale.ROOT, "%02x", b));
        return out.toString();
    }

    private static void install(Activity act, File apk, Release rel) {
        // Android 8+ 装未知来源要单独授权：没授权先引导去开，开完回来手动检查再点更新
        if (Build.VERSION.SDK_INT >= 26
                && !act.getPackageManager().canRequestPackageInstalls()) {
            LinearLayout panel = panel(act);
            addText(act, panel, "还差一步授权", 22, Ui.TEXT, true, 0);
            addText(act, panel,
                    "系统不让 FeiPlay 直接装更新。点「去授权」打开「允许安装未知应用」，"
                            + "回来再到设置-关于点检查更新，就能装 v" + rel.version + "。",
                    15, Ui.MUTED, false, 10);
            final Dialog[] holder = new Dialog[1];
            Button goBtn = addButtonRow(act, panel,
                    new String[]{"去授权", "以后再说"},
                    new Runnable[]{
                            () -> {
                                holder[0].dismiss();
                                try {
                                    act.startActivity(new Intent(
                                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                            Uri.parse("package:" + act.getPackageName())));
                                } catch (Throwable e) {
                                    toast(act, "打不开授权页，去系统设置里给 FeiPlay 开安装权限。");
                                }
                            },
                            () -> holder[0].dismiss(),
                    });
            Dialog dialog = baseDialog(act, panel, 600);
            holder[0] = dialog;
            dialog.show();
            goBtn.post(goBtn::requestFocus);
            return;
        }
        try {
            Uri uri = FileProvider.getUriForFile(act,
                    act.getPackageName() + ".fileprovider", apk);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(intent);
            toast(act, "安装包已下好，在系统安装界面点安装即可，配置不会丢。");
        } catch (Throwable e) {
            toast(act, "拉不起系统安装界面：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------ 小工具

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static void toast(Activity act, String msg) {
        Toast.makeText(act, msg, Toast.LENGTH_LONG).show();
    }

}
