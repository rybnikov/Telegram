package org.telegram.messenger.auto;

import static org.junit.Assert.assertEquals;

import android.app.Application;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.telegram.messenger.auto.AutoVoiceRecorder.Outcome;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class)
public class AutoVoiceRecorderTest {
    private static Outcome outcome(boolean cancelled, boolean stop, boolean failed, boolean phone, long bytes) {
        return AutoVoiceRecorder.resolveOutcome(cancelled, stop, failed, phone, bytes);
    }

    @Test
    public void stopSendsEvenWhenTheReadEndsWithAnError() {
        assertEquals(Outcome.SEND, outcome(false, true, false, false, 3200));
        assertEquals(Outcome.SEND, outcome(false, true, true, false, 3200));
    }

    @Test
    public void hostEndingTheStreamSendsWhatWasRecorded() {
        assertEquals(Outcome.SEND, outcome(false, false, false, false, 3200));
    }

    @Test
    public void cancelWinsAndBrokenRecordingsAreNotSent() {
        assertEquals(Outcome.DISCARD, outcome(true, true, false, false, 3200));
        assertEquals(Outcome.FAIL, outcome(false, false, true, false, 3200));
        assertEquals(Outcome.FAIL, outcome(false, true, false, false, 0));
        assertEquals("The phone owns the encoder", Outcome.FAIL, outcome(false, true, false, true, 3200));
    }

    @Test
    public void durationFollowsRecordedAudio() {
        assertEquals(1000, AutoVoiceRecorder.durationMs(16000 * 2));
    }
}
