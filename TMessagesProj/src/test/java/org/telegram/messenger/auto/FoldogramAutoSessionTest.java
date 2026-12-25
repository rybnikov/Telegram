package org.telegram.messenger.auto;

import static org.junit.Assert.assertEquals;

import android.app.Application;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class)
public class FoldogramAutoSessionTest {
    @Test
    public void usesTheSelectedAccountOnlyWhileItIsSignedIn() {
        assertEquals(1, FoldogramAutoSession.pickAccount(1, new boolean[]{true, true, false}));
        assertEquals(0, FoldogramAutoSession.pickAccount(1, new boolean[]{true, false, false}));
        assertEquals(2, FoldogramAutoSession.pickAccount(0, new boolean[]{false, false, true}));
        assertEquals(FoldogramAutoSession.NO_ACCOUNT, FoldogramAutoSession.pickAccount(0, new boolean[]{false, false, false}));
        assertEquals(FoldogramAutoSession.NO_ACCOUNT, FoldogramAutoSession.pickAccount(9, new boolean[]{false}));
    }
}
