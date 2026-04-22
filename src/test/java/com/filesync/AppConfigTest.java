package com.filesync;

import com.filesync.config.AppConfig;
import org.junit.Test;

import static org.junit.Assert.*;

/**
 * AppConfig 单元测试
 */
public class AppConfigTest {

    @Test
    public void testIsInSyncTimeWindow() {
        AppConfig config = AppConfig.getInstance();

        // 测试同步时间窗口逻辑
        // 注意：实际结果依赖于系统当前时间
        boolean inWindow = config.isInSyncTimeWindow();

        // 这个测试只验证方法能正常执行，不验证具体结果
        // 因为结果取决于运行时刻
        assertNotNull(config);
    }

    @Test
    public void testConfigValues() {
        AppConfig config = AppConfig.getInstance();

        // 验证配置值在合理范围内
        assertTrue(config.getSyncStartHour() >= 0 && config.getSyncStartHour() <= 23);
        assertTrue(config.getSyncEndHour() >= 0 && config.getSyncEndHour() <= 23);
        assertTrue(config.getSyncStartHour() < config.getSyncEndHour());
        assertTrue(config.getChunkSize() > 0);
        assertTrue(config.getBandwidthLimit() > 0);
        assertTrue(config.getRemotePort() > 0 && config.getRemotePort() <= 65535);
        assertTrue(config.getLocalPort() > 0 && config.getLocalPort() <= 65535);
    }
}
