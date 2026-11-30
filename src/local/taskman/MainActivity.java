package local.taskman;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Rational;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import rikka.shizuku.Shizuku;

public class MainActivity extends Activity {
    static final int BG = 0xFF0A1218;
    static final int CARD = 0xFF111C25;
    static final int CARD_SEL = 0xFF173239;
    static final int CARD_GAMING = 0xFF231D15;
    static final int ACCENT = 0xFF4FD8C4;
    static final int TEXT = 0xFFD6E3E8;
    static final int DIM = 0xFF7A8D96;
    static final int RED = 0xFFF07178;
    static final int YELLOW = 0xFFE6C07B;
    static final int ORANGE = 0xFFFFB86C;

    static final Set<String> NEVER = new HashSet<>(Arrays.asList(
        "android",
        "com.android.systemui",
        "com.android.phone",
        "moe.shizuku.privileged.api",
        "com.personal.adb"
    ));
    static final int REQ_SHIZUKU = 7;

    Adapter adapter;
    TextView empty;
    ListView list;
    TextView miniStatus;
    View normalContent;
    TextView selectBtn;
    TextView status;
    TextView stopBtn;
    TextView toggleBtn;

    TextView gamingBadge;
    LinearLayout gamingCard;
    TextView gamingToggleBtn;
    TextView presetBtn;
    LinearLayout gamingDetailsRow;
    TextView gamingSummary;
    TextView frozenBtn;
    TextView freezePresetBtn;

    final ExecutorService worker = Executors.newSingleThreadExecutor();
    final Handler ui = new Handler(Looper.getMainLooper());
    final Map<String, Drawable> icons = new HashMap<>();
    final Set<String> selected = new HashSet<>();
    final List<App> all = new ArrayList<>();
    final List<App> shown = new ArrayList<>();
    boolean showEverything = false;
    boolean busy = false;
    boolean gamingReceiverRegistered = false;
    String note = null;
    final Typeface mono = Typeface.MONOSPACE;

