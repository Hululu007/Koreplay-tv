package com.feiplay.nativeui;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.resource.bitmap.BitmapTransformation;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.LiveChannelGroup;
import com.github.tvbox.osc.bean.LiveChannelItem;
import com.github.tvbox.osc.util.DefaultConfig;
import com.github.tvbox.osc.util.HawkConfig;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.orhanobut.hawk.Hawk;

import org.json.JSONArray;

import java.text.SimpleDateFormat;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


import org.json.JSONObject;
import xyz.doikki.videoplayer.exo.ExoMediaSourceHelper;
import java.util.TimeZone;

/**
 * 原生直播，UI 照现版 A 的 TV 三栏长相（Koh 2026-12-26 要求跟另外一版学）：
 * 顶栏 52dp「直播」+ 直播源胶囊 + 刷新接口/设置；左栏约 57% 圆角面板
 * （小窗 16:9 + 信息行：台标/频道名/当前节目/线路胶囊 + 节目单列表）；
 * 右栏分组竖栏 160dp（首行我的收藏，行高 46，选中底色+左强调条）
 * + 频道单列行 50dp（台标/频道号/频道名/N线标签/正在播标记）。
 * 规则照现版：进页自动播上次频道；确认频道只在小窗换台，同频道再确认全屏；
 * 信息行确认/左键全屏；分组焦点即切换（140ms 防抖）；全屏上下换台、
 * 左右换线、确认开左侧抽屉（频道/线路/节目单）、返回退小窗焦点回进全屏前位置；
 * 长按频道换线（原生版既有规则保留），菜单键收藏。
 * 抽屉四页（频道换组+收藏/线路/节目单/设置）与全屏底栏照 A：菜单键唤底栏、
 * 确认开频道抽屉、上下换台、底栏隐藏时左右换线。收藏/上次频道/线路记忆/
 * 台标底色/比例/超时键名与 A 互认，旧 native_ 键迁移读。节目单 7 天，
 * 已结束节目可回看（catchup 拼接照 A LiveCatchup），无回看源明说。
 * 避开现版已知坑：小窗与占位同宽同位不压分组；列表焦点居中瞬时滚动不掉帧；
 * 全屏焦点守在播放容器、返回落点显式恢复；进出全屏只改容器尺寸不重建列表。
 */
public class LiveActivity extends TvActivity {
    private static final int FAV_GROUP = -2;
    private static final int ENTRY_CHANNEL = 0;
    private static final int ENTRY_STRIP = 1;
    private static final int ENTRY_PROGRAM = 2;
    private final Handler main = new Handler(Looper.getMainLooper());

    // 顶栏
    private Button sourceBtn;
    private Button refreshBtn;
    private Button settingsBtn;
    // 左栏
    private View playerSlot;
    private LinearLayout stripRow;
    private ImageView stripLogo;
    private TextView stripName;
    private TextView stripSub;
    private Button lineBtn;
    private View epgProgress;
    private TextView programEmpty;
    private RecyclerView programList;
    private ProgramAdapter programAdapter;
    private List<LiveEpgNative.Program> programs = new ArrayList<>();
    // 右栏
    private RecyclerView groupList;
    private RecyclerView channelList;
    private GroupAdapter groupAdapter;
    private ChannelAdapter channelAdapter;
    private TextView channelEmpty;
    // 播放器
    private FrameLayout playerFrame;
    private TextureView surface;
    private TextView fsInfoTv;
    private ExoPlayer player;
    // 面板/抽屉
    private FrameLayout pickerPanel;
    private TextView pickerTitle;
    private RecyclerView pickerList;
    private List<String> pickerItems = new ArrayList<>();
    private int pickerKind = 0; // 1 直播源 2 线路
    private LinearLayout drawer;
    private Button[] drawerTabs = new Button[4];
    private LinearLayout drawerChannelPane;
    private RecyclerView drawerGroupList;
    private RecyclerView drawerChannelList;
    private TextView drawerChannelEmpty;
    private LinearLayout drawerDayRow;
    private Button[] drawerDayChips = new Button[7];
    private android.widget.ScrollView drawerSettingsScroll;
    private LinearLayout drawerSettingsCol;
    private final List<List<Button>> settingRows = new ArrayList<>();
    private Button[] dayChips = new Button[7];
    private Button stripSettingsBtn;
    private Button replayBtn;
    // 全屏底栏（常驻，隐藏不销毁）
    private LinearLayout fsBar;
    private TextView fsBarInfo;
    private final List<Button> fsBtns = new ArrayList<>();
    private Button fsResumeBtn;
    private Button fsFavBtn;
    private Button fsLogoBtn;
    private boolean fsBarVisible = false;
    private final Runnable hideFsBar = () -> {
        View f = getCurrentFocus();
        if (f != null && fsBtns.contains(f)) return;
        hideFsBar();
    };
    private RecyclerView drawerList;
    private int drawerTab = 0;
    private boolean drawerOpen = false;

    private List<LiveChannelGroup> groups = new ArrayList<>();
    private List<String> variantNames = new ArrayList<>();
    private int variantIndex = 0;
    private String logoTemplate = "";
    private String configEpg = "";
    private int epgSeq = 0;
    private LiveEpgNative.Token epgToken = null;
    private int liveLoadSeq = 0;
    private int browseGroup = -1;
    private int playingGroup = -1;
    private int playingChannel = -1;
    private int playingLine = 0;
    private int triedLines = 0;
    private boolean lineReady = false;
    private boolean statusNotice = false;
    private boolean fullscreen = false;
    private int entryFocus = ENTRY_CHANNEL;
    private boolean firstLoadDone = false;
    private boolean wasPlayingBeforePause = false;
    private Set<String> favorites = new HashSet<>();
    private boolean darkLogo = true;
    private int playScale = 0;
    private int videoW = 0;
    private int videoH = 0;
    private JsonObject configCatchup = null;
    private LiveEpgNative.Program replayProgram = null;
    private int replayTriedLines = 0;
    private float replaySpeed = 1f;
    private List<LiveEpgNative.Program> todayPrograms = new ArrayList<>();
    private final Map<Integer, List<LiveEpgNative.Program>> dayCache = new HashMap<>();
    private int epgDayOffset = 0;
    private String epgChannelName = "";
    private int playSeq = 0;
    private boolean reconnectedOnce = false;
    // 照原版 A ExoMediaPlayer.retryAsHls：直播页用裸 ExoPlayer 直塞
    // MediaSource，绕过了播放器自带的容器错误转 HLS 自愈，live.php
    // 这类无扩展名地址（正文是 m3u8 清单）被当渐进流解析直接报
    // ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED。记下当前地址/头，
    // 容器错误时同地址转 HLS 重试一次，再失败才走换线/重连。
    private String curPlayUrl = null;
    private Map<String, String> curPlayHeaders = null;
    private String curPlayFormat = "";
    private boolean retriedAsHls = false;
    private final Runnable stallWatchdog = this::onStallTimeout;
    private final Runnable hideFsInfo = () -> fsInfoTv.setVisibility(View.GONE);
    private int pendingGroup = Integer.MIN_VALUE;
    private final Runnable applyPendingGroup = () -> {
        if (pendingGroup != Integer.MIN_VALUE) {
            int g = pendingGroup;
            pendingGroup = Integer.MIN_VALUE;
            selectGroup(g);
        }
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        // 键迁移/备份导入后类型可能对不上（String 存成比例等），一律走 Prefs 容错读，
        // 宁可回默认值也不在进页第一行闪退。
        playScale = Math.max(0, Math.min(5, Prefs.integer(HawkConfig.LIVE_PLAY_SCALE, 0)));
        try {
            buildUi();
        } catch (Throwable th) {
            // 界面构建任何一步出问题都落中文空状态，不把用户弹回首页。
            buildFallbackUi();
            return;
        }
        try {
            initPlayer();
        } catch (Throwable th) {
            player = null;
            showLiveEmpty("播放器初始化失败", "这台设备暂时起不了播放器，返回首页后重新进直播试试。");
        }
        if (stripRow != null) stripRow.requestFocus();
        try {
            loadLive();
        } catch (Throwable th) {
            showLiveEmpty("直播加载失败", "直播数据有问题，按「刷新接口」重试，或换个直播源。");
        }
    }

    /** Hawk 写失败（未初始化/类型冲突）不许拖崩进页与换台。 */
    private void hawkPut(String key, Object value) {
        try { Hawk.put(key, value); } catch (Throwable ignored) {}
    }

    /** 中文空状态：字段可能还没建好（buildUi 中途失败），逐个判空。 */
    private void showLiveEmpty(String title, String msg) {
        if (stripName != null) stripName.setText(title);
        if (stripSub != null) stripSub.setText(msg);
        if (channelEmpty != null) {
            channelEmpty.setText(msg);
            channelEmpty.setVisibility(View.VISIBLE);
        }
        if (programEmpty != null) {
            programEmpty.setText("当前线路暂无可展示的节目单");
            programEmpty.setVisibility(View.VISIBLE);
        }
    }

