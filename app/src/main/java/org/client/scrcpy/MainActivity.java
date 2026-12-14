package org.client.scrcpy;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.ActivityInfo;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import com.anonymous.scrcpyx.Scrcpy;
import com.anonymous.scrcpyx.ScrcpyStats;
import com.anonymous.scrcpyx.ScrcpyxView;
import com.anonymous.scrcpyx.mgr.MgrClient;

import org.client.scrcpy.utils.PreUtils;
import org.client.scrcpy.utils.ThreadUtils;
import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import io.grpc.StatusException;
import scrcpyx.mgr.v1.AppInfo;
import scrcpyx.mgr.v1.DeviceInfo;
import scrcpyx.mgr.v1.ListAppsRequest;
import scrcpyx.mgr.v1.ListDevicesRequest;
import scrcpyx.mgr.v1.ScrcpyxMgrServiceGrpc.ScrcpyxMgrServiceBlockingV2Stub;

public class MainActivity extends Activity {
    public static final String START_REMOTE = "start_remote_headless";

    private static final List<String> DEFAULT_SERVER_ARGS = Arrays.asList(
            "3.3.3",
            "tunnel_forward=true",
            "send_dummy_byte=false",
            "video_codec=h264",
            "audio_codec=aac",
            "clipboard_autosync=false",
            "power_off_on_close=true"
    );
    private static final String START_APP = "start_app";
    private static final String START_APP_HISTORY = "start_app_history";
    private static final String SERVER_ARGS = "scrcpy_args";
    private static final String SERVER_ARGS_HISTORY = "scrcpy_args_history";
    private static final long LOOKUP_TIMEOUT_SECONDS = 8;
    private static final long CONNECTION_TIMEOUT_MS = 12000;

