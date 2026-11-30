package local.taskman;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import rikka.shizuku.Shizuku;

public final class BridgeService extends Service {
    private static final int FGS_TYPE_SPECIAL_USE = 1073741824;
    static volatile String lastError;
    static volatile boolean running;

    private volatile boolean closing;
    private ServerSocket server;
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private final Semaphore command = new Semaphore(1);
    private final ThreadPoolExecutor clients = new ThreadPoolExecutor(3, 3, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(3), runnable -> {
        Thread thread = new Thread(runnable, "taskman-client");
        thread.setDaemon(true);
        return thread;
    });

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("terminal", "Terminal bridge", NotificationManager.IMPORTANCE_LOW));
        Notification notification = new Notification.Builder(this, "terminal")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Task Manager bridge")
            .setContentText("Omalauncher terminal can connect")
            .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true)
            .addAction(new Notification.Action.Builder((Icon) null, "Stop bridge", PendingIntent.getService(this, 1, new Intent(this, BridgeService.class).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)).build())
            .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(42, notification, FGS_TYPE_SPECIAL_USE);
        } else {
            startForeground(42, notification);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if ((intent != null && "stop".equals(intent.getAction())) || !BridgeAccess.enabled(this)) {
            BridgeAccess.enable(this, false);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (this.server == null) {
            try {
                this.server = new ServerSocket();
                this.server.setReuseAddress(true);
                this.server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), BridgeAccess.PORT), 6);
                running = true;
                lastError = null;
                new Thread(this::accept, "taskman-bridge").start();
            } catch (IOException e) {
                lastError = "Cannot open terminal bridge";
                BridgeAccess.enable(this, false);
                stopSelf();
                return START_NOT_STICKY;
            }
        }
        return START_STICKY;
    }

    private void accept() {
        while (!this.closing) {
            try {
                final Socket socket = this.server.accept();
                this.sockets.add(socket);
                try {
                    this.clients.execute(() -> serve(socket));
                } catch (RejectedExecutionException rejected) {
                    this.sockets.remove(socket);
                    socket.close();
                }
            } catch (IOException e) {
                if (!this.closing) {
                    lastError = "Bridge connection error";
                    stopSelf();
                }
                return;
            }
        }
    }

    private void serve(Socket socket) {
        try (Socket client = socket) {
            JSONObject reply;
            try {
                client.setSoTimeout(3000);
                InputStream in = client.getInputStream();
                JSONObject frame = readFrame(in);
                reply = "shell-challenge".equals(frame.optString("op")) ? shell(client, in, frame) : dispatch(frame);
            } catch (Exception e) {
                reply = error("request_failed", e.getMessage() == null ? "Request failed" : e.getMessage());
            }
            writeFrame(client, reply);
        } catch (Exception ignored) {
        } finally {
            this.sockets.remove(socket);
        }
    }

    private static JSONObject readFrame(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        long deadline = SystemClock.elapsedRealtime() + 3000L;
        while (SystemClock.elapsedRealtime() <= deadline) {
            int b = in.read();
            if (b == '\n') {
                return new JSONObject(out.toString("UTF-8"));
            }
            if (b == -1) {
                throw new IOException("incomplete request");
            }
            if (out.size() >= 8192) {
                throw new IOException("request too large");
            }
            out.write(b);
        }
        throw new IOException("request timeout");
    }

    private static void writeFrame(Socket socket, JSONObject json) throws IOException {
        socket.getOutputStream().write((json.toString() + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private JSONObject shell(Socket socket, InputStream in, JSONObject frame) throws Exception {
        String clientNonce = frame.optString("nonce");
        if (!clientNonce.matches("[0-9a-f]{64}")) {
            return error("invalid_nonce", "Invalid shell handshake");
        }
        String shellKey = BridgeAccess.shellKey(this);
        if (shellKey.isEmpty()) {
            return error("shell_disabled", "Pair again with shell access enabled in Task Manager");
        }
        String serverNonce = BridgeAccess.random(32);
        String transcript = clientNonce + serverNonce;
        writeFrame(socket, ok().put("nonce", serverNonce).put("proof", BridgeAccess.sign(shellKey, "server:" + transcript)));
        JSONObject cmdFrame = readFrame(in);
        Object cmdObj = cmdFrame.opt("command");
        if (!(cmdObj instanceof String)) {
            return error("invalid_command", "A shell command is required");
        }
        String commandText = (String) cmdObj;
        if (commandText.trim().isEmpty() || commandText.indexOf('\0') >= 0) {
            return error("invalid_command", "Invalid shell command");
        }
        if (!BridgeAccess.equal(BridgeAccess.sign(shellKey, "shell:" + transcript + commandText), cmdFrame.optString("proof"))) {
            return error("unauthorized", "Invalid shell proof");
        }
        if (!ready()) {
            return error("shizuku_unavailable", "Start Shizuku and allow Task Manager");
        }
        if (!this.command.tryAcquire()) {
            return error("busy", "Another operation is running; try again");
        }
        try {
            if (!BridgeAccess.equal(shellKey, BridgeAccess.shellKey(this))) {
                return error("unauthorized", "Shell access was revoked");
            }
            if (Shizuku.getUid() != 2000) {
                return error("requires_shell_uid", "Start Shizuku using ADB to run as Android shell (UID 2000)");
            }
            Shell.Result res = Shell.execute("/system/bin/sh", "-c", commandText);
            return ok()
                .put("exit_code", res.exitCode)
                .put("stdout", Base64.encodeToString(res.stdout, Base64.NO_WRAP))
                .put("stderr", Base64.encodeToString(res.stderr, Base64.NO_WRAP));
        } finally {
            this.command.release();
        }
    }

    private JSONObject dispatch(JSONObject request) throws Exception {
        String op = request.optString("op", "");
        if ("pair".equals(op)) {
            JSONObject pair = BridgeAccess.pair(this, request.optString("code", ""), request.optBoolean("supports_shell"));
            return pair == null ? error("pairing_denied", "Open Pair terminal in Task Manager; code expires after 2 minutes / 5 attempts") : pair;
        }
        String token = request.optString("token", "");
        if (!BridgeAccess.authorized(this, token)) {
            return error("unauthorized", "Pair this terminal in Task Manager");
        }
        if ("status".equals(op)) {
            return ok()
                .put("shizuku", ready() ? "ready" : "unavailable")
                .put("bridge", "running")
                .put("version", 3)
                .put("shell_access", !BridgeAccess.shellKey(this).isEmpty())
                .put("gaming_active", GamingMode.isActive(this))
                .put("frozen_count", GamingMode.getFrozen(this).size());
        }
        if ("gaming-status".equals(op)) {
            return gamingStatusJson();
        }
        if (!Arrays.asList("processes", "stop", "xos-status", "xos-protect", "gaming-on", "gaming-off", "gaming-freeze", "gaming-unfreeze").contains(op)) {
            return error("unknown_operation", "Allowed: status, processes, stop, xos-status, xos-protect, gaming-status, gaming-on, gaming-off, gaming-freeze, gaming-unfreeze");
        }
        if (!ready()) {
            return error("shizuku_unavailable", "Start Shizuku and allow Task Manager");
        }
        if (!this.command.tryAcquire()) {
            return error("busy", "Another operation is running; try again");
        }
        try {
            if (!BridgeAccess.authorized(this, token)) {
                return error("unauthorized", "Bridge disabled or key revoked");
            }
            switch (op) {
                case "processes":
                    return ok().put("output", Shell.run("ps", "-A", "-o", "UID,PID,RSS,NAME"));
                case "stop":
                    return stopPackages(request);
                case "xos-status":
                    return xosStatus();
                case "xos-protect": {
                    if (!xosStatus().getBoolean("supported")) {
                        return error("unsupported", "XOS memory policy is not available on this device");
                    }
                    Shell.run("dumpsys", "activity", "pm_memAbnormalPolicy#abnormalSwitch", "disable");
                    Shell.run("dumpsys", "activity", "pm_memAbnormalPolicy#appAbnormalSwitch", "disable");
                    Shell.run("settings", "put", "global", "settings_enable_monitor_phantom_procs", "false");
                    JSONObject status = xosStatus();
                    if (!status.getBoolean("protected")) {
                        return error("verification_failed", "XOS changes were attempted but verification failed; run xos-status");
                    }
                    return status;
                }
                case "gaming-on": {
                    GamingMode.setActive(this, true);
                    JSONObject reply = gamingStatusJson();
                    if (request.optBoolean("freeze_preset", false)) {
                        List<String> preset = GamingMode.getPresetSorted(this);
                        GamingMode.Report report = GamingMode.freezePackages(this, preset);
                        reply = gamingStatusJson();
                        reply.put("results", reportToJson(report));
                        if (report.failed > 0) {
                            reply.put("ok", false).put("error", "freeze_failed").put("message", "Some preset apps could not be frozen");
                        }
                    }
                    return reply;
                }
                case "gaming-off": {
                    GamingMode.Report report = GamingMode.turnOffAndRestore(this);
                    JSONObject reply = gamingStatusJson();
                    reply.put("results", reportToJson(report));
                    if (report.failed > 0) {
                        reply.put("ok", false).put("error", "restore_failed").put("message", "Some frozen apps could not be restored");
                    }
                    return reply;
                }
                case "gaming-freeze":
                    return freezePackages(request);
                case "gaming-unfreeze":
                    return unfreezePackages(request);
                default:
                    throw new IllegalArgumentException("unknown operation");
            }
        } finally {
            this.command.release();
        }
    }

    private JSONObject gamingStatusJson() throws JSONException {
        return ok()
            .put("active", GamingMode.isActive(this))
            .put("frozen", new JSONArray(GamingMode.getFrozen(this)))
            .put("preset", new JSONArray(GamingMode.getPresetSorted(this)));
    }

    private static JSONArray reportToJson(GamingMode.Report report) throws JSONException {
        JSONArray arr = new JSONArray();
        for (GamingMode.ItemResult item : report.results) {
            JSONObject obj = new JSONObject()
                .put("package", item.pkg)
                .put("ok", item.ok)
                .put("skipped", item.skipped);
            if (item.error != null) {
                obj.put("error", item.error);
            }
            arr.put(obj);
        }
        return arr;
    }

    private JSONObject freezePackages(JSONObject request) throws Exception {
        List<String> packages = parsePackages(request);
        if (packages == null) {
            return error("invalid_packages", "Choose 1 to 20 packages");
        }
        for (String pkg : packages) {
            StopPolicy.check(this, pkg);
        }
        GamingMode.setActive(this, true);
        GamingMode.Report report = GamingMode.freezePackages(this, packages);
        JSONObject reply = gamingStatusJson().put("results", reportToJson(report));
        if (report.failed > 0) {
            reply.put("ok", false).put("error", "freeze_failed").put("message", "Some apps could not be frozen");
        }
        return reply;
    }

    private JSONObject unfreezePackages(JSONObject request) throws Exception {
        List<String> packages = parsePackages(request);
        if (packages == null) {
            return error("invalid_packages", "Choose 1 to 20 packages");
        }
        GamingMode.Report report = GamingMode.unfreezePackages(this, packages);
        JSONObject reply = gamingStatusJson().put("results", reportToJson(report));
        if (report.failed > 0) {
            reply.put("ok", false).put("error", "restore_failed").put("message", "Some apps could not be restored");
        }
        return reply;
    }

    private static List<String> parsePackages(JSONObject request) throws JSONException {
        JSONArray arr = request.getJSONArray("packages");
        if (arr.length() < 1 || arr.length() > 20) {
            return null;
        }
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (int i = 0; i < arr.length(); i++) {
            set.add(arr.getString(i));
        }
        return Arrays.asList(set.toArray(new String[0]));
    }

    private JSONObject stopPackages(JSONObject request) throws Exception {
        JSONArray arr = request.getJSONArray("packages");
        if (arr.length() < 1 || arr.length() > 20) {
            return error("invalid_packages", "Choose 1 to 20 packages");
        }
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (int i = 0; i < arr.length(); i++) {
            String pkg = arr.getString(i);
            StopPolicy.check(this, pkg);
            unique.add(pkg);
        }
        JSONArray results = new JSONArray();
        boolean allOk = true;
        for (String pkg : unique) {
            JSONObject item = new JSONObject().put("package", pkg);
            try {
                StopPolicy.check(this, pkg);
                Shell.run("am", "force-stop", "--user", "0", pkg);
                item.put("stopped", true);
            } catch (Exception e) {
                item.put("stopped", false).put("error", e.getMessage());
                allOk = false;
            }
            results.put(item);
        }
        JSONObject reply = new JSONObject().put("ok", allOk).put("results", results);
        if (!allOk) {
            reply.put("error", "stop_failed").put("message", "Some apps could not be stopped");
        }
        return reply;
    }

    private JSONObject xosStatus() throws Exception {
        String policy = Shell.run("dumpsys", "activity", "pm_memAbnormalPolicy#memAbnormalPolicyConfig");
        String phantom = Shell.run("settings", "get", "global", "settings_enable_monitor_phantom_procs").trim();
        boolean supported = policy.contains("mAbnormalSwitch:") && policy.contains("mAppAbnormalSwitch:");
        boolean memOff = policy.contains("mAbnormalSwitch: false");
        boolean appMemOff = policy.contains("mAppAbnormalSwitch: false");
        boolean phantomOff = "false".equals(phantom);
        return ok()
            .put("supported", supported)
            .put("memory_high_killer_off", memOff)
            .put("app_memory_high_killer_off", appMemOff)
            .put("phantom_monitor_off", phantomOff)
            .put("protected", supported && memOff && appMemOff && phantomOff);
    }

    private boolean ready() {
        try {
            return Shizuku.pingBinder() && Shizuku.checkSelfPermission() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static JSONObject ok() throws JSONException {
        return new JSONObject().put("ok", true);
    }

    private static JSONObject error(String code, String message) throws JSONException {
        return new JSONObject().put("ok", false).put("error", code).put("message", message);
    }

    @Override
    public void onDestroy() {
        this.closing = true;
        running = false;
        try {
            if (this.server != null) {
                this.server.close();
            }
        } catch (IOException ignored) {
        }
        for (Socket socket : this.sockets) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
        this.clients.shutdownNow();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
