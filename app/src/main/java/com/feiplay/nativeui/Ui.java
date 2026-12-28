package com.feiplay.nativeui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.net.Uri;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;

import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.LoadControl;
import androidx.recyclerview.widget.RecyclerView;
import android.view.Gravity;
import android.widget.Button;
import android.widget.Toast;
import android.widget.TextView;

import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.LazyHeaders;

import org.json.JSONObject;

import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.WeakHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

/** 全局样式：深底、白框焦点、无阴影。焦点框只圈图片，标题在框外。 */
final class Ui {
    // 主题色（设置-主题与外观四套实心深色，照现版 A FluentTheme；无模糊无阴影）
    static int BG = Color.parseColor("#060B14");
    static int PANEL = Color.parseColor("#16233B");
    static final int TEXT = Color.WHITE;
    static int MUTED = Color.parseColor("#A9B7CC");
    static int PINK = Color.parseColor("#FF5C8A");
    static final String[] THEME_NAMES = {"深海蓝", "石墨黑", "墨绿", "暗紫红"};
    // 四套底色必须一眼分得出：旧版四套底都在 #06~#14 之间，
    // 换色链路通了也看不出变没变（Koh 真机问主页背景没变）。
    // 深海蓝偏蓝、石墨纯黑、墨绿偏绿、暗紫红偏红，面板同步拉开，
    // 白字/弱字对比仍够（底最亮一档白字对比 >12 倍）。
    private static final int[][] THEMES = {
            {0xFF071426, 0xFF12233D, 0xFFA9B7CC, 0xFF4CC9F0},
            {0xFF0B0B0D, 0xFF1A1A1E, 0xFFA8A8B0, 0xFFF5B63F},
            {0xFF071A12, 0xFF0F2A1E, 0xFFA3B8AC, 0xFF3ED598},
            {0xFF1D0A16, 0xFF33162A, 0xFFBCA6B4, 0xFFF06BA8},
    };

    /** 缓冲策略真消费（exo_buffer_mode，照 A core ExoPlayer.buildLoadControl）：
     *  1=快速起播（少缓冲先出画），0 标准/2 流畅优先同参（A 本就如此：
     *  4K 高码率下小缓冲会被字节上限掐速）。详情与直播共用，下次起播生效。 */
    static LoadControl playerLoadControl() {
        int mode = Prefs.integer("exo_buffer_mode", 0);
        DefaultLoadControl.Builder builder = new DefaultLoadControl.Builder()
                .setPrioritizeTimeOverSizeThresholds(true)
                .setBackBuffer(0, false);
        if (mode == 1) {
            builder.setBufferDurationsMs(15_000, 120_000, 1_000, 2_000)
                    .setTargetBufferBytes(128 * 1024 * 1024);
        } else {
            builder.setBufferDurationsMs(30_000, 300_000, 1_500, 3_000)
                    .setTargetBufferBytes(384 * 1024 * 1024);
        }
        return builder.build();
    }

    /**
     * 详情入口路由（照 A）：TMDB 集成开且（内联播放开或样式二开）时先进
     * TMDB 详情页（样式二在此生效），带站源引用，播放钮直达普通详情播；
     * 否则普通详情。样式二开但没填 Token 也进（种子资料+明说），不假装没开。
     */
    /** 站源匹配开关（照 A TmdbStore.isSourceMatchEnabled，默认启用）。 */
    static boolean tmdbSourceMatchEnabled(String sourceKey) {
        return tmdbSourceConfigEnabled("t4_tmdb_match_config", sourceKey);
    }

    /** 逐站源匹配失败提示开关（照 A isSourceMatchPromptEnabled，默认启用）。 */
    static boolean tmdbSourceMatchPromptEnabled(String sourceKey) {
        return tmdbSourceConfigEnabled("t4_tmdb_match_prompt_config", sourceKey);
    }

    private static boolean tmdbSourceConfigEnabled(String configKey, String sourceKey) {
        if (sourceKey == null || sourceKey.isEmpty()) return true;
        try {
            String raw = Prefs.str(configKey, "");
            if (raw.isEmpty()) return true;
            JSONObject map = new JSONObject(raw);
            return !map.has(sourceKey) || map.optBoolean(sourceKey, true);
        } catch (Throwable e) {
            return true;
        }
    }

    static Intent detailIntent(Activity act, String sourceKey, String vodId,
                               String name, String pic) {
        boolean integration = Prefs.bool("tmdbIntegrationEnabled", true);
        boolean style2 = integration && Prefs.bool("tmdbInlinePlaybackStyle2Enabled", false);
        boolean inline = integration && Prefs.bool("tmdbDisableDetailJump", false)
                && !Prefs.str("tmdbAccessToken", "").isEmpty();
        // 站源匹配管理里关了的站源：点击跳过 TMDB 匹配直进普通详情（照 A TmdbNavigator）
        if ((style2 || inline) && tmdbSourceMatchEnabled(sourceKey)
                && name != null && !name.isEmpty()
                && vodId != null && !vodId.isEmpty()) {
            Intent it = new Intent(act, TmdbDetailActivity.class);
            it.putExtra("title", name);
            it.putExtra("poster", pic == null ? "" : pic);
            it.putExtra("sourceKey", sourceKey == null ? "" : sourceKey);
            it.putExtra("vodId", vodId);
            it.putExtra("vodName", name);
            it.putExtra("vodPic", pic == null ? "" : pic);
            return it;
        }
        Intent it = new Intent(act, DetailActivity.class);
        it.putExtra("sourceKey", sourceKey);
        it.putExtra("vodId", vodId);
        it.putExtra("name", name);
        it.putExtra("pic", pic);
        return it;
    }

    static int themeIndex() {
        try {
            Integer v = com.orhanobut.hawk.Hawk.get("native_theme", 0);
            return v == null ? 0 : Math.max(0, Math.min(3, v));
        } catch (Throwable e) { return 0; }
    }

    static void applyTheme() {
        int[] th = THEMES[themeIndex()];
        BG = th[0]; PANEL = th[1]; MUTED = th[2]; PINK = th[3];
        refreshThemeOptions();
    }

