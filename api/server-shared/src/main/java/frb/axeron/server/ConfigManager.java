package frb.axeron.server;
import androidx.annotation.Nullable;
import java.util.Collections;
import java.util.List;
import frb.axeron.server.shellapi.ShellClientPolicy;
import frb.axeron.server.util.Logger;
public abstract class ConfigManager {
    public static final int FLAG_ALLOWED = 1 << 1;
    public static final int FLAG_DENIED = 1 << 2;
    public static final int MASK_PERMISSION = FLAG_ALLOWED | FLAG_DENIED;
    protected static final Logger LOGGER = new Logger("ConfigManager");
    @Nullable
    public abstract ConfigPackageEntry find(int uid);
    public abstract void update(int uid, List<String> packages, int mask, int values);
    public abstract void remove(int uid);
    /**
     * 【v1.6.4 · Shell API 授权管理】读取某个 uid 的 shell 策略。
     * 默认返回 null（= 没有策略）；具体实现见 AxeronConfigManager。
     */
    @Nullable
    public ShellClientPolicy findShellPolicy(int uid) {
        return null;
    }
    /** 【v1.6.4】覆盖保存某个 uid 的 shell 策略。 */
    public void updateShellPolicy(ShellClientPolicy policy) {
    }
    /** 【v1.6.4】全部 uid 的 shell 策略（管理器全量读取用）。 */
    public List<ShellClientPolicy> allShellPolicies() {
        return Collections.emptyList();
    }
}