package local.taskman;

import android.app.Activity;
import android.app.ActivityManager;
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
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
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
    static final Set<String> NEVER = new HashSet<>(Arrays.asList(
        "android",
        "com.android.systemui",
        "com.android.phone",
        "moe.shizuku.privileged.api",
        "com.personal.adb"
    ));
    static final int REQ_SHIZUKU = 7;

    Adapter adapter;
    ListView list;
    TextView miniStatus;
    View normalContent;
    TextView headerSub;
    TextView bridgeBtn;
    TextView refreshBtn;

    LinearLayout gamingDeck;
    TextView gamingStatusBadge;
    TextView gamingSubtitle;
    UiKit.GamingSwitch gamingSwitch;
    TextView ramReadout;
    UiKit.RamMeter ramMeter;
    TextView presetBtn;
    TextView freezePresetBtn;
    TextView frozenBtn;

    TextView appsTabBtn;
    TextView allTabBtn;
    TextView selectBtn;

    LinearLayout loadingView;
    LinearLayout stateCard;
    TextView stateTitle;
    TextView stateDesc;
    TextView stateActionBtn;

    TextView stopBtn;

    final ExecutorService worker = Executors.newSingleThreadExecutor();
    final Handler ui = new Handler(Looper.getMainLooper());
    final Map<String, Drawable> icons = new HashMap<>();
    final Set<String> selected = new HashSet<>();
    final List<App> all = new ArrayList<>();
    final List<App> shown = new ArrayList<>();
    boolean showEverything = false;
    boolean busy = false;
    boolean gamingReceiverRegistered = false;
    String lastLoadError = null;
    String note = null;

    final Shizuku.OnBinderReceivedListener onBinder = () -> this.ui.post(this::refresh);
    final Shizuku.OnBinderDeadListener onDead = () -> this.ui.post(() -> {
        this.all.clear();
        applyFilter();
        updateAllUi();
    });
    final Shizuku.OnRequestPermissionResultListener onPermission = (req, res) -> this.ui.post(this::refresh);
    final BroadcastReceiver gamingReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            updateGamingDeck();
            updateFilterAndBottom();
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
        getWindow().getDecorView().setBackgroundColor(UiKit.BG);
        this.normalContent = buildUi();
        this.miniStatus = UiKit.label(this, "Task Manager bridge", 20, UiKit.AMBER, UiKit.SANS_BOLD);
        this.miniStatus.setGravity(Gravity.CENTER);
        this.miniStatus.setBackgroundColor(UiKit.BG);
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
        updateAllUi();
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
        updateMemoryTelemetry();
        if (this.busy) {
            return;
        }
        if (shizukuState() != 2) {
            this.lastLoadError = null;
            this.all.clear();
            applyFilter();
            updateAllUi();
        } else {
            this.busy = true;
            this.lastLoadError = null;
            updateContentState();
            updateHeaderStatus();
            this.worker.execute(() -> {
                String error = null;
                List<App> loaded;
                try {
                    loaded = loadRunning();
                } catch (Throwable th) {
                    loaded = new ArrayList<>();
                    error = th.getMessage() != null ? th.getMessage() : th.getClass().getSimpleName();
                }
                final List<App> finalLoaded = loaded;
                final String finalError = error;
                this.ui.post(() -> {
                    this.busy = false;
                    this.lastLoadError = finalError;
                    this.all.clear();
                    this.all.addAll(finalLoaded);
                    Set<String> present = new HashSet<>();
                    for (App app : finalLoaded) {
                        present.add(app.pkg);
                    }
                    this.selected.retainAll(present);
                    applyFilter();
                    updateAllUi();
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
                app.tag = "Home screen";
            } else if (app.pkg.equals(ime)) {
                app.tag = "Keyboard";
            } else if ("com.personal.adb".equals(app.pkg)) {
                app.tag = "Local ADB";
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
        updateHeaderStatus();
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
                String msg = "Stopped " + stopped + noun + suffix;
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
        updateHeaderStatus();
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
                    StringBuilder sb = new StringBuilder("Froze ").append(report.succeeded).append(noun);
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
                updateGamingDeck();
                updateFilterAndBottom();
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
        updateHeaderStatus();
        this.worker.execute(() -> {
            GamingMode.Report report = GamingMode.unfreezePackages(this, packages);
            this.ui.post(() -> {
                this.busy = false;
                String msg = "Restored " + report.succeeded + (report.succeeded == 1 ? " app" : " apps")
                    + (report.failed > 0 ? ", " + report.failed + " failed" : "");
                this.note = msg;
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                updateGamingDeck();
                updateFilterAndBottom();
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
            this.note = "Gaming Mode OFF";
            Toast.makeText(this, "Gaming Mode OFF", Toast.LENGTH_SHORT).show();
            updateAllUi();
            return;
        }
        this.busy = true;
        this.note = null;
        updateHeaderStatus();
        this.worker.execute(() -> {
            GamingMode.Report report = GamingMode.turnOffAndRestore(this);
            this.ui.post(() -> {
                this.busy = false;
                String msg;
                if (GamingMode.getFrozen(this).isEmpty() && !GamingMode.isActive(this)) {
                    msg = "Gaming OFF · restored " + report.succeeded + (report.succeeded == 1 ? " app" : " apps");
                } else {
                    msg = "Restore partial · " + report.succeeded + " ok, " + report.failed + " failed";
                }
                this.note = msg;
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                updateAllUi();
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
            this.note = "Gaming Mode ON";
            Toast.makeText(this, "Gaming Mode ON · stopped apps stay frozen until OFF", Toast.LENGTH_SHORT).show();
            updateAllUi();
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
                updateAllUi();
                freezeApps(preset);
            })
            .setNeutralButton("ON only", (d, w) -> {
                GamingMode.setActive(this, true);
                this.note = "Gaming Mode ON";
                Toast.makeText(this, "Gaming Mode ON · stopped apps stay frozen until OFF", Toast.LENGTH_SHORT).show();
                updateAllUi();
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
                updateGamingDeck();
                Toast.makeText(this, "Saved preset (" + next.size() + ")", Toast.LENGTH_SHORT).show();
            })
            .setNegativeButton("Cancel", null);
        if (GamingMode.isActive(this)) {
            builder.setNeutralButton("Save & freeze", (dialog, which) -> {
                Set<String> next = collectChecked(entries, checked);
                GamingMode.setPreset(this, next);
                updateGamingDeck();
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
            items[i] = labelFor(pkg) + "\n" + pkg + "  (tap to unfreeze)";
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
        AlertDialog.Builder builder = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Terminal bridge")
            .setMessage("Bridge: " + state + " (127.0.0.1:38765).\nPair your Omalauncher terminal to manage apps through Shizuku.\n\nCommands: status, processes, stop, xos-status, xos-protect, gaming.\nShell access: " + shellState + ".\nAfter reboot, start Shizuku and open Task Manager." + err)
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
                new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Pair terminal")
                    .setMessage("Run: taskman pair\n\nPairing code: " + code + "\n\nValid for 2 minutes and one use. Pairing replaces the previous terminal key.")
                    .setPositiveButton("Done", (d, w) -> BridgeAccess.cancelPairing())
                    .setOnCancelListener(d -> BridgeAccess.cancelPairing())
                    .show();
            })
            .setNegativeButton(BridgeService.running ? "Mini window" : "Close", (dialog, which) -> {
                if (BridgeService.running) {
                    showBridgeWindow();
                }
            })
            .setNeutralButton("Disable & revoke", (dialog, which) -> {
                BridgeAccess.enable(this, false);
                BridgeAccess.revoke(this);
                stopService(new Intent(this, BridgeService.class));
                Toast.makeText(this, "Bridge disabled; terminal key revoked", Toast.LENGTH_SHORT).show();
            });
        builder.show();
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
        root.setBackgroundColor(UiKit.BG);
        final int pad = UiKit.dp(this, 14);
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

        // 1. Header row
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headerLp.bottomMargin = UiKit.dp(this, 12);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView titleView = UiKit.label(this, "Task Manager", 20, UiKit.TEXT_PRIMARY, UiKit.SANS_BOLD);
        this.headerSub = UiKit.label(this, "", 12, UiKit.TEXT_SECONDARY, UiKit.SANS);
        this.headerSub.setSingleLine(true);
        this.headerSub.setEllipsize(TextUtils.TruncateAt.END);
        this.headerSub.setPadding(0, UiKit.dp(this, 2), 0, 0);
        this.headerSub.setOnClickListener(v -> onStatusTap());
        titleCol.addView(titleView);
        titleCol.addView(this.headerSub);
        headerRow.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        this.bridgeBtn = UiKit.keycapButton(this, "Bridge", 13, UiKit.TEXT_PRIMARY, UiKit.SURFACE, UiKit.BORDER_CONTROL, UiKit.SURFACE_PRESSED, 8);
        this.bridgeBtn.setContentDescription("Open Terminal Bridge settings");
        this.bridgeBtn.setOnClickListener(v -> showBridge());
        LinearLayout.LayoutParams bridgeLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bridgeLp.rightMargin = UiKit.dp(this, 8);
        headerRow.addView(this.bridgeBtn, bridgeLp);

        this.refreshBtn = UiKit.keycapButton(this, "Refresh", 13, UiKit.TEXT_PRIMARY, UiKit.SURFACE, UiKit.BORDER_CONTROL, UiKit.SURFACE_PRESSED, 8);
        this.refreshBtn.setContentDescription("Refresh running processes");
        this.refreshBtn.setOnClickListener(v -> {
            this.note = null;
            refresh();
        });
        headerRow.addView(this.refreshBtn);
        root.addView(headerRow, headerLp);

        // 2. Gaming Mode Instrument Deck (focal point)
        this.gamingDeck = new LinearLayout(this);
        this.gamingDeck.setOrientation(LinearLayout.VERTICAL);
        this.gamingDeck.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 12), UiKit.dp(this, 14), UiKit.dp(this, 12));
        this.gamingDeck.setBackground(UiKit.roundRect(this, UiKit.SURFACE, UiKit.BORDER_SUBTLE, 1, 14));
        LinearLayout.LayoutParams deckLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        deckLp.bottomMargin = UiKit.dp(this, 12);

        LinearLayout switchRow = new LinearLayout(this);
        switchRow.setOrientation(LinearLayout.HORIZONTAL);
        switchRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout gamingTextCol = new LinearLayout(this);
        gamingTextCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout gamingTitleRow = new LinearLayout(this);
        gamingTitleRow.setOrientation(LinearLayout.HORIZONTAL);
        gamingTitleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView gamingTitle = UiKit.label(this, "Gaming Mode", 15, UiKit.TEXT_PRIMARY, UiKit.SANS_BOLD);
        LinearLayout.LayoutParams gtLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gtLp.rightMargin = UiKit.dp(this, 8);
        gamingTitleRow.addView(gamingTitle, gtLp);

        this.gamingStatusBadge = UiKit.label(this, "OFF", 11, UiKit.TEXT_SECONDARY, UiKit.MONO_BOLD);
        this.gamingStatusBadge.setPadding(UiKit.dp(this, 7), UiKit.dp(this, 2), UiKit.dp(this, 7), UiKit.dp(this, 2));
        this.gamingStatusBadge.setBackground(UiKit.roundRect(this, UiKit.SURFACE_RAISED, UiKit.BORDER_SUBTLE, 1, 6));
        gamingTitleRow.addView(this.gamingStatusBadge);
        gamingTextCol.addView(gamingTitleRow);

        this.gamingSubtitle = UiKit.label(this, "Stopped apps stay frozen until OFF", 12, UiKit.TEXT_SECONDARY, UiKit.SANS);
        this.gamingSubtitle.setPadding(0, UiKit.dp(this, 3), UiKit.dp(this, 8), 0);
        gamingTextCol.addView(this.gamingSubtitle);
        switchRow.addView(gamingTextCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        this.gamingSwitch = new UiKit.GamingSwitch(this);
        this.gamingSwitch.setOnClickListener(v -> onGamingToggleTap());
        switchRow.addView(this.gamingSwitch);
        this.gamingDeck.addView(switchRow);

        // Real Hardware RAM Telemetry
        LinearLayout ramLabelRow = new LinearLayout(this);
        ramLabelRow.setOrientation(LinearLayout.HORIZONTAL);
        ramLabelRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams ramLabelLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ramLabelLp.topMargin = UiKit.dp(this, 10);
        ramLabelLp.bottomMargin = UiKit.dp(this, 5);
        TextView ramTitle = UiKit.label(this, "DEVICE MEMORY", 11, UiKit.TEXT_SECONDARY, UiKit.SANS_BOLD);
        ramLabelRow.addView(ramTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        this.ramReadout = UiKit.label(this, "...", 12, UiKit.TEXT_PRIMARY, UiKit.MONO_BOLD);
        ramLabelRow.addView(this.ramReadout);
        this.gamingDeck.addView(ramLabelRow, ramLabelLp);

        this.ramMeter = new UiKit.RamMeter(this);
        LinearLayout.LayoutParams meterLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 6));
        meterLp.bottomMargin = UiKit.dp(this, 10);
        this.gamingDeck.addView(this.ramMeter, meterLp);

        // Deck action buttons
        LinearLayout deckActions = new LinearLayout(this);
        deckActions.setOrientation(LinearLayout.HORIZONTAL);
        this.presetBtn = UiKit.keycapButton(this, "Preset (0)", 13, UiKit.TEXT_PRIMARY, UiKit.SURFACE_RAISED, UiKit.BORDER_CONTROL, UiKit.SURFACE_PRESSED, 8);
        this.presetBtn.setContentDescription("Configure Gaming Preset apps");
        this.presetBtn.setOnClickListener(v -> showPresetPicker());
        LinearLayout.LayoutParams presetLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        presetLp.rightMargin = UiKit.dp(this, 8);
        deckActions.addView(this.presetBtn, presetLp);

        this.freezePresetBtn = UiKit.keycapButton(this, "Freeze preset", 13, UiKit.AMBER, UiKit.SURFACE_GAMING, UiKit.AMBER, UiKit.SURFACE_GAMING_PRESSED, 8);
        this.freezePresetBtn.setContentDescription("Freeze saved preset apps now");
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
        LinearLayout.LayoutParams fpLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fpLp.rightMargin = UiKit.dp(this, 8);
        deckActions.addView(this.freezePresetBtn, fpLp);

        this.frozenBtn = UiKit.keycapButton(this, "Frozen (0)", 13, UiKit.AMBER, UiKit.SURFACE_GAMING, UiKit.AMBER, UiKit.SURFACE_GAMING_PRESSED, 8);
        this.frozenBtn.setContentDescription("Inspect or unfreeze frozen apps");
        this.frozenBtn.setOnClickListener(v -> showFrozenDialog());
        deckActions.addView(this.frozenBtn);

        this.gamingDeck.addView(deckActions);
        root.addView(this.gamingDeck, deckLp);

        // 3. Process Filter & Select Row
        LinearLayout filterRow = new LinearLayout(this);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams filterLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        filterLp.bottomMargin = UiKit.dp(this, 10);

        LinearLayout segGroup = new LinearLayout(this);
        segGroup.setOrientation(LinearLayout.HORIZONTAL);
        segGroup.setPadding(UiKit.dp(this, 3), UiKit.dp(this, 3), UiKit.dp(this, 3), UiKit.dp(this, 3));
        segGroup.setBackground(UiKit.roundRect(this, UiKit.SURFACE, UiKit.BORDER_SUBTLE, 1, 10));

        this.appsTabBtn = UiKit.keycapButton(this, "Apps (0)", 13, UiKit.TEXT_PRIMARY, UiKit.SURFACE_RAISED, UiKit.BORDER_CONTROL, UiKit.SURFACE_PRESSED, 8);
        this.appsTabBtn.setContentDescription("Show launchable apps only");
        this.appsTabBtn.setOnClickListener(v -> {
            if (this.showEverything) {
                this.showEverything = false;
                applyFilter();
                updateFilterAndBottom();
                updateContentState();
            }
        });
        LinearLayout.LayoutParams tabLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tabLp.rightMargin = UiKit.dp(this, 4);
        segGroup.addView(this.appsTabBtn, tabLp);

        this.allTabBtn = UiKit.keycapButton(this, "All (0)", 13, UiKit.TEXT_SECONDARY, UiKit.SURFACE, UiKit.SURFACE, UiKit.SURFACE_PRESSED, 8);
        this.allTabBtn.setContentDescription("Show all user and background processes");
        this.allTabBtn.setOnClickListener(v -> {
            if (!this.showEverything) {
                this.showEverything = true;
                applyFilter();
                updateFilterAndBottom();
                updateContentState();
            }
        });
        segGroup.addView(this.allTabBtn);

        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        segLp.rightMargin = UiKit.dp(this, 8);
        filterRow.addView(segGroup, segLp);

        this.selectBtn = UiKit.keycapButton(this, "Select all", 13, UiKit.TEXT_PRIMARY, UiKit.SURFACE, UiKit.BORDER_CONTROL, UiKit.SURFACE_PRESSED, 8);
        this.selectBtn.setContentDescription("Select or clear all visible apps");
        this.selectBtn.setOnClickListener(v -> toggleSelectAll());
        filterRow.addView(this.selectBtn);
        root.addView(filterRow, filterLp);

        // 4. Main Content Area (List + explicit Loading / Empty / Error states)
        FrameLayout contentHost = new FrameLayout(this);

        this.list = new ListView(this);
        this.list.setDivider(null);
        this.list.setDividerHeight(UiKit.dp(this, 8));
        this.list.setSelector(new GradientDrawable());
        this.list.setCacheColorHint(0);
        this.list.setPadding(0, 0, 0, UiKit.dp(this, 4));
        this.list.setClipToPadding(false);
        this.adapter = new Adapter();
        this.list.setAdapter(this.adapter);
        contentHost.addView(this.list, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        this.loadingView = new LinearLayout(this);
        this.loadingView.setOrientation(LinearLayout.VERTICAL);
        this.loadingView.setGravity(Gravity.CENTER);
        this.loadingView.setPadding(UiKit.dp(this, 24), UiKit.dp(this, 24), UiKit.dp(this, 24), UiKit.dp(this, 24));
        ProgressBar spinner = new ProgressBar(this);
        spinner.setIndeterminateTintList(ColorStateList.valueOf(UiKit.AMBER));
        LinearLayout.LayoutParams spinLp = new LinearLayout.LayoutParams(UiKit.dp(this, 32), UiKit.dp(this, 32));
        spinLp.bottomMargin = UiKit.dp(this, 12);
        this.loadingView.addView(spinner, spinLp);
        this.loadingView.addView(UiKit.label(this, "Scanning running processes...", 14, UiKit.TEXT_PRIMARY, UiKit.SANS_BOLD));
        TextView loadingSub = UiKit.label(this, "Reading memory usage via Shizuku", 12, UiKit.TEXT_SECONDARY, UiKit.SANS);
        loadingSub.setPadding(0, UiKit.dp(this, 4), 0, 0);
        this.loadingView.addView(loadingSub);
        contentHost.addView(this.loadingView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        this.stateCard = new LinearLayout(this);
        this.stateCard.setOrientation(LinearLayout.VERTICAL);
        this.stateCard.setGravity(Gravity.CENTER_HORIZONTAL);
        this.stateCard.setPadding(UiKit.dp(this, 20), UiKit.dp(this, 20), UiKit.dp(this, 20), UiKit.dp(this, 20));
        this.stateCard.setBackground(UiKit.roundRect(this, UiKit.SURFACE, UiKit.BORDER_SUBTLE, 1, 12));
        this.stateTitle = UiKit.label(this, "", 16, UiKit.TEXT_PRIMARY, UiKit.SANS_BOLD);
        this.stateTitle.setGravity(Gravity.CENTER);
        this.stateCard.addView(this.stateTitle);

        this.stateDesc = UiKit.label(this, "", 13, UiKit.TEXT_SECONDARY, UiKit.SANS);
        this.stateDesc.setGravity(Gravity.CENTER);
        this.stateDesc.setPadding(0, UiKit.dp(this, 6), 0, UiKit.dp(this, 14));
        this.stateCard.addView(this.stateDesc);

        this.stateActionBtn = UiKit.keycapButton(this, "", 14, UiKit.BG, UiKit.AMBER, UiKit.AMBER, UiKit.AMBER, 8);
        this.stateCard.addView(this.stateActionBtn);

        FrameLayout.LayoutParams stateWrapLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stateWrapLp.gravity = Gravity.CENTER;
        contentHost.addView(this.stateCard, stateWrapLp);

        root.addView(contentHost, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        // 5. Bottom Action Bar
        this.stopBtn = UiKit.keycapButton(this, "Select apps to force stop", 15, UiKit.TEXT_SECONDARY, UiKit.SURFACE, UiKit.BORDER_SUBTLE, UiKit.SURFACE_PRESSED, 10);
        this.stopBtn.setMinHeight(UiKit.dp(this, 48));
        this.stopBtn.setOnClickListener(v -> confirmStopSelected());
        LinearLayout.LayoutParams stopLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stopLp.topMargin = UiKit.dp(this, 10);
        root.addView(this.stopBtn, stopLp);

        updateAllUi();
        return root;
    }

    void updateAllUi() {
        updateHeaderStatus();
        updateMemoryTelemetry();
        updateGamingDeck();
        updateFilterAndBottom();
        updateContentState();
    }

    void updateHeaderStatus() {
        if (this.headerSub == null) {
            return;
        }
        int s = shizukuState();
        if (s == 0) {
            this.headerSub.setText("Shizuku offline · tap to open");
            this.headerSub.setTextColor(UiKit.AMBER);
        } else if (s == 1) {
            this.headerSub.setText("Permission needed · tap to allow Shizuku");
            this.headerSub.setTextColor(UiKit.AMBER);
        } else if (this.busy) {
            this.headerSub.setText("Working...");
            this.headerSub.setTextColor(UiKit.TEXT_SECONDARY);
        } else {
            int count = this.shown.size();
            String noun = count == 1 ? " process" : " processes";
            String base = "Shizuku ready · " + count + noun;
            this.headerSub.setText(this.note != null ? base + " · " + this.note : base);
            this.headerSub.setTextColor(UiKit.TEXT_SECONDARY);
        }
    }

    void updateMemoryTelemetry() {
        if (this.ramReadout == null || this.ramMeter == null) {
            return;
        }
        ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null) {
            return;
        }
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        long total = mi.totalMem;
        long used = Math.max(0L, total - mi.availMem);
        int pct = total > 0 ? (int) Math.round((used * 100.0d) / total) : 0;
        this.ramReadout.setText(String.format(Locale.US, "%.1f / %.1f GB (%d%%)",
            used / 1073741824.0d, total / 1073741824.0d, pct));
        boolean highlight = GamingMode.isActive(this) || pct >= 80;
        this.ramMeter.setUsage(pct, highlight);
    }

    void updateGamingDeck() {
        if (this.gamingDeck == null) {
            return;
        }
        boolean active = GamingMode.isActive(this);
        List<String> frozen = GamingMode.getFrozen(this);
        Set<String> preset = GamingMode.getPreset(this);

        this.gamingSwitch.setState(active, !active && !frozen.isEmpty());
        this.presetBtn.setText("Preset (" + preset.size() + ")");

        if (active) {
            this.gamingDeck.setBackground(UiKit.roundRect(this, UiKit.SURFACE_GAMING, UiKit.AMBER, 1, 14));
            this.gamingStatusBadge.setText("ON");
            this.gamingStatusBadge.setTextColor(UiKit.BG);
            this.gamingStatusBadge.setBackground(UiKit.roundRect(this, UiKit.AMBER, UiKit.AMBER, 0, 6));
            this.gamingSubtitle.setText(frozen.isEmpty()
                ? "Active · stopped apps stay frozen until OFF"
                : frozen.size() + (frozen.size() == 1 ? " app frozen" : " apps frozen") + " · tap switch to restore");
        } else if (!frozen.isEmpty()) {
            this.gamingDeck.setBackground(UiKit.roundRect(this, UiKit.SURFACE_GAMING, UiKit.AMBER, 1, 14));
            this.gamingStatusBadge.setText("PENDING");
            this.gamingStatusBadge.setTextColor(UiKit.AMBER);
            this.gamingStatusBadge.setBackground(UiKit.roundRect(this, UiKit.SURFACE_RAISED, UiKit.AMBER, 1, 6));
            this.gamingSubtitle.setText(frozen.size() + " frozen apps waiting · tap switch to restore");
        } else {
            this.gamingDeck.setBackground(UiKit.roundRect(this, UiKit.SURFACE, UiKit.BORDER_SUBTLE, 1, 14));
            this.gamingStatusBadge.setText("OFF");
            this.gamingStatusBadge.setTextColor(UiKit.TEXT_SECONDARY);
            this.gamingStatusBadge.setBackground(UiKit.roundRect(this, UiKit.SURFACE_RAISED, UiKit.BORDER_SUBTLE, 1, 6));
            this.gamingSubtitle.setText("Stopped apps stay frozen until OFF");
        }

        if (!frozen.isEmpty()) {
            this.frozenBtn.setText("Frozen (" + frozen.size() + ")");
            this.frozenBtn.setVisibility(View.VISIBLE);
        } else {
            this.frozenBtn.setVisibility(View.GONE);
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
    }

    void updateFilterAndBottom() {
        if (this.stopBtn == null) {
            return;
        }
        int appCount = 0;
        for (App a : this.all) {
            if (a.launchable) {
                appCount++;
            }
        }
        int allCount = this.all.size();
        this.appsTabBtn.setText("Apps (" + appCount + ")");
        this.allTabBtn.setText("All (" + allCount + ")");

        if (!this.showEverything) {
            this.appsTabBtn.setTextColor(UiKit.TEXT_PRIMARY);
            this.appsTabBtn.setBackground(UiKit.keycapBg(this, UiKit.SURFACE_RAISED, UiKit.BORDER_CONTROL, UiKit.SURFACE_PRESSED, 8));
            this.allTabBtn.setTextColor(UiKit.TEXT_SECONDARY);
            this.allTabBtn.setBackground(UiKit.keycapBg(this, UiKit.SURFACE, UiKit.SURFACE, UiKit.SURFACE_PRESSED, 8));
        } else {
            this.allTabBtn.setTextColor(UiKit.TEXT_PRIMARY);
            this.allTabBtn.setBackground(UiKit.keycapBg(this, UiKit.SURFACE_RAISED, UiKit.BORDER_CONTROL, UiKit.SURFACE_PRESSED, 8));
            this.appsTabBtn.setTextColor(UiKit.TEXT_SECONDARY);
            this.appsTabBtn.setBackground(UiKit.keycapBg(this, UiKit.SURFACE, UiKit.SURFACE, UiKit.SURFACE_PRESSED, 8));
        }

        int totalSelectable = 0;
        for (App app : this.shown) {
            if (app.tag == null) {
                totalSelectable++;
            }
        }
        int count = this.selected.size();
        this.selectBtn.setText((totalSelectable > 0 && count == totalSelectable) ? "Clear" : "Select all");
        this.selectBtn.setEnabled(totalSelectable > 0);
        this.selectBtn.setTextColor(totalSelectable > 0 ? UiKit.TEXT_PRIMARY : UiKit.TEXT_SECONDARY);

        boolean gaming = GamingMode.isActive(this);
        if (count == 0) {
            this.stopBtn.setText(gaming ? "Select apps to freeze" : "Select apps to force stop");
            this.stopBtn.setTextColor(UiKit.TEXT_SECONDARY);
            this.stopBtn.setBackground(UiKit.keycapBg(this, UiKit.SURFACE, UiKit.BORDER_SUBTLE, UiKit.SURFACE_PRESSED, 10));
            this.stopBtn.setEnabled(false);
        } else {
            String noun = count == 1 ? " app" : " apps";
            if (gaming) {
                this.stopBtn.setText("Freeze " + count + noun);
                this.stopBtn.setBackground(UiKit.keycapBg(this, UiKit.AMBER, UiKit.AMBER, UiKit.AMBER, 10));
            } else {
                this.stopBtn.setText("Force stop " + count + noun);
                this.stopBtn.setBackground(UiKit.keycapBg(this, UiKit.RED, UiKit.RED, UiKit.RED, 10));
            }
            this.stopBtn.setTextColor(UiKit.BG);
            this.stopBtn.setEnabled(true);
        }
    }

    void updateContentState() {
        if (this.list == null || this.loadingView == null || this.stateCard == null) {
            return;
        }
        int s = shizukuState();
        if (s == 0) {
            this.list.setVisibility(View.GONE);
            this.loadingView.setVisibility(View.GONE);
            this.stateCard.setVisibility(View.VISIBLE);
            this.stateTitle.setText("Shizuku is not running");
            this.stateDesc.setText("Start Shizuku via Wireless Debugging or ADB to read running memory and freeze apps.");
            this.stateActionBtn.setText("Open Shizuku");
            this.stateActionBtn.setOnClickListener(v -> onStatusTap());
            return;
        }
        if (s == 1) {
            this.list.setVisibility(View.GONE);
            this.loadingView.setVisibility(View.GONE);
            this.stateCard.setVisibility(View.VISIBLE);
            this.stateTitle.setText("Permission required");
            this.stateDesc.setText("Allow Task Manager in Shizuku so it can read process memory and stop or freeze apps.");
            this.stateActionBtn.setText("Allow Shizuku");
            this.stateActionBtn.setOnClickListener(v -> onStatusTap());
            return;
        }
        if (this.busy && this.shown.isEmpty()) {
            this.list.setVisibility(View.GONE);
            this.stateCard.setVisibility(View.GONE);
            this.loadingView.setVisibility(View.VISIBLE);
            return;
        }
        if (this.lastLoadError != null && this.shown.isEmpty()) {
            this.list.setVisibility(View.GONE);
            this.loadingView.setVisibility(View.GONE);
            this.stateCard.setVisibility(View.VISIBLE);
            this.stateTitle.setText("Could not read processes");
            this.stateDesc.setText(this.lastLoadError);
            this.stateActionBtn.setText("Retry");
            this.stateActionBtn.setOnClickListener(v -> refresh());
            return;
        }
        if (this.shown.isEmpty()) {
            this.list.setVisibility(View.GONE);
            this.loadingView.setVisibility(View.GONE);
            this.stateCard.setVisibility(View.VISIBLE);
            if (!this.showEverything && !this.all.isEmpty()) {
                this.stateTitle.setText("No launchable apps running");
                this.stateDesc.setText(this.all.size() + " background services are still active.");
                this.stateActionBtn.setText("Show all processes");
                this.stateActionBtn.setOnClickListener(v -> {
                    this.showEverything = true;
                    applyFilter();
                    updateFilterAndBottom();
                    updateContentState();
                });
            } else {
                this.stateTitle.setText("No processes running");
                this.stateDesc.setText("No user UID processes reported by the system right now.");
                this.stateActionBtn.setText("Refresh");
                this.stateActionBtn.setOnClickListener(v -> refresh());
            }
            return;
        }
        this.loadingView.setVisibility(View.GONE);
        this.stateCard.setVisibility(View.GONE);
        this.list.setVisibility(View.VISIBLE);
    }

    void toggleSelectAll() {
        List<String> selectable = new ArrayList<>();
        for (App app : this.shown) {
            if (app.tag == null) {
                selectable.add(app.pkg);
            }
        }
        if (selectable.isEmpty()) {
            return;
        }
        if (this.selected.containsAll(selectable)) {
            this.selected.clear();
        } else {
            this.selected.addAll(selectable);
        }
        this.adapter.notifyDataSetChanged();
        updateFilterAndBottom();
    }

    void toggleSelection(App app) {
        if (app == null || app.tag != null) {
            return;
        }
        if (!this.selected.remove(app.pkg)) {
            this.selected.add(app.pkg);
        }
        if (this.adapter != null) {
            this.adapter.notifyDataSetChanged();
        }
        updateFilterAndBottom();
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
            row.box.setButtonTintList(ColorStateList.valueOf(isSelected ? UiKit.AMBER : UiKit.BORDER_CONTROL));
            row.icon.setImageDrawable(MainActivity.this.icons.get(app.pkg));
            row.label.setText(app.label);
            if (protectedRow) {
                row.sub.setText(app.tag + " · Protected");
            } else {
                String procsText = app.procs > 1 ? " · " + app.procs + " procs" : "";
                row.sub.setText(app.pkg + procsText);
            }
            row.mem.setText(mb(app.rssKb));
            row.mem.setTextColor(app.rssKb >= 262144L ? UiKit.AMBER : UiKit.TEXT_PRIMARY);

            if (protectedRow) {
                row.stop.setVisibility(View.GONE);
                row.stop.setOnClickListener(null);
            } else {
                row.stop.setVisibility(View.VISIBLE);
                row.stop.setText(gaming ? "Freeze" : "Stop");
                int actionColor = gaming ? UiKit.AMBER : UiKit.RED;
                int actionFill = gaming ? UiKit.SURFACE_GAMING : UiKit.SURFACE_RAISED;
                int actionPressed = gaming ? UiKit.SURFACE_GAMING_PRESSED : UiKit.SURFACE_PRESSED;
                row.stop.setTextColor(actionColor);
                row.stop.setBackground(UiKit.keycapBg(MainActivity.this, actionFill, actionColor, actionPressed, 8));
                row.stop.setContentDescription((gaming ? "Freeze " : "Force stop ") + app.label);
                row.stop.setOnClickListener(v -> stopOrFreeze(Collections.singletonList(app.pkg)));
            }

            row.view.setAlpha(protectedRow ? 0.65f : 1.0f);
            row.view.setClickable(!protectedRow);
            row.view.setFocusable(!protectedRow);
            if (protectedRow) {
                row.view.setOnClickListener(null);
                row.view.setContentDescription(app.label + ", " + app.tag + ", protected");
                row.view.setBackground(UiKit.roundRect(MainActivity.this, UiKit.SURFACE, UiKit.BORDER_SUBTLE, 1, 10));
            } else {
                row.view.setOnClickListener(v -> toggleSelection(app));
                row.view.setContentDescription((isSelected ? "Selected, " : "") + app.label + ", " + mb(app.rssKb));
                if (isSelected) {
                    row.view.setBackground(UiKit.keycapBg(MainActivity.this, UiKit.SURFACE_RAISED, UiKit.AMBER, UiKit.SURFACE_PRESSED, 10));
                } else {
                    row.view.setBackground(UiKit.keycapBg(MainActivity.this, UiKit.SURFACE, UiKit.BORDER_SUBTLE, UiKit.SURFACE_PRESSED, 10));
                }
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
            this.label = UiKit.label(MainActivity.this, "", 15, UiKit.TEXT_PRIMARY, UiKit.SANS_BOLD);
            this.sub = UiKit.label(MainActivity.this, "", 12, UiKit.TEXT_SECONDARY, UiKit.SANS);
            this.mem = UiKit.label(MainActivity.this, "", 12, UiKit.TEXT_PRIMARY, UiKit.MONO_BOLD);
            this.stop = UiKit.keycapButton(MainActivity.this, "Stop", 13, UiKit.RED, UiKit.SURFACE_RAISED, UiKit.RED, UiKit.SURFACE_PRESSED, 8);

            this.view.setOrientation(LinearLayout.HORIZONTAL);
            this.view.setGravity(Gravity.CENTER_VERTICAL);
            this.view.setPadding(UiKit.dp(MainActivity.this, 8), UiKit.dp(MainActivity.this, 10), UiKit.dp(MainActivity.this, 10), UiKit.dp(MainActivity.this, 10));

            this.box.setButtonTintList(ColorStateList.valueOf(UiKit.BORDER_CONTROL));
            this.box.setClickable(false);
            this.box.setFocusable(false);
            this.view.addView(this.box);

            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(UiKit.dp(MainActivity.this, 38), UiKit.dp(MainActivity.this, 38));
            iconLp.rightMargin = UiKit.dp(MainActivity.this, 10);
            this.view.addView(this.icon, iconLp);

            LinearLayout mid = new LinearLayout(MainActivity.this);
            mid.setOrientation(LinearLayout.VERTICAL);
            this.label.setSingleLine(true);
            this.label.setEllipsize(TextUtils.TruncateAt.END);
            this.sub.setSingleLine(true);
            this.sub.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            this.sub.setPadding(0, UiKit.dp(MainActivity.this, 2), 0, 0);
            mid.addView(this.label);
            mid.addView(this.sub);
            this.view.addView(mid, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

            LinearLayout right = new LinearLayout(MainActivity.this);
            right.setOrientation(LinearLayout.VERTICAL);
            right.setGravity(Gravity.END);
            this.mem.setGravity(Gravity.END);
            this.mem.setPadding(0, 0, 0, UiKit.dp(MainActivity.this, 6));
            right.addView(this.mem);

            this.stop.setMinWidth(UiKit.dp(MainActivity.this, 68));
            right.addView(this.stop);

            LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rightLp.leftMargin = UiKit.dp(MainActivity.this, 10);
            this.view.addView(right, rightLp);

            this.view.setTag(this);
        }
    }

    static String mb(long kb) {
        if (kb >= 1048576L) {
            return String.format(Locale.US, "%.1f GB", kb / 1048576.0d);
        }
        return (kb / 1024L) + " MB";
    }
}
