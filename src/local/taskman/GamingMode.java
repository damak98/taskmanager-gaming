package local.taskman;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

final class GamingMode {
    static final String ACTION_STATE_CHANGED = "local.taskman.GAMING_STATE_CHANGED";
    private static final String PREFS = "gaming_mode";
    private static final String KEY_ACTIVE = "active";
    private static final String KEY_FROZEN = "frozen";
    private static final String KEY_PRESET = "preset";

    static final class ItemResult {
        final String pkg;
        final boolean ok;
        final boolean skipped;
        final String error;

        ItemResult(String pkg, boolean ok, boolean skipped, String error) {
            this.pkg = pkg;
            this.ok = ok;
            this.skipped = skipped;
            this.error = error;
        }
    }

    static final class Report {
        final List<ItemResult> results = new ArrayList<>();
        int succeeded;
        int skipped;
        int failed;
        String lastError;
    }

    GamingMode() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static synchronized boolean isActive(Context context) {
        return prefs(context).getBoolean(KEY_ACTIVE, false);
    }

    static synchronized void setActive(Context context, boolean active) {
        prefs(context).edit().putBoolean(KEY_ACTIVE, active).commit();
        notifyStateChanged(context);
        syncService(context);
    }

    static synchronized List<String> getFrozen(Context context) {
        List<String> list = new ArrayList<>(prefs(context).getStringSet(KEY_FROZEN, Collections.emptySet()));
        Collections.sort(list);
        return list;
    }

    static synchronized boolean isFrozen(Context context, String pkg) {
        return prefs(context).getStringSet(KEY_FROZEN, Collections.emptySet()).contains(pkg);
    }

    private static synchronized void addFrozen(Context context, String pkg) {
        Set<String> next = new HashSet<>(prefs(context).getStringSet(KEY_FROZEN, Collections.emptySet()));
        next.add(pkg);
        prefs(context).edit().putStringSet(KEY_FROZEN, next).commit();
    }

    private static synchronized void removeFrozen(Context context, String pkg) {
        Set<String> next = new HashSet<>(prefs(context).getStringSet(KEY_FROZEN, Collections.emptySet()));
        if (next.remove(pkg)) {
            prefs(context).edit().putStringSet(KEY_FROZEN, next).commit();
        }
    }

    static synchronized Set<String> getPreset(Context context) {
        return new HashSet<>(prefs(context).getStringSet(KEY_PRESET, Collections.emptySet()));
    }

    static synchronized List<String> getPresetSorted(Context context) {
        List<String> list = new ArrayList<>(getPreset(context));
        Collections.sort(list);
        return list;
    }

    static synchronized void setPreset(Context context, Collection<String> packages) {
        Set<String> next = new HashSet<>();
        for (String pkg : packages) {
            if (!StopPolicy.isProtected(context, pkg)) {
                next.add(pkg);
            }
        }
        prefs(context).edit().putStringSet(KEY_PRESET, next).commit();
        notifyStateChanged(context);
    }

    static void notifyStateChanged(Context context) {
        Intent intent = new Intent(ACTION_STATE_CHANGED);
        intent.setPackage(context.getPackageName());
        context.sendBroadcast(intent);
    }

    static void syncService(Context context) {
        boolean active = isActive(context);
        boolean hasFrozen = !getFrozen(context).isEmpty();
        Intent intent = new Intent(context, GamingService.class);
        if (active || hasFrozen) {
            intent.setAction(GamingService.ACTION_SYNC);
            context.startForegroundService(intent);
        } else {
            context.stopService(intent);
        }
    }

    static Report freezePackages(Context context, Collection<String> packages) {
        Report report = new Report();
        PackageManager pm = context.getPackageManager();
        LinkedHashSet<String> unique = new LinkedHashSet<>(packages);
        for (String pkg : unique) {
            try {
                StopPolicy.check(context, pkg);
                ApplicationInfo info = pm.getApplicationInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS);
                if (!info.enabled && !isFrozen(context, pkg)) {
                    report.skipped++;
                    report.results.add(new ItemResult(pkg, true, true, "already disabled"));
                    continue;
                }
                // Write-ahead persistence before mutating package state so recovery always remembers it.
                addFrozen(context, pkg);
                try {
                    Shell.run("pm", "disable-user", "--user", "0", pkg);
                } catch (Exception e) {
                    removeFrozen(context, pkg);
                    throw e;
                }
                try {
                    Shell.run("am", "force-stop", "--user", "0", pkg);
                } catch (Exception ignored) {
                }
                report.succeeded++;
                report.results.add(new ItemResult(pkg, true, false, null));
            } catch (Exception e) {
                report.failed++;
                String msg = e.getMessage() == null ? "freeze failed" : e.getMessage();
                report.lastError = msg;
                report.results.add(new ItemResult(pkg, false, false, msg));
            }
        }
        notifyStateChanged(context);
        syncService(context);
        return report;
    }

    static Report unfreezePackages(Context context, Collection<String> packages) {
        Report report = new Report();
        PackageManager pm = context.getPackageManager();
        LinkedHashSet<String> unique = new LinkedHashSet<>(packages);
        for (String pkg : unique) {
            try {
                try {
                    pm.getApplicationInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS);
                } catch (PackageManager.NameNotFoundException notFound) {
                    removeFrozen(context, pkg);
                    report.succeeded++;
                    report.results.add(new ItemResult(pkg, true, true, "uninstalled"));
                    continue;
                }
                Shell.run("pm", "enable", "--user", "0", pkg);
                removeFrozen(context, pkg);
                report.succeeded++;
                report.results.add(new ItemResult(pkg, true, false, null));
            } catch (Exception e) {
                report.failed++;
                String msg = e.getMessage() == null ? "restore failed" : e.getMessage();
                report.lastError = msg;
                report.results.add(new ItemResult(pkg, false, false, msg));
            }
        }
        notifyStateChanged(context);
        syncService(context);
        return report;
    }

    static Report turnOffAndRestore(Context context) {
        List<String> frozen = getFrozen(context);
        Report report = unfreezePackages(context, frozen);
        if (getFrozen(context).isEmpty()) {
            setActive(context, false);
        } else {
            notifyStateChanged(context);
            syncService(context);
        }
        return report;
    }
}
