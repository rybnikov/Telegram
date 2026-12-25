package org.telegram.messenger.auto;

import androidx.annotation.NonNull;
import androidx.car.app.CarContext;
import androidx.car.app.Screen;
import androidx.car.app.model.Action;
import androidx.car.app.model.MessageTemplate;
import androidx.car.app.model.Template;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;

/** Shown while no account is signed in, in place of chat lists that would load forever. */
final class AutoSignedOutScreen extends Screen {

    AutoSignedOutScreen(@NonNull CarContext carContext, @NonNull Runnable recheck) {
        super(carContext);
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
        return new MessageTemplate.Builder("Sign in on your phone to see your chats here.")
                .setTitle("Not signed in")
                .setHeaderAction(Action.APP_ICON)
                .build();
    }
}
