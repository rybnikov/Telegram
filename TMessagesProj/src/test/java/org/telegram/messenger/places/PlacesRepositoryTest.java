package org.telegram.messenger.places;

import android.app.Application;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.telegram.messenger.places.PlacesRepository.Step;
import java.util.ArrayList;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class)
public class PlacesRepositoryTest {
    private static PlacesHistory frontier(int date) {
        PlacesHistory stream = new PlacesHistory(10, 0);
        stream.date = date;
        return stream;
    }
    @Test public void storedRowsAreReadBeforeAskingTheServer() {
        assertEquals(Step.READ, PlacesRepository.nextStep(20, 50, true, 0, frontier(100)));
        assertEquals(Step.READ, PlacesRepository.nextStep(20, 50, true, 0, null));
        assertEquals(Step.FETCH, PlacesRepository.nextStep(20, 50, false, 0, frontier(100)));
        assertEquals(Step.NONE, PlacesRepository.nextStep(20, 50, false, 0, null));
    }
    @Test public void fullPageStopsOnlyOnceTheServerFrontierHasPassedIt() {
        assertEquals(Step.NONE, PlacesRepository.nextStep(50, 50, true, 200, frontier(100)));
        assertEquals(Step.FETCH, PlacesRepository.nextStep(50, 50, true, 100, frontier(200)));
    }
    @Test public void deletionsInOtherChannelsDoNotRestartTheList() {
        ArrayList<Integer> ids = new ArrayList<>();
        assertFalse(PlacesRepository.mayAffect(-20, 0, ids, 30L, false));
        assertFalse(PlacesRepository.mayAffect(10, 0, ids, 30L, false));
        assertFalse(PlacesRepository.mayAffect(-20, 0, ids, 20L, true));
        assertTrue(PlacesRepository.mayAffect(-20, 0, ids, 20L, false));
        assertTrue("Some callers pass the dialog id", PlacesRepository.mayAffect(-20, 0, ids, -20L, false));
        assertTrue(PlacesRepository.mayAffect(-30, -20, ids, 20L, false));
        assertTrue(PlacesRepository.mayAffect(10, 0, ids, 0L, false));
    }
}
