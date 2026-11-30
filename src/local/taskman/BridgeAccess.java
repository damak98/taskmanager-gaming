package local.taskman;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONObject;

final class BridgeAccess {
    static final int PORT = 38765;
    private static int attempts;
    private static long expires;
    private static boolean pairWithShell;
    private static String pairing;

    BridgeAccess() {
    }

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("terminal_bridge", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context context) {
        return prefs(context).getBoolean("enabled", false);
    }

    static synchronized void enable(Context context, boolean enable) {
        SharedPreferences.Editor edit = prefs(context).edit().putBoolean("enabled", enable);
        if (!enable) {
            edit.remove("shell_key");
        }
        edit.commit();
        if (!enable) {
            cancelPairing();
        }
    }

    static String random(int bytes) {
        byte[] buf = new byte[bytes];
        new SecureRandom().nextBytes(buf);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < bytes; i++) {
            sb.append(String.format(Locale.ROOT, "%02x", buf[i] & 0xff));
        }
        return sb.toString();
    }

    static synchronized String beginPairing(boolean withShell) {
        pairing = random(6);
        expires = SystemClock.elapsedRealtime() + 120000L;
        attempts = 0;
        pairWithShell = withShell;
        return pairing;
    }

    static synchronized void cancelPairing() {
        pairing = null;
        expires = 0L;
    }

    static synchronized JSONObject pair(Context context, String code, boolean supportsShell) throws Exception {
        if (!enabled(context) || pairing == null || SystemClock.elapsedRealtime() > expires || attempts >= 5) {
            return null;
        }
        attempts++;
        if (!equal(pairing, code)) {
            return null;
        }
        if (pairWithShell && !supportsShell) {
            return new JSONObject()
                .put("ok", false)
                .put("error", "cli_update_required")
                .put("message", "Update the terminal CLI before pairing with shell access");
        }
        String token = random(32);
        SharedPreferences.Editor edit = prefs(context).edit().putString("token", token);
        JSONObject reply = new JSONObject().put("ok", true).put("token", token);
        if (pairWithShell) {
            String shellKey = random(32);
            edit.putString("shell_key", shellKey);
            reply.put("shell_key", shellKey);
        } else {
            edit.remove("shell_key");
        }
        if (!edit.commit()) {
            return null;
        }
        cancelPairing();
        return reply;
    }

    static boolean authorized(Context context, String token) {
        String saved = prefs(context).getString("token", "");
        return enabled(context) && !saved.isEmpty() && equal(saved, token);
    }

    static synchronized void revoke(Context context) {
        cancelPairing();
        prefs(context).edit().remove("token").remove("shell_key").commit();
    }

    static synchronized String shellKey(Context context) {
        return enabled(context) ? prefs(context).getString("shell_key", "") : "";
    }

    static String sign(String key, String message) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return Base64.encodeToString(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
    }

    static boolean equal(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
