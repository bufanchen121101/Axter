package frb.axeron.server;

import static frb.axeron.server.ServerConstants.PERMISSION;

import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.system.Os;
import android.util.AtomicFile;

import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import frb.axeron.ktx.HandlerKt;
import frb.axeron.server.shellapi.ShellClientPolicy;
import frb.axeron.shared.AxeronApiConstant;
import frb.axeron.shared.PathHelper;
import kotlin.collections.ArraysKt;
import rikka.hidden.compat.PackageManagerApis;
import rikka.hidden.compat.UserManagerApis;

public class AxeronConfigManager extends ConfigManager {

    private static final Gson GSON_IN = new GsonBuilder()
            .create();
    private static final Gson GSON_OUT = new GsonBuilder()
            .setVersion(AxeronConfig.LATEST_VERSION)
            .create();

    private static final long WRITE_DELAY = 10 * 1000;

    private static final File FILE = PathHelper.getWorkingPath(Os.getuid() == 0,AxeronApiConstant.folder.PARENT + "ax_permission.json");
    private static final AtomicFile ATOMIC_FILE = new AtomicFile(FILE);
    private final AxeronConfig config;
    private final Runnable mWriteRunner = new Runnable() {

        @Override
        public void run() {
            write(config);
        }
    };

    public AxeronConfigManager() {
        this.config = load();

        boolean changed = false;

        if (config.packages == null) {
            config.packages = new ArrayList<>();
            changed = true;
        }

        for (AxeronConfig.PackageEntry entry : new ArrayList<>(config.packages)) {
            if (entry.packages == null) {
                entry.packages = new ArrayList<>();
            }
            // 【v1.6.4】Gson 反序列化不会执行构造器初始化：旧配置里缺失的字段在这里补默认值。
            if (entry.shellDeniedApis == null) {
                entry.shellDeniedApis = new ArrayList<>();
            }
            if (entry.shellDeniedCommands == null) {
                entry.shellDeniedCommands = new ArrayList<>();
            }

            List<String> packages = PackageManagerApis.getPackagesForUidNoThrow(entry.uid);
            if (packages.isEmpty()) {
                LOGGER.i("remove config for uid %d since it has gone", entry.uid);
                config.packages.remove(entry);
                changed = true;
                continue;
            }

            boolean packagesChanged = true;

            for (String packageName : entry.packages) {
                if (packages.contains(packageName)) {
                    packagesChanged = false;
                    break;
                }
            }

            final int rawSize = entry.packages.size();
            Set<String> s = new LinkedHashSet<>(entry.packages);
            entry.packages.clear();
            entry.packages.addAll(s);
            final int shrunkSize = entry.packages.size();
            if (shrunkSize < rawSize) {
                LOGGER.w("entry.packages has duplicate! Shrunk. (%d -> %d)", rawSize, shrunkSize);
            }

            if (packagesChanged) {
                LOGGER.i("remove config for uid %d since the packages for it changed", entry.uid);
                config.packages.remove(entry);
                changed = true;
            }
        }

        for (int userId : UserManagerApis.getUserIdsNoThrow()) {
            for (PackageInfo pi : PackageManagerApis.getInstalledPackagesNoThrow(PackageManager.GET_PERMISSIONS, userId)) {
                if (pi == null
                        || pi.applicationInfo == null
                        || pi.requestedPermissions == null
                        || !ArraysKt.contains(pi.requestedPermissions, PERMISSION)) {
                    continue;
                }

                int uid = pi.applicationInfo.uid;
                String pkg = pi.packageName;
                AxeronConfig.PackageEntry entry = findLocked(uid);
                boolean allowed = false;

                if (entry != null) {
                    allowed = entry.packages.contains(pkg) && entry.isAllowed();
                }

                List<String> packages = new ArrayList<>();
                packages.add(pkg);

                updateLocked(uid, packages, ConfigManager.MASK_PERMISSION, allowed ? ConfigManager.FLAG_ALLOWED : ConfigManager.FLAG_DENIED);
                changed = true;
            }
        }

        if (changed) {
            scheduleWriteLocked();
        }
    }

    public static AxeronConfig load() {
        FileInputStream stream;
        try {
            stream = ATOMIC_FILE.openRead();
        } catch (FileNotFoundException e) {
            LOGGER.i("no existing config file " + ATOMIC_FILE.getBaseFile() + "; starting empty");
            return new AxeronConfig();
        }

        AxeronConfig config = null;
        try {
            config = GSON_IN.fromJson(new InputStreamReader(stream), AxeronConfig.class);
        } catch (Throwable tr) {
            LOGGER.w(tr, "load config");
        } finally {
            try {
                stream.close();
            } catch (IOException e) {
                LOGGER.w("failed to close: " + e);
            }
        }
        if (config != null) return config;
        return new AxeronConfig();
    }

    public static void write(AxeronConfig config) {
        synchronized (ATOMIC_FILE) {
            FileOutputStream stream;
            try {
                stream = ATOMIC_FILE.startWrite();
            } catch (IOException e) {
                LOGGER.w("failed to write state: " + e);
                return;
            }

            try {
                String json = GSON_OUT.toJson(config);
                stream.write(json.getBytes());

                ATOMIC_FILE.finishWrite(stream);
                LOGGER.v("config saved");
            } catch (Throwable tr) {
                LOGGER.w(tr, "can't save %s, restoring backup.", ATOMIC_FILE.getBaseFile());
                ATOMIC_FILE.failWrite(stream);
            }
        }
    }

