package app.buddy.assistant;

import android.accessibilityservice.AccessibilityService;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Muse Connect: Joy's own link between this Buddy and his Muse, through his focus server
 * (Muse &lt;-&gt; server &lt;-&gt; this app, polling — not a live chat, and Muse is not one of Buddy's
 * in-app agents). When switched on, MuseConnectService polls the server: focus sessions are
 * enforced with the accessibility service, new chat messages from Muse become notifications,
 * screen time is reported when Usage Access is already granted, and safe phone commands
 * (ping, open_app, read_screen, show_notification, go_home) run if the server offers them.
 * The token Joy types here stays in app-private storage; it is never in the code.
 */
final class MuseConnect {
    static final String DEFAULT_URL = "https://swapnofilx.duckdns.org/focus-api";
    static final String CHANNEL = "muse_connect";
    private static final String PREFS = "muse_connect";

    // The last focus state the server gave us, for the quick local guard between polls.
    private static volatile boolean focusActive;
    private static volatile long focusUntil; // epoch seconds, 0 = no end given
    private static volatile Set<String> focusAllowed = new HashSet<>();
    private static volatile String lastBlockedPkg;
    private static volatile long lastBlockedAt;

    private MuseConnect() {
    }

    // ------------------------------------------------------------------ settings

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean enabled(Context c) {
        return prefs(c).getBoolean("enabled", false);
    }

