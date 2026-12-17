package org.telegram.ui.Components;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.telegram.messenger.AndroidUtilities.dp;

import android.app.Activity;
import android.app.Application;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.widget.Button;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.ui.Cells.HeaderCell;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, qualifiers = "ru-rRU-xhdpi", instrumentedPackages = "org.telegram.messenger",
    shadows = {ChecklistItemsHeaderTest.LocalStrings.class, ChecklistItemsHeaderTest.Settings.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChecklistItemsHeaderTest {
    // Use packaged translations and preferences without starting a Telegram session.
    @Implements(LocaleController.class)
    public static class LocalStrings {
        @Implementation public static String getString(int resource) {
            return RuntimeEnvironment.getApplication().getString(resource);
        }
    }

    @Implements(MessagesController.class)
    public static class Settings {
        @Implementation public static SharedPreferences getMainSettings(int account) {
            return RuntimeEnvironment.getApplication().getSharedPreferences("settings_" + account, 0);
        }

        @Implementation public static SharedPreferences getGlobalMainSettings() {
            return RuntimeEnvironment.getApplication().getSharedPreferences("settings", 0);
        }
    }

    @Test public void compactHeaderKeepsFullTapTargetOnTheTrailingSide() {
        ApplicationLoader.applicationContext = RuntimeEnvironment.getApplication();
        ApplicationLoader.applicationLoaderInstance = new ApplicationLoader();
        ApplicationLoader.applicationHandler = new Handler(Looper.getMainLooper());
        AndroidUtilities.density = ApplicationLoader.applicationContext.getResources().getDisplayMetrics().density;
        boolean originalRtl = LocaleController.isRTL;
        try (ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup()) {
            checkHeader(controller.get(), false);
            checkHeader(controller.get(), true);
        } finally {
            LocaleController.isRTL = originalRtl;
        }
    }

    private void checkHeader(Activity activity, boolean rtl) {
        LocaleController.isRTL = rtl;
        AtomicInteger clicks = new AtomicInteger();
        ChecklistItemsHeader header = new ChecklistItemsHeader(activity, null, v -> clicks.incrementAndGet());
        header.setEnabled(false); // RecyclerListView disables selection on section headers.
        activity.setContentView(header, new ViewGroup.LayoutParams(dp(232), ViewGroup.LayoutParams.WRAP_CONTENT));
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));

        HeaderCell title = (HeaderCell) header.getChildAt(rtl ? 1 : 0);
        Button action = (Button) header.getChildAt(rtl ? 0 : 1);
        assertTrue(rtl ? action.getRight() <= title.getLeft() : action.getLeft() >= title.getRight());
        assertEquals(0, title.getTextView().getLayout().getEllipsisCount(0));
        assertEquals(0, action.getLayout().getEllipsisCount(0));
        assertEquals(activity.getString(R.string.ChecklistDictate), action.getContentDescription());
        assertTrue(action.getHeight() >= dp(48));

        // Tap above the visible pill, still within the button's hit area.
        long now = SystemClock.uptimeMillis();
        int x = action.getLeft() + action.getWidth() / 2;
        int y = action.getTop() + dp(2);
        for (int type : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(now, now, type, x, y, 0);
            assertTrue(header.dispatchTouchEvent(event));
            event.recycle();
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, clicks.get());
    }
}