    /** 两色按比例混合（t=0 全 a，t=1 全 b），主题派生色统一走这里。 */
    static int blend(int a, int b, float t) {
        return Color.rgb(
                Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }

    // 主题派生色：卡/英雄块/描边/弱字/次字/胶囊底都从当前主题算，
    // 四套主题下设置与各页同一套层级，不再各页写死中性灰。
    static int cardColor() { return blend(PANEL, Color.WHITE, 0.06f); }
    static int heroColor() { return blend(PANEL, Color.WHITE, 0.12f); }
    static int chipColor() { return blend(PANEL, Color.WHITE, 0.17f); }
    static int lineColor() { return blend(PANEL, MUTED, 0.45f); }
    static int faintColor() { return blend(MUTED, BG, 0.38f); }
    static int text2Color() { return blend(Color.WHITE, MUTED, 0.28f); }
    /** 导航胶囊未聚焦底：带主题色调的半透明面板色（旧版半透明纯黑，
     *  换主题胶囊不变色，整页看着像没换）。 */
    static int capsuleColor() {
        int c = blend(PANEL, Color.BLACK, 0.25f);
        return Color.argb(190, Color.red(c), Color.green(c), Color.blue(c));
    }

    /** 某套主题的完整色板（基础四色+派生六色），换色映射按下标对应。 */
    private static int[] paletteFor(int idx) {
        int[] th = THEMES[Math.max(0, Math.min(3, idx))];
        int bg = th[0], panel = th[1], muted = th[2], accent = th[3];
        return new int[]{bg, panel, muted, accent,
                blend(panel, Color.WHITE, 0.06f),
                blend(panel, Color.WHITE, 0.12f),
                blend(panel, muted, 0.45f),
                blend(muted, bg, 0.38f),
                blend(Color.WHITE, muted, 0.28f),
                blend(panel, Color.WHITE, 0.17f),
                blend(panel, Color.BLACK, 0.25f)};
    }

    /**
     * 已建页面就地换主题色：颜色在建控件时烘进 drawable/字色，
     * applyTheme 只改全局变量，底下已建好的首页/直播页不会自己变
     * （Koh 真机：设置选完主题返回首页没变色，根因在此）。
     * 返回前台时把整棵 View 树里旧色板颜色换成新色板对应色，
     * 品牌/语义色不在色板里、不动；不重建页面，焦点/滚动/播放都不丢。
     */
    static void recolorTree(View root, int oldIdx, int newIdx) {
        if (root == null || oldIdx == newIdx) return;
        try {
            int[] from = paletteFor(oldIdx), to = paletteFor(newIdx);
            java.util.Map<Integer, Integer> map = new java.util.HashMap<>();
            for (int i = 0; i < from.length; i++)
                map.put(from[i] & 0x00FFFFFF, to[i] & 0x00FFFFFF);
            recolorView(root, map, new java.util.IdentityHashMap<>());
        } catch (Throwable ignored) {}
    }

    private static int mapColor(int color, java.util.Map<Integer, Integer> map) {
        Integer hit = map.get(color & 0x00FFFFFF);
        return hit == null ? color : (color & 0xFF000000) | hit;
    }

    private static ColorStateList mapStateList(ColorStateList csl,
            java.util.Map<Integer, Integer> map) {
        if (csl == null) return null;
        int def = csl.getDefaultColor();
        int foc = csl.getColorForState(
                new int[]{android.R.attr.state_focused}, def);
        int nDef = mapColor(def, map), nFoc = mapColor(foc, map);
        if (nDef == def && nFoc == foc) return csl;
        return new ColorStateList(
                new int[][]{{android.R.attr.state_focused}, {}},
                new int[]{nFoc, nDef});
    }

    private static void recolorDrawable(Drawable d,
            java.util.Map<Integer, Integer> map,
            java.util.IdentityHashMap<Drawable, Boolean> seen) {
        if (d == null || seen.put(d, Boolean.TRUE) != null) return;
        try {
            if (d instanceof android.graphics.drawable.ColorDrawable) {
                android.graphics.drawable.ColorDrawable cd =
                        (android.graphics.drawable.ColorDrawable) d;
                cd.setColor(mapColor(cd.getColor(), map));
            } else if (d instanceof GradientDrawable) {
                GradientDrawable gd = (GradientDrawable) d;
                int[] cols = gd.getColors();
                if (cols != null && cols.length > 0) {
                    int[] next = new int[cols.length];
                    boolean changed = false;
                    for (int i = 0; i < cols.length; i++) {
                        next[i] = mapColor(cols[i], map);
                        if (next[i] != cols[i]) changed = true;
                    }
                    if (changed) gd.setColors(next);
                } else if (gd.getColor() != null) {
                    int cur = gd.getColor().getDefaultColor();
                    int next = mapColor(cur, map);
                    if (next != cur) gd.setColor(next);
                }
            } else if (d instanceof LayerDrawable) {
                LayerDrawable ld = (LayerDrawable) d;
                for (int i = 0; i < ld.getNumberOfLayers(); i++)
                    recolorDrawable(ld.getDrawable(i), map, seen);
            } else if (d instanceof android.graphics.drawable.DrawableContainer) {
                android.graphics.drawable.DrawableContainer.DrawableContainerState st =
                        (android.graphics.drawable.DrawableContainer.DrawableContainerState)
                                d.getConstantState();
                if (st != null) {
                    for (Drawable child : st.getChildren())
                        recolorDrawable(child, map, seen);
                }
            } else if (d instanceof android.graphics.drawable.InsetDrawable) {
                recolorDrawable(((android.graphics.drawable.InsetDrawable) d)
                        .getDrawable(), map, seen);
            }
        } catch (Throwable ignored) {}
    }

    private static void recolorView(View v,
            java.util.Map<Integer, Integer> map,
            java.util.IdentityHashMap<Drawable, Boolean> seen) {
        recolorDrawable(v.getBackground(), map, seen);
        if (v instanceof TextView) {
            TextView tv = (TextView) v;
            ColorStateList tc = mapStateList(tv.getTextColors(), map);
            if (tc != null && tc != tv.getTextColors()) tv.setTextColor(tc);
            ColorStateList hc = mapStateList(tv.getHintTextColors(), map);
            if (hc != null && hc != tv.getHintTextColors())
                tv.setHintTextColor(hc);
        }
        if (v instanceof android.widget.SeekBar) {
            android.widget.SeekBar bar = (android.widget.SeekBar) v;
            ColorStateList p = mapStateList(bar.getProgressTintList(), map);
            if (p != null && p != bar.getProgressTintList())
                bar.setProgressTintList(p);
            ColorStateList t = mapStateList(bar.getThumbTintList(), map);
            if (t != null && t != bar.getThumbTintList())
                bar.setThumbTintList(t);
        }
        if (v instanceof android.widget.ImageView) {
            android.widget.ImageView iv = (android.widget.ImageView) v;
            ColorStateList tint = mapStateList(iv.getImageTintList(), map);
            if (tint != null && tint != iv.getImageTintList())
                iv.setImageTintList(tint);
        }
        if (v instanceof RecyclerView) {
            RecyclerView.Adapter<?> ad = ((RecyclerView) v).getAdapter();
            if (ad != null) {
                try { ad.notifyDataSetChanged(); } catch (Throwable ignored) {}
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++)
                recolorView(g.getChildAt(i), map, seen);
        }
        v.invalidate();
    }


    // 主题子项真消费（themeConfig 与现版 A 互认）：字体大小/卡片圆角/界面风格/
    // 保留模块品牌色。值缓存，applyTheme 时刷新，sp()/圆角走热路径不读 Hawk。
    private static float fontScaleFactor = 1f;
    private static float cornerFactor = 1f;
    private static boolean modernStyle = false;
    private static boolean brandColorsOn = true;
    private static boolean focusPink = false;
    private static boolean themeOptionsLoaded = false;

    static void refreshThemeOptions() {
        themeOptionsLoaded = true;
        try {
            JSONObject cfg = Prefs.themeConfig();
            switch (cfg.optString("fontScale", "NORMAL")) {
                case "SMALL": fontScaleFactor = 0.9f; break;
                case "LARGE": fontScaleFactor = 1.1f; break;
                case "XLARGE": fontScaleFactor = 1.2f; break;
                default: fontScaleFactor = 1f; break;
            }
            switch (cfg.optString("corner", "STANDARD")) {
                case "SQUARE": cornerFactor = 0.25f; break;
                case "ROUND": cornerFactor = 1.8f; break;
                default: cornerFactor = 1f; break;
            }
            modernStyle = "MODERN".equals(cfg.optString("uiStyle", "CLASSIC"));
            brandColorsOn = !cfg.has("brandColors") || cfg.optBoolean("brandColors", true);
            focusPink = "PINK".equals(cfg.optString("focusStyle", "WHITE"));
        } catch (Throwable ignored) {}
    }

    private static void ensureThemeOptions() {
        if (!themeOptionsLoaded) refreshThemeOptions();
    }

    /** 卡片圆角档位换算：方正收小、圆润放大，胶囊(999)不受影响。 */
    static float cornerDp(float base) {
        ensureThemeOptions();
        return base >= 100f ? base : base * cornerFactor;
    }

    static boolean brandColors() {
        ensureThemeOptions();
        return brandColorsOn;
    }

    /** 焦点样式（themeConfig.focusStyle）：白框默认 / 粉框，选上直接生效。 */
    static int focusColor() {
        ensureThemeOptions();
        return focusPink ? 0xFFFF7896 : Color.WHITE;
    }

    /** 短剧品牌红渐变（照 A DramaGradient）：保留品牌色关时换主题强调色。 */
    static int[] brandGradient() {
        return brandColors()
                ? new int[]{0xFFFF7A45, 0xFFFF3B4E}
                : new int[]{PINK, PINK};
    }

    /** 详情页标题字号（themeConfig.detailTitleSizeSp，默认 16）：按比例缩放
     *  C 版各布局的标题基准字号，默认档与原样一致。 */
    static float detailTitleScale() {
        try {
            int sp = Prefs.themeConfig().optInt("detailTitleSizeSp", 16);
            if (sp < 12 || sp > 36) sp = 16;
            return sp / 16f;
        } catch (Throwable e) {
            return 1f;
        }
    }
    static final int CAP_BG = Color.argb(112, 0, 0, 0);

    private Ui() {}

    /** 设计稿 1280×720dp（与现版 A 同画布）；布局常量原按 960 写，改画布后整体等比缩小到 3/4。 */
    static final float DESIGN_W = 1280f;
    static final float DESIGN_H = 720f;

    /** 按物理像素算目标密度：等比适配宽高，取小者保证整屏装得下。 */
    static float targetDensity(int widthPx, int heightPx) {
        int longSide = Math.max(widthPx, heightPx);
        int shortSide = Math.min(widthPx, heightPx);
        if (longSide <= 0 || shortSide <= 0) return 1f;
        return Math.min(longSide / DESIGN_W, shortSide / DESIGN_H);
    }

    /** 每 1dp 占多少物理像素 = 屏宽像素 ÷ 1280，与 AutoSize 换算一致，诊断用。 */
    private static int cachedW = -1, cachedH = -1;
    private static float cachedUnit = 1f;

    static float unitPx(Context c) {
        DisplayMetrics real = realMetrics(c);
        int w = real.widthPixels, h = real.heightPixels;
        if (w != cachedW || h != cachedH) {
            cachedW = w; cachedH = h;
            cachedUnit = targetDensity(w, h);
        }
        return cachedUnit;
    }

    /** 物理像素（getRealMetrics），不是被 density 换算过的逻辑尺寸。 */
    static DisplayMetrics realMetrics(Context c) {
        DisplayMetrics dm = new DisplayMetrics();
        try {
            WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                wm.getDefaultDisplay().getRealMetrics(dm);
                if (dm.widthPixels > 0 && dm.heightPixels > 0) return dm;
            }
        } catch (Throwable ignored) {}
        return c.getResources().getDisplayMetrics();
    }

