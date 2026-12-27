package com.feiplay.nativeui;

import android.net.Uri;
import android.util.Log;
import android.text.TextUtils;
import android.util.Base64;

import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.LiveChannelGroup;
import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.util.DefaultConfig;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.OkGoHelper;
import com.github.tvbox.osc.util.live.TxtSubscribe;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.orhanobut.hawk.Hawk;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 直播源加载，照现版 A 的 LiveRepository 逻辑搬到原生层：
 * loadLiveConfig 只登记 lives，core 的 loadLiveApi 只造一个占位分组
 * （组名就是订阅地址、频道为空），必须再把订阅正文拉回来
 * 经 TxtSubscribe 解析、ApiConfig.loadLives 落成分组/频道。
 * 原生版第一版漏了这一步，真机就只剩一个写着 m3u 地址的空胶囊。
 *
 * 全部阻塞调用，放后台线程。
 */
final class LiveLoader {
    private LiveLoader() {}

    private static final String TAG = "LiveLoader";
    // load/switch 共用 ApiConfig 全局分组与直播源序号：串行执行，
    // 连点切源/刷新与切源并发时后者排队等前者完，不再互相踩分组。
    private static final Object LOAD_LOCK = new Object();
    // 最近一次订阅拉取失败原因（LOAD_LOCK 内读写），回填到界面错误文案，
    // 不再异常全吞只剩一句「没有返回频道」无从定位。
    private static String lastFetchError = "";

    static final class Result {
        List<LiveChannelGroup> groups = new ArrayList<>();
        List<String> variantNames = new ArrayList<>();
        int variantIndex = 0;
        String logoTemplate = "";
        String configEpg = "";
        String error = "";
    }

    /** 首次加载：拉直播配置 → 占位分组则拉订阅正文解析。 */
    static Result load() {
        synchronized (LOAD_LOCK) {
            Result r = new Result();
            String err = loadConfig();
            if (err != null) { r.error = err; return r; }
            fillFromCurrent(r);
            return r;
        }
    }

    /** 多直播源切换：选 lives[] 的另一项重新走 loadLiveApi + 拉正文。 */
    static Result switchVariant(int index) {
        synchronized (LOAD_LOCK) {
            return switchVariantLocked(index);
        }
    }

    private static Result switchVariantLocked(int index) {
        Result r = new Result();
        JsonArray list = liveGroupList();
        if (index < 0 || index >= list.size()) { r.error = "这个直播源不存在，换一个看看。"; return r; }
        ApiConfig.setLiveGroupIndex(index);
        try {
            ApiConfig.get().loadLiveApi(list.get(index).getAsJsonObject());
        } catch (Throwable th) {
            Log.e(TAG, "switchVariant failed", th);
            r.error = "直播源切换失败，换一个看看。（" + brief(th) + "）";
            return r;
        }
        fillFromCurrent(r);
        if (r.groups.isEmpty() && TextUtils.isEmpty(r.error)) r.error = "这个直播源没有解析出频道，换一个看看。";
        return r;
    }

