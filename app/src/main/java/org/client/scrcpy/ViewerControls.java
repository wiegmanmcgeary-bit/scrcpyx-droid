package org.client.scrcpy;

import android.content.Context;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.util.function.Consumer;
import java.util.function.IntConsumer;

final class ViewerControls extends FrameLayout {
    private final Button trigger;
    private final FrameLayout menu;
    private final Button close;
    private final Button fullScreen;
    private final Button orientation;
    private final Consumer<Boolean> onVisibilityChanged;

    ViewerControls(Context context, MirrorUi ui, CharSequence device, CharSequence mode, boolean showRemoteKeys,
                   IntConsumer remoteKey, Runnable requestControl, Runnable disconnect, Runnable toggleFullScreen,
                   Runnable toggleOrientation, Consumer<Boolean> onVisibilityChanged) {
        super(context);
        this.onVisibilityChanged = onVisibilityChanged;

        trigger = ui.button(context.getText(R.string.mirror_controls), false, view -> setExpanded(true));
        LayoutParams triggerPosition = new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        triggerPosition.setMarginEnd(ui.dp(12));
        triggerPosition.bottomMargin = ui.dp(12);
        addView(trigger, triggerPosition);

        menu = new FrameLayout(context);
        menu.setBackgroundColor(0x66000000);
        menu.setOnClickListener(view -> setExpanded(false));
        menu.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(menu, new LayoutParams(-1, -1));

        LinearLayout panel = ui.card();
        LinearLayout header = ui.row();
        LinearLayout identity = ui.column();
        ui.add(identity, ui.heading(device, 18), 0);
        ui.add(identity, ui.text(mode, 14, MirrorUi.SECONDARY), 2);
        ui.addWeighted(header, identity, 0);
        close = ui.button(context.getText(R.string.mirror_done), false, view -> setExpanded(false));
        LinearLayout.LayoutParams closePosition = new LinearLayout.LayoutParams(-2, -2);
        closePosition.setMarginStart(ui.dp(8));
        header.addView(close, closePosition);
        ui.add(panel, header, 0);

        if (showRemoteKeys) {
            LinearLayout keys = ui.row();
            addKey(ui, keys, R.string.mirror_remote_back, KeyEvent.KEYCODE_BACK, 0, remoteKey);
            addKey(ui, keys, R.string.mirror_remote_home, KeyEvent.KEYCODE_HOME, 6, remoteKey);
            addKey(ui, keys, R.string.mirror_remote_recents, KeyEvent.KEYCODE_APP_SWITCH, 6, remoteKey);
            ui.add(panel, keys, 12);
        }
        if (requestControl != null) {
            ui.add(panel, ui.button(context.getText(R.string.mirror_reconnect_control), true,
                    view -> requestControl.run()), 12);
        }
        fullScreen = ui.button(context.getText(R.string.mirror_full_screen), false, view -> toggleFullScreen.run());
        ui.add(panel, fullScreen, 12);
        orientation = ui.button(context.getText(R.string.mirror_follow_remote), false, view -> toggleOrientation.run());
        ui.add(panel, orientation, 6);
        ui.add(panel, ui.button(context.getText(R.string.mirror_disconnect), false, view -> disconnect.run()), 6);

        // The sheet scrolls on short landscape windows and stays compact on tablets.
        ScrollView sheet = new ScrollView(context);
        sheet.setFillViewport(false);
        sheet.setClipToPadding(false);
        sheet.setBackgroundColor(0x00000000);
        sheet.setClickable(true);
        sheet.addView(panel, new LayoutParams(-1, -2));
        LayoutParams sheetPosition = new LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.END);
        sheetPosition.setMarginStart(ui.dp(12));
        sheetPosition.setMarginEnd(ui.dp(12));
        sheetPosition.topMargin = ui.dp(12);
        sheetPosition.bottomMargin = ui.dp(12);
        menu.addView(sheet, sheetPosition);
        menu.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int width = Math.min(ui.dp(440), right - left - ui.dp(24));
            if (width > 0 && sheetPosition.width != width) {
                sheetPosition.width = width;
                sheet.setLayoutParams(sheetPosition);
            }
        });
        menu.setVisibility(View.GONE);
    }

    private void addKey(MirrorUi ui, LinearLayout keys, int label, int keyCode, int gap, IntConsumer remoteKey) {
        ui.addWeighted(keys, ui.button(getContext().getText(label), false, view -> remoteKey.accept(keyCode)), gap);
    }

    boolean isExpanded() {
        return menu.getVisibility() == View.VISIBLE;
    }

    void setExpanded(boolean expanded) {
        if (expanded == isExpanded()) {
            return;
        }
        menu.setVisibility(expanded ? View.VISIBLE : View.GONE);
        trigger.setVisibility(expanded ? View.GONE : View.VISIBLE);
        onVisibilityChanged.accept(expanded);
        if (expanded) {
            close.requestFocus();
        } else {
            trigger.requestFocus();
        }
    }

    void setPresentation(boolean immersive, boolean followsRemote, boolean windowed) {
        fullScreen.setText(immersive ? R.string.mirror_exit_full_screen : R.string.mirror_full_screen);
        orientation.setText(followsRemote ? R.string.mirror_follow_local : R.string.mirror_follow_remote);
        fullScreen.setVisibility(windowed ? View.GONE : View.VISIBLE);
        orientation.setVisibility(windowed ? View.GONE : View.VISIBLE);
    }
}
