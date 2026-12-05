package com.mica.browser.update;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 版本号比较：检查更新时的核心判断。 */
public class VersionCompareTest {

    @Test
    public void 主版本更大() {
        assertTrue(UpdateChecker.compare("2.0.0", "1.9.9") > 0);
        assertTrue(UpdateChecker.compare("1.9.9", "2.0.0") < 0);
    }

    @Test
    public void 按数字而非字典序比较() {
        // 字符串比较会得出 "1.9" > "1.10" 的错误结论
        assertTrue(UpdateChecker.compare("1.10.0", "1.9.9") > 0);
        assertTrue(UpdateChecker.compare("1.9.9", "1.10.0") < 0);
    }

    @Test
    public void 前缀_v_被忽略() {
        assertEquals(0, UpdateChecker.compare("v1.1.0", "1.1.0"));
        assertEquals(0, UpdateChecker.compare("V1.1.0", "v1.1.0"));
    }

    @Test
    public void 段数不同时缺省补零() {
        assertEquals(0, UpdateChecker.compare("1.0", "1.0.0"));
        assertEquals(0, UpdateChecker.compare("1", "1.0.0"));
        assertTrue(UpdateChecker.compare("1.0.1", "1.0") > 0);
    }

    @Test
    public void 预发布版本低于正式版() {
        assertTrue(UpdateChecker.compare("2.0.0-beta", "2.0.0") < 0);
        assertTrue(UpdateChecker.compare("2.0.0", "2.0.0-beta") > 0);
    }

    @Test
    public void 相等() {
        assertEquals(0, UpdateChecker.compare("1.1.0", "1.1.0"));
        assertEquals(0, UpdateChecker.compare("1001000", "1001000"));
    }

    @Test
    public void 空值与脏数据不崩溃() {
        assertTrue(UpdateChecker.compare(null, "1.0") < 0);
        assertTrue(UpdateChecker.compare("1.0", null) > 0);
        assertEquals(0, UpdateChecker.compare(null, null));
        // 非数字段按 0 处理，不应抛异常
        assertEquals(0, UpdateChecker.compare("1.x.0", "1.0.0"));
    }
}
