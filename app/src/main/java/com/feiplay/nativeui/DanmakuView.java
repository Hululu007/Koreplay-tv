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
 *  外观真消费设置：字号/不透明度/速度/行数/描边宽度(int,照A)/字体/粗体/
 *  配色模式(原色·随机色池·渐变池+方向)/特效皮肤(每step条挑1条)。
 *
 *  流畅度：旧版只靠详情页 500ms 定时器 setPosition，弹幕 2fps 跳着走，
 *  且 onDraw 全量遍历全部弹幕、每条每帧 new ArrayList 算特效、new 渐变。
 *  现在播放中由 Choreographer 逐帧驱动（位置按倍速插值、500ms 校准一次），
 *  条目按时间排序后只画可见窗口，特效/颜色/渐变在装数据时预计算。 */
public class DanmakuView extends View {
    private static class Item {
        float timeSec; String text; String displayText; int lane; float width; int index;
        int effectKind = -1; int color = Color.WHITE; int[] gradientStops;
        Shader shader; float shaderW = -1f; float shaderH = -1f;
    }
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
    private int dp30;
    private int dp4;
    private boolean frameRunning = false;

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
        if (strokeWidth > 0) {
            int styleKind = style != null ? style.strokeStyle : DanmuHelper.getStrokeStyle();
            if (styleKind == DanmuStyle.STROKE_SHADOW) {
                paint.setShadowLayer(Ui.dp(getContext(), strokeWidth), 1f, 1f, Color.BLACK);
            } else {
                paint.setShadowLayer(
                        Ui.dp(getContext(), Math.max(1, strokeWidth * 2 / 3)),
                        0f, 0f, Color.BLACK);
            }
        } else paint.clearShadowLayer();
    }

    public void setData(Danmu danmu) {
        items.clear();
        if (danmu != null && danmu.getData() != null) {
            int i = 0;
            for (Danmu.Data d : danmu.getData()) {
                if (d == null || d.getText() == null) continue;
                Item it = new Item();
                try {
                    it.timeSec = Float.parseFloat(d.getParam().split(",")[0]);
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
        for (int i = 0; i < items.size(); i++) {
            items.get(i).lane = items.get(i).index % lanes;
        }
        prepareItems();
        invalidate();
        updateFrameLoop();
    }

    /** 预计算每条的测宽、特效种类、颜色/渐变，并按时间排序供可见窗口二分。 */
    private void prepareItems() {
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
            it.color = Color.WHITE;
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
                    if (style != null && style.colorMode == DanmuStyle.COLOR_GRADIENT) {
                        it.gradientStops = style.pickGradient(
                                DanmuStyle.seedOf(it.index, it.text));
                    } else if (style != null
                            && style.colorMode == DanmuStyle.COLOR_RANDOM) {
                        Integer boxed = style.boxedColor(
                                DanmuStyle.seedOf(it.index, it.text));
                        it.color = boxed != null ? boxed : Color.WHITE;
                    }
                    break;
            }
        }
        Collections.sort(items, (a, b) -> Float.compare(a.timeSec, b.timeSec));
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

    public boolean hasData() { return !items.isEmpty(); }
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

    /** 详情页 500ms 校准一次位置；帧间按倍速插值，暂停即停帧。 */
    public void setPosition(long ms, boolean isPlaying, float speedFactor) {
        basePosMs = ms;
        baseTimeMs = SystemClock.uptimeMillis();
        playing = isPlaying;
        playSpeed = speedFactor > 0 ? speedFactor : 1f;
        if (!frozen && enabled) invalidate();
        updateFrameLoop();
    }

    private boolean shouldAnimate() {
        return enabled && playing && !frozen && !items.isEmpty()
                && getVisibility() == VISIBLE && isAttachedToWindow();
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
        if (!enabled || items.isEmpty()) return;
        float now = currentPosMs() / 1000f;
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        float laneH = Math.min(dp30, h / (float) (lanes + 2));
        float baseSize = paint.getTextSize();
        int alphaByte = Math.round(255 * alpha);
        // 可见窗口：timeSec ∈ [now-duration, now]，二分起点只画这一段
        float from = now - duration;
        int lo = 0, hi = items.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (items.get(mid).timeSec < from) lo = mid + 1;
            else hi = mid;
        }
        for (int i = lo; i < items.size(); i++) {
            Item it = items.get(i);
            float age = now - it.timeSec;
            if (age < 0) break;
            if (age > duration) continue;
            float x = w - (w + it.width) * (age / duration);
            float y = laneH * (it.lane + 1);
            paint.setShader(null);
            paint.setTextSize(baseSize);
            if (it.effectKind == 0) {          // 爱心跳动
                float pulse = 1f + 0.12f * (float) Math.sin(age * 6.28f);
                paint.setTextSize(baseSize * pulse);
            } else if (it.effectKind == 2) {   // 樱花飘落
                y += (float) Math.sin(age * 2.2f + it.index) * dp4;
            }
            if (it.gradientStops != null && it.gradientStops.length >= 2
                    && style != null) {
                paint.setShader(gradientFor(it, x, y, baseSize));
                paint.setColor(Color.WHITE);
            } else {
                paint.setColor(it.color);
            }
            paint.setAlpha(alphaByte);
            canvas.drawText(it.displayText, x, y, paint);
        }
        paint.setShader(null);
        paint.setTextSize(baseSize);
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
