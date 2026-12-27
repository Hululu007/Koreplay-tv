package com.feiplay.nativeui;

import android.text.TextUtils;
import android.util.Log;

import com.github.tvbox.osc.util.EpgUtil;
import com.github.tvbox.osc.util.OkGoHelper;
import com.github.tvbox.osc.util.HawkConfig;
import com.orhanobut.hawk.Hawk;

import org.json.JSONArray;
import org.json.JSONObject;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import java.io.StringReader;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/**
 * 节目单（今天）：照现版 A 的 LiveEpg 逻辑收窄到原生直播页要的
 * 「正在播 / 接下来」两行。地址优先级：配置 epg → m3u 的 x-tvg-url
 * （Hawk EPG_URL）→ 内置默认源；自定义源查不到再问默认源。
 * 支持 diyp JSON 和 XMLTV 两种正文。阻塞调用，放后台线程。
 * 回看（过去 7 天节目单+回看地址）这一版没接，报告里明说。
 */
final class LiveEpgNative {
    private LiveEpgNative() {}

    private static final String DEFAULT_EPG = "http://epg.51zmt.top:8000/api/diyp/?ch={name}&date={date}";
    // 兜底 XMLTV（七天）：默认 diyp 源查不到/死了时再问，陕西卫视等卫视有数
    static final String FALLBACK_XMLTV = "https://raw.githubusercontent.com/plsy1/epg/main/e/seven-days.xml.gz";
    private static final TimeZone GMT8 = TimeZone.getTimeZone("GMT+8:00");
    private static final Pattern CCTV = Pattern.compile("(?i)^(CCTV\\d+(?:\\+|K)?)(?:[\\u4e00-\\u9fa5].*|$)");
    private static final ConcurrentHashMap<String, List<Program>> CACHE = new ConcurrentHashMap<>();
    // 整份 XMLTV 正文缓存（按 URL，30 分钟）：七天共用一份，不再逐天重下载。
    private static final ConcurrentHashMap<String, Object[]> BODY_CACHE = new ConcurrentHashMap<>();
    // XMLTV 解析索引缓存（按正文指纹只留一份）：七天/换台只 DOM 解析一次，
    // 之前每一天都把整份七天文件重新 DOM 解析一遍，弱电视直接拖死。
    private static volatile XmlIndex xmlIndexCache = null;
    // 已证死的整份文件源（回 HTML 页/403，如 aptv 的 pp.xml.gz 与 xml）：
    // 记住后后续频道/天数直接跳过，不再每轮串行烧超时饿死后面的默认源。
    // 原版 A 无总时限能等到默认源，我们 18 秒封顶必须先把死源剔掉。
    private static final Set<String> DEAD_SOURCES =
            Collections.newSetFromMap(new ConcurrentHashMap<>());

    /** 换台取消令牌：cancel() 真取消在途 OkHttp Call，循环逐段查 cancelled，
     *  不再只是丢弃结果、旧台请求还占着网络与解析。 */
    static final class Token {
        volatile boolean cancelled = false;
        private final Set<okhttp3.Call> calls =
                Collections.synchronizedSet(new HashSet<>());
        void cancel() {
            cancelled = true;
            synchronized (calls) {
                for (okhttp3.Call c : calls) {
                    try { c.cancel(); } catch (Throwable ignored) {}
                }
            }
        }
        void add(okhttp3.Call c) {
            calls.add(c);
            if (cancelled) { try { c.cancel(); } catch (Throwable ignored) {} }
        }
        void remove(okhttp3.Call c) { calls.remove(c); }
    }

    private static final class XmlIndex {
        final int hash; final int len;
        // 归一化台名/id -> channel id 集合；channel id -> 全部节目（七天）
        final Map<String, Set<String>> nameToIds = new HashMap<>();
        final Map<String, List<Program>> byChannel = new HashMap<>();
        XmlIndex(int h, int l) { hash = h; len = l; }
    }