    final Shizuku.OnBinderReceivedListener onBinder = () -> this.ui.post(this::refresh);
    final Shizuku.OnBinderDeadListener onDead = () -> this.ui.post(() -> {
        this.all.clear();
        applyFilter();
        updateStatus();
    });
    final Shizuku.OnRequestPermissionResultListener onPermission = (req, res) -> this.ui.post(this::refresh);
    final BroadcastReceiver gamingReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            updateGamingUi();
            updateButtons();
            if (MainActivity.this.adapter != null) {
                MainActivity.this.adapter.notifyDataSetChanged();
            }
        }
    };

    static final class App {
        String label;
        boolean launchable;
        String pkg;
        int procs;
        long rssKb;
        String tag;
    }

    static final class LaunchableEntry {
        final String pkg;
        final String label;

        LaunchableEntry(String pkg, String label) {
            this.pkg = pkg;
            this.label = label;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().getDecorView().setBackgroundColor(BG);
        this.normalContent = buildUi();
        this.miniStatus = text("Task Manager bridge", 24, ACCENT);
        this.miniStatus.setGravity(Gravity.CENTER);
        this.miniStatus.setBackgroundColor(BG);
        setContentView(this.normalContent);
        Shizuku.addBinderReceivedListenerSticky(this.onBinder);
        Shizuku.addBinderDeadListener(this.onDead);
        Shizuku.addRequestPermissionResultListener(this.onPermission);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!this.gamingReceiverRegistered) {
            IntentFilter filter = new IntentFilter(GamingMode.ACTION_STATE_CHANGED);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(this.gamingReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(this.gamingReceiver, filter);
            }
            this.gamingReceiverRegistered = true;
        }
        if (GamingMode.isActive(this) || !GamingMode.getFrozen(this).isEmpty()) {
            GamingMode.syncService(this);
        }
        if (BridgeAccess.enabled(this)) {
            startForegroundService(new Intent(this, BridgeService.class));
        }
        updateGamingUi();
        updateButtons();
        refresh();
    }

    @Override
    protected void onPause() {
        if (this.gamingReceiverRegistered) {
            unregisterReceiver(this.gamingReceiver);
            this.gamingReceiverRegistered = false;
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        Shizuku.removeBinderReceivedListener(this.onBinder);
        Shizuku.removeBinderDeadListener(this.onDead);
        Shizuku.removeRequestPermissionResultListener(this.onPermission);
        this.worker.shutdownNow();
        super.onDestroy();
    }

    int shizukuState() {
        try {
            if (!Shizuku.pingBinder() || Shizuku.isPreV11()) {
                return 0;
            }
            return Shizuku.checkSelfPermission() == 0 ? 2 : 1;
        } catch (Throwable t) {
            return 0;
        }
    }

    static String sh(String... cmd) throws Exception {
        return Shell.run(cmd);
    }

    void refresh() {
        if (this.busy) {
            return;
        }
        if (shizukuState() != 2) {
            this.all.clear();
            applyFilter();
            updateStatus();
        } else {
            this.busy = true;
            updateStatus();
            this.worker.execute(() -> {
                String error = null;
                List<App> loaded;
                try {
                    loaded = loadRunning();
                } catch (Throwable th) {
                    loaded = new ArrayList<>();
                    error = th.getClass().getSimpleName() + ": " + th.getMessage();
                }
                final List<App> finalLoaded = loaded;
                final String finalError = error;
                this.ui.post(() -> {
                    this.busy = false;
                    this.all.clear();
                    this.all.addAll(finalLoaded);
                    Set<String> present = new HashSet<>();
                    for (App app : finalLoaded) {
                        present.add(app.pkg);
                    }
                    this.selected.retainAll(present);
                    if (finalError != null) {
                        this.note = "error: " + finalError;
                    }
                    applyFilter();
                    updateStatus();
                    updateGamingUi();
                });
            });
        }
    }

    List<App> loadRunning() throws Exception {
        PackageManager pm = getPackageManager();
        String self = getPackageName();
        String home = defaultHome(pm);
        String ime = defaultIme();
        Map<String, App> byPkg = new LinkedHashMap<>();
        String[] lines = sh("ps", "-A", "-o", "UID,RSS,NAME").split("\n");
        for (int i = 1; i < lines.length; i++) {
            String[] cols = lines[i].trim().split("\\s+", 3);
            if (cols.length < 3) {
                continue;
            }
            try {
                int uid = Integer.parseInt(cols[0]);
                long rss = Long.parseLong(cols[1]);
                if (uid >= 10000 && uid < 90000) {
                    String pkg = packageFor(pm, uid, cols[2]);
                    if (pkg != null && !pkg.equals(self) && !NEVER.contains(pkg)) {
                        App app = byPkg.get(pkg);
                        if (app == null) {
                            app = new App();
                            app.pkg = pkg;
                            byPkg.put(pkg, app);
                        }
                        app.rssKb += rss;
                        app.procs++;
                    }
                }
            } catch (NumberFormatException ignored) {
            }
        }
        List<App> result = new ArrayList<>();
        for (App app : byPkg.values()) {
            try {
                ApplicationInfo info = pm.getApplicationInfo(app.pkg, PackageManager.MATCH_DISABLED_COMPONENTS);
                app.label = String.valueOf(info.loadLabel(pm));
                if (!this.icons.containsKey(app.pkg)) {
                    this.icons.put(app.pkg, info.loadIcon(pm));
                }
            } catch (PackageManager.NameNotFoundException e) {
                app.label = app.pkg;
            }
            app.launchable = pm.getLaunchIntentForPackage(app.pkg) != null;
            if (app.pkg.equals(home)) {
                app.tag = "home screen";
            } else if (app.pkg.equals(ime)) {
                app.tag = "keyboard";
            } else if ("com.personal.adb".equals(app.pkg)) {
                app.tag = "adb";
            }
            result.add(app);
        }
        Collections.sort(result, (a, b) -> {
            if ((a.tag == null) != (b.tag == null)) {
                return a.tag == null ? -1 : 1;
            }
            return Long.compare(b.rssKb, a.rssKb);
        });
        return result;
    }

    static String packageFor(PackageManager pm, int uid, String name) {
        String[] pkgs = pm.getPackagesForUid(uid);
        if (pkgs == null || pkgs.length == 0) {
            return null;
        }
        if (pkgs.length == 1) {
            return pkgs[0];
        }
        String base = name.contains(":") ? name.substring(0, name.indexOf(':')) : name;
        for (String p : pkgs) {
            if (p.equals(base)) {
                return p;
            }
        }
        for (String p : pkgs) {
            if (name.startsWith(p)) {
                return p;
            }
        }
        return pkgs[0];
    }

    static String defaultHome(PackageManager pm) {
        ResolveInfo res = pm.resolveActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
        return (res == null || res.activityInfo == null) ? null : res.activityInfo.packageName;
    }

    String defaultIme() {
        String flat = Settings.Secure.getString(getContentResolver(), "default_input_method");
        ComponentName comp = flat == null ? null : ComponentName.unflattenFromString(flat);
        return comp == null ? null : comp.getPackageName();
    }

    String labelFor(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo info = pm.getApplicationInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS);
            return String.valueOf(info.loadLabel(pm));
        } catch (PackageManager.NameNotFoundException e) {
            return pkg;
        }
    }

    void applyFilter() {
        this.shown.clear();
        for (App app : this.all) {
            if (this.showEverything || app.launchable) {
                this.shown.add(app);
            }
        }
        Set<String> selectable = new HashSet<>();
        for (App app : this.shown) {
            if (app.tag == null) {
                selectable.add(app.pkg);
            }
        }
        this.selected.retainAll(selectable);
        if (this.adapter != null) {
            this.adapter.notifyDataSetChanged();
        }
        updateButtons();
    }

    void stopOrFreeze(final List<String> packages) {
        if (packages.isEmpty() || this.busy) {
            return;
        }
        if (GamingMode.isActive(this)) {
            freezeApps(packages);
        } else {
            forceStop(packages);
        }
    }

    void forceStop(final List<String> packages) {
        if (packages.isEmpty() || this.busy) {
            return;
        }
        this.busy = true;
        this.note = null;
        updateStatus();
        this.worker.execute(() -> {
            int failed = 0;
            for (String pkg : packages) {
                try {
                    StopPolicy.check(this, pkg);
                    sh("am", "force-stop", "--user", "0", pkg);
                } catch (Throwable t) {
                    failed++;
                }
            }
            final int finalFailed = failed;
            this.ui.post(() -> {
                this.busy = false;
                this.selected.removeAll(packages);
                int stopped = packages.size() - finalFailed;
                String noun = stopped == 1 ? " app" : " apps";
                String suffix = finalFailed > 0 ? ", " + finalFailed + " failed" : "";
                String msg = "stopped " + stopped + noun + suffix;
                this.note = msg;
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                refresh();
            });
        });
    }

    void freezeApps(final List<String> packages) {
        if (packages.isEmpty() || this.busy) {
            return;
        }
        if (shizukuState() != 2) {
            onStatusTap();
            return;
        }
        requestNotificationsIfNeeded();
        this.busy = true;
        this.note = null;
        updateStatus();
        this.worker.execute(() -> {
            GamingMode.Report report = GamingMode.freezePackages(this, packages);
            this.ui.post(() -> {
                this.busy = false;
                this.selected.removeAll(packages);
                String msg;
                if (report.succeeded == 0 && report.skipped > 0 && report.failed == 0) {
                    msg = report.skipped + " already disabled";
                } else {
                    String noun = report.succeeded == 1 ? " app" : " apps";
                    StringBuilder sb = new StringBuilder("froze ").append(report.succeeded).append(noun);
                    if (report.skipped > 0) {
                        sb.append(", ").append(report.skipped).append(" skipped");
                    }
                    if (report.failed > 0) {
                        sb.append(", ").append(report.failed).append(" failed");
                    }
                    msg = sb.toString();
                }
                this.note = msg;
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                updateGamingUi();
                updateButtons();
                refresh();
            });
        });
    }

    void unfreezeApps(final List<String> packages) {
        if (packages.isEmpty() || this.busy) {
            return;
        }
        if (shizukuState() != 2) {
            onStatusTap();
            return;
        }
        this.busy = true;
        this.note = null;
        updateStatus();
        this.worker.execute(() -> {
            GamingMode.Report report = GamingMode.unfreezePackages(this, packages);
            this.ui.post(() -> {
                this.busy = false;
                String msg = "restored " + report.succeeded + (report.succeeded == 1 ? " app" : " apps")
                    + (report.failed > 0 ? ", " + report.failed + " failed" : "");
                this.note = msg;
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                updateGamingUi();
                updateButtons();
                refresh();
            });
        });
    }

    void turnOffGamingAndRestore() {
        if (this.busy) {
            return;
        }
        List<String> frozen = GamingMode.getFrozen(this);
        if (!frozen.isEmpty() && shizukuState() != 2) {
            Toast.makeText(this, "Start Shizuku & allow Task Manager to restore frozen apps", Toast.LENGTH_LONG).show();
            onStatusTap();
            return;
        }
        if (frozen.isEmpty()) {
            GamingMode.setActive(this, false);
            this.note = "gaming mode OFF";
            Toast.makeText(this, "Gaming Mode OFF", Toast.LENGTH_SHORT).show();
            updateGamingUi();
            updateButtons();
            if (this.adapter != null) {
                this.adapter.notifyDataSetChanged();
            }
            return;
        }
        this.busy = true;
        this.note = null;
        updateStatus();
        this.worker.execute(() -> {
            GamingMode.Report report = GamingMode.turnOffAndRestore(this);
            this.ui.post(() -> {
                this.busy = false;
                String msg;
                if (GamingMode.getFrozen(this).isEmpty() && !GamingMode.isActive(this)) {
                    msg = "gaming OFF · restored " + report.succeeded + (report.succeeded == 1 ? " app" : " apps");
                } else {
                    msg = "restore partial · " + report.succeeded + " ok, " + report.failed + " failed";
                }
                this.note = msg;
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                updateGamingUi();
                updateButtons();
                refresh();
            });
        });
    }

    void requestNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != 0) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 8);
        }
    }

    void onGamingToggleTap() {
        if (this.busy) {
            return;
        }
        boolean active = GamingMode.isActive(this);
        List<String> frozen = GamingMode.getFrozen(this);
        if (active || !frozen.isEmpty()) {
            turnOffGamingAndRestore();
            return;
        }
        if (shizukuState() != 2) {
            onStatusTap();
            return;
        }
        requestNotificationsIfNeeded();
        final List<String> preset = GamingMode.getPresetSorted(this);
        if (preset.isEmpty()) {
            GamingMode.setActive(this, true);
            this.note = "gaming mode ON";
            Toast.makeText(this, "Gaming Mode ON · stopped apps stay frozen until OFF", Toast.LENGTH_SHORT).show();
            updateGamingUi();
            updateButtons();
            if (this.adapter != null) {
                this.adapter.notifyDataSetChanged();
            }
            return;
        }
        List<String> labels = new ArrayList<>();
        for (String pkg : preset) {
            labels.add("• " + labelFor(pkg));
        }
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Enable Gaming Mode")
            .setMessage("Freeze your " + preset.size() + " preset " + (preset.size() == 1 ? "app" : "apps") + " now?\n\n" + TextUtils.join("\n", labels))
            .setPositiveButton("Freeze preset (" + preset.size() + ")", (d, w) -> {
                GamingMode.setActive(this, true);
                updateGamingUi();
                updateButtons();
                if (this.adapter != null) {
                    this.adapter.notifyDataSetChanged();
                }
                freezeApps(preset);
            })
            .setNeutralButton("ON only", (d, w) -> {
                GamingMode.setActive(this, true);
                this.note = "gaming mode ON";
                Toast.makeText(this, "Gaming Mode ON · stopped apps stay frozen until OFF", Toast.LENGTH_SHORT).show();
                updateGamingUi();
                updateButtons();
                if (this.adapter != null) {
                    this.adapter.notifyDataSetChanged();
                }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    List<LaunchableEntry> loadPresetCandidates(Set<String> currentPreset) {
        PackageManager pm = getPackageManager();
        Intent launcherIntent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> resolved = pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_DISABLED_COMPONENTS);
        Map<String, String> byPkg = new LinkedHashMap<>();
        for (ResolveInfo ri : resolved) {
            if (ri.activityInfo == null) {
                continue;
            }
            String pkg = ri.activityInfo.packageName;
            if (!byPkg.containsKey(pkg) && !StopPolicy.isProtected(this, pkg)) {
                byPkg.put(pkg, labelFor(pkg));
            }
        }
        for (String pkg : currentPreset) {
            if (!byPkg.containsKey(pkg) && !StopPolicy.isProtected(this, pkg)) {
                byPkg.put(pkg, labelFor(pkg));
            }
        }
        List<LaunchableEntry> entries = new ArrayList<>();
        for (Map.Entry<String, String> entry : byPkg.entrySet()) {
            entries.add(new LaunchableEntry(entry.getKey(), entry.getValue()));
        }
        Collections.sort(entries, (a, b) -> {
            boolean aChecked = currentPreset.contains(a.pkg);
            boolean bChecked = currentPreset.contains(b.pkg);
            if (aChecked != bChecked) {
                return aChecked ? -1 : 1;
            }
            return a.label.compareToIgnoreCase(b.label);
        });
        return entries;
    }

    void showPresetPicker() {
        final Set<String> currentPreset = GamingMode.getPreset(this);
        final List<LaunchableEntry> entries = loadPresetCandidates(currentPreset);
        if (entries.isEmpty()) {
            Toast.makeText(this, "No eligible apps found", Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] labels = new String[entries.size()];
        final boolean[] checked = new boolean[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            LaunchableEntry entry = entries.get(i);
            labels[i] = entry.label + " (" + entry.pkg + ")";
            checked[i] = currentPreset.contains(entry.pkg);
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Gaming Preset (" + currentPreset.size() + ")")
            .setMultiChoiceItems(labels, checked, (dialog, which, isChecked) -> checked[which] = isChecked)
            .setPositiveButton("Save", (dialog, which) -> {
                Set<String> next = collectChecked(entries, checked);
                GamingMode.setPreset(this, next);
                updateGamingUi();
                Toast.makeText(this, "Saved preset (" + next.size() + ")", Toast.LENGTH_SHORT).show();
            })
            .setNegativeButton("Cancel", null);
        if (GamingMode.isActive(this)) {
            builder.setNeutralButton("Save & freeze", (dialog, which) -> {
                Set<String> next = collectChecked(entries, checked);
                GamingMode.setPreset(this, next);
                updateGamingUi();
                if (!next.isEmpty()) {
                    freezeApps(new ArrayList<>(next));
                }
            });
        }
        builder.show();
    }

    private static Set<String> collectChecked(List<LaunchableEntry> entries, boolean[] checked) {
        Set<String> next = new HashSet<>();
        for (int i = 0; i < entries.size(); i++) {
            if (checked[i]) {
                next.add(entries.get(i).pkg);
            }
        }
        return next;
    }

    void showFrozenDialog() {
        final List<String> frozen = GamingMode.getFrozen(this);
        if (frozen.isEmpty()) {
            Toast.makeText(this, "No frozen apps", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] items = new String[frozen.size()];
        for (int i = 0; i < frozen.size(); i++) {
            String pkg = frozen.get(i);
            items[i] = labelFor(pkg) + "\n" + pkg + "  [tap to unfreeze]";
        }
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Frozen apps (" + frozen.size() + ")")
            .setItems(items, (dialog, which) -> unfreezeApps(Collections.singletonList(frozen.get(which))))
            .setPositiveButton("OFF & restore all", (dialog, which) -> turnOffGamingAndRestore())
            .setNeutralButton("Restore all", (dialog, which) -> unfreezeApps(frozen))
            .setNegativeButton("Close", null)
            .show();
    }

    void confirmStopSelected() {
        if (this.selected.isEmpty()) {
            return;
        }
        final List<String> targets = new ArrayList<>(this.selected);
        List<String> labels = new ArrayList<>();
        for (App app : this.shown) {
            if (this.selected.contains(app.pkg)) {
                labels.add(app.label);
            }
        }
        boolean gaming = GamingMode.isActive(this);
        String verb = gaming ? "Freeze " : "Force stop ";
        String body = gaming
            ? "Frozen apps stay disabled and cannot reopen until Gaming Mode is OFF:\n\n" + TextUtils.join("\n", labels)
            : TextUtils.join("\n", labels);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(verb + targets.size() + (targets.size() == 1 ? " app?" : " apps?"))
            .setMessage(body)
            .setPositiveButton(gaming ? "Freeze" : "Force stop", (dialog, which) -> stopOrFreeze(targets))
            .setNegativeButton("Cancel", null)
            .show();
    }

    void showBridgeWindow() {
        if (!BridgeService.running) {
            showBridge();
            return;
        }
        if (getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
            && enterPictureInPictureMode(new PictureInPictureParams.Builder().setAspectRatio(new Rational(16, 9)).build())) {
            return;
        }
        Toast.makeText(this, "Mini window is unavailable", Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        setContentView(isInPictureInPictureMode ? this.miniStatus : this.normalContent);
    }

    void showBridge() {
        String state = BridgeService.running ? "running" : (BridgeAccess.enabled(this) ? "starting" : "off");
        final CheckBox allowShell = new CheckBox(this);
        allowShell.setText("Allow Android shell (UID 2000) for this pairing");
        String shellState = BridgeAccess.shellKey(this).isEmpty() ? "off" : "on";
        String err = BridgeService.lastError == null ? "" : "\n" + BridgeService.lastError;
        new AlertDialog.Builder(this)
            .setTitle("Terminal bridge")
            .setMessage("Bridge: " + state + ".\nPair your Omalauncher terminal to manage apps through Shizuku.\n\nCommands: status, processes, stop, xos-status, xos-protect, gaming.\nShell access: " + shellState + ".\nAfter reboot, start Shizuku and open Task Manager." + err)
            .setView(allowShell)
            .setPositiveButton("Pair terminal", (dialog, which) -> {
                if (shizukuState() != 2) {
                    onStatusTap();
                    return;
                }
                requestNotificationsIfNeeded();
                BridgeAccess.enable(this, true);
                startForegroundService(new Intent(this, BridgeService.class));
                String code = BridgeAccess.beginPairing(allowShell.isChecked());
                new AlertDialog.Builder(this)
                    .setTitle("Pair terminal")
                    .setMessage("Run: taskman pair\n\nPairing code: " + code + "\n\nValid for 2 minutes and one use. Pairing replaces the previous terminal key.")
                    .setPositiveButton("Done", (d, w) -> BridgeAccess.cancelPairing())
                    .setOnCancelListener(d -> BridgeAccess.cancelPairing())
                    .show();
            })
            .setNegativeButton("Close", null)
            .setNeutralButton("Disable & revoke", (dialog, which) -> {
                BridgeAccess.enable(this, false);
                BridgeAccess.revoke(this);
                stopService(new Intent(this, BridgeService.class));
                Toast.makeText(this, "Bridge disabled; terminal key revoked", Toast.LENGTH_SHORT).show();
            })
            .show();
    }

    void onStatusTap() {
        int state = shizukuState();
        if (state == 1) {
            Shizuku.requestPermission(REQ_SHIZUKU);
        } else if (state == 0) {
            Intent launch = getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
            if (launch != null) {
                startActivity(launch);
            } else {
                Toast.makeText(this, "Shizuku isn't installed", Toast.LENGTH_SHORT).show();
            }
        } else {
            refresh();
        }
    }

    View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        final int pad = dp(14);
        root.setPadding(pad, pad, pad, pad);
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets sys = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(sys.left + pad, sys.top + pad, sys.right + pad, sys.bottom + pad);
                return WindowInsets.CONSUMED;
            });
        } else {
            root.setFitsSystemWindows(true);
        }

        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleView = text("task manager", 22, ACCENT);
        headerRow.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        this.gamingBadge = text("[ GAMING ON ]", 12, ORANGE);
        this.gamingBadge.setPadding(dp(8), dp(4), dp(8), dp(4));
        this.gamingBadge.setBackground(rounded(CARD_GAMING, ORANGE));
        this.gamingBadge.setVisibility(View.GONE);
        headerRow.addView(this.gamingBadge);
        root.addView(headerRow);

        this.status = text("", 13, DIM);
        this.status.setPadding(0, dp(4), 0, dp(8));
        this.status.setOnClickListener(v -> onStatusTap());
        root.addView(this.status);

        this.gamingCard = new LinearLayout(this);
        this.gamingCard.setOrientation(LinearLayout.VERTICAL);
        this.gamingCard.setPadding(dp(10), dp(8), dp(10), dp(8));
        this.gamingCard.setBackground(rounded(CARD, CARD));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(8);

        LinearLayout gamingTop = new LinearLayout(this);
        gamingTop.setOrientation(LinearLayout.HORIZONTAL);
        gamingTop.setGravity(Gravity.CENTER_VERTICAL);
        this.gamingToggleBtn = text("[ gaming: OFF ]", 13, ACCENT);
        this.gamingToggleBtn.setPadding(0, dp(4), dp(10), dp(4));
        this.gamingToggleBtn.setOnClickListener(v -> onGamingToggleTap());
        gamingTop.addView(this.gamingToggleBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        this.presetBtn = text("[ preset (0) ]", 13, ACCENT);
        this.presetBtn.setPadding(dp(8), dp(4), 0, dp(4));
        this.presetBtn.setOnClickListener(v -> showPresetPicker());
        gamingTop.addView(this.presetBtn);
        this.gamingCard.addView(gamingTop);

        this.gamingDetailsRow = new LinearLayout(this);
        this.gamingDetailsRow.setOrientation(LinearLayout.HORIZONTAL);
        this.gamingDetailsRow.setGravity(Gravity.CENTER_VERTICAL);
        this.gamingDetailsRow.setPadding(0, dp(4), 0, 0);

        this.gamingSummary = text("", 11, DIM);
        this.gamingSummary.setSingleLine(true);
        this.gamingSummary.setEllipsize(TextUtils.TruncateAt.END);
        this.gamingDetailsRow.addView(this.gamingSummary, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        this.freezePresetBtn = text("[ freeze preset ]", 12, ORANGE);
        this.freezePresetBtn.setPadding(dp(8), dp(4), 0, dp(4));
        this.freezePresetBtn.setOnClickListener(v -> {
            List<String> preset = GamingMode.getPresetSorted(this);
            List<String> toFreeze = new ArrayList<>();
            Set<String> already = new HashSet<>(GamingMode.getFrozen(this));
            for (String p : preset) {
                if (!already.contains(p)) {
                    toFreeze.add(p);
                }
            }
            if (toFreeze.isEmpty()) {
                Toast.makeText(this, "Preset apps already frozen", Toast.LENGTH_SHORT).show();
            } else {
                freezeApps(toFreeze);
            }
        });
        this.gamingDetailsRow.addView(this.freezePresetBtn);

        this.frozenBtn = text("[ frozen (0) ]", 12, ORANGE);
        this.frozenBtn.setPadding(dp(8), dp(4), 0, dp(4));
        this.frozenBtn.setOnClickListener(v -> showFrozenDialog());
        this.gamingDetailsRow.addView(this.frozenBtn);

        this.gamingCard.addView(this.gamingDetailsRow);
        root.addView(this.gamingCard, cardLp);

        LinearLayout bridgeRow = new LinearLayout(this);
        TextView bridgeBtn = button("[ terminal bridge ]", ACCENT);
        bridgeBtn.setOnClickListener(v -> showBridge());
        bridgeRow.addView(bridgeBtn);
        TextView miniBtn = button("[ mini window ]", ACCENT);
        miniBtn.setOnClickListener(v -> showBridgeWindow());
        bridgeRow.addView(miniBtn);
        root.addView(bridgeRow);

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView refreshBtn = button("[ refresh ]", ACCENT);
        refreshBtn.setOnClickListener(v -> {
            this.note = null;
            refresh();
        });
        this.selectBtn = button("[ select all ]", ACCENT);
        this.selectBtn.setOnClickListener(v -> toggleSelectAll());
        this.toggleBtn = button("", ACCENT);
        this.toggleBtn.setOnClickListener(v -> {
            this.showEverything = !this.showEverything;
            applyFilter();
            updateStatus();
        });
        actionRow.addView(refreshBtn);
        actionRow.addView(this.selectBtn);
        actionRow.addView(this.toggleBtn);
        root.addView(actionRow);

        this.list = new ListView(this);
        this.list.setDivider(null);
        this.list.setDividerHeight(dp(6));
        this.list.setSelector(new GradientDrawable());
        this.list.setCacheColorHint(0);
        this.list.setPadding(0, dp(8), 0, dp(8));
        this.list.setClipToPadding(false);
        this.adapter = new Adapter();
        this.list.setAdapter(this.adapter);
        this.list.setOnItemClickListener((parent, view, pos, id) -> {
            App app = this.shown.get(pos);
            if (app.tag != null) {
                return;
            }
            if (!this.selected.remove(app.pkg)) {
                this.selected.add(app.pkg);
            }
            this.adapter.notifyDataSetChanged();
            updateButtons();
        });

        this.empty = text("", 14, DIM);
        this.empty.setGravity(Gravity.CENTER);
        this.empty.setPadding(dp(16), dp(40), dp(16), dp(40));
        root.addView(this.empty, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));
        this.list.setEmptyView(this.empty);
        root.addView(this.list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        this.stopBtn = text("", 16, RED);
        this.stopBtn.setGravity(Gravity.CENTER);
        this.stopBtn.setPadding(dp(12), dp(14), dp(12), dp(14));
        this.stopBtn.setOnClickListener(v -> confirmStopSelected());
        LinearLayout.LayoutParams stopLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stopLp.topMargin = dp(8);
        root.addView(this.stopBtn, stopLp);

        updateGamingUi();
        updateButtons();
        updateStatus();
        return root;
    }

    void updateGamingUi() {
        if (this.gamingCard == null) {
            return;
        }
        boolean active = GamingMode.isActive(this);
        List<String> frozen = GamingMode.getFrozen(this);
        Set<String> preset = GamingMode.getPreset(this);

        this.presetBtn.setText("[ preset (" + preset.size() + ") ]");
        if (active) {
            this.gamingBadge.setText("[ GAMING ON ]");
            this.gamingBadge.setVisibility(View.VISIBLE);
            this.gamingCard.setBackground(rounded(CARD_GAMING, ORANGE));
            this.gamingToggleBtn.setText("[ gaming: ON · tap to restore ]");
            this.gamingToggleBtn.setTextColor(ORANGE);
        } else if (!frozen.isEmpty()) {
            this.gamingBadge.setText("[ RESTORE PENDING ]");
            this.gamingBadge.setVisibility(View.VISIBLE);
            this.gamingCard.setBackground(rounded(CARD_GAMING, YELLOW));
            this.gamingToggleBtn.setText("[ restore (" + frozen.size() + ") & OFF ]");
            this.gamingToggleBtn.setTextColor(YELLOW);
        } else {
            this.gamingBadge.setVisibility(View.GONE);
            this.gamingCard.setBackground(rounded(CARD, CARD));
            this.gamingToggleBtn.setText("[ gaming: OFF ]");
            this.gamingToggleBtn.setTextColor(ACCENT);
        }

        if (active || !frozen.isEmpty()) {
            this.gamingDetailsRow.setVisibility(View.VISIBLE);
            if (frozen.isEmpty()) {
                this.gamingSummary.setText("stopped apps stay frozen until OFF");
                this.frozenBtn.setVisibility(View.GONE);
            } else {
                List<String> names = new ArrayList<>();
                int maxNames = Math.min(3, frozen.size());
                for (int i = 0; i < maxNames; i++) {
                    names.add(labelFor(frozen.get(i)));
                }
                String extra = frozen.size() > 3 ? " +" + (frozen.size() - 3) : "";
                this.gamingSummary.setText("frozen: " + TextUtils.join(", ", names) + extra);
                this.frozenBtn.setText("[ frozen (" + frozen.size() + ") ]");
                this.frozenBtn.setVisibility(View.VISIBLE);
            }
            boolean hasUnfrozenPreset = false;
            if (active && !preset.isEmpty()) {
                Set<String> frozenSet = new HashSet<>(frozen);
                for (String p : preset) {
                    if (!frozenSet.contains(p)) {
                        hasUnfrozenPreset = true;
                        break;
                    }
                }
            }
            this.freezePresetBtn.setVisibility(hasUnfrozenPreset ? View.VISIBLE : View.GONE);
        } else {
            this.gamingDetailsRow.setVisibility(View.GONE);
        }
    }

    void toggleSelectAll() {
        List<String> selectable = new ArrayList<>();
        for (App app : this.shown) {
            if (app.tag == null) {
                selectable.add(app.pkg);
            }
        }
        if (this.selected.containsAll(selectable)) {
            this.selected.clear();
        } else {
            this.selected.addAll(selectable);
        }
        this.adapter.notifyDataSetChanged();
        updateButtons();
    }

    void updateButtons() {
        if (this.stopBtn == null) {
            return;
        }
        boolean gaming = GamingMode.isActive(this);
        int activeColor = gaming ? ORANGE : RED;
        int count = this.selected.size();
        if (count == 0) {
            this.stopBtn.setText(gaming ? "[ tick apps to freeze ]" : "[ tick apps to force stop ]");
        } else {
            this.stopBtn.setText((gaming ? "[ freeze selected (" : "[ force stop selected (") + count + ") ]");
        }
        this.stopBtn.setTextColor(count == 0 ? DIM : activeColor);
        this.stopBtn.setBackground(rounded(CARD, count == 0 ? CARD : activeColor));
        this.stopBtn.setEnabled(count > 0);

        int totalSelectable = 0;
        for (App app : this.shown) {
            if (app.tag == null) {
                totalSelectable++;
            }
        }
        this.selectBtn.setText((totalSelectable > 0 && count == totalSelectable) ? "[ select none ]" : "[ select all ]");
        this.toggleBtn.setText(this.showEverything ? "[ show: all ]" : "[ show: apps ]");
    }

    void updateStatus() {
        if (this.status == null) {
            return;
        }
        int s = shizukuState();
        if (s == 0) {
            this.status.setTextColor(YELLOW);
            this.empty.setText("needs Shizuku to see, stop and freeze apps");
            this.status.setText("shizuku: not running · tap to open Shizuku");
        } else if (s == 1) {
            this.status.setTextColor(YELLOW);
            this.empty.setText("allow Task Manager in Shizuku's dialog");
            this.status.setText("shizuku: tap here to allow this app");
        } else if (this.busy) {
            this.status.setTextColor(DIM);
            this.status.setText("working…");
        } else {
            long totalKb = 0;
            for (App app : this.shown) {
                totalKb += app.rssKb;
            }
            int size = this.shown.size();
            String noun = size == 1 ? " app running · " : " apps running · ";
            String suffix = this.note != null ? " · " + this.note : "";
            this.status.setText(size + noun + mb(totalKb) + suffix);
            this.status.setTextColor(DIM);
            this.empty.setText(this.showEverything ? "nothing running" : "no apps running · [ show: all ] lists background services too");
        }
    }

    final class Adapter extends BaseAdapter {
        @Override
        public int getCount() {
            return MainActivity.this.shown.size();
        }

        @Override
        public Object getItem(int position) {
            return MainActivity.this.shown.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Row row = convertView == null ? new Row() : (Row) convertView.getTag();
            final App app = MainActivity.this.shown.get(position);
            boolean protectedRow = app.tag != null;
            boolean isSelected = MainActivity.this.selected.contains(app.pkg);
            boolean gaming = GamingMode.isActive(MainActivity.this);

            row.box.setChecked(isSelected);
            row.box.setEnabled(!protectedRow);
            row.icon.setImageDrawable(MainActivity.this.icons.get(app.pkg));
            row.label.setText(app.label);
            if (protectedRow) {
                row.sub.setText(app.tag + " · protected");
            } else {
                String procsText = app.procs > 1 ? " · " + app.procs + " procs" : "";
                row.sub.setText(app.pkg + procsText);
            }
            row.mem.setText(mb(app.rssKb));
            row.stop.setVisibility(protectedRow ? View.GONE : View.VISIBLE);
            row.stop.setText(gaming ? "[ freeze ]" : "[ stop ]");
            row.stop.setTextColor(gaming ? ORANGE : RED);
            row.stop.setOnClickListener(v -> stopOrFreeze(Collections.singletonList(app.pkg)));
            row.view.setAlpha(protectedRow ? 0.5f : 1.0f);
            if (isSelected) {
                row.view.setBackground(rounded(CARD_SEL, ACCENT));
            } else {
                row.view.setBackground(rounded(CARD, CARD));
            }
            return row.view;
        }
    }

    final class Row {
        final CheckBox box;
        final ImageView icon;
        final TextView label;
        final TextView mem;
        final TextView stop;
        final TextView sub;
        final LinearLayout view;

        Row() {
            this.view = new LinearLayout(MainActivity.this);
            this.box = new CheckBox(MainActivity.this);
            this.icon = new ImageView(MainActivity.this);
            this.label = text("", 15, TEXT);
            this.sub = text("", 11, DIM);
            this.mem = text("", 13, YELLOW);
            this.stop = text("[ stop ]", 13, RED);

            this.view.setOrientation(LinearLayout.HORIZONTAL);
            this.view.setGravity(Gravity.CENTER_VERTICAL);
            this.view.setPadding(dp(6), dp(10), dp(12), dp(10));

            this.box.setButtonTintList(ColorStateList.valueOf(ACCENT));
            this.box.setClickable(false);
            this.box.setFocusable(false);
            this.view.addView(this.box);

            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(40), dp(40));
            iconLp.rightMargin = dp(10);
            this.view.addView(this.icon, iconLp);

            LinearLayout mid = new LinearLayout(MainActivity.this);
            mid.setOrientation(LinearLayout.VERTICAL);
            this.label.setSingleLine(true);
            this.label.setEllipsize(TextUtils.TruncateAt.END);
            this.sub.setSingleLine(true);
            this.sub.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            mid.addView(this.label);
            mid.addView(this.sub);
            this.view.addView(mid, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

            LinearLayout right = new LinearLayout(MainActivity.this);
            right.setOrientation(LinearLayout.VERTICAL);
            right.setGravity(Gravity.END);
            this.mem.setGravity(Gravity.END);
            this.stop.setGravity(Gravity.END);
            this.stop.setPadding(dp(8), dp(6), 0, dp(2));
            right.addView(this.mem);
            right.addView(this.stop);
            LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rightLp.leftMargin = dp(8);
            this.view.addView(right, rightLp);

            this.view.setTag(this);
        }
    }

    TextView text(String content, int sp, int color) {
        TextView tv = new TextView(this);
        tv.setText(content);
        tv.setTextSize(2, sp);
        tv.setTextColor(color);
        tv.setTypeface(this.mono);
        return tv;
    }

    TextView button(String content, int color) {
        TextView tv = text(content, 14, color);
        tv.setPadding(0, dp(6), dp(14), dp(6));
        return tv;
    }

    GradientDrawable rounded(int fillColor, int strokeColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(12));
        gd.setStroke(dp(1), strokeColor);
        return gd;
    }

    int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    static String mb(long kb) {
        if (kb >= 1048576) {
            return String.format(Locale.US, "%.1f GB", kb / 1048576.0d);
        }
        return (kb / 1024) + " MB";
    }
}
