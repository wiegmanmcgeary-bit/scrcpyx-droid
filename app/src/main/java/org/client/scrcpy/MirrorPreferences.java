package org.client.scrcpy;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

final class MirrorPreferences {
    private static final String LEGACY_MANAGER = "mirror_legacy_manager";
    private static final String RECENT_PREFIX = "mirror_recents:";
    private static final int MAX_RECENTS = 30;
    // The previous release stored these two values using generated Android resource IDs.
    private static final String LEGACY_APP = "Main:" + 0x7f05001a;
    private static final String LEGACY_ARGUMENTS = "Main:" + 0x7f050014;

    private final SharedPreferences values;

    MirrorPreferences(Context context) {
        values = context.getSharedPreferences("default", Context.MODE_PRIVATE);
        if (!values.contains(LEGACY_MANAGER)) {
            values.edit().putString(LEGACY_MANAGER, manager()).apply();
        }
    }

    String manager() {
        return values.getString(Constant.SCRCPYX_ADDR, "127.0.0.1:50051");
    }

    void setManager(String address) {
        values.edit().putString(Constant.SCRCPYX_ADDR, address).apply();
    }

    Map<String, MirrorProfile> recents(String manager) {
        Map<String, MirrorProfile> result = new LinkedHashMap<>();
        String key = RECENT_PREFIX + manager;
        try {
            JSONArray saved = new JSONArray(values.getString(key, "[]"));
            for (int i = 0; i < saved.length(); i++) {
                JSONObject item = saved.getJSONObject(i);
                MirrorProfile profile = new MirrorProfile(item.getString("id"), item.optString("name"));
                profile.viewOnly = item.optBoolean("viewOnly", false);
                profile.remoteNavigation = item.optBoolean("navigation", true);
                profile.size = item.optInt("size", profile.size);
                profile.bitrate = item.optInt("bitrate");
                profile.app = item.optString("app");
                profile.arguments = item.optString("arguments");
                result.put(profile.deviceId, profile);
            }
            if (manager.equals(MirrorProfile.managerAddress(values.getString(LEGACY_MANAGER, "")))
                    && !values.contains(key)) {
                String last = values.getString(Constant.CONTROL_REMOTE_ADDR, "");
                if (!last.isEmpty()) {
                    result.put(last, legacyProfile(last));
                }
                JSONArray history = new JSONArray(values.getString(Constant.HISTORY_LIST_KEY, "[]"));
                for (int i = 0; i < history.length(); i++) {
                    String id = history.getString(i);
                    if (!id.isEmpty() && !result.containsKey(id)) {
                        result.put(id, new MirrorProfile(id, id));
                    }
                }
            }
        } catch (JSONException error) {
            Log.w("MirrorPreferences", "Could not read recent devices", error);
        }
        return result;
    }

    private MirrorProfile legacyProfile(String deviceId) {
        MirrorProfile profile = new MirrorProfile(deviceId, deviceId);
        profile.viewOnly = values.getBoolean(Constant.CONTROL_NO, false);
        profile.remoteNavigation = values.getBoolean(Constant.CONTROL_NAV, true);
        int size = values.getInt(Constant.PREFERENCE_SPINNER_RESOLUTION, 2);
        if (size >= 0 && size < MirrorProfile.VIDEO_SIZES.length) {
            profile.size = MirrorProfile.VIDEO_SIZES[size];
        }
        profile.app = values.getString(LEGACY_APP, "");
        profile.arguments = values.getString(LEGACY_ARGUMENTS, "");
        return profile;
    }

    void remember(String manager, MirrorProfile profile) {
        Map<String, MirrorProfile> previous = recents(manager);
        previous.remove(profile.deviceId);
        JSONArray saved = new JSONArray();
        try {
            saved.put(encode(profile));
            for (MirrorProfile recent : previous.values()) {
                if (saved.length() >= MAX_RECENTS) {
                    break;
                }
                saved.put(encode(recent));
            }
            values.edit().putString(RECENT_PREFIX + manager, saved.toString()).apply();
        } catch (JSONException error) {
            Log.w("MirrorPreferences", "Could not save recent device", error);
        }
    }

    private JSONObject encode(MirrorProfile profile) throws JSONException {
        return new JSONObject().put("id", profile.deviceId).put("name", profile.name)
                .put("viewOnly", profile.viewOnly).put("navigation", profile.remoteNavigation)
                .put("size", profile.size).put("bitrate", profile.bitrate)
                .put("app", profile.app).put("arguments", profile.arguments);
    }
}