    private EditText managerField;
    private EditText deviceField;
    private EditText appField;
    private EditText argsField;
    private Spinner resolutionField;
    private Switch viewOnlyField;
    private Switch navigationField;
    private Button connectButton;
    private TextView formStatus;
    private ScrcpyxView sessionView;
    private boolean sessionNavigation;
    private boolean headless;
    private boolean settingsExpanded;
    private boolean lookupInProgress;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        headless = state == null ? getIntent().getBooleanExtra(START_REMOTE, false)
                : state.getBoolean("headless");
        settingsExpanded = state != null && state.getBoolean("settings_expanded");
        migrateOption(START_APP, 0x7f05001a);
        migrateOption(START_APP_HISTORY, 0x7f05001b);
        migrateOption(SERVER_ARGS, 0x7f050014);
        migrateOption(SERVER_ARGS_HISTORY, 0x7f050015);
        showConnectionForm(0);
        if (headless) {
            connect();
        }
    }

    // The previous app stored these four keys using generated resource IDs.
    private void migrateOption(String key, int legacyId) {
        if (PreUtils.get(this, key, (String) null) == null) {
            String previousValue = PreUtils.get(this, "Main:" + legacyId, (String) null);
            if (previousValue != null) {
                PreUtils.put(this, key, previousValue);
            }
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("headless", headless);
        state.putBoolean("settings_expanded", settingsExpanded);
    }

    @SuppressLint("SourceLockedOrientationActivity")
    private void showConnectionForm(int message) {
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        setContentView(R.layout.activity_main);
        View connectionScreen = findViewById(R.id.connection_screen);
        if (Build.VERSION.SDK_INT >= 30) {
            applyScreenInsets(connectionScreen,
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            WindowInsetsController bars = getWindow().getInsetsController();
            if (bars != null) {
                int lightBars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                bars.show(WindowInsets.Type.systemBars());
                bars.setSystemBarsAppearance(lightBars, lightBars);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        connectionScreen.setVisibility(headless ? View.INVISIBLE : View.VISIBLE);

        managerField = findViewById(R.id.scrcpyx_addr);
        deviceField = findViewById(R.id.editText_server_host);
        appField = findViewById(R.id.start_app);
        argsField = findViewById(R.id.scrcpy_args);
        resolutionField = findViewById(R.id.spinner_video_resolution);
        viewOnlyField = findViewById(R.id.switch0);
        navigationField = findViewById(R.id.switch1);
        connectButton = findViewById(R.id.button_start);
        formStatus = findViewById(R.id.form_status);

        managerField.setText(PreUtils.get(this, Constant.SCRCPYX_ADDR, "127.0.0.1:50051"));
        List<String> recent = readHistory(Constant.HISTORY_LIST_KEY);
        String savedDevice = PreUtils.get(this, Constant.CONTROL_REMOTE_ADDR, "");
        deviceField.setText(savedDevice.isEmpty() && !recent.isEmpty() ? recent.get(0) : savedDevice);
        showRecentDevices(recent);
        restoreOption(appField, START_APP, START_APP_HISTORY);
        restoreOption(argsField, SERVER_ARGS, SERVER_ARGS_HISTORY);

        ArrayAdapter<CharSequence> resolutions = ArrayAdapter.createFromResource(
                this, R.array.options_resolution_values, android.R.layout.simple_spinner_item);
        resolutions.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        resolutionField.setAdapter(resolutions);
        int selection = PreUtils.get(this, Constant.PREFERENCE_SPINNER_RESOLUTION, 0);
        resolutionField.setSelection(Math.max(0, Math.min(selection, resolutions.getCount() - 1)));

        viewOnlyField.setChecked(PreUtils.get(this, Constant.CONTROL_NO, false));
        navigationField.setChecked(PreUtils.get(this, Constant.CONTROL_NAV, false));
        navigationField.setEnabled(!viewOnlyField.isChecked());
        viewOnlyField.setOnCheckedChangeListener((button, checked) -> navigationField.setEnabled(!checked));

        Button settings = findViewById(R.id.session_settings);
        View settingsPanel = findViewById(R.id.session_options);
        settingsPanel.setVisibility(settingsExpanded ? View.VISIBLE : View.GONE);
        settings.setCompoundDrawablesRelativeWithIntrinsicBounds(
                R.drawable.ic_settings, 0, settingsExpanded ? R.drawable.ic_expand_less : R.drawable.ic_expand_more, 0);
        settings.setOnClickListener(v -> {
            settingsExpanded = !settingsExpanded;
            settingsPanel.setVisibility(settingsExpanded ? View.VISIBLE : View.GONE);
            settings.setCompoundDrawablesRelativeWithIntrinsicBounds(
                    R.drawable.ic_settings, 0, settingsExpanded ? R.drawable.ic_expand_less : R.drawable.ic_expand_more, 0);
        });
        findViewById(R.id.history_list).setOnClickListener(v -> browse(false));
        findViewById(R.id.start_app_history).setOnClickListener(v -> browse(true));
        findViewById(R.id.scrcpy_args_history).setOnClickListener(v -> {
            Map<String, String> choices = new LinkedHashMap<>();
            for (String item : readHistory(SERVER_ARGS_HISTORY)) {
                if (!item.isEmpty()) {
                    choices.put(item, item);
                }
            }
            showChoices(R.string.arguments_history, choices, argsField);
        });
        connectButton.setOnClickListener(v -> connect());
        deviceField.setOnEditorActionListener((field, actionId, event) -> {
            if (actionId != EditorInfo.IME_ACTION_GO) {
                return false;
            }
            connect();
            return true;
        });
        setFormStatus(message);
    }

    private void showRecentDevices(List<String> recent) {
        LinearLayout choices = findViewById(R.id.recent_device_choices);
        int gap = Math.round(8 * getResources().getDisplayMetrics().density);
        int maxWidth = Math.round(200 * getResources().getDisplayMetrics().density);
        for (String device : new LinkedHashSet<>(recent)) {
            if (device.trim().isEmpty()) {
                continue;
            }
            if (choices.getChildCount() == 3) {
                break;
            }
            Button button = new Button(this, null, 0, R.style.SecondaryButton);
            button.setText(device);
            button.setMaxWidth(maxWidth);
            button.setMaxLines(1);
            button.setEllipsize(TextUtils.TruncateAt.END);
            button.setOnClickListener(v -> {
                deviceField.setText(device);
                deviceField.setError(null);
                if (!lookupInProgress) {
                    setFormStatus(0);
                }
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            if (choices.getChildCount() > 0) {
                params.setMarginStart(gap);
            }
            choices.addView(button, params);
        }
        findViewById(R.id.recent_devices).setVisibility(
                choices.getChildCount() == 0 ? View.GONE : View.VISIBLE);
    }

    private void restoreOption(EditText field, String key, String historyKey) {
        String saved = PreUtils.get(this, key, (String) null);
        List<String> history = readHistory(historyKey);
        field.setText(saved != null ? saved : history.isEmpty() ? "" : history.get(0));
    }

    private void setFormStatus(int message) {
        formStatus.setVisibility(message == 0 ? View.GONE : View.VISIBLE);
        boolean sessionError = message == R.string.connection_failed
                || message == R.string.connection_lost || message == R.string.connection_timed_out;
        connectButton.setText(sessionError ? R.string.retry : R.string.action_start);
        if (message != 0) {
            formStatus.setTextColor(getColor(sessionError || message == R.string.manager_lookup_failed
                    ? R.color.error_ink : R.color.muted_ink));
            formStatus.setText(message);
        }
    }

    private String managerAddress() {
        String address = managerField.getText().toString().trim();
        if (address.isEmpty()) {
            managerField.setError(getString(R.string.manager_required));
            return null;
        }
        // The current session client accepts a host with an optional numeric port.
        int separator = address.indexOf(':');
        if (separator >= 0 && separator == address.lastIndexOf(':')) {
            try {
                int port = Integer.parseInt(address.substring(separator + 1));
                if (separator == 0 || port < 1 || port > 65535) {
                    throw new NumberFormatException();
                }
            } catch (NumberFormatException e) {
                managerField.setError(getString(R.string.manager_port_invalid));
                return null;
            }
        }
        return address;
    }

    private String deviceId() {
        String device = deviceField.getText().toString().trim();
        if (device.isEmpty()) {
            deviceField.setError(getString(R.string.device_required));
        }
        return device;
    }

    private void browse(boolean apps) {
        if (lookupInProgress) {
            return;
        }
        String address = managerAddress();
        String device = apps ? deviceId() : "";
        if (address == null || (apps && device.isEmpty())) {
            return;
        }
        lookupInProgress = true;
        connectButton.setEnabled(false);
        setFormStatus(apps ? R.string.loading_apps : R.string.loading_devices);
        ThreadUtils.workPost(() -> {
            Map<String, String> choices = new LinkedHashMap<>();
            boolean failed = false;
            try {
                MgrClient.setServer(address);
                ScrcpyxMgrServiceBlockingV2Stub client = MgrClient.getClient()
                        .withDeadlineAfter(LOOKUP_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                if (apps) {
                    client.listApps(ListAppsRequest.newBuilder().setDid(device).build()).getAppsList()
                            .stream().map(AppInfo::getPackageName).sorted()
                            .forEach(name -> choices.put(name, name));
                } else {
                    for (DeviceInfo info : client.listDevices(ListDevicesRequest.getDefaultInstance()).getDevicesList()) {
                        if (!info.getDid().isEmpty()) {
                            String description = (info.getModel() + " " + info.getProduct()).trim();
                            choices.put(info.getDid(), description.isEmpty() ? info.getDid()
                                    : description + "\n" + info.getDid());
                        }
                    }
                }
            } catch (StatusException | RuntimeException e) {
                Log.w("Scrcpy", "Manager lookup failed", e);
                failed = true;
            }
            for (String item : readHistory(apps ? START_APP_HISTORY : Constant.HISTORY_LIST_KEY)) {
                if (!item.isEmpty()) {
                    choices.putIfAbsent(item, item);
                }
            }
            boolean lookupFailed = failed;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                lookupInProgress = false;
                connectButton.setEnabled(true);
                if (!address.equals(managerField.getText().toString().trim())
                        || (apps && !device.equals(deviceField.getText().toString().trim()))) {
                    setFormStatus(0);
                    return;
                }
                setFormStatus(lookupFailed ? R.string.manager_lookup_failed : 0);
                if (!lookupFailed || !choices.isEmpty()) {
                    showChoices(apps ? R.string.choose_app : R.string.choose_device,
                            choices, apps ? appField : deviceField);
                }
            });
        });
    }

    private void showChoices(int title, Map<String, String> options, EditText field) {
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle(title)
                .setNegativeButton(android.R.string.cancel, null);
        if (options.isEmpty()) {
            builder.setMessage(R.string.no_choices).show();
            return;
        }
        List<PickerChoice> choices = new ArrayList<>();
        options.forEach((value, label) -> choices.add(new PickerChoice(value, label)));
        View content = getLayoutInflater().inflate(R.layout.choice_picker, null);
        EditText search = content.findViewById(R.id.picker_search);
        ListView list = content.findViewById(R.id.picker_list);
        ArrayAdapter<PickerChoice> adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_list_item_1, new ArrayList<>(choices));
        list.setAdapter(adapter);
        list.setEmptyView(content.findViewById(R.id.picker_empty));
        AlertDialog dialog = builder.setView(content).create();
        list.setOnItemClickListener((parent, row, index, id) -> {
            PickerChoice choice = adapter.getItem(index);
            if (choice != null) {
                field.setText(choice.value);
                field.setError(null);
                dialog.dismiss();
            }
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence text, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence text, int start, int before, int count) {
                String query = text.toString().trim().toLowerCase(Locale.ROOT);
                adapter.setNotifyOnChange(false);
                adapter.clear();
                for (PickerChoice choice : choices) {
                    if (choice.searchText.contains(query)) {
                        adapter.add(choice);
                    }
                }
                adapter.notifyDataSetChanged();
            }

            @Override
            public void afterTextChanged(Editable text) {}
        });
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        dialog.show();
    }

    private static final class PickerChoice {
        final String value;
        final String label;
        final String searchText;

        PickerChoice(String value, String label) {
            this.value = value;
            this.label = label;
            searchText = (label + "\n" + value).toLowerCase(Locale.ROOT);
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private List<String> readHistory(String key) {
        List<String> values = new ArrayList<>();
        try {
            JSONArray history = new JSONArray(PreUtils.get(this, key, "[]"));
            for (int i = 0; i < history.length(); i++) {
                values.add(history.getString(i));
            }
        } catch (JSONException e) {
            Log.w("Scrcpy", "Could not read saved history", e);
        }
        return values;
    }

    private void remember(String key, String value) {
        Set<String> history = new LinkedHashSet<>();
        history.add(value);
        history.addAll(readHistory(key));
        JSONArray recent = new JSONArray();
        for (String item : history) {
            if (recent.length() == 30) {
                break;
            }
            if (!item.isEmpty()) {
                recent.put(item);
            }
        }
        PreUtils.put(this, key, recent.toString());
    }

    private void connect() {
        if (sessionView != null || lookupInProgress) {
            return;
        }
        String address = managerAddress();
        String device = deviceId();
        if (address == null || device.isEmpty()) {
            if (headless) {
                showHeadlessRetry();
            } else {
                (address == null ? managerField : deviceField).requestFocus();
            }
            return;
        }
        String app = appField.getText().toString();
        String extraArgs = argsField.getText().toString();
        boolean viewOnly = viewOnlyField.isChecked();
        boolean showNavigation = navigationField.isChecked() && !viewOnly;
        int resolution = resolutionField.getSelectedItemPosition();

        PreUtils.put(this, Constant.SCRCPYX_ADDR, address);
        PreUtils.put(this, Constant.CONTROL_REMOTE_ADDR, device);
        PreUtils.put(this, Constant.CONTROL_NO, viewOnly);
        PreUtils.put(this, Constant.CONTROL_NAV, navigationField.isChecked());
        PreUtils.put(this, Constant.PREFERENCE_SPINNER_RESOLUTION, resolution);
        PreUtils.put(this, START_APP, app);
        PreUtils.put(this, SERVER_ARGS, extraArgs);
        if (!headless) {
            remember(Constant.HISTORY_LIST_KEY, device);
            remember(START_APP_HISTORY, app);
            remember(SERVER_ARGS_HISTORY, extraArgs);
        }
        InputMethodManager input = getSystemService(InputMethodManager.class);
        input.hideSoftInputFromWindow(managerField.getWindowToken(), 0);
        String[] dimensions = getResources().getStringArray(R.array.options_resolution_values)[resolution].split("x");
        int maxSize = Math.max(Integer.parseInt(dimensions[0]), Integer.parseInt(dimensions[1]));
        showSession(address, device, app, buildServerArgs(extraArgs, maxSize), viewOnly, showNavigation);
    }

    private List<String> buildServerArgs(String extraArgs, int maxSize) {
        List<String> args = new ArrayList<>(DEFAULT_SERVER_ARGS);
        if (extraArgs.codePoints().anyMatch(codePoint -> !Character.isWhitespace(codePoint))) {
            args.addAll(Arrays.asList(extraArgs.split(" ")));
        }
        args.add("max_size=" + maxSize);

        int fullscreen = args.indexOf("fullscreen");
        if (fullscreen == -1) {
            fullscreen = args.indexOf("f");
        }
        WindowManager windowManager = getSystemService(WindowManager.class);
        if (windowManager != null && fullscreen != -1) {
            DisplayMetrics metrics = new DisplayMetrics();
            windowManager.getDefaultDisplay().getMetrics(metrics);
            int longestSide = Math.max(metrics.widthPixels, metrics.heightPixels);
            float scale = longestSide > maxSize ? maxSize / (float) longestSide : 1f;
            args.set(fullscreen, "new_display=" + Math.round(metrics.widthPixels * scale) + "x"
                    + Math.round(metrics.heightPixels * scale) + "/" + Math.round(metrics.densityDpi * scale));
        }
        return args;
    }

    @SuppressLint("ClickableViewAccessibility")
    private void showSession(String address, String device, String app, List<String> args,
                             boolean viewOnly, boolean showNavigation) {
        setContentView(R.layout.surface);
        if (Build.VERSION.SDK_INT >= 30) {
            applyScreenInsets(findViewById(R.id.session_screen), WindowInsets.Type.displayCutout());
            WindowInsetsController bars = getWindow().getInsetsController();
            if (bars != null) {
                bars.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                bars.hide(WindowInsets.Type.systemBars());
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
        ScrcpyxView view = findViewById(R.id.decoder_surface);
        sessionView = view;
        sessionNavigation = showNavigation;
        View loading = findViewById(R.id.session_loading);
        ((TextView) findViewById(R.id.session_title)).setText(headless ? getString(R.string.mirroring) : device);
        findViewById(R.id.end_session).setOnClickListener(v -> endSession(0));
        findViewById(R.id.hide_session_controls).setOnClickListener(v -> setSessionControlsVisible(false));
        findViewById(R.id.show_session_controls).setOnClickListener(v -> setSessionControlsVisible(true));
        findViewById(R.id.back_button).setOnClickListener(v -> ScrcpyxView.scrcpy.sendKeyEvent(KeyEvent.KEYCODE_BACK));
        findViewById(R.id.home_button).setOnClickListener(v -> ScrcpyxView.scrcpy.sendKeyEvent(KeyEvent.KEYCODE_HOME));
        findViewById(R.id.appswitch_button).setOnClickListener(v -> ScrcpyxView.scrcpy.sendKeyEvent(KeyEvent.KEYCODE_APP_SWITCH));
        if (viewOnly) {
            view.setOnTouchListener((v, event) -> true);
            view.setFocusable(false);
            view.clearFocus();
        }

        try {
            view.start(address, device, app, args, new Scrcpy.ServiceCallbacks() {
                @Override
                public void loadNewRotation() {
                    runOnUiThread(() -> {
                        if (sessionView == view) {
                            ScrcpyStats stats = ScrcpyxView.scrcpy.getStatus();
                            int orientation = stats.getW() > stats.getH()
                                    ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                    : ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT;
                            if (getRequestedOrientation() != orientation) {
                                setRequestedOrientation(orientation);
                            }
                        }
                    });
                }

                @Override
                public void errorDisconnect() {
                    runOnUiThread(() -> {
                        if (sessionView == view) {
                            endSession(loading.getVisibility() == View.VISIBLE
                                    ? R.string.connection_failed : R.string.connection_lost);
                        }
                    });
                }
            });
            waitForConnection(view, loading, viewOnly, SystemClock.uptimeMillis() + CONNECTION_TIMEOUT_MS);
        } catch (RuntimeException e) {
            Log.w("Scrcpy", "Could not start session", e);
            endSession(R.string.connection_failed);
        }
    }

    @android.annotation.TargetApi(30)
    private void applyScreenInsets(View root, int types) {
        getWindow().setDecorFitsSystemWindows(false);
        root.setOnApplyWindowInsetsListener((view, windowInsets) -> {
            Insets insets = windowInsets.getInsets(types);
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom);
            return WindowInsets.CONSUMED;
        });
        root.requestApplyInsets();
    }

    private void setSessionControlsVisible(boolean visible) {
        findViewById(R.id.session_header).setVisibility(visible ? View.VISIBLE : View.GONE);
        findViewById(R.id.nav_button_bar).setVisibility(
                visible && sessionNavigation ? View.VISIBLE : View.GONE);
        findViewById(R.id.show_session_controls).setVisibility(visible ? View.GONE : View.VISIBLE);
    }

    private void waitForConnection(ScrcpyxView view, View loading, boolean viewOnly, long deadline) {
        if (sessionView != view) {
            return;
        }
        if (view.isConnected()) {
            loading.setVisibility(View.GONE);
            ((TextView) findViewById(R.id.session_status)).setText(
                    viewOnly ? R.string.session_view_only : R.string.session_interactive);
            ((Button) findViewById(R.id.end_session)).setText(R.string.disconnect);
            findViewById(R.id.hide_session_controls).setVisibility(View.VISIBLE);
            setSessionControlsVisible(true);
            view.postDelayed(() -> checkSession(view), 1000);
        } else if (SystemClock.uptimeMillis() >= deadline) {
            endSession(R.string.connection_timed_out);
        } else {
            loading.postDelayed(() -> waitForConnection(view, loading, viewOnly, deadline), 100);
        }
    }

    private void checkSession(ScrcpyxView view) {
        if (sessionView != view) {
            return;
        }
        if (view.isConnected()) {
            view.postDelayed(() -> checkSession(view), 1000);
        } else {
            endSession(R.string.connection_lost);
        }
    }

    private void endSession(int message) {
        ScrcpyxView closing = sessionView;
        sessionView = null;
        closing.stop();
        if (headless && message == 0) {
            finishAndRemoveTask();
        } else {
            showConnectionForm(message);
            if (headless) {
                showHeadlessRetry();
            }
        }
    }

    private void showHeadlessRetry() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.connect_faild)
                .setMessage(R.string.connect_faild_ask)
                .setPositiveButton(R.string.retry, (dialog, which) -> connect())
                .setNegativeButton(android.R.string.cancel, (dialog, which) -> finishAndRemoveTask())
                .setOnCancelListener(dialog -> finishAndRemoveTask())
                .show();
    }

    @Override
    public void onBackPressed() {
        if (sessionView == null) {
            super.onBackPressed();
        } else if (findViewById(R.id.show_session_controls).getVisibility() == View.VISIBLE) {
            setSessionControlsVisible(true);
        } else {
            endSession(0);
        }
    }

    @Override
    protected void onDestroy() {
        if (sessionView != null) {
            ScrcpyxView closing = sessionView;
            sessionView = null;
            closing.stop();
        }
        super.onDestroy();
    }
}