    /** buildUi 失败时的兜底页：只用最基础控件，中文说明 + 返回按钮。 */
    private void buildFallbackUi() {
        try {
            FrameLayout root = new FrameLayout(this);
            root.setBackgroundColor(Color.parseColor("#0B1220"));
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER);
            TextView title = new TextView(this);
            title.setText("直播暂时打不开");
            title.setTextColor(Color.WHITE);
            title.setTextSize(22);
            title.setGravity(Gravity.CENTER);
            col.addView(title);
            TextView msg = new TextView(this);
            msg.setText("直播界面初始化失败，返回首页后重新进直播试试。");
            msg.setTextColor(Color.parseColor("#A9B7CC"));
            msg.setTextSize(15);
            msg.setGravity(Gravity.CENTER);
            col.addView(msg);
            Button back = new Button(this);
            back.setText("返回首页");
            back.setOnClickListener(v -> finish());
            LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            backLp.gravity = Gravity.CENTER_HORIZONTAL;
            col.addView(back, backLp);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.CENTER;
            root.addView(col, lp);
            setContentView(root);
            back.requestFocus();
        } catch (Throwable ignored) {}
    }

    // ------------------------------------------------------------ UI 构建（照现版三栏）
    private GradientDrawable panelBg(int color, float radius, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(Ui.dp(this, radius));
        if (stroke != 0) d.setStroke(Ui.dp(this, 1), stroke);
        return d;
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        // 顶栏 52dp：直播 + 直播源胶囊 …… 刷新接口 / 设置
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 28), 0);
        TextView title = Ui.text(this, "直播", 22, Ui.TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title);
        sourceBtn = Ui.capsule(this, "直播源");
        sourceBtn.setSingleLine(true);
        sourceBtn.setEllipsize(TextUtils.TruncateAt.END);
        sourceBtn.setMaxWidth(Ui.dp(this, 240));
        sourceBtn.setOnClickListener(v -> showVariantPicker());
        LinearLayout.LayoutParams srcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srcLp.leftMargin = Ui.dp(this, 16);
        header.addView(sourceBtn, srcLp);
        View hSpacer = new View(this);
        header.addView(hSpacer, new LinearLayout.LayoutParams(0, 1, 1f));
        refreshBtn = Ui.capsule(this, "刷新接口");
        refreshBtn.setOnClickListener(v -> refreshInterface());
        header.addView(refreshBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 36)));
        settingsBtn = Ui.capsule(this, "直播配置");
        settingsBtn.setOnClickListener(v ->
                startActivity(new Intent(this, SettingsActivity.class)
                        .putExtra("pane", "直播配置")));
        LinearLayout.LayoutParams setLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 36));
        setLp.leftMargin = Ui.dp(this, 12);
        header.addView(settingsBtn, setLp);
        // 设置钮挪右上角直播配置后面（原在信息行点不了）：确认进全屏抽屉设置页
        stripSettingsBtn = Ui.capsule(this, "设置");
        stripSettingsBtn.setOnClickListener(v -> {
            enterFullscreen(ENTRY_STRIP);
            openDrawer(3);
        });
        LinearLayout.LayoutParams stripSetLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 36));
        stripSetLp.leftMargin = Ui.dp(this, 12);
        header.addView(stripSettingsBtn, stripSetLp);
        page.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 52)));

        // 主体：左预览栏 / 分隔线 / 右浏览区
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setBackground(panelBg(Color.parseColor("#0D1524"), 20, Color.argb(70, 255, 255, 255)));
        left.setPadding(0, 0, 0, Ui.dp(this, 12));
        playerSlot = new View(this);
        playerSlot.setBackgroundColor(Color.parseColor("#0D1524"));
        left.addView(playerSlot, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 398)));
        // 信息+节目单面板上边白线：与面板其余描边同色同粗，把左面板框起来
        View panelTopLine = new View(this);
        panelTopLine.setBackgroundColor(Color.argb(70, 255, 255, 255));
        left.addView(panelTopLine, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 1)));
        // 信息行：台标 + 频道名/当前节目 + 线路胶囊；确认/左键全屏，右键回频道，下键进节目单
        stripRow = new LinearLayout(this);
        stripRow.setOrientation(LinearLayout.HORIZONTAL);
        stripRow.setGravity(Gravity.CENTER_VERTICAL);
        stripRow.setFocusable(true);
        stripRow.setFocusableInTouchMode(true);
        stripRow.setForeground(rowFrame(12));
        stripRow.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 10));
        stripLogo = new ImageView(this);
        stripLogo.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        stripLogo.setBackground(panelBg(Color.parseColor("#1F2631"), 9, Color.parseColor("#333E4C")));
        stripRow.addView(stripLogo, new LinearLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 34)));
        LinearLayout stripText = new LinearLayout(this);
        stripText.setOrientation(LinearLayout.VERTICAL);
        stripName = Ui.text(this, "正在载入频道…", 16, Ui.TEXT);
        stripName.setTypeface(Typeface.DEFAULT_BOLD);
        stripName.setSingleLine(true);
        stripName.setEllipsize(TextUtils.TruncateAt.END);
        stripText.addView(stripName);
        stripSub = Ui.text(this, "", 12, Ui.MUTED);
        stripSub.setSingleLine(true);
        stripSub.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = Ui.dp(this, 2);
        stripText.addView(stripSub, subLp);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        stLp.leftMargin = Ui.dp(this, 10);
        stripRow.addView(stripText, stLp);
        lineBtn = Ui.capsule(this, "线路 1/1");
        lineBtn.setVisibility(View.GONE);
        lineBtn.setOnClickListener(v -> showLinePicker());
        stripRow.addView(lineBtn);
        replayBtn = Ui.capsule(this, "返回直播");
        replayBtn.setVisibility(View.GONE);
        replayBtn.setOnClickListener(v -> resumeLive());
        LinearLayout.LayoutParams replayLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        replayLp.leftMargin = Ui.dp(this, 8);
        stripRow.addView(replayBtn, replayLp);
        stripRow.setOnClickListener(v -> enterFullscreen(ENTRY_STRIP));
        left.addView(stripRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // 当前节目进度条 2dp
        FrameLayout progressBox = new FrameLayout(this);
        progressBox.setBackgroundColor(Color.argb(60, 255, 255, 255));
        epgProgress = new View(this);
        epgProgress.setBackgroundColor(Ui.PINK);
        progressBox.addView(epgProgress, new FrameLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT));
        left.addView(progressBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 2)));
        // 节目单：日期胶囊（今天）+ 时间轴列表
        LinearLayout dayRow = new LinearLayout(this);
        dayRow.setOrientation(LinearLayout.HORIZONTAL);
        dayRow.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 4));
        for (int i = 0; i < 7; i++) {
            final int offset = i;
            dayChips[i] = Ui.capsule(this, dayLabel(offset));
            dayChips[i].setPadding(Ui.dp(this, 12), Ui.dp(this, 5),
                    Ui.dp(this, 12), Ui.dp(this, 5));
            dayChips[i].setOnClickListener(v -> selectEpgDay(offset, true));
            LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) chipLp.leftMargin = Ui.dp(this, 6);
            dayRow.addView(dayChips[i], chipLp);
        }
        left.addView(dayRow);
        syncDayChips();
        FrameLayout programArea = new FrameLayout(this);
        programList = new RecyclerView(this);
        programList.setLayoutManager(new LinearLayoutManager(this));
        Ui.tune(programList);
        programList.setPadding(Ui.dp(this, 12), Ui.dp(this, 4), Ui.dp(this, 12), Ui.dp(this, 8));
        programList.setClipToPadding(false);
        programAdapter = new ProgramAdapter();
        programList.setAdapter(programAdapter);
        programArea.addView(programList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        programEmpty = Ui.text(this, "节目单加载中…", 13, Ui.MUTED);
        programEmpty.setGravity(Gravity.CENTER);
        programArea.addView(programEmpty, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        left.addView(programArea, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 0.57f);
        leftLp.setMargins(Ui.dp(this, 12), 0, Ui.dp(this, 10), Ui.dp(this, 12));
        body.addView(left, leftLp);

        View divider = new View(this);
        divider.setBackgroundColor(Color.argb(50, 255, 255, 255));
        body.addView(divider, new LinearLayout.LayoutParams(Ui.dp(this, 1),
                ViewGroup.LayoutParams.MATCH_PARENT));

        // 右浏览区：分组竖栏 160 + 频道单列
        LinearLayout browser = new LinearLayout(this);
        browser.setOrientation(LinearLayout.HORIZONTAL);
        groupList = new RecyclerView(this);
        groupList.setLayoutManager(new LinearLayoutManager(this));
        Ui.tune(groupList);
        // 分组栏不铺整片面板底：分组少时下方大片空色块真机上整片亮蓝，只给行上色
        groupList.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 8));
        groupList.setClipToPadding(false);
        groupAdapter = new GroupAdapter();
        groupList.setAdapter(groupAdapter);
        LinearLayout.LayoutParams groupLp = new LinearLayout.LayoutParams(Ui.dp(this, 160),
                ViewGroup.LayoutParams.MATCH_PARENT);
        groupLp.bottomMargin = Ui.dp(this, 12);
        browser.addView(groupList, groupLp);
        FrameLayout channelArea = new FrameLayout(this);
        channelList = new RecyclerView(this);
        channelList.setLayoutManager(new LinearLayoutManager(this));
        Ui.tune(channelList);
        channelList.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 8));
        channelList.setClipToPadding(false);
        channelAdapter = new ChannelAdapter();
        channelList.setAdapter(channelAdapter);
        channelArea.addView(channelList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        channelEmpty = Ui.text(this, "", 13, Ui.MUTED);
        channelEmpty.setGravity(Gravity.CENTER);
        channelEmpty.setVisibility(View.GONE);
        channelArea.addView(channelEmpty, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        browser.addView(channelArea, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        body.addView(browser, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 0.43f));

        page.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 播放器容器常驻：小屏贴左栏占位（同宽同位，不压分组），全屏铺满
        playerFrame = new FrameLayout(this);
        playerFrame.setBackgroundColor(Color.parseColor("#0D1524"));
        playerFrame.setFocusable(true);
        playerFrame.setFocusableInTouchMode(true);
        surface = new TextureView(this);
        playerFrame.addView(surface, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        playerFrame.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), Ui.dp(LiveActivity.this, 19));
            }
        });
        playerFrame.setClipToOutline(true);
        fsInfoTv = Ui.text(this, "", 18, Color.WHITE);
        fsInfoTv.setPadding(Ui.dp(this, 18), Ui.dp(this, 10), Ui.dp(this, 18), Ui.dp(this, 10));
        android.graphics.drawable.GradientDrawable fsBg = new android.graphics.drawable.GradientDrawable();
        fsBg.setColor(Color.argb(178, 0, 0, 0));
        fsBg.setCornerRadius(Ui.dp(this, 999));
        fsBg.setStroke(Ui.dp(this, 1), Color.argb(120, 255, 255, 255));
        fsInfoTv.setBackground(fsBg);
        fsInfoTv.setTypeface(Typeface.DEFAULT_BOLD);
        fsInfoTv.setSingleLine(true);
        fsInfoTv.setEllipsize(TextUtils.TruncateAt.END);
        fsInfoTv.setVisibility(View.GONE);
        FrameLayout.LayoutParams fsLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fsLp.gravity = Gravity.BOTTOM;
        fsLp.setMargins(Ui.dp(this, 44), 0, Ui.dp(this, 44), Ui.dp(this, 28));
        playerFrame.addView(fsInfoTv, fsLp);
        buildFsBar();
        // 播放器容器必须挂进 root：漏挂时 getParent() 为空，首次布局贴小窗就闪退，
        // 且画面视图不在视图树里永远没画面。先给 1x1，贴合占位后由 placePlayerSmall 定位；
        // 顺序在 page 之后、选择面板/抽屉之前，保证抽屉压在画面上。
        root.addView(playerFrame, new FrameLayout.LayoutParams(1, 1));
        playerFrame.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> {
            try {
                if (r - l != orr - ol || b - t != ob - ot) applySurfaceScale();
            } catch (Throwable ignored) {}
        });
        buildPickerPanel(root);
        buildDrawer(root);
        setContentView(root);

        // 小窗与占位同宽同位：占位尺寸一变就重新贴合，
        // 只开机量一次会在布局稳定后宽度对不上，右侧露一条面板底色缺口
        playerSlot.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> {
            try {
                int w = r - l;
                if (w <= 0) return;
                int wantH = Math.max(1, w * 9 / 16);
                if (b - t != wantH
                        && playerSlot.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams lp =
                            (LinearLayout.LayoutParams) playerSlot.getLayoutParams();
                    lp.height = wantH;
                    playerSlot.setLayoutParams(lp);
                }
                placePlayerSmall();
            } catch (Throwable ignored) {}
        });
    }

    /** 行焦点白框（圆角描边），选中底色与焦点框分离，同现版。 */
    private android.graphics.drawable.StateListDrawable rowFrame(float radius) {
        GradientDrawable focused = new GradientDrawable();
        focused.setColor(Color.TRANSPARENT);
        focused.setCornerRadius(Ui.dp(this, radius));
        focused.setStroke(Ui.dp(this, 2), Color.WHITE);
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(Color.TRANSPARENT);
        normal.setCornerRadius(Ui.dp(this, radius));
        android.graphics.drawable.StateListDrawable s =
                new android.graphics.drawable.StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, focused);
        s.addState(new int[]{}, normal);
        return s;
    }

    private void placePlayerSmall() {
        if (fullscreen || playerFrame == null || playerSlot == null) return;
        if (!(playerFrame.getParent() instanceof View)) return;
        int[] loc = new int[2];
        playerSlot.getLocationOnScreen(loc);
        int[] rootLoc = new int[2];
        ((View) playerFrame.getParent()).getLocationOnScreen(rootLoc);
        int slotW = playerSlot.getWidth();
        int w = Math.max(1, slotW);
        int h = slotW > 0 ? w * 9 / 16 : Ui.dp(this, 398);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        // 画面贴满左栏内宽、上下无黑边带：与占位同宽同位零偏移，
        // 圆角裁切与面板贴合（Koh 真机：小窗一圈黑边清理掉）
        lp.leftMargin = loc[0] - rootLoc[0];
        lp.topMargin = loc[1] - rootLoc[1];
        playerFrame.setLayoutParams(lp);
        playerFrame.post(this::applySurfaceScale);
    }

    private void setStatus(String s) {
        if (stripSub != null && (!statusNotice || s.startsWith("正在播放"))) stripSub.setText(s);
        if (fullscreen) showFsInfo(s);
    }

    private void showFsInfo() { showFsInfo(stripSub == null ? "" : stripSub.getText().toString()); }

    private void showFsInfo(String status) {
        if (!fullscreen || fsInfoTv == null) return;
        String name = playingChannelName();
        fsInfoTv.setText(TextUtils.isEmpty(name) ? status
                : (TextUtils.isEmpty(status) ? name : name + " · " + status));
        fsInfoTv.setVisibility(View.VISIBLE);
        main.removeCallbacks(hideFsInfo);
        main.postDelayed(hideFsInfo, 3500);
    }

    // ------------------------------------------------------------ 数据
    /** 刷新接口：真重拉接口配置（照首页 reloadConfig），再重载直播；
     *  只填了直播源没填接口时直接重载直播。 */
    private void refreshInterface() {
        String apiUrl = Prefs.str(HawkConfig.API_URL, "");
        if (TextUtils.isEmpty(apiUrl)) { loadLive(); return; }
        Toast.makeText(this, "正在刷新接口…", Toast.LENGTH_SHORT).show();
        if (stripSub != null) stripSub.setText("正在刷新接口…");
        new Thread(() -> ApiConfig.get().loadConfig(true, new ApiConfig.LoadConfigCallback() {
            @Override public void success() {
                String spider = ApiConfig.get().getSpider();
                if (!TextUtils.isEmpty(spider)) {
                    ApiConfig.get().loadJar(true, spider, new ApiConfig.LoadConfigCallback() {
                        @Override public void success() { main.post(LiveActivity.this::loadLive); }
                        @Override public void error(String msg) { main.post(LiveActivity.this::loadLive); }
                        @Override public void notice(String msg) {}
                    });
                } else {
                    main.post(LiveActivity.this::loadLive);
                }
            }
            @Override public void error(String msg) {
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    showLiveEmpty("接口刷新失败", "接口加载失败，按「刷新接口」重试，或到设置检查接口地址。");
                });
            }
            @Override public void notice(String msg) {}
        }, LiveActivity.this), "refresh-live-api").start();
    }

    private void loadLive() {
        String liveUrl = Prefs.str(HawkConfig.LIVE_API_URL, "");
        String apiUrl = Prefs.str(HawkConfig.API_URL, "");
        if (TextUtils.isEmpty(liveUrl) && TextUtils.isEmpty(apiUrl)) {
            showLiveEmpty("还没有直播源", "到「设置」添加直播，或填接口地址后再来。");
            return;
        }
        if (stripSub != null) stripSub.setText("正在加载直播…");
        if (channelEmpty != null) channelEmpty.setVisibility(View.GONE);
        final int seq = ++liveLoadSeq;
        new Thread(() -> {
            LiveLoader.Result r;
            try {
                r = LiveLoader.load();
            } catch (Throwable th) {
                r = new LiveLoader.Result();
                r.error = "直播加载失败，按「刷新接口」重试，或换个直播源。";
            }
            final LiveLoader.Result result = r;
            main.post(() -> {
                // 切源/刷新连发时只认最后一次，旧结果回来不盖新源
                if (seq != liveLoadSeq || isFinishing() || isDestroyed()) return;
                try {
                    onLiveReady(result, true);
                } catch (Throwable th) {
                    showLiveEmpty("直播加载失败", "直播数据有问题，按「刷新接口」重试，或换个直播源。");
                }
            });
        }, "load-live").start();
    }

    /** 清洗上游数据：null 分组/频道直接剔除，后面所有 get() 才安全。 */
    private List<LiveChannelGroup> sanitizeGroups(List<LiveChannelGroup> raw) {
        List<LiveChannelGroup> out = new ArrayList<>();
        if (raw == null) return out;
        for (LiveChannelGroup g : raw) {
            if (g == null) continue;
            try {
                List<LiveChannelItem> list = g.getLiveChannels();
                if (list != null && list.contains(null)) {
                    ArrayList<LiveChannelItem> clean = new ArrayList<>();
                    for (LiveChannelItem item : list) if (item != null) clean.add(item);
                    g.setLiveChannels(clean);
                }
            } catch (Throwable ignored) {}
            out.add(g);
        }
        return out;
    }

    private void onLiveReady(LiveLoader.Result r, boolean autoplay) {
        if (r == null) {
            showLiveEmpty("直播源加载失败", "直播数据有问题，按「刷新接口」重试，或换个直播源。");
            return;
        }
        variantNames = r.variantNames == null ? new ArrayList<>() : r.variantNames;
        variantIndex = r.variantIndex;
        logoTemplate = r.logoTemplate == null ? "" : r.logoTemplate;
        configEpg = r.configEpg == null ? "" : r.configEpg;
        updateSourceBtn();
        groups = sanitizeGroups(r.groups);
        loadFavoritesForVariant();
        // 台标框默认深色（之前就是深色）：白底时 CCTV 白字图标看不见
        darkLogo = Prefs.bool(darkLogoKey(), true);
        applyLogoTheme();
        configCatchup = readConfigCatchup();
        if (groupAdapter != null) groupAdapter.notifyDataSetChanged();
        if (drawerGroupList != null && drawerGroupList.getAdapter() != null) {
            drawerGroupList.getAdapter().notifyDataSetChanged();
        }
        if (groups.isEmpty()) {
            showLiveEmpty("直播源加载失败", TextUtils.isEmpty(r.error)
                    ? "接口里没有直播频道，换个接口或到设置添加直播。" : r.error);
            if (refreshBtn != null) refreshBtn.requestFocus();
            return;
        }
        if (channelEmpty != null) channelEmpty.setVisibility(View.GONE);
        // 自动播上次频道，找不到播第一个分组第一个频道（照现版）
        int[] target = autoplay ? findAutoplayTarget() : null;
        if (target != null && target.length >= 2
                && target[1] >= 0 && target[1] < channelsOf(target[0]).size()) {
            browseGroup = target[0];
            selectGroup(browseGroup);
            LiveChannelItem item = channelsOf(target[0]).get(target[1]);
            startChannel(target[0], target[1],
                    rememberedLine(item, channelName(item, target[1])));
            if (!firstLoadDone) {
                firstLoadDone = true;
                channelList.post(() -> focusChannelRow(browseRowOfPlaying()));
            }
        } else {
            selectGroup(0);
            if (!firstLoadDone) {
                firstLoadDone = true;
                groupList.post(() -> focusGroupRow(1));
            }
        }
    }

    private int[] findAutoplayTarget() {
        // 上次频道照 A 键 last_live_channel_name，旧 native_ 键迁移读
        String last = Prefs.str(HawkConfig.LIVE_CHANNEL, "");
        if (TextUtils.isEmpty(last)) last = Prefs.str("native_live_last_channel", "");
        if (!TextUtils.isEmpty(last)) {
            for (int g = 0; g < groups.size(); g++) {
                List<LiveChannelItem> list = channelsOf(g);
                for (int c = 0; c < list.size(); c++) {
                    if (last.equals(channelName(list.get(c), c))) return new int[]{g, c};
                }
            }
        }
        for (int g = 0; g < groups.size(); g++) {
            if (!channelsOf(g).isEmpty()) return new int[]{g, 0};
        }
        return null;
    }

    private void updateSourceBtn() {
        String name = variantIndex >= 0 && variantIndex < variantNames.size()
                ? variantNames.get(variantIndex) : "";
        String custom = Prefs.str(HawkConfig.LIVE_API_URL, "");
        if (TextUtils.isEmpty(name)) name = TextUtils.isEmpty(custom) ? "直播源" : "自定义直播";
        if (sourceBtn != null) sourceBtn.setText(name);
    }

    // ------------------------------------------------------------ 选择面板（直播源/线路）
    private void buildPickerPanel(FrameLayout root) {
        pickerPanel = new FrameLayout(this);
        pickerPanel.setBackgroundColor(Color.argb(170, 0, 0, 0));
        pickerPanel.setVisibility(View.GONE);
        // 无框收窄，与站源选择统一：标题+胶囊行悬浮，宽 228dp
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        pickerTitle = Ui.text(this, "选择直播源", 20, Ui.TEXT);
        pickerTitle.setTypeface(Typeface.DEFAULT_BOLD);
        panel.addView(pickerTitle);
        pickerList = new RecyclerView(this);
        pickerList.setLayoutManager(new LinearLayoutManager(this));
        Ui.tune(pickerList);
        pickerList.setAdapter(new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            @NonNull @Override
            public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int vt) {
                Button b = Ui.capsule(LiveActivity.this, "");
                b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
                b.setSingleLine(true);
                b.setEllipsize(TextUtils.TruncateAt.END);
                RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.topMargin = Ui.dp(LiveActivity.this, 8);
                b.setLayoutParams(lp);
                return new RecyclerView.ViewHolder(b) {};
            }
            @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder h, int pos) {
                Button b = (Button) h.itemView;
                b.setText(pickerItems.get(pos));
                b.setOnClickListener(v -> {
                    int p = h.getBindingAdapterPosition();
                    if (p >= 0) onPickerPicked(p);
                });
            }
            @Override public int getItemCount() { return pickerItems.size(); }
        });
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        llp.topMargin = Ui.dp(this, 10);
        panel.addView(pickerList, llp);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                Ui.dp(this, 228), Ui.dp(this, 520));
        plp.gravity = Gravity.CENTER;
        pickerPanel.addView(panel, plp);
        root.addView(pickerPanel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void showPicker(int kind, String title, List<String> items, int focusPos) {
        pickerKind = kind;
        pickerTitle.setText(title);
        pickerItems = items;
        pickerList.getAdapter().notifyDataSetChanged();
        pickerPanel.setVisibility(View.VISIBLE);
        int target = Math.max(0, Math.min(focusPos, items.size() - 1));
        pickerList.scrollToPosition(target);
        pickerList.post(() -> {
            RecyclerView.ViewHolder vh = pickerList.findViewHolderForAdapterPosition(target);
            if (vh != null) vh.itemView.requestFocus();
        });
    }

    private void hidePicker() {
        pickerPanel.setVisibility(View.GONE);
        if (pickerKind == 2) lineBtn.requestFocus();
        else sourceBtn.requestFocus();
    }

    private void showVariantPicker() {
        // 只有一个源也出选择面板（当前源 + 添加入口），不再直接跳设置页
        List<String> items = new ArrayList<>();
        for (int i = 0; i < variantNames.size(); i++) {
            items.add((i == variantIndex ? "● " : "") + variantNames.get(i));
        }
        if (items.isEmpty()) items.add("● 当前直播源");
        items.add("＋ 添加直播源");
        showPicker(1, "选择直播源", items, Math.max(0, variantIndex));
    }

    private void showLinePicker() {
        List<LiveChannelItem> list = channelsOf(playingGroup);
        if (playingChannel < 0 || playingChannel >= list.size()) return;
        List<String> urls = list.get(playingChannel).getChannelUrls();
        if (urls == null || urls.size() <= 1) return;
        List<String> names = list.get(playingChannel).getChannelSourceNames();
        List<String> items = new ArrayList<>();
        for (int i = 0; i < urls.size(); i++) {
            String n = names != null && i < names.size() && !TextUtils.isEmpty(names.get(i))
                    ? names.get(i) : "线路 " + (i + 1);
            items.add((i == playingLine ? "● " : "") + n);
        }
        showPicker(2, "选择线路", items, playingLine);
    }

    private void onPickerPicked(int pos) {
        pickerPanel.setVisibility(View.GONE);
        if (pickerKind == 2) {
            if (pos != playingLine) startChannel(playingGroup, playingChannel, pos);
            lineBtn.requestFocus();
            return;
        }
        if (pos >= variantNames.size()) {
            startActivity(new Intent(this, SettingsActivity.class)
                    .putExtra("pane", "直播配置"));
            return;
        }
        if (pos == variantIndex) { sourceBtn.requestFocus(); return; }
        if (stripSub != null) stripSub.setText("正在切换直播源…");
        final int seq = ++liveLoadSeq;
        new Thread(() -> {
            LiveLoader.Result r;
            try {
                r = LiveLoader.switchVariant(pos);
            } catch (Throwable th) {
                r = new LiveLoader.Result();
                r.error = "直播源切换失败，换一个看看。";
            }
            final LiveLoader.Result result = r;
            main.post(() -> {
                if (seq != liveLoadSeq || isFinishing() || isDestroyed()) return;
                firstLoadDone = false;
                try {
                    onLiveReady(result, true);
                } catch (Throwable th) {
                    showLiveEmpty("直播源切换失败", "直播数据有问题，按「刷新接口」重试，或换个直播源。");
                }
            });
        }, "switch-live").start();
    }

    // ------------------------------------------------------------ 全屏抽屉
    private void buildDrawer(FrameLayout root) {
        drawer = new LinearLayout(this);
        drawer.setOrientation(LinearLayout.VERTICAL);
        drawer.setBackgroundColor(Color.argb(225, 8, 12, 20));
        drawer.setPadding(Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14));
        drawer.setVisibility(View.GONE);
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        String[] names = {"频道", "线路", "节目单", "设置"};
        for (int i = 0; i < 4; i++) {
            final int tab = i;
            drawerTabs[i] = Ui.capsule(this, names[i]);
            drawerTabs[i].setPadding(Ui.dp(this, 14), Ui.dp(this, 7), Ui.dp(this, 14), Ui.dp(this, 7));
            drawerTabs[i].setSingleLine(true);
            drawerTabs[i].setOnClickListener(v -> setDrawerTab(tab, true));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.leftMargin = Ui.dp(this, 6);
            tabs.addView(drawerTabs[i], lp);
        }
        drawer.addView(tabs);

        // 频道页：左分组（含我的收藏）+ 右频道，焦点划过分组即换组（照 A）
        drawerChannelPane = new LinearLayout(this);
        drawerChannelPane.setOrientation(LinearLayout.HORIZONTAL);
        drawerGroupList = new RecyclerView(this);
        drawerGroupList.setLayoutManager(new LinearLayoutManager(this));
        Ui.tune(drawerGroupList);
        drawerGroupList.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 8));
        drawerGroupList.setClipToPadding(false);
        drawerGroupList.setAdapter(new DrawerGroupAdapter());
        drawerChannelPane.addView(drawerGroupList, new LinearLayout.LayoutParams(
                Ui.dp(this, 128), ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout drawerChannelArea = new FrameLayout(this);
        drawerChannelList = new RecyclerView(this);
        drawerChannelList.setLayoutManager(new LinearLayoutManager(this));
        Ui.tune(drawerChannelList);
        drawerChannelList.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 8));
        drawerChannelList.setClipToPadding(false);
        drawerChannelList.setAdapter(new DrawerChannelAdapter());
        drawerChannelArea.addView(drawerChannelList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        drawerChannelEmpty = Ui.text(this, "", 13, Ui.MUTED);
        drawerChannelEmpty.setGravity(Gravity.CENTER);
        drawerChannelEmpty.setVisibility(View.GONE);
        drawerChannelArea.addView(drawerChannelEmpty, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        drawerChannelPane.addView(drawerChannelArea, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        LinearLayout.LayoutParams paneLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        paneLp.topMargin = Ui.dp(this, 10);
        drawer.addView(drawerChannelPane, paneLp);

        // 节目单页日期行（7 天）
        drawerDayRow = new LinearLayout(this);
        drawerDayRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 7; i++) {
            final int offset = i;
            drawerDayChips[i] = Ui.capsule(this, dayLabel(offset));
            drawerDayChips[i].setPadding(Ui.dp(this, 10), Ui.dp(this, 5),
                    Ui.dp(this, 10), Ui.dp(this, 5));
            drawerDayChips[i].setOnClickListener(v -> selectEpgDay(offset, true));
            LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) chipLp.leftMargin = Ui.dp(this, 5);
            drawerDayRow.addView(drawerDayChips[i], chipLp);
        }
        LinearLayout.LayoutParams dayLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dayLp.topMargin = Ui.dp(this, 10);
        drawer.addView(drawerDayRow, dayLp);

        drawerList = new RecyclerView(this);
        drawerList.setLayoutManager(new LinearLayoutManager(this));
        Ui.tune(drawerList);
        drawerList.setAdapter(new DrawerAdapter());
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        dlp.topMargin = Ui.dp(this, 10);
        drawer.addView(drawerList, dlp);

        // 设置页：比例/超时/台标底/倍速/收藏/地址，选项真生效
        drawerSettingsScroll = new android.widget.ScrollView(this);
        drawerSettingsScroll.setFocusable(false);
        drawerSettingsScroll.setVerticalScrollBarEnabled(false);
        drawerSettingsCol = new LinearLayout(this);
        drawerSettingsCol.setOrientation(LinearLayout.VERTICAL);
        drawerSettingsScroll.addView(drawerSettingsCol);
        LinearLayout.LayoutParams setLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        setLp.topMargin = Ui.dp(this, 10);
        drawer.addView(drawerSettingsScroll, setLp);

        // 抽屉按内容收窄，不留大空白：频道页分组128+频道236+边距28=392
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.dp(this, 392),
                ViewGroup.LayoutParams.MATCH_PARENT);
        lp.gravity = Gravity.START;
        root.addView(drawer, lp);
    }

    private void openDrawer(int tab) {
        if (drawer == null) return;
        drawerOpen = true;
        hideFsBar();
        drawer.setVisibility(View.VISIBLE);
        drawer.bringToFront();
        if (tab == 0 && playingGroup >= 0 && browseGroup != playingGroup) {
            selectGroup(playingGroup);
        }
        setDrawerTab(tab, true);
    }

    private void closeDrawer() {
        drawerOpen = false;
        if (drawer != null) drawer.setVisibility(View.GONE);
        if (playerFrame != null) playerFrame.requestFocus();
    }

    private void setDrawerTab(int tab, boolean focusList) {
        if (drawer == null || drawerChannelPane == null || drawerDayRow == null
                || drawerList == null || drawerSettingsScroll == null) return;
        drawerTab = Math.max(0, Math.min(3, tab));
        tab = drawerTab;
        // 各页按内容宽：频道392/线路340/节目单452(7天胶囊)/设置440
        int[] drawerWidths = {392, 340, 452, 440};
        ViewGroup.LayoutParams dlp2 = drawer.getLayoutParams();
        if (dlp2 != null && dlp2.width != Ui.dp(this, drawerWidths[tab])) {
            dlp2.width = Ui.dp(this, drawerWidths[tab]);
            drawer.setLayoutParams(dlp2);
        }
        for (int i = 0; i < 4; i++) {
            if (drawerTabs[i] != null) {
                drawerTabs[i].setTextColor(Ui.capsuleTextColor(i == tab ? Ui.PINK : Ui.TEXT));
            }
        }
        drawerChannelPane.setVisibility(tab == 0 ? View.VISIBLE : View.GONE);
        drawerDayRow.setVisibility(tab == 2 ? View.VISIBLE : View.GONE);
        drawerList.setVisibility(tab == 1 || tab == 2 ? View.VISIBLE : View.GONE);
        drawerSettingsScroll.setVisibility(tab == 3 ? View.VISIBLE : View.GONE);
        if (tab == 0) {
            if (drawerGroupList.getAdapter() != null) {
                drawerGroupList.getAdapter().notifyDataSetChanged();
            }
            if (drawerChannelList.getAdapter() != null) {
                drawerChannelList.getAdapter().notifyDataSetChanged();
            }
            syncDrawerChannelEmpty();
            if (focusList) {
                int row = browseRowOfPlaying();
                drawerChannelList.scrollToPosition(Math.max(0, row));
                drawerChannelList.post(() -> focusRow(drawerChannelList, row, 50));
            }
            return;
        }
        if (tab == 3) {
            buildSettingsRows();
            if (focusList) drawerSettingsCol.post(() -> {
                if (!settingRows.isEmpty() && !settingRows.get(0).isEmpty()) {
                    settingRows.get(0).get(Math.min(playScale, settingRows.get(0).size() - 1))
                            .requestFocus();
                } else if (drawerTabs[3] != null) drawerTabs[3].requestFocus();
            });
            return;
        }
        syncDayChips();
        if (drawerList.getAdapter() != null) drawerList.getAdapter().notifyDataSetChanged();
        int target = drawerTargetRow();
        drawerList.scrollToPosition(Math.max(0, target));
        if (focusList) {
            drawerList.post(() -> {
                RecyclerView.ViewHolder vh =
                        drawerList.findViewHolderForAdapterPosition(Math.max(0, target));
                if (vh != null) vh.itemView.requestFocus();
                else if (drawerTabs[drawerTab] != null) drawerTabs[drawerTab].requestFocus();
            });
        }
    }

    private void syncDrawerChannelEmpty() {
        if (drawerChannelEmpty == null) return;
        boolean empty = browseEntries().isEmpty();
        drawerChannelEmpty.setText(browseGroup == FAV_GROUP ? "暂无收藏频道" : "当前分组暂无频道");
        drawerChannelEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
    }

    private int drawerCount() {
        if (drawerTab == 1) {
            List<LiveChannelItem> list = channelsOf(playingGroup);
            if (playingChannel < 0 || playingChannel >= list.size()) return 0;
            List<String> urls = list.get(playingChannel).getChannelUrls();
            return urls == null ? 0 : urls.size();
        }
        if (drawerTab == 2) return programs.size();
        return 0;
    }

    private int drawerTargetRow() {
        if (drawerTab == 1) return Math.max(0, playingLine);
        if (drawerTab == 2) {
            if (replayProgram != null) {
                for (int i = 0; i < programs.size(); i++) {
                    if (programs.get(i) != null
                            && programs.get(i).start == replayProgram.start
                            && TextUtils.equals(programs.get(i).title, replayProgram.title)) return i;
                }
            }
            return Math.max(0, currentProgramIndex());
        }
        return 0;
    }

    private class DrawerGroupAdapter extends RecyclerView.Adapter<DrawerGroupAdapter.Holder> {
        class Holder extends RecyclerView.ViewHolder {
            TextView text;
            View bar;
            Holder(View root, TextView t, View b) { super(root); text = t; bar = b; }
        }
        @NonNull @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int vt) {
            FrameLayout row = new FrameLayout(LiveActivity.this);
            row.setFocusable(true);
            row.setFocusableInTouchMode(true);
            row.setForeground(rowFrame(12));
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(LiveActivity.this, 46));
            lp.setMargins(Ui.dp(LiveActivity.this, 6), Ui.dp(LiveActivity.this, 2),
                    Ui.dp(LiveActivity.this, 6), Ui.dp(LiveActivity.this, 2));
            row.setLayoutParams(lp);
            View bar = new View(LiveActivity.this);
            bar.setBackground(panelBg(Ui.PINK, 3, 0));
            FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                    Ui.dp(LiveActivity.this, 3), Ui.dp(LiveActivity.this, 18));
            barLp.gravity = Gravity.CENTER_VERTICAL | Gravity.START;
            row.addView(bar, barLp);
            TextView t = Ui.text(LiveActivity.this, "", 15, Ui.MUTED);
            t.setGravity(Gravity.CENTER);
            t.setMaxLines(2);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setPadding(Ui.dp(LiveActivity.this, 8), 0, Ui.dp(LiveActivity.this, 8), 0);
            row.addView(t, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            return new Holder(row, t, bar);
        }
        @Override public void onBindViewHolder(@NonNull Holder h, int pos) {
            int group = pos == 0 ? FAV_GROUP : pos - 1;
            boolean selected = group == browseGroup;
            h.text.setText(groupName(group));
            h.text.setTextColor(selected ? Ui.TEXT : Ui.MUTED);
            h.text.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            h.bar.setVisibility(selected ? View.VISIBLE : View.GONE);
            h.itemView.setBackground(selected
                    ? panelBg(Color.parseColor("#1A2947"), 12, 0) : null);
            h.itemView.setOnClickListener(v -> {
                flushPendingGroup();
                selectGroup(group);
                if (!browseEntries().isEmpty()) {
                    drawerChannelList.post(() -> focusRow(drawerChannelList, browseRowOfPlaying(), 50));
                }
            });
            h.itemView.setOnFocusChangeListener((v, focused) -> {
                if (!focused) return;
                centerScroll(drawerGroupList, pos, 46);
                if (group != browseGroup) {
                    pendingGroup = group;
                    main.removeCallbacks(applyPendingGroup);
                    main.postDelayed(applyPendingGroup, 140);
                }
            });
        }
        @Override public int getItemCount() { return (groups == null ? 0 : groups.size()) + 1; }
    }

    private class DrawerChannelAdapter extends RecyclerView.Adapter<DrawerChannelAdapter.Holder> {
        class Holder extends RecyclerView.ViewHolder {
            FrameLayout logoBox;
            ImageView logo;
            TextView initials;
            TextView number;
            TextView name;
            TextView tag;
            TextView favMark;
            TextView playingMark;
            Holder(View root) { super(root); }
        }
        @NonNull @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int vt) {
            LinearLayout row = new LinearLayout(LiveActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setFocusable(true);
            row.setFocusableInTouchMode(true);
            row.setForeground(rowFrame(12));
            row.setPadding(Ui.dp(LiveActivity.this, 8), Ui.dp(LiveActivity.this, 7),
                    Ui.dp(LiveActivity.this, 8), Ui.dp(LiveActivity.this, 7));
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(LiveActivity.this, 50));
            lp.setMargins(Ui.dp(LiveActivity.this, 6), Ui.dp(LiveActivity.this, 2),
                    Ui.dp(LiveActivity.this, 6), 0);
            row.setLayoutParams(lp);
            Holder h = new Holder(row);
            h.logoBox = new FrameLayout(LiveActivity.this);
            h.initials = Ui.text(LiveActivity.this, "", 11, Ui.MUTED);
            h.initials.setGravity(Gravity.CENTER);
            h.logoBox.addView(h.initials, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            h.logo = new ImageView(LiveActivity.this);
            h.logo.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            int pad = Ui.dp(LiveActivity.this, 4);
            h.logo.setPadding(pad, pad, pad, pad);
            h.logoBox.addView(h.logo, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            row.addView(h.logoBox, new LinearLayout.LayoutParams(
                    Ui.dp(LiveActivity.this, 36), Ui.dp(LiveActivity.this, 32)));
            h.number = Ui.text(LiveActivity.this, "", 11, Ui.MUTED);
            h.number.setTypeface(Typeface.DEFAULT_BOLD);
            LinearLayout.LayoutParams numLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            numLp.leftMargin = Ui.dp(LiveActivity.this, 8);
            row.addView(h.number, numLp);
            h.name = Ui.text(LiveActivity.this, "", 15, Ui.TEXT);
            h.name.setSingleLine(true);
            h.name.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            nameLp.leftMargin = Ui.dp(LiveActivity.this, 6);
            row.addView(h.name, nameLp);
            h.tag = Ui.text(LiveActivity.this, "", 10, Ui.MUTED);
            h.tag.setBackground(panelBg(Color.argb(50, 255, 255, 255), 4, 0));
            h.tag.setPadding(Ui.dp(LiveActivity.this, 5), Ui.dp(LiveActivity.this, 1),
                    Ui.dp(LiveActivity.this, 5), Ui.dp(LiveActivity.this, 1));
            row.addView(h.tag);
            h.favMark = Ui.text(LiveActivity.this, "♥", 14, Ui.PINK);
            LinearLayout.LayoutParams favLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            favLp.leftMargin = Ui.dp(LiveActivity.this, 6);
            row.addView(h.favMark, favLp);
            h.playingMark = Ui.text(LiveActivity.this, "播放中", 10, Ui.PINK);
            LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            playLp.leftMargin = Ui.dp(LiveActivity.this, 6);
            row.addView(h.playingMark, playLp);
            return h;
        }
        @Override public void onBindViewHolder(@NonNull Holder h, int pos) {
            List<int[]> entries = browseEntries();
            if (pos < 0 || pos >= entries.size()) return;
            int group = entries.get(pos)[0];
            int channel = entries.get(pos)[1];
            if (channel < 0 || channel >= channelsOf(group).size()) return;
            LiveChannelItem item = channelsOf(group).get(channel);
            if (item == null) return;
            String name = channelName(item, channel);
            boolean playing = group == playingGroup && channel == playingChannel;
            h.itemView.setBackground(playing
                    ? panelBg(Color.parseColor("#1A2947"), 12, 0) : null);
            h.logoBox.setBackground(logoBoxBg());
            h.initials.setTextColor(darkLogo ? Ui.MUTED : Color.parseColor("#5A6B80"));
            h.number.setText(String.format(Locale.ROOT, "%03d", channel + 1));
            h.number.setTextColor(playing ? Ui.PINK : Ui.MUTED);
            h.name.setText(name);
            h.name.setTextColor(playing ? Ui.PINK : Ui.TEXT);
            h.name.setTypeface(playing ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            List<String> urls = item.getChannelUrls();
            int lines = urls == null ? 0 : urls.size();
            h.tag.setText(lines > 1 ? lines + "线" : "");
            h.tag.setVisibility(lines > 1 ? View.VISIBLE : View.GONE);
            h.favMark.setVisibility(isFavorite(group, channel) ? View.VISIBLE : View.GONE);
            h.playingMark.setVisibility(playing ? View.VISIBLE : View.GONE);
            h.initials.setText(name.isEmpty() ? "" : name.substring(0, 1));
            loadLogo(h.logo, h.initials, item, name);
            h.itemView.setOnClickListener(v -> {
                if (group == playingGroup && channel == playingChannel && replayProgram == null) {
                    closeDrawer();
                } else {
                    startChannel(group, channel, rememberedLine(item, name));
                    closeDrawer();
                }
            });
            h.itemView.setOnLongClickListener(v -> {
                toggleFavorite(group, channel);
                return true;
            });
        }
        @Override public int getItemCount() { return browseEntries().size(); }
    }

    private class DrawerAdapter extends RecyclerView.Adapter<DrawerAdapter.Holder> {
        class Holder extends RecyclerView.ViewHolder {
            TextView text;
            Holder(TextView t) { super(t); text = t; }
        }
        @NonNull @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int vt) {
            TextView t = Ui.text(LiveActivity.this, "", 14, Ui.TEXT);
            t.setFocusable(true);
            t.setFocusableInTouchMode(true);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setPadding(Ui.dp(LiveActivity.this, 12), 0, Ui.dp(LiveActivity.this, 12), 0);
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(LiveActivity.this, 44));
            lp.topMargin = Ui.dp(LiveActivity.this, 2);
            t.setLayoutParams(lp);
            return new Holder(t);
        }
        @Override public void onBindViewHolder(@NonNull Holder h, int pos) {
            boolean current = false;
            String label;
            if (pos < 0 || pos >= drawerCount()) return;
            if (drawerTab == 1) {
                if (playingChannel < 0 || playingChannel >= channelsOf(playingGroup).size()) return;
                LiveChannelItem item = channelsOf(playingGroup).get(playingChannel);
                if (item == null) return;
                List<String> names = item.getChannelSourceNames();
                label = names != null && pos < names.size() && !TextUtils.isEmpty(names.get(pos))
                        ? names.get(pos) : "线路 " + (pos + 1);
                current = pos == playingLine;
            } else {
                LiveEpgNative.Program p = programs.get(pos);
                if (p == null) return;
                label = timeText(p.start) + "  " + (p.title == null ? "" : p.title) + programTag(p);
                current = isReplayProgram(p)
                        || (epgDayOffset == 0 && pos == currentProgramIndex());
            }
            h.text.setText((current ? "● " : "") + label);
            h.text.setTextColor(Ui.capsuleTextColor(current ? Ui.PINK : Ui.TEXT));
            android.graphics.drawable.StateListDrawable bg =
                    new android.graphics.drawable.StateListDrawable();
            bg.addState(new int[]{android.R.attr.state_focused},
                    panelBg(Color.WHITE, 12, Color.WHITE));
            bg.addState(new int[]{},
                    panelBg(Color.argb(112, 0, 0, 0), 12, Color.argb(160, 255, 255, 255)));
            h.text.setBackground(bg);
            h.itemView.setOnClickListener(v -> {
                int p = h.getBindingAdapterPosition();
                if (p < 0) return;
                if (drawerTab == 1) {
                    if (p != playingLine) startChannel(playingGroup, playingChannel, p);
                    closeDrawer();
                } else if (p < programs.size()) {
                    onProgramClicked(programs.get(p));
                }
            });
        }
        @Override public int getItemCount() { return drawerCount(); }
    }
    // ------------------------------------------------------------ 节目单（7 天，照 A 数据源链）
    private String dayLabel(int offset) {
        if (offset == 0) return "今天";
        if (offset == 1) return "昨天";
        if (offset == 2) return "前天";
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.DAY_OF_YEAR, -offset);
        return String.format(Locale.ROOT, "%02d-%02d",
                cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH));
    }

    private void syncDayChips() {
        for (int i = 0; i < 7; i++) {
            if (dayChips[i] != null) {
                dayChips[i].setText(dayLabel(i));
                dayChips[i].setTextColor(Ui.capsuleTextColor(
                        i == epgDayOffset ? Ui.PINK : Ui.TEXT));
            }
            if (drawerDayChips[i] != null) {
                drawerDayChips[i].setText(dayLabel(i));
                drawerDayChips[i].setTextColor(Ui.capsuleTextColor(
                        i == epgDayOffset ? Ui.PINK : Ui.TEXT));
            }
        }
    }

    private void selectEpgDay(int offset, boolean focusList) {
        epgDayOffset = Math.max(0, Math.min(6, offset));
        syncDayChips();
        List<LiveEpgNative.Program> day = dayCache.get(epgDayOffset);
        programs = day == null ? new ArrayList<>() : day;
        if (programAdapter != null) programAdapter.notifyDataSetChanged();
        if (drawerList != null && drawerList.getAdapter() != null) {
            drawerList.getAdapter().notifyDataSetChanged();
        }
        if (programEmpty != null) {
            programEmpty.setText(day == null ? "节目单加载中…"
                    : supportsCatchup() ? "这一天暂无节目单" : "这一天暂无节目单（当前频道暂不支持回看）");
            programEmpty.setVisibility(programs.isEmpty() ? View.VISIBLE : View.GONE);
        }
        int target = drawerTargetRow();
        if (!programs.isEmpty() && programList != null) {
            programList.scrollToPosition(Math.max(0, target - 1));
            if (drawerOpen && drawerTab == 2) {
                drawerList.scrollToPosition(Math.max(0, target));
            }
        }
        updateStripProgram();
        updateEpgProgress();
    }

    private void loadEpg(String channelName, String channelLogo, LiveChannelItem item) {
        final int seq = ++epgSeq;
        // 换台真取消旧台在途请求（不只是丢结果），新台不等旧台串行跑完七天
        if (epgToken != null) epgToken.cancel();
        final LiveEpgNative.Token token = new LiveEpgNative.Token();
        epgToken = token;
        epgChannelName = channelName;
        epgDayOffset = 0;
        dayCache.clear();
        todayPrograms = new ArrayList<>();
        programs = new ArrayList<>();
        if (programAdapter != null) programAdapter.notifyDataSetChanged();
        if (programEmpty != null) {
            programEmpty.setText("节目单加载中…");
            programEmpty.setVisibility(View.VISIBLE);
        }
        syncDayChips();
        updateEpgProgress();
        String tagName = channelName == null ? "" : channelName;
        try {
            String[] resolved = LiveEpgNative.resolveLogoAndTag(channelName, channelLogo, logoTemplate);
            if (resolved != null && resolved.length > 1 && resolved[1] != null) {
                tagName = resolved[1];
            }
        } catch (Throwable ignored) {}
        final String tag = tagName;
        new Thread(() -> {
            try {
                // 今天先到先发布，过去 6 天后台补齐供回看（照 A session.today/rest）
                List<LiveEpgNative.Program> today = LiveEpgNative.today(channelName, tag,
                        configEpg, item == null ? "" : item.getChannelEpg(),
                        item == null ? "" : item.getChannelTvgId(),
                        item == null ? "" : item.getChannelTvgName(), token);
                main.post(() -> {
                    if (seq != epgSeq || isFinishing() || isDestroyed()) return;
                    todayPrograms = today == null ? new ArrayList<>() : today;
                    dayCache.put(0, todayPrograms);
                    if (epgDayOffset == 0) selectEpgDay(0, false);
                    updateStripProgram();
                    updateEpgProgress();
                    syncFsBar();
                });
                for (int offset = 1; offset < 7; offset++) {
                    if (seq != epgSeq || token.cancelled) return;
                    List<LiveEpgNative.Program> day;
                    try {
                        day = fetchDayPrograms(offset, channelName, tag, item, token);
                    } catch (Throwable th) {
                        day = new ArrayList<>();
                    }
                    final int off = offset;
                    final List<LiveEpgNative.Program> dayResult =
                            day == null ? new ArrayList<>() : day;
                    main.post(() -> {
                        if (seq != epgSeq || isFinishing() || isDestroyed()) return;
                        dayCache.put(off, dayResult);
                        if (epgDayOffset == off) selectEpgDay(off, false);
                    });
                }
            } catch (Throwable th) {
                // 节目单拉不到只留空状态，绝不拖崩播放
                main.post(() -> {
                    if (seq != epgSeq || isFinishing() || isDestroyed()) return;
                    if (programEmpty != null && programs.isEmpty()) {
                        programEmpty.setText("这一天暂无节目单");
                        programEmpty.setVisibility(View.VISIBLE);
                    }
                });
            }
        }, "live-epg").start();
    }

    /** 过去某天节目单：与今天共用 LiveEpgNative 一条链（源顺序/多路兜底/
     *  XMLTV 正文与解析索引跨天缓存/换台取消），不再本页另抄一份串行实现
     *  逐天重下载、重解析整份七天文件。阻塞调用，后台线程。 */
    private List<LiveEpgNative.Program> fetchDayPrograms(int offset, String channelName,
                                                         String tagName, LiveChannelItem item,
                                                         LiveEpgNative.Token token) {
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("GMT+8:00"));
        cal.add(Calendar.DAY_OF_YEAR, -offset);
        return LiveEpgNative.forDate(cal.getTime(), channelName, tagName, configEpg,
                item == null ? "" : item.getChannelEpg(),
                item == null ? "" : item.getChannelTvgId(),
                item == null ? "" : item.getChannelTvgName(), token);
    }

    private int currentProgramIndex() {
        long now = System.currentTimeMillis();
        if (programs == null) return -1;
        for (int i = 0; i < programs.size(); i++) {
            LiveEpgNative.Program p = programs.get(i);
            if (p != null && now >= p.start && now < p.stop) return i;
        }
        return -1;
    }

    private LiveEpgNative.Program currentTodayProgram() {
        long now = System.currentTimeMillis();
        if (todayPrograms == null) return null;
        for (LiveEpgNative.Program p : todayPrograms) {
            if (p != null && now >= p.start && now < p.stop) return p;
        }
        return null;
    }

    private void updateStripProgram() {
        if (stripSub == null) return;
        if (replayProgram != null) {
            if (!statusNotice) {
                stripSub.setText("回看 · " + timeText(replayProgram.start) + "–"
                        + timeText(replayProgram.stop) + " " + replayProgram.title);
            }
            return;
        }
        LiveEpgNative.Program cur = currentTodayProgram();
        if (cur != null && !statusNotice) {
            stripSub.setText(cur.title + " · " + timeText(cur.start) + "–"
                    + timeText(cur.stop) + (supportsCatchup() ? " · 可回看" : ""));
        }
    }

    private void updateEpgProgress() {
        if (epgProgress == null || !(epgProgress.getParent() instanceof View)) return;
        LiveEpgNative.Program cur = currentTodayProgram();
        float frac = 0f;
        if (cur != null && cur.stop > cur.start) {
            frac = Math.max(0f, Math.min(1f,
                    (System.currentTimeMillis() - cur.start) * 1f / (cur.stop - cur.start)));
        }
        View parent = (View) epgProgress.getParent();
        final float f = frac;
        parent.post(() -> {
            FrameLayout.LayoutParams lp =
                    (FrameLayout.LayoutParams) epgProgress.getLayoutParams();
            lp.width = Math.round(parent.getWidth() * f);
            epgProgress.setLayoutParams(lp);
        });
    }

    private String timeText(long ms) {
        // GMT+8 的 HH:mm 算术算，绑节目行不再每行 new SimpleDateFormat+Date
        long local = ms + 8L * 3600_000L;
        long dayMs = ((local % 86400_000L) + 86400_000L) % 86400_000L;
        int hh = (int) (dayMs / 3600_000L);
        int mm = (int) (dayMs % 3600_000L / 60_000L);
        return (hh < 10 ? "0" : "") + hh + ":" + (mm < 10 ? "0" : "") + mm;
    }
    // ------------------------------------------------------------ 分组/频道数据
    private List<LiveChannelItem> channelsOf(int group) {
        if (groups == null || group < 0 || group >= groups.size()) return new ArrayList<>();
        LiveChannelGroup g = groups.get(group);
        if (g == null) return new ArrayList<>();
        List<LiveChannelItem> list = g.getLiveChannels();
        return list == null ? new ArrayList<>() : list;
    }

    private List<int[]> cachedEntries;
    private int cachedEntriesGroup = Integer.MIN_VALUE;
    private Object cachedEntriesGroups;
    private Object cachedEntriesFavs;
    private int cachedEntriesFavSize = -1;

    /** 当前浏览列表条目：[分组, 频道]，收藏组跨分组收集。
     *  getItemCount/onBind 每帧多次调用，旧写法每次全量重建（收藏组还要
     *  扫全部频道拼收藏键），滚动绑定 O(N×可见行)。按组/数据/收藏缓存。 */
    private List<int[]> browseEntries() {
        int favSize = favorites == null ? 0 : favorites.size();
        if (cachedEntries != null && cachedEntriesGroup == browseGroup
                && cachedEntriesGroups == groups && cachedEntriesFavs == favorites
                && cachedEntriesFavSize == favSize) {
            return cachedEntries;
        }
        List<int[]> out = new ArrayList<>();
        if (browseGroup == FAV_GROUP) {
            for (int g = 0; g < groups.size(); g++) {
                List<LiveChannelItem> list = channelsOf(g);
                for (int c = 0; c < list.size(); c++) {
                    if (isFavorite(g, c)) {
                        out.add(new int[]{g, c});
                    }
                }
            }
        } else {
            List<LiveChannelItem> list = channelsOf(browseGroup);
            for (int c = 0; c < list.size(); c++) out.add(new int[]{browseGroup, c});
        }
        cachedEntries = out;
        cachedEntriesGroup = browseGroup;
        cachedEntriesGroups = groups;
        cachedEntriesFavs = favorites;
        cachedEntriesFavSize = favSize;
        return out;
    }

    private String groupName(int group) {
        if (group == FAV_GROUP) return "我的收藏";
        String name = groups != null && group >= 0 && group < groups.size()
                && groups.get(group) != null ? groups.get(group).getGroupName() : null;
        if (TextUtils.isEmpty(name) || name.startsWith("http://") || name.startsWith("https://")) {
            return "分组" + (group + 1);
        }
        return name;
    }

    private String channelName(LiveChannelItem item, int pos) {
        String name = item == null ? null : item.getChannelName();
        return TextUtils.isEmpty(name) ? "频道" + (pos + 1) : name;
    }

    private String playingChannelName() {
        List<LiveChannelItem> list = channelsOf(playingGroup);
        if (playingChannel < 0 || playingChannel >= list.size()) return "";
        return channelName(list.get(playingChannel), playingChannel);
    }

    private int browseRowOfPlaying() {
        List<int[]> entries = browseEntries();
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i)[0] == playingGroup && entries.get(i)[1] == playingChannel) return i;
        }
        return 0;
    }

    /** 只刷新一行：整表 notifyDataSetChanged 会回收焦点行，焦点丢失后
     *  系统默认找第一个可聚焦控件，就是顶部「直播」旁的直播源胶囊
     *  （Koh 真机：频道确认换台后焦点跳到直播源）。 */
    private void notifyChannelRow(int row) {
        if (channelAdapter != null && row >= 0 && row < channelAdapter.getItemCount()) {
            channelAdapter.notifyItemChanged(row);
        }
    }

    private void notifyGroupRow(int group) {
        int row = group == FAV_GROUP ? 0 : group + 1;
        if (groupAdapter != null && row >= 0 && row < groupAdapter.getItemCount()) {
            groupAdapter.notifyItemChanged(row);
        }
    }

    private void selectGroup(int group) {
        int prevGroup = browseGroup;
        List<int[]> oldEntries = browseEntries();
        browseGroup = group;
        List<int[]> newEntries = browseEntries();
        // DiffUtil 只增删变化行，焦点行不被回收（原生 View 焦点不丢）；
        // 关 move 检测（切组无交集，Myers 移动检测纯浪费），结果分发主列表+抽屉。
        androidx.recyclerview.widget.DiffUtil.DiffResult diff =
                androidx.recyclerview.widget.DiffUtil.calculateDiff(
                new androidx.recyclerview.widget.DiffUtil.Callback() {
                    @Override public int getOldListSize() { return oldEntries.size(); }
                    @Override public int getNewListSize() { return newEntries.size(); }
                    @Override public boolean areItemsTheSame(int o, int n) {
                        return oldEntries.get(o)[0] == newEntries.get(n)[0]
                                && oldEntries.get(o)[1] == newEntries.get(n)[1];
                    }
                    @Override public boolean areContentsTheSame(int o, int n) { return true; }
                }, false);
        if (channelAdapter != null) diff.dispatchUpdatesTo(channelAdapter);
        notifyGroupRow(prevGroup);
        notifyGroupRow(group);
        boolean empty = browseEntries().isEmpty();
        if (channelEmpty != null) {
            channelEmpty.setText(browseGroup == FAV_GROUP ? "暂无收藏频道" : "当前分组暂无频道");
            channelEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        }
        if (drawerOpen && drawerTab == 0 && drawerChannelList != null) {
            if (drawerChannelList.getAdapter() != null) {
                diff.dispatchUpdatesTo(drawerChannelList.getAdapter());
            }
            if (drawerGroupList != null && drawerGroupList.getAdapter() != null) {
                int oldRow = prevGroup == FAV_GROUP ? 0 : prevGroup + 1;
                int newRow = group == FAV_GROUP ? 0 : group + 1;
                drawerGroupList.getAdapter().notifyItemChanged(oldRow);
                if (newRow != oldRow) drawerGroupList.getAdapter().notifyItemChanged(newRow);
            }
            syncDrawerChannelEmpty();
        }
    }

    /** 当前直播源地址（A entry.url）：手动条目优先，其次 LIVE_API_URL/API_URL。 */
    private String entryUrl() {
        org.json.JSONObject entry = Prefs.currentLiveEntry();
        if (entry != null && !entry.optString("url").isEmpty()) return entry.optString("url");
        String live = Prefs.str(HawkConfig.LIVE_API_URL, "");
        if (!TextUtils.isEmpty(live)) return live;
        String api = Prefs.str(HawkConfig.API_URL, "");
        return api == null ? "" : api;
    }

    private String favStoreKey() {
        return "mobile_live_favorites_" + variantIndex + "_" + entryUrl();
    }

    private String darkLogoKey() {
        // v2：旧键默认白底已落盘，换键让深色默认生效（设置里仍可切白底）
        return "mobile_live_dark_logo_v2_" + entryUrl() + "_" + variantIndex;
    }

    /** 收藏键照 A：分组名长度:分组名+频道名，避免同名频道串组。 */
    private String favKey(int group, int channel) {
        List<LiveChannelItem> list = channelsOf(group);
        if (channel < 0 || channel >= list.size()) return "";
        String gname = groups != null && group >= 0 && group < groups.size()
                && groups.get(group) != null ? groups.get(group).getGroupName() : "";
        if (TextUtils.isEmpty(gname)) gname = groupName(group);
        return gname.length() + ":" + gname + channelName(list.get(channel), channel);
    }

    private boolean isFavorite(int group, int channel) {
        return favorites != null && favorites.contains(favKey(group, channel));
    }

    private void loadFavoritesForVariant() {
        favorites = new HashSet<>();
        try {
            ArrayList<String> saved = Hawk.get(favStoreKey(), new ArrayList<String>());
            if (saved != null) favorites.addAll(saved);
        } catch (Throwable ignored) {}
        // 旧 native_ 收藏（频道名 JSON 数组）迁移读：匹配到的频道转 A 键落盘
        boolean migrated = false;
        try {
            String json = Prefs.str("native_live_favorites", "[]");
            JSONArray arr = new JSONArray(json == null ? "[]" : json);
            Set<String> oldNames = new HashSet<>();
            for (int i = 0; i < arr.length(); i++) {
                String n = arr.optString(i);
                if (!TextUtils.isEmpty(n)) oldNames.add(n);
            }
            if (!oldNames.isEmpty()) {
                for (int g = 0; g < groups.size(); g++) {
                    List<LiveChannelItem> list = channelsOf(g);
                    for (int c = 0; c < list.size(); c++) {
                        if (oldNames.contains(channelName(list.get(c), c))
                                && favorites.add(favKey(g, c))) migrated = true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        if (migrated) saveFavorites();
    }

    private void saveFavorites() {
        if (favorites == null) favorites = new HashSet<>();
        hawkPut(favStoreKey(), new ArrayList<>(favorites));
        // 旧键镜像写频道名，旧原生包也能读
        List<String> names = new ArrayList<>();
        for (String key : favorites) {
            int colon = key.indexOf(':');
            if (colon > 0) {
                try {
                    int len = Integer.parseInt(key.substring(0, colon));
                    if (colon + 1 + len < key.length()) {
                        names.add(key.substring(colon + 1 + len));
                        continue;
                    }
                } catch (Throwable ignored) {}
            }
            names.add(key);
        }
        hawkPut("native_live_favorites", new JSONArray(names).toString());
    }

    /** 线路记忆照 A：mobile_live_line_<频道名>。 */
    private int rememberedLine(LiveChannelItem item, String name) {
        List<String> urls = item == null ? null : item.getChannelUrls();
        if (urls == null || urls.isEmpty()) return 0;
        int saved = Prefs.integer("mobile_live_line_" + name, Integer.MIN_VALUE);
        int line = saved == Integer.MIN_VALUE
                ? clamp(item.getSourceIndex(), urls.size()) : saved;
        return clamp(line, urls.size());
    }

    private void saveLineMemory(String name, int line) {
        if (!TextUtils.isEmpty(name)) hawkPut("mobile_live_line_" + name, line);
    }

    private void toggleFavorite(int group, int channel) {
        List<LiveChannelItem> list = channelsOf(group);
        if (channel < 0 || channel >= list.size()) return;
        String name = channelName(list.get(channel), channel);
        String key = favKey(group, channel);
        boolean removing = favorites.contains(key);
        int favRow = -1;
        if (browseGroup == FAV_GROUP && removing) {
            List<int[]> entries = browseEntries();
            for (int i = 0; i < entries.size(); i++) {
                if (entries.get(i)[0] == group && entries.get(i)[1] == channel) favRow = i;
            }
        }
        if (removing) favorites.remove(key);
        else favorites.add(key);
        saveFavorites();
        if (browseGroup == FAV_GROUP) {
            if (favRow >= 0) {
                if (channelAdapter != null) channelAdapter.notifyItemRemoved(favRow);
                if (drawerOpen && drawerTab == 0 && drawerChannelList != null
                        && drawerChannelList.getAdapter() != null) {
                    drawerChannelList.getAdapter().notifyItemRemoved(favRow);
                    syncDrawerChannelEmpty();
                }
            } else selectGroup(FAV_GROUP);
            boolean empty = browseEntries().isEmpty();
            if (channelEmpty != null) {
                channelEmpty.setText("暂无收藏频道");
                channelEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
            }
        } else {
            List<int[]> entries = browseEntries();
            for (int i = 0; i < entries.size(); i++) {
                if (entries.get(i)[0] == group && entries.get(i)[1] == channel) {
                    notifyChannelRow(i);
                    if (drawerOpen && drawerTab == 0 && drawerChannelList != null
                            && drawerChannelList.getAdapter() != null) {
                        drawerChannelList.getAdapter().notifyItemChanged(i);
                    }
                    break;
                }
            }
        }
        syncFsBar();
        setStatus(favorites.contains(key) ? "已收藏「" + name + "」" : "已取消收藏「" + name + "」");
    }

    // ------------------------------------------------------------ 播放
    private void initPlayer() {
        // 与详情播放同款：扩展渲染器（ffmpeg 音频等）+ 解码回退，
        // 裸 ExoPlayer 播部分直播流黑屏无声（浙江卫视正在打开即此）
        DefaultRenderersFactory renderers = new DefaultRenderersFactory(this)
                .setEnableDecoderFallback(true)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON);
        player = new ExoPlayer.Builder(this, renderers).build();
        if (surface != null) player.setVideoTextureView(surface);
        player.addListener(new Player.Listener() {
            @Override public void onPlayerError(@NonNull androidx.media3.common.PlaybackException e) {
                if (retryAsHls(e)) return;
                onLineError(e.getErrorCodeName());
            }
            @Override public void onVideoSizeChanged(
                    @NonNull androidx.media3.common.VideoSize size) {
                if (size.width > 0 && size.height > 0) {
                    videoW = size.width;
                    videoH = size.height;
                    applySurfaceScale();
                }
            }
            @Override public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) {
                    main.removeCallbacks(stallWatchdog);
                    if (!lineReady) {
                        lineReady = true;
                        statusNotice = false;
                        // 起播成功记住本频道线路（照 A onPlaybackStarted）
                        if (replayProgram == null) {
                            saveLineMemory(playingChannelName(), playingLine);
                            setStatus("正在播放 · " + lineLabel());
                        } else {
                            setStatus("正在回看 · " + replayProgram.title);
                        }
                        updateStripProgram();
                        syncFsBar();
                    }
                } else if (state == Player.STATE_BUFFERING && playingChannel >= 0) {
                    if (lineReady) {
                        // 播放中卡顿余量：超时+10s 还没恢复才换线（照 A stallGrace）
                        main.removeCallbacks(stallWatchdog);
                        main.postDelayed(stallWatchdog, connectTimeoutMs() + 10_000L);
                    } else if (!statusNotice) {
                        setStatus("正在缓冲 · " + lineLabel() + "…");
                    }
                } else if (state == Player.STATE_ENDED && replayProgram != null) {
                    onReplayEnded();
                }
            }
        });
    }

    /** 超时换源（照 A：LIVE_CONNECT_TIMEOUT 0..5 → 5s..30s，默认 10s）。 */
    private long connectTimeoutMs() {
        int idx = Math.max(0, Math.min(5, Prefs.integer(HawkConfig.LIVE_CONNECT_TIMEOUT, 1)));
        return (idx + 1) * 5000L;
    }

    private void onStallTimeout() {
        if (player == null || playingChannel < 0) return;
        if (replayProgram != null) {
            statusNotice = true;
            if (stripSub != null) stripSub.setText("回看缓冲超时，可按「返回直播」或换个节目。");
            showFsInfo("回看缓冲超时，可按「返回直播」或换个节目。");
            return;
        }
        onLineError("连接超时");
    }

    private String lineLabel() {
        List<LiveChannelItem> list = channelsOf(playingGroup);
        int total = 0;
        if (playingChannel >= 0 && playingChannel < list.size()) {
            List<String> urls = list.get(playingChannel).getChannelUrls();
            total = urls == null ? 0 : urls.size();
        }
        return total > 1 ? "第 " + (playingLine + 1) + "/" + total + " 条线路" : "第 1 条线路";
    }

    private void startChannel(int group, int channel, int line) {
        triedLines = 1;
        reconnectedOnce = false;
        statusNotice = false;
        // 线路记忆只在起播成功（STATE_READY）时落盘：选台即存会把死线路
        // 记成上次线路，下次进直播先黑屏等超时（上版能播这版黑即此回归）
        playLine(group, channel, line);
    }

    private Map<String, String> headersFor(LiveChannelItem item) {
        Map<String, String> headers = new HashMap<>();
        org.json.JSONObject liveEntry = Prefs.currentLiveEntry();
        if (liveEntry != null && !liveEntry.optString("ua").isEmpty()) {
            headers.put("User-Agent", liveEntry.optString("ua"));
        }
        try {
            HashMap<String, String> webHeader = Hawk.get(HawkConfig.LIVE_WEB_HEADER);
            if (webHeader != null) {
                for (Map.Entry<String, String> e : webHeader.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        headers.put(e.getKey(), e.getValue());
                    }
                }
            }
        } catch (Throwable ignored) {}
        try {
            if (item != null && item.getHeaders() != null) {
                for (Map.Entry<String, String> e : item.getHeaders().entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        headers.put(e.getKey(), e.getValue());
                    }
                }
            }
        } catch (Throwable ignored) {}
        return headers;
    }

    /** 容器解析错误转 HLS 重试一次（照 A retryAsHls 的判定）：
     *  只对无明确格式、非已知渐进容器扩展名的 http(s) 地址生效。 */
    private boolean retryAsHls(androidx.media3.common.PlaybackException e) {
        int code = e.errorCode;
        if (code != androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
                && code != androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED) {
            return false;
        }
        if (retriedAsHls || TextUtils.isEmpty(curPlayUrl)) return false;
        if (!TextUtils.isEmpty(curPlayFormat)) return false;
        String lower = curPlayUrl.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false;
        String path = lower.split("\\?", 2)[0];
        if (path.endsWith(".mp4") || path.endsWith(".mkv") || path.endsWith(".flv")
                || path.endsWith(".ts") || path.endsWith(".mpd") || path.endsWith(".m3u8")) {
            return false;
        }
        retriedAsHls = true;
        startMedia(curPlayUrl, curPlayHeaders, "hls");
        return true;
    }

    private void startMedia(String url, Map<String, String> headers, String format) {
        if (player == null) {
            setStatus("播放器还没准备好，返回首页后重新进直播试试。");
            return;
        }
        if (TextUtils.isEmpty(url)) {
            setStatus("播放地址为空，换个频道试试。");
            return;
        }
        try {
        // 数据源照现版 A：OkHttp（连接 15s/读 30s/失败重试）。
        // 之前用系统 HTTP 默认 8s 超时，浙江卫视这类慢 CDN 还没出首片
        // 就被读超时+看门狗判死，表现为一直「正在打开」后超时换线。
        Map<String, String> reqHeaders = new HashMap<>();
        boolean hasUa = false;
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                reqHeaders.put(e.getKey(), e.getValue());
                if (e.getKey().equalsIgnoreCase("User-Agent")) hasUa = true;
            }
        }
        if (!hasUa) reqHeaders.put("User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                        + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36");
        String fmt = format;
        if (TextUtils.isEmpty(fmt) && url.contains("/proxy?")
                && (url.contains("type=live") || url.contains("type=play")
                || url.contains("type=m3u8"))) {
            fmt = "hls";
        }
        String lowerUrl = url.toLowerCase(Locale.ROOT);
        if (TextUtils.isEmpty(fmt)) {
            if (lowerUrl.contains(".m3u8")) fmt = "hls";
            else if (lowerUrl.contains(".mpd")) fmt = "dash";
        }
        if (!TextUtils.isEmpty(fmt))
            reqHeaders.put(ExoMediaSourceHelper.HEADER_FORMAT, fmt);
        if (!"hls".equals(format) || !url.equals(curPlayUrl)) retriedAsHls = false;
        curPlayUrl = url;
        curPlayHeaders = headers;
        curPlayFormat = format == null ? "" : format;
        lineReady = false;
        playSeq++;
        main.removeCallbacks(stallWatchdog);
        main.postDelayed(stallWatchdog, connectTimeoutMs());
        player.setMediaSource(ExoMediaSourceHelper.getInstance(this)
                .getMediaSource(url, reqHeaders));
        player.prepare();
        player.setPlaybackSpeed(replayProgram != null ? replaySpeed : 1f);
        player.play();
        } catch (Throwable th) {
            statusNotice = true;
            setStatus("播放地址打不开，换条线路或换个频道试试。");
        }
    }

    private void playLine(int group, int channel, int line) {
        List<LiveChannelItem> list = channelsOf(group);
        if (channel < 0 || channel >= list.size()) return;
        LiveChannelItem item = list.get(channel);
        if (item == null) {
            setStatus("这个频道数据有问题，换个频道试试。");
            return;
        }
        List<String> urls = item.getChannelUrls();
        String name = channelName(item, channel);
        int prevRow = playingChannel >= 0 ? browseRowOfPlaying() : -1;
        boolean sameChannel = group == playingGroup && channel == playingChannel;
        playingGroup = group;
        playingChannel = channel;
        replayProgram = null;
        replayTriedLines = 0;
        if (replayBtn != null) replayBtn.setVisibility(View.GONE);
        if (stripName != null) stripName.setText(name);
        // 上次频道照 A 键，旧键镜像写
        hawkPut(HawkConfig.LIVE_CHANNEL, name);
        hawkPut("native_live_last_channel", name);
        loadLogo(stripLogo, null, item, name);
        if (urls == null || urls.isEmpty()) {
            playingLine = 0;
            if (lineBtn != null) lineBtn.setVisibility(View.GONE);
            setStatus("「" + name + "」没有播放地址，换个频道试试。");
            notifyChannelRow(prevRow);
            notifyChannelRow(browseRowOfPlaying());
            syncFsBar();
            return;
        }
        playingLine = Math.max(0, Math.min(line, urls.size() - 1));
        item.setSourceIndex(playingLine);
        if (lineBtn != null) {
            lineBtn.setText("线路 " + (playingLine + 1) + "/" + urls.size());
            lineBtn.setVisibility(urls.size() > 1 ? View.VISIBLE : View.GONE);
        }
        int newRow = browseRowOfPlaying();
        if (prevRow != newRow) notifyChannelRow(prevRow);
        notifyChannelRow(newRow);
        if (drawerOpen && drawerTab == 0 && drawerChannelList != null
                && drawerChannelList.getAdapter() != null) {
            drawerChannelList.getAdapter().notifyDataSetChanged();
        }
        String url = urls.get(playingLine);
        if (TextUtils.isEmpty(url)) {
            onLineError("地址为空");
            return;
        }
        try {
            String replaced = DefaultConfig.checkReplaceProxy(url.trim());
            if (!TextUtils.isEmpty(replaced)) url = replaced;
        } catch (Throwable ignored) {}
        if (!sameChannel) loadEpg(name, item.getChannelLogo(), item);
        startMedia(url, headersFor(item), item.getChannelFormat());
        if (!statusNotice) setStatus("正在打开 · " + lineLabel() + "…");
        else showFsInfo(stripSub == null ? "" : stripSub.getText().toString());
        syncFsBar();
    }

    private void onLineError(String codeName) {
        main.removeCallbacks(stallWatchdog);
        List<LiveChannelItem> list = channelsOf(playingGroup);
        if (playingChannel < 0 || playingChannel >= list.size()) {
            setStatus("播放出错：" + codeName + "，换个频道试试。");
            return;
        }
        LiveChannelItem item = list.get(playingChannel);
        List<String> urls = item.getChannelUrls();
        int total = urls == null ? 0 : urls.size();
        String name = channelName(item, playingChannel);
        if (replayProgram != null) {
            // 回看地址挂了：换下一条线路的回看地址再试，轮完明说
            if (total > 1 && replayTriedLines < total) {
                int nextLine = (playingLine + 1) % total;
                LiveEpgNative.Program program = replayProgram;
                playingLine = nextLine;
                item.setSourceIndex(nextLine);
                if (lineBtn != null) lineBtn.setText("线路 " + (nextLine + 1) + "/" + total);
                statusNotice = true;
                if (stripSub != null) stripSub.setText("回看地址播放失败（" + codeName + "），换第 "
                        + (nextLine + 1) + " 条线路回看…");
                showFsInfo(stripSub == null ? "" : stripSub.getText().toString());
                playReplay(program, true);
            } else {
                statusNotice = true;
                if (stripSub != null) stripSub.setText("回看播放失败（" + codeName + "），按「返回直播」回到实时节目。");
                showFsInfo(stripSub == null ? "" : stripSub.getText().toString());
            }
            return;
        }
        if (total > 1 && triedLines < total) {
            int failedLine = playingLine;
            int nextLine = (playingLine + 1) % total;
            triedLines++;
            statusNotice = true;
            playLine(playingGroup, playingChannel, nextLine);
            if (stripSub != null) stripSub.setText("「" + name + "」第 " + (failedLine + 1) + " 条线路播放失败（"
                    + codeName + "），自动切第 " + (nextLine + 1) + "/" + total + " 条线路…");
            showFsInfo(stripSub == null ? "" : stripSub.getText().toString());
        } else if (total > 1) {
            statusNotice = true;
            if (stripSub != null) stripSub.setText("「" + name + "」" + total + " 条线路都播放失败（" + codeName
                    + "），长按频道可再换线，或换个频道。");
            showFsInfo(stripSub == null ? "" : stripSub.getText().toString());
        } else if (!reconnectedOnce) {
            // 单线路先同线重连一次（照 A 自愈阶梯），再不行才报失败
            reconnectedOnce = true;
            statusNotice = true;
            playLine(playingGroup, playingChannel, playingLine);
            if (stripSub != null) stripSub.setText("「" + name + "」播放失败（" + codeName + "），正在重连…");
            showFsInfo(stripSub == null ? "" : stripSub.getText().toString());
        } else {
            statusNotice = true;
            if (stripSub != null) stripSub.setText("「" + name + "」播放失败（" + codeName + "），只有一条线路，换个频道试试。");
            showFsInfo(stripSub == null ? "" : stripSub.getText().toString());
        }
    }

    private void nextLineOf(int group, int channel) {
        List<LiveChannelItem> list = channelsOf(group);
        if (channel < 0 || channel >= list.size()) return;
        LiveChannelItem item = list.get(channel);
        List<String> urls = item.getChannelUrls();
        String name = channelName(item, channel);
        if (urls == null || urls.size() <= 1) {
            setStatus("「" + name + "」只有一条线路，没法换线。");
            return;
        }
        int current = group == playingGroup && channel == playingChannel
                ? playingLine : rememberedLine(item, name);
        int next = (current + 1) % urls.size();
        startChannel(group, channel, next);
        statusNotice = true;
        if (stripSub != null) stripSub.setText("已切到「" + name + "」第 " + (next + 1) + "/" + urls.size() + " 条线路…");
        showFsInfo(stripSub == null ? "" : stripSub.getText().toString());
    }

    private int clamp(int v, int size) {
        return size <= 0 ? 0 : Math.max(0, Math.min(v, size - 1));
    }

    private void changeChannel(int delta) {
        List<LiveChannelItem> list = channelsOf(playingGroup);
        if (playingChannel < 0 || list.isEmpty()) {
            setStatus("还没选频道，返回小窗先选一个频道。");
            return;
        }
        int next = playingChannel + delta;
        if (next < 0) { setStatus("已经是第一个频道了。"); return; }
        if (next >= list.size()) { setStatus("已经是最后一个频道了。"); return; }
        LiveChannelItem item = list.get(next);
        startChannel(playingGroup, next, rememberedLine(item, channelName(item, next)));
        if (browseGroup != playingGroup) selectGroup(playingGroup);
    }

    private void switchLineDelta(int delta) {
        List<LiveChannelItem> list = channelsOf(playingGroup);
        if (playingChannel < 0 || playingChannel >= list.size()) return;
        List<String> urls = list.get(playingChannel).getChannelUrls();
        if (urls == null || urls.size() <= 1) return;
        int next = (playingLine + delta + urls.size()) % urls.size();
        startChannel(playingGroup, playingChannel, next);
    }

    // ------------------------------------------------------------ 回看（照 A LiveCatchup）
    private JsonObject readConfigCatchup() {
        try {
            JsonArray list = Hawk.get(HawkConfig.LIVE_GROUP_LIST, new JsonArray());
            if (list != null && variantIndex >= 0 && variantIndex < list.size()) {
                JsonObject obj = list.get(variantIndex).getAsJsonObject();
                if (obj.has("catchup") && obj.get("catchup").isJsonObject()) {
                    return obj.getAsJsonObject("catchup");
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private LiveChannelItem playingItem() {
        List<LiveChannelItem> list = channelsOf(playingGroup);
        return playingChannel >= 0 && playingChannel < list.size()
                ? list.get(playingChannel) : null;
    }

    private String currentLineUrl() {
        LiveChannelItem item = playingItem();
        if (item == null || item.getChannelUrls() == null
                || playingLine >= item.getChannelUrls().size()) return "";
        String url = item.getChannelUrls().get(playingLine);
        if (url == null) return "";
        try {
            String replaced = DefaultConfig.checkReplaceProxy(url.trim());
            return replaced == null ? url.trim() : replaced;
        } catch (Throwable th) {
            return url.trim();
        }
    }

    private static String catchupValue(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return "";
        try { return obj.get(key).getAsString(); } catch (Throwable e) { return ""; }
    }

    private static boolean catchupHasSource(JsonObject obj) {
        return !catchupValue(obj, "source").isEmpty();
    }

    private JsonObject pickCatchup() {
        LiveChannelItem item = playingItem();
        JsonObject channel = item == null ? null : item.getChannelCatchup();
        return catchupHasSource(channel) ? channel : configCatchup;
    }

    private boolean supportsCatchup() {
        String url = currentLineUrl();
        if (TextUtils.isEmpty(url)) return false;
        JsonObject obj = pickCatchup();
        if (catchupHasSource(obj)) {
            String regex = catchupValue(obj, "regex");
            if (regex.isEmpty()) return true;
            try {
                return url.contains(regex)
                        || Pattern.compile(regex).matcher(url).find();
            } catch (Throwable e) { return false; }
        }
        return url.contains("/PLTV/");
    }

    private String buildCatchupUrl(LiveEpgNative.Program program) {
        String url = currentLineUrl();
        JsonObject obj = pickCatchup();
        if (catchupHasSource(obj)) {
            String source = formatCatchupSource(catchupValue(obj, "source"), program);
            return "default".equalsIgnoreCase(catchupValue(obj, "type"))
                    ? source : appendCatchup(url, catchupValue(obj, "replace"), source);
        }
        if (!url.contains("/PLTV/")) return null;
        return appendCatchup(url, "/PLTV/,/TVOD/", "?playseek="
                + catchupTime(program.start, "yyyyMMddHHmmss") + "-"
                + catchupTime(program.stop, "yyyyMMddHHmmss"));
    }

    private String appendCatchup(String url, String replace, String source) {
        String replay = url;
        String[] parts = replace.split(",", 2);
        if (parts.length == 2 && !parts[0].isEmpty()) {
            try { replay = replay.replaceFirst(parts[0], parts[1]); }
            catch (Throwable ignored) {}
        }
        int q = replay.indexOf('?');
        String src = q >= 0 && q < replay.length() - 1
                ? source.replace("?", "&") : source;
        return replay + src;
    }

    private String formatCatchupSource(String source, LiveEpgNative.Program program) {
        Matcher m = Pattern.compile("(\\$?\\{[^}]*\\})").matcher(source);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(
                    catchupToken(m.group(1), program)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private String catchupToken(String token, LiveEpgNative.Program program) {
        Matcher m = Pattern.compile("\\{([^}]*)\\}").matcher(token);
        if (!m.find()) return "";
        String tag = m.group(1);
        if (tag.startsWith("utcend:")) return String.valueOf(program.stop / 1000);
        if (tag.startsWith("utc:")) return String.valueOf(program.start / 1000);
        int b = tag.indexOf(')');
        if (tag.startsWith("(b") && b >= 0) return catchupTime(program.start, tag.substring(b + 1));
        if (tag.startsWith("(e") && b >= 0) return catchupTime(program.stop, tag.substring(b + 1));
        return "";
    }

    private String catchupTime(long ms, String pattern) {
        if ("timestamp".equals(pattern)) return String.valueOf(ms / 1000);
        try {
            return new SimpleDateFormat(pattern, Locale.getDefault()).format(new Date(ms));
        } catch (Throwable e) { return ""; }
    }

    private boolean isReplayProgram(LiveEpgNative.Program p) {
        return replayProgram != null && p != null
                && p.start == replayProgram.start
                && TextUtils.equals(p.title, replayProgram.title);
    }

    private String programTag(LiveEpgNative.Program p) {
        if (!supportsCatchup()) return "";
        long now = System.currentTimeMillis();
        if (isReplayProgram(p)) return "  · 回看中";
        if (p.start > now) return "  · 未开播";
        if (now >= p.start && now < p.stop) return "  · 从头看";
        return "  · 回看";
    }

    private void onProgramClicked(LiveEpgNative.Program program) {
        if (program == null) return;
        long now = System.currentTimeMillis();
        boolean current = now >= program.start && now < program.stop;
        if (current && replayProgram != null && !isReplayProgram(program)) {
            resumeLive();
            if (drawerOpen) closeDrawer();
            return;
        }
        String reason = playReplay(program, false);
        if (reason != null) {
            statusNotice = true;
            if (stripSub != null) stripSub.setText(reason);
            showFsInfo(reason);
        } else if (drawerOpen) {
            closeDrawer();
        }
    }

    /** 返回 null=已起播回看，否则是明说的原因（不摆设）。 */
    private String playReplay(LiveEpgNative.Program program, boolean failover) {
        if (program == null) return "节目数据有问题，换个节目试试";
        if (!supportsCatchup()) return "当前频道暂不支持回看";
        if (program.start > System.currentTimeMillis()) return "节目尚未开始，暂时无法回看";
        String url = buildCatchupUrl(program);
        if (TextUtils.isEmpty(url)) return "生成回看地址失败";
        LiveChannelItem item = playingItem();
        if (!failover) replayTriedLines = 1;
        else replayTriedLines++;
        replayProgram = program;
        statusNotice = false;
        if (replayBtn != null) replayBtn.setVisibility(View.VISIBLE);
        if (stripSub != null) {
            stripSub.setText("回看 · " + timeText(program.start) + "–" + timeText(program.stop)
                    + " " + (program.title == null ? "" : program.title));
        }
        startMedia(url, headersFor(item), item == null ? "" : item.getChannelFormat());
        showFsInfo("开始回看：" + (program.title == null ? "" : program.title));
        syncFsBar();
        if (drawerOpen && drawerTab == 2 && drawerList != null
                && drawerList.getAdapter() != null) {
            drawerList.getAdapter().notifyDataSetChanged();
        }
        if (programAdapter != null) programAdapter.notifyDataSetChanged();
        return null;
    }

    private void resumeLive() {
        if (replayProgram == null) return;
        triedLines = 1;
        reconnectedOnce = false;
        statusNotice = false;
        playLine(playingGroup, playingChannel, playingLine);
        statusNotice = true;
        if (stripSub != null) stripSub.setText("已返回直播");
        showFsInfo("已返回直播");
    }

    private void onReplayEnded() {
        // 回看播完接着看下一档（已结束的），没有就回直播
        List<LiveEpgNative.Program> day = dayCache.get(epgDayOffset);
        if (day != null && replayProgram != null) {
            for (int i = 0; i < day.size(); i++) {
                if (day.get(i) != null && day.get(i).start == replayProgram.start
                        && TextUtils.equals(day.get(i).title, replayProgram.title)
                        && i + 1 < day.size()
                        && day.get(i + 1).start <= System.currentTimeMillis()) {
                    playReplay(day.get(i + 1), false);
                    return;
                }
            }
        }
        resumeLive();
    }

    // ------------------------------------------------------------ 全屏底栏/设置/比例/台标底
    private void buildFsBar() {
        fsBar = new LinearLayout(this);
        fsBar.setOrientation(LinearLayout.HORIZONTAL);
        fsBar.setGravity(Gravity.CENTER_VERTICAL);
        fsBar.setBackgroundColor(Color.argb(200, 8, 12, 20));
        fsBar.setPadding(Ui.dp(this, 20), Ui.dp(this, 10), Ui.dp(this, 20), Ui.dp(this, 10));
        fsBar.setVisibility(View.GONE);
        fsBarInfo = Ui.text(this, "", 14, Ui.TEXT);
        fsBarInfo.setSingleLine(true);
        fsBarInfo.setEllipsize(TextUtils.TruncateAt.END);
        fsBar.addView(fsBarInfo, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        fsResumeBtn = addFsBtn("返回直播", v -> resumeLive());
        addFsBtn("频道", v -> openDrawer(0));
        addFsBtn("节目", v -> openDrawer(2));
        addFsBtn("线路", v -> openDrawer(1));
        fsFavBtn = addFsBtn("收藏", v -> {
            if (playingGroup >= 0 && playingChannel >= 0) {
                toggleFavorite(playingGroup, playingChannel);
            }
        });
        fsLogoBtn = addFsBtn("黑底", v -> toggleDarkLogo());
        addFsBtn("设置", v -> openDrawer(3));
        addFsBtn("退出", v -> setFullscreen(false));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.BOTTOM;
        playerFrame.addView(fsBar, lp);
    }

    private Button addFsBtn(String text, View.OnClickListener click) {
        Button b = Ui.capsule(this, text);
        b.setSingleLine(true);
        b.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dp(this, 8);
        fsBar.addView(b, lp);
        fsBtns.add(b);
        return b;
    }

    private void showFsBar(boolean focus) {
        if (!fullscreen || fsBar == null) return;
        fsBarVisible = true;
        syncFsBar();
        fsBar.setVisibility(View.VISIBLE);
        fsBar.bringToFront();
        if (drawerOpen && drawer != null) drawer.bringToFront();
        main.removeCallbacks(hideFsBar);
        main.postDelayed(hideFsBar, 5000);
        if (focus) {
            for (Button b : fsBtns) {
                if (b.getVisibility() == View.VISIBLE) { b.requestFocus(); break; }
            }
        }
    }

    private void hideFsBar() {
        fsBarVisible = false;
        main.removeCallbacks(hideFsBar);
        if (fsBar != null) fsBar.setVisibility(View.GONE);
        View f = getCurrentFocus();
        if (fullscreen && !drawerOpen && f != null && fsBtns.contains(f)
                && playerFrame != null) {
            playerFrame.requestFocus();
        }
    }

    private void syncFsBar() {
        if (fsBar == null) return;
        String name = playingChannelName();
        String info;
        if (replayProgram != null) {
            info = name + " · 正在回看 " + timeText(replayProgram.start) + "–"
                    + timeText(replayProgram.stop) + " " + replayProgram.title;
        } else {
            LiveEpgNative.Program cur = currentTodayProgram();
            info = name + (cur == null ? "" : " · 正在播 " + cur.title)
                    + " · " + lineLabel() + (supportsCatchup() ? " · 可回看" : "");
        }
        if (fsBarInfo != null) fsBarInfo.setText(info);
        if (fsResumeBtn != null) {
            fsResumeBtn.setVisibility(replayProgram != null ? View.VISIBLE : View.GONE);
        }
        if (fsFavBtn != null) {
            fsFavBtn.setText(playingGroup >= 0 && isFavorite(playingGroup, playingChannel)
                    ? "♥ 已收藏" : "收藏");
        }
        if (fsLogoBtn != null) fsLogoBtn.setText(darkLogo ? "黑底" : "白底");
    }

    private GradientDrawable logoBoxBg() {
        return darkLogo
                ? panelBg(Color.parseColor("#1F2631"), 9, Color.parseColor("#333E4C"))
                : panelBg(Color.parseColor("#F2F4F7"), 9, Color.parseColor("#C9D2DE"));
    }

    private void applyLogoTheme() {
        if (stripLogo != null) stripLogo.setBackground(logoBoxBg());
        if (channelAdapter != null) channelAdapter.notifyDataSetChanged();
        if (drawerChannelList != null && drawerChannelList.getAdapter() != null) {
            drawerChannelList.getAdapter().notifyDataSetChanged();
        }
        syncFsBar();
    }

    private void toggleDarkLogo() {
        darkLogo = !darkLogo;
        hawkPut(darkLogoKey(), darkLogo);
        applyLogoTheme();
        setStatus(darkLogo ? "台标黑底" : "台标白底");
    }

    /** 画面比例照 A VideoView SCREEN_SCALE_*：默认/16:9/4:3/填充/原始/裁剪。 */
    private void applySurfaceScale() {
        if (playerFrame == null || surface == null) return;
        int fw = playerFrame.getWidth();
        int fh = playerFrame.getHeight();
        if (fw <= 0 || fh <= 0) return;
        int w = fw, h = fh;
        switch (playScale) {
            case 1:
                if (fh > fw * 9 / 16) h = fw * 9 / 16; else w = fh * 16 / 9;
                break;
            case 2:
                if (fh > fw * 3 / 4) h = fw * 3 / 4; else w = fh * 4 / 3;
                break;
            case 3:
                break;
            case 4:
                if (videoW > 0 && videoH > 0) { w = videoW; h = videoH; }
                break;
            case 5:
                if (videoW > 0 && videoH > 0) {
                    if ((long) videoW * fh > (long) fw * videoH) w = fh * videoW / videoH;
                    else h = fw * videoH / videoW;
                }
                break;
            default:
                if (videoW > 0 && videoH > 0) {
                    if ((long) videoW * fh < (long) fw * videoH) w = fh * videoW / videoH;
                    else h = fw * videoH / videoW;
                }
                break;
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                Math.max(1, w), Math.max(1, h));
        lp.gravity = Gravity.CENTER;
        surface.setLayoutParams(lp);
    }

    private void buildSettingsRows() {
        if (drawerSettingsCol == null) return;
        drawerSettingsCol.removeAllViews();
        settingRows.clear();
        String[] scaleLabels = {"默认", "16:9", "4:3", "填充", "原始", "裁剪"};
        addSettingRow("画面比例", scaleLabels, playScale, idx -> {
            playScale = idx;
            hawkPut(HawkConfig.LIVE_PLAY_SCALE, idx);
            applySurfaceScale();
            rebuildSettingsKeepingFocus(0, idx);
        });
        TextView decoder = Ui.text(this, "解码方式 · EXO（TV 版只用 EXO）", 13, Ui.MUTED);
        LinearLayout.LayoutParams decLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        decLp.topMargin = Ui.dp(this, 14);
        drawerSettingsCol.addView(decoder, decLp);
        String[] timeoutLabels = {"5s", "10s", "15s", "20s", "25s", "30s"};
        int timeoutIdx = Math.max(0, Math.min(5,
                Prefs.integer(HawkConfig.LIVE_CONNECT_TIMEOUT, 1)));
        addSettingRow("超时换源（连接超过自动切下一条线路）", timeoutLabels, timeoutIdx, idx -> {
            hawkPut(HawkConfig.LIVE_CONNECT_TIMEOUT, idx);
            rebuildSettingsKeepingFocus(1, idx);
        });
        addSettingRow("台标底色", new String[]{"白底", "黑底"}, darkLogo ? 1 : 0, idx -> {
            if ((idx == 1) != darkLogo) toggleDarkLogo();
            rebuildSettingsKeepingFocus(2, idx);
        });
        String[] speedLabels = {"0.75x", "1x", "1.25x", "1.5x", "2x"};
        float[] speeds = {0.75f, 1f, 1.25f, 1.5f, 2f};
        int speedIdx = 1;
        for (int i = 0; i < speeds.length; i++) if (speeds[i] == replaySpeed) speedIdx = i;
        addSettingRow(replayProgram != null ? "回看倍速" : "回看倍速（回看时生效）",
                speedLabels, speedIdx, idx -> {
                    replaySpeed = speeds[idx];
                    if (replayProgram != null && player != null) {
                        player.setPlaybackSpeed(replaySpeed);
                    }
                    rebuildSettingsKeepingFocus(3, idx);
                });
        boolean fav = playingGroup >= 0 && isFavorite(playingGroup, playingChannel);
        addSettingRow("当前频道", new String[]{fav ? "♥ 已收藏（点按取消）" : "收藏当前频道"},
                -1, idx -> {
                    if (playingGroup >= 0 && playingChannel >= 0) {
                        toggleFavorite(playingGroup, playingChannel);
                    }
                    rebuildSettingsKeepingFocus(4, 0);
                });
        String url = replayProgram != null ? buildCatchupUrl(replayProgram) : currentLineUrl();
        addSettingRow("播放地址（点按复制）",
                new String[]{TextUtils.isEmpty(url) ? "暂无地址" : url}, -1, idx -> {
                    if (!TextUtils.isEmpty(url)) {
                        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                                getSystemService(CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("live", url));
                            setStatus("播放地址已复制");
                        }
                    }
                });
    }

    private interface SettingPick { void pick(int idx); }

    private void addSettingRow(String title, String[] labels, int selected, SettingPick pick) {
        TextView t = Ui.text(this, title, 14, Ui.TEXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = Ui.dp(this, settingRows.isEmpty() ? 2 : 16);
        tLp.bottomMargin = Ui.dp(this, 8);
        drawerSettingsCol.addView(t, tLp);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        List<Button> buttons = new ArrayList<>();
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            Button b = Ui.capsule(this, (i == selected ? "● " : "") + labels[i]);
            b.setSingleLine(true);
            b.setEllipsize(TextUtils.TruncateAt.END);
            b.setTextColor(Ui.capsuleTextColor(i == selected ? Ui.PINK : Ui.TEXT));
            b.setOnClickListener(v -> pick.pick(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = Ui.dp(this, 6);
            row.addView(b, lp);
            buttons.add(b);
        }
        drawerSettingsCol.addView(row);
        settingRows.add(buttons);
    }

    private void rebuildSettingsKeepingFocus(int row, int col) {
        buildSettingsRows();
        drawerSettingsCol.post(() -> {
            if (row < settingRows.size() && col < settingRows.get(row).size()) {
                settingRows.get(row).get(col).requestFocus();
            }
        });
    }

    private void enterFullscreen(int entry) {
        entryFocus = entry;
        if (browseGroup != playingGroup && playingGroup >= 0) selectGroup(playingGroup);
        setFullscreen(true);
    }

    private void setFullscreen(boolean full) {
        if (fullscreen == full) {
            if (full) showFsInfo();
            return;
        }
        if (playerFrame == null) return;
        fullscreen = full;
        if (full) {
            playerFrame.setClipToOutline(false);
            playerFrame.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            playerFrame.bringToFront();
            if (drawer != null) drawer.bringToFront();
            if (pickerPanel != null) pickerPanel.bringToFront();
            playerFrame.requestFocus();
            applySurfaceScale();
            showFsInfo();
            showFsBar(false);
        } else {
            drawerOpen = false;
            if (drawer != null) drawer.setVisibility(View.GONE);
            hideFsBar();
            main.removeCallbacks(hideFsInfo);
            if (fsInfoTv != null) fsInfoTv.setVisibility(View.GONE);
            playerFrame.setClipToOutline(true);
            placePlayerSmall();
            applySurfaceScale();
            // 焦点回进全屏前位置（照现版），不落回首页/分组
            if (entryFocus == ENTRY_STRIP && stripRow != null) stripRow.requestFocus();
            else if (entryFocus == ENTRY_PROGRAM && programs != null && !programs.isEmpty()) {
                focusProgramRow(Math.max(0, currentProgramIndex()));
            } else if (channelList != null) {
                channelList.post(() -> focusChannelRow(browseRowOfPlaying()));
            }
        }
    }

    // ------------------------------------------------------------ 焦点
    private void centerScroll(RecyclerView rv, int pos, int rowHdp) {
        if (rv == null || pos < 0) return;
        if (!(rv.getLayoutManager() instanceof LinearLayoutManager)) return;
        LinearLayoutManager lm = (LinearLayoutManager) rv.getLayoutManager();
        int offset = rv.getHeight() / 2 - Ui.dp(this, rowHdp) / 2;
        lm.scrollToPositionWithOffset(pos, Math.max(0, offset));
    }

    private void focusRow(RecyclerView rv, int pos, int rowHdp) {
        if (rv == null || pos < 0) return;
        RecyclerView.ViewHolder vh = rv.findViewHolderForAdapterPosition(pos);
        if (vh != null) { vh.itemView.requestFocus(); return; }
        centerScroll(rv, pos, rowHdp);
        rv.post(() -> {
            RecyclerView.ViewHolder v2 = rv.findViewHolderForAdapterPosition(pos);
            if (v2 != null) v2.itemView.requestFocus();
            else rv.postDelayed(() -> {
                RecyclerView.ViewHolder v3 = rv.findViewHolderForAdapterPosition(pos);
                if (v3 != null) v3.itemView.requestFocus();
            }, 60);
        });
    }

    private void focusGroupRow(int row) { focusRow(groupList, row, 46); }
    private void focusChannelRow(int row) { focusRow(channelList, row, 50); }
    private void focusProgramRow(int row) { focusRow(programList, row, 54); }

    private int focusedAdapterPos(RecyclerView rv, View focused) {
        View v = focused;
        while (v != null && v.getParent() != rv) {
            android.view.ViewParent p = v.getParent();
            v = p instanceof View ? (View) p : null;
        }
        return v == null ? -1 : rv.getChildAdapterPosition(v);
    }

    private void flushPendingGroup() {
        main.removeCallbacks(applyPendingGroup);
        applyPendingGroup.run();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event);
        int code = event.getKeyCode();
        View f = getCurrentFocus();
        epgDayOffset = Math.max(0, Math.min(6, epgDayOffset));

        if (pickerPanel != null && pickerPanel.getVisibility() == View.VISIBLE) {
            if (code == KeyEvent.KEYCODE_BACK) { hidePicker(); return true; }
            int pos = focusedAdapterPos(pickerList, f);
            if (pos >= 0 && code == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (pos < pickerItems.size() - 1) focusRow(pickerList, pos + 1, 44);
                return true;
            }
            if (pos >= 0 && code == KeyEvent.KEYCODE_DPAD_UP) {
                if (pos > 0) focusRow(pickerList, pos - 1, 44);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                    || code == KeyEvent.KEYCODE_DPAD_UP
                    || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                return true;
            }
            return super.dispatchKeyEvent(event);
        }

        if (fullscreen) {
            if (drawerOpen) return dispatchDrawerKey(code, f, event);
            boolean barFocused = f != null && fsBtns.contains(f);
            if (code == KeyEvent.KEYCODE_BACK) {
                if (barFocused) { hideFsBar(); return true; }
                setFullscreen(false);
                return true;
            }
            if (code == KeyEvent.KEYCODE_MENU) {
                if (fsBarVisible) hideFsBar(); else showFsBar(true);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP
                    || code == KeyEvent.KEYCODE_CHANNEL_UP) {
                changeChannel(-1);
                showFsInfo();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN
                    || code == KeyEvent.KEYCODE_CHANNEL_DOWN) {
                changeChannel(1);
                showFsInfo();
                return true;
            }
            if (barFocused) {
                int idx = fsBtns.indexOf(f);
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                    for (int i = idx - 1; i >= 0; i--) {
                        if (fsBtns.get(i).getVisibility() == View.VISIBLE) {
                            fsBtns.get(i).requestFocus();
                            break;
                        }
                    }
                    main.removeCallbacks(hideFsBar);
                    main.postDelayed(hideFsBar, 8000);
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    for (int i = idx + 1; i < fsBtns.size(); i++) {
                        if (fsBtns.get(i).getVisibility() == View.VISIBLE) {
                            fsBtns.get(i).requestFocus();
                            break;
                        }
                    }
                    main.removeCallbacks(hideFsBar);
                    main.postDelayed(hideFsBar, 8000);
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (replayProgram != null && player != null) {
                    player.seekTo(Math.max(0, player.getCurrentPosition() - 30_000));
                    showFsInfo("回看快退 30 秒");
                } else switchLineDelta(-1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (replayProgram != null && player != null) {
                    long dur = player.getDuration();
                    long target = player.getCurrentPosition() + 30_000;
                    player.seekTo(dur > 0 ? Math.min(target, dur) : target);
                    showFsInfo("回看快进 30 秒");
                } else switchLineDelta(1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                openDrawer(0);
                return true;
            }
            if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                    || code == KeyEvent.KEYCODE_MEDIA_PLAY
                    || code == KeyEvent.KEYCODE_MEDIA_PAUSE) {
                if (player != null) {
                    if (player.isPlaying()) player.pause(); else player.play();
                }
                showFsBar(false);
                return true;
            }
            return super.dispatchKeyEvent(event);
        }

        // 小窗页焦点链
        if (f == sourceBtn || f == refreshBtn || f == settingsBtn || f == stripSettingsBtn) {
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (f == sourceBtn) focusGroupRow(browseGroup == FAV_GROUP ? 0 : browseGroup + 1);
                else focusChannelRow(browseRowOfPlaying());
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (f == refreshBtn) sourceBtn.requestFocus();
                else if (f == settingsBtn) refreshBtn.requestFocus();
                else if (f == stripSettingsBtn) settingsBtn.requestFocus();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (f == sourceBtn) refreshBtn.requestFocus();
                else if (f == refreshBtn) settingsBtn.requestFocus();
                else if (f == settingsBtn) stripSettingsBtn.requestFocus();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP) return true;
            return super.dispatchKeyEvent(event);
        }
        if (f == stripRow || f == lineBtn || f == replayBtn) {
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (f == replayBtn) {
                    if (lineBtn.getVisibility() == View.VISIBLE) lineBtn.requestFocus();
                    else stripRow.requestFocus();
                } else if (f == lineBtn) stripRow.requestFocus();
                else enterFullscreen(ENTRY_STRIP);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (f == stripRow && lineBtn.getVisibility() == View.VISIBLE) {
                    lineBtn.requestFocus();
                } else if ((f == stripRow || f == lineBtn)
                        && replayBtn.getVisibility() == View.VISIBLE) {
                    replayBtn.requestFocus();
                } else focusChannelRow(browseRowOfPlaying());
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (dayChips[epgDayOffset] != null) dayChips[epgDayOffset].requestFocus();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP) { sourceBtn.requestFocus(); return true; }
            if (f == stripRow && (code == KeyEvent.KEYCODE_DPAD_CENTER
                    || code == KeyEvent.KEYCODE_ENTER)) {
                enterFullscreen(ENTRY_STRIP);
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
        int dayChip = -1;
        for (int i = 0; i < 7; i++) if (f == dayChips[i]) dayChip = i;
        if (dayChip >= 0) {
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (dayChip > 0) dayChips[dayChip - 1].requestFocus();
                else enterFullscreen(ENTRY_PROGRAM);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (dayChip < 6) dayChips[dayChip + 1].requestFocus();
                else focusChannelRow(browseRowOfPlaying());
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP) { stripRow.requestFocus(); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (!programs.isEmpty()) {
                    focusProgramRow(Math.max(0, drawerTargetRow()));
                }
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
        int groupRow = focusedAdapterPos(groupList, f);
        if (groupRow >= 0) {
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (groupRow < groups.size()) focusGroupRow(groupRow + 1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP) {
                if (groupRow > 0) focusGroupRow(groupRow - 1);
                else sourceBtn.requestFocus();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                flushPendingGroup();
                if (!browseEntries().isEmpty()) {
                    channelList.post(() -> focusChannelRow(browseRowOfPlaying()));
                }
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) { stripRow.requestFocus(); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                flushPendingGroup();
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
        int channelRow = focusedAdapterPos(channelList, f);
        if (channelRow >= 0) {
            List<int[]> entries = browseEntries();
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (channelRow < entries.size() - 1) {
                    focusChannelRow(channelRow + 1);
                    centerScroll(channelList, channelRow + 1, 50);
                }
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP) {
                if (channelRow > 0) {
                    focusChannelRow(channelRow - 1);
                    centerScroll(channelList, channelRow - 1, 50);
                } else refreshBtn.requestFocus();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                focusGroupRow(browseGroup == FAV_GROUP ? 0 : browseGroup + 1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
            if (code == KeyEvent.KEYCODE_MENU) {
                if (channelRow < entries.size()) {
                    toggleFavorite(entries.get(channelRow)[0], entries.get(channelRow)[1]);
                }
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
        int programRow = focusedAdapterPos(programList, f);
        if (programRow >= 0) {
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (programRow < programs.size() - 1) {
                    focusProgramRow(programRow + 1);
                    centerScroll(programList, programRow + 1, 54);
                }
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP) {
                if (programRow > 0) {
                    focusProgramRow(programRow - 1);
                    centerScroll(programList, programRow - 1, 54);
                } else if (dayChips[epgDayOffset] != null) dayChips[epgDayOffset].requestFocus();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                focusChannelRow(browseRowOfPlaying());
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) { enterFullscreen(ENTRY_PROGRAM); return true; }
            return super.dispatchKeyEvent(event);
        }
        return super.dispatchKeyEvent(event);
    }

    private boolean dispatchDrawerKey(int code, View f, KeyEvent event) {
        if (code == KeyEvent.KEYCODE_BACK) { closeDrawer(); return true; }
        int tabPos = -1;
        for (int i = 0; i < 4; i++) if (f == drawerTabs[i]) tabPos = i;
        if (tabPos >= 0) {
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (tabPos > 0) drawerTabs[tabPos - 1].requestFocus();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (tabPos < 3) drawerTabs[tabPos + 1].requestFocus();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                setDrawerTab(tabPos, true);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP) return true;
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                setDrawerTab(tabPos, true);
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
        if (drawerTab == 0) {
            int groupRow = focusedAdapterPos(drawerGroupList, f);
            int channelRow = focusedAdapterPos(drawerChannelList, f);
            List<int[]> entries = browseEntries();
            if (groupRow >= 0) {
                if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (groupRow < groups.size()) focusRow(drawerGroupList, groupRow + 1, 46);
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_UP) {
                    if (groupRow > 0) focusRow(drawerGroupList, groupRow - 1, 46);
                    else drawerTabs[0].requestFocus();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    flushPendingGroup();
                    if (!entries.isEmpty()) {
                        drawerChannelList.post(() ->
                                focusRow(drawerChannelList, browseRowOfPlaying(), 50));
                    }
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) return true;
                if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                    flushPendingGroup();
                    return true;
                }
            } else if (channelRow >= 0) {
                if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (channelRow < entries.size() - 1) {
                        focusRow(drawerChannelList, channelRow + 1, 50);
                        centerScroll(drawerChannelList, channelRow + 1, 50);
                    }
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_UP) {
                    if (channelRow > 0) {
                        focusRow(drawerChannelList, channelRow - 1, 50);
                        centerScroll(drawerChannelList, channelRow - 1, 50);
                    } else drawerTabs[0].requestFocus();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                    focusRow(drawerGroupList,
                            browseGroup == FAV_GROUP ? 0 : browseGroup + 1, 46);
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
                if (code == KeyEvent.KEYCODE_MENU && channelRow < entries.size()) {
                    toggleFavorite(entries.get(channelRow)[0], entries.get(channelRow)[1]);
                    return true;
                }
            }
        } else if (drawerTab == 3) {
            int row = -1, col = -1;
            for (int i = 0; i < settingRows.size(); i++) {
                int c = settingRows.get(i).indexOf(f);
                if (c >= 0) { row = i; col = c; break; }
            }
            if (row >= 0) {
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (col > 0) settingRows.get(row).get(col - 1).requestFocus();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (col < settingRows.get(row).size() - 1) {
                        settingRows.get(row).get(col + 1).requestFocus();
                    }
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_UP) {
                    if (row > 0) {
                        List<Button> prev = settingRows.get(row - 1);
                        prev.get(Math.min(col, prev.size() - 1)).requestFocus();
                    } else drawerTabs[3].requestFocus();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (row < settingRows.size() - 1) {
                        List<Button> next = settingRows.get(row + 1);
                        next.get(Math.min(col, next.size() - 1)).requestFocus();
                    }
                    return true;
                }
            }
        } else {
            int dayChip = -1;
            for (int i = 0; i < 7; i++) if (f == drawerDayChips[i]) dayChip = i;
            if (dayChip >= 0) {
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (dayChip > 0) drawerDayChips[dayChip - 1].requestFocus();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (dayChip < 6) drawerDayChips[dayChip + 1].requestFocus();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_UP) {
                    drawerTabs[drawerTab].requestFocus();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (!programs.isEmpty()) {
                        focusRow(drawerList, drawerTargetRow(), 46);
                    }
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }
            int rowPos = focusedAdapterPos(drawerList, f);
            if (rowPos >= 0) {
                if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (rowPos < drawerCount() - 1) {
                        focusRow(drawerList, rowPos + 1, 46);
                        centerScroll(drawerList, rowPos + 1, 46);
                    }
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_UP) {
                    if (rowPos > 0) {
                        focusRow(drawerList, rowPos - 1, 46);
                        centerScroll(drawerList, rowPos - 1, 46);
                    } else if (drawerTab == 2) {
                        if (drawerDayChips[epgDayOffset] != null) drawerDayChips[epgDayOffset].requestFocus();
                    } else drawerTabs[drawerTab].requestFocus();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_LEFT
                        || code == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
            }
        }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                || code == KeyEvent.KEYCODE_DPAD_UP
                || code == KeyEvent.KEYCODE_DPAD_DOWN) return true;
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onPause() {
        super.onPause();
        wasPlayingBeforePause = player != null && player.isPlaying();
        if (wasPlayingBeforePause) player.pause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (wasPlayingBeforePause && player != null) player.play();
        wasPlayingBeforePause = false;
        // 从设置添加直播回来：源可能变了，重新加载（照现版 revision 思路，进页即查）
        String cur = Prefs.str(HawkConfig.LIVE_API_URL, "")
                + "|" + Prefs.str("mobile_live_current", "")
                + "|" + Prefs.str("mobile_live_revision", "");
        if (firstLoadDone) {
            if (!TextUtils.equals(cur, lastLiveUrl)) {
                lastLiveUrl = cur;
                firstLoadDone = false;
                loadLive();
            }
        } else {
            lastLiveUrl = cur;
        }
    }

    private String lastLiveUrl = null;

    @Override
    protected void onDestroy() {
        liveLoadSeq++;
        epgSeq++;
        if (epgToken != null) epgToken.cancel();
        try { main.removeCallbacksAndMessages(null); } catch (Throwable ignored) {}
        if (player != null) {
            try { player.release(); } catch (Throwable ignored) {}
            player = null;
        }
        super.onDestroy();
    }

    /** 台标只显图标：图源多是「图标+台名」横版，频道名右边已显示，框里再挤文字重复又糊。
     *  横版裁左侧方形图标区，竖版裁顶部方形，方图整张。 */
    private static final IconCrop ICON_CROP = new IconCrop();

    private static class IconCrop extends BitmapTransformation {
        @Override protected Bitmap transform(@NonNull BitmapPool pool,
                @NonNull Bitmap in, int outW, int outH) {
            int w = in.getWidth(), h = in.getHeight();
            if (w > h * 5 / 4) return Bitmap.createBitmap(in, 0, 0, h, h);
            if (h > w * 5 / 4) return Bitmap.createBitmap(in, 0, 0, w, w);
            return in;
        }
        @Override public void updateDiskCacheKey(@NonNull java.security.MessageDigest md) {
            md.update("feiplay-icon-crop-v1".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    private void loadLogo(ImageView iv, TextView initials, LiveChannelItem item, String name) {
        if (iv == null) return;
        String logo = item == null ? "" : item.getChannelLogo();
        if (TextUtils.isEmpty(logo)) {
            try {
                String[] resolved =
                        LiveEpgNative.resolveLogoAndTag(name, logo, logoTemplate);
                if (resolved != null && resolved.length > 0) logo = resolved[0];
            } catch (Throwable ignored) {}
        }
        // 同台标重绑跳过（整表刷新/滚动回绑不重发 Glide、不闪首字）
        if (!TextUtils.isEmpty(logo) && logo.equals(iv.getTag())
                && iv.getDrawable() != null) {
            if (initials != null) initials.setVisibility(View.GONE);
            return;
        }
        iv.setTag(TextUtils.isEmpty(logo) ? null : logo);
        Object model = null;
        try { model = Ui.picModel(logo); } catch (Throwable ignored) {}
        if (initials != null) initials.setVisibility(View.VISIBLE);
        try {
        if (model == null) {
            Glide.with(this).clear(iv);
            iv.setImageDrawable(null);
        } else {
            Glide.with(this).load(model)
                    .override(Ui.dp(this, 96), Ui.dp(this, 96))
                    .transform(ICON_CROP)
                    .dontAnimate().fitCenter()
                    .listener(new RequestListener<android.graphics.drawable.Drawable>() {
                        @Override public boolean onLoadFailed(
                                com.bumptech.glide.load.engine.GlideException e, Object m,
                                Target<android.graphics.drawable.Drawable> t, boolean first) {
                            iv.setTag(null);
                            if (initials != null) initials.setVisibility(View.VISIBLE);
                            return false;
                        }
                        @Override public boolean onResourceReady(
                                android.graphics.drawable.Drawable r, Object m,
                                Target<android.graphics.drawable.Drawable> t,
                                com.bumptech.glide.load.DataSource ds, boolean first) {
                            // 图标出来就藏兜底首字，透明底台标不透字重复
                            if (initials != null) initials.setVisibility(View.GONE);
                            return false;
                        }
                    }).into(iv);
        }
        } catch (Throwable ignored) {
            // 台标加载失败只留首字兜底，不拖崩列表布局
            if (initials != null) initials.setVisibility(View.VISIBLE);
        }
    }

    // ------------------------------------------------------------ 适配器
    private class GroupAdapter extends RecyclerView.Adapter<GroupAdapter.Holder> {
        class Holder extends RecyclerView.ViewHolder {
            TextView text;
            View bar;
            Holder(View root, TextView t, View b) { super(root); text = t; bar = b; }
        }
        @NonNull @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int vt) {
            FrameLayout row = new FrameLayout(LiveActivity.this);
            row.setFocusable(true);
            row.setFocusableInTouchMode(true);
            row.setForeground(rowFrame(12));
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(LiveActivity.this, 46));
            lp.setMargins(Ui.dp(LiveActivity.this, 6), Ui.dp(LiveActivity.this, 2),
                    Ui.dp(LiveActivity.this, 6), Ui.dp(LiveActivity.this, 2));
            row.setLayoutParams(lp);
            View bar = new View(LiveActivity.this);
            bar.setBackground(panelBg(Ui.PINK, 3, 0));
            FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                    Ui.dp(LiveActivity.this, 3), Ui.dp(LiveActivity.this, 18));
            barLp.gravity = Gravity.CENTER_VERTICAL | Gravity.START;
            row.addView(bar, barLp);
            TextView t = Ui.text(LiveActivity.this, "", 15, Ui.MUTED);
            t.setGravity(Gravity.CENTER);
            t.setMaxLines(2);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setPadding(Ui.dp(LiveActivity.this, 8), 0, Ui.dp(LiveActivity.this, 8), 0);
            row.addView(t, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            return new Holder(row, t, bar);
        }
        @Override public void onBindViewHolder(@NonNull Holder h, int pos) {
            int group = pos == 0 ? FAV_GROUP : pos - 1;
            boolean selected = group == browseGroup;
            h.text.setText(groupName(group));
            h.text.setTextColor(selected ? Ui.TEXT : Ui.MUTED);
            h.text.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            h.bar.setVisibility(selected ? View.VISIBLE : View.GONE);
            h.itemView.setBackground(selected
                    ? panelBg(Color.parseColor("#1A2947"), 12, 0) : null);
            h.itemView.setOnClickListener(v -> {
                flushPendingGroup();
                selectGroup(group);
            });
            h.itemView.setOnFocusChangeListener((v, focused) -> {
                if (!focused) return;
                centerScroll(groupList, pos, 46);
                // 焦点即切换，140ms 防抖，连按只换最后一组（照现版，防整列重绑掉帧）
                if (group != browseGroup) {
                    pendingGroup = group;
                    main.removeCallbacks(applyPendingGroup);
                    main.postDelayed(applyPendingGroup, 140);
                }
            });
        }
        @Override public int getItemCount() { return (groups == null ? 0 : groups.size()) + 1; }
    }

    private class ChannelAdapter extends RecyclerView.Adapter<ChannelAdapter.Holder> {
        class Holder extends RecyclerView.ViewHolder {
            FrameLayout logoBox;
            ImageView logo;
            TextView initials;
            TextView number;
            TextView name;
            TextView tag;
            TextView playingMark;
            TextView favMark;
            Holder(View root) { super(root); }
        }
        @NonNull @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int vt) {
            LinearLayout row = new LinearLayout(LiveActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setFocusable(true);
            row.setFocusableInTouchMode(true);
            row.setForeground(rowFrame(12));
            row.setPadding(Ui.dp(LiveActivity.this, 8), Ui.dp(LiveActivity.this, 7),
                    Ui.dp(LiveActivity.this, 8), Ui.dp(LiveActivity.this, 7));
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(LiveActivity.this, 50));
            lp.setMargins(Ui.dp(LiveActivity.this, 6), Ui.dp(LiveActivity.this, 2),
                    Ui.dp(LiveActivity.this, 6), 0);
            row.setLayoutParams(lp);
            Holder h = new Holder(row);
            h.logoBox = new FrameLayout(LiveActivity.this);
            h.initials = Ui.text(LiveActivity.this, "", 11, Ui.MUTED);
            h.initials.setGravity(Gravity.CENTER);
            h.logoBox.addView(h.initials, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            h.logo = new ImageView(LiveActivity.this);
            h.logo.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            int pad = Ui.dp(LiveActivity.this, 4);
            h.logo.setPadding(pad, pad, pad, pad);
            h.logoBox.addView(h.logo, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            row.addView(h.logoBox, new LinearLayout.LayoutParams(
                    Ui.dp(LiveActivity.this, 36), Ui.dp(LiveActivity.this, 32)));
            h.number = Ui.text(LiveActivity.this, "", 11, Ui.MUTED);
            h.number.setTypeface(Typeface.DEFAULT_BOLD);
            LinearLayout.LayoutParams numLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            numLp.leftMargin = Ui.dp(LiveActivity.this, 8);
            row.addView(h.number, numLp);
            h.name = Ui.text(LiveActivity.this, "", 15, Ui.TEXT);
            h.name.setSingleLine(true);
            h.name.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            nameLp.leftMargin = Ui.dp(LiveActivity.this, 6);
            row.addView(h.name, nameLp);
            h.tag = Ui.text(LiveActivity.this, "", 10, Ui.MUTED);
            h.tag.setBackground(panelBg(Color.argb(50, 255, 255, 255), 4, 0));
            h.tag.setPadding(Ui.dp(LiveActivity.this, 5), Ui.dp(LiveActivity.this, 1),
                    Ui.dp(LiveActivity.this, 5), Ui.dp(LiveActivity.this, 1));
            row.addView(h.tag);
            h.favMark = Ui.text(LiveActivity.this, "♥", 14, Ui.PINK);
            LinearLayout.LayoutParams favLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            favLp.leftMargin = Ui.dp(LiveActivity.this, 6);
            row.addView(h.favMark, favLp);
            h.playingMark = Ui.text(LiveActivity.this, "播放中", 10, Ui.PINK);
            LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            playLp.leftMargin = Ui.dp(LiveActivity.this, 6);
            row.addView(h.playingMark, playLp);
            return h;
        }
        @Override public void onBindViewHolder(@NonNull Holder h, int pos) {
            List<int[]> entries = browseEntries();
            if (pos < 0 || pos >= entries.size()) return;
            int group = entries.get(pos)[0];
            int channel = entries.get(pos)[1];
            if (channel < 0 || channel >= channelsOf(group).size()) return;
            LiveChannelItem item = channelsOf(group).get(channel);
            if (item == null) return;
            String name = channelName(item, channel);
            boolean playing = group == playingGroup && channel == playingChannel;
            h.itemView.setBackground(playing
                    ? panelBg(Color.parseColor("#1A2947"), 12, 0) : null);
            h.logoBox.setBackground(logoBoxBg());
            h.initials.setTextColor(darkLogo ? Ui.MUTED : Color.parseColor("#5A6B80"));
            h.number.setText(String.format(Locale.ROOT, "%03d", channel + 1));
            h.number.setTextColor(playing ? Ui.PINK : Ui.MUTED);
            h.name.setText(name);
            h.name.setTextColor(playing ? Ui.PINK : Ui.TEXT);
            h.name.setTypeface(playing ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            List<String> urls = item.getChannelUrls();
            int lines = urls == null ? 0 : urls.size();
            h.tag.setText(lines > 1 ? lines + "线" : "");
            h.tag.setVisibility(lines > 1 ? View.VISIBLE : View.GONE);
            h.favMark.setVisibility(isFavorite(group, channel) ? View.VISIBLE : View.GONE);
            h.playingMark.setVisibility(playing ? View.VISIBLE : View.GONE);
            h.initials.setText(name.isEmpty() ? "" : name.substring(0, 1));
            loadLogo(h.logo, h.initials, item, name);
            h.itemView.setOnClickListener(v -> {
                // 确认频道只在小窗换台；同频道再确认全屏（照现版）
                if (group == playingGroup && channel == playingChannel
                        && replayProgram == null) {
                    enterFullscreen(ENTRY_CHANNEL);
                } else {
                    startChannel(group, channel, rememberedLine(item, name));
                }
            });
            h.itemView.setOnLongClickListener(v -> {
                nextLineOf(group, channel);
                return true;
            });
        }
        @Override public int getItemCount() { return browseEntries().size(); }
    }

    private class ProgramAdapter extends RecyclerView.Adapter<ProgramAdapter.Holder> {
        class Holder extends RecyclerView.ViewHolder {
            View bar;
            TextView time;
            TextView state;
            TextView title;
            Holder(View root) { super(root); }
        }
        @NonNull @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int vt) {
            LinearLayout row = new LinearLayout(LiveActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setFocusable(true);
            row.setFocusableInTouchMode(true);
            row.setForeground(rowFrame(12));
            row.setPadding(Ui.dp(LiveActivity.this, 10), Ui.dp(LiveActivity.this, 8),
                    Ui.dp(LiveActivity.this, 10), Ui.dp(LiveActivity.this, 8));
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = Ui.dp(LiveActivity.this, 6);
            row.setLayoutParams(lp);
            Holder h = new Holder(row);
            h.bar = new View(LiveActivity.this);
            row.addView(h.bar, new LinearLayout.LayoutParams(
                    Ui.dp(LiveActivity.this, 3), Ui.dp(LiveActivity.this, 34)));
            LinearLayout timeCol = new LinearLayout(LiveActivity.this);
            timeCol.setOrientation(LinearLayout.VERTICAL);
            h.time = Ui.text(LiveActivity.this, "", 14, Ui.TEXT);
            h.time.setTypeface(Typeface.DEFAULT_BOLD);
            timeCol.addView(h.time);
            h.state = Ui.text(LiveActivity.this, "", 10, Ui.MUTED);
            timeCol.addView(h.state);
            LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(Ui.dp(LiveActivity.this, 78),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            tcLp.leftMargin = Ui.dp(LiveActivity.this, 10);
            row.addView(timeCol, tcLp);
            h.title = Ui.text(LiveActivity.this, "", 14, Ui.TEXT);
            h.title.setMaxLines(2);
            h.title.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(h.title, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            return h;
        }
        @Override public void onBindViewHolder(@NonNull Holder h, int pos) {
            if (programs == null || pos < 0 || pos >= programs.size()) return;
            LiveEpgNative.Program p = programs.get(pos);
            if (p == null) return;
            long now = System.currentTimeMillis();
            boolean current = now >= p.start && now < p.stop;
            boolean upcoming = now < p.start;
            h.bar.setBackground(panelBg(current ? Ui.PINK
                    : upcoming ? Color.argb(120, 169, 183, 204) : Ui.MUTED, 2, 0));
            h.time.setText(timeText(p.start));
            h.time.setTextColor(current ? Ui.PINK : upcoming ? Ui.TEXT : Ui.MUTED);
            h.state.setText(current ? "直播中" : upcoming ? "即将播出" : "已结束");
            h.state.setTextColor(current ? Ui.PINK : Ui.MUTED);
            boolean replaying = isReplayProgram(p);
            h.state.setText(replaying ? "回看中" : h.state.getText());
            h.title.setText((p.title == null ? "" : p.title) + programTag(p));
            h.title.setTextColor(current || upcoming || replaying ? Ui.TEXT : Ui.MUTED);
            h.title.setTypeface(current || replaying ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            h.itemView.setBackground(panelBg(current || replaying
                    ? Color.parseColor("#1A2947") : Color.parseColor("#111C30"), 12, 0));
            h.itemView.setOnClickListener(v -> onProgramClicked(p));
        }
        @Override public int getItemCount() { return programs == null ? 0 : programs.size(); }
    }
}