    private static void fillFromCurrent(Result r) {
        JsonObject obj = currentLivesObject();
        initLiveJar(obj);
        r.variantNames = variantNames();
        r.variantIndex = ApiConfig.getLiveGroupIndex();
        if (obj != null) {
            if (obj.has("logo")) {
                try { r.logoTemplate = obj.get("logo").getAsString(); } catch (Throwable ignored) {}
            }
            if (obj.has("epg")) {
                try { r.configEpg = obj.get("epg").getAsString(); } catch (Throwable ignored) {}
            }
        }
        // 手动直播源条目的 epg/logo（设置-直播配置填的）优先于接口 lives 自带：
        // 之前只存了订阅地址、没这两字段，订阅没带 x-tvg-url 时节目单只剩默认源查不到。
        org.json.JSONObject entry = Prefs.currentLiveEntry();
        String liveUa = "";
        if (entry != null) {
            if (!entry.optString("epg").isEmpty()) r.configEpg = entry.optString("epg");
            if (!entry.optString("logo").isEmpty()) r.logoTemplate = entry.optString("logo");
            // 手动源填的 UA 加载订阅正文时也要带：之前只在播放时带，
            // 探测/保存能过、正式加载被源站按 UA 拦下就是丢在这里。
            liveUa = entry.optString("ua").trim();
        }
        if (liveUa.isEmpty() && obj != null) {
            try {
                if (obj.has("ua")) liveUa = obj.get("ua").getAsString().trim();
                else if (obj.has("header") && obj.get("header").isJsonObject()) {
                    com.google.gson.JsonObject h = obj.getAsJsonObject("header");
                    if (h.has("User-Agent")) liveUa = h.get("User-Agent").getAsString().trim();
                    else if (h.has("user-agent")) liveUa = h.get("user-agent").getAsString().trim();
                }
            } catch (Throwable th) {
                Log.w(TAG, "read lives ua failed", th);
            }
        }
        // 用户在直播配置自填的节目单地址最高优先（独立键，不被接口加载覆盖）
        String userEpg = Prefs.str("native_user_epg_url", "");
        if (!userEpg.trim().isEmpty()) r.configEpg = userEpg.trim();
        List<LiveChannelGroup> groups = new ArrayList<>(ApiConfig.get().getChannelGroupList());
        if (isPlaceholder(groups)) {
            groups = loadProxyLives(groups.get(0).getGroupName(), liveUa);
            if (groups == null) {
                r.error = "直播源没有返回频道，检查接口或稍后重试。"
                        + (lastFetchError.isEmpty() ? "" : "（" + lastFetchError + "）");
                return;
            }
        }
        // 只留有频道的分组；组名是地址的占位分组绝不进界面。
        for (LiveChannelGroup g : groups) {
            if (g.getLiveChannels() != null && !g.getLiveChannels().isEmpty()
                    && !isUrlName(g.getGroupName())) {
                r.groups.add(g);
            }
        }
        if (r.groups.isEmpty()) r.error = "当前直播源没有解析出频道，换个直播源或检查接口。";
    }

    /** core 占位分组：只有一个分组、没频道、组名是订阅地址。 */
    private static boolean isPlaceholder(List<LiveChannelGroup> groups) {
        if (groups.size() != 1) return false;
        LiveChannelGroup g = groups.get(0);
        boolean empty = g.getLiveChannels() == null || g.getLiveChannels().isEmpty();
        return empty && isUrlName(g.getGroupName());
    }

    private static boolean isUrlName(String name) {
        return name != null && (name.startsWith("http://") || name.startsWith("https://"));
    }

