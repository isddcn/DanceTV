package com.isdd.dancetv;

import android.app.Application;
import android.content.Context;

import androidx.multidex.MultiDex;

/** 经典版 Application：minSdk19（Android 4.4）需要手动装载 secondary dex，否则 64K 方法数上限会导致类找不到。 */
public class ClassicApp extends Application {
    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        MultiDex.install(this);
    }
}
