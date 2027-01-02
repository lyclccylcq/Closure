package app.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Shipped in the same module as the running code. Never inspect a user's project or run Git at startup. */
public record DesktopBuild(String channel, String version) {
    public static DesktopBuild current() {
        String stamp = "";
        try (var input = DesktopBuild.class.getResourceAsStream("/closure-revision.txt")) {
            if (input != null) stamp = new String(input.readNBytes(65), StandardCharsets.US_ASCII).strip();
        } catch (IOException ignored) {
            // A missing label must not prevent access to diagnostics.
        }
        return identify(stamp, System.getProperty("jpackage.app-path") != null,
                System.getProperty("closure.sourceFingerprint", ""));
    }

    static DesktopBuild identify(String stamp, boolean packaged, String fingerprint) {
        String channel = packaged ? "macOS 应用" : "脚本安装版";
        if (stamp.matches("[0-9a-f]{40}")) return new DesktopBuild(channel, "提交  " + stamp);
        if ("modified".equals(stamp)) return new DesktopBuild(channel, "构建输入有本地修改");
        if (!packaged && fingerprint.matches("[0-9a-f]{64}"))
            return new DesktopBuild("源码启动", "缓存指纹  " + fingerprint.substring(0, 12));
        return new DesktopBuild(packaged ? channel : "开发或未标记版本", "未记录构建提交");
    }
}
