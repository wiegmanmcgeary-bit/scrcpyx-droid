package org.client.scrcpy;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.SpannableString;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;

import com.anonymous.scrcpyx.Scrcpy;
import com.anonymous.scrcpyx.ScrcpyxView;
import com.anonymous.scrcpyx.mgr.MgrClient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.IntConsumer;

import io.grpc.ManagedChannel;
import scrcpyx.mgr.v1.AppInfo;
import scrcpyx.mgr.v1.DeviceInfo;
import scrcpyx.mgr.v1.ListAppsRequest;
import scrcpyx.mgr.v1.ListDevicesRequest;
import scrcpyx.mgr.v1.ScrcpyxMgrServiceGrpc;

public class MainActivity extends Activity {
    public static final String START_REMOTE = "start_remote_headless";

    private static final int TEXT_ENTRY = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
    private static final long CONNECT_TIMEOUT_MS = 20_000;

    private enum Page { DEVICES, SETUP, SESSION }
    private enum Discovery { LOADING, READY, UNAVAILABLE, SETUP_REQUIRED }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService lookups = Executors.newCachedThreadPool();
    private final Map<String, DeviceInfo> devices = new LinkedHashMap<>();
    private MirrorUi ui;
    private MirrorPreferences preferences;
    private String manager;
    private Page page;
    private Discovery discovery = Discovery.LOADING;
    private LinearLayout deviceResults;
    private int discoveryRequest;
    private boolean headless;
    private boolean advancedExpanded;
    private MirrorProfile profile;

