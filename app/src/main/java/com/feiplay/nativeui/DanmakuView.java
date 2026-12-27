package com.feiplay.nativeui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.View;

import com.github.tvbox.osc.bean.Danmu;
import com.github.tvbox.osc.player.danmu.DanmuStyle;
import com.github.tvbox.osc.util.DanmuHelper;
import com.github.tvbox.osc.util.HawkConfig;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 轻量弹幕层：按播放位置滚动绘制，大小屏切换时冻结一帧不重排。
 *  外观真消费设置：字号/不透明度/速度/行数/描边宽度+样式/边距(轨道间距)/
 *  字体/粗体/配色模式(原色取源色·随机色池·渐变池+方向，保留彩色按
 *  DanmuStyle.recolors)/顶底固定弹幕(mode 5/4 居中停留)/特效皮肤。
 *
 *  流畅度：旧版只靠详情页 500ms 定时器 setPosition，弹幕 2fps 跳着走，
 *  且 onDraw 全量遍历全部弹幕、每条每帧 new ArrayList 算特效、new 渐变。
 *  现在播放中由 Choreographer 逐帧驱动（位置按倍速插值、500ms 校准一次），
 *  条目按时间排序后只画可见窗口，特效/颜色/渐变在装数据时预计算。
 *
 *  掉帧修复（真机一卡一卡）：①500ms 校准旧版直接把位置吸附到播放器读数，
 *  插值与读数差多少就跳多少、每秒跳两次——改平滑逼近且播放中不回退，
 *  只有大偏差（seek/换集）才吸附。②描边旧版用 Paint 阴影模糊，每条每帧
 *  做一次高斯模糊，弱 GPU 直接掉帧——改黑色偏移底字（字形图集绘制，
 *  无模糊），观感近似。③WS 实时流旧版无轨道占用控制，服务器成批推多少
 *  屏上就叠多少条全画——照原版 A 轨道预留：轨道忙就丢弃过密条目，
 *  且单帧绘制封顶。④旧条目清理旧版每条都从 ArrayList 头部删、整体搬移
 *  ——改头指针推进、攒够再压缩。⑤逐帧循环在跑时 addLive/setPosition
 *  不再重复 invalidate。 */
public class DanmakuView extends View {
    private static class Item {
        float timeSec; String text; String displayText; int lane; float width; int index;
        int effectKind = -1; int color = Color.WHITE; int[] gradientStops;
        Shader shader; float shaderW = -1f; float shaderH = -1f;
        int mode = 1;                 // 1 滚动 4 底部固定 5 顶部固定（源 param 第2段）
        int origColor = Color.WHITE;  // 源给的颜色（param 第4段），原色模式用它
    }

    /** 顶/底固定弹幕停留秒数（滚动用 duration，固定不滚、停一会儿走）。 */
    private static final float FIXED_DURATION = 4.5f;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<Item> items = new ArrayList<>();
    private final Matrix shaderMatrix = new Matrix();
    private int lanes = 8;
    private float duration = 9f;
    private float alpha = 1f;
    private boolean enabled = false;
    private boolean frozen = false;
    private boolean playing = false;
    private float playSpeed = 1f;
    private long basePosMs = 0;
    private long baseTimeMs = 0;
    private DanmuStyle style;
    private int strokeWidth = 3;
    private int strokeStyle = DanmuStyle.STROKE_OUTLINE;
    private int marginPx = 8;
    private int dp30;
    private int dp4;
    private boolean frameRunning = false;
    /** items 头指针：已滚完的旧条目只推进指针，不每条搬移整个列表。 */
    private int itemsHead = 0;
    /** 每条轨道下一次可进弹幕的时间（秒，播放位置口径），WS 密度控制用。 */
    private final float[] laneFreeAt = new float[16];
    /** 单帧最多画多少条，防成批弹幕把一帧拖爆。 */
    private static final int MAX_DRAW_PER_FRAME = 90;
    /** 黑色底字偏移（描边/阴影替代），applyPaintParams 时算好，绘制不换算。 */
    private float outlineOff = 0f;

    private final Choreographer.FrameCallback frameCallback = frameTimeNanos -> {
        frameRunning = false;
        if (!shouldAnimate()) return;
        invalidate();
        postFrame();
    };

    public DanmakuView(Context c) {
        super(c);
        dp30 = Ui.dp(c, 30);
        dp4 = Ui.dp(c, 4);
        Prefs.migrateThemeDanmakuKeys();
        readParams();
        paint.setColor(Color.WHITE);
        applyPaintParams();
        setVisibility(GONE);
    }

