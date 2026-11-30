package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import android.util.Base64;
import android.util.SparseArray;

import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * 音乐库跨设备同步：把 JSON 压缩后分块存进当前账号的「收藏」（Saved Messages），
 * 进入音乐页时自动搜索并拉取，按更新时间做整体合并（新的覆盖旧的）。
 */
public final class YunMusicSync {

    private static final String TAG = "YUNMUSIC1";
    private static final String PREFS = "yun_music_sync";
    private static final int CHUNK_SIZE = 3000;
    private static final int MAX_CHUNKS = 100;
    private static final long SYNC_INTERVAL = 30_000;

    private static final SparseArray<Runnable> uploadRunnables = new SparseArray<>();
    private static final SparseArray<Boolean> syncing = new SparseArray<>();

    private YunMusicSync() {
    }

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** 本地音乐库有修改：标记待上传，并延迟合并上传，避免连续操作产生大量消息。 */
    public static void onLocalChanged(int account) {
        if (account < 0 || !UserConfig.getInstance(account).isClientActivated()) {
            return;
        }
        prefs().edit().putBoolean("pending_" + account, true).apply();
        final Runnable old = uploadRunnables.get(account);
        if (old != null) {
            AndroidUtilities.cancelRunOnUIThread(old);
        }
        final Runnable runnable = () -> {
            uploadRunnables.remove(account);
            sync(account, null, true);
        };
        uploadRunnables.put(account, runnable);
        AndroidUtilities.runOnUIThread(runnable, 2500);
    }

    public static void sync(int account, Runnable onChanged) {
        sync(account, onChanged, false);
    }

    private static void sync(int account, Runnable onChanged, boolean force) {
        if (account < 0 || !UserConfig.getInstance(account).isClientActivated()) {
            return;
        }
        final long selfId = UserConfig.getInstance(account).getClientUserId();
        if (selfId == 0) {
            return;
        }
        if (Boolean.TRUE.equals(syncing.get(account))) {
            return;
        }
        final long now = System.currentTimeMillis();
        if (!force && now - prefs().getLong("last_" + account, 0) < SYNC_INTERVAL) {
            return;
        }
        final TLRPC.InputPeer peer = MessagesController.getInstance(account).getInputPeer(selfId);
        if (peer == null) {
            return;
        }
        syncing.put(account, true);
        final TLRPC.TL_messages_search req = new TLRPC.TL_messages_search();
        req.peer = peer;
        req.q = TAG;
        req.filter = new TLRPC.TL_inputMessagesFilterEmpty();
        req.limit = MAX_CHUNKS;
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            syncing.put(account, false);
            prefs().edit().putLong("last_" + account, System.currentTimeMillis()).apply();
            if (handleSearchResponse(account, response) && onChanged != null) {
                onChanged.run();
            }
        }));
    }

    private static boolean handleSearchResponse(int account, TLObject response) {
        if (!(response instanceof TLRPC.messages_Messages)) {
            return false;
        }
        final ArrayList<TLRPC.Message> messages = ((TLRPC.messages_Messages) response).messages;
        final ArrayList<Integer> oldIds = new ArrayList<>();
        final HashMap<Long, HashMap<Integer, String>> groups = new HashMap<>();
        final HashMap<Long, Integer> totals = new HashMap<>();
        for (int i = 0; i < messages.size(); i++) {
            final TLRPC.Message message = messages.get(i);
            if (message == null) {
                continue;
            }
            final String text = message.message;
            if (text == null || !text.startsWith(TAG + "|")) {
                continue;
            }
            oldIds.add(message.id);
            final String[] parts = text.split("\\|", 5);
            if (parts.length < 5) {
                continue;
            }
            try {
                final long ts = Long.parseLong(parts[1]);
                final int index = Integer.parseInt(parts[2]);
                final int total = Integer.parseInt(parts[3]);
                if (total <= 0 || total > MAX_CHUNKS || index < 0 || index >= total) {
                    continue;
                }
                HashMap<Integer, String> group = groups.get(ts);
                if (group == null) {
                    group = new HashMap<>();
                    groups.put(ts, group);
                }
                group.put(index, parts[4]);
                totals.put(ts, total);
            } catch (Throwable ignore) {
            }
        }

        long bestTs = -1;
        for (Map.Entry<Long, HashMap<Integer, String>> entry : groups.entrySet()) {
            final Integer total = totals.get(entry.getKey());
            if (total != null && entry.getValue().size() == total && entry.getKey() > bestTs) {
                bestTs = entry.getKey();
            }
        }
        String remoteJson = null;
        if (bestTs > 0) {
            final HashMap<Integer, String> group = groups.get(bestTs);
            final int total = totals.get(bestTs);
            final StringBuilder builder = new StringBuilder();
            boolean complete = true;
            for (int i = 0; i < total; i++) {
                final String part = group.get(i);
                if (part == null) {
                    complete = false;
                    break;
                }
                builder.append(part);
            }
            if (complete) {
                remoteJson = decompress(builder.toString());
            }
        }

        final long localTs = YunMusicStore.getUpdatedAt(account);
        if (remoteJson != null && bestTs > localTs) {
            if (YunMusicStore.importJson(account, remoteJson, bestTs)) {
                prefs().edit().putBoolean("pending_" + account, false).apply();
                return true;
            }
            return false;
        }

        final boolean pending = prefs().getBoolean("pending_" + account, false)
                || (bestTs <= 0 && YunMusicStore.hasTracks(account));
        if (pending || localTs > bestTs) {
            upload(account, oldIds);
        }
        return false;
    }

    private static void upload(int account, ArrayList<Integer> oldIds) {
        final long selfId = UserConfig.getInstance(account).getClientUserId();
        final String json = YunMusicStore.exportJson(account);
        if (selfId == 0 || TextUtils.isEmpty(json)) {
            return;
        }
        final String payload = compress(json);
        if (TextUtils.isEmpty(payload) || payload.length() > CHUNK_SIZE * MAX_CHUNKS) {
            return;
        }
        final int total = Math.max(1, (payload.length() + CHUNK_SIZE - 1) / CHUNK_SIZE);
        long ts = YunMusicStore.getUpdatedAt(account);
        if (ts <= 0) {
            ts = YunMusicStore.markUpdatedNow(account);
        }
        final long timestamp = ts;
        for (int i = 0; i < total; i++) {
            final int start = i * CHUNK_SIZE;
            final int end = Math.min(payload.length(), start + CHUNK_SIZE);
            final String text = TAG + "|" + timestamp + "|" + i + "|" + total + "|" + payload.substring(start, end);
            SendMessagesHelper.getInstance(account).sendMessage(SendMessagesHelper.SendMessageParams.of(text, selfId));
        }
        if (!oldIds.isEmpty()) {
            MessagesController.getInstance(account).deleteMessages(oldIds, null, null, selfId, 0, false, 0);
        }
        prefs().edit().putBoolean("pending_" + account, false).apply();
    }

    private static String compress(String text) {
        try {
            final ByteArrayOutputStream bos = new ByteArrayOutputStream();
            final GZIPOutputStream out = new GZIPOutputStream(bos);
            out.write(text.getBytes("UTF-8"));
            out.close();
            return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
        } catch (Throwable ignore) {
            return null;
        }
    }

    private static String decompress(String base64) {
        try {
            final byte[] data = Base64.decode(base64, Base64.NO_WRAP);
            final GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(data));
            final ByteArrayOutputStream bos = new ByteArrayOutputStream();
            final byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1) {
                bos.write(buffer, 0, read);
            }
            in.close();
            return bos.toString("UTF-8");
        } catch (Throwable ignore) {
            return null;
        }
    }
}
