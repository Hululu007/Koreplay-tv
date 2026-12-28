package com.feiplay.nativeui;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.Executors;

/**
 * 追剧推荐整页，照原版 A RecommendScreen 全量搬原生 View：
 * 横幅双卡（TV 不自动轮播，照 A 流畅版）随纵向列表一起滚走；
 * 主货架（今日剧集精选/热门电影/国产热播/热播综艺/人气动漫/国漫热番）
 * 与影业厂牌/国产剧场/流媒体厂牌/口碑典藏按 A 顺序穿插；
 * 卡型照 A：16:9 logo 宽幕卡、2:3 纯海报卡、16:9 剧照卡、3 海报扇形片单卡、
 * 厂牌卡；分区头「全部 ›」进二级页（左栏+海报墙/宽幕画廊，分页 24）。
 * 点条目照 A 先进 TMDB 详情页（TmdbDetailActivity，豆瓣条目同页豆瓣资料填充），
 * 详情页「搜索播放」再走绑定站源搜片名/未绑定多站源搜。
 * 无模糊无阴影无动画，焦点原生白框只圈图。
 */
public class RecommendActivity extends TvActivity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(4);

    private static final int ROW_HERO = 0, ROW_SHELF = 1, ROW_COMPANIES = 2,
            ROW_THEATER = 3, ROW_STUDIOS = 4, ROW_COLLECTOR = 5,
            ROW_ERROR = 6, ROW_HINT = 7;

    private static class Row {
        int type;
        RecommendData.Shelf shelf;
        List<RecommendData.Item> items; // null=加载中
        List<RecommendData.Entry> entries;
        Map<String, List<RecommendData.Item>> deckItems = new HashMap<>();
        Map<String, String> backdrops = new HashMap<>();
        List<RecommendData.Shelf> deckShelves;
        Row(int type) { this.type = type; }
    }

    private Button backBtn, refreshBtn;
    private RecyclerView list;
    private RowAdapter adapter;
    private final List<Row> rows = new ArrayList<>();
    private int generation = 0;
    private boolean heroFocusedOnce = false;
    // 本轮加载的全部后台任务：刷新/退出时取消，旧任务不再占线程池堵新一轮
    private final List<Future<?>> loadFutures = new ArrayList<>();
    private String boundKey = "", boundName = "";

    // 二级页
    private FrameLayout shelfOverlay;
    private RecommendData.Shelf openShelf;
    private final List<RecommendData.Item> shelfItems = new ArrayList<>();
    private GridAdapter gridAdapter;
    private RecyclerView shelfGrid;
    private TextView shelfCountTv, shelfMoreBtn;
    private int shelfPage = 0;
    private boolean shelfLoading = false, shelfHasMore = true, shelfError = false;
    // 二级页代次：关/重开同一货架时旧页结果不许串进来（旧版只比 shelf 对象，
    // 同一对象重开身份相同，旧结果会改新页的 page/loading 状态）
    private int shelfGeneration = 0;
    private int returnRow = -1, returnPos = 0;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        boundKey = Prefs.str("recommendBoundSourceKey", "");
        boundName = Prefs.str("recommendBoundSourceName", "");
        buildUi();
        backBtn.requestFocus();
        loadAll(false);
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.TOP | Gravity.START);
        int pad = Ui.dp(this, 28);
        col.setPadding(pad, Ui.dp(this, 10), pad, 0);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(Ui.wordmark(this));
        TextView title = Ui.text(this, "追剧推荐", 24, Ui.TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = Ui.dp(this, 18);
        header.addView(title, tlp);
        View spacer = new View(this);
        header.addView(spacer, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        refreshBtn = Ui.capsule(this, "刷新");
        refreshBtn.setOnClickListener(v -> loadAll(true));
        header.addView(refreshBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 38)));
        backBtn = Ui.capsule(this, "返回");
        backBtn.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 38));
        blp.leftMargin = Ui.dp(this, 12);
        header.addView(backBtn, blp);
        col.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 48)));

        list = new RecyclerView(this);
        list.setLayoutManager(new LinearLayoutManager(this));
        Ui.tune(list);
        adapter = new RowAdapter();
        list.setAdapter(adapter);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        llp.topMargin = Ui.dp(this, 10);
        col.addView(list, llp);
        root.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        shelfOverlay = new FrameLayout(this);
        shelfOverlay.setBackgroundColor(Ui.BG);
        shelfOverlay.setVisibility(View.GONE);
        root.addView(shelfOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
    }

    // ---------- 数据加载（照 A ViewModel 顺序与批量） ----------
    private void loadAll(boolean force) {
        final int gen = ++generation;
        // 取消上一轮还没跑完的任务（排队中的直接丢，运行中的靠 gen 丢结果）
        synchronized (loadFutures) {
            for (Future<?> f : loadFutures) f.cancel(true);
            loadFutures.clear();
        }
        if (force) RecommendData.clearMatchCache();
        heroFocusedOnce = false;
        rows.clear();
        if (!Prefs.bool("recommendCalendarEnabled", false)) {
            Row r = new Row(ROW_ERROR);
            r.shelf = null;
            rows.add(r);
            adapter.notifyDataSetChanged();
            return;
        }
        RecommendData.Shelf hero = RecommendData.hero();
        List<RecommendData.Shelf> mods = RecommendData.mainModules();
        List<RecommendData.Shelf> decks = RecommendData.collectorDecks();
        List<RecommendData.Shelf> theaters = RecommendData.theaterDecks();
        List<RecommendData.Entry> companies = RecommendData.companies();
        List<RecommendData.Entry> studios = RecommendData.studios();

        Row heroRow = new Row(ROW_HERO);
        heroRow.shelf = hero;
        rows.add(heroRow);
        List<Row> shelfRows = new ArrayList<>();
        for (int i = 0; i < mods.size(); i++) {
            Row r = new Row(ROW_SHELF);
            r.shelf = mods.get(i);
            rows.add(r);
            shelfRows.add(r);
            if (i == 1 && !companies.isEmpty()) {
                Row c = new Row(ROW_COMPANIES);
                c.entries = companies;
                rows.add(c);
            }
            if (i == 2 && !theaters.isEmpty()) {
                Row t = new Row(ROW_THEATER);
                t.entries = null;
                t.shelf = null;
                t.deckShelves = theaters;
                rows.add(t);
            }
            if (i == 3 && !studios.isEmpty()) {
                Row s = new Row(ROW_STUDIOS);
                s.entries = studios;
                rows.add(s);
            }
            if (i == 4 && !decks.isEmpty()) {
                Row d = new Row(ROW_COLLECTOR);
                d.deckShelves = decks;
                rows.add(d);
            }
        }
        if (mods.size() <= 4 && !decks.isEmpty()) {
            Row d = new Row(ROW_COLLECTOR);
            d.deckShelves = decks;
            rows.add(d);
        }
        if (!RecommendData.tmdbReady()) rows.add(new Row(ROW_HINT));
        adapter.notifyDataSetChanged();

        // 并行加载：旧版单任务串行 hero→货架→片单→厂牌背图，一处慢全页等。
        // 现在各行独立任务进 4 线程池，谁先回来谁先上屏；货架过滤 hero
        // 重复时等 hero 任务完成（加载本身已并行，不串行等网络）。
        List<Row> deckRows = new ArrayList<>();
        List<Row> entryRows = new ArrayList<>();
        for (Row r : rows) {
            if (r.deckShelves != null) deckRows.add(r);
            if (r.entries != null) entryRows.add(r);
        }
        int taskCount = 1 + shelfRows.size();
        for (Row r : deckRows) taskCount += r.deckShelves.size();
        for (Row r : entryRows) taskCount += r.entries.size();
        final AtomicInteger ok = new AtomicInteger(0);
        final AtomicInteger remaining = new AtomicInteger(taskCount);
        final java.util.concurrent.CountDownLatch heroDone =
                new java.util.concurrent.CountDownLatch(1);
        final Set<String> heroKeys = java.util.Collections.synchronizedSet(new HashSet<>());

        submitLoad(gen, () -> {
            try {
                RecommendData.Page heroPage = RecommendData.load(hero, 0, 10, true);
                List<RecommendData.Item> heroItems = new ArrayList<>();
                if (heroPage != null) {
                    List<RecommendData.Item> clean = new ArrayList<>(), rest = new ArrayList<>();
                    for (RecommendData.Item it : heroPage.items)
                        (!it.backdrop.isEmpty() ? clean : rest).add(it);
                    clean.addAll(rest);
                    Set<String> seen = new HashSet<>();
                    for (RecommendData.Item it : clean)
                        if (seen.add(it.id)) heroItems.add(it);
                    int count = Math.min(heroItems.size(), 10);
                    count -= count % 2;
                    heroItems = new ArrayList<>(heroItems.subList(0, count));
                }
                final List<RecommendData.Item> finalHero = heroItems;
                for (RecommendData.Item it : finalHero) {
                    heroKeys.add(it.id);
                    heroKeys.add(it.title + "|" + it.year);
                }
                if (!finalHero.isEmpty()) ok.incrementAndGet();
                main.post(() -> {
                    if (gen != generation || isFinishing() || isDestroyed()) return;
                    heroRow.items = finalHero;
                    notifyRow(heroRow);
                    // hero 不抢焦：只有焦点还停在初始「返回」时才落第一张；
                    // 用户已移到刷新/其他卡时绝不拽走（刷新后同理）。
                    if (!finalHero.isEmpty() && !heroFocusedOnce
                            && getCurrentFocus() == backBtn) {
                        heroFocusedOnce = true;
                        list.post(() -> {
                            if (gen == generation && getCurrentFocus() == backBtn)
                                focusRowCard(0, 0);
                        });
                    }
                });
            } finally {
                heroDone.countDown();
                finishLoadTask(gen, heroRow, ok, remaining);
            }
        });

        for (Row r : shelfRows) {
            submitLoad(gen, () -> {
                try {
                    boolean needLogo = r.shelf.style == RecommendData.STYLE_LOGO;
                    RecommendData.Page p = RecommendData.load(r.shelf, 0, 14, needLogo);
                    if (p == null) {
                        main.post(() -> {
                            if (gen != generation || isFinishing() || isDestroyed()) return;
                            r.items = new ArrayList<>();
                            notifyRow(r);
                        });
                        return;
                    }
                    ok.incrementAndGet();
                    try { heroDone.await(10, java.util.concurrent.TimeUnit.SECONDS); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                    List<RecommendData.Item> filtered = new ArrayList<>();
                    for (RecommendData.Item it : p.items)
                        if (!heroKeys.contains(it.id)
                                && !heroKeys.contains(it.title + "|" + it.year))
                            filtered.add(it);
                    final List<RecommendData.Item> items =
                            filtered.isEmpty() ? p.items : filtered;
                    main.post(() -> {
                        if (gen != generation || isFinishing() || isDestroyed()) return;
                        r.items = items;
                        notifyRow(r);
                    });
                } finally {
                    finishLoadTask(gen, heroRow, ok, remaining);
                }
            });
        }
        for (Row r : deckRows) {
            for (RecommendData.Shelf sh : r.deckShelves) {
                submitLoad(gen, () -> {
                    try {
                        RecommendData.Page p = RecommendData.load(sh, 0, 5, false);
                        if (p != null) {
                            ok.incrementAndGet();
                            main.post(() -> {
                                if (gen != generation || isFinishing() || isDestroyed()) return;
                                r.deckItems.put(sh.key, p.items);
                                notifyRow(r);
                            });
                        }
                    } finally {
                        finishLoadTask(gen, heroRow, ok, remaining);
                    }
                });
            }
        }
        for (Row r : entryRows) {
            for (RecommendData.Entry e : r.entries) {
                submitLoad(gen, () -> {
                    try {
                        String art = RecommendData.entryBackdrop(e);
                        if (!art.isEmpty()) main.post(() -> {
                            if (gen != generation || isFinishing() || isDestroyed()) return;
                            r.backdrops.put(e.key, art);
                            notifyRow(r);
                        });
                    } finally {
                        finishLoadTask(gen, heroRow, ok, remaining);
                    }
                });
            }
        }
    }

    private void submitLoad(int gen, Runnable task) {
        Future<?> f = io.submit(() -> {
            if (gen != generation) return; // 排队期间已被新一轮顶掉
            task.run();
        });
        synchronized (loadFutures) { loadFutures.add(f); }
    }

    private void finishLoadTask(int gen, Row heroRow,
                                AtomicInteger ok, AtomicInteger remaining) {
        if (remaining.decrementAndGet() != 0 || ok.get() != 0) return;
        main.post(() -> {
            if (gen != generation || isFinishing() || isDestroyed()) return;
            if (heroRow.items == null) {
                heroRow.items = new ArrayList<>();
                notifyRow(heroRow);
            }
        });
    }

    @Override
    protected void onDestroy() {
        generation++;
        shelfGeneration++;
        synchronized (loadFutures) {
            for (Future<?> f : loadFutures) f.cancel(true);
            loadFutures.clear();
        }
        io.shutdownNow();
        super.onDestroy();
    }

    private void notifyRow(Row r) {
        int i = rows.indexOf(r);
        if (i >= 0) adapter.notifyItemChanged(i);
    }

    /** 照 A 点条目先进 TMDB 详情（豆瓣未匹配同页豆瓣资料填充），种子数据即时首屏；
     *  详情页「搜索播放」接原链：绑定站源搜片名，未绑定多站源搜。 */
    private void openItem(RecommendData.Item it) {
        Intent detail = new Intent(this, TmdbDetailActivity.class);
        detail.putExtra("tmdbId", it.tmdbId);
        detail.putExtra("isMovie", it.isMovie());
        detail.putExtra("title", it.title);
        detail.putExtra("year", it.year);
        detail.putExtra("poster", it.poster);
        detail.putExtra("backdrop", it.backdrop);
        detail.putExtra("logo", it.logo);
        detail.putExtra("genre", it.genre);
        detail.putExtra("desc", it.desc);
        detail.putExtra("sub", it.sub);
        detail.putExtra("episodes", it.episodes);
        detail.putExtra("doubanId", it.doubanId);
        detail.putExtra("rating", it.rating);
        detail.putExtra("doubanRating", it.doubanRating);
        startActivity(detail);
    }

    // ---------- 卡片构建 ----------
    private GradientDrawable roundBg(int fill, int stroke, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(Ui.dp(this, radiusDp));
        if (stroke != 0) d.setStroke(Ui.dp(this, 1), stroke);
        return d;
    }

    private FrameLayout imageBox(int wDp, int hDp, String url, float radiusDp) {
        FrameLayout box = new FrameLayout(this);
        box.setDuplicateParentStateEnabled(true);
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        img.setBackground(roundBg(Ui.PANEL, 0, radiusDp));
        box.addView(img, new FrameLayout.LayoutParams(
                Ui.dp(this, wDp), Ui.dp(this, hDp)));
        // TMDB 图走直连（Glide/catvod 打图床真机全灭，推荐页
        // 横图海报蓝块即此）；非 TMDB 才走 Glide。
        if (url != null && url.contains("/t/p/")) {
            Ui.loadDirectImage(this, img, url,
                    Ui.dp(this, wDp), Ui.dp(this, hDp), null);
        } else {
            Object model = Ui.picModel(url);
            if (model != null) {
                Glide.with(this).load(model)
                        .override(Ui.dp(this, wDp), Ui.dp(this, hDp))
                        .placeholder(new android.graphics.drawable.ColorDrawable(Ui.PANEL))
                        .error(new android.graphics.drawable.ColorDrawable(Ui.PANEL))
                        .dontAnimate().centerCrop().into(img);
            }
        }
        View ring = new View(this);
        ring.setBackground(Ui.posterFrame(this));
        ring.setDuplicateParentStateEnabled(true);
        box.addView(ring, new FrameLayout.LayoutParams(
                Ui.dp(this, wDp), Ui.dp(this, hDp)));
        return box;
    }

    private LinearLayout cardRoot(int wDp) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setFocusable(true);
        card.setFocusableInTouchMode(true);
        card.setElevation(0);
        RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                Ui.dp(this, wDp), ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = Ui.dp(this, 12);
        card.setLayoutParams(lp);
        return card;
    }

    private TextView oneLine(String t, float sp, int color, boolean bold) {
        TextView tv = Ui.text(this, t == null ? "" : t, sp, color);
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setIncludeFontPadding(false);
        return tv;
    }

    private String scoreText(RecommendData.Item it, boolean doubanPrefix) {
        double s = it.doubanRating > 0 ? it.doubanRating : it.rating;
        if (s <= 0) return "";
        if (doubanPrefix && it.doubanRating > 0)
            return "豆瓣 " + String.format(Locale.US, "%.1f", s);
        return "★ " + String.format(Locale.US, "%.1f", s);
    }

    private View heroCard(RecommendData.Item it, int rowIdx, int pos) {
        int screenW = 1280;
        int w = (screenW - 56 - 14) / 2;
        int h = 286;
        LinearLayout card = cardRoot(w);
        FrameLayout box = imageBox(w, h, it.heroArt(), 20);
        // 底部压暗 + logo/标题 + 评分行（照 A LandscapeHeroTile）
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setBackgroundColor(Color.argb(150, 8, 10, 18));
        texts.setPadding(Ui.dp(this, 18), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 15));
        if (!it.logo.isEmpty()) {
            ImageView logo = new ImageView(this);
            logo.setScaleType(ImageView.ScaleType.FIT_START);
            Ui.loadDirectImage(this, logo, it.logo, Ui.dp(this, 320), Ui.dp(this, 38), null);
            texts.addView(logo, new LinearLayout.LayoutParams(
                    Ui.dp(this, 320), Ui.dp(this, 38)));
        } else {
            texts.addView(oneLine(it.title, 21, Color.WHITE, true));
        }
        List<String> parts = new ArrayList<>();
        String score = scoreText(it, true);
        if (!score.isEmpty()) parts.add(score);
        if (!it.year.isEmpty()) parts.add(it.year);
        if (!it.genre.isEmpty()) parts.add(it.genre);
        if (!parts.isEmpty()) {
            TextView meta = oneLine(String.join("  ·  ", parts), 12.5f,
                    Color.argb(230, 255, 255, 255), false);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mlp.topMargin = Ui.dp(this, 5);
            texts.addView(meta, mlp);
        }
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.BOTTOM;
        box.addView(texts, tlp);
        card.addView(box);
        card.setOnClickListener(v -> openItem(it));
        card.setTag(new int[]{rowIdx, pos});
        return card;
    }

    private View shelfCard(RecommendData.Shelf shelf, RecommendData.Item it,
                           int rowIdx, int pos) {
        LinearLayout card;
        if (shelf.style == RecommendData.STYLE_POSTER) {
            card = cardRoot(144);
            card.addView(imageBox(144, 216, !it.poster.isEmpty() ? it.poster : it.backdrop, 13));
            TextView t = oneLine(it.title, 13, Ui.TEXT, true);
            LinearLayout.LayoutParams tlp = wrapLp(7);
            card.addView(t, tlp);
            List<String> parts = new ArrayList<>();
            if (!it.year.isEmpty()) parts.add(it.year);
            String s = scoreText(it, false);
            if (!s.isEmpty()) parts.add(s);
            card.addView(oneLine(parts.isEmpty() ? " " : String.join(" · ", parts),
                    11, Ui.MUTED, false), wrapLp(2));
        } else if (shelf.style == RecommendData.STYLE_STILL) {
            card = cardRoot(268);
            card.addView(imageBox(268, 151, it.heroArt(), 14));
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            TextView t = oneLine(it.title, 14, Ui.TEXT, true);
            line.addView(t, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            String s = scoreText(it, true);
            if (!s.isEmpty()) line.addView(oneLine(s, 11.5f,
                    it.doubanRating > 0 ? 0xFF3FD6B8 : 0xFFF5BD55, true));
            card.addView(line, wrapLp(8));
            String summary = !it.desc.isEmpty() ? it.desc : it.sub;
            card.addView(oneLine(summary.isEmpty() ? " " : summary, 11.5f,
                    Ui.MUTED, false), wrapLp(3));
        } else { // LOGO 宽幕卡 304×171
            card = cardRoot(304);
            FrameLayout box = imageBox(304, 171, it.heroArt(), 16);
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setBackgroundColor(Color.argb(140, 10, 11, 16));
            texts.setPadding(Ui.dp(this, 14), Ui.dp(this, 6), Ui.dp(this, 14), Ui.dp(this, 12));
            if (!it.logo.isEmpty()) {
                ImageView logo = new ImageView(this);
                logo.setScaleType(ImageView.ScaleType.FIT_START);
                Ui.loadDirectImage(this, logo, it.logo, Ui.dp(this, 210), Ui.dp(this, 38), null);
                texts.addView(logo, new LinearLayout.LayoutParams(
                        Ui.dp(this, 210), Ui.dp(this, 38)));
            } else {
                texts.addView(oneLine(it.title, 16, Color.WHITE, true));
            }
            FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.gravity = Gravity.BOTTOM;
            box.addView(texts, tlp);
            card.addView(box);
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            TextView t = oneLine(it.title, 13.5f, Ui.TEXT, true);
            line.addView(t, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            List<String> parts = new ArrayList<>();
            if (!it.year.isEmpty()) parts.add(it.year);
            String s = scoreText(it, false);
            if (!s.isEmpty()) parts.add(s);
            if (!parts.isEmpty())
                line.addView(oneLine(String.join(" · ", parts), 11.5f, Ui.MUTED, false));
            card.addView(line, wrapLp(8));
        }
        card.setOnClickListener(v -> openItem(it));
        card.setTag(new int[]{rowIdx, pos});
        return card;
    }

    private LinearLayout.LayoutParams wrapLp(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, topDp);
        return lp;
    }

    private View deckCard(RecommendData.Shelf shelf, List<RecommendData.Item> items,
                          int rowIdx, int pos) {
        LinearLayout card = cardRoot(204);
        card.setBackground(roundBg(Ui.PANEL, shelf.accent, 20));
        card.setPadding(Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14));
        FrameLayout fan = new FrameLayout(this);
        fan.setDuplicateParentStateEnabled(true);
        List<RecommendData.Item> top3 = items == null ? new ArrayList<>()
                : items.subList(0, Math.min(3, items.size()));
        int[] order = {1, 2, 0};
        for (int idx : order) {
            if (idx >= top3.size()) continue;
            RecommendData.Item it = top3.get(idx);
            ImageView img = new ImageView(this);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            img.setBackground(roundBg(Ui.BG, 0, 10));
            String fanPic = !it.poster.isEmpty() ? it.poster : it.backdrop;
            if (fanPic.contains("/t/p/")) {
                Ui.loadDirectImage(this, img, fanPic,
                        Ui.dp(this, 72), Ui.dp(this, 104), null);
            } else {
                Object model = Ui.picModel(fanPic);
                if (model != null) Glide.with(this).load(model)
                        .override(Ui.dp(this, 72), Ui.dp(this, 104))
                        .dontAnimate().centerCrop().into(img);
            }
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    Ui.dp(this, 72), Ui.dp(this, 104));
            lp.gravity = Gravity.CENTER;
            if (idx == 1) { lp.leftMargin = -Ui.dp(this, 80); img.setRotation(-10f); img.setAlpha(0.85f); }
            if (idx == 2) { lp.leftMargin = Ui.dp(this, 80); img.setRotation(10f); img.setAlpha(0.85f); }
            fan.addView(img, lp);
        }
        View ring = new View(this);
        ring.setBackground(Ui.posterFrame(this));
        ring.setDuplicateParentStateEnabled(true);
        fan.addView(ring, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 114)));
        card.addView(fan, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 114)));
        card.addView(oneLine(shelf.title, 15.5f, Ui.TEXT, true), wrapLp(10));
        String leaderLine = shelf.subtitle;
        if (!top3.isEmpty()) {
            RecommendData.Item leader = top3.get(0);
            double s = leader.doubanRating > 0 ? leader.doubanRating : leader.rating;
            leaderLine = s > 0 ? leader.title + " · "
                    + String.format(Locale.US, "%.1f", s) + "分" : leader.title;
        }
        card.addView(oneLine(leaderLine, 11.5f, Ui.MUTED, false), wrapLp(3));
        card.setOnClickListener(v -> openShelf(shelf, rowIdx, pos));
        card.setTag(new int[]{rowIdx, pos});
        return card;
    }

    private View entryCard(RecommendData.Entry e, String backdrop, boolean company,
                           int rowIdx, int pos) {
        int w = company ? 184 : 156, h = company ? 102 : 84;
        FrameLayout card = new FrameLayout(this);
        card.setFocusable(true);
        card.setFocusableInTouchMode(true);
        card.setElevation(0);
        card.setBackground(roundBg(e.tint, e.accent, company ? 17 : 15));
        RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                Ui.dp(this, w), Ui.dp(this, h));
        lp.rightMargin = Ui.dp(this, 12);
        card.setLayoutParams(lp);
        if (!TextUtils.isEmpty(backdrop)) {
            ImageView img = new ImageView(this);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            img.setAlpha(company ? 0.56f : 0.30f);
            if (backdrop.contains("/t/p/")) {
                Ui.loadDirectImage(this, img, backdrop,
                        Ui.dp(this, w), Ui.dp(this, h), null);
            } else {
                Object model = Ui.picModel(backdrop);
                if (model != null) Glide.with(this).load(model)
                        .override(Ui.dp(this, w), Ui.dp(this, h))
                        .dontAnimate().centerCrop().into(img);
            }
            card.addView(img, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setGravity(Gravity.CENTER_VERTICAL);
        texts.setPadding(Ui.dp(this, company ? 22 : 14), 0, Ui.dp(this, 12), 0);
        if (company && !e.nativeTag.isEmpty())
            texts.addView(oneLine(e.nativeTag, 9, Color.argb(160, 255, 255, 255), true));
        texts.addView(oneLine(e.name, company ? 18 : 17, Color.WHITE, true));
        texts.addView(oneLine(e.subtitle, company ? 10.5f : 11,
                Color.argb(200, 255, 255, 255), false));
        card.addView(texts, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        View ring = new View(this);
        ring.setBackground(Ui.posterFrame(this));
        ring.setDuplicateParentStateEnabled(true);
        card.addView(ring, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        card.setOnClickListener(v -> openShelf(e.shelf, rowIdx, pos));
        card.setTag(new int[]{rowIdx, pos});
        return card;
    }

    // ---------- 纵向行适配器 ----------
    private class RowAdapter extends RecyclerView.Adapter<RowAdapter.Holder> {
        class Holder extends RecyclerView.ViewHolder {
            LinearLayout root;
            Row boundRow;
            String boundSig = "";
            Holder(LinearLayout r) { super(r); root = r; }
        }

        // 行内容签名：数据没变的行重绑直接跳过，不 removeAllViews 毁焦点/重建卡
        private String rowSig(Row row) {
            StringBuilder sb = new StringBuilder();
            sb.append(row.type).append('|');
            sb.append(row.items == null ? -1 : row.items.size()).append('|');
            if (row.items != null && !row.items.isEmpty())
                sb.append(row.items.get(0).id).append('|');
            sb.append(row.entries == null ? -1 : row.entries.size()).append('|');
            sb.append(row.backdrops.size()).append('|');
            if (row.deckShelves != null)
                for (RecommendData.Shelf sh : row.deckShelves) {
                    List<RecommendData.Item> d = row.deckItems.get(sh.key);
                    sb.append(sh.key).append(':').append(d == null ? -1 : d.size()).append(',');
                }
            return sb.toString();
        }

        @NonNull @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int vt) {
            LinearLayout root = new LinearLayout(RecommendActivity.this);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return new Holder(root);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int pos) {
            Row row = rows.get(pos);
            String sig = rowSig(row);
            if (h.boundRow == row && sig.equals(h.boundSig)
                    && h.root.getChildCount() > 0) return;
            // 整行重建前记下行内焦点位置，建完还原，焦点不被 removeAllViews 毁掉
            int focusPos = -1;
            View cur = getCurrentFocus();
            if (cur != null && cur.getTag() instanceof int[]
                    && isDescendant(h.root, cur)) {
                focusPos = ((int[]) cur.getTag())[1];
            }
            h.boundRow = row;
            h.boundSig = sig;
            h.root.removeAllViews();
            switch (row.type) {
                case ROW_HERO: bindHero(h.root, row, pos); break;
                case ROW_SHELF: bindShelf(h.root, row, pos); break;
                case ROW_COMPANIES:
                    bindEntries(h.root, row, pos, "影业与动画厂牌",
                            "电影 · 剧集 · 顶级动画制作社", true);
                    break;
                case ROW_STUDIOS:
                    bindEntries(h.root, row, pos, "流媒体厂牌",
                            "海外旗舰与国内五大平台热剧综艺", false);
                    break;
                case ROW_THEATER:
                    bindDecks(h.root, row, pos, "国产招牌剧场",
                            "迷雾 · 白夜 · X 剧场 · 恋恋 · 季风全收录");
                    break;
                case ROW_COLLECTOR:
                    bindDecks(h.root, row, pos, "口碑典藏片单",
                            "影史电影 · 动画神作 · 全球高分剧集");
                    break;
                case ROW_ERROR: {
                    TextView tv = Ui.text(RecommendActivity.this,
                            "追剧推荐未开启：去「设置 → 追剧推荐」打开「启用剧集推荐」。",
                            15, Ui.MUTED);
                    tv.setPadding(0, Ui.dp(RecommendActivity.this, 40), 0, 0);
                    h.root.addView(tv);
                    break;
                }
                case ROW_HINT: {
                    TextView tv = Ui.text(RecommendActivity.this,
                            "在「设置 → TMDB 配置」填入 Key 后，将自动解锁官方透明 Logo、无字高清剧照、完整海外流媒体与影业全集。",
                            12, Ui.MUTED);
                    tv.setBackground(roundBg(Ui.PANEL, 0, 14));
                    tv.setPadding(Ui.dp(RecommendActivity.this, 16),
                            Ui.dp(RecommendActivity.this, 12),
                            Ui.dp(RecommendActivity.this, 16),
                            Ui.dp(RecommendActivity.this, 12));
                    LinearLayout.LayoutParams lp = wrapLp(20);
                    lp.bottomMargin = Ui.dp(RecommendActivity.this, 24);
                    h.root.addView(tv, lp);
                    break;
                }
            }
            if (focusPos >= 0) {
                final int fp = focusPos;
                h.root.post(() -> {
                    View card = findCard(h.root, fp);
                    if (card != null && getCurrentFocus() == null) card.requestFocus();
                    else if (card != null && !isDescendant(list, getCurrentFocus())
                            && getCurrentFocus() != backBtn
                            && getCurrentFocus() != refreshBtn) card.requestFocus();
                });
            }
        }

        @Override public int getItemCount() { return rows.size(); }
    }

    private LinearLayout sectionHeader(String title, String subtitle,
                                       RecommendData.Shelf moreShelf,
                                       int rowIdx) {
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(oneLine(title, 19, Ui.TEXT, true));
        if (subtitle != null && !subtitle.isEmpty())
            texts.addView(oneLine(subtitle, 11.5f, Ui.MUTED, false));
        head.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (moreShelf != null) {
            Button more = Ui.capsule(this, "全部 ›");
            more.setOnClickListener(v -> openShelf(moreShelf, rowIdx, -1));
            more.setTag(new int[]{rowIdx, -1});
            head.addView(more, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 34)));
        }
        return head;
    }

    private RecyclerView horizontalRow(List<View> cards, int rowIdx) {
        RecyclerView rv = new RecyclerView(this);
        rv.setLayoutManager(new LinearLayoutManager(this,
                LinearLayoutManager.HORIZONTAL, false));
        Ui.tune(rv);
        rv.setRecycledViewPool(Ui.sharedRowPool());
        rv.setClipToPadding(false);
        rv.setTag(rowIdx);
        rv.setAdapter(new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            @NonNull @Override
            public RecyclerView.ViewHolder onCreateViewHolder(
                    @NonNull ViewGroup parent, int vt) {
                FrameLayout f = new FrameLayout(RecommendActivity.this);
                f.setLayoutParams(new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                return new RecyclerView.ViewHolder(f) {};
            }
            @Override
            public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int p) {
                FrameLayout f = (FrameLayout) holder.itemView;
                View card = cards.get(p);
                if (f.getChildCount() == 1 && f.getChildAt(0) == card) return;
                boolean hadFocus = card.hasFocus();
                f.removeAllViews();
                if (card.getParent() != null)
                    ((ViewGroup) card.getParent()).removeView(card);
                f.addView(card);
                if (hadFocus) card.post(card::requestFocus);
            }
            @Override public int getItemCount() { return cards.size(); }
        });
        return rv;
    }

    private List<View> placeholders(int w, int h, int n) {
        List<View> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            LinearLayout card = cardRoot(w);
            card.setFocusable(false);
            View box = new View(this);
            box.setBackground(roundBg(Ui.PANEL, 0, 14));
            card.addView(box, new LinearLayout.LayoutParams(
                    Ui.dp(this, w), Ui.dp(this, h)));
            out.add(card);
        }
        return out;
    }

    private void bindHero(LinearLayout root, Row row, int pos) {
        if (row.items == null) {
            root.addView(horizontalRow(placeholders(605, 286, 2), pos));
            return;
        }
        if (row.items.isEmpty()) {
            Button retry = Ui.capsule(this, "暂时无法连接豆瓣与 TMDB，请检查网络后重试 · 按确认键重试");
            retry.setOnClickListener(v -> loadAll(true));
            retry.setTag(new int[]{pos, 0});
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 44));
            lp.topMargin = Ui.dp(this, 24);
            lp.bottomMargin = Ui.dp(this, 24);
            root.addView(retry, lp);
            return;
        }
        List<View> cards = new ArrayList<>();
        for (int i = 0; i < row.items.size(); i++)
            cards.add(heroCard(row.items.get(i), pos, i));
        root.addView(horizontalRow(cards, pos));
        // 指示点（纯展示，照 A TV 不可聚焦）
        LinearLayout dots = new LinearLayout(this);
        dots.setOrientation(LinearLayout.HORIZONTAL);
        dots.setGravity(Gravity.CENTER);
        for (int i = 0; i < row.items.size(); i++) {
            View dot = new View(this);
            dot.setBackground(roundBg(i == 0 ? Color.WHITE
                    : Color.argb(60, 255, 255, 255), 0, 2));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    Ui.dp(this, i == 0 ? 18 : 5), Ui.dp(this, 4));
            dlp.leftMargin = Ui.dp(this, 3);
            dlp.rightMargin = Ui.dp(this, 3);
            dots.addView(dot, dlp);
        }
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = Ui.dp(this, 10);
        root.addView(dots, dlp);
    }

    private void bindShelf(LinearLayout root, Row row, int pos) {
        LinearLayout.LayoutParams hlp = wrapLp(24);
        root.addView(sectionHeader(row.shelf.title, null, row.shelf, pos), hlp);
        if (row.items == null) {
            int w = row.shelf.style == RecommendData.STYLE_POSTER ? 144
                    : row.shelf.style == RecommendData.STYLE_STILL ? 268 : 304;
            int h = row.shelf.style == RecommendData.STYLE_POSTER ? 216
                    : row.shelf.style == RecommendData.STYLE_STILL ? 151 : 171;
            root.addView(horizontalRow(placeholders(w, h, 4), pos), wrapLp(12));
            return;
        }
        if (row.items.isEmpty()) {
            root.addView(oneLine("暂无内容", 13, Ui.MUTED, false), wrapLp(12));
            return;
        }
        List<View> cards = new ArrayList<>();
        for (int i = 0; i < row.items.size(); i++)
            cards.add(shelfCard(row.shelf, row.items.get(i), pos, i));
        root.addView(horizontalRow(cards, pos), wrapLp(12));
    }

    private void bindEntries(LinearLayout root, Row row, int pos,
                             String title, String subtitle, boolean company) {
        root.addView(sectionHeader(title, subtitle, null, pos), wrapLp(26));
        List<View> cards = new ArrayList<>();
        for (int i = 0; i < row.entries.size(); i++) {
            RecommendData.Entry e = row.entries.get(i);
            cards.add(entryCard(e, row.backdrops.get(e.key), company, pos, i));
        }
        root.addView(horizontalRow(cards, pos), wrapLp(12));
    }

    private void bindDecks(LinearLayout root, Row row, int pos,
                           String title, String subtitle) {
        root.addView(sectionHeader(title, subtitle, null, pos), wrapLp(26));
        List<View> cards = new ArrayList<>();
        for (int i = 0; i < row.deckShelves.size(); i++) {
            RecommendData.Shelf s = row.deckShelves.get(i);
            cards.add(deckCard(s, row.deckItems.get(s.key), pos, i));
        }
        root.addView(horizontalRow(cards, pos), wrapLp(12));
    }

    // ---------- 二级页 ----------
    private void openShelf(RecommendData.Shelf shelf, int rowIdx, int pos) {
        shelfGeneration++;
        openShelf = shelf;
        returnRow = rowIdx;
        returnPos = Math.max(0, pos);
        shelfItems.clear();
        shelfPage = 0;
        shelfHasMore = true;
        shelfError = false;
        shelfLoading = false;
        buildShelfUi();
        shelfOverlay.setVisibility(View.VISIBLE);
        loadShelfPage();
    }

    private void closeShelf() {
        shelfGeneration++; // 在飞的二级页结果作废
        shelfLoading = false;
        shelfOverlay.setVisibility(View.GONE);
        openShelf = null;
        list.post(() -> focusRowCard(returnRow, returnPos));
    }

    private void buildShelfUi() {
        shelfOverlay.removeAllViews();
        boolean wide = openShelf.archetype == RecommendData.ARCH_WIDE;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(wide ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        root.setBackgroundColor(Ui.BG);
        int pad = Ui.dp(this, 26);

        if (wide) {
            LinearLayout head = new LinearLayout(this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setPadding(pad, Ui.dp(this, 10), pad, Ui.dp(this, 6));
            Button back = Ui.capsule(this, "‹ 返回");
            back.setOnClickListener(v -> closeShelf());
            back.setTag("shelfBack");
            head.addView(back, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 38)));
            TextView t = oneLine(openShelf.title + "  ·  " + openShelf.subtitle,
                    18.5f, Ui.TEXT, true);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.leftMargin = Ui.dp(this, 14);
            head.addView(t, tlp);
            shelfCountTv = oneLine("", 12, Ui.MUTED, false);
            head.addView(shelfCountTv);
            root.addView(head);
        } else {
            LinearLayout rail = new LinearLayout(this);
            rail.setOrientation(LinearLayout.VERTICAL);
            rail.setBackgroundColor(Ui.PANEL);
            rail.setPadding(Ui.dp(this, 20), Ui.dp(this, 16),
                    Ui.dp(this, 20), Ui.dp(this, 16));
            Button back = Ui.capsule(this, "‹ 返回");
            back.setOnClickListener(v -> closeShelf());
            back.setTag("shelfBack");
            rail.addView(back, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 38)));
            TextView t = Ui.text(this, openShelf.title, 24, Ui.TEXT);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            rail.addView(t, wrapLp(20));
            View line = new View(this);
            line.setBackgroundColor(openShelf.accent);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    Ui.dp(this, 44), Ui.dp(this, 3));
            llp.topMargin = Ui.dp(this, 10);
            rail.addView(line, llp);
            TextView sub = Ui.text(this, openShelf.subtitle, 13, Ui.MUTED);
            rail.addView(sub, wrapLp(10));
            shelfCountTv = oneLine("", 12, Ui.MUTED, false);
            rail.addView(shelfCountTv, wrapLp(14));
            root.addView(rail, new LinearLayout.LayoutParams(
                    Ui.dp(this, 238), ViewGroup.LayoutParams.MATCH_PARENT));
        }

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        shelfGrid = new RecyclerView(this);
        int cols = wide ? 3 : 5;
        shelfGrid.setLayoutManager(new GridLayoutManager(this, cols));
        Ui.tune(shelfGrid);
        shelfGrid.setPadding(Ui.dp(this, 18), Ui.dp(this, 14),
                Ui.dp(this, 18), Ui.dp(this, 14));
        shelfGrid.setClipToPadding(false);
        gridAdapter = new GridAdapter(wide, cols);
        shelfGrid.setAdapter(gridAdapter);
        shelfGrid.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                GridLayoutManager lm = (GridLayoutManager) rv.getLayoutManager();
                if (lm != null && lm.findLastVisibleItemPosition()
                        >= shelfItems.size() - cols * 2) loadShelfPage();
            }
        });
        right.addView(shelfGrid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        shelfMoreBtn = Ui.capsule(this, "继续加载更多");
        shelfMoreBtn.setGravity(Gravity.CENTER);
        shelfMoreBtn.setOnClickListener(v -> loadShelfPage());
        shelfMoreBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 40));
        mlp.gravity = Gravity.CENTER_HORIZONTAL;
        mlp.bottomMargin = Ui.dp(this, 12);
        right.addView(shelfMoreBtn, mlp);
        root.addView(right, new LinearLayout.LayoutParams(
                wide ? ViewGroup.LayoutParams.MATCH_PARENT : 0,
                wide ? 0 : ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        shelfOverlay.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void loadShelfPage() {
        if (openShelf == null || shelfLoading || !shelfHasMore) return;
        shelfLoading = true;
        final RecommendData.Shelf shelf = openShelf;
        final int page = shelfPage;
        final int gen = shelfGeneration;
        io.execute(() -> {
            boolean wide = shelf.archetype == RecommendData.ARCH_WIDE;
            RecommendData.Page p = RecommendData.load(shelf, page, 24,
                    page == 0 && wide);
            main.post(() -> {
                if (gen != shelfGeneration || openShelf != shelf
                        || isFinishing() || isDestroyed()) return;
                shelfLoading = false;
                if (p == null) {
                    shelfError = true;
                    shelfMoreBtn.setText("加载失败 · 按确认键重试");
                    shelfMoreBtn.setVisibility(View.VISIBLE);
                    if (shelfItems.isEmpty()) shelfMoreBtn.requestFocus();
                    return;
                }
                shelfError = false;
                Set<String> seen = new HashSet<>();
                for (RecommendData.Item it : shelfItems) seen.add(it.id);
                int before = shelfItems.size();
                for (RecommendData.Item it : p.items)
                    if (seen.add(it.id)) shelfItems.add(it);
                shelfHasMore = p.hasMore && shelfItems.size() > before;
                shelfPage = page + 1;
                // 分页追加只通知新增段，可见格不整批重绑重建
                if (before == 0) gridAdapter.notifyDataSetChanged();
                else if (shelfItems.size() > before)
                    gridAdapter.notifyItemRangeInserted(before, shelfItems.size() - before);
                shelfCountTv.setText("已加载 " + shelfItems.size() + " 部");
                shelfMoreBtn.setText("继续加载更多");
                shelfMoreBtn.setVisibility(shelfHasMore ? View.VISIBLE : View.GONE);
                if (before == 0 && !shelfItems.isEmpty())
                    shelfGrid.post(() -> focusGridCard(0));
                if (shelfItems.isEmpty()) {
                    shelfMoreBtn.setText("暂无可展示内容 · 按确认键重试");
                    shelfMoreBtn.setVisibility(View.VISIBLE);
                    shelfHasMore = true;
                    shelfPage = 0;
                }
            });
        });
    }

    private void focusGridCard(int pos) {
        RecyclerView.ViewHolder h = shelfGrid.findViewHolderForAdapterPosition(pos);
        if (h != null) {
            View card = ((ViewGroup) h.itemView).getChildAt(0);
            if (card != null) card.requestFocus();
        }
    }

    private class GridAdapter extends RecyclerView.Adapter<GridAdapter.Holder> {
        private final boolean wide;
        private final int cols;
        GridAdapter(boolean wide, int cols) { this.wide = wide; this.cols = cols; }

        class Holder extends RecyclerView.ViewHolder {
            FrameLayout root;
            Holder(FrameLayout r) { super(r); root = r; }
        }

        @NonNull @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int vt) {
            FrameLayout f = new FrameLayout(RecommendActivity.this);
            f.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return new Holder(f);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int pos) {
            boolean hadFocus = h.root.getChildCount() > 0
                    && h.root.getChildAt(0).hasFocus();
            h.root.removeAllViews();
            RecommendData.Item it = shelfItems.get(pos);
            View card;
            if (wide) {
                int w = (1280 - 52 - 36 - 24) / 3;
                LinearLayout c = cardRoot(w);
                RecyclerView.LayoutParams lp = (RecyclerView.LayoutParams) c.getLayoutParams();
                lp.rightMargin = Ui.dp(RecommendActivity.this, 12);
                lp.bottomMargin = Ui.dp(RecommendActivity.this, 16);
                FrameLayout box = imageBox(w, w * 9 / 16, it.heroArt(), 14);
                if (!it.logo.isEmpty()) {
                    ImageView logo = new ImageView(RecommendActivity.this);
                    logo.setScaleType(ImageView.ScaleType.FIT_START);
                    Ui.loadDirectImage(RecommendActivity.this, logo, it.logo, Ui.dp(RecommendActivity.this, 180), Ui.dp(RecommendActivity.this, 34), null);
                    FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(
                            Ui.dp(RecommendActivity.this, 180),
                            Ui.dp(RecommendActivity.this, 34));
                    llp.gravity = Gravity.BOTTOM | Gravity.START;
                    llp.leftMargin = Ui.dp(RecommendActivity.this, 14);
                    llp.bottomMargin = Ui.dp(RecommendActivity.this, 10);
                    box.addView(logo, llp);
                }
                c.addView(box);
                c.addView(oneLine(it.title, 14, Ui.TEXT, true), wrapLp(8));
                List<String> parts = new ArrayList<>();
                String s = scoreText(it, true);
                if (!s.isEmpty()) parts.add(s);
                if (!it.year.isEmpty()) parts.add(it.year);
                if (!it.genre.isEmpty()) parts.add(it.genre);
                c.addView(oneLine(String.join(" · ", parts), 11.5f, Ui.MUTED, false),
                        wrapLp(3));
                card = c;
            } else {
                int w = (1280 - 238 - 36 - 48) / 5;
                LinearLayout c = cardRoot(w);
                RecyclerView.LayoutParams lp = (RecyclerView.LayoutParams) c.getLayoutParams();
                lp.rightMargin = Ui.dp(RecommendActivity.this, 12);
                lp.bottomMargin = Ui.dp(RecommendActivity.this, 16);
                c.addView(imageBox(w, w * 3 / 2,
                        !it.poster.isEmpty() ? it.poster : it.backdrop, 13));
                c.addView(oneLine(it.title, 13, Ui.TEXT, true), wrapLp(7));
                List<String> parts = new ArrayList<>();
                if (!it.year.isEmpty()) parts.add(it.year);
                String s = scoreText(it, false);
                if (!s.isEmpty()) parts.add(s);
                c.addView(oneLine(parts.isEmpty() ? " " : String.join(" · ", parts),
                        11, Ui.MUTED, false), wrapLp(2));
                card = c;
            }
            card.setTag(new int[]{-2, pos});
            card.setOnClickListener(v -> openItem(it));
            h.root.addView(card);
            if (hadFocus) card.post(card::requestFocus);
        }

        @Override public int getItemCount() { return shelfItems.size(); }
    }

    // ---------- 焦点 ----------
    private boolean isDescendant(View parent, View child) {
        View v = child;
        while (v != null) {
            if (v == parent) return true;
            android.view.ViewParent p = v.getParent();
            v = p instanceof View ? (View) p : null;
        }
        return false;
    }

    private void focusRowCard(int rowIdx, int pos) {
        if (rowIdx < 0 || rowIdx >= rows.size()) return;
        list.scrollToPosition(rowIdx);
        list.post(() -> {
            RecyclerView.ViewHolder h = list.findViewHolderForAdapterPosition(rowIdx);
            if (h == null) return;
            View card = findCard(h.itemView, pos);
            if (card != null) card.requestFocus();
        });
    }

    private View findCard(View root, int pos) {
        if (root.getTag() instanceof int[]) {
            int[] t = (int[]) root.getTag();
            if (t[1] == pos && root.isFocusable()) return root;
        }
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            View fallback = null;
            for (int i = 0; i < g.getChildCount(); i++) {
                View found = findCard(g.getChildAt(i), pos);
                if (found != null) {
                    int[] t = (int[]) found.getTag();
                    if (t[1] == pos) return found;
                    if (fallback == null) fallback = found;
                }
            }
            return fallback;
        }
        return null;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            int code = event.getKeyCode();
            if (openShelf != null) {
                if (code == KeyEvent.KEYCODE_BACK) { closeShelf(); return true; }
                View cur = getCurrentFocus();
                if (cur != null && cur.getTag() instanceof int[]) {
                    int[] t = (int[]) cur.getTag();
                    if (t[0] == -2) {
                        int cols = openShelf.archetype
                                == RecommendData.ARCH_WIDE ? 3 : 5;
                        int pos = t[1];
                        int target = -1;
                        if (code == KeyEvent.KEYCODE_DPAD_LEFT && pos % cols > 0)
                            target = pos - 1;
                        else if (code == KeyEvent.KEYCODE_DPAD_RIGHT
                                && pos % cols < cols - 1
                                && pos + 1 < shelfItems.size()) target = pos + 1;
                        else if (code == KeyEvent.KEYCODE_DPAD_UP && pos >= cols)
                            target = pos - cols;
                        else if (code == KeyEvent.KEYCODE_DPAD_DOWN
                                && pos + cols < shelfItems.size()) target = pos + cols;
                        else if (code == KeyEvent.KEYCODE_DPAD_DOWN
                                && shelfHasMore) {
                            loadShelfPage();
                            return true;
                        }
                        if (target >= 0) {
                            shelfGrid.scrollToPosition(target);
                            final int ft = target;
                            shelfGrid.post(() -> focusGridCard(ft));
                            return true;
                        }
                        if (code == KeyEvent.KEYCODE_DPAD_LEFT
                                || code == KeyEvent.KEYCODE_DPAD_RIGHT
                                || code == KeyEvent.KEYCODE_DPAD_UP
                                || code == KeyEvent.KEYCODE_DPAD_DOWN)
                            return true;
                    }
                }
                return super.dispatchKeyEvent(event);
            }
            View cur = getCurrentFocus();
            if (cur == backBtn || cur == refreshBtn) {
                if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    focusRowCard(0, 0);
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }
            if (cur != null && cur.getTag() instanceof int[]) {
                int[] t = (int[]) cur.getTag();
                int rowIdx = t[0], pos = t[1];
                if (code == KeyEvent.KEYCODE_DPAD_UP) {
                    if (rowIdx <= 0) { backBtn.requestFocus(); return true; }
                    focusRowCard(rowIdx - 1, Math.max(0, pos));
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (rowIdx + 1 < rows.size()) {
                        focusRowCard(rowIdx + 1, Math.max(0, pos));
                        return true;
                    }
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_LEFT && pos <= 0) return true;
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    int count = rowCardCount(rowIdx);
                    if (pos >= count - 1) return true;
                    focusRowCard(rowIdx, pos + 1);
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                    focusRowCard(rowIdx, pos - 1);
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private int rowCardCount(int rowIdx) {
        if (rowIdx < 0 || rowIdx >= rows.size()) return 0;
        Row r = rows.get(rowIdx);
        if (r.items != null) return Math.max(1, r.items.size());
        if (r.entries != null) return r.entries.size();
        if (r.deckShelves != null) return r.deckShelves.size();
        return 1;
    }
}
