package com.feiplay.nativeui;

import android.content.Intent;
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
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.cache.RoomDataManger;
import com.github.tvbox.osc.cache.VodCollect;
import com.github.tvbox.osc.data.AppDataManager;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 收藏 / 历史共用页：海报墙 6 列，样式照 MainActivity 海报卡。
 * Intent extra "mode" = "collect"（收藏）或 "history"（历史），默认收藏。
 * 长按删单条两步确认（再长按一次才真删），顶部「清空」同样两步确认，删后焦点落相邻项不丢。
 * DB 全走后台线程，结果回主线程；从详情返回自动刷新并回原海报。
 */
public class LibraryActivity extends TvActivity {
    private static final int COLUMNS = 6;
    private final Handler main = new Handler(Looper.getMainLooper());

    private boolean historyMode;
    private Button clearBtn;
    private TextView status;
    private RecyclerView posterGrid;
    private PosterAdapter adapter;

    private int lastPos = -1;
    private int pendingFocusPos = -1;
    private boolean firstLoadDone = false;
    private boolean clearArmed = false;
    private final Runnable disarmClear = () -> setClearArmed(false);
    // 单条删除两步确认：记已武装条目的身份键，3 秒内再长按同一条才真删，
    // 焦点移走/列表刷新即解除，防误长按直接删掉收藏/历史。
    private String armedDeleteKey = "";
    private final Runnable disarmDelete = () -> {
        armedDeleteKey = "";
        if (adapter != null && adapter.getItemCount() > 0)
            status.setText("共 " + adapter.getItemCount() + " 条");
    };

    /** 收藏与历史统一成一行展示数据，删除时再按模式走各自的 dao。 */
    private static class Item {
        String sourceKey, vodId, name, pic, note;
        int collectId = -1;
        VodInfo info;
        int episodeIndex = -1;
        long resumePos = 0;
        String playFlag;
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        historyMode = "history".equals(getIntent().getStringExtra("mode"));
        buildUi();
        clearBtn.requestFocus();
        loadData(-1);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从详情回来：进度/收藏可能变了，刷新一遍，焦点回原海报；
        // 本来停在「清空」上就别抢走。
        if (firstLoadDone) loadData(getCurrentFocus() == clearBtn ? -1 : lastPos);
    }

    private String title() { return historyMode ? "历史" : "收藏"; }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        int pad = Ui.dp(this, Ui.EDGE_DP);
        root.setPadding(pad, Ui.dp(this, 18), pad, Ui.dp(this, 14));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.text(this, title(), 24, Ui.TEXT);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        header.addView(title);
        TextView hint = Ui.text(this, "长按海报删除单条（需再长按确认）", 14, Ui.MUTED);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hlp.leftMargin = Ui.dp(this, 18);
        header.addView(hint, hlp);
        clearBtn = Ui.capsule(this, "清空" + title());
        clearBtn.setOnClickListener(v -> onClearClicked());
        header.addView(clearBtn);
        root.addView(header);

        status = Ui.text(this, "正在加载…", 15, Ui.MUTED);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stlp.topMargin = Ui.dp(this, 8);
        root.addView(status, stlp);

