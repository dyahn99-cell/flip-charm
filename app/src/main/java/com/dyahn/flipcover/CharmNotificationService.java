package com.dyahn.flipcover;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.util.List;
import java.util.Locale;

/**
 * FlipCharm v8.0 Notification & Media Bridge (100% No-Root):
 *  1. Captures incoming KakaoTalk & SMS notifications for cover briefing + lockscreen-free voice reply via RemoteInput!
 *  2. Monitors active MediaSessions (Spotify / YouTube Music / Melon / Samsung Music) for cover dance mode & voice playback control!
 */
public final class CharmNotificationService extends NotificationListenerService {
    private static final String TAG = "CharmNotiBridge";
    private static volatile CharmNotificationService instance;

    public static final class IncomingMessage {
        public final String packageName;
        public final String appName;
        public final String sender;
        public final String text;
        public final long timestamp;
        public final Notification.Action replyAction;

        IncomingMessage(String packageName, String appName, String sender, String text,
                        long timestamp, Notification.Action replyAction) {
            this.packageName = packageName;
            this.appName = appName;
            this.sender = sender;
            this.text = text;
            this.timestamp = timestamp;
            this.replyAction = replyAction;
        }
    }

    private static volatile IncomingMessage latestMessage;
    private static volatile boolean musicPlaying = false;
    private static volatile String currentTrackLabel = "";