    private void readParams() {
        // 数值照现版 A DanmuHelper 默认：sizeScale 0.8 / alpha 0.9 / speed 1.5 / maxLine 3 / stroke 3
        float a = Prefs.floating(HawkConfig.DANMU_ALPHA, 0.9f);
        float speed = Prefs.floating(HawkConfig.DANMU_SPEED, 1.5f);
        int maxLine = Prefs.integer(HawkConfig.DANMU_MAX_LINE, 3);
        strokeWidth = Math.max(0, Math.min(8,
                Prefs.integer(HawkConfig.DANMU_STROKE, 3)));
        strokeStyle = DanmuHelper.getStrokeStyle();
        // 边距=轨道间距（照 A FrameLanes stride=行高+margin，原始 px）
        marginPx = Math.max(0, Math.min(32, DanmuHelper.getMargin()));
        lanes = Math.max(2, Math.min(16, maxLine <= 0 ? 8 : maxLine));
        duration = 9f / Math.max(0.2f, speed);
        alpha = Math.max(0.1f, Math.min(1f, a));
        try {
            style = DanmuStyle.current();
        } catch (Throwable e) {
            style = null;
        }
    }

    private void applyPaintParams() {
        float scale = Prefs.floating(HawkConfig.DANMU_SIZE_SCALE, 0.8f);
        if (style != null && style.typeface() != null) {
            paint.setTypeface(style.typeface());
        } else if (DanmuHelper.isBold()) {
            paint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        } else {
            paint.setTypeface(android.graphics.Typeface.DEFAULT);
        }
        paint.setAlpha(Math.round(255 * alpha));
        paint.setTextSize(Ui.dp(getContext(), 21 * scale));
        // 不用 Paint 阴影模糊（每条每帧高斯模糊是掉帧主因之一），
        // 描边/阴影在 onDraw 里用黑色偏移底字代替。
        paint.clearShadowLayer();
        outlineOff = strokeWidth > 0
                ? Math.max(1f, Ui.dp(getContext(), strokeWidth) * 0.45f) : 0f;
    }

    public void setData(Danmu danmu) {
        liveActive = false;
        items.clear();
        itemsHead = 0;
        java.util.Arrays.fill(laneFreeAt, 0f);
        if (danmu != null && danmu.getData() != null) {
            int i = 0;
            for (Danmu.Data d : danmu.getData()) {
                if (d == null || d.getText() == null) continue;
                Item it = new Item();
                try {
                    // param: 时间,模式,字号,颜色,…（Bilibili 口径，照 A 解析）
                    String[] parts = d.getParam().split(",");
                    it.timeSec = Float.parseFloat(parts[0]);
                    if (parts.length > 1) {
                        try { it.mode = Integer.parseInt(parts[1].trim()); }
                        catch (Exception ignored) { it.mode = 1; }
                    }
                    if (parts.length > 3) {
                        try {
                            int rgb = Integer.parseInt(parts[3].trim());
                            it.origColor = 0xFF000000 | (rgb & 0xFFFFFF);
                        } catch (Exception ignored) {}
                    }
                } catch (Exception e) {
                    continue;
                }
                it.text = d.getText();
                it.index = i;
                it.lane = i++ % lanes;
                items.add(it);
            }
        }
        prepareItems();
        invalidate();
        updateFrameLoop();
    }

    /** 设置改完实时生效：重读行数/字号/速度/不透明度/描边/配色并重测宽。 */
    public void refreshParams() {
        readParams();
        applyPaintParams();
        java.util.Arrays.fill(laneFreeAt, 0f);
        prepareItems();
        invalidate();
        updateFrameLoop();
    }

