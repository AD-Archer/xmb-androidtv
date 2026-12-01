package com.oso.xmbhome;

import android.service.notification.NotificationListenerService;

/**
 * Exists only so Android lets XMB see other apps' media sessions (titles, artwork, play/pause);
 * notifications themselves are ignored. Granted over ADB:
 * adb shell cmd notification allow_listener com.oso.xmbhome/com.oso.xmbhome.MediaListener
 */
public class MediaListener extends NotificationListenerService {
}