    /** 密度由 AutoSize 按物理屏宽 ÷ 1280 设计稿换算，这里直接用 dp。 */
    static int dp(Context c, float v) {
        // DIP 换算就是乘 density；dp() 在绑卡/绘制热路径被调几千次，
        // 不走 TypedValue.applyDimension 的分支与 DisplayMetrics 字段读取。
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    /** 字号用 sp，跟随同一密度换算；再乘主题「字体大小」档位（设置里改完
     *  调 applyTheme 刷新缓存，新建页面即生效，已建页面下次进入生效）。 */
    static float sp(Context c, float v) {
        ensureThemeOptions();
        // 设置页字体整体缩一档（Koh：缩就整体缩，左栏右栏标题
        // 行卡按钮全按比例）：15 项一页全显示不用滚、右边内容
        // 显示全不剪。设置页所有字都走 Ui.text/heroText→sp，
        // 这里一处缩放全页生效，其他页不受影响。
        float scale = c instanceof SettingsActivity ? 0.88f : 1f;
        return v * fontScaleFactor * scale;
    }

    /**
     * 焦点 drawable：绘制时读当前 focusColor，不把建控件时的白/粉烘死。
     * 旧版颜色建时烘入，设置里改白框/粉框后已建首页导航胶囊还是旧色、
     * 新绑海报框是新色，同屏一会白一会粉。现聚焦填充/描边每次绘制
     * 跟当前所选走，已建页面不用重建、不用退出重进也全页统一。
     * 只给聚焦态用：setColor(白/粉) 视为焦点填充，setStroke(白/粉)
     * 视为焦点描边；其它颜色（面板底、透明、品牌渐变）原样保留。
     */
    static class FocusDrawable extends GradientDrawable {
        private boolean focusFill = false;
        private int focusStrokeW = 0;
        private int appliedFill = 0, appliedStroke = 0;
        FocusDrawable() { super(); }
        FocusDrawable(Orientation o, int[] colors) { super(o, colors); }
        private static boolean isFocusColor(int c) {
            return c == Color.WHITE || c == 0xFFFF7896;
        }
        @Override public void setColor(int color) {
            if (isFocusColor(color)) { focusFill = true; super.setColor(focusColor()); }
            else { focusFill = false; super.setColor(color); }
        }
        @Override public void setStroke(int width, int color) {
            if (isFocusColor(color)) { focusStrokeW = width; super.setStroke(width, focusColor()); }
            else { focusStrokeW = 0; super.setStroke(width, color); }
        }
        @Override public void draw(android.graphics.Canvas canvas) {
            try {
                int fc = focusColor();
                if ((focusFill && appliedFill != fc)
                        || (focusStrokeW > 0 && appliedStroke != fc)) {
                    // draw 中换色绝不触发 invalidateSelf：旧写法 setColor/
                    // setStroke 在绘制里请求重绘，个别电视 ROM 上会重绘
                    // 循环把首页拖死。摘掉 callback 换色、换完恢复，
                    // 本帧直接按新色画，不再排下一帧。
                    android.graphics.drawable.Drawable.Callback cb = getCallback();
                    setCallback(null);
                    try {
                        if (focusFill && appliedFill != fc) {
                            appliedFill = fc; super.setColor(fc);
                        }
                        if (focusStrokeW > 0 && appliedStroke != fc) {
                            appliedStroke = fc;
                            super.setStroke(focusStrokeW, fc);
                        }
                    } finally { setCallback(cb); }
                }
            } catch (Throwable ignored) {}
            try { super.draw(canvas); } catch (Throwable ignored) {}
        }
    }

    static GradientDrawable focusDrawable() { return new FocusDrawable(); }

    /** 整树重绘：焦点样式白/粉切换后已建页面当场统一（FocusDrawable
     *  绘制时读当前色，只差一次 invalidate，不重建不丢焦点）。 */
    static void invalidateTree(android.view.View v) {
        if (v == null) return;
        try {
            v.invalidate();
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++)
                    invalidateTree(g.getChildAt(i));
            }
        } catch (Throwable ignored) {}
    }

    static GradientDrawable focusGradient(int[] colors) {
        return new FocusDrawable(GradientDrawable.Orientation.LEFT_RIGHT, colors);
    }

    private static GradientDrawable round(int fill, int stroke, int strokeW, float radius) {
        GradientDrawable d = (fill == focusColor() || stroke == focusColor())
                ? focusDrawable() : new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radius);
        if (strokeW > 0) d.setStroke(strokeW, stroke);
        return d;
    }

    /** 胶囊/导航按钮：未聚焦半透明深底细白边，聚焦实心白底深字。 */
    static StateListDrawable capsuleBg(Context c) {
        ensureThemeOptions();
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused},
                round(focusColor(), focusColor(), dp(c, 1), dp(c, 999)));
        // 界面风格：经典=半透明深底细白边；现代=主题面板实底+强调色描边（无阴影无模糊）
        s.addState(new int[]{}, modernStyle
                ? round(PANEL, PINK, dp(c, 1), dp(c, 999))
                : round(capsuleColor(), Color.argb(160, 255, 255, 255), dp(c, 1), dp(c, 999)));
        return s;
    }

    /**
     * 胶囊文字颜色状态列表：聚焦深字、未聚焦用传入色（白/粉/置灰）。
     * 只用状态列表，绝不在焦点监听里 setTextColor(int)：那会把状态列表
     * 整个覆盖成单色，之后焦点恢复不触发监听时就白底白字（真机「热门电影」
     * 字很淡就是这个）。需要变未聚焦色的地方（选集粉色、dock 置灰）换整张列表。
     */
    private static final java.util.Map<Integer, ColorStateList> CAP_TEXT_CACHE =
            new java.util.HashMap<>();

    static ColorStateList capsuleTextColor(int unfocused) {
        // 未聚焦色只有白/粉/灰几种，绑卡时反复 new 状态列表纯属分配垃圾；
        // ColorStateList 不可变，可安全共享。
        synchronized (CAP_TEXT_CACHE) {
            ColorStateList hit = CAP_TEXT_CACHE.get(unfocused);
            if (hit != null) return hit;
            ColorStateList made = new ColorStateList(
                    new int[][]{{android.R.attr.state_focused}, {}},
                    new int[]{Color.BLACK, unfocused});
            if (CAP_TEXT_CACHE.size() < 32) CAP_TEXT_CACHE.put(unfocused, made);
            return made;
        }
    }

    /** 搜索键盘键（照原版 TvKeyboard）：方圆 10dp、深灰底、细白边，聚焦白底深字。 */
    static StateListDrawable keyBg(Context c, boolean primary) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused},
                round(focusColor(), Color.TRANSPARENT, 0, dp(c, cornerDp(10))));
        s.addState(new int[]{}, round(
                primary ? chipColor() : cardColor(),
                Color.argb(38, 255, 255, 255), dp(c, 1), dp(c, cornerDp(10))));
        return s;
    }

    static Button capsule(Context c, String text) {
        Button b = new Button(c);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(sp(c, 14));
        // 文字垂直居中：关字体内边距（中文上下留白不对称，字看着偏下，
        // 站源胶囊「片单精选」真机即此），gravity 写死居中不靠 Button 默认
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setTextColor(capsuleTextColor(TEXT));
        b.setBackground(capsuleBg(c));
        b.setStateListAnimator(null);
        b.setElevation(0);
        int px = dp(c, 16), py = dp(c, 7);
        b.setPadding(px, py, px, py);
        b.setMinWidth(0);
        b.setMinHeight(0);
        b.setMinimumWidth(0);
        b.setMinimumHeight(0);
        // 焦点字色重申状态列表（不写单色）：真机「首页」白底白字，
        // 焦点变化时把整张列表重新挂上并刷新状态，聚焦恒黑字。
        b.setOnFocusChangeListener((v, hasFocus) -> {
            Button btn = (Button) v;
            if (btn.getTextColors() == null
                    || btn.getTextColors().getColorForState(
                            new int[]{android.R.attr.state_focused}, Color.WHITE) != Color.BLACK) {
                btn.setTextColor(capsuleTextColor(TEXT));
            }
            btn.refreshDrawableState();
        });
        return b;
    }

    /**
     * 文件夹/分类条目判定（照原版 A VodItem.isCategoryEntry）：
     * vod_tag=tag 为 folder/cover 即分类入口，点击下钻不进详情。
     * tag 容错：源给的可能是 "Folder"、"folder "、"folder,xxx" 这类写法，
     * 精确 equals 会漏判，漏判后条目落到 action 分发原地刷新，看着像
     * 「只在当前界面变、没进子界面」（抖音源游戏等真机即此）。
     * 兜底：个别源不给 tag、备注写「N 个分类」，同样按分类入口处理；
     * 备注先剥 HTML、全角数字转半角、去掉全部空白（含不换行空格/全角
     * 空格/零宽字符，Java \s 不认这些，旧正则就是栽在这），再匹配；
     * 普通影片备注是集数/评分，不会误判。
     */
    private static final java.util.regex.Pattern TAG_PATTERN =
            java.util.regex.Pattern.compile("<[^>]*>");
    private static final java.util.regex.Pattern FOLDER_NOTE_PATTERN =
            java.util.regex.Pattern.compile("^(共)?\\d+个(子)?分类([·|/].*)?$");

    /** 去 HTML 标签：无 '<' 直接原串返回（绝大多数备注），有才走预编译正则。
     *  旧写法绑卡时 replaceAll 每次现编译正则。 */
    static String stripTags(String s) {
        if (s == null || s.indexOf('<') < 0) return s == null ? "" : s;
        return TAG_PATTERN.matcher(s).replaceAll("");
    }

    static boolean isFolder(com.github.tvbox.osc.bean.Movie.Video v) {
        if (v == null) return false;
        if (v.tag != null) {
            for (String t : v.tag.toLowerCase(java.util.Locale.ROOT).split("[^a-z]+")) {
                if ("folder".equals(t) || "cover".equals(t)) return true;
            }
        }
        if (v.note == null) return false;
        StringBuilder sb = new StringBuilder();
        for (char c : stripTags(v.note).toCharArray()) {
            if (c >= '０' && c <= '９') c = (char) (c - '０' + '0');
            if (Character.isWhitespace(c) || c == '\u00A0' || c == '\u3000'
                    || c == '\u200B' || c == '\uFEFF') continue;
            sb.append(c);
        }
        return FOLDER_NOTE_PATTERN.matcher(sb.toString()).matches();
    }

    /** 海报图片焦点框：黑衬边+白框+内黑线三描边，白底/黑底封面都看得见。只圈图片。 */
    static Drawable posterFrame(Context c) {
        GradientDrawable outer = round(Color.TRANSPARENT, Color.BLACK, dp(c, 5), dp(c, cornerDp(10)));
        GradientDrawable mid = round(Color.TRANSPARENT, focusColor(), dp(c, 4), dp(c, cornerDp(7)));
        GradientDrawable inner = round(Color.TRANSPARENT, Color.BLACK, dp(c, 2), dp(c, cornerDp(5)));
        LayerDrawable layer = new LayerDrawable(new Drawable[]{outer, mid, inner});
        int i1 = dp(c, 5), i2 = dp(c, 9);
        layer.setLayerInset(1, i1, i1, i1, i1);
        layer.setLayerInset(2, i2, i2, i2, i2);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, layer);
        s.addState(new int[]{}, round(Color.TRANSPARENT, Color.TRANSPARENT, 0, dp(c, cornerDp(8))));
        return s;
    }

    /**
     * 封面地址解析，规则同现版 A 的 Pic.kt / core ImgUtil.getUrl：
     * 地址可带 @Headers={json}、@Cookie=、@User-Agent=、@Referer= 后缀，
     * 拆出来作请求头；没带 Referer 时按域名补（豆瓣/腾讯/优酷等图源防盗链，
     * 裸请求 403，海报只剩蓝色空块就是没走这层）。返回 Glide 可直接 load 的模型。
     */
    // 封面模型缓存：绑卡热路径每次都拆 @Headers、toLowerCase 全串、Uri.parse，
    // 滚动回绑同一批海报全是重复活。GlideUrl/String 不可变，LRU 共享安全。
    private static final java.util.Map<String, Object> PIC_MODEL_CACHE =
            new java.util.LinkedHashMap<String, Object>(256, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, Object> e) {
                    return size() > 512;
                }
            };

    static Object picModel(String raw) {
        if (TextUtils.isEmpty(raw)) return null;
        synchronized (PIC_MODEL_CACHE) {
            Object hit = PIC_MODEL_CACHE.get(raw);
            if (hit != null) return hit;
        }
        Object made = picModelUncached(raw);
        if (made != null) {
            synchronized (PIC_MODEL_CACHE) { PIC_MODEL_CACHE.put(raw, made); }
        }
        return made;
    }

    private static Object picModelUncached(String raw) {
        String s = raw.trim();
        if (s.startsWith("data:")) return s;
        String url = s.split("@", 2)[0];
        if (TextUtils.isEmpty(url)) return null;
        Map<String, String> headers = new LinkedHashMap<>();
        String encoded = headerValue(s, "@Headers=");
        if (!TextUtils.isEmpty(encoded)) {
            try {
                JSONObject json = new JSONObject(URLDecoder.decode(encoded, "UTF-8"));
                Iterator<String> keys = json.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    headers.put(k, json.optString(k));
                }
            } catch (Throwable ignored) {}
        }
        putHeader(headers, "Cookie", headerValue(s, "@Cookie="));
        putHeader(headers, "User-Agent", headerValue(s, "@User-Agent="));
        putHeader(headers, "Referer", headerValue(s, "@Referer="));
        boolean hasReferer = false;
        for (String k : headers.keySet()) if (k.equalsIgnoreCase("Referer")) hasReferer = true;
        if (!hasReferer) putHeader(headers, "Referer", autoReferer(url));
        if (headers.isEmpty()) return url;
        LazyHeaders.Builder builder = new LazyHeaders.Builder();
        for (Map.Entry<String, String> e : headers.entrySet()) builder.setHeader(e.getKey(), e.getValue());
        return new GlideUrl(url, builder.build());
    }

    private static String headerValue(String s, String key) {
        int i = s.indexOf(key);
        if (i < 0) return null;
        String rest = s.substring(i + key.length());
        int at = rest.indexOf('@');
        return at >= 0 ? rest.substring(0, at) : rest;
    }

    private static void putHeader(Map<String, String> headers, String key, String value) {
        if (!TextUtils.isEmpty(key) && !TextUtils.isEmpty(value)) headers.put(key, value.trim());
    }

    /** 按域名补 Referer：豆瓣、腾讯、优酷这些图源都有防盗链（同现版 A）。 */
    private static String autoReferer(String url) {
        String lower = url.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("doubanio.com") || lower.contains("douban.com")) return "https://movie.douban.com/";
        if (lower.contains("qpic.cn") || lower.contains("v.qq.com")) return "https://v.qq.com/";
        if (lower.contains("ykimg.com") || lower.contains("youku.com")) return "https://www.youku.com/";
        if (lower.contains("iqiyipic.com") || lower.contains("iqiyi.com")) return "https://www.iqiyi.com/";
        if (lower.contains("mgtv.com") || lower.contains("hunantv.com")) return "https://www.mgtv.com/";
        if (lower.contains("sohucs.com") || lower.contains("sohu.com")) return "https://tv.sohu.com/";
        if (lower.contains("sinaimg.cn") || lower.contains("weibo.com")) return "https://weibo.com/";
        if (lower.contains("126.net") || lower.contains("163.com")) return "https://music.163.com/";
        if (lower.contains("hdslb.com") || lower.contains("bilibili.com")) return "https://www.bilibili.com/";
        if (lower.contains("tmdb.org") || lower.contains("themoviedb.org")) return "https://www.themoviedb.org/";
        try {
            Uri uri = Uri.parse(url);
            String host = uri.getHost();
            if (!TextUtils.isEmpty(host)) {
                String scheme = uri.getScheme();
                return (TextUtils.isEmpty(scheme) ? "http" : scheme) + "://" + host + "/";
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * 海报墙方向键严格按格移动：上/下同列 ±cols，左/右同行 ±1，
     * 不交给系统几何找焦点（海报高、下一行只露一半时系统会跳列/跳到
     * 导航分类，Koh 真机「只摁上下焦点跳别的地方」就是这个）。
     * 第一行上键、第一列左键走调用方给的原焦点链；其余边缘停原地。
     * nearEnd 在焦点接近尾部时回调（分页预加载），可为 null。
     * 返回 true 表示已处理，调用方不要再走默认分发。
     */
    static boolean moveGridFocus(RecyclerView rv, int cols, int count, int pos, int code,
                                 Runnable firstRowUp, Runnable firstColLeft, Runnable nearEnd) {
        if (count <= 0 || cols <= 0) return false;
        // 列表在后台被换短时焦点格下标可能越界：钳到末格继续移动，
        // 不返回 false 把方向键丢给系统几何找焦点（会跳导航）。
        if (pos < 0) pos = 0;
        if (pos >= count) pos = count - 1;
        int target;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (pos % cols == 0) {
                    if (firstColLeft != null) firstColLeft.run();
                    return true;
                }
                target = pos - 1;
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (pos % cols == cols - 1 || pos >= count - 1) return true;
                target = pos + 1;
                break;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (pos < cols) {
                    if (firstRowUp != null) firstRowUp.run();
                    return true;
                }
                target = pos - cols;
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (pos / cols >= (count - 1) / cols) {
                    // 已在最后一行：停原地，尾部下键触发下一页加载
                    if (nearEnd != null) nearEnd.run();
                    return true;
                }
                // 下一行不满、同列没格子时落下一行最近的格子（最后一个），不卡死
                target = Math.min(pos + cols, count - 1);
                break;
            default:
                return false;
        }
        focusGridItem(rv, target);
        if (nearEnd != null && target >= count - cols * 2) nearEnd.run();
        return true;
    }

    // 落焦代次/停靠前 descendantFocusability：重试链只认最新一次意图，
    // 停靠嵌套时恢复的是最初值，不把 FOCUS_BLOCK_DESCENDANTS 留成常态
    // （旧版落焦失败后焦点停在 RecyclerView 本身、子孙又被封死，
    // 方向键全被吞，海报墙彻底死掉只能杀进程）。
    private static final Map<RecyclerView, Integer> GRID_FOCUS_GEN =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<RecyclerView, Integer> GRID_PARK_OLD_DESC =
            Collections.synchronizedMap(new WeakHashMap<>());

    /** 焦点落到指定格：已挂载直接落（RecyclerView 最小滚动跟随，不整页翻）；
     *  未挂载先滚到该格再落，多轮重试并验真；实在落不上目标格就落
     *  第一个可见格，绝不把焦点留在列表本身让方向键死掉。 */
    static void focusGridItem(RecyclerView rv, int pos) {
        if (rv == null || rv.getAdapter() == null) return;
        int count = rv.getAdapter().getItemCount();
        if (count <= 0) return;
        final int target = Math.max(0, Math.min(pos, count - 1));
        final int gen;
        synchronized (GRID_FOCUS_GEN) {
            Integer g = GRID_FOCUS_GEN.get(rv);
            gen = (g == null ? 0 : g) + 1;
            GRID_FOCUS_GEN.put(rv, gen);
        }
        RecyclerView.ViewHolder vh = rv.findViewHolderForAdapterPosition(target);
        if (vh != null && vh.itemView.requestFocus()) {
            restoreGridDescendants(rv);
            return;
        }
        // 目标格未挂载：先把焦点交给 RecyclerView 本身再滚。直接
        // scrollToPosition 会回收当前焦点格，焦点丢失后系统找第一个
        // 可聚焦控件（首页导航闪一下）。停靠期间封死子孙焦点，焦点
        // 真停在列表本身（无视觉），落到目标格后再恢复。
        synchronized (GRID_PARK_OLD_DESC) {
            if (!GRID_PARK_OLD_DESC.containsKey(rv))
                GRID_PARK_OLD_DESC.put(rv, rv.getDescendantFocusability());
        }
        rv.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        rv.setFocusable(true);
        rv.setFocusableInTouchMode(false);
        rv.requestFocus();
        rv.scrollToPosition(target);
        attemptGridFocus(rv, target, gen, 0);
    }

    /** 整表替换前停靠焦点：焦点格被 notifyDataSetChanged 回收时，
     *  系统会先把焦点甩到第一个可聚焦控件（首页导航闪一下），
     *  下一帧落焦代码才拉回海报。先把焦点交给列表本身（无视觉），
     *  换完表 focusGridItem 落回目标格时自动恢复子孙焦点。 */
    static void parkGridFocus(RecyclerView rv) {
        if (rv == null) return;
        synchronized (GRID_PARK_OLD_DESC) {
            if (!GRID_PARK_OLD_DESC.containsKey(rv))
                GRID_PARK_OLD_DESC.put(rv, rv.getDescendantFocusability());
        }
        rv.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        rv.setFocusable(true);
        rv.setFocusableInTouchMode(false);
        rv.requestFocus();
    }

    /** 停靠后无格可落（空表）时解除停靠，焦点由调用方另行安放。 */
    static void releaseGridPark(RecyclerView rv) {
        if (rv != null) restoreGridDescendants(rv);
    }

    private static void restoreGridDescendants(RecyclerView rv) {
        Integer old;
        synchronized (GRID_PARK_OLD_DESC) { old = GRID_PARK_OLD_DESC.remove(rv); }
        if (old != null) rv.setDescendantFocusability(old);
    }

    private static void attemptGridFocus(RecyclerView rv, int target, int gen,
                                         int attempt) {
        Runnable step = () -> {
            synchronized (GRID_FOCUS_GEN) {
                Integer g = GRID_FOCUS_GEN.get(rv);
                if (g == null || g != gen) return; // 已有更新的落焦意图
            }
            // 期间用户已把焦点带到列表外（返回/切导航）：不抢回。
            View focused = rv.getRootView() == null ? null
                    : rv.getRootView().findFocus();
            if (attempt > 0 && focused != null && focused != rv
                    && !isDescendantOf(rv, focused)) {
                restoreGridDescendants(rv);
                return;
            }
            RecyclerView.ViewHolder vh =
                    rv.findViewHolderForAdapterPosition(target);
            if (vh != null) {
                restoreGridDescendants(rv);
                if (vh.itemView.requestFocus()) return;
            }
            if (attempt < 4) {
                // 布局/滚动还没跟上：再滚一次对齐目标后重试，间隔递增。
                rv.scrollToPosition(target);
                attemptGridFocus(rv, target, gen, attempt + 1);
                return;
            }
            // 目标格始终挂不上（数据又变/行高异常）：落第一个可见格，
            // 方向键从那里继续能走，不死在列表本身。
            restoreGridDescendants(rv);
            for (int i = 0; i < rv.getChildCount(); i++) {
                View child = rv.getChildAt(i);
                if (child.getVisibility() == View.VISIBLE
                        && child.isFocusable() && child.requestFocus()) return;
            }
            rv.requestFocus();
        };
        if (attempt == 0) rv.post(step);
        else rv.postDelayed(step, 50L * attempt);
    }

    private static boolean isDescendantOf(View parent, View child) {
        View v = child;
        while (v != null) {
            if (v == parent) return true;
            android.view.ViewParent p = v.getParent();
            v = p instanceof View ? (View) p : null;
        }
        return false;
    }

    /**
     * 列表统一调校（不改长相/焦点规则）：关条目动画、关边缘辉光与滚动条绘制、
     * 绑卡缓存与回收池放大到一屏量级，方向键连按/滚动时少建新 Holder、少绑卡。
     * 回收池只放大前几个 viewType；Holder 里留的是已解码小图，量级可控。
     */
    static void tune(RecyclerView rv) {
        if (rv == null) return;
        rv.setItemAnimator(null);
        rv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        rv.setVerticalScrollBarEnabled(false);
        rv.setHorizontalScrollBarEnabled(false);
        rv.setItemViewCacheSize(12);
        RecyclerView.RecycledViewPool pool = rv.getRecycledViewPool();
        for (int t = 0; t < 4; t++) pool.setMaxRecycledViews(t, 16);
    }

    private static RecyclerView.RecycledViewPool sharedRowPool;

    /** 内层横排列表共享回收池：推荐/TMDB 每行新建内层 RV，
     *  不共享时每行 Holder 都从零建。 */
    static RecyclerView.RecycledViewPool sharedRowPool() {
        if (sharedRowPool == null) {
            sharedRowPool = new RecyclerView.RecycledViewPool();
            sharedRowPool.setMaxRecycledViews(0, 24);
        }
        return sharedRowPool;
    }

    /**
     * 海报加载统一入口：同图同尺寸重绑直接跳过（notifyDataSetChanged/焦点刷新
     * 会把可见海报整批重绑，旧写法每张都 Glide.clear+load 闪占位、查缓存解码）。
     * 加载失败清标记，下次重绑还能重试；空图清图清标记。
     */
    // 坏图负缓存：Glide+直连+Glide 三路都失败的地址 3 分钟内不再发请求。
    // 旧版失败清标记，每次滚动重绑都重打三路网络，坏封面整排拖慢滚动；
    // 3 分钟后自动重试（签名过期/网络抖动能自愈），容量有界。
    private static final long BAD_IMG_TTL_MS = 180_000L;
    private static final Map<String, Long> BAD_IMG =
            new LinkedHashMap<String, Long>(128, 0.75f, true) {
                @Override protected boolean removeEldestEntry(
                        Map.Entry<String, Long> e) { return size() > 256; }
            };

    private static boolean isBadImg(String raw) {
        if (raw == null) return false;
        synchronized (BAD_IMG) {
            Long at = BAD_IMG.get(raw);
            if (at == null) return false;
            if (System.currentTimeMillis() - at < BAD_IMG_TTL_MS) return true;
            BAD_IMG.remove(raw);
            return false;
        }
    }

    private static void markBadImg(String raw) {
        if (raw == null) return;
        synchronized (BAD_IMG) { BAD_IMG.put(raw, System.currentTimeMillis()); }
    }

    private static void clearBadImg(String raw) {
        if (raw == null) return;
        synchronized (BAD_IMG) { BAD_IMG.remove(raw); }
    }

    static void loadPoster(Activity act, android.widget.ImageView img, String raw,
                           int wPx, int hPx) {
        loadPoster(act, img, raw, wPx, hPx, PANEL);
    }

    /** placeholderColor=0 表示不设占位/错误图（保持各页原有加载长相）。 */
    static void loadPoster(Activity act, android.widget.ImageView img, String raw,
                           int wPx, int hPx, int placeholderColor) {
        loadPosterInternal(act, img, raw, wPx, hPx, placeholderColor, false);
    }

    /** 横幅竖海报/logo 的 Fit 版：同去重/负缓存，不裁切。旧版这些图
     *  每次 fillBanner 都裸发 Glide.into，onResume/轮播整横幅重刷。 */
    static void loadImageFit(Activity act, android.widget.ImageView img,
                             String raw, int wPx, int hPx) {
        loadPosterInternal(act, img, raw, wPx, hPx, PANEL, true);
    }

    private static void loadPosterInternal(Activity act,
            android.widget.ImageView img, String raw,
            int wPx, int hPx, int placeholderColor, boolean fit) {
        if (act == null || img == null) return;
        Object model = picModel(raw);
        if (model == null) {
            if (img.getTag() != null) {
                img.setTag(null);
                com.bumptech.glide.Glide.with(act).clear(img);
                img.setImageDrawable(null);
            }
            return;
        }
        String key = raw + "|" + wPx + "x" + hPx + (fit ? "|fit" : "");
        if (isBadImg(raw)) {
            if (!(key + "|bad").equals(img.getTag())) {
                img.setTag(key + "|bad");
                com.bumptech.glide.Glide.with(act).clear(img);
                img.setImageDrawable(placeholderColor != 0
                        ? new android.graphics.drawable.ColorDrawable(placeholderColor)
                        : null);
            }
            return;
        }
        // tag 带状态：ok=已出图，loading:<时刻>=在途。旧写法只记 key，
        // 占位图也算 drawable，重绑时直接跳过——请求若已被 Glide 因
        // 视图脱离/回收取消，占位蓝块就永远留着（历史海报墙全蓝即此，
        // 货架先绑先出图、海报墙后绑被取消后无人重试）。
        Object tag = img.getTag();
        if (tag instanceof String) {
            String t = (String) tag;
            if (t.equals(key + "|ok") && img.getDrawable() != null) return;
            if (t.startsWith(key + "|loading:")) {
                long since = 0;
                try { since = Long.parseLong(t.substring(key.length() + 9)); }
                catch (Throwable ignored) {}
                if (System.currentTimeMillis() - since < 4000) return;
                // 在途超 4 秒还没出图：请求多半已死，往下重新发
            }
        }
        img.setTag(key + "|loading:" + System.currentTimeMillis());
        // 兜底重试：在途请求死了又没人重绑时，4 秒后自查一次重发，
        // 不让占位块永久挂着。tag 变了（已出图/已换图）就不动。
        img.postDelayed(() -> {
            Object now = img.getTag();
            if (now instanceof String
                    && ((String) now).startsWith(key + "|loading:")
                    && img.isShown() && !act.isFinishing() && !act.isDestroyed()) {
                img.setTag(null);
                loadPosterInternal(act, img, raw, wPx, hPx, placeholderColor, fit);
            }
        }, 4200);
        com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> req =
                com.bumptech.glide.Glide.with(act).load(model)
                .override(wPx, hPx)
                .dontAnimate()
                .diskCacheStrategy(
                        com.bumptech.glide.load.engine.DiskCacheStrategy.ALL);
        req = fit ? req.fitCenter() : req.centerCrop();
        if (placeholderColor != 0) {
            req = req.placeholder(
                            new android.graphics.drawable.ColorDrawable(placeholderColor))
                    .error(new android.graphics.drawable.ColorDrawable(placeholderColor));
        }
        req
                .listener(new com.bumptech.glide.request.RequestListener<
                        android.graphics.drawable.Drawable>() {
                    @Override public boolean onLoadFailed(
                            com.bumptech.glide.load.engine.GlideException e, Object m,
                            com.bumptech.glide.request.target.Target<
                                    android.graphics.drawable.Drawable> t,
                            boolean first) {
                      try {
                        Object curTag = img.getTag();
                        if (curTag instanceof String
                                && ((String) curTag).startsWith(key + "|")) {
                            img.setTag(null);
                            // Glide(catvod 客户端)失败不留蓝块等重绑：
                            // 立刻换直连再试（搜索/历史封面蓝块同此链）。
                            // 直连也失败才停，tag 已清、下次重绑还能重试。
                            if (!act.isFinishing() && !act.isDestroyed()
                                    && img.isShown())
                                loadDirectImage(act, img, raw, wPx, hPx,
                                    () -> {
                                        // 三路全灭才记坏图；期间已换图不误伤新图
                                        Object t2 = img.getTag();
                                        if (t2 == null || (t2 instanceof String
                                                && ((String) t2).startsWith(key + "|"))) {
                                            markBadImg(raw);
                                            img.setTag(key + "|bad");
                                        }
                                    },
                                    () -> {
                                        // 直连出图回写 ok：旧版不回写，
                                        // 每次重绑又先打一轮注定失败的 Glide
                                        Object t2 = img.getTag();
                                        if (t2 == null || (t2 instanceof String
                                                && ((String) t2).startsWith(key + "|"))) {
                                            clearBadImg(raw);
                                            img.setTag(key + "|ok");
                                        }
                                    });
                        }
                      } catch (Throwable ignored) {}
                        return false;
                    }
                    @Override public boolean onResourceReady(
                            android.graphics.drawable.Drawable r, Object m,
                            com.bumptech.glide.request.target.Target<
                                    android.graphics.drawable.Drawable> t,
                            com.bumptech.glide.load.DataSource src, boolean first) {
                        Object curTag = img.getTag();
                        if (curTag instanceof String
                                && ((String) curTag).startsWith(key + "|")) {
                            clearBadImg(raw);
                            img.setTag(key + "|ok");
                        }
                        return false;
                    }
                })
                .into(img);
    }

    // ---- TMDB 图片直连加载 ----
    // 真机实证：TMDB 资料（HttpURLConnection 直连）能到，图片走 Glide→
    // catvod OkHttp（自定义 DNS/代理规则/SSL 兼容）全灭——头图蓝空、
    // logo 不见、分集卡蓝空，资料却都在。原版 A 图片走 Coil+Ktor 直连、
    // TMDB API 也是自有直连客户端，不吃站源代理/DNS。这里照 A 口径：
    // 直连优先（与 API 同一条路），失败换图片代理再试，最后才落 Glide
    // （站源代理真需要时还有路）。失败清标记可重试，绝不永久占位。
    private static final android.util.LruCache<String, android.graphics.Bitmap>
            DIRECT_IMG_CACHE = new android.util.LruCache<String,
                    android.graphics.Bitmap>(12 * 1024 * 1024) {
                @Override protected int sizeOf(String k,
                        android.graphics.Bitmap v) {
                    return v.getByteCount();
                }
            };
    private static final java.util.concurrent.ExecutorService DIRECT_IMG_IO =
            java.util.concurrent.Executors.newFixedThreadPool(4);
    // 直连加载的在途标记不能占 View 的普通 tag：样式二大字 logo 的
    // tag 是焦点身份 int[]，updateHero2 每次刷新都会重写它。旧写法
    // 把加载 key 写进 tag，刷新一覆盖，图回来时校验不过被直接丢弃，
    // 文字标题又因 hasLogo 被藏——左上大字整块消失（顶栏小 logo
    // 没焦点 tag 所以还在）。标记改存弱引用表，与焦点 tag 互不干扰。
    private static final Map<android.widget.ImageView, String> DIRECT_IMG_KEYS =
            java.util.Collections.synchronizedMap(
                    new java.util.WeakHashMap<>());

    /** 回调隔离：图片回调异常绝不许拖崩页面（首页出来后退嫌疑段）。 */
    private static void safeRun(Runnable r) {
        if (r == null) return;
        try { r.run(); } catch (Throwable ignored) {}
    }

    /** 直连加载图片到 ImageView；onFail 在主线程回调（可为 null）。 */
    static void loadDirectImage(Activity act, android.widget.ImageView img,
                                String raw, int wPx, int hPx, Runnable onFail) {
        loadDirectImage(act, img, raw, wPx, hPx, onFail, null);
    }

    // 直连图落盘缓存：旧版只有 12MB 内存缓存，进程一杀横幅 w1280
    // 横图每次冷启动重新下载，字（本地数据）先画、图慢慢出来就是
    // 这条。原图字节落 cacheDir/direct_img（按地址哈希），下次冷
    // 启动读盘解码秒出；封顶约 64MB/300 个文件删最旧。
    private static Context directCtx;
    private static final java.util.Set<String> DIRECT_PREFETCHING =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    private static java.io.File directCacheFile(String url) {
        if (directCtx == null) return null;
        try {
            java.security.MessageDigest md =
                    java.security.MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(url.getBytes("UTF-8"));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) hex.append(String.format("%02x", b));
            return new java.io.File(new java.io.File(
                    directCtx.getCacheDir(), "direct_img"), hex + ".img");
        } catch (Throwable e) { return null; }
    }

    private static void directCacheTrim(java.io.File dir) {
        try {
            java.io.File[] files = dir == null ? null : dir.listFiles();
            if (files == null || files.length <= 300) return;
            java.util.Arrays.sort(files,
                    (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            long total = 0;
            for (java.io.File f : files) total += f.length();
            for (java.io.File f : files) {
                if (files.length <= 300 && total <= 64L * 1024 * 1024) break;
                total -= f.length();
                f.delete();
            }
        } catch (Throwable ignored) {}
    }

    /** 内存里已有这张图（同尺寸）：调用方不用垫底图、直接出。 */
    static boolean hasDirectCached(String raw, int wPx, int hPx) {
        if (TextUtils.isEmpty(raw)) return false;
        String url = raw.trim().split("@", 2)[0];
        android.graphics.Bitmap hit = DIRECT_IMG_CACHE.get(
                "direct|" + url + "|" + wPx + "x" + hPx);
        return hit != null && !hit.isRecycled();
    }

    /** 预取直连图进内存+落盘（横幅下一张轮播图先备好，轮到秒出）。 */
    static void prefetchDirectImage(Context ctx, String raw, int wPx, int hPx) {
        if (ctx == null || TextUtils.isEmpty(raw)) return;
        if (directCtx == null) directCtx = ctx.getApplicationContext();
        String url = raw.trim().split("@", 2)[0];
        String key = "direct|" + url + "|" + wPx + "x" + hPx;
        if (DIRECT_IMG_CACHE.get(key) != null) return;
        if (!DIRECT_PREFETCHING.add(key)) return;
        DIRECT_IMG_IO.execute(() -> {
            try {
                android.graphics.Bitmap bmp =
                        fetchDirectBitmap(url, wPx, hPx, null);
                if (bmp == null && url.contains("/t/p/")) {
                    java.util.regex.Matcher m = java.util.regex.Pattern
                            .compile("/t/p/((?:w\\d+|h\\d+|original)/[^?#]+)")
                            .matcher(url);
                    if (m.find()) {
                        String canonical = "https://image.tmdb.org/t/p/"
                                + m.group(1);
                        if (!canonical.equals(url))
                            bmp = fetchDirectBitmap(canonical, wPx, hPx, null);
                    }
                }
                if (bmp != null) DIRECT_IMG_CACHE.put(key, bmp);
            } catch (Throwable ignored) {
            } finally {
                DIRECT_PREFETCHING.remove(key);
            }
        });
    }

    static void loadDirectImage(Activity act, android.widget.ImageView img,
                                String raw, int wPx, int hPx, Runnable onFail,
                                Runnable onSuccess) {
        if (act == null || img == null || TextUtils.isEmpty(raw)) {
            safeRun(onFail);
            return;
        }
        if (directCtx == null) directCtx = act.getApplicationContext();
        String url = raw.trim().split("@", 2)[0];
        String key = "direct|" + url + "|" + wPx + "x" + hPx;
        if (key.equals(DIRECT_IMG_KEYS.get(img))
                && img.getDrawable() != null) {
            safeRun(onSuccess);
            return;
        }
        DIRECT_IMG_KEYS.put(img, key);
        android.graphics.Bitmap hit = DIRECT_IMG_CACHE.get(key);
        if (hit != null && !hit.isRecycled()) {
            // 取消同视图垫底 Glide，防源图后到盖掉刮削图
            try { com.bumptech.glide.Glide.with(act).clear(img); }
            catch (Throwable ignored) {}
            img.setImageBitmap(hit);
            safeRun(onSuccess);
            return;
        }
        // 站源封面防盗链头照 picModel 同口径带上（@Referer/@Cookie 等），
        // 没带就按域名自动补 Referer，直连不裸奔。
        Map<String, String> headers = new LinkedHashMap<>();
        String encoded = headerValue(raw.trim(), "@Headers=");
        if (!TextUtils.isEmpty(encoded)) {
            try {
                JSONObject json = new JSONObject(
                        URLDecoder.decode(encoded, "UTF-8"));
                Iterator<String> keys = json.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    headers.put(k, json.optString(k));
                }
            } catch (Throwable ignored) {}
        }
        putHeader(headers, "Cookie", headerValue(raw.trim(), "@Cookie="));
        putHeader(headers, "User-Agent",
                headerValue(raw.trim(), "@User-Agent="));
        putHeader(headers, "Referer", headerValue(raw.trim(), "@Referer="));
        boolean hasReferer = false;
        for (String k : headers.keySet())
            if (k.equalsIgnoreCase("Referer")) hasReferer = true;
        if (!hasReferer) putHeader(headers, "Referer", autoReferer(url));
        DIRECT_IMG_IO.execute(() -> { try {
            android.graphics.Bitmap bmp =
                    fetchDirectBitmap(url, wPx, hPx, headers);
            if (bmp == null) {
                // TMDB 图：填的图片代理死了就回官方图床，再不行换图片
                // 代理兜底（只作兜底，成功图与原图一致）。API 代理与
                // 图片代理是两套，接口通不代表图片代理通。
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("/t/p/((?:w\\d+|h\\d+|original)/[^?#]+)")
                        .matcher(url);
                if (m.find()) {
                    String canonical = "https://image.tmdb.org/t/p/"
                            + m.group(1);
                    if (!canonical.equals(url))
                        bmp = fetchDirectBitmap(canonical, wPx, hPx, null);
                    if (bmp == null) {
                        String proxied = "https://wsrv.nl/?url="
                                + Uri.encode(canonical
                                        .replaceFirst("^https?://", ""));
                        bmp = fetchDirectBitmap(proxied, wPx, hPx, null);
                    }
                }
            }
            final android.graphics.Bitmap result = bmp;
            img.post(() -> { try {
                if (!key.equals(DIRECT_IMG_KEYS.get(img))) return; // 已换图，旧结果作废
                if (act.isFinishing() || act.isDestroyed()) return;
                if (result != null) {
                    DIRECT_IMG_CACHE.put(key, result);
                    try { com.bumptech.glide.Glide.with(act).clear(img); }
                    catch (Throwable ignored) {}
                    img.setImageBitmap(result);
                    safeRun(onSuccess);
                } else {
                    // 直连+代理都失败：最后落 Glide（catvod 客户端）再试一次，
                    // 仍失败清标记，下次重绑/重进还能重试，不永久蓝块。
                    DIRECT_IMG_KEYS.remove(img);
                    Object model = picModel(raw);
                    if (model != null) {
                        com.bumptech.glide.Glide.with(act).load(model)
                                .override(Math.max(1, wPx), Math.max(1, hPx))
                                .dontAnimate()
                                .diskCacheStrategy(com.bumptech.glide.load.engine
                                        .DiskCacheStrategy.ALL)
                                .listener(new com.bumptech.glide.request
                                        .RequestListener<Drawable>() {
                                    @Override public boolean onLoadFailed(
                                            com.bumptech.glide.load.engine
                                                    .GlideException e, Object m,
                                            com.bumptech.glide.request.target
                                                    .Target<Drawable> t,
                                            boolean first) {
                                        try {
                                            String cur = DIRECT_IMG_KEYS.get(img);
                                            if (cur == null || cur.equals(key))
                                                safeRun(onFail);
                                        } catch (Throwable ignored) {}
                                        return false;
                                    }
                                    @Override public boolean onResourceReady(
                                            Drawable r, Object m,
                                            com.bumptech.glide.request.target
                                                    .Target<Drawable> t,
                                            com.bumptech.glide.load.DataSource s,
                                            boolean first) {
                                        String cur = DIRECT_IMG_KEYS.get(img);
                                        if (cur == null || cur.equals(key))
                                            safeRun(onSuccess);
                                        return false;
                                    }
                                })
                                .into(img);
                    } else safeRun(onFail);
                }
            } catch (Throwable ignored) {} });
        } catch (Throwable ignored) {} });
    }

    private static android.graphics.Bitmap decodeSampled(byte[] bytes,
            int wPx, int hPx) {
        android.graphics.BitmapFactory.Options bounds =
                new android.graphics.BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        android.graphics.BitmapFactory.decodeByteArray(
                bytes, 0, bytes.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        int sample = 1;
        int tw = Math.max(1, wPx), th = Math.max(1, hPx);
        // 按目标像素量采样：旧写法宽高都够才采样，右小卡 720x280
        // 打 w1280 横图整张 1280x720 解码，横幅+右卡+logo 一批
        // 大图同时进内存，低内存电视首页出来就被系统杀。解码像素
        // 封顶目标框 3 倍，清晰度够、内存贴近显示尺寸。
        while ((long) (bounds.outWidth / sample)
                * (bounds.outHeight / sample) > (long) tw * th * 3)
            sample *= 2;
        android.graphics.BitmapFactory.Options opts =
                new android.graphics.BitmapFactory.Options();
        opts.inSampleSize = sample;
        return android.graphics.BitmapFactory.decodeByteArray(
                bytes, 0, bytes.length, opts);
    }

    private static android.graphics.Bitmap fetchDirectBitmap(String url,
            int wPx, int hPx, Map<String, String> headers) {
        // 落盘缓存先行：冷启动读盘解码，不等网络（字图一起出）
        java.io.File cache = directCacheFile(url);
        if (cache != null && cache.isFile() && cache.length() > 0) {
            try {
                byte[] bytes = new byte[(int) cache.length()];
                try (java.io.FileInputStream in =
                        new java.io.FileInputStream(cache)) {
                    int off = 0, n;
                    while (off < bytes.length
                            && (n = in.read(bytes, off, bytes.length - off)) > 0)
                        off += n;
                }
                android.graphics.Bitmap bmp = decodeSampled(bytes, wPx, hPx);
                if (bmp != null) {
                    cache.setLastModified(System.currentTimeMillis());
                    return bmp;
                }
                cache.delete(); // 坏缓存删掉走网络，不毒化
            } catch (Throwable ignored) {}
        }
        java.net.HttpURLConnection conn = null;
        try {
            conn = (java.net.HttpURLConnection)
                    new java.net.URL(url).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("User-Agent", "FeiPlay/1.0");
            conn.setRequestProperty("Accept", "image/*");
            if (headers != null)
                for (Map.Entry<String, String> e : headers.entrySet())
                    conn.setRequestProperty(e.getKey(), e.getValue());
            if (conn.getResponseCode() != 200) return null;
            byte[] bytes;
            try (java.io.InputStream in = conn.getInputStream();
                 java.io.ByteArrayOutputStream out =
                         new java.io.ByteArrayOutputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > 12 * 1024 * 1024) return null;
                }
                bytes = out.toByteArray();
            }
            android.graphics.Bitmap bmp = decodeSampled(bytes, wPx, hPx);
            if (bmp != null && cache != null) {
                try {
                    if (cache.getParentFile() != null)
                        cache.getParentFile().mkdirs();
                    java.io.File tmp = new java.io.File(
                            cache.getPath() + "." + System.nanoTime() + ".tmp");
                    try {
                        try (java.io.FileOutputStream out =
                                new java.io.FileOutputStream(tmp)) {
                            out.write(bytes);
                        }
                        if (!tmp.renameTo(cache)) {
                            cache.delete();
                            tmp.renameTo(cache);
                        }
                    } finally {
                        if (tmp.exists()) tmp.delete();
                    }
                    directCacheTrim(cache.getParentFile());
                } catch (Throwable ignored) {}
            }
            return bmp;
        } catch (Throwable e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** U6 书法挑尾字标（Koh 选定，照现版 A CustomNavigation 参数描）：
     *  衬线斜体 Fei 白 / Play 浅蓝 #8EC9E8，25sp；下划线 104×12dp，
     *  金色 #F5A623 左粗右细一挑上扬，青色 #35C4DC 副线托右半。宽 120dp 防尾字被切。 */
    static View wordmark(Context c) { return wordmark(c, 1f); }

    /** 字标按倍数真画（关于页大字标用），不靠缩放小图溢出被剪。 */
    static View wordmark(Context c, float scale) {
        return new View(c) {
            private final android.graphics.Paint paint =
                    new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            private final android.graphics.Path sub = new android.graphics.Path();
            private final android.graphics.Path main = new android.graphics.Path();
            private float feiW = -1f;
            @Override protected void onMeasure(int wSpec, int hSpec) {
                setMeasuredDimension(dp(getContext(), 120 * scale),
                        dp(getContext(), 40 * scale));
            }
            @Override protected void onDraw(android.graphics.Canvas canvas) {
                Context ctx = getContext();
                if (feiW < 0) {
                    paint.setTypeface(android.graphics.Typeface.create(
                            android.graphics.Typeface.SERIF,
                            android.graphics.Typeface.BOLD_ITALIC));
                    paint.setTextSize(dp(ctx, 25 * scale));
                    feiW = paint.measureText("Fei");
                    float w = dp(ctx, 104 * scale), h = dp(ctx, 12 * scale);
                    float top = getHeight() - h;
                    sub.reset();
                    sub.moveTo(w * 0.42f, top + h * 0.82f);
                    sub.quadTo(w * 0.72f, top + h * 0.95f, w * 0.98f, top + h * 0.30f);
                    main.reset();
                    main.moveTo(w * 0.01f, top + h * 0.55f);
                    main.quadTo(w * 0.45f, top + h * 0.92f, w * 1.0f, top + h * 0.05f);
                    main.quadTo(w * 0.48f, top + h * 0.62f, w * 0.02f, top + h * 0.88f);
                    main.close();
                }
                float baseline = dp(ctx, 26 * scale);
                paint.setStyle(android.graphics.Paint.Style.FILL);
                paint.setColor(Color.WHITE);
                canvas.drawText("Fei", 0, baseline, paint);
                paint.setColor(0xFF8EC9E8);
                canvas.drawText("Play", feiW, baseline, paint);
                float h = dp(ctx, 12 * scale);
                paint.setColor(0xFF35C4DC);
                paint.setStyle(android.graphics.Paint.Style.STROKE);
                paint.setStrokeWidth(h * 0.14f);
                paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                canvas.drawPath(sub, paint);
                paint.setColor(0xFFF5A623);
                paint.setStyle(android.graphics.Paint.Style.FILL);
                canvas.drawPath(main, paint);
            }
        };
    }


    /** 全页统一视觉边距（dp）：胶囊右缘、海报图右缘、分类行右端都对齐到距屏边 28dp。
     *  海报卡自带 6dp 外边距，网格容器需反向 -6dp 外扩（见各页 plp/glp），
     *  这样卡图边缘 = 28dp，与顶部胶囊右缘同线（几何实测：1280 设计宽下
     *  右缘 x=1252dp；旧版胶囊 28 / 海报 34 / 分类末项 38 三条线不齐）。 */
    static final int EDGE_DP = 28;
    static final int CARD_MARGIN_DP = 6;

    // 首页布局档位（照原版 A ThemeState.HomeLayoutStyle，键 themeConfig.homeLayout）
    static final int HOME_POSTER_WALL = 0;   // 现行海报墙：6 列竖卡，无横幅
    static final int HOME_QIYIGUO = 1;       // 奇异果大横幅：横幅 + 6 列竖卡
    static final int HOME_TENCENT = 2;       // 腾讯风格：横幅 + 5 列横卡
    static final int HOME_EMBY = 3;          // Emby影院：横幅 + 5 列横卡
    private static final String[] HOME_LAYOUT_NAMES = {
            "POSTER_WALL", "QIYIGUO_BANNER", "TENCENT_HOME", "EMBY_CINEMA"};

    /** 读首页布局档位：优先原版 A 的 themeConfig JSON（homeLayout 字段），
     *  其次原生键 native_home_layout（同名字符串或序号），都没有回海报墙。 */
    static int homeLayout() {
        try {
            String cfg = com.orhanobut.hawk.Hawk.get("themeConfig", "");
            if (cfg != null && !cfg.trim().isEmpty()) {
                String v = new JSONObject(cfg).optString("homeLayout", "");
                for (int i = 0; i < HOME_LAYOUT_NAMES.length; i++) {
                    if (HOME_LAYOUT_NAMES[i].equalsIgnoreCase(v.trim())) return i;
                }
            }
            String v = com.orhanobut.hawk.Hawk.get("native_home_layout", "");
            if (v != null) {
                for (int i = 0; i < HOME_LAYOUT_NAMES.length; i++) {
                    if (HOME_LAYOUT_NAMES[i].equalsIgnoreCase(v.trim())) return i;
                }
                int n = Integer.parseInt(v.trim());
                if (n >= 0 && n < HOME_LAYOUT_NAMES.length) return n;
            }
        } catch (Throwable ignored) {}
        return HOME_POSTER_WALL;
    }

    static String homeLayoutName(int layout) {
        return layout >= 0 && layout < HOME_LAYOUT_NAMES.length
                ? HOME_LAYOUT_NAMES[layout] : HOME_LAYOUT_NAMES[0];
    }

    // ------------------------------------------------------------ 站源 action 条目
    // 照原版 A MobileActionHandler 分发：action 是 JSON 弹交互框（input/multiInput/
    // menu/select/msgbox/browser），是普通字符串调爬虫 action（type3 走
    // Spider.action，其余走 HTTP ac=action）；返回 JSON 的 toast/actionId 再分发
    // __keep__/__detail__/__self_search__/__refresh__/__copy__/下一层弹窗。
    // 原生无二维码库：qrcode 字段以文本呈现可复制，initAction 轮询照常跑，
    // 扫码登录完成仍能被轮询结果推进。旋转验证码（captcha）只提交字段不做手势。

    private static final java.util.Set<String> ACTION_APIS = new java.util.HashSet<>(
            java.util.Arrays.asList("csp_Introduce", "csp_Config", "csp_Push"));

    static boolean isActionItem(com.github.tvbox.osc.bean.Movie.Video v, String sourceKey) {
        if (v == null) return false;
        if (!TextUtils.isEmpty(v.action) || "action".equals(v.tag)) return true;
        try {
            com.github.tvbox.osc.bean.SourceBean bean =
                    com.github.tvbox.osc.api.ApiConfig.get().getSource(sourceKey);
            return bean != null && ACTION_APIS.contains(bean.getApi());
        } catch (Throwable e) { return false; }
    }

    /** 执行 action 条目。onRefresh 供 __refresh__ 回调（可为 null）；returnFocus 弹窗关后回焦。 */
    static void handleAction(Activity act, com.github.tvbox.osc.bean.Movie.Video v,
                             String sourceKey, Runnable onRefresh, View returnFocus) {
        if (act == null || v == null) return;
        String action = !TextUtils.isEmpty(v.action) ? v.action : v.id;
        if (TextUtils.isEmpty(action)) return;
        JSONObject config = parseJsonObject(action);
        if (config != null) {
            presentAction(act, config, sourceKey, onRefresh, returnFocus);
            return;
        }
        submitAction(act, action, null, sourceKey, onRefresh, returnFocus, v.id);
    }

    private static JSONObject parseJsonObject(String s) {
        if (s == null) return null;
        try {
            JSONObject o = new JSONObject(s.trim());
            return o;
        } catch (Throwable e) { return null; }
    }

    private static void toast(Activity act, String msg) {
        if (msg == null || msg.trim().isEmpty()) return;
        act.runOnUiThread(() -> Toast.makeText(act, msg, Toast.LENGTH_SHORT).show());
    }

    private static void submitAction(Activity act, String action, String value,
                                     String sourceKey, Runnable onRefresh, View returnFocus,
                                     String fallbackDetailId) {
        if (TextUtils.isEmpty(action)) return;
        // 进按源分队与同源详情/播放串行，不再裸线程直调爬虫
        com.github.tvbox.osc.bean.SourceBean actionBean =
                com.github.tvbox.osc.api.ApiConfig.get().getSource(sourceKey);
        com.github.tvbox.osc.viewmodel.SourceViewModel.submitSpiderTask(actionBean, () -> {
            String result;
            try {
                result = callAction(sourceKey, action, value);
            } catch (Throwable e) {
                toast(act, "调用失败：" + (e.getMessage() == null ? "" : e.getMessage()));
                return;
            }
            boolean empty = result == null || result.trim().isEmpty()
                    || (parseJsonObject(result) != null && parseJsonObject(result).length() == 0);
            if (empty && !TextUtils.isEmpty(fallbackDetailId) && isActionSource(sourceKey)) {
                // 照 A：动作源空回包时补调 detailContent 触发源内逻辑
                try {
                    com.github.tvbox.osc.bean.SourceBean bean =
                            com.github.tvbox.osc.api.ApiConfig.get().getSource(sourceKey);
                    if (bean != null) com.github.tvbox.osc.api.ApiConfig.get().getCSP(bean)
                            .detailContent(java.util.Collections.singletonList(fallbackDetailId));
                } catch (Throwable ignored) {}
                return;
            }
            act.runOnUiThread(() -> handleActionResult(act, result, sourceKey, onRefresh, returnFocus));
        });
    }

    private static boolean isActionSource(String sourceKey) {
        try {
            com.github.tvbox.osc.bean.SourceBean bean =
                    com.github.tvbox.osc.api.ApiConfig.get().getSource(sourceKey);
            return bean != null && ACTION_APIS.contains(bean.getApi());
        } catch (Throwable e) { return false; }
    }

    private static String callAction(String sourceKey, String action, String value) throws Exception {
        com.github.tvbox.osc.bean.SourceBean source =
                com.github.tvbox.osc.api.ApiConfig.get().getSource(sourceKey);
        if (source == null) return "";
        if (source.getType() == 3
                || com.github.tvbox.osc.api.ApiConfig.isNodeJsSource(source)) {
            // 照 A：type3/Node 源只传 action 字符串（value 不下传，A 同此行为）
            com.github.catvod.crawler.Spider spider =
                    com.github.tvbox.osc.api.ApiConfig.get().getCSP(source);
            String r = spider == null ? null : spider.action(action);
            return r == null ? "" : r;
        }
        android.net.Uri.Builder b = android.net.Uri.parse(source.getApi()).buildUpon()
                .appendQueryParameter("ac", "action")
                .appendQueryParameter("action", action);
        if (!TextUtils.isEmpty(value)) b.appendQueryParameter("value", value);
        if (!TextUtils.isEmpty(source.getExt())) b.appendQueryParameter("extend", source.getExt());
        String r = com.github.catvod.net.OkHttp.string(b.build().toString());
        return r == null ? "" : r;
    }

    private static void handleActionResult(Activity act, String result, String sourceKey,
                                           Runnable onRefresh, View returnFocus) {
        if (result == null || result.trim().isEmpty()) return;
        JSONObject json = parseJsonObject(result);
        if (json == null) { toast(act, result); return; }
        String toastText = json.optString("toast", "");
        if (!toastText.isEmpty()) toast(act, toastText);
        JSONObject actionMap = null;
        Object data = json.opt("action");
        if (data instanceof JSONObject) actionMap = (JSONObject) data;
        else if (data instanceof String) actionMap = parseJsonObject((String) data);
        else if (json.has("type") || json.has("actionId")) actionMap = json;
        if (actionMap == null) return;
        String actionId = actionMap.optString("actionId", "");
        switch (actionId) {
            case "__keep__": {
                String msg = actionMap.optString("msg", "");
                if (!msg.isEmpty()) {
                    JSONObject cfg = new JSONObject();
                    try {
                        cfg.put("type", "input").put("title", "消息")
                                .put("msg", msg).put("button", 1);
                    } catch (Throwable ignored) {}
                    presentAction(act, cfg, sourceKey, onRefresh, returnFocus);
                }
                break;
            }
            case "__detail__": {
                String ids = actionMap.optString("ids", "");
                if (!ids.isEmpty()) {
                    String skey = actionMap.optString("skey", "");
                    Intent it = detailIntent(act,
                            skey.isEmpty() ? sourceKey : skey, ids,
                            actionMap.optString("name", ""), actionMap.optString("pic", ""));
                    act.startActivity(it);
                }
                break;
            }
            case "__self_search__": {
                String keyword = actionMap.optString("tid", "");
                if (!keyword.isEmpty()) {
                    String skey = actionMap.optString("skey", "");
                    Intent it = new Intent(act, SearchActivity.class);
                    it.putExtra("keyword", keyword);
                    // skey 非空即限定单源搜（照 A restrictSourceKey）
                    if (!skey.isEmpty()) it.putExtra("sourceKey", skey);
                    act.startActivity(it);
                }
                break;
            }
            case "__refresh__":
                if (onRefresh != null) onRefresh.run();
                break;
            case "__copy__":
                copyText(act, actionMap.optString("text", ""));
                break;
            default:
                if (actionMap.has("type")) {
                    presentAction(act, actionMap, sourceKey, onRefresh, returnFocus);
                }
                break;
        }
    }

    private static void copyText(Activity act, String text) {
        if (TextUtils.isEmpty(text)) return;
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    act.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(
                    android.content.ClipData.newPlainText("", text));
            toast(act, "已复制");
        } catch (Throwable ignored) {}
    }

    private static void presentAction(Activity act, JSONObject config, String sourceKey,
                                      Runnable onRefresh, View returnFocus) {
        String type = config.optString("type", "input");
        if (type.isEmpty()) type = "input";
        if ("browser".equals(type)) {
            String url = config.optString("url", "");
            if (url.isEmpty()) { toast(act, "URL 为空"); return; }
            try {
                act.startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)));
            } catch (Throwable e) {
                copyText(act, url);
                toast(act, "没有可打开链接的应用，地址已复制");
            }
            return;
        }
        final String fType = type;
        AlertDialog.Builder builder = new AlertDialog.Builder(act);
        String title = config.optString("title", "");
        builder.setTitle(title.isEmpty() ? "输入" : title);
        android.widget.LinearLayout box = new android.widget.LinearLayout(act);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = dp(act, 20);
        box.setPadding(pad, dp(act, 8), pad, 0);
        String msg = config.optString("msg", "");
        if ("msgbox".equals(fType) && msg.isEmpty()) {
            msg = config.optString("htmlMsg", "").replaceAll("<[^>]*>", "");
        }
        if (!msg.isEmpty()) {
            TextView tv = text(act, msg, 14, MUTED);
            box.addView(tv);
        }
        String imageUrl = config.optString("imageUrl", "");
        if (!imageUrl.isEmpty()) {
            android.widget.ImageView img = new android.widget.ImageView(act);
            img.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            int h = Math.max(120, Math.min(300, config.optInt("imageHeight", 200)));
            android.widget.LinearLayout.LayoutParams ilp =
                    new android.widget.LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, dp(act, h));
            ilp.topMargin = dp(act, 10);
            box.addView(img, ilp);
            Object model = picModel(imageUrl);
            if (model != null) com.bumptech.glide.Glide.with(act).load(model).into(img);
        }
        String qrcode = config.optString("qrcode", "");
        if (!qrcode.isEmpty()) {
            TextView tv = text(act, "二维码内容（长按复制）：" + qrcode, 13, TEXT);
            tv.setTextIsSelectable(true);
            android.widget.LinearLayout.LayoutParams qlp =
                    new android.widget.LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            qlp.topMargin = dp(act, 10);
            box.addView(tv, qlp);
        }
        final java.util.List<android.widget.EditText> edits = new ArrayList<>();
        final java.util.List<String> editIds = new ArrayList<>();
        final java.util.List<String> menuActions = new ArrayList<>();
        final java.util.List<String> selectActions = new ArrayList<>();
        final boolean[] selectChecked;
        if ("menu".equals(fType)) {
            org.json.JSONArray options = config.optJSONArray("option");
            java.util.List<String> names = new ArrayList<>();
            if (options != null) {
                for (int i = 0; i < options.length(); i++) {
                    Object o = options.opt(i);
                    if (o instanceof JSONObject) {
                        names.add(((JSONObject) o).optString("name", ""));
                        menuActions.add(((JSONObject) o).optString("action", ""));
                    } else if (o != null) {
                        String t = String.valueOf(o);
                        int dollar = t.indexOf('$');
                        if (dollar >= 0) {
                            names.add(t.substring(0, dollar));
                            menuActions.add(t.substring(dollar + 1));
                        } else { names.add(t); menuActions.add(t); }
                    }
                }
            }
            builder.setItems(names.toArray(new CharSequence[0]), (d, which) -> {
                if (which >= 0 && which < menuActions.size()
                        && !menuActions.get(which).isEmpty()) {
                    submitAction(act, menuActions.get(which), null,
                            sourceKey, onRefresh, returnFocus, null);
                }
            });
            selectChecked = new boolean[0];
        } else if ("select".equals(fType)) {
            org.json.JSONArray options = config.optJSONArray("option");
            java.util.List<String> names = new ArrayList<>();
            java.util.List<Boolean> checked = new ArrayList<>();
            if (options != null) {
                for (int i = 0; i < options.length(); i++) {
                    Object o = options.opt(i);
                    if (o instanceof JSONObject) {
                        names.add(((JSONObject) o).optString("name", ""));
                        selectActions.add(((JSONObject) o).optString("action", ""));
                        checked.add(((JSONObject) o).optBoolean("selected", false));
                    } else if (o != null) {
                        String t = String.valueOf(o);
                        int dollar = t.indexOf('$');
                        if (dollar >= 0) {
                            names.add(t.substring(0, dollar));
                            selectActions.add(t.substring(dollar + 1));
                        } else { names.add(t); selectActions.add(t); }
                        checked.add(false);
                    }
                }
            }
            selectChecked = new boolean[checked.size()];
            for (int i = 0; i < checked.size(); i++) selectChecked[i] = checked.get(i);
            builder.setMultiChoiceItems(names.toArray(new CharSequence[0]), selectChecked,
                    (d, which, isChecked) -> selectChecked[which] = isChecked);
            builder.setPositiveButton("确定", (d, which) -> {
                String actionId = config.optString("actionId", "");
                if (actionId.isEmpty()) return;
                org.json.JSONArray selected = new org.json.JSONArray();
                for (int i = 0; i < selectActions.size(); i++) {
                    if (i < selectChecked.length && selectChecked[i]
                            && !selectActions.get(i).isEmpty()) {
                        selected.put(selectActions.get(i));
                    }
                }
                JSONObject value = new JSONObject();
                try { value.put("selected", selected); } catch (Throwable ignored) {}
                submitAction(act, actionId, value.toString(),
                        sourceKey, onRefresh, returnFocus, null);
            });
        } else if ("multiInput".equals(fType) || "multiInputX".equals(fType)) {
            selectChecked = new boolean[0];
            org.json.JSONArray inputs = config.optJSONArray("input");
            if (inputs != null) {
                for (int i = 0; i < inputs.length(); i++) {
                    JSONObject in = inputs.optJSONObject(i);
                    if (in == null) continue;
                    String id = in.optString("id", "");
                    android.widget.EditText et = new android.widget.EditText(act);
                    et.setHint(in.optString("tip", in.optString("name", "请输入")));
                    et.setText(in.optString("value", ""));
                    et.setSingleLine(true);
                    box.addView(et);
                    edits.add(et);
                    editIds.add(id);
                }
            }
            builder.setPositiveButton("确定", (d, which) -> {
                String actionId = config.optString("actionId", "");
                if (actionId.isEmpty()) return;
                JSONObject value = new JSONObject();
                for (int i = 0; i < edits.size(); i++) {
                    try {
                        value.put(editIds.get(i), edits.get(i).getText().toString());
                    } catch (Throwable ignored) {}
                }
                submitAction(act, actionId, value.toString(),
                        sourceKey, onRefresh, returnFocus, null);
            });
        } else if ("msgbox".equals(fType)) {
            selectChecked = new boolean[0];
            builder.setPositiveButton("确定", (d, which) -> {
                String actionId = config.optString("actionId", "");
                if (!actionId.isEmpty()) {
                    submitAction(act, actionId, null, sourceKey, onRefresh, returnFocus, null);
                }
            });
        } else {
            // input（默认）：button=1 只展示消息不输入；3 带复制，4 带清空
            selectChecked = new boolean[0];
            int button = config.optInt("button", 2);
            if (button != 1) {
                android.widget.EditText et = new android.widget.EditText(act);
                String tip = config.optString("tip", "");
                et.setHint(tip.isEmpty() ? "请输入" : tip);
                et.setText(config.optString("value", ""));
                boolean longText = "long_text".equals(config.optString("msgType", ""));
                et.setSingleLine(!longText);
                if (longText) et.setMaxLines(5);
                box.addView(et);
                edits.add(et);
                editIds.add(config.optString("id", "value"));
                if (button == 3) {
                    builder.setNeutralButton("复制",
                            (d, which) -> copyText(act, et.getText().toString()));
                } else if (button == 4) {
                    builder.setNeutralButton("清空", (d, which) -> et.setText(""));
                }
                builder.setPositiveButton("确定", (d, which) -> {
                    String actionId = config.optString("actionId", "");
                    if (actionId.isEmpty()) return;
                    JSONObject value = new JSONObject();
                    String id = editIds.get(0);
                    try {
                        value.put(id.isEmpty() ? "value" : id, et.getText().toString());
                    } catch (Throwable ignored) {}
                    submitAction(act, actionId, value.toString(),
                            sourceKey, onRefresh, returnFocus, null);
                });
            }
        }
        if (box.getChildCount() > 0 && !"menu".equals(fType) && !"select".equals(fType)) {
            android.widget.ScrollView scroll = new android.widget.ScrollView(act);
            scroll.addView(box);
            builder.setView(scroll);
        }
        builder.setNegativeButton("取消", (d, which) -> {
            String cancel = config.optString("cancelAction", "");
            if (!cancel.isEmpty()) {
                new Thread(() -> {
                    try { callAction(sourceKey, cancel, config.optString("cancelValue", "")); }
                    catch (Throwable ignored) {}
                }, "vod-action-cancel").start();
            }
        });
        AlertDialog dialog = builder.create();
        dialog.setOnDismissListener(d -> {
            if (returnFocus != null) returnFocus.post(returnFocus::requestFocus);
        });
        dialog.show();
        // 扫码/登录类：打开即跑 initAction，结果回来替换当前弹窗（照 A startPolling）
        String initAction = config.optString("initAction", "");
        if (!initAction.isEmpty()) {
            new Thread(() -> {
                String result;
                try {
                    result = callAction(sourceKey, initAction,
                            config.optString("initValue", ""));
                } catch (Throwable e) {
                    toast(act, "轮询失败：" + (e.getMessage() == null ? "" : e.getMessage()));
                    return;
                }
                act.runOnUiThread(() -> {
                    if (!dialog.isShowing()) return;
                    dialog.dismiss();
                    handleActionResult(act, result, sourceKey, onRefresh, returnFocus);
                });
            }, "vod-action-poll").start();
        }
    }

    static TextView text(Context c, String t, float sp, int color) {
        TextView tv = new TextView(c);
        tv.setText(t);
        tv.setTextSize(sp(c, sp));
        tv.setTextColor(color);
        tv.setGravity(Gravity.CENTER_VERTICAL);
        return tv;
    }
}