    /** 预计算每条的测宽、特效种类、颜色/渐变，并按时间排序供可见窗口二分。 */
    private void prepareItems() {
        assignLanes();
        List<Integer> kinds = effectKinds();
        int step = style == null ? 0 : Math.max(2, Math.min(12, style.effectStep));
        for (Item it : items) {
            it.width = paint.measureText(it.text);
            it.effectKind = -1;
            if (style != null && style.effectEnabled && !kinds.isEmpty()
                    && it.index % step == step - 1) {
                it.effectKind = kinds.get((it.index / step) % kinds.size());
            }
            it.displayText = it.text;
            it.color = it.origColor;
            it.gradientStops = null;
            it.shader = null;
            it.shaderW = -1f;
            switch (it.effectKind) {
                case 0: it.displayText = "♥ " + it.text; it.color = 0xFFFF6B9D; break;
                case 2: it.displayText = "❀ " + it.text; it.color = 0xFFFFB7D5; break;
                case 3: it.displayText = "● " + it.text; it.color = 0xFFFFD278; break;
                case 4: it.displayText = "🍬 " + it.text; it.color = 0xFFFF9EBB; break;
                case 5: it.displayText = "⚔ " + it.text; it.color = 0xFFBFE3FF; break;
                case 1:
                    if (style != null) {
                        it.gradientStops = style.pickGradient(
                                DanmuStyle.seedOf(it.index, it.text));
                    }
                    break;
                default:
                    // 原色模式保留源色；随机/渐变只换 recolors 判定要换的
                    // （保留彩色开时彩色弹幕不换，照 A DanmuStyle.pick）
                    if (style != null && style.recolors(it.origColor)) {
                        if (style.colorMode == DanmuStyle.COLOR_GRADIENT) {
                            it.gradientStops = style.pickGradient(
                                    DanmuStyle.seedOf(it.index, it.text));
                        } else if (style.colorMode == DanmuStyle.COLOR_RANDOM) {
                            Integer boxed = style.boxedColor(
                                    DanmuStyle.seedOf(it.index, it.text));
                            it.color = boxed != null ? boxed : it.origColor;
                        }
                    }
                    break;
            }
        }
        Collections.sort(items, (a, b) -> Float.compare(a.timeSec, b.timeSec));
    }

    /** 轨道分配：滚动按序号轮转；顶/底固定按占用时间找空行（同刻多条向下叠），
     *  全占满落最后一行不丢。按时间序处理，refreshParams 重排结果一致。 */
    private void assignLanes() {
        List<Item> sorted = new ArrayList<>(items);
        Collections.sort(sorted, (a, b) -> Float.compare(a.timeSec, b.timeSec));
        float[] topFreeAt = new float[lanes];
        float[] bottomFreeAt = new float[lanes];
        for (Item it : sorted) {
            if (it.mode == 5 || it.mode == 4) {
                float[] freeAt = it.mode == 5 ? topFreeAt : bottomFreeAt;
                int lane = lanes - 1;
                for (int i = 0; i < lanes; i++) {
                    if (freeAt[i] <= it.timeSec) { lane = i; break; }
                }
                it.lane = lane;
                freeAt[lane] = it.timeSec + FIXED_DURATION;
            } else {
                it.lane = it.index % lanes;
            }
        }
    }

    private List<Integer> effectKinds() {
        List<Integer> kinds = new ArrayList<>();
        if (style == null || !style.effectEnabled) return kinds;
        if (style.effectHeart) kinds.add(0);
        if (style.effectAurora) kinds.add(1);
        if (style.effectBlossom) kinds.add(2);
        if (style.effectBadge) kinds.add(3);
        if (style.effectCandy) kinds.add(4);
        if (style.effectSword) kinds.add(5);
        return kinds;
    }

    private boolean liveActive = false;
    private int liveSeq = 0;

    /** WS 实时弹幕已连接（还没收到条目也算有弹幕，开关不误报未配置）。 */
    public void setLiveActive(boolean on) {
        liveActive = on;
        updateFrameLoop();
    }

    public boolean isLiveActive() { return liveActive; }

