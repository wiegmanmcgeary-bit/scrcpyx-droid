package com.anonymous.scrcpyx;

import android.annotation.SuppressLint;
import android.content.Context;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import java.util.List;

public class ScrcpyxView extends SurfaceView implements SurfaceHolder.Callback {
    public static final Scrcpy scrcpy = new Scrcpy();

    private final Scrcpy session;
    private boolean acceptsInput = true;

    public ScrcpyxView(Context context) {
        this(context, null, scrcpy);
    }

    public ScrcpyxView(Context context, AttributeSet attrs) {
        this(context, attrs, scrcpy);
    }

    public ScrcpyxView(Context context, AttributeSet attrs, Scrcpy session) {
        super(context, attrs);
        this.session = session;
        setFocusable(true);
        setFocusableInTouchMode(true);
        getHolder().addCallback(this);
        if (session == scrcpy) {
            requestFocus();
        }
    }

    public void setRemoteInputEnabled(boolean enabled) {
        acceptsInput = enabled;
        setFocusableInTouchMode(enabled);
        setFocusable(enabled);
        if (!enabled) {
            clearFocus();
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(android.view.MotionEvent event) {
        if (!acceptsInput) {
            return super.onTouchEvent(event);
        }
        requestFocus();
        session.sendTouchEvent(event, event.getActionIndex(), getWidth(), getHeight());
        return true;
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (acceptsInput && isRemoteKey(keyCode)) {
            session.sendKeyEvent(event);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (acceptsInput && isRemoteKey(keyCode)) {
            session.sendKeyEvent(event);
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    private boolean isRemoteKey(int keyCode) {
        return keyCode != KeyEvent.KEYCODE_BACK && keyCode != KeyEvent.KEYCODE_TAB
                && keyCode != KeyEvent.KEYCODE_ESCAPE;
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        session.attachSurface(holder.getSurface());
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        session.detachSurface();
    }

    public void start(String manager, String device, String app, List<String> args, Scrcpy.ServiceCallbacks callbacks) {
        session.start(manager, device, app, args, callbacks);
    }

    public void stop() {
        session.stop();
    }

    public boolean isConnected() {
        return session.isConnected();
    }
}
