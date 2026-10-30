package com.atakmap.plugins.aprsfeed;

/**
 * Standard APRS-IS passcode generation ("24250-style" algorithm, the classic
 * KA9Q aprspass method). The APRS-IS servers validate an uploader by this
 * passcode, so a random/empty passcode is treated as unverified and uplinked
 * frames get dropped — which is why the RF→IS gateway appeared to not forward.
 *
 * <p>Algorithm: XOR each character of the base callsign (SSID stripped) into
 * {@code 0x73E2}, once shifted left by 8 and once raw; the low 16 bits of the
 * result are the passcode. Only A–Z and 0–9 are used.</p>
 */
public final class AprsPasscode {

    private AprsPasscode() {
    }

    /** @return passcode for the given callsign, or -1 when no usable call. */
    public static int compute(String callsign) {
        String call = (callsign == null ? "" : callsign.trim()).toUpperCase();
        int dash = call.indexOf('-');
        if (dash > 0) {
            call = call.substring(0, dash);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < call.length(); i++) {
            char c = call.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) {
                sb.append(c);
            }
        }
        call = sb.toString();
        if (call.isEmpty()) {
            return -1;
        }
        int code = 0x73E2;
        for (int i = 0; i < call.length(); i++) {
            char c = call.charAt(i);
            code ^= (c << 8);
            code ^= c;
        }
        return code & 0xFFFF;
    }
}
