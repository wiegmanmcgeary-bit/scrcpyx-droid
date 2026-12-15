package org.client.scrcpy;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

final class MirrorProfile {
    static final int[] VIDEO_SIZES = {1920, 1600, 1280, 1200, 960, 800, 640};
    static final int[] BITRATES = {0, 6_000_000, 4_000_000, 2_000_000, 1_000_000};
    private static final List<String> BASE_ARGUMENTS = Arrays.asList("3.3.3", "tunnel_forward=true",
            "send_dummy_byte=false", "video_codec=h264", "audio_codec=aac", "clipboard_autosync=false");

    final String deviceId;
    final String name;
    boolean viewOnly;
    boolean remoteNavigation = true;
    int size = 1280;
    int bitrate;
    String app = "";
    String arguments = "";

    MirrorProfile(String deviceId, String name) {
        this.deviceId = deviceId;
        this.name = name.isEmpty() ? deviceId : name;
    }

    static String managerAddress(String value) {
        try {
            URI address = URI.create("tcp://" + value.trim());
            int port = address.getPort();
            if (address.getHost() != null && address.getRawUserInfo() == null
                    && address.getRawPath().isEmpty() && address.getRawQuery() == null
                    && address.getRawFragment() == null && port != 0 && port <= 65535
                    && (port != -1 || address.getRawAuthority().equals(address.getHost()))) {
                return address.getHost() + ":" + (port == -1 ? 443 : port);
            }
        } catch (IllegalArgumentException ignored) {
            // The address field shows the supported form.
        }
        return "";
    }

    List<String> serverArguments(int width, int height, int density) {
        List<String> result = new ArrayList<>(BASE_ARGUMENTS);
        if (bitrate > 0) {
            result.add("video_bit_rate=" + bitrate);
        }
        if (!viewOnly && !arguments.trim().isEmpty()) {
            for (String argument : arguments.trim().split("\\s+")) {
                if (argument.equals("fullscreen") || argument.equals("f")) {
                    float scale = Math.min(1f, (float) size / Math.max(width, height));
                    result.add(String.format(Locale.ROOT, "new_display=%dx%d/%d",
                            Math.round(width * scale), Math.round(height * scale), Math.round(density * scale)));
                } else {
                    result.add(argument);
                }
            }
        }
        result.add("max_size=" + size);
        result.add("video=true");
        result.add("control=" + !viewOnly);
        if (viewOnly) {
            result.add("power_off_on_close=false");
        }
        return result;
    }
}