    /** WS 实时弹幕逐条推入：时间戳=当前播放位置，立即从右往左滚。
     *  mode 4=底部/5=顶部固定（贴边行），其余滚动；colorRgb 为源给的颜色。 */
    public void addLiveDanmaku(String text, int mode, int colorRgb) {
        if (text == null) return;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return;
        float nowSec = currentPosMs() / 1000f;
        int lane;
        float startSec = nowSec;
        if (mode == 4) {
            lane = lanes - 1;
        } else if (mode == 5) {
            lane = 0;
        } else {
            // 轨道预留（照原版 A）：找最早空闲的轨道；全忙且要等太久就丢弃，
            // 服务器成批推时屏上不会叠几百条。先用估宽判，省掉丢弃条目的测宽。
            int viewW = Math.max(getWidth(), 1);
            float estW = trimmed.length() * paint.getTextSize() * 0.62f;
            float entrySec = duration * estW / (viewW + estW);
            lane = 0;
            for (int i = 1; i < lanes; i++) {
                if (laneFreeAt[i] < laneFreeAt[lane]) lane = i;
            }
            if (laneFreeAt[lane] > nowSec + 0.35f) return; // 过密，丢
            startSec = Math.max(nowSec, laneFreeAt[lane]);
            laneFreeAt[lane] = startSec + entrySec + 0.12f;
        }
        Item it = new Item();
        it.timeSec = startSec;
        it.text = trimmed;
        it.displayText = it.text;
        it.index = liveSeq++;
        it.lane = lane;
        it.mode = mode;
        it.width = paint.measureText(it.text);
        it.origColor = 0xFF000000 | (colorRgb & 0xFFFFFF);
        it.color = it.origColor;
        if (style != null && style.recolors(it.origColor)) {
            if (style.colorMode == DanmuStyle.COLOR_GRADIENT) {
                it.gradientStops = style.pickGradient(
                        DanmuStyle.seedOf(it.index, it.text));
            } else if (style.colorMode == DanmuStyle.COLOR_RANDOM) {
                Integer boxed = style.boxedColor(
                        DanmuStyle.seedOf(it.index, it.text));
                it.color = boxed != null ? boxed : it.origColor;
            }
        }
        // 保持时间序（二分可见窗口靠它）：正常追加末尾，回退时插入
        int pos = items.size();
        while (pos > itemsHead && items.get(pos - 1).timeSec > it.timeSec) pos--;
        items.add(pos, it);
        // 实时流无限增长：头指针推进清旧条目，攒够 1024 条再整体压缩一次
        float cutoff = nowSec - duration - 5f;
        while (itemsHead < items.size()
                && items.get(itemsHead).timeSec < cutoff) itemsHead++;
        if (items.size() - itemsHead > 2000) {
            itemsHead = items.size() - 2000;
        }
        if (itemsHead >= 1024) {
            items.subList(0, itemsHead).clear();
            itemsHead = 0;
        }
        // 逐帧循环在跑时下一帧自然画到，不重复 invalidate 抢主线程
        if (!frameRunning) invalidate();
        updateFrameLoop();
    }

    public boolean hasData() { return liveActive || items.size() > itemsHead; }
    public boolean isEnabled2() { return enabled; }

    public void setEnabled2(boolean on) {
        enabled = on;
        setVisibility(on ? VISIBLE : GONE);
        invalidate();
        updateFrameLoop();
    }

    public void setFrozen(boolean f) {
        frozen = f;
        updateFrameLoop();
    }

    /** 详情页 500ms 校准一次位置；帧间按倍速插值，暂停即停帧。
     *  校准不直接吸附：插值位置与播放器读数的差平滑逼近（每次补 1/4），
     *  播放中绝不回退——旧版直接吸附，差多少跳多少、每秒跳两次就是一卡一卡。
     *  只有大偏差（seek/换集/刚起播）才吸附。 */
    public void setPosition(long ms, boolean isPlaying, float speedFactor) {
        long nowMs = SystemClock.uptimeMillis();
        if (isPlaying && playing && !frozen) {
            long predicted = basePosMs
                    + (long) ((nowMs - baseTimeMs) * playSpeed);
            long diff = ms - predicted;
            if (Math.abs(diff) <= 1200) {
                long corrected = predicted + diff / 4;
                if (corrected < predicted) corrected = predicted; // 不回退
                basePosMs = corrected;
                baseTimeMs = nowMs;
            } else {
                basePosMs = ms;
                baseTimeMs = nowMs;
            }
        } else {
            basePosMs = ms;
            baseTimeMs = nowMs;
        }
        playing = isPlaying;
        playSpeed = speedFactor > 0 ? speedFactor : 1f;
        if (!frozen && enabled && !frameRunning) invalidate();
        updateFrameLoop();
    }

    private boolean shouldAnimate() {
        if (!enabled || !playing || frozen || items.size() <= itemsHead
                || getVisibility() != VISIBLE || !isAttachedToWindow()) {
            return false;
        }
        // 全部条目都滚完就停逐帧空转；新条目进来（addLive/setPosition）会重启。
        // 第一条还没到时也先停，500ms 校准会再判、临近了自动重启。
        float nowSec = currentPosMs() / 1000f;
        float lastEnd = items.get(items.size() - 1).timeSec + duration;
        return nowSec <= lastEnd
                && nowSec + 0.6f >= items.get(itemsHead).timeSec;
    }

    private void postFrame() {
        if (frameRunning) return;
        frameRunning = true;
        Choreographer.getInstance().postFrameCallback(frameCallback);
    }

