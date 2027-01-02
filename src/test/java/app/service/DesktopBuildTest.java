package app.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DesktopBuildTest {
    @Test void distinguishesPackagedAndInstalledCopiesOfTheSameModule() {
        String sha = "0ab1".repeat(10);
        var app = DesktopBuild.identify(sha, true, "");
        var installed = DesktopBuild.identify(sha, false, "f".repeat(64));
        assertEquals("macOS 应用", app.channel());
        assertEquals("脚本安装版", installed.channel());
        assertEquals(app.version(), installed.version());
        assertTrue(app.version().endsWith(sha));
    }

    @Test void invalidMissingAndModifiedBuildsNeverClaimAnExactCommit() {
        var modified = DesktopBuild.identify("modified", true, "");
        assertEquals("构建输入有本地修改", modified.version());
        assertEquals("未记录构建提交", DesktopBuild.identify("local path", true, "a".repeat(64)).version());
        assertEquals("未记录构建提交", DesktopBuild.identify("", false, "a".repeat(40)).version());
        assertEquals("缓存指纹  " + "a".repeat(12), DesktopBuild.identify("", false, "a".repeat(64)).version());
        assertNotNull(DesktopBuild.current());
    }
}
