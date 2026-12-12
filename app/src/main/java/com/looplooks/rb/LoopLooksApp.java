package com.looplooks.rb;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.concurrent.CopyOnWriteArrayList;

import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

public class LoopLooksApp extends Application {

    public interface ServiceCallback {
        void onServiceChanged(@Nullable XposedService service);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<ServiceCallback> CALLBACKS = new CopyOnWriteArrayList<>();
    private static volatile XposedService xposedService;

    @Override
    public void onCreate() {
        super.onCreate();
        XposedServiceHelper.registerListener(new XposedServiceHelper.OnServiceListener() {
            @Override
            public void onServiceBind(@NonNull XposedService service) {
                xposedService = service;
                notifyCallbacks(service);
            }

            @Override
            public void onServiceDied(@NonNull XposedService service) {
                if (xposedService == service) {
                    xposedService = null;
                    notifyCallbacks(null);
                }
            }
        });
    }

    @Nullable
    public static XposedService getXposedService() {
        return xposedService;
    }

    public static void addServiceCallback(@NonNull ServiceCallback cb) {
        CALLBACKS.addIfAbsent(cb);
    }

    public static void removeServiceCallback(@NonNull ServiceCallback cb) {
        CALLBACKS.remove(cb);
    }

    private static void notifyCallbacks(@Nullable XposedService service) {
        MAIN.post(() -> {
            for (ServiceCallback cb : CALLBACKS) {
                cb.onServiceChanged(service);
            }
        });
    }
}