    private void scheduleWriteLocked() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (HandlerKt.getWorkerHandler().hasCallbacks(mWriteRunner)) {
                return;
            }
        } else {
            HandlerKt.getWorkerHandler().removeCallbacks(mWriteRunner);
        }
        HandlerKt.getWorkerHandler().postDelayed(mWriteRunner, WRITE_DELAY);
    }

    private AxeronConfig.PackageEntry findLocked(int uid) {
        for (AxeronConfig.PackageEntry entry : config.packages) {
            if (uid == entry.uid) {
                return entry;
            }
        }
        return null;
    }

    @Nullable
    @Override
    public AxeronConfig.PackageEntry find(int uid) {
        synchronized (this) {
            return findLocked(uid);
        }
    }

    @Nullable
    public AxeronConfig.PackageEntry findOrUpdate(int uid) {
        synchronized (this) {
            AxeronConfig.PackageEntry entry = findLocked(uid);
            if (entry == null) {
                entry = new AxeronConfig.PackageEntry(uid, ConfigManager.MASK_PERMISSION & ConfigManager.FLAG_DENIED);
                entry.packages.addAll(PackageManagerApis.getPackagesForUidNoThrow(uid));
                config.packages.add(entry);
            }
            return entry;
        }
    }

    private void updateLocked(int uid, List<String> packages, int mask, int values) {
        AxeronConfig.PackageEntry entry = findLocked(uid);
        if (entry == null) {
            entry = new AxeronConfig.PackageEntry(uid, mask & values);
            config.packages.add(entry);
        } else {
            int newValue = (entry.flags & ~mask) | (mask & values);
            if (newValue == entry.flags) {
                return;
            }
            entry.flags = newValue;
        }
        if (packages != null) {
            for (String packageName : packages) {
                if (entry.packages.contains(packageName)) {
                    continue;
                }
                entry.packages.add(packageName);
            }
        }
        scheduleWriteLocked();
    }

    public void update(int uid, List<String> packages, int mask, int values) {
        synchronized (this) {
            updateLocked(uid, packages, mask, values);
        }
    }

    private void removeLocked(int uid) {
        AxeronConfig.PackageEntry entry = findLocked(uid);
        if (entry == null) {
            return;
        }
        config.packages.remove(entry);
        scheduleWriteLocked();
    }

    public void remove(int uid) {
        synchronized (this) {
            removeLocked(uid);
        }
    }

    // ------------------------------------------------------------------
    // 【v1.6.4 · Shell API 授权管理】策略存取（server 侧镜像）
    // ------------------------------------------------------------------

    private ShellClientPolicy policyOf(AxeronConfig.PackageEntry entry) {
        Set<String> pkgs = new LinkedHashSet<>();
        if (entry.packages != null) {
            pkgs.addAll(entry.packages);
        }
        Set<String> denied = new LinkedHashSet<>();
        if (entry.shellDeniedApis != null) {
            denied.addAll(entry.shellDeniedApis);
        }
        Set<String> cmds = new LinkedHashSet<>();
        if (entry.shellDeniedCommands != null) {
            cmds.addAll(entry.shellDeniedCommands);
        }
        return new ShellClientPolicy(
                entry.uid,
                pkgs,
                entry.isAllowed(),
                denied,
                entry.shellExecUidOrDefault(),
                cmds,
                entry.shellAllowRawShellOrDefault(),
                entry.shellAllowBinderTransactOrDefault()
        );
    }

    @Nullable
    @Override
    public ShellClientPolicy findShellPolicy(int uid) {
        synchronized (this) {
            AxeronConfig.PackageEntry entry = findLocked(uid);
            if (entry == null) {
                return null;
            }
            return policyOf(entry);
        }
    }

    @Override
    public void updateShellPolicy(ShellClientPolicy policy) {
        if (policy == null) {
            return;
        }
        synchronized (this) {
            AxeronConfig.PackageEntry entry = findLocked(policy.getUid());
            if (entry == null) {
                entry = new AxeronConfig.PackageEntry(policy.getUid(), ConfigManager.FLAG_DENIED);
                entry.packages.addAll(PackageManagerApis.getPackagesForUidNoThrow(policy.getUid()));
                config.packages.add(entry);
            }
            entry.shellDeniedApis = new ArrayList<>(policy.getDeniedApis());
            entry.shellDeniedCommands = new ArrayList<>(policy.getDeniedCommands());
            entry.shellExecUid = policy.getExecUid();
            entry.shellAllowRawShell = policy.getAllowRawShell();
            entry.shellAllowBinderTransact = policy.getAllowBinderTransact();
            // granted 与「特权用户」授权共用 flags(FLAG_ALLOWED)，避免两处状态不一致。
            entry.flags = (entry.flags & ~ConfigManager.MASK_PERMISSION)
                    | (ConfigManager.MASK_PERMISSION & (policy.getGranted() ? ConfigManager.FLAG_ALLOWED : ConfigManager.FLAG_DENIED));
            scheduleWriteLocked();
        }
    }

    @Override
    public List<ShellClientPolicy> allShellPolicies() {
        synchronized (this) {
            List<ShellClientPolicy> out = new ArrayList<>();
            for (AxeronConfig.PackageEntry entry : config.packages) {
                out.add(policyOf(entry));
            }
            return out;
        }
    }
}
