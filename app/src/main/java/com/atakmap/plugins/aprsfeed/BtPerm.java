package com.atakmap.plugins.aprsfeed;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.os.Build;

/**
 * 蓝牙/录音权限按系统版本分档判断。
 * <p>
 * 关键点：{@code BLUETOOTH_CONNECT} / {@code BLUETOOTH_SCAN} 只在 Android 12（API 31）以上存在。
 * 在 Android 11 及以下对这两个权限名调用 {@code checkSelfPermission} 一律返回 DENIED，
 * 于是会出现「位置也开了、蓝牙开关也开了，插件还提示去开附近设备」的假缺权限。
 * 本类把「12+ 走附近设备、11 及以下走安装即授权的 BLUETOOTH」这条分档逻辑集中处理。
 */
public final class BtPerm
{
    private BtPerm() { }

    /** Android 12 及以上才有“附近设备”（BLUETOOTH_CONNECT / BLUETOOTH_SCAN）这一组运行时权限 */
    public static boolean isSdk31Plus()
    {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S;   // API 31
    }

    /** 建立/使用 Bluetooth SPP 连接是否被允许 */
    public static boolean bluetoothReady(Context ctx)
    {
        if (isSdk31Plus()) return granted(ctx, Manifest.permission.BLUETOOTH_CONNECT);
        // API <= 30：BLUETOOTH 是普通权限，安装即授予；只有清单漏声明时才会是 false
        return granted(ctx, Manifest.permission.BLUETOOTH);
    }

    /**
     * 扫描/发现设备是否被允许。
     * <p>
     * 注意本插件只用已配对设备（{@code getBondedDevices()}），不做主动扫描，
     * 所以这个判断只在将来加“搜索电台”功能时才需要。
     */
    public static boolean canDiscovery(Context ctx)
    {
        if (isSdk31Plus()) return granted(ctx, Manifest.permission.BLUETOOTH_SCAN);
        // API <= 30：蓝牙扫描归位置权限管，且系统定位开关必须打开
        return granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION) && locationEnabled(ctx);
    }

    /** 录音（麦克风）权限；API <= 22 安装即授予 */
    public static boolean recordAudioGranted(Context ctx)
    {
        return granted(ctx, Manifest.permission.RECORD_AUDIO);
    }

    /** 系统蓝牙开关是否打开 */
    public static boolean bluetoothOn()
    {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        return adapter != null && adapter.isEnabled();
    }

    /** 面板/状态栏用的短提示 */
    public static String statusHint(Context ctx)
    {
        if (!bluetoothOn()) return "请先打开系统蓝牙";
        if (isSdk31Plus()) return "需要“附近设备”蓝牙权限";
        return "需要蓝牙权限";
    }

    /** 日志里给用户的完整引导，按系统版本说对应的话 */
    public static String hint(Context ctx)
    {
        if (!bluetoothOn()) return "请先打开系统蓝牙后再连接电台";
        if (isSdk31Plus())
        {
            return "缺少蓝牙权限 — 请在 系统设置 → 应用 → ATAK → 权限 中授予“附近的设备”后重试";
        }
        // Android 11 及以下：没有“附近设备”这一项，别让用户去找不存在的开关
        return "缺少蓝牙权限 — 请确认 ATAK 已安装且蓝牙开关已打开"
                + "（Android 11 及以下无需“附近设备”权限，若仍失败请检查电台是否已配对、被其它 App 占用）";
    }

    /** 位置权限 + 定位开关的引导（只在 <=30 的扫描场景用到） */
    public static String locationHint(Context ctx)
    {
        if (isSdk31Plus()) return "缺少蓝牙扫描权限 — 请在权限中授予“附近的设备”";
        if (!granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION))
        {
            return "缺少定位权限 — 请在 系统设置 → 应用 → ATAK → 权限 中允许“位置信息”";
        }
        return "请打开系统定位开关（Android 11 及以下蓝牙扫描依赖定位服务）";
    }

    // -----------------------------------------------------------------

    private static boolean granted(Context ctx, String permission)
    {
        if (ctx == null || permission == null) return false;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;   // API 22 及以下安装即授予
        try
        {
            return ctx.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
        }
        catch (Throwable t)
        {
            return false;
        }
    }

    private static boolean locationEnabled(Context ctx)
    {
        try
        {
            LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return false;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            {
                return lm.isLocationEnabled();
            }
            return lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                    || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        }
        catch (Throwable t)
        {
            return false;
        }
    }
}