    private static String loadConfig() {
        final String[] error = new String[1];
        final boolean[] done = new boolean[1];
        final Object lock = new Object();
        ApiConfig.get().loadLiveConfig(true, new ApiConfig.LoadConfigCallback() {
            @Override public void success() {
                synchronized (lock) { done[0] = true; lock.notifyAll(); }
            }
            @Override public void error(String msg) {
                synchronized (lock) {
                    done[0] = true;
                    error[0] = "-1".equals(msg) ? "还没填接口。回首页到「设置」填接口地址后再来。"
                            : "直播加载失败，回首页检查接口地址后重试。（" + msg + "）";
                    lock.notifyAll();
                }
            }
            @Override public void notice(String msg) {}
        });
        synchronized (lock) {
            // 必须等本次回调：旧版只要已有旧分组就不等，直接拿上个源的
            // 分组当新源结果（切源/换接口后频道还是旧的即此）。
            // 等待窗与拉取预算对齐：首拉默认客户端 + 多路绕行 30 秒封顶，
            // 给 65 秒；超时明说失败，绝不拿旧分组冒充。
            long deadline = System.currentTimeMillis() + 65_000;
            while (!done[0]) {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) {
                    Log.e(TAG, "loadLiveConfig timeout");
                    return "直播加载超时，检查网络或接口地址后重试。";
                }
                try { lock.wait(remain); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return "直播加载被中断，请重试。";
                }
            }
        }
        return error[0];
    }

    private static JsonArray liveGroupList() {
        try {
            JsonArray list = Hawk.get(HawkConfig.LIVE_GROUP_LIST, new JsonArray());
            return list == null ? new JsonArray() : list;
        } catch (Throwable th) {
            return new JsonArray();
        }
    }

    private static JsonObject currentLivesObject() {
        JsonArray list = liveGroupList();
        int pos = ApiConfig.getLiveGroupIndex();
        if (pos < 0 || pos >= list.size()) return null;
        try { return list.get(pos).getAsJsonObject(); } catch (Throwable th) { return null; }
    }

    private static List<String> variantNames() {
        JsonArray list = liveGroupList();
        List<String> names = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            String name = "";
            try { name = list.get(i).getAsJsonObject().get("name").getAsString(); } catch (Throwable ignored) {}
            names.add(TextUtils.isEmpty(name) ? "直播源" + (i + 1) : name);
        }
        return names;
    }

    /** type=3 时把直播 spider 设为当前（照 A 版 initLiveJar）。 */
    private static void initLiveJar(JsonObject obj) {
        if (obj == null) return;
        String type = "0";
        try { type = obj.get("type").getAsString(); } catch (Throwable ignored) {}
        if (!"3".equals(type)) return;
        String jar = "";
        try {
            if (obj.has("jar")) {
                jar = obj.get("jar").getAsString();
            } else if (obj.has("api")) {
                String api = obj.get("api").getAsString();
                String ext = "";
                if (obj.has("ext")) {
                    if (obj.get("ext").isJsonObject() || obj.get("ext").isJsonArray()) {
                        ext = obj.get("ext").toString();
                    } else {
                        ext = DefaultConfig.safeJsonString(obj, "ext", "");
                    }
                }
                jar = TextUtils.isEmpty(ext) ? api : api + "?extend=" + ext;
            }
        } catch (Throwable ignored) {}
        if (!TextUtils.isEmpty(jar)) {
            try { ApiConfig.get().setLiveJar(jar); } catch (Throwable ignored) {}
        }
    }

    /** 占位地址解出订阅正文，TxtSubscribe 解析成分组/频道。 */
    private static List<LiveChannelGroup> loadProxyLives(String proxyUrl, String ua) {
        lastFetchError = "";
        String body = liveSourceBody(proxyUrl, ua);
        if (TextUtils.isEmpty(body)) return null;
        String headerEpg = headerEpg(body);
        if (!TextUtils.isEmpty(headerEpg)) {
            try { Hawk.put(HawkConfig.EPG_URL, headerEpg); } catch (Throwable ignored) {}
        }
        ApiConfig.get().loadLives(TxtSubscribe.parseToJsonArray(localLinkFix(body)));
        List<LiveChannelGroup> groups = new ArrayList<>(ApiConfig.get().getChannelGroupList());
        return groups.isEmpty() ? null : groups;
    }

    /** m3u 头上的节目单地址：x-tvg-url / url-tvg / tvg-url，整份列表共用。 */
    private static String headerEpg(String body) {
        if (TextUtils.isEmpty(body)) return "";
        String head = body.length() > 4096 ? body.substring(0, 4096) : body;
        for (String key : new String[]{"x-tvg-url=\"", "url-tvg=\"", "tvg-url=\""}) {
            int i = head.indexOf(key);
            if (i >= 0) {
                int start = i + key.length();
                int end = head.indexOf('"', start);
                if (end > start) return head.substring(start, end).trim();
            }
        }
        return "";
    }

    /** 一条直播源的订阅正文（照 A 版 liveSourceBody）。 */
    private static String liveSourceBody(String proxyUrl, String ua) {
        Uri uri;
        try { uri = Uri.parse(proxyUrl); } catch (Throwable th) { return null; }
        String host = uri.getHost() == null ? "" : uri.getHost();
        if ("127.0.0.1".equals(host) || "localhost".equals(host)) {
            String path = uri.getPath() == null ? "" : uri.getPath();
            if (path.startsWith("/proxy")) {
                // do=live 只是把订阅地址塞进 ext，本机代理没有这个动作，直接解 ext
                if ("live".equals(uri.getQueryParameter("do"))) return extSourceBody(uri, ua);
                return proxyBody(uri);
            }
            // 127.0.0.1:5266/iptv.m3u 这类本地服务地址：直接拉，拉到 m3u/txt 就用；
            // 拉不到或不是订阅正文，再问 py 爬虫要订阅（照 A 版）。
            String body = fetchText(proxyUrl, ua);
            if (isSubscriptionBody(body)) return body;
            String spider = spiderPlaylist();
            return TextUtils.isEmpty(spider) ? body : spider;
        }
        return extSourceBody(uri, ua);
    }

    /** 正文像不像订阅：m3u 头，或 txt 的 #genre# 分组行。 */
    static boolean isSubscriptionBody(String body) {
        if (TextUtils.isEmpty(body)) return false;
        return body.contains("#EXTM3U") || body.contains("#genre#");
    }

    /** ext 参数里的真实直播源地址，py/js 走 spider.liveContent，其余直接拉。 */
    private static String extSourceBody(Uri uri, String ua) {
        String ext = uri.getQueryParameter("ext");
        if (TextUtils.isEmpty(ext)) {
            // 非本地直连地址（占位组名就是远程 m3u/txt）：直接拉它本身。
            String url = uri.toString();
            return isUrlName(url) ? fetchText(url, ua) : null;
        }
        String url = decodeExt(ext);
        String lower = url.trim().toLowerCase();
        if (!lower.startsWith("http://") && !lower.startsWith("https://")
                && !lower.startsWith("rtsp://") && !lower.startsWith("rtmp://")
                && !lower.startsWith("rtp://")) {
            return null;
        }
        if (!url.contains(".py") && !url.contains(".js")) return fetchText(url, ua);
        return withTimeout(ApiConfig.get().getLiveConnectTimeoutSeconds(),
                () -> ApiConfig.get().getLiveCSP(url).liveContent(url));
    }

    /** ext 一般是 base64 的地址，个别配置直接写地址。 */
    private static String decodeExt(String ext) {
        if (ext.startsWith("http")) return ext;
        try {
            return new String(Base64.decode(ext,
                    Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP), StandardCharsets.UTF_8);
        } catch (Throwable th) {
            Log.w(TAG, "decode ext failed", th);
            return "";
        }
    }

    private static String proxyBody(Uri uri) {
        Map<String, String> params = new LinkedHashMap<>();
        for (String name : uri.getQueryParameterNames()) {
            String v = uri.getQueryParameter(name);
            params.put(name, v == null ? "" : v);
        }
        try { return readProxy(ApiConfig.get().proxyLocal(params)); }
        catch (Throwable th) { Log.e(TAG, "proxy live failed", th); lastFetchError = brief(th); return null; }
    }

    /** 本地端口型直播源：让配置里的 py 爬虫用 type=link 出整份订阅。 */
    private static String spiderPlaylist() {
        for (String key : ApiConfig.get().getPySiteKeys()) {
            Map<String, String> params = new HashMap<>();
            params.put("do", "py");
            params.put("siteKey", key);
            params.put("type", "link");
            String body;
            try { body = readProxy(ApiConfig.get().proxyLocal(params)); }
            catch (Throwable th) { Log.w(TAG, "spider playlist failed " + key, th); continue; }
            if (body != null && body.contains("#EXTM3U")) return body;
        }
        return null;
    }

    /** 爬虫代理返回 [code, mime, body]，只要正文。 */
    private static String readProxy(Object[] result) {
        if (result == null || result.length < 3) return null;
        Object data = result[2];
        String body = null;
        try {
            if (data instanceof InputStream) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                try (InputStream in = (InputStream) data) {
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                body = out.toString("UTF-8");
            } else if (data instanceof byte[]) {
                body = new String((byte[]) data, StandardCharsets.UTF_8);
            } else if (data instanceof String) {
                body = (String) data;
            }
        } catch (Throwable th) {
            Log.e(TAG, "read proxy body failed", th);
            lastFetchError = brief(th);
        }
        return TextUtils.isEmpty(body) ? null : body;
    }

    static String fetchText(String url) { return fetchText(url, null); }

    static String fetchText(String url, String ua) {
        try {
            return OkGoHelper.fetchLiveText(url,
                    ua == null || ua.trim().isEmpty() ? null : ua.trim());
        } catch (Throwable th) {
            Log.e(TAG, "fetch live text failed: " + url, th);
            lastFetchError = brief(th);
            return null;
        }
    }

    private static String brief(Throwable th) {
        String m = th == null ? "" : th.getMessage();
        if (m == null || m.trim().isEmpty()) {
            m = th == null ? "未知错误" : th.getClass().getSimpleName();
        }
        m = m.trim();
        return m.length() > 120 ? m.substring(0, 120) : m;
    }

    /** 爬虫按默认 9978 拼的本地代理地址换成实际端口。 */
    private static String localLinkFix(String body) {
        String address = "";
        try { address = ControlManager.get().getAddress(true); } catch (Throwable ignored) {}
        if (address == null) address = "";
        address = address.trim();
        while (address.endsWith("/")) address = address.substring(0, address.length() - 1);
        if (address.isEmpty() || "http://127.0.0.1:9978".equals(address)) return body;
        return body.replace("http://127.0.0.1:9978", address);
    }

    private static String withTimeout(int seconds, Callable<String> call) {
        ExecutorService exec = Executors.newSingleThreadExecutor();
        try {
            Future<String> f = exec.submit(call);
            return f.get(Math.max(5, seconds), TimeUnit.SECONDS);
        } catch (Throwable th) {
            Log.e(TAG, "live spider timeout/failed", th);
            lastFetchError = brief(th);
            return null;
        } finally {
            exec.shutdownNow();
        }
    }
}