    static final class Program {
        final String title; final long start; final long stop;
        Program(String t, long s, long e) { title = t; start = s; stop = e; }
    }

    /** 台标兜底 + EPG 查询名：配置 logo 模板优先，false 关闭，否则查内置 epg_data。 */
    static String[] resolveLogoAndTag(String channelName, String channelLogo, String logoTemplate) {
        String realName = normalize(firstPart(channelName));
        String tagName = realName;
        String logo = "";
        if (TextUtils.isEmpty(logoTemplate)) {
            try {
                String[] info = EpgUtil.getEpgInfo(realName);
                if (info != null) {
                    if (info.length > 0) logo = info[0];
                    if (info.length > 1 && !TextUtils.isEmpty(info[1])) tagName = info[1];
                }
            } catch (Throwable ignored) {}
        } else if (!"false".equals(logoTemplate)) {
            logo = logoTemplate.replace("{name}", tagName);
        }
        if (!TextUtils.isEmpty(channelLogo)) logo = channelLogo;
        return new String[]{logo == null ? "" : logo, tagName};
    }

    private static String address(String configEpg) {
        try {
            String user = Hawk.get("native_user_epg_url", "");
            if (user != null && user.trim().length() >= 5) return user.trim();
        } catch (Throwable ignored) {}
        if (configEpg != null && configEpg.trim().length() >= 5) return configEpg.trim();
        String fromSource = "";
        try { fromSource = Hawk.get(HawkConfig.EPG_URL, ""); } catch (Throwable ignored) {}
        if (fromSource != null && fromSource.trim().length() >= 5) return fromSource.trim();
        return DEFAULT_EPG;
    }

    /** 今天节目单（按开始时间排序），查不到返回空表。 */
    static List<Program> today(String channelName, String tagName, String configEpg,
                               String channelEpg, String tvgId, String tvgName) {
        return forDate(new Date(), channelName, tagName, configEpg, channelEpg,
                tvgId, tvgName, null);
    }

    static List<Program> today(String channelName, String tagName, String configEpg,
                               String channelEpg, String tvgId, String tvgName, Token token) {
        return forDate(new Date(), channelName, tagName, configEpg, channelEpg,
                tvgId, tvgName, token);
    }