    private void updateFrameLoop() {
        if (shouldAnimate()) postFrame();
        else if (frameRunning) {
            Choreographer.getInstance().removeFrameCallback(frameCallback);
            frameRunning = false;
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        updateFrameLoop();
    }

    @Override protected void onDetachedFromWindow() {
        if (frameRunning) {
            Choreographer.getInstance().removeFrameCallback(frameCallback);
            frameRunning = false;
        }
        super.onDetachedFromWindow();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        updateFrameLoop();
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        // 退后台窗口不可见：停逐帧循环，不在后台空转 invalidate
        if (visibility != VISIBLE && frameRunning) {
            Choreographer.getInstance().removeFrameCallback(frameCallback);
            frameRunning = false;
        } else updateFrameLoop();
    }

    private long currentPosMs() {
        if (!playing || frozen) return basePosMs;
        long elapsed = SystemClock.uptimeMillis() - baseTimeMs;
        return basePosMs + (long) (elapsed * playSpeed);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!enabled || items.size() <= itemsHead) return;
        float now = currentPosMs() / 1000f;
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        float laneH = Math.min(dp30, h / (float) (lanes + 2));
        // 边距真消费：轨道步距=行高+边距，封顶保证最后一行不溢出画面
        float stride = Math.min(laneH + marginPx, h / (float) (lanes + 1));
        float baseSize = paint.getTextSize();
        float curSize = baseSize;
        int alphaByte = Math.round(255 * alpha);
        // 可见窗口：timeSec ∈ [now-duration, now]，二分起点只画这一段
        float from = now - duration;
        int lo = itemsHead, hi = items.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (items.get(mid).timeSec < from) lo = mid + 1;
            else hi = mid;
        }
        int drawn = 0;
        for (int i = lo; i < items.size() && drawn < MAX_DRAW_PER_FRAME; i++) {
            Item it = items.get(i);
            float age = now - it.timeSec;
            if (age < 0) break;
            boolean fixed = it.mode == 4 || it.mode == 5;
            if (age > (fixed ? FIXED_DURATION : duration)) continue;
            // 顶/底固定：水平居中停留；滚动：右进左出
            float x = fixed ? (w - it.width) / 2f
                    : w - (w + it.width) * (age / duration);
            float y = it.mode == 4
                    ? h - stride * (lanes - it.lane) + laneH * 0.2f
                    : laneH + stride * it.lane;
            float wantSize = baseSize;
            if (it.effectKind == 0) {          // 爱心跳动
                float pulse = 1f + 0.12f * (float) Math.sin(age * 6.28f);
                wantSize = baseSize * pulse;
            } else if (it.effectKind == 2) {   // 樱花飘落
                y += (float) Math.sin(age * 2.2f + it.index) * dp4;
            }
            if (wantSize != curSize) {
                paint.setTextSize(wantSize);
                curSize = wantSize;
            }
            if (outlineOff > 0f) {
                paint.setShader(null);
                paint.setColor(Color.BLACK);
                paint.setAlpha(alphaByte);
                if (strokeStyle == DanmuStyle.STROKE_SHADOW) {
                    // 阴影样式：单向偏移底字
                    canvas.drawText(it.displayText, x + outlineOff,
                            y + outlineOff, paint);
                } else {
                    // 描边样式：四向偏移底字围一圈（不用模糊阴影，防掉帧）
                    canvas.drawText(it.displayText, x + outlineOff, y, paint);
                    canvas.drawText(it.displayText, x - outlineOff, y, paint);
                    canvas.drawText(it.displayText, x, y + outlineOff, paint);
                    canvas.drawText(it.displayText, x, y - outlineOff, paint);
                }
            }
            if (it.gradientStops != null && it.gradientStops.length >= 2
                    && style != null) {
                paint.setShader(gradientFor(it, x, y, baseSize));
                paint.setColor(Color.WHITE);
            } else {
                paint.setShader(null);
                paint.setColor(it.color);
            }
            paint.setAlpha(alphaByte);
            canvas.drawText(it.displayText, x, y, paint);
            drawn++;
        }
        paint.setShader(null);
        if (curSize != baseSize) paint.setTextSize(baseSize);
    }

    /** 渐变 shader 按条缓存（原点建、矩阵平移），不每帧 new LinearGradient。 */
    private Shader gradientFor(Item it, float x, float y, float baseSize) {
        boolean vertical = style.gradientDirection == DanmuStyle.GRADIENT_VERTICAL;
        float needW = vertical ? 0f : Math.max(it.width, 1f);
        float needH = vertical ? baseSize : 0f;
        if (it.shader == null || it.shaderW != needW || it.shaderH != needH) {
            int[] stops = it.gradientStops;
            it.shader = vertical
                    ? new LinearGradient(0, -baseSize, 0, 0, stops, null,
                            Shader.TileMode.CLAMP)
                    : new LinearGradient(0, 0, needW, 0, stops, null,
                            Shader.TileMode.CLAMP);
            it.shaderW = needW;
            it.shaderH = needH;
        }
        shaderMatrix.setTranslate(x, vertical ? y : 0f);
        it.shader.setLocalMatrix(shaderMatrix);
        return it.shader;
    }
}
