package com.riseup.scheduling;

import com.riseup.alarm.AlarmSchedulerService;
import com.riseup.domain.AlarmEntity;
import com.riseup.domain.ReminderEntity;
import com.riseup.reminder.ReminderSchedulerService;
import com.riseup.repository.AlarmRepository;
import com.riseup.repository.ReminderRepository;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The production job scheduler and restart rehydration (alarms/reminders survive a backend restart). */
class SchedulingTest {

    private static LocalDateTime inMillis(long ms) {
        return LocalDateTime.now(ZoneOffset.UTC).plusNanos(ms * 1_000_000);
    }

    @Test void springSchedulerRunsJobWithKwargsAndForgetsIt() throws Exception {
        SpringJobScheduler s = new SpringJobScheduler();
        try {
            CountDownLatch ran = new CountDownLatch(1);
            AtomicReference<Map<String, Object>> got = new AtomicReference<>();
            s.schedule("alarm:1", inMillis(50), kw -> { got.set(kw); ran.countDown(); }, Map.of("alarm_id", 1));
            assertThat(s.hasJob("alarm:1")).isTrue();
            assertThat(ran.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(got.get()).containsEntry("alarm_id", 1);
            Thread.sleep(50);
            assertThat(s.hasJob("alarm:1")).isFalse();
        } finally {
            s.shutdown();
        }
    }

    @Test void rescheduleReplacesAndCancelPreventsRun() throws Exception {
        SpringJobScheduler s = new SpringJobScheduler();
        try {
            CountDownLatch first = new CountDownLatch(1), second = new CountDownLatch(1);
            s.schedule("job", inMillis(150), kw -> first.countDown(), null);
            s.schedule("job", inMillis(60), kw -> second.countDown(), null);       // same id replaces the first
            assertThat(second.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(first.await(300, TimeUnit.MILLISECONDS)).isFalse();

            CountDownLatch cancelled = new CountDownLatch(1);
            s.schedule("gone", inMillis(100), kw -> cancelled.countDown(), Map.of());
            s.cancel("gone");
            s.cancel("never-existed");
            assertThat(s.hasJob("gone")).isFalse();
            assertThat(cancelled.await(300, TimeUnit.MILLISECONDS)).isFalse();
        } finally {
            s.shutdown();
        }
    }

    @Test void manualSchedulerRunsOnlyDueJobsInOrder() {
        ManualJobScheduler m = new ManualJobScheduler();
        StringBuilder order = new StringBuilder();
        LocalDateTime t0 = LocalDateTime.of(2026, 10, 19, 10, 0);
        m.schedule("b", t0.plusMinutes(2), kw -> order.append("b"), Map.of());
        m.schedule("a", t0.plusMinutes(1), kw -> order.append("a"), Map.of());
        m.schedule("c", t0.plusMinutes(9), kw -> order.append("c"), Map.of());
        m.runDue(t0.plusMinutes(5));
        assertThat(order).hasToString("ab");
        assertThat(m.hasJob("c")).isTrue();
        m.cancel("c");
        m.runDue(t0.plusHours(1));
        assertThat(order).hasToString("ab");
    }

    @Test void rehydrateSchedulesIdleActiveAlarmsAndOpenReminders() {
        AlarmRepository alarms = mock(AlarmRepository.class);
        ReminderRepository reminders = mock(ReminderRepository.class);
        AlarmSchedulerService alarmScheduler = mock(AlarmSchedulerService.class);
        ReminderSchedulerService reminderScheduler = mock(ReminderSchedulerService.class);

        AlarmEntity idle = alarm(1, true, "scheduled");
        AlarmEntity off = alarm(2, false, "scheduled");
        AlarmEntity ringing = alarm(3, true, "ringing");
        AlarmEntity broken = alarm(4, true, "scheduled");
        when(alarms.findAll()).thenReturn(List.of(idle, off, ringing, broken));
        doThrow(new IllegalStateException("bad time")).when(alarmScheduler).scheduleAlarm(broken);

        ReminderEntity open = reminder("scheduled"), done = reminder("completed"), failing = reminder("notifying");
        when(reminders.findAll()).thenReturn(List.of(open, done, failing));
        doThrow(new IllegalStateException("x")).when(reminderScheduler).scheduleReminder(failing);

        new ScheduleRehydrateRunner(alarms, reminders, alarmScheduler, reminderScheduler).run(null);

        verify(alarmScheduler).scheduleAlarm(idle);
        verify(alarmScheduler, never()).scheduleAlarm(off);
        verify(alarmScheduler, never()).scheduleAlarm(ringing);     // a ringing alarm keeps its live state
        verify(alarmScheduler).scheduleAlarm(broken);               // one failure does not stop the others
        verify(reminderScheduler, times(2)).scheduleReminder(any());
        verify(reminderScheduler, never()).scheduleReminder(done);
    }

    private static AlarmEntity alarm(int id, boolean active, String status) {
        AlarmEntity a = new AlarmEntity();
        a.setId(id); a.setActive(active); a.setStatus(status);
        return a;
    }

    private static ReminderEntity reminder(String status) {
        ReminderEntity r = new ReminderEntity();
        r.setStatus(status);
        return r;
    }
}