    private MediaSessionManager mediaSessionManager;
    private MediaController activeMediaController;
    private final MediaController.Callback mediaCallback = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            updateMusicStateFromController(activeMediaController);
        }

        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            updateMusicStateFromController(activeMediaController);
        }
    };

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsListener =
            this::attachBestMediaController;

    public static boolean isConnected() {
        return instance != null;
    }

    public static boolean isMusicPlaying() {
        return musicPlaying;
    }

    public static String getCurrentTrackLabel() {
        return currentTrackLabel;
    }

    public static String getLatestMessageSummary() {
        IncomingMessage m = latestMessage;
        if (m == null) return "최근에 받은 카톡이나 문자 알림이 아직 없어요.";
        long agoMin = Math.max(0L, (System.currentTimeMillis() - m.timestamp) / 60000L);
        String agoStr = (agoMin == 0L) ? "방금" : (agoMin + "분 전");
        return agoStr + " " + m.appName + "에서 " + m.sender + "님이 보낸 메시지: \"" + m.text + "\""
                + (m.replyAction != null ? " (바로 답장 가능)" : "");
    }

    public static String replyToLatestMessage(Context ctx, String replyText) {
        if (!isConnected()) {
            return "알림 접근 권한이 꺼져 있어서 답장할 수 없어요. FlipCharm 설정 탭에서 알림 접근을 켜 주세요.";
        }
        IncomingMessage m = latestMessage;
        if (m == null) return "답장할 최근 메시지가 없어요.";
        if (m.replyAction == null || m.replyAction.getRemoteInputs() == null) {
            return m.sender + "님 메시지 알림에 바로 답장 기능이 지원되지 않아요.";
        }
        if (replyText == null || replyText.trim().isEmpty()) {
            return "보낼 답장 내용이 비어 있어요.";
        }
        try {
            RemoteInput[] remoteInputs = m.replyAction.getRemoteInputs();
            Bundle bundle = new Bundle();
            for (RemoteInput ri : remoteInputs) {
                bundle.putCharSequence(ri.getResultKey(), replyText.trim());
            }
            Intent fillIn = new Intent();
            RemoteInput.addResultsToIntent(remoteInputs, fillIn, bundle);
            m.replyAction.actionIntent.send(ctx.getApplicationContext(), 0, fillIn);
            CharmMemoryStore.addXp(ctx, 10);
            Log.i(TAG, "Sent RemoteInput reply to " + m.sender + " (" + m.appName + "): " + replyText);
            return m.sender + "님께 " + m.appName + "으로 '" + replyText.trim() + "'라고 답장을 보냈습니다.";
        } catch (PendingIntent.CanceledException e) {
            Log.w(TAG, "Reply PendingIntent expired", e);
            return "알림이 이미 닫혀서 답장을 보내지 못했어요.";
        } catch (Exception e) {
            Log.e(TAG, "replyToLatestMessage failed", e);
            return "답장 전송 중 오류가 발생했습니다.";
        }
    }

    public static String controlMedia(String action) {
        CharmNotificationService svc = instance;
        if (svc == null) {
            return "알림 접근 권한이 꺼져 있어 음악을 제어할 수 없어요. 설정 탭에서 알림 접근을 켜 주세요.";
        }
        MediaController mc = svc.activeMediaController;
        if (mc == null) {
            svc.refreshActiveSessions();
            mc = svc.activeMediaController;
        }
        if (mc == null) {
            return "현재 실행 중인 음악 플레이어가 없어요.";
        }
        String a = action != null ? action.toLowerCase(Locale.ROOT).trim() : "";
        MediaController.TransportControls tc = mc.getTransportControls();
        if (a.contains("next") || a.contains("skip") || a.contains("다음")) {
            tc.skipToNext();
            return "다음 곡으로 넘겼어요!";
        } else if (a.contains("prev") || a.contains("이전")) {
            tc.skipToPrevious();
            return "이전 곡으로 돌렸어요!";
        } else if (a.contains("pause") || a.contains("stop") || a.contains("멈") || a.contains("정지")) {
            tc.pause();
            return "음악을 일시정지했어요.";
        } else if (a.contains("play") || a.contains("resume") || a.contains("재생") || a.contains("틀")) {
            tc.play();
            return "음악을 다시 재생했어요!";
        }
        return "지원하지 않는 음악 제어 명령이에요.";
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        instance = this;
        mediaSessionManager = getSystemService(MediaSessionManager.class);
        if (mediaSessionManager != null) {
            try {
                ComponentName cn = new ComponentName(this, CharmNotificationService.class);
                mediaSessionManager.addOnActiveSessionsChangedListener(sessionsListener, cn);
                refreshActiveSessions();
            } catch (Exception e) {
                Log.w(TAG, "MediaSession listener warning", e);
            }
        }
        Log.i(TAG, "CharmNotificationService connected!");
    }

    @Override
    public void onListenerDisconnected() {
        detachMediaController();
        if (mediaSessionManager != null) {
            try { mediaSessionManager.removeOnActiveSessionsChangedListener(sessionsListener); } catch (Exception ignored) {}
        }
        instance = null;
        super.onListenerDisconnected();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null || sbn.getNotification() == null) return;
        String pkg = sbn.getPackageName();
        if (pkg == null) return;

        String appName = null;
        if ("com.kakao.talk".equals(pkg)) {
            appName = "카톡";
        } else if (pkg.contains("messaging") || pkg.contains("mms") || "com.samsung.android.messaging".equals(pkg)) {
            appName = "문자";
        } else if ("org.telegram.messenger".equals(pkg) || "com.whatsapp".equals(pkg) || "jp.naver.line.android".equals(pkg)) {
            appName = "메신저";
        }
        if (appName == null) return;

        Notification notif = sbn.getNotification();
        if ((notif.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;

        Bundle extras = notif.extras;
        if (extras == null) return;
        CharSequence titleCs = extras.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence textCs = extras.getCharSequence(Notification.EXTRA_TEXT);
        String sender = titleCs != null ? titleCs.toString().trim() : "";
        String text = textCs != null ? textCs.toString().trim() : "";
        if (sender.isEmpty() || text.isEmpty()) return;

        Notification.Action replyAction = findReplyAction(notif);
        IncomingMessage msg = new IncomingMessage(pkg, appName, sender, text, System.currentTimeMillis(), replyAction);
        latestMessage = msg;
        Log.i(TAG, "Captured incoming " + appName + " from " + sender + " (canReply=" + (replyAction != null) + ")");
        CoverOverlayService.onIncomingMessagePreview(appName, sender, text);
    }

    private static Notification.Action findReplyAction(Notification notif) {
        if (notif.actions == null) return null;
        for (Notification.Action act : notif.actions) {
            if (act != null && act.getRemoteInputs() != null && act.getRemoteInputs().length > 0) {
                return act;
            }
        }
        return null;
    }

    private void refreshActiveSessions() {
        if (mediaSessionManager == null) return;
        try {
            ComponentName cn = new ComponentName(this, CharmNotificationService.class);
            List<MediaController> list = mediaSessionManager.getActiveSessions(cn);
            attachBestMediaController(list);
        } catch (Exception ignored) {}
    }

    private void attachBestMediaController(List<MediaController> controllers) {
        detachMediaController();
        if (controllers == null || controllers.isEmpty()) {
            updateMusicState(false, "");
            return;
        }
        MediaController picked = controllers.get(0);
        for (MediaController c : controllers) {
            PlaybackState ps = c.getPlaybackState();
            if (ps != null && ps.getState() == PlaybackState.STATE_PLAYING) {
                picked = c;
                break;
            }
        }
        activeMediaController = picked;
        try {
            activeMediaController.registerCallback(mediaCallback);
        } catch (Exception ignored) {}
        updateMusicStateFromController(activeMediaController);
    }

    private void detachMediaController() {
        if (activeMediaController != null) {
            try { activeMediaController.unregisterCallback(mediaCallback); } catch (Exception ignored) {}
            activeMediaController = null;
        }
    }

    private void updateMusicStateFromController(MediaController mc) {
        if (mc == null) {
            updateMusicState(false, "");
            return;
        }
        PlaybackState ps = mc.getPlaybackState();
        boolean playing = ps != null && ps.getState() == PlaybackState.STATE_PLAYING;
        MediaMetadata meta = mc.getMetadata();
        String label = "";
        if (meta != null) {
            String title = meta.getString(MediaMetadata.METADATA_KEY_TITLE);
            String artist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST);
            if (title != null && !title.trim().isEmpty()) {
                label = title.trim();
                if (artist != null && !artist.trim().isEmpty()) {
                    label += " - " + artist.trim();
                }
            }
        }
        updateMusicState(playing, label);
    }

    private void updateMusicState(boolean playing, String label) {
        boolean changed = (musicPlaying != playing) || !currentTrackLabel.equals(label);
        musicPlaying = playing;
        currentTrackLabel = label != null ? label : "";
        if (changed) {
            CoverOverlayService.onMusicStateChanged(musicPlaying, currentTrackLabel);
        }
    }
}
