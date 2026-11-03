package com.atakmap.plugins.aprsfeed;

import android.util.Log;

import com.atakmap.android.cot.CotMapComponent;
import com.atakmap.comms.CotDispatcher;
import com.atakmap.coremap.cot.event.CotDetail;
import com.atakmap.coremap.cot.event.CotEvent;
import com.atakmap.coremap.cot.event.CotPoint;
import com.atakmap.coremap.maps.time.CoordinatedTime;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * RF 收到的 APRS 信标 → ATAK SA 网络（随 ATAK 已连接的 TakServer / OTS 自动上行）。
 *
 * <p>调用 {@link CotMapComponent#getExternalDispatcher()} 拿到 ATAK 的对外 CoT 分发器，
 * 把信标包装成 CoT（类型 {@code a-n-G}，UID 稳定，呼号带完整 SSID 后缀）广播出去——
 * ATAK 客户端已建立的 TakServer 连接会把注入的 CoT 转发到 OTS，远端 ATAK 即可看到。</p>
 *
 * <p>线程安全：可从 KISS / 蓝牙读线程直接调用（{@link CotDispatcher#dispatch} 内部处理
 * 线程切换）。同呼号 60 秒节流防刷屏；台站表上限 512，超限即清空（成本低、尽力而为）。</p>
 */
public final class AprsCotInjector {

    private static final String TAG = "AprsCotInjector";

    /** 同呼号两次注入的最短间隔（毫秒）：30 秒。位置更新更跟手；密集信标
     *  环境下 60 秒更省流量，改这里即可。 */
    private static final long THROTTLE_MS = 30_000L;

    /** 节流表上限：超过即清空重来（与台站表同量级，内存可忽略）。 */
    private static final int MAX_ENTRIES = 512;

    /** CoT 存活时长（毫秒）：APRS 信标位置 90 秒后过期。 */
    private static final long STALE_MS = 90_000L;

    /** 节流表：完整呼号（含 SSID）→ 上次注入时间戳。 */
    private static final Map<String, Long> lastInject = new ConcurrentHashMap<>();

    private AprsCotInjector() {
    }

    /**
     * 注入一条 RF 信标到 ATAK SA 网络。
     *
     * @param sourceCall 完整呼号（含 SSID 后缀，如 {@code BG6ABC-9}）
     * @param lat        纬度
     * @param lon        经度
     * @param timeMillis 信标时间（epoch millis）
     * @param remark     备注（可空），写入 CoT remarks
     */
    public static void inject(String sourceCall, double lat, double lon,
                              long timeMillis, String remark) {
        if (sourceCall == null || sourceCall.trim().isEmpty()
                || Double.isNaN(lat) || Double.isNaN(lon)
                || lat < -90 || lat > 90 || lon < -180 || lon > 180) {
            return;
        }
        String key = sourceCall.trim().toUpperCase(Locale.US);
        long now = System.currentTimeMillis();
        Long prev = lastInject.get(key);
        if (prev != null && now - prev < THROTTLE_MS) {
            return;
        }
        lastInject.put(key, now);
        if (lastInject.size() > MAX_ENTRIES) {
            lastInject.clear();
        }

        try {
            CotEvent event = new CotEvent();
            event.setType("a-n-G");
            event.setUID("aprs-rf-" + key.toLowerCase(Locale.US));
            event.setHow("m-g");
            event.setTime(new CoordinatedTime(timeMillis));
            event.setStart(new CoordinatedTime(timeMillis));
            event.setStale(new CoordinatedTime(timeMillis + STALE_MS));
            event.setPoint(new CotPoint(lat, lon, 0d, 0d, 0d));

            CotDetail detail = new CotDetail("detail");
            CotDetail contact = new CotDetail("contact");
            contact.setAttribute("callsign", key); // 完整呼号（基呼 + SSID 后缀）
            detail.addChild(contact);
            if (remark != null && !remark.isEmpty()) {
                CotDetail remarks = new CotDetail("remarks");
                remarks.setInnerText(remark);
                detail.addChild(remarks);
            }
            event.setDetail(detail);

            CotDispatcher dispatcher = CotMapComponent.getInstance()
                    .getExternalDispatcher();
            if (dispatcher != null) {
                dispatcher.dispatch(event);
            }
        } catch (Exception e) {
            // 注入失败不影响主链路（收包/显示照常）
            Log.e(TAG, "inject failed: " + key, e);
        }
    }
}