    /**
     * 任意一天节目单（今天与过去六天共用一条链）：总预算 18 秒封顶、
     * 单请求 callTimeout 按剩余预算收紧——旧版四源×多候选名串行、
     * 每请求 connect+read 各 10 秒，最坏 140 秒以上节目单才出。
     * XMLTV 整份正文与解析索引跨天缓存，七天只下载/解析一次。
     */
    static List<Program> forDate(Date date, String channelName, String tagName,
                                 String configEpg, String channelEpg,
                                 String tvgId, String tvgName, Token token) {
        String key = channelName + "_" + dayFormat().format(date);
        List<Program> cached = CACHE.get(key);
        if (cached != null) return cached;
        if (token != null && token.cancelled) return new ArrayList<>();
        List<String> sources = new ArrayList<>();
        addSources(sources, address(configEpg));
        addSources(sources, channelEpg);
        if (!sources.contains(DEFAULT_EPG)) sources.add(DEFAULT_EPG);
        if (!sources.contains(FALLBACK_XMLTV)) sources.add(FALLBACK_XMLTV);
        List<String> names = queryNames(channelName, tagName);
        addName(names, tvgId);
        addName(names, tvgName);
        addName(names, normalize(tvgName));
        List<Program> best = new ArrayList<>();
        long deadline = System.currentTimeMillis() + 18_000;
        Map<String, String> bodyCache = new HashMap<>();
        for (String source : sources) {
            if (token != null && token.cancelled) return best;
            if (DEAD_SOURCES.contains(source)) continue;
            if (System.currentTimeMillis() >= deadline) break;
            boolean template = source.contains("{name}") || source.contains("{date}");
            int nameCount = template ? names.size() : 1;
            for (int i = 0; i < nameCount; i++) {
                if (token != null && token.cancelled) return best;
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 500) break;
                String url = buildUrl(source, names.get(i), date);
                String body = bodyCache.get(url);
                if (body == null) {
                    body = fetchBody(url, Math.min(6_000, remain), token);
                    bodyCache.put(url, body);
                }
                if (token != null && token.cancelled) return best;
                List<Program> list = parseBody(body, names, date);
                if (list.size() > best.size()) best = list;
                if (best.size() >= 3) break;
            }
            if (best.size() >= 3) break;
        }
        Collections.sort(best, (a, b) -> Long.compare(a.start, b.start));
        if (!best.isEmpty() && (token == null || !token.cancelled)) CACHE.put(key, best);
        return best;
    }

    /** 「正在播 xx（HH:mm–HH:mm）· 接下来 yy HH:mm」，没有节目返回空串。 */
    static String nowNextText(List<Program> programs) {
        if (programs == null || programs.isEmpty()) return "";
        long now = System.currentTimeMillis();
        SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.getDefault());
        hm.setTimeZone(GMT8);
        Program current = null;
        Program next = null;
        for (Program p : programs) {
            if (p.start <= now && now < p.stop) current = p;
            if (p.start > now && next == null) next = p;
        }
        StringBuilder sb = new StringBuilder();
        if (current != null) {
            sb.append("正在播 ").append(current.title)
                    .append("（").append(hm.format(new Date(current.start)))
                    .append("–").append(hm.format(new Date(current.stop))).append("）");
        }
        if (next != null) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("接下来 ").append(next.title)
                    .append(" ").append(hm.format(new Date(next.start)));
        }
        return sb.toString();
    }

    private static List<Program> parseBody(String body, List<String> names, Date date) {
        if (TextUtils.isEmpty(body)) return new ArrayList<>();
        String trim = body.trim();
        if (trim.startsWith("<?xml") || trim.startsWith("<tv") || trim.contains("<programme")) {
            return parseXmlToday(body, names, date);
        }
        if (body.contains("epg_data") || trim.startsWith("{")) return parseJson(body, date);
        return new ArrayList<>();
    }

    /**
     * 下载原文，失败返回空串。单请求 callTimeout 封顶（旧版 connect+read
     * 各 10 秒叠加）；raw.githubusercontent 兜底走 OkGoHelper 多路拉取
     * （系统 DNS/DoH/gh-proxy 镜像，含 gzip 解压），不再单路默认客户端
     * 一断整份兜底就没了。整份 XMLTV 正文按 URL 缓存 30 分钟跨天共用。
     */
    private static String fetchBody(String url, long timeoutMs, Token token) {
        if (token != null && token.cancelled) return "";
        boolean wholeFile = isWholeFile(url);
        if (wholeFile) timeoutMs = Math.min(timeoutMs, 4_000);
        if (wholeFile) {
            Object[] hit = BODY_CACHE.get(url);
            if (hit != null && System.currentTimeMillis() - (Long) hit[0] < 30 * 60_000L) {
                return (String) hit[1];
            }
        }
        String body = "";
        try {
            if (url.contains("raw.githubusercontent.com")) {
                try {
                    body = OkGoHelper.fetchLiveText(url,
                            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                                    + "AppleWebKit/537.36 (KHTML, like Gecko) "
                                    + "Chrome/124.0.0.0 Safari/537.36",
                            Math.max(3_000, timeoutMs));
                } catch (Throwable th) {
                    Log.w("LiveEpg", "fallback xmltv multi-route failed", th);
                    body = "";
                }
            } else {
                okhttp3.OkHttpClient client = OkGoHelper.getDefaultClient();
                if (client == null) client = com.github.catvod.net.OkHttp.client();
                if (client == null) return "";
                client = client.newBuilder()
                        .connectTimeout(4, TimeUnit.SECONDS)
                        .readTimeout(5, TimeUnit.SECONDS)
                        .callTimeout(Math.max(1_000, timeoutMs), TimeUnit.MILLISECONDS)
                        .build();
                // 照原版 A 不带浏览器 UA：aptv 节目单带 Chrome UA 回
                // 58KB HTML 页慢慢下，不带直接 403 快速失败落默认源
                okhttp3.Request request = new okhttp3.Request.Builder().url(url).build();
                okhttp3.Call call = client.newCall(request);
                if (token != null) token.add(call);
                try (okhttp3.Response resp = call.execute()) {
                    if (resp.code() != 200 || resp.body() == null) {
                        if (wholeFile) DEAD_SOURCES.add(url);
                        return "";
                    }
                    byte[] bytes = resp.body().bytes();
                    if (bytes.length > 2 && (bytes[0] & 0xFF) == 0x1F && (bytes[1] & 0xFF) == 0x8B) {
                        try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
                            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                            byte[] buf = new byte[8192];
                            int n;
                            while ((n = gz.read(buf)) > 0) out.write(buf, 0, n);
                            bytes = out.toByteArray();
                        }
                    }
                    body = new String(bytes, StandardCharsets.UTF_8);
                } finally {
                    if (token != null) token.remove(call);
                }
            }
        } catch (Throwable th) {
            if (token == null || !token.cancelled) Log.w("LiveEpg", "fetch epg failed " + url, th);
            return "";
        }
        if (wholeFile && !body.isEmpty()) {
            String head = body.trim();
            if (head.startsWith("<!DOCTYPE") || head.startsWith("<html")) {
                DEAD_SOURCES.add(url);
                return "";
            }
            if (BODY_CACHE.size() > 8) BODY_CACHE.clear();
            BODY_CACHE.put(url, new Object[]{System.currentTimeMillis(), body});
        }
        return body;
    }

    private static boolean isWholeFile(String url) {
        String lower = url == null ? "" : url.toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        String path = q >= 0 ? lower.substring(0, q) : lower;
        return path.endsWith(".xml") || path.endsWith(".gz")
                || path.endsWith("/xml");
    }

    /** x-tvg-url 常是逗号分隔的双地址（如 aptv pp.xml.gz,xml）：
     *  整串当一个 URL 请求必然失败，必须按 ",http" 拆开逐个试。 */
    private static void addSources(List<String> sources, String raw) {
        if (raw == null) return;
        for (String part : raw.split(",(?=https?://)")) {
            String v = part.trim();
            if (v.length() >= 5 && !sources.contains(v)) sources.add(v);
        }
    }

    private static List<Program> parseJson(String response, Date date) {
        List<Program> list = new ArrayList<>();
        try {
            JSONObject obj = new JSONObject(response);
            String channelName = obj.optString("channel_name", obj.optString("channel", ""));
            if (unavailable(channelName)) return list;
            JSONArray array = findArray(obj);
            if (array == null) return list;
            String dayPrefix = dayFormat().format(date);
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) continue;
                String title = item.optString("title", item.optString("name", ""))
                        .replace(" --免费使用", "").replace("--免费使用", "").trim();
                if (title.isEmpty() || unavailable(title)) continue;
                Long start = parseJsonDate(dayPrefix,
                        firstNonEmpty(item, "start", "start_time", "starttime"));
                Long end = parseJsonDate(dayPrefix,
                        firstNonEmpty(item, "end", "end_time", "endtime"));
                if (start == null || end == null) continue;
                if (end <= start) end += 24L * 3600 * 1000;
                list.add(new Program(title, start, end));
            }
        } catch (Throwable ignored) {}
        return list;
    }

    private static String firstNonEmpty(JSONObject obj, String... keys) {
        for (String k : keys) {
            String v = obj.optString(k, "");
            if (!v.isEmpty()) return v;
        }
        return "";
    }

    private static JSONArray findArray(JSONObject obj) {
        JSONArray a = obj.optJSONArray("epg_data");
        if (a != null) return a;
        a = obj.optJSONArray("data");
        if (a != null) return a;
        a = obj.optJSONArray("list");
        if (a != null) return a;
        JSONObject data = obj.optJSONObject("data");
        if (data != null) {
            a = data.optJSONArray("epg_data");
            if (a != null) return a;
            return data.optJSONArray("list");
        }
        return null;
    }

    private static Long parseJsonDate(String dayPrefix, String text) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) return null;
        String[] patterns = t.contains("-")
                ? new String[]{"yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm"}
                : new String[]{"yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm"};
        String value = t.contains("-") ? t : dayPrefix + " " + t;
        for (String pattern : patterns) {
            try {
                SimpleDateFormat f = new SimpleDateFormat(pattern, Locale.getDefault());
                f.setTimeZone(GMT8);
                f.setLenient(false);
                return f.parse(value).getTime();
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static List<Program> parseXmlToday(String xml, List<String> names, Date date) {
        List<Program> list = new ArrayList<>();
        try {
            XmlIndex idx = xmlIndex(xml);
            if (idx == null) return list;
            Set<String> targets = new HashSet<>();
            for (String n : names) {
                String t = normalize(n);
                if (!t.isEmpty()) targets.add(t);
            }
            Set<String> ids = new HashSet<>();
            for (String t : targets) {
                Set<String> hit = idx.nameToIds.get(t);
                if (hit != null) ids.addAll(hit);
            }
            long dayStart = dayFormat().parse(dayFormat().format(date)).getTime();
            long dayEnd = dayStart + 24L * 3600 * 1000;
            Set<String> channels = new HashSet<>(ids);
            // programme 的 channel 属性本身也可能是台名（无 channel 定义时）
            for (String ch : idx.byChannel.keySet()) {
                if (targets.contains(normalize(ch))) channels.add(ch);
            }
            for (String ch : channels) {
                List<Program> all = idx.byChannel.get(ch);
                if (all == null) continue;
                for (Program p : all) {
                    if (p.start >= dayEnd || p.stop <= dayStart) continue;
                    list.add(p);
                }
            }
        } catch (Throwable th) {
            Log.w("LiveEpg", "parse xmltv failed", th);
        }
        return list;
    }

    /** 整份 XMLTV 只 DOM 解析一次建索引，七天与换台共用（指纹相同直接命中）。 */
    private static XmlIndex xmlIndex(String xml) {
        int hash = xml.hashCode();
        XmlIndex cached = xmlIndexCache;
        if (cached != null && cached.hash == hash && cached.len == xml.length()) {
            return cached;
        }
        synchronized (LiveEpgNative.class) {
            cached = xmlIndexCache;
            if (cached != null && cached.hash == hash && cached.len == xml.length()) {
                return cached;
            }
            XmlIndex idx = new XmlIndex(hash, xml.length());
            try {
                DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                factory.setIgnoringComments(true);
                factory.setCoalescing(true);
                try {
                    factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
                    factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
                    factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
                } catch (Throwable ignored) {}
                DocumentBuilder builder = factory.newDocumentBuilder();
                builder.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
                org.w3c.dom.Document doc = builder.parse(new InputSource(new StringReader(xml)));
                NodeList channels = doc.getElementsByTagName("channel");
                for (int i = 0; i < channels.getLength(); i++) {
                    Element el = (Element) channels.item(i);
                    String id = el.getAttribute("id");
                    if (id == null || id.isEmpty()) continue;
                    addIndexName(idx, normalize(id), id);
                    NodeList displayNames = el.getElementsByTagName("display-name");
                    for (int j = 0; j < displayNames.getLength(); j++) {
                        addIndexName(idx, normalize(displayNames.item(j).getTextContent()), id);
                    }
                }
                NodeList programmes = doc.getElementsByTagName("programme");
                for (int i = 0; i < programmes.getLength(); i++) {
                    Element el = (Element) programmes.item(i);
                    String channel = el.getAttribute("channel");
                    Long start = parseXmlDate(el.getAttribute("start"));
                    Long stop = parseXmlDate(el.getAttribute("stop"));
                    if (start == null || stop == null || stop <= start) continue;
                    NodeList titles = el.getElementsByTagName("title");
                    String title = titles.getLength() > 0 ? titles.item(0).getTextContent() : "";
                    List<Program> bucket = idx.byChannel.get(channel);
                    if (bucket == null) {
                        bucket = new ArrayList<>();
                        idx.byChannel.put(channel, bucket);
                    }
                    bucket.add(new Program(title, start, stop));
                }
            } catch (Throwable th) {
                Log.w("LiveEpg", "build xmltv index failed", th);
                return null;
            }
            xmlIndexCache = idx;
            return idx;
        }
    }

    private static void addIndexName(XmlIndex idx, String name, String id) {
        if (name == null || name.isEmpty()) return;
        Set<String> set = idx.nameToIds.get(name);
        if (set == null) {
            set = new HashSet<>();
            idx.nameToIds.put(name, set);
        }
        set.add(id);
    }

    private static Long parseXmlDate(String text) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) return null;
        try {
            return new SimpleDateFormat("yyyyMMddHHmmss Z", Locale.getDefault()).parse(t).getTime();
        } catch (Throwable ignored) {}
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyyMMddHHmmss", Locale.getDefault());
            f.setTimeZone(GMT8);
            return f.parse(t).getTime();
        } catch (Throwable ignored) {}
        return null;
    }

    private static SimpleDateFormat dayFormat() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault());
        f.setTimeZone(GMT8);
        return f;
    }

    private static boolean unavailable(String text) {
        return text != null && (text.contains("未提供") || text.contains("暂无"));
    }

    private static List<String> queryNames(String channelName, String tagName) {
        List<String> list = new ArrayList<>();
        addName(list, tagName);
        addName(list, normalize(firstPart(channelName)));
        addName(list, firstPart(channelName));
        addName(list, channelName);
        if (list.isEmpty()) list.add("");
        return list;
    }

    private static void addName(List<String> list, String v) {
        String t = v == null ? "" : v.trim();
        if (!t.isEmpty() && !list.contains(t)) list.add(t);
    }

    private static String buildUrl(String address, String name, Date date) {
        String day = dayFormat().format(date);
        if (address.contains("{name}") || address.contains("{date}")) {
            return address.replace("{name}", encode(name)).replace("{date}", day);
        }
        String lower = address.toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        String path = q >= 0 ? lower.substring(0, q) : lower;
        if (path.endsWith(".xml") || path.endsWith(".gz")
                || path.endsWith("/xml")) return address;
        return address + (address.contains("?") ? "&" : "?") + "ch=" + encode(name) + "&date=" + day;
    }

    private static String firstPart(String str) {
        if (str == null) return "";
        int i = str.indexOf(' ');
        return i >= 0 ? str.substring(0, i) : str;
    }

    static String normalize(String name) {
        if (name == null) return "";
        String trim = name.trim();
        // aptv 等 XMLTV 台名常带 HD/高清/4K 后缀，归一化去掉再比对
        trim = trim.replaceAll("(?i)(HD|高清|超清|4K|8K)$", "").trim();
        String compact = trim.replace("-", "").replace(" ", "");
        Matcher m = CCTV.matcher(compact);
        if (m.matches()) return m.group(1).toUpperCase(Locale.ROOT);
        if (compact.toUpperCase(Locale.ROOT).startsWith("CCTV")) return compact.toUpperCase(Locale.ROOT);
        return trim;
    }

    private static String encode(String value) {
        try { return URLEncoder.encode(value, "UTF-8").replace("+", "%20"); }
        catch (Throwable th) { return value; }
    }
}