    static void setEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean("enabled", on).apply();
        MuseConnectService.sync(c);
    }

    static String url(Context c) {
        String u = prefs(c).getString("url", DEFAULT_URL);
        if (u == null || u.trim().isEmpty()) u = DEFAULT_URL;
        u = u.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    static String token(Context c) {
        String t = prefs(c).getString("token", "");
        return t == null ? "" : t.trim();
    }

    static void save(Context c, String url, String token) {
        prefs(c).edit().putString("url", url == null ? "" : url.trim())
                .putString("token", token == null ? "" : token.trim()).apply();
    }

    static boolean configured(Context c) {
        return !token(c).isEmpty();
    }

    // ------------------------------------------------------------------ HTTP

    /** {status code (0 = never answered), body}. The token never shows in either. */
    private static Object[] request(Context c, String method, String path, JSONObject body, boolean auth) {
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(url(c) + path).openConnection();
            con.setRequestMethod(method);
            con.setConnectTimeout(10_000);
            con.setReadTimeout(15_000);
            con.setInstanceFollowRedirects(false);
            if (auth && configured(c)) con.setRequestProperty("Authorization", "Bearer " + token(c));
            if (body != null) {
                con.setDoOutput(true);
                con.setRequestProperty("Content-Type", "application/json");
                try (OutputStream o = con.getOutputStream()) {
                    o.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            int code = con.getResponseCode();
            InputStream in = code >= 400 ? con.getErrorStream() : con.getInputStream();
            return new Object[]{code, in == null ? "" : read(in)};
        } catch (Exception e) {
            return new Object[]{0, String.valueOf(e.getMessage())};
        } finally {
            if (con != null) con.disconnect();
        }
    }

    private static String read(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0 && o.size() < (1 << 20)) o.write(buf, 0, n);
        return o.toString("UTF-8");
    }

    /**
     * Pairing: Joy reads a one-time 6-digit code on his server's pair page (admin login only)
     * and types it here; the server answers with the token once, which is saved on this phone
     * and never shown. Plain-words result; worker thread only.
     */
    static String redeemPairing(Context c, String code) {
        String clean = code == null ? "" : code.trim();
        if (!clean.matches("\\d{6}")) return c.getString(R.string.muse_pair_bad_code);
        try {
            JSONObject body = new JSONObject();
            body.put("code", clean);
            Object[] r = request(c, "POST", "/api/pair/redeem", body, false);
            int status = (int) r[0];
            if (status == 200) {
                String token = new JSONObject((String) r[1]).optString("token", "");
                if (token.isEmpty()) return c.getString(R.string.muse_pair_failed, "200");
                save(c, url(c), token);
                return c.getString(R.string.muse_pair_ok);
            }
            if (status == 401) return c.getString(R.string.muse_pair_wrong);
            if (status == 410) return c.getString(R.string.muse_pair_expired);
            if (status == 429) return c.getString(R.string.muse_pair_too_many);
            if (status == 0) return c.getString(R.string.muse_test_no_server, "0");
            return c.getString(R.string.muse_pair_failed, String.valueOf(status));
        } catch (Exception e) {
            return c.getString(R.string.muse_pair_failed, "0");
        }
    }

    /** Plain-words result of the settings page's Test button. Runs on a worker thread. */
    static String test(Context c) {
        Object[] health = request(c, "GET", "/api/health", null, false);
        if ((int) health[0] != 200) {
            return c.getString(R.string.muse_test_no_server, String.valueOf(health[0]));
        }
        if (!configured(c)) return c.getString(R.string.muse_test_no_token);
        Object[] focus = request(c, "GET", "/api/focus", null, true);
        if ((int) focus[0] == 401) return c.getString(R.string.muse_test_bad_token);
        if ((int) focus[0] != 200) return c.getString(R.string.muse_test_failed, String.valueOf(focus[0]));
        return c.getString(R.string.muse_test_ok);
    }

    // ------------------------------------------------------------------ one poll

    /** One round of asking the server. Worker thread only; every part fails soft on its own. */
    static void poll(Context c) {
        if (!enabled(c) || !configured(c)) return;
        pollFocus(c);
        pollChat(c);
        pollCommands(c);
        maybeReportScreentime(c);
    }

    private static void pollFocus(Context c) {
        Object[] r = request(c, "GET", "/api/focus", null, true);
        if ((int) r[0] != 200) return;
        try {
            JSONObject o = new JSONObject((String) r[1]);
            focusActive = o.optInt("active", 0) == 1 || o.optBoolean("active", false);
            focusUntil = o.optLong("until", 0);
            Set<String> allowed = new HashSet<>();
            Object raw = o.opt("allowed_apps");
            JSONArray arr = raw instanceof JSONArray ? (JSONArray) raw
                    : raw instanceof String && !((String) raw).isEmpty() ? new JSONArray((String) raw) : null;
            if (arr != null) for (int i = 0; i < arr.length(); i++) {
                String p = arr.optString(i, "").trim();
                if (!p.isEmpty()) allowed.add(p);
            }
            focusAllowed = allowed;
        } catch (Exception ignored) {
        }
    }

    private static void pollChat(Context c) {
        Object[] r = request(c, "GET", "/api/chat", null, true);
        if ((int) r[0] != 200) return;
        try {
            JSONArray arr = new JSONArray((String) r[1]);
            SharedPreferences p = prefs(c);
            long lastSeen = p.getLong("last_chat_id", -1);
            long newest = lastSeen;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject m = arr.optJSONObject(i);
                if (m == null) continue;
                long id = m.optLong("id", 0);
                if (id > newest) newest = id;
                // The first poll only sets the baseline, so old messages don't arrive as a flood.
                if (lastSeen >= 0 && id > lastSeen && "muse".equals(m.optString("sender"))) {
                    notify(c, (int) (id % 100000) + 5000, c.getString(R.string.muse_notice_title),
                            m.optString("text", ""));
                }
            }
            if (newest != lastSeen) p.edit().putLong("last_chat_id", newest).apply();
        } catch (Exception ignored) {
        }
    }

    private static void maybeReportScreentime(Context c) {
        SharedPreferences p = prefs(c);
        long now = System.currentTimeMillis();
        if (now - p.getLong("last_screentime_at", 0) < 30 * 60_000L) return;
        try {
            UsageStatsManager usm = (UsageStatsManager) c.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return;
            Calendar start = Calendar.getInstance();
            start.set(Calendar.HOUR_OF_DAY, 0);
            start.set(Calendar.MINUTE, 0);
            start.set(Calendar.SECOND, 0);
            start.set(Calendar.MILLISECOND, 0);
            // Without Usage Access this comes back empty; then we simply stay quiet.
            List<UsageStats> stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY,
                    start.getTimeInMillis(), now);
            if (stats == null || stats.isEmpty()) return;
            JSONArray items = new JSONArray();
            for (UsageStats s : stats) {
                long seconds = s.getTotalTimeInForeground() / 1000;
                if (seconds < 60 || items.length() >= 30) continue;
                items.put(new JSONObject().put("app", s.getPackageName()).put("seconds", seconds));
            }
            if (items.length() == 0) return;
            String day = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(now));
            Object[] r = request(c, "POST", "/api/screentime",
                    new JSONObject().put("day", day).put("items", items), true);
            if ((int) r[0] == 200) p.edit().putLong("last_screentime_at", now).apply();
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------ focus guard

    /**
     * The quick local check between polls: in a focus session, an app that is not allowed is sent
     * home. Buddy itself, the launcher, calls/emergency and Android Settings (the way to switch
     * any of this off) are never blocked. Needs the accessibility service; without it, no guard.
     */
    static void guard(Context c) {
        if (!enabled(c) || !focusActive) return;
        if (focusUntil > 0 && System.currentTimeMillis() / 1000 > focusUntil) {
            focusActive = false;
            return;
        }
        BuddyService svc = BuddyService.get();
        if (svc == null) return;
        String pkg = svc.foregroundPkg();
        if (pkg == null || focusAllowed.contains(pkg) || alwaysAllowed(c, pkg)) return;
        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
        long now = System.currentTimeMillis();
        if (!pkg.equals(lastBlockedPkg) || now - lastBlockedAt > 60_000) {
            lastBlockedPkg = pkg;
            lastBlockedAt = now;
            notify(c, 4900, c.getString(R.string.muse_focus_title),
                    c.getString(R.string.muse_focus_blocked, appName(c, pkg)));
        }
    }

    private static boolean alwaysAllowed(Context c, String pkg) {
        if (pkg.equals(c.getPackageName())) return true;
        if (pkg.equals("com.android.settings") || pkg.equals("com.android.systemui")) return true;
        String p = pkg.toLowerCase(Locale.US);
        if (p.contains("dialer") || p.contains("telecom") || p.contains("incallui")
                || p.contains("emergency")) return true;
        try {
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            ResolveInfo info = c.getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            return info != null && info.activityInfo != null && pkg.equals(info.activityInfo.packageName);
        } catch (Exception e) {
            return false;
        }
    }

    private static String appName(Context c, String pkg) {
        try {
            PackageManager pm = c.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            return pkg;
        }
    }

    // ------------------------------------------------------------------ commands

    /**
     * Safe commands from the server, if it has a queue yet: a 404 (older server) is ignored.
     * Only the allowlist below ever runs — no tap, type, send, pay or delete in v1.
     */
    private static void pollCommands(Context c) {
        Object[] r = request(c, "GET", "/api/commands/pending", null, true);
        if ((int) r[0] != 200) return;
        try {
            JSONArray arr = new JSONArray((String) r[1]);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject cmd = arr.optJSONObject(i);
                if (cmd == null) continue;
                long id = cmd.optLong("id", 0);
                String type = cmd.optString("type", "");
                JSONObject payload = cmd.optJSONObject("payload");
                if (payload == null) {
                    String raw = cmd.optString("payload", "");
                    payload = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
                }
                String result;
                boolean ok = true;
                try {
                    result = execute(c, type, payload);
                } catch (Exception e) {
                    ok = false;
                    result = String.valueOf(e.getMessage());
                }
                request(c, "POST", "/api/commands/" + id + "/result",
                        new JSONObject().put("status", ok ? "done" : "error").put("result", result), true);
            }
        } catch (Exception ignored) {
        }
    }

    private static String execute(Context c, String type, JSONObject payload) throws Exception {
        switch (type) {
            case "ping":
            case "status": {
                BuddyService svc = BuddyService.get();
                return "ok; foreground=" + (svc == null ? "unknown (accessibility off)" : svc.foregroundPkg())
                        + "; focus=" + (focusActive ? "active" : "off")
                        + "; time=" + new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date());
            }
            case "open_app": {
                String pkg = payload.optString("package", "").trim();
                if (!pkg.matches("[a-zA-Z0-9_.]+")) throw new Exception("bad package name");
                Intent launch = c.getPackageManager().getLaunchIntentForPackage(pkg);
                if (launch == null) throw new Exception("app not found: " + pkg);
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(launch);
                return "opened " + pkg;
            }
            case "read_screen": {
                BuddyService svc = BuddyService.get();
                if (svc == null) throw new Exception("accessibility service is off");
                AccessibilityNodeInfo root = svc.getRootInActiveWindow();
                if (root == null) throw new Exception("no screen to read");
                StringBuilder out = new StringBuilder();
                collectText(root, out, new int[]{300});
                String text = out.toString().trim();
                return text.isEmpty() ? "(no text on screen)" : text;
            }
            case "show_notification": {
                String title = payload.optString("title", c.getString(R.string.muse_notice_title));
                String text = payload.optString("text", "");
                notify(c, 4800 + (int) (System.currentTimeMillis() % 100), title, text);
                return "notification shown";
            }
            case "go_home": {
                BuddyService svc = BuddyService.get();
                if (svc == null) throw new Exception("accessibility service is off");
                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
                return "went home";
            }
            default:
                throw new Exception("command not allowed in v1: " + type);
        }
    }

    private static void collectText(AccessibilityNodeInfo node, StringBuilder out, int[] budget) {
        if (node == null || budget[0]-- <= 0 || out.length() > 4000) return;
        CharSequence t = node.getText();
        if (t == null || t.length() == 0) t = node.getContentDescription();
        if (t != null && t.length() > 0) out.append(t).append('\n');
        for (int i = 0; i < node.getChildCount(); i++) collectText(node.getChild(i), out, budget);
    }

    // ------------------------------------------------------------------ notifications

    static void ensureChannel(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null || nm.getNotificationChannel(CHANNEL) != null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL,
                c.getString(R.string.muse_channel), NotificationManager.IMPORTANCE_DEFAULT);
        nm.createNotificationChannel(ch);
    }

    static void notify(Context c, int id, String title, String text) {
        try {
            ensureChannel(c);
            Intent open = new Intent(c, MuseConnectActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(c, id, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(c, CHANNEL)
                    .setSmallIcon(R.drawable.ic_launcher_monochrome)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(id, n);
        } catch (Exception ignored) {
        }
    }

    /** The quiet ongoing notice the foreground service must show while it polls. */
    static Notification serviceNotice(Context c) {
        ensureChannel(c);
        Intent open = new Intent(c, MuseConnectActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, 4700, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(c.getString(R.string.muse_title))
                .setContentText(c.getString(R.string.muse_service_notice))
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    static boolean usageAccessGranted(Context c) {
        try {
            UsageStatsManager usm = (UsageStatsManager) c.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return false;
            long now = System.currentTimeMillis();
            List<UsageStats> stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY,
                    now - 24 * 3600_000L, now);
            return stats != null && !stats.isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    static boolean accessibilityOn() {
        return BuddyService.get() != null;
    }

    /** Packages the server may name, for the settings page's plain summary. */
    static List<String> allowedNow() {
        return new ArrayList<>(focusAllowed);
    }

    static boolean focusNow() {
        return focusActive && (focusUntil == 0 || System.currentTimeMillis() / 1000 <= focusUntil);
    }
}
