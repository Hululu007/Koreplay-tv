package com.feiplay.nativeui;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/** WS 实时弹幕（照原版 A WsDanmakuService 直译）：弹幕地址是 ws:// 或 wss://
 *  （允许 danmaku: 前缀，星河共影等源自带）时不走拉取解析，连上 WebSocket
 *  持续收弹幕，每条解码后立即推入弹幕层。同地址已连接不重连；
 *  换集/换线路/关弹幕/退页时 close。 */
public class WsDanmakuService {
    public interface Listener {
        void onDanmaku(String content, int mode, int colorRgb);
        void onState(String msg); // 连接/异常/关闭提示（主线程）
    }

    private static class LiveItem {
        String content; int mode; int color;
    }

    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(30, TimeUnit.SECONDS)
            .build();
    private volatile WebSocket webSocket;
    private String currentUrl;
    private volatile long generation = 0;

    public WsDanmakuService(Listener listener) {
        this.listener = listener;
    }

    /** 剥掉 danmaku: 前缀；非 ws 地址返回 null。 */
    public static String normalizeWsUrl(String url) {
        if (url == null) return null;
        String t = url.trim();
        if (t.startsWith("danmaku:")) t = t.substring("danmaku:".length()).trim();
        return (t.startsWith("ws://") || t.startsWith("wss://")) ? t : null;
    }

    public boolean isConnected() { return webSocket != null; }

    public void connect(String rawUrl) {
        String wsUrl = normalizeWsUrl(rawUrl);
        if (wsUrl == null) return;
        if (wsUrl.equals(currentUrl) && webSocket != null) return;
        close();
        final long gen = generation;
        currentUrl = wsUrl;
        Request request = new Request.Builder().url(wsUrl).build();
        webSocket = client.newWebSocket(request, new WebSocketListener() {
            @Override public void onOpen(WebSocket ws, Response response) {
                if (gen != generation) { ws.close(1000, null); return; }
                mainHandler.post(() -> {
                    if (gen == generation) listener.onState("WS弹幕已连接");
                });
            }

            @Override public void onMessage(WebSocket ws, String text) {
                if (gen != generation) return;
                List<LiveItem> items = collectDanmakuItems(text);
                if (items.isEmpty()) return;
                mainHandler.post(() -> {
                    for (LiveItem it : items) {
                        if (gen != generation) break;
                        listener.onDanmaku(it.content, it.mode, it.color);
                    }
                });
            }

            @Override public void onFailure(WebSocket ws, Throwable t, Response response) {
                mainHandler.post(() -> {
                    if (gen != generation || webSocket != ws) return;
                    webSocket = null;
                    currentUrl = null;
                    listener.onState("WS弹幕连接异常");
                });
            }

            @Override public void onClosed(WebSocket ws, int code, String reason) {
                mainHandler.post(() -> {
                    if (gen != generation || webSocket != ws) return;
                    webSocket = null;
                    currentUrl = null;
                });
            }
        });
    }

    public void close() {
        generation++;
        WebSocket ws = webSocket;
        webSocket = null;
        currentUrl = null;
        if (ws != null) {
            try { ws.close(1000, null); } catch (Throwable ignored) {}
        }
    }

    // ---- 递归遍历并解码弹幕消息（照 A） ----

    private List<LiveItem> collectDanmakuItems(String raw) {
        List<LiveItem> out = new ArrayList<>();
        Object parsed = normalizeMessage(raw);
        if (parsed != null) collect(parsed, out, 0);
        return out;
    }

    private Object normalizeMessage(String raw) {
        String t = raw == null ? "" : raw.trim();
        if (t.isEmpty()) return null;
        char first = t.charAt(0);
        if (first != '{' && first != '[' && first != '"' && first != '\'') return t;
        try {
            return new JSONTokener(t).nextValue();
        } catch (Throwable e) {
            return t;
        }
    }

    private void collect(Object source, List<LiveItem> out, int depth) {
        if (depth > 16 || out.size() >= 512 || source == null) return;
        if (source instanceof JSONArray) {
            JSONArray arr = (JSONArray) source;
            for (int i = 0; i < arr.length() && out.size() < 512; i++)
                collect(arr.opt(i), out, depth + 1);
        } else if (source instanceof String) {
            String text = ((String) source).trim();
            if (!text.isEmpty()) out.add(item(text, 1, 16777215));
        } else if (source instanceof JSONObject) {
            JSONObject map = (JSONObject) source;
            LiveItem direct = buildFromMap(map);
            if (direct != null) out.add(direct);
            String[] childKeys = {"data", "list", "items", "danmakus", "danmaku_list",
                    "messages", "message", "payload", "body", "msg", "content"};
            for (String key : childKeys) {
                if (!map.has(key)) continue;
                Object child = map.opt(key);
                if (direct != null && child instanceof String
                        && (key.equals("message") || key.equals("body")
                        || key.equals("msg") || key.equals("content"))) continue;
                collect(child, out, depth + 1);
            }
        }
    }

    private LiveItem buildFromMap(JSONObject map) {
        String content = extractText(map);
        if (content == null || content.trim().isEmpty()) return null;
        Integer mode = readInt(map, new String[]{"mode", "type", "position"});
        Integer color = readColor(map, new String[]{"color", "colour", "textColor"});
        int m = mode == null ? 1 : mode;
        if (m != 4 && m != 5 && m != 6 && m != 7) m = 1;
        return item(content.trim(), m, color == null ? 16777215 : color);
    }

    private LiveItem item(String content, int mode, int color) {
        LiveItem it = new LiveItem();
        it.content = content;
        it.mode = mode;
        it.color = color;
        return it;
    }

    private String extractText(JSONObject map) {
        String[] keys = {"content", "text", "msg", "message", "danmaku", "body",
                "textContent", "name"};
        for (String k : keys) {
            Object v = map.opt(k);
            if (v instanceof String && !((String) v).trim().isEmpty()) return (String) v;
        }
        return null;
    }

    private Integer readInt(JSONObject map, String[] keys) {
        for (String k : keys) {
            Object v = map.opt(k);
            if (v instanceof Number) return ((Number) v).intValue();
            if (v instanceof String) {
                try { return Integer.parseInt(((String) v).trim()); }
                catch (NumberFormatException ignored) {}
            }
        }
        return null;
    }

    private Integer readColor(JSONObject map, String[] keys) {
        for (String k : keys) {
            Object v = map.opt(k);
            if (v instanceof Number) return ((Number) v).intValue();
            if (v instanceof String) {
                String t = ((String) v).trim();
                if (t.isEmpty()) continue;
                try {
                    if (t.startsWith("#")) return Integer.parseInt(t.substring(1), 16);
                    if (t.startsWith("0x") || t.startsWith("0X"))
                        return Integer.parseInt(t.substring(2), 16);
                    return Integer.parseInt(t);
                } catch (NumberFormatException ignored) {}
            }
        }
        return null;
    }
}
