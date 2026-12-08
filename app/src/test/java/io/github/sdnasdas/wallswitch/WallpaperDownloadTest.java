package io.github.sdnasdas.wallswitch;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class WallpaperDownloadTest {

    @Test
    public void acceptsOnlyHttpsWithoutCredentials() {
        assertTrue(WallpaperDownload.isHttps("https://img.haowallpaper.com/a.png"));
        assertTrue(WallpaperDownload.isHttps("HTTPS://haowallpaper.com/mobileView"));
        assertFalse(WallpaperDownload.isHttps("http://haowallpaper.com/a.png"));
        assertFalse(WallpaperDownload.isHttps("file:///sdcard/a.png"));
        assertFalse(WallpaperDownload.isHttps("javascript:alert(1)"));
        assertFalse(WallpaperDownload.isHttps("blob:https://haowallpaper.com/test"));
        assertFalse(WallpaperDownload.isHttps("https://user:pass@example.com/a.png"));
        assertFalse(WallpaperDownload.isHttps(null));
    }
}
