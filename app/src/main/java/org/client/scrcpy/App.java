package org.client.scrcpy;

import android.app.Application;
import android.text.TextUtils;

import org.client.scrcpy.utils.PreUtils;

import java.util.UUID;

public class App extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        if (TextUtils.isEmpty(PreUtils.get(this, Constant.USER_ID, ""))) {
            PreUtils.put(this, Constant.USER_ID, UUID.randomUUID().toString());
        }
    }
}
