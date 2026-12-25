package org.telegram.messenger.auto;

import androidx.annotation.NonNull;
import androidx.car.app.CarContext;
import androidx.car.app.Screen;
import androidx.car.app.model.Action;
import androidx.car.app.model.MessageTemplate;
import androidx.car.app.model.Template;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;

/** Shown in place of the chats while the app is locked or no account is signed in. */
final class AutoNoticeScreen extends Screen {

    private final String title;
    private final String message;

    AutoNoticeScreen(@NonNull CarContext carContext, @NonNull String title, @NonNull String message,
                     @NonNull Runnable recheck) {
        super(carContext);
        this.title = title;
        this.message = message;
        getLifecycle().addObserver(new DefaultLifecycleObserver() {
            @Override
            public void onStart(@NonNull LifecycleOwner owner) {
                recheck.run();
            }
        });
    }

    @NonNull
    @Override
    public Template onGetTemplate() {
        return new MessageTemplate.Builder(message)
                .setTitle(title)
                .setHeaderAction(Action.APP_ICON)
                .build();
    }
}
