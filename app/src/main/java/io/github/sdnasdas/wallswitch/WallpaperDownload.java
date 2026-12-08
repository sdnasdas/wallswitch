package io.github.sdnasdas.wallswitch;

import java.net.URL;

final class WallpaperDownload {

    static boolean isHttps(String value) {
        if (value == null) return false;
        try {
            URL url = new URL(value);
            return "https".equalsIgnoreCase(url.getProtocol())
                    && !url.getHost().isEmpty() && url.getUserInfo() == null;
        } catch (Exception e) {
            return false;
        }
    }
}
