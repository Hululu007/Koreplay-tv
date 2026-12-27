package com.feiplay.nativeui;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.util.DisplayMetrics;

import me.jessyan.autosize.AutoSizeCompat;

/**
 * 所有页面共用基类。尺寸适配照搬 OK影视/FongMi TV 已验证的方法：
 * 设计稿 1280×720dp（清单 meta-data，与现版 A 同画布），AutoSize 读物理屏宽
 * 把密度换算成「屏宽像素 ÷ 1280」，界面在任何电视上占比一致；每次取 Resources 都重刷一遍，
 * 系统或别的库改了密度也盖不掉。字号 sp 跟随同一密度。
 * 前两包错在：没给 AutoSize 设计稿尺寸，它按默认手机稿 360dp 宽换算，
 * 密度被放大 1280/360≈3.56 倍，界面就巨大化；第二包自己改的密度又被它盖掉，
 * 还叠了 4/3，所以越修越大。
 */
public abstract class TvActivity extends Activity {
    private int appliedW = -1, appliedH = -1;
    private float appliedDensity = -1f, appliedScaledDensity = -1f;

    @Override
    public Resources getResources() {
        Resources resources = super.getResources();
        // 流畅度：getResources() 在绑卡/绘制热路径被调几千次（Ui.dp 每次都走这里），
        // 旧写法每次都跑一遍 AutoSizeCompat（十几次单例取用+SparseArray 查找+写
        // DisplayMetrics/Configuration）。密度没被系统或别的库改掉就跳过，
        // 漂移了才重刷，适配结果不变。
        DisplayMetrics dm = resources.getDisplayMetrics();
        if (dm.density != appliedDensity || dm.scaledDensity != appliedScaledDensity) {
            try {
                AutoSizeCompat.autoConvertDensityOfGlobal(resources);
            } catch (Throwable ignored) {}
            appliedDensity = dm.density;
            appliedScaledDensity = dm.scaledDensity;
        }
        return resources;
    }

    static final int REQ_STORAGE_PERMISSION = 4201;

    /** 文件访问是否已够用：Android 11+ 看「所有文件访问」，旧版看读写权限。 */
    boolean hasStorageAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            return Environment.isExternalStorageManager();
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    /** 申请文件访问：Android 11+ 跳系统「所有文件访问」页（清单已声明
     *  MANAGE_EXTERNAL_STORAGE），旧版走运行时权限弹窗。本地脚本目录/
     *  本地直播文件/备份导出都靠它，之前全应用没人申请过。 */
    void requestStorageAccess() {
        if (hasStorageAccess()) return;
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                Intent intent = new Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(intent);
                return;
            } catch (Throwable ignored) {}
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                return;
            } catch (Throwable ignored) {}
        }
        requestPermissions(new String[]{
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE},
                REQ_STORAGE_PERMISSION);
    }

    @Override
    protected void onCreate(android.os.Bundle saved) {
        super.onCreate(saved);
        DisplayMetrics real = Ui.realMetrics(this);
        appliedW = real.widthPixels;
        appliedH = real.heightPixels;
    }

    // 全局无转场动画：搜索选剧进详情等页面切换直接完整界面，不闪卡
    @Override
    public void startActivity(android.content.Intent intent) {
        super.startActivity(intent);
        overridePendingTransition(0, 0);
    }

    @Override
    public void finish() {
        super.finish();
        overridePendingTransition(0, 0);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // HDMI 分辨率中途变了：物理像素变了就重建页面按新屏宽排版。
        DisplayMetrics real = Ui.realMetrics(this);
        if (appliedW > 0 && (real.widthPixels != appliedW || real.heightPixels != appliedH)) {
            recreate();
        }
    }
}
