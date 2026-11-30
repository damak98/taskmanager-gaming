package local.taskman;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.provider.Settings;
import java.util.HashSet;
import java.util.Set;

final class StopPolicy {
    StopPolicy() {
    }

    static Set<String> protectedPackages(Context context) {
        PackageManager pm = context.getPackageManager();
        Set<String> protectedSet = new HashSet<>(MainActivity.NEVER);
        protectedSet.add(context.getPackageName());
        protectedSet.add("dev.omalauncher");
        String home = MainActivity.defaultHome(pm);
        if (home != null) {
            protectedSet.add(home);
        }
        String ime = Settings.Secure.getString(context.getContentResolver(), "default_input_method");
        ComponentName imeComp = ime == null ? null : ComponentName.unflattenFromString(ime);
        if (imeComp != null) {
            protectedSet.add(imeComp.getPackageName());
        }
        ResolveInfo dialer = pm.resolveActivity(new Intent(Intent.ACTION_DIAL), PackageManager.MATCH_DEFAULT_ONLY);
        if (dialer != null && dialer.activityInfo != null) {
            protectedSet.add(dialer.activityInfo.packageName);
        }
        return protectedSet;
    }

    static boolean isProtected(Context context, String pkg) {
        try {
            check(context, pkg);
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    static void check(Context context, String pkg) throws Exception {
        if (pkg == null || !pkg.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+") || pkg.length() > 200) {
            throw new IllegalArgumentException("invalid package name");
        }
        PackageManager pm = context.getPackageManager();
        ApplicationInfo info = pm.getApplicationInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS);
        if (info.uid < 10000 || info.uid >= 90000 || (info.flags & ApplicationInfo.FLAG_PERSISTENT) != 0) {
            throw new IllegalArgumentException("protected system app: " + pkg);
        }
        Set<String> protectedSet = protectedPackages(context);
        String[] shared = pm.getPackagesForUid(info.uid);
        if (shared != null) {
            for (String p : shared) {
                if (protectedSet.contains(p)) {
                    throw new IllegalArgumentException("protected app: " + pkg);
                }
            }
        }
    }
}
