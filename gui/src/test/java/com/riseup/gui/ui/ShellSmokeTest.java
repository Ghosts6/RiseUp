package com.riseup.gui.ui;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ShellSmokeTest extends GuiTestSupport {
    @Test
    void dashboardLoadsWithAlarmAndTask() {
        go("Dashboard");
        assertThat(shows("Work")).isTrue();
        assertThat(shows("Buy milk")).isTrue();
        assertThat(backend.sent("GET", "/api/alarms")).isNotEmpty();
    }
}