    private Scrcpy session;
    private ScrcpyxView mirror;
    private FrameLayout viewport;
    private View sessionOverlay;
    private LinearLayout sessionMessage;
    private ViewerControls viewerControls;
    private Runnable connectionTimeout;
    private boolean live;
    private boolean fullScreen = true;
    private boolean followRemoteOrientation;
    private int streamWidth;
    private int streamHeight;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = new MirrorUi(this);
        preferences = new MirrorPreferences(this);
        manager = MirrorProfile.managerAddress(preferences.manager());
        headless = getIntent().getBooleanExtra(START_REMOTE, false);
        followRemoteOrientation = getResources().getConfiguration().smallestScreenWidthDp < 600;
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::navigateBack);
        }

        if (headless) {
            MirrorProfile recent = preferences.recents(manager).values().stream().findFirst().orElse(null);
            if (recent != null && !manager.isEmpty()) {
                profile = recent;
                startSession();
            } else {
                finish();
            }
            return;
        }
        showDevices();
        refreshDevices();
    }

    private void showDevices() {
        page = Page.DEVICES;
        LinearLayout content = ui.column();
        LinearLayout top = ui.row();
        TextView brand = ui.text(getText(R.string.mirror_brand), 19, MirrorUi.ACCENT);
        brand.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        ui.addWeighted(top, brand, 0);
        top.addView(ui.button(getText(R.string.mirror_settings), false, view -> editManager(null)));
        ui.add(content, top, 0);
        ui.add(content, ui.heading(getText(R.string.mirror_devices), 36), 24);
        ui.add(content, ui.text(getText(R.string.mirror_devices_description), 16, MirrorUi.SECONDARY), 4);
        deviceResults = ui.column();
        ui.add(content, deviceResults, 20);
        renderDeviceResults();
        setScreen(ui.scrollable(content));
    }

    private void renderDeviceResults() {
        deviceResults.removeAllViews();
        LinearLayout status = ui.card();
        LinearLayout statusRow = ui.row();
        int label;
        int action = R.string.mirror_refresh;
        View.OnClickListener onAction = view -> refreshDevices();
        switch (discovery) {
            case READY:
                label = R.string.mirror_manager_ready;
                break;
            case LOADING:
                label = R.string.mirror_manager_loading;
                break;
            case SETUP_REQUIRED:
                label = R.string.mirror_manager_missing;
                action = R.string.mirror_manager_setup;
                onAction = view -> editManager(null);
                break;
            default:
                label = R.string.mirror_manager_unreachable;
                action = R.string.mirror_manager_edit;
                onAction = view -> editManager(null);
                break;
        }
        TextView statusText = ui.text(getText(label), 15,
                discovery == Discovery.READY ? MirrorUi.ACCENT : MirrorUi.TEXT);
        statusText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.addWeighted(statusRow, statusText, 0);
        Button statusAction = ui.button(getText(action), false, onAction);
        if (discovery != Discovery.LOADING) {
            statusRow.addView(statusAction);
        }
        ui.add(status, statusRow, 0);
        ui.add(deviceResults, status, 0);
        ui.add(deviceResults, ui.button(getText(R.string.mirror_manual), false, view -> enterDevice()), 10);
        Map<String, MirrorProfile> recents = preferences.recents(manager);
        if (!recents.isEmpty()) {
            ui.add(deviceResults, ui.heading(getText(R.string.mirror_recent), 20), 24);
            for (MirrorProfile recent : recents.values()) {
                DeviceInfo device = devices.get(recent.deviceId);
                addDeviceRow(device == null ? recent : profileFor(recent, recent.deviceId, deviceName(device)));
            }
        }
        List<DeviceInfo> otherDevices = new ArrayList<>();
        for (DeviceInfo device : devices.values()) {
            if (!recents.containsKey(device.getDid())) {
                otherDevices.add(device);
            }
        }
        if (!otherDevices.isEmpty() || devices.isEmpty()) {
            ui.add(deviceResults, ui.heading(getText(R.string.mirror_available), 20), 24);
        }
        for (DeviceInfo device : otherDevices) {
            addDeviceRow(new MirrorProfile(device.getDid(), deviceName(device)));
        }
        if (devices.isEmpty()) {
            switch (discovery) {
                case LOADING:
                    addDeviceMessage(R.string.mirror_searching, 0);
                    break;
                case READY:
                    addDeviceMessage(R.string.mirror_empty, R.string.mirror_empty_help);
                    break;
                case UNAVAILABLE:
                    addDeviceMessage(R.string.mirror_unavailable_help, 0);
                    ui.add(deviceResults, ui.button(getText(R.string.mirror_retry), false, view -> refreshDevices()), 8);
                    break;
                default:
                    addDeviceMessage(R.string.mirror_manager_description, 0);
                    break;
            }
        }
    }

    private void addDeviceMessage(int headline, int description) {
        LinearLayout card = ui.card();
        ui.add(card, ui.text(getText(headline), 15, MirrorUi.TEXT), 0);
        if (description != 0) {
            ui.add(card, ui.text(getText(description), 14, MirrorUi.SECONDARY), 6);
        }
        ui.add(deviceResults, card, 8);
    }

    private String deviceName(DeviceInfo device) {
        return device.getModel().isEmpty() ? device.getProduct() : device.getModel();
    }

    private void addDeviceRow(MirrorProfile device) {
        LinearLayout card = ui.card();
        ui.add(card, ui.heading(device.name, 18), 0);
        String id = getString(R.string.mirror_device_id, device.deviceId);
        ui.add(card, ui.text(id, 14, MirrorUi.SECONDARY), 2);
        LinearLayout actions = ui.row();
        Button connect = ui.button(getText(device.viewOnly ? R.string.mirror_start_view : R.string.mirror_start_control),
                true, view -> {
                    profile = device;
                    advancedExpanded = false;
                    startWithManager();
                });
        connect.setContentDescription(getString(R.string.mirror_connect_to, device.name) + ". " + modeText(device));
        ui.addWeighted(actions, connect, 0);
        Button options = ui.button(getText(R.string.mirror_options), false, view -> openSetup(device));
        options.setContentDescription(getString(R.string.mirror_options_for, device.name));
        ui.addWeighted(actions, options, 8);
        ui.add(card, actions, 10);
        ui.add(deviceResults, card, 8);
    }

    private MirrorProfile profileFor(MirrorProfile saved, String id, String name) {
        if (saved == null) {
            return new MirrorProfile(id, name);
        }
        MirrorProfile result = new MirrorProfile(id, name.isEmpty() ? saved.name : name);
        result.viewOnly = saved.viewOnly;
        result.remoteNavigation = saved.remoteNavigation;
        result.size = saved.size;
        result.bitrate = saved.bitrate;
        result.app = saved.app;
        result.arguments = saved.arguments;
        return result;
    }

    private void refreshDevices() {
        int request = ++discoveryRequest;
        devices.clear();
        if (manager.isEmpty()) {
            discovery = Discovery.SETUP_REQUIRED;
            renderDeviceResults();
            return;
        }
        discovery = Discovery.LOADING;
        renderDeviceResults();
        lookup(stub -> stub.listDevices(ListDevicesRequest.getDefaultInstance()).getDevicesList(), (found, failed) -> {
            if (request != discoveryRequest) {
                return;
            }
            discovery = failed ? Discovery.UNAVAILABLE : Discovery.READY;
            if (!failed) {
                for (DeviceInfo device : found) {
                    if (!device.getDid().isEmpty()) {
                        devices.put(device.getDid(), device);
                    }
                }
            }
            if (page == Page.DEVICES) {
                renderDeviceResults();
            }
        });
    }

    private void editManager(Runnable afterSave) {
        editText(R.string.mirror_address, R.string.mirror_manager_description, R.string.mirror_address_hint,
                preferences.manager(), R.string.mirror_save, input -> {
                    String address = MirrorProfile.managerAddress(input.getText().toString());
                    if (address.isEmpty()) {
                        input.setError(getText(R.string.mirror_address_error));
                        return false;
                    }
                    preferences.setManager(address);
                    if (!address.equals(manager)) {
                        discoveryRequest++;
                        devices.clear();
                        discovery = Discovery.LOADING;
                    }
                    manager = address;
                    if (afterSave != null) {
                        afterSave.run();
                    } else {
                        showDevices();
                        refreshDevices();
                    }
                    return true;
                });
    }

    private void enterDevice() {
        editText(R.string.mirror_manual, R.string.mirror_manual_help, R.string.mirror_manual_hint,
                "", R.string.mirror_continue, input -> {
                    String id = input.getText().toString().trim();
                    if (id.isEmpty() || id.matches(".*\\s.*")) {
                        input.setError(getText(R.string.mirror_device_id_error));
                        return false;
                    }
                    openSetup(profileFor(preferences.recents(manager).get(id), id, ""));
                    return true;
                });
    }

    private void openSetup(MirrorProfile selected) {
        profile = selected;
        advancedExpanded = false;
        showSetup();
    }

    private void showSetup() {
        page = Page.SETUP;
        LinearLayout content = ui.column();
        topBack(content);
        ui.add(content, ui.heading(getString(R.string.mirror_connect_to, profile.name), 30), 18);
        ui.add(content, ui.text(getString(R.string.mirror_device_id, profile.deviceId), 14, MirrorUi.SECONDARY), 4);
        ui.add(content, ui.heading(getText(R.string.mirror_mode), 20), 24);

        LinearLayout modeCard = ui.card();
        RadioGroup modes = new RadioGroup(this);
        RadioButton control = addMode(modes, R.string.mirror_control, R.string.mirror_control_detail);
        RadioButton viewOnly = addMode(modes, R.string.mirror_view, R.string.mirror_view_detail);
        modes.check(profile.viewOnly ? viewOnly.getId() : control.getId());
        ui.add(modeCard, modes, 0);
        ui.add(content, modeCard, 8);

        LinearLayout appCard = ui.card();
        ui.add(appCard, ui.heading(getText(R.string.mirror_launch_app), 16), 0);
        Button appChoice = ui.button(appLabel(), false, view -> chooseApp());
        ui.add(appCard, appChoice, 8);
        ui.add(content, appCard, 12);

        LinearLayout advanced = ui.card();
        LinearLayout advancedFields = ui.column();
        LinearLayout controlFields = ui.column();
        Button advancedToggle = ui.button(advancedLabel(), false, view -> {
            advancedExpanded = !advancedExpanded;
            advancedFields.setVisibility(advancedExpanded ? View.VISIBLE : View.GONE);
            ((Button) view).setText(advancedLabel());
        });
        advancedToggle.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        ui.add(advanced, advancedToggle, 0);
        addOption(advancedFields, R.string.mirror_video_size, sizeLabel(profile.size), view ->
                chooseInt(R.string.mirror_video_size, MirrorProfile.VIDEO_SIZES, profile.size,
                        this::sizeLabel, value -> profile.size = value, (Button) view));
        addOption(advancedFields, R.string.mirror_bitrate, bitrateLabel(profile.bitrate), view ->
                chooseInt(R.string.mirror_bitrate, MirrorProfile.BITRATES, profile.bitrate,
                        this::bitrateLabel, value -> profile.bitrate = value, (Button) view));
        CheckBox navigation = new CheckBox(this);
        navigation.setText(R.string.mirror_navigation);
        navigation.setTextColor(MirrorUi.TEXT);
        navigation.setMinHeight(ui.dp(48));
        navigation.setChecked(profile.remoteNavigation);
        navigation.setOnCheckedChangeListener((view, checked) -> profile.remoteNavigation = checked);
        ui.add(controlFields, navigation, 12);
        addOption(controlFields, R.string.mirror_arguments, argumentsLabel(), view -> editArguments((Button) view));
        ui.add(advancedFields, controlFields, 0);
        ui.add(advanced, advancedFields, 0);
        advancedFields.setVisibility(advancedExpanded ? View.VISIBLE : View.GONE);
        ui.add(content, advanced, 12);

        Button start = ui.button(startLabel(), true, view -> startWithManager());
        Consumer<Boolean> updateMode = onlyView -> {
            appCard.setVisibility(onlyView ? View.GONE : View.VISIBLE);
            controlFields.setVisibility(onlyView ? View.GONE : View.VISIBLE);
            start.setText(startLabel());
        };
        updateMode.accept(profile.viewOnly);
        modes.setOnCheckedChangeListener((group, checkedId) -> {
            profile.viewOnly = checkedId == viewOnly.getId();
            updateMode.accept(profile.viewOnly);
        });
        LinearLayout screen = ui.column();
        screen.addView(ui.scrollable(content), new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout footer = ui.column();
        ui.add(footer, start, 0);
        ui.centerContent(footer, footer, 8, 12);
        ui.add(screen, footer, 0);
        setScreen(screen);
    }

    private void topBack(LinearLayout content) {
        LinearLayout row = ui.row();
        Button back = ui.button(getText(R.string.mirror_back), false, view -> returnToDevices());
        row.addView(back);
        ui.add(content, row, 0);
    }

    private RadioButton addMode(RadioGroup modes, int title, int detail) {
        RadioButton option = new RadioButton(this);
        option.setId(View.generateViewId());
        String mode = getString(title);
        SpannableString label = new SpannableString(mode + "\n" + getString(detail));
        label.setSpan(new StyleSpan(Typeface.BOLD), 0, mode.length(), 0);
        label.setSpan(new ForegroundColorSpan(MirrorUi.SECONDARY), mode.length() + 1, label.length(), 0);
        option.setText(label);
        option.setTextColor(MirrorUi.TEXT);
        option.setTextSize(15);
        option.setPadding(0, ui.dp(10), 0, ui.dp(10));
        option.setMinHeight(ui.dp(62));
        modes.addView(option, new RadioGroup.LayoutParams(-1, -2));
        return option;
    }

    private void addOption(LinearLayout target, int label, CharSequence value, View.OnClickListener action) {
        TextView text = ui.text(getText(label), 14, MirrorUi.SECONDARY);
        Button button = ui.button(value, false, action);
        button.setId(View.generateViewId());
        text.setLabelFor(button.getId());
        ui.add(target, text, 14);
        ui.add(target, button, 6);
    }

    private String advancedLabel() {
        return getString(R.string.mirror_advanced) + (advancedExpanded ? "  ▴" : "  ▾");
    }

    private CharSequence modeText(MirrorProfile device) {
        return getText(device.viewOnly ? R.string.mirror_view : R.string.mirror_control);
    }

    private CharSequence startLabel() {
        return getText(profile.viewOnly ? R.string.mirror_start_view : R.string.mirror_start_control);
    }

    private CharSequence appLabel() {
        return profile.app.isEmpty() ? getText(R.string.mirror_current_screen) : profile.app;
    }

    private CharSequence argumentsLabel() {
        return profile.arguments.isEmpty() ? getText(R.string.mirror_arguments_default) : profile.arguments;
    }

    private CharSequence sizeLabel(int size) {
        return getString(R.string.mirror_video_size_value, size);
    }

    private CharSequence bitrateLabel(int bitrate) {
        return bitrate == 0 ? getText(R.string.mirror_default)
                : getString(R.string.mirror_bitrate_value, bitrate / 1_000_000);
    }

    private void chooseInt(int title, int[] options, int current, IntFunction<CharSequence> label,
                           IntConsumer select, Button button) {
        CharSequence[] labels = new CharSequence[options.length];
        int checked = -1;
        for (int i = 0; i < options.length; i++) {
            labels[i] = label.apply(options[i]);
            if (options[i] == current) {
                checked = i;
            }
        }
        new AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(labels, checked, (dialog, choice) -> {
            select.accept(options[choice]);
            button.setText(labels[choice]);
            dialog.dismiss();
        }).setNegativeButton(R.string.mirror_cancel, null).show();
    }

    private void editArguments(Button button) {
        editText(R.string.mirror_arguments, 0, R.string.mirror_arguments_hint, profile.arguments,
                R.string.mirror_save, input -> {
                    profile.arguments = input.getText().toString().trim();
                    button.setText(argumentsLabel());
                    return true;
                });
    }

    private void chooseApp() {
        new AlertDialog.Builder(this).setTitle(R.string.mirror_launch_app)
                .setItems(new CharSequence[]{getText(R.string.mirror_current_screen),
                        getText(R.string.mirror_app_browse), getText(R.string.mirror_app_manual)}, (dialog, choice) -> {
                    switch (choice) {
                        case 0:
                            selectApp("");
                            break;
                        case 1:
                            if (manager.isEmpty()) {
                                editManager(this::browseApps);
                            } else {
                                browseApps();
                            }
                            break;
                        default:
                            enterApp();
                            break;
                    }
                }).setNegativeButton(R.string.mirror_cancel, null).show();
    }

    private void selectApp(String name) {
        profile.app = name;
        showSetup();
    }

    private void enterApp() {
        editText(R.string.mirror_app_manual, 0, R.string.mirror_app_hint, profile.app, R.string.mirror_save,
                input -> {
                    selectApp(input.getText().toString().trim());
                    return true;
                });
    }

    private void browseApps() {
        String id = profile.deviceId;
        AlertDialog loading = new AlertDialog.Builder(this).setTitle(R.string.mirror_launch_app)
                .setMessage(R.string.mirror_app_loading).setNegativeButton(R.string.mirror_cancel, null).show();
        lookup(stub -> stub.listApps(ListAppsRequest.newBuilder().setDid(id).build()).getAppsList(), (apps, failed) -> {
            if (!loading.isShowing()) {
                return;
            }
            loading.dismiss();
            AlertDialog.Builder result = new AlertDialog.Builder(this).setTitle(R.string.mirror_launch_app)
                    .setNeutralButton(R.string.mirror_app_manual, (dialog, choice) -> enterApp())
                    .setNegativeButton(R.string.mirror_cancel, null);
            if (failed || apps.isEmpty()) {
                result.setMessage(failed ? R.string.mirror_app_error : R.string.mirror_app_empty);
            } else {
                List<String> names = new ArrayList<>();
                for (AppInfo app : apps) {
                    names.add(app.getPackageName());
                }
                names.sort(String::compareTo);
                result.setItems(names.toArray(new String[0]), (dialog, choice) -> selectApp(names.get(choice)));
            }
            result.show();
        });
    }

    private void editText(int title, int help, int hint, String value, int confirm, ConfirmInput onSave) {
        LinearLayout form = ui.column();
        form.setPadding(ui.dp(22), ui.dp(12), ui.dp(22), 0);
        if (help != 0) {
            ui.add(form, ui.text(getText(help), 15, MirrorUi.SECONDARY), 0);
        }
        EditText field = ui.input(getText(hint), value, TEXT_ENTRY);
        field.setContentDescription(getText(title));
        ui.add(form, field, help == 0 ? 0 : 12);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setView(form)
                .setPositiveButton(confirm, null).setNegativeButton(R.string.mirror_cancel, null).create();
        dialog.setOnShowListener(event -> {
            field.requestFocus();
            field.setSelection(field.length());
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                if (onSave.accept(field)) {
                    dialog.dismiss();
                    InputMethodManager keyboard = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (keyboard != null) {
                        keyboard.hideSoftInputFromWindow(field.getWindowToken(), 0);
                    }
                }
            });
        });
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.show();
    }

    private interface ConfirmInput {
        boolean accept(EditText field);
    }

    private interface ManagerRequest<T> {
        T run(ScrcpyxMgrServiceGrpc.ScrcpyxMgrServiceBlockingV2Stub stub) throws Exception;
    }

    private <T> void lookup(ManagerRequest<T> request, BiConsumer<T, Boolean> complete) {
        String address = manager;
        lookups.execute(() -> {
            ManagedChannel channel = null;
            try {
                channel = MgrClient.connect(address);
                T value = request.run(ScrcpyxMgrServiceGrpc.newBlockingV2Stub(channel)
                        .withDeadlineAfter(4, TimeUnit.SECONDS));
                main.post(() -> {
                    if (!isDestroyed() && !isFinishing()) {
                        complete.accept(value, false);
                    }
                });
            } catch (Exception error) {
                Log.w("Scrcpyx", "Manager lookup failed", error);
                main.post(() -> {
                    if (!isDestroyed() && !isFinishing()) {
                        complete.accept(null, true);
                    }
                });
            } finally {
                if (channel != null) {
                    channel.shutdownNow();
                }
            }
        });
    }

    private void startWithManager() {
        if (manager.isEmpty()) {
            editManager(this::startSession);
        } else {
            startSession();
        }
    }

    private void startSession() {
        stopSession();
        page = Page.SESSION;
        live = false;
        streamWidth = 0;
        streamHeight = 0;
        final Scrcpy attempt = new Scrcpy();
        session = attempt;
        showSession();
        showProgress(R.string.mirror_contacting);
        connectionTimeout = () -> {
            if (session == attempt && !live) {
                failSession(R.string.mirror_session_timeout, R.string.mirror_session_timeout_help, false);
            }
        };
        main.postDelayed(connectionTimeout, CONNECT_TIMEOUT_MS);
        DisplayMetrics display = getResources().getDisplayMetrics();
        Scrcpy.ServiceCallbacks listener = new Scrcpy.ServiceCallbacks() {
            @Override
            public void onStartingMirror() {
                onSession(attempt, () -> showProgress(R.string.mirror_starting));
            }

            @Override
            public void onWaitingForVideo() {
                onSession(attempt, () -> showProgress(R.string.mirror_waiting));
            }

            @Override
            public void onStreamSizeChanged(int width, int height) {
                onSession(attempt, () -> {
                    streamWidth = width;
                    streamHeight = height;
                    fitVideo();
                    updateViewerOrientation();
                });
            }

            @Override
            public void onFirstFrameRendered() {
                onSession(attempt, MainActivity.this::showLive);
            }

            @Override
            public void loadNewRotation() {}

            @Override
            public boolean usesAdaptiveViewport() {
                return true;
            }

            @Override
            public void errorDisconnect() {
                onConnectionEnded(false);
            }

            @Override
            public void onConnectionEnded(boolean managerUnavailable) {
                onSession(attempt, () -> {
                    if (live) {
                        failSession(R.string.mirror_session_lost, R.string.mirror_session_lost_help, managerUnavailable);
                    } else if (managerUnavailable) {
                        failSession(R.string.mirror_manager_unreachable, R.string.mirror_unavailable_help, true);
                    } else {
                        failSession(R.string.mirror_session_error, R.string.mirror_session_error_help, false);
                    }
                });
            }
        };
        try {
            mirror.start(manager, profile.deviceId, profile.viewOnly ? "" : profile.app,
                    profile.serverArguments(display.widthPixels, display.heightPixels, display.densityDpi), listener);
        } catch (IllegalArgumentException error) {
            Log.w("Scrcpyx", "Invalid session options", error);
            failSession(R.string.mirror_invalid_options, R.string.mirror_invalid_options_help, false);
        }
    }

    private void onSession(Scrcpy attempt, Runnable update) {
        main.post(() -> {
            if (session == attempt && !isDestroyed() && !isFinishing()) {
                update.run();
            }
        });
    }

    private void showSession() {
        FrameLayout screen = new FrameLayout(this);
        screen.setBackgroundColor(Color.BLACK);
        viewport = new FrameLayout(this);
        viewport.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> fitVideo());
        screen.addView(viewport, new FrameLayout.LayoutParams(-1, -1));
        mirror = new ScrcpyxView(this, null, session);
        mirror.setContentDescription(getText(R.string.mirror_video));
        mirror.setRemoteInputEnabled(false);
        mirror.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        viewport.addView(mirror, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));

        CharSequence device = headless ? getText(R.string.mirror_brand) : profile.name;
        LinearLayout connection = ui.column();
        connection.setBackgroundColor(MirrorUi.BACKGROUND);
        LinearLayout header = ui.row();
        header.setPadding(ui.dp(16), ui.dp(5), ui.dp(12), ui.dp(5));
        LinearLayout identity = ui.column();
        TextView name = ui.heading(device, 18);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        ui.add(identity, name, 0);
        ui.add(identity, ui.text(modeText(profile), 14, MirrorUi.SECONDARY), 1);
        ui.addWeighted(header, identity, 0);
        LinearLayout.LayoutParams exitParams = new LinearLayout.LayoutParams(-2, -2);
        exitParams.setMarginStart(ui.dp(10));
        header.addView(ui.button(getText(R.string.mirror_cancel), false, view -> returnToDevices()), exitParams);
        ui.add(connection, header, 0);
        sessionMessage = ui.column();
        connection.addView(ui.scrollable(sessionMessage, Gravity.CENTER_VERTICAL), new LinearLayout.LayoutParams(-1, 0, 1));
        sessionOverlay = connection;
        screen.addView(connection, new FrameLayout.LayoutParams(-1, -1));

        viewerControls = new ViewerControls(this, ui, device, modeText(profile),
                !profile.viewOnly && profile.remoteNavigation, key -> {
                    if (live && session != null) {
                        session.sendKeyEvent(key);
                    }
                }, !headless && profile.viewOnly ? this::reconnectWithControl : null,
                this::returnToDevices, this::toggleFullScreen, this::toggleViewerOrientation, this::setViewerControlsOpen);
        viewerControls.setVisibility(View.GONE);
        screen.addView(viewerControls, new FrameLayout.LayoutParams(-1, -1));
        screen.setOnApplyWindowInsetsListener((view, insets) -> {
            applyViewerInsets(insets);
            return insets;
        });
        setContentView(screen);
        updateViewerSystemBars();
    }

    private void applyViewerInsets(WindowInsets insets) {
        Rect visibleBars;
        Rect safeControls;
        Rect cutout = new Rect();
        if (Build.VERSION.SDK_INT >= 30) {
            int safeArea = WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout();
            android.graphics.Insets visible = insets.getInsets(safeArea);
            android.graphics.Insets stable = insets.getInsetsIgnoringVisibility(safeArea);
            android.graphics.Insets display = insets.getInsets(WindowInsets.Type.displayCutout());
            visibleBars = new Rect(visible.left, visible.top, visible.right, visible.bottom);
            safeControls = new Rect(stable.left, stable.top, stable.right, stable.bottom);
            cutout.set(display.left, display.top, display.right, display.bottom);
        } else {
            visibleBars = new Rect(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            safeControls = new Rect(insets.getStableInsetLeft(), insets.getStableInsetTop(),
                    insets.getStableInsetRight(), insets.getStableInsetBottom());
            if (Build.VERSION.SDK_INT >= 28 && insets.getDisplayCutout() != null) {
                android.view.DisplayCutout displayCutout = insets.getDisplayCutout();
                cutout.set(displayCutout.getSafeInsetLeft(), displayCutout.getSafeInsetTop(),
                        displayCutout.getSafeInsetRight(), displayCutout.getSafeInsetBottom());
            }
        }
        Rect videoInsets = isViewerImmersive() ? cutout : visibleBars;
        viewport.setPadding(videoInsets.left, videoInsets.top, videoInsets.right, videoInsets.bottom);
        sessionOverlay.setPadding(visibleBars.left, visibleBars.top, visibleBars.right, visibleBars.bottom);
        viewerControls.setPadding(Math.max(safeControls.left, cutout.left), Math.max(safeControls.top, cutout.top),
                Math.max(safeControls.right, cutout.right), Math.max(safeControls.bottom, cutout.bottom));
        fitVideo();
    }

    private void setViewerControlsOpen(boolean open) {
        if (mirror != null) {
            mirror.setImportantForAccessibility(open ? View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    : View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            mirror.setRemoteInputEnabled(live && !open && !profile.viewOnly);
        }
    }

    private void reconnectWithControl() {
        profile.viewOnly = false;
        startSession();
    }

    private void toggleFullScreen() {
        fullScreen = !fullScreen;
        updateViewerSystemBars();
        updateViewerButtons();
    }

    private void toggleViewerOrientation() {
        followRemoteOrientation = !followRemoteOrientation;
        updateViewerOrientation();
        updateViewerButtons();
    }

    private void updateViewerButtons() {
        viewerControls.setPresentation(fullScreen, followRemoteOrientation, isInMultiWindowMode());
    }

    private void updateViewerOrientation() {
        int orientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
        if (live && followRemoteOrientation && !isInMultiWindowMode() && streamWidth > 0 && streamHeight > 0) {
            orientation = streamWidth > streamHeight ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    : ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT;
        }
        if (getRequestedOrientation() != orientation) {
            setRequestedOrientation(orientation);
        }
    }

    private boolean isViewerImmersive() {
        return page == Page.SESSION && live && fullScreen && !isInMultiWindowMode();
    }

    private void updateViewerSystemBars() {
        boolean immersive = isViewerImmersive();
        View decor = getWindow().getDecorView();
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                if (immersive) {
                    controller.hide(WindowInsets.Type.systemBars());
                } else {
                    controller.show(WindowInsets.Type.systemBars());
                }
            }
        } else {
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            if (immersive) {
                flags |= View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            }
            decor.setSystemUiVisibility(flags);
        }
        decor.requestApplyInsets();
    }

    private void fitVideo() {
        if (mirror == null || streamWidth <= 0 || streamHeight <= 0) {
            return;
        }
        int availableWidth = viewport.getWidth() - viewport.getPaddingLeft() - viewport.getPaddingRight();
        int availableHeight = viewport.getHeight() - viewport.getPaddingTop() - viewport.getPaddingBottom();
        if (availableWidth <= 0 || availableHeight <= 0) {
            return;
        }
        float scale = Math.min((float) availableWidth / streamWidth, (float) availableHeight / streamHeight);
        int width = Math.max(1, Math.round(streamWidth * scale));
        int height = Math.max(1, Math.round(streamHeight * scale));
        ViewGroup.LayoutParams params = mirror.getLayoutParams();
        if (params.width != width || params.height != height) {
            params.width = width;
            params.height = height;
            mirror.setLayoutParams(params);
        }
    }

    private void showProgress(int label) {
        if (live) {
            return;
        }
        sessionMessage.removeAllViews();
        ProgressBar spinner = new ProgressBar(this);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(ui.dp(34), ui.dp(34));
        size.gravity = Gravity.CENTER_HORIZONTAL;
        sessionMessage.addView(spinner, size);
        TextView progress = ui.heading(getText(label), 23);
        progress.setGravity(Gravity.CENTER);
        progress.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.add(sessionMessage, progress, 16);
    }

    private void showLive() {
        if (live) {
            return;
        }
        live = true;
        main.removeCallbacks(connectionTimeout);
        connectionTimeout = null;
        sessionOverlay.setVisibility(View.GONE);
        updateViewerButtons();
        viewerControls.setVisibility(View.VISIBLE);
        setViewerControlsOpen(false);
        updateViewerSystemBars();
        updateViewerOrientation();
        if (!headless) {
            preferences.remember(manager, profile);
        }
    }

    private void failSession(int title, int detail, boolean managerUnavailable) {
        stopSession();
        sessionOverlay.setVisibility(View.VISIBLE);
        sessionMessage.removeAllViews();
        LinearLayout error = ui.card();
        TextView headline = ui.heading(getText(title), 23);
        headline.setTextColor(MirrorUi.ERROR);
        headline.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.add(error, headline, 0);
        ui.add(error, ui.text(getText(detail), 16, MirrorUi.SECONDARY), 8);
        if (title != R.string.mirror_invalid_options || headless) {
            ui.add(error, ui.button(getText(R.string.mirror_retry), true, view -> startSession()), 16);
        }
        if (!headless) {
            if (managerUnavailable) {
                ui.add(error, ui.button(getText(R.string.mirror_manager_edit), false,
                        view -> editManager(this::startSession)), 8);
            }
            ui.add(error, ui.button(getText(R.string.mirror_edit_session), false, view -> showSetup()), 8);
            ui.add(error, ui.button(getText(R.string.mirror_change_device), false, view -> returnToDevices()), 8);
        }
        ui.add(sessionMessage, error, 0);
        headline.announceForAccessibility(getText(title));
    }

    private void stopSession() {
        if (live) {
            live = false;
            viewerControls.setVisibility(View.GONE);
            updateViewerSystemBars();
            updateViewerOrientation();
        }
        if (connectionTimeout != null) {
            main.removeCallbacks(connectionTimeout);
            connectionTimeout = null;
        }
        if (session != null) {
            Scrcpy previous = session;
            session = null;
            previous.stop();
        }
        if (mirror != null) {
            viewport.removeView(mirror);
            mirror = null;
        }
    }

    private void returnToDevices() {
        stopSession();
        if (headless) {
            finishAndRemoveTask();
            return;
        }
        showDevices();
        if (discovery == Discovery.LOADING) {
            refreshDevices();
        }
    }

    private void setScreen(View screen) {
        FrameLayout root = new FrameLayout(this);
        root.addView(screen, new FrameLayout.LayoutParams(-1, -1));
        ui.applyWindowInsets(root);
        setContentView(root);
    }

    private void navigateBack() {
        if (page == Page.DEVICES || page == null) {
            finish();
        } else if (live && (isViewerImmersive() || viewerControls.isExpanded())) {
            viewerControls.setExpanded(!viewerControls.isExpanded());
        } else {
            returnToDevices();
        }
    }

    @Override
    public void onBackPressed() {
        navigateBack();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (live && event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE) {
            if (event.getAction() == KeyEvent.ACTION_UP) {
                navigateBack();
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus && live) {
            updateViewerSystemBars();
        }
    }

    @Override
    public void onMultiWindowModeChanged(boolean multiWindow) {
        super.onMultiWindowModeChanged(multiWindow);
        if (live) {
            updateViewerSystemBars();
            updateViewerOrientation();
            updateViewerButtons();
        }
    }

    @Override
    protected void onDestroy() {
        stopSession();
        lookups.shutdownNow();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