        posterGrid = new RecyclerView(this);
        posterGrid.setLayoutManager(new GridLayoutManager(this, COLUMNS));
        Ui.tune(posterGrid);
        posterGrid.setHasFixedSize(true);
        adapter = new PosterAdapter();
        posterGrid.setAdapter(adapter);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        plp.topMargin = Ui.dp(this, 6);
        // 网格左右外扩卡边距，海报图边缘与胶囊右缘同在 EDGE_DP 线
        plp.leftMargin = -Ui.dp(this, Ui.CARD_MARGIN_DP);
        plp.rightMargin = -Ui.dp(this, Ui.CARD_MARGIN_DP);
        root.addView(posterGrid, plp);
        setContentView(root);
    }

    // ------------------------------------------------------------ 数据
    private void loadData(int focusPos) {
        pendingFocusPos = focusPos;
        armedDeleteKey = "";
        main.removeCallbacks(disarmDelete);
        new Thread(() -> {
            List<Item> items = new ArrayList<>();
            String error = null;
            try {
                if (historyMode) {
                    // 条数上限由 HISTORY_NUM 档位在 getAllVodRecord 内截断，这里给足。
                    List<VodInfo> list = RoomDataManger.getAllVodRecord(Integer.MAX_VALUE);
                    if (list != null) for (VodInfo v : list) items.add(fromHistory(v));
                } else {
                    List<VodCollect> list = AppDataManager.get().getVodCollectDao().getAll();
                    if (list != null) for (VodCollect c : list) items.add(fromCollect(c));
                }
            } catch (Throwable e) {
                error = e.getMessage();
            }
            final String err = error;
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                boolean wasFirst = !firstLoadDone;
                firstLoadDone = true;
                adapter.setItems(items);
                if (err != null) {
                    status.setText(title() + "加载失败：" + err);
                } else if (items.isEmpty()) {
                    status.setText(historyMode
                            ? "还没有观看历史，去首页挑一部看吧。"
                            : "还没有收藏，在详情页收藏后会出现在这里。");
                } else {
                    status.setText("共 " + items.size() + " 条");
                }
                // 焦点不丢：优先回指定位置；首次加载落第一张；空了落「清空」。
                int target = pendingFocusPos;
                pendingFocusPos = -1;
                if (target >= 0 && !items.isEmpty()) {
                    focusPoster(Math.min(target, items.size() - 1));
                } else if (wasFirst && !items.isEmpty() && getCurrentFocus() == clearBtn) {
                    focusPoster(0);
                } else if (items.isEmpty()) {
                    // 删空后海报没了，焦点落「清空」，不丢。
                    clearBtn.requestFocus();
                }
            });
        }, "library-load").start();
    }

    private Item fromCollect(VodCollect c) {
        Item it = new Item();
        it.collectId = c.getId();
        it.sourceKey = c.sourceKey;
        it.vodId = c.vodId;
        it.name = c.name;
        it.pic = c.pic;
        if (c.updateTime > 0) {
            it.note = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT)
                    .format(new Date(c.updateTime)) + " 收藏";
        }
        if ("tmdb".equals(c.sourceKey))
            it.note = (it.note == null || it.note.isEmpty() ? "" : it.note + " · ")
                    + "TMDB";
        return it;
    }

    private Item fromHistory(VodInfo v) {
        Item it = new Item();
        it.info = v;
        it.sourceKey = v.sourceKey;
        it.vodId = v.id;
        it.name = v.name;
        it.pic = v.pic;
        it.playFlag = v.playFlag;
        if (v.watchedEpisodeIndex >= 0) it.episodeIndex = v.watchedEpisodeIndex;
        else if (v.playIndex > 0 || v.playPosition > 0) it.episodeIndex = v.playIndex;
        if (v.playPosition > 0) it.resumePos = v.playPosition;

        StringBuilder note = new StringBuilder();
        if (!TextUtils.isEmpty(v.watchedEpisodeName)) {
            note.append("看到「").append(v.watchedEpisodeName.trim()).append("」");
        } else if (!TextUtils.isEmpty(v.playNote)) {
            note.append("看到 ").append(v.playNote.trim());
        } else if (it.episodeIndex >= 0) {
            note.append("看到第 ").append(it.episodeIndex + 1).append(" 集");
        }
        if (v.playPosition > 0) {
            if (note.length() > 0) note.append(" · ");
            note.append(fmtTime(v.playPosition));
            if (v.totalDuration > 0) note.append(" / ").append(fmtTime(v.totalDuration));
        }
        it.note = note.toString();
        return it;
    }

    private String fmtTime(long ms) {
        long s = Math.max(0, ms / 1000);
        if (s >= 3600) return String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s % 3600 / 60, s % 60);
        return String.format(Locale.ROOT, "%02d:%02d", s / 60, s % 60);
    }

    private static String itemKey(Item it) {
        return it.collectId + "|" + it.sourceKey + "|" + it.vodId;
    }

    /** 长按两步确认：第一次只武装并提示，3 秒内再长按同一条才真删。 */
    private void confirmDelete(Item it, int pos) {
        String key = itemKey(it);
        if (!key.equals(armedDeleteKey)) {
            armedDeleteKey = key;
            main.removeCallbacks(disarmDelete);
            main.postDelayed(disarmDelete, 3000);
            String name = it.name == null || it.name.isEmpty() ? "这一条" : "「" + it.name + "」";
            status.setText("再长按一次确认删除" + name);
            Toast.makeText(this, "再长按一次确认删除" + name,
                    Toast.LENGTH_SHORT).show();
            return;
        }
        armedDeleteKey = "";
        main.removeCallbacks(disarmDelete);
        deleteItem(it, pos);
    }

    private void deleteItem(Item it, int pos) {
        new Thread(() -> {
            boolean ok = true;
            try {
                if (historyMode) RoomDataManger.deleteVodRecord(it.sourceKey, it.info);
                else AppDataManager.get().getVodCollectDao().delete(it.collectId);
            } catch (Throwable e) {
                ok = false;
            }
            final boolean done = ok;
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                Toast.makeText(this, done ? "已删除" : "删除失败",
                        Toast.LENGTH_SHORT).show();
                // 刷新后焦点落相邻项（删最后一张落新的最后一张，删空落「清空」）。
                loadData(pos);
            });
        }, "library-delete").start();
    }

    private void setClearArmed(boolean armed) {
        clearArmed = armed;
        main.removeCallbacks(disarmClear);
        clearBtn.setText(armed ? "再按一次确认清空" : "清空" + title());
        if (armed) main.postDelayed(disarmClear, 3000);
    }

    private void onClearClicked() {
        if (adapter.getItemCount() == 0) {
            Toast.makeText(this, title() + "已经是空的", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!clearArmed) {
            setClearArmed(true);
            return;
        }
        setClearArmed(false);
        new Thread(() -> {
            boolean ok = true;
            try {
                if (historyMode) {
                    AppDataManager.get().getVodRecordDao()
                            .deleteAll(RoomDataManger.currentHistoryApi());
                } else {
                    AppDataManager.get().getVodCollectDao().deleteAll();
                }
            } catch (Throwable e) {
                ok = false;
            }
            final boolean done = ok;
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                Toast.makeText(this, done ? title() + "已清空" : "清空失败",
                        Toast.LENGTH_SHORT).show();
                lastPos = -1;
                loadData(-1);
                clearBtn.requestFocus();
            });
        }, "library-clear").start();
    }

    // ------------------------------------------------------------ 焦点
    private int posterWidth() {
        int screen = Ui.realMetrics(this).widthPixels;
        return (screen - Ui.dp(this, Ui.EDGE_DP * 2 - Ui.CARD_MARGIN_DP * 2)) / COLUMNS
                - Ui.dp(this, Ui.CARD_MARGIN_DP * 2);
    }
    private int posterHeight() { return (int) (posterWidth() * 1.42f); }

    private void focusPoster(int pos) {
        RecyclerView.ViewHolder vh = posterGrid.findViewHolderForAdapterPosition(pos);
        if (vh != null) { vh.itemView.requestFocus(); return; }
        posterGrid.scrollToPosition(pos);
        posterGrid.post(() -> {
            RecyclerView.ViewHolder v2 = posterGrid.findViewHolderForAdapterPosition(pos);
            if (v2 != null) v2.itemView.requestFocus();
            else clearBtn.requestFocus();
        });
    }

    private int focusedPosterPos(View cur) {
        View v = cur;
        while (v != null && v.getParent() != posterGrid) {
            android.view.ViewParent p = v.getParent();
            v = p instanceof View ? (View) p : null;
        }
        return v == null ? -1 : posterGrid.getChildAdapterPosition(v);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            int code = event.getKeyCode();
            View cur = getCurrentFocus();
            if (cur == clearBtn) {
                if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (adapter.getItemCount() > 0) focusPoster(0);
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_LEFT
                        || code == KeyEvent.KEYCODE_DPAD_RIGHT
                        || code == KeyEvent.KEYCODE_DPAD_UP) return true;
            } else if (cur != null) {
                int pos = focusedPosterPos(cur);
                if (pos >= 0 && Ui.moveGridFocus(posterGrid, COLUMNS, adapter.getItemCount(),
                        pos, code, () -> clearBtn.requestFocus(), null, null)) {
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    // ------------------------------------------------------------ 海报墙（照 MainActivity 卡片）
    private class PosterAdapter extends RecyclerView.Adapter<PosterAdapter.Holder> {
        private final List<Item> items = new ArrayList<>();

        void setItems(List<Item> list) {
            items.clear();
            if (list != null) items.addAll(list);
            notifyDataSetChanged();
        }
        Item item(int i) { return items.get(i); }

        class Holder extends RecyclerView.ViewHolder {
            ImageView img; TextView title; TextView note;
            Holder(View root, ImageView i, TextView t, TextView n) {
                super(root); img = i; title = t; note = n;
            }
        }

        @NonNull @Override public Holder onCreateViewHolder(@NonNull ViewGroup parent, int vt) {
            LinearLayout card = new LinearLayout(LibraryActivity.this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setFocusable(true);
            card.setFocusableInTouchMode(true);
            card.setElevation(0);
            int m = Ui.dp(LibraryActivity.this, 6);
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(m, m, m, m);
            card.setLayoutParams(lp);
            FrameLayout frame = new FrameLayout(LibraryActivity.this);
            // 焦点在卡片上，ring 是 frame 的子View：frame 必须先复制卡片状态，
            // ring 再复制 frame 的，焦点框才画得出来（只给 ring 开复制时
            // 它复制的是没焦点的 frame，白框永远不显示，真机找不到焦点）。
            frame.setDuplicateParentStateEnabled(true);
            ImageView img = new ImageView(LibraryActivity.this);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            img.setBackgroundColor(Ui.PANEL);
            frame.addView(img, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, posterHeight()));
            View ring = new View(LibraryActivity.this);
            ring.setBackground(Ui.posterFrame(LibraryActivity.this));
            ring.setDuplicateParentStateEnabled(true);
            frame.addView(ring, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, posterHeight()));
            card.addView(frame);
            TextView title = Ui.text(LibraryActivity.this, "", 14, Ui.TEXT);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(title);
            TextView note = Ui.text(LibraryActivity.this, "", 12, Ui.MUTED);
            note.setSingleLine(true);
            note.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(note);
            return new Holder(card, img, title, note);
        }

        @Override public void onBindViewHolder(@NonNull Holder h, int pos) {
            Item bound = items.get(pos);
            h.title.setText(bound.name == null ? "" : bound.name);
            h.note.setText(bound.note == null ? "" : bound.note);
            Ui.loadPoster(LibraryActivity.this, h.img, bound.pic,
                    posterWidth(), posterHeight());
            h.itemView.setOnClickListener(view -> {
                // 事件时按绑定位置重取条目：列表刷新后捕获的旧 pos/条目会串位
                int p = h.getBindingAdapterPosition();
                if (p < 0 || p >= items.size()) return;
                Item it = items.get(p);
                lastPos = p;
                // TMDB 详情页收藏（伪源 tmdb，vodId=movie:/tv:+id）点开回 TMDB 详情
                if (!historyMode && "tmdb".equals(it.sourceKey)
                        && it.vodId != null && it.vodId.contains(":")) {
                    String[] parts = it.vodId.split(":", 2);
                    Intent tmdb = new Intent(LibraryActivity.this,
                            TmdbDetailActivity.class);
                    try {
                        tmdb.putExtra("tmdbId", Integer.parseInt(parts[1]));
                    } catch (Throwable ignored) {}
                    tmdb.putExtra("isMovie", "movie".equals(parts[0]));
                    tmdb.putExtra("title", it.name);
                    tmdb.putExtra("poster", it.pic);
                    startActivity(tmdb);
                    return;
                }
                Intent intent = Ui.detailIntent(LibraryActivity.this,
                        it.sourceKey, it.vodId, it.name, it.pic);
                if (historyMode) {
                    // 有值才带：集数 / 进度 / 线路名（VodInfo 无线路下标，只有 playFlag）。
                    if (it.episodeIndex >= 0) intent.putExtra("episodeIndex", it.episodeIndex);
                    if (it.resumePos > 0) intent.putExtra("resumePos", it.resumePos);
                    if (!TextUtils.isEmpty(it.playFlag)) intent.putExtra("playFlag", it.playFlag);
                }
                startActivity(intent);
            });
            h.itemView.setOnLongClickListener(view -> {
                int p = h.getBindingAdapterPosition();
                if (p < 0 || p >= items.size()) {
                    // 绑定位置失效时按捕获条目身份在当前列表里重找（重试一次）
                    p = -1;
                    for (int i = 0; i < items.size(); i++) {
                        if (itemKey(items.get(i)).equals(itemKey(bound))) { p = i; break; }
                    }
                    if (p < 0) return false;
                }
                confirmDelete(items.get(p), p);
                return true;
            });
            h.itemView.setOnFocusChangeListener((view, focused) -> {
                if (focused) {
                    int p = h.getBindingAdapterPosition();
                    if (p >= 0) lastPos = p;
                    // 焦点移走解除删除武装，防隔一会儿误触删掉上一条
                    if (!armedDeleteKey.isEmpty()
                            && (p < 0 || p >= items.size()
                            || !itemKey(items.get(p)).equals(armedDeleteKey))) {
                        armedDeleteKey = "";
                        main.removeCallbacks(disarmDelete);
                    }
                }
            });
        }
        @Override public int getItemCount() { return items.size(); }
    }
}
