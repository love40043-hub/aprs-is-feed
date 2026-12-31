package com.atakmap.plugins.aprsfeed;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 发信台站标识（AX.25 地址栏）工具。
 *
 * <p>AX.25 地址栏只接受大写字母/数字，主体 1–6 位，可选 SSID {@code -0..-15}。
 * 本插件在「标准 APRS 兼容」与「封闭自定义台站（非火腿、无呼号）」两种场景下都用
 * 同一套字符校验：不是呼号也无所谓，只要能在地址栏里放得下、两端能对上。</p>
 *
 * <p>取值优先级：电台 BSS 读回的 {@code aprsCallsign+SSID} → 面板登录呼号 →
 * ATAK 自身呼号（最后一档基本不合法，仅兜底）。</p>
 */
public final class AprsStationId {

    /** 主体 1–6 位 A-Z/0-9，可选“-SSID”。 */
    private static final Pattern FORM = Pattern.compile("[A-Z0-9]{1,6}(-[0-9]{1,2})?");

    private AprsStationId() {
    }

    /** 去空格、转大写；非法字符原样保留（由 {@link #isValid} 判负）。 */
    public static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.trim().toUpperCase(Locale.US).replace(" ", "");
    }

    /** 是否是能放进 AX.25 地址栏的合法标识。 */
    public static boolean isValid(String id) {
        if (id == null) {
            return false;
        }
        String v = normalize(id);
        if (v.isEmpty() || !FORM.matcher(v).matches()) {
            return false;
        }
        int dash = v.indexOf('-');
        if (dash >= 0) {
            int ssid;
            try {
                ssid = Integer.parseInt(v.substring(dash + 1));
            } catch (NumberFormatException e) {
                return false;
            }
            if (ssid < 0 || ssid > 15) {
                return false;
            }
            // 主体里可能出现 “CF-33” 这种误写法：CF + SSID 33 越界，已被上面挡掉。
        }
        return true;
    }

    /**
     * 去掉 SSID 的主体（{@code N0CALL-15 → N0CALL}）。
     *
     * <p>收消息时用：对端可能发给 {@code -7}（电台地址）也可能发给 {@code -15}
     * （网络地址），只要主体相同就该收下，不能因为 SSID 不同就丢掉。</p>
     */
    public static String base(String id) {
        String v = normalize(id);
        int dash = v.indexOf('-');
        return dash >= 0 ? v.substring(0, dash) : v;
    }

    /**
     * 是否像一个标准业余呼号（6 位主体、首位字母、含数字）。
     *
     * <p>只用来决定「能不能往 APRS-IS 上传 / 能不能和标准 APRS 客户端互通」，
     * 不用于拒绝发送——战术标识在封闭场景下照发，只是不进互联网。</p>
     */
    public static boolean isStandardCall(String id) {
        String v = normalize(id);
        int dash = v.indexOf('-');
        String base = dash >= 0 ? v.substring(0, dash) : v;
        if (base.length() != 6) {
            return false;
        }
        if (!Character.isLetter(base.charAt(0))) {
            return false;
        }
        boolean hasDigit = false;
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            if (!Character.isLetterOrDigit(c)) {
                return false;
            }
            if (Character.isDigit(c)) {
                hasDigit = true;
            }
        }
        return hasDigit;
    }

    /** 电台出厂/未配置时 BSS 里回读到的占位值，不能拿去当源地址发。 */
    private static boolean isPlaceholder(String v) {
        if (v == null) {
            return false;
        }
        String u = normalize(v);
        return u.equals("NOCALL") || u.equals("N0CALL") || u.equals("NIL")
                || u.equals("NONE") || u.equals("EMPTY");
    }

    /**
     * 解析当前应使用的发信标识。
     *
     * @param radioCall 电台 BSS 读回的呼号（可能为空）
     * @param loginCall 面板里填的登录呼号
     * @param atakCall  ATAK 自身呼号（兜底）
     * @return 第一个通过 {@link #isValid} 的值；都不合法则返回空串
     */
    public static String resolve(String radioCall, String loginCall, String atakCall) {
        String r = normalize(radioCall);
        if (isValid(r) && !isPlaceholder(r)) {
            return r;
        }
        String l = normalize(loginCall);
        if (isValid(l) && !isPlaceholder(l)) {
            return l;
        }
        String a = normalize(atakCall);
        if (isValid(a) && !isPlaceholder(a)) {
            return a;
        }
        return "";
    }
}
