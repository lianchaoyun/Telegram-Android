package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import android.util.SparseArray;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;

/**
 * 音乐 tab 的本地数据：分类和分类中的歌曲。
 * 按账号隔离存储在 yun_music 里（data_<account>），不改 Telegram 自己的数据库和配置。
 * 歌曲只记录 dialogId + messageId，显示/播放时再从本地消息库解析。
 * 数据带更新时间戳，配合 YunMusicSync 在「收藏」里做跨设备同步。
 */
public final class YunMusicStore {

    public static final String CATEGORY_DEFAULT = "default";
    public static final String CATEGORY_DEFAULT_NAME = "默认分类";

    public static class Category {
        public final String id;
        public final String name;

        public Category(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    public static class Track {
        public final long dialogId;
        public final int messageId;
        public final String categoryId;
        public final long addedAt;

        public Track(long dialogId, int messageId, String categoryId, long addedAt) {
            this.dialogId = dialogId;
            this.messageId = messageId;
            this.categoryId = categoryId;
            this.addedAt = addedAt;
        }

        public String key() {
            return dialogId + ":" + messageId;
        }
    }

    private static class State {
        final ArrayList<Category> categories = new ArrayList<>();
        final ArrayList<Track> tracks = new ArrayList<>();
        long updatedAt;
        int version;
        boolean loaded;
    }

    private static final Object lock = new Object();
    private static final SparseArray<State> states = new SparseArray<>();

    private YunMusicStore() {
    }

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("yun_music", Context.MODE_PRIVATE);
    }

    private static String key(int account) {
        return "data_" + account;
    }

    private static State state(int account) {
        State state = states.get(account);
        if (state == null) {
            state = new State();
            load(account, state);
            states.put(account, state);
        }
        return state;
    }

    private static void load(int account, State state) {
        try {
            final String raw = prefs().getString(key(account), null);
            if (!TextUtils.isEmpty(raw)) {
                parse(raw, state);
            }
        } catch (Throwable ignore) {
        }
        ensureDefaultCategory(state);
        state.version = 1;
        state.loaded = true;
    }

    private static void parse(String raw, State state) throws Exception {
        final JSONObject object = new JSONObject(raw);
        state.updatedAt = object.optLong("ts", 0);
        final JSONArray categoriesArray = object.optJSONArray("categories");
        if (categoriesArray != null) {
            for (int i = 0; i < categoriesArray.length(); i++) {
                final JSONObject item = categoriesArray.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                final String id = item.optString("id");
                final String name = item.optString("name");
                if (!TextUtils.isEmpty(id) && !TextUtils.isEmpty(name)) {
                    state.categories.add(new Category(id, name));
                }
            }
        }
        final JSONArray tracksArray = object.optJSONArray("tracks");
        if (tracksArray != null) {
            for (int i = 0; i < tracksArray.length(); i++) {
                final JSONObject item = tracksArray.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                final long dialogId = item.optLong("d");
                final int messageId = item.optInt("m");
                final String categoryId = item.optString("c", CATEGORY_DEFAULT);
                if (dialogId != 0 && messageId != 0) {
                    state.tracks.add(new Track(dialogId, messageId, categoryId, item.optLong("t")));
                }
            }
        }
    }

    private static void ensureDefaultCategory(State state) {
        boolean hasDefault = false;
        for (int i = 0; i < state.categories.size(); i++) {
            if (CATEGORY_DEFAULT.equals(state.categories.get(i).id)) {
                hasDefault = true;
                break;
            }
        }
        if (!hasDefault) {
            state.categories.add(0, new Category(CATEGORY_DEFAULT, CATEGORY_DEFAULT_NAME));
        }
    }

    private static JSONObject toJson(State state) throws Exception {
        final JSONObject object = new JSONObject();
        object.put("ts", state.updatedAt);
        final JSONArray categoriesArray = new JSONArray();
        for (int i = 0; i < state.categories.size(); i++) {
            final JSONObject item = new JSONObject();
            item.put("id", state.categories.get(i).id);
            item.put("name", state.categories.get(i).name);
            categoriesArray.put(item);
        }
        object.put("categories", categoriesArray);
        final JSONArray tracksArray = new JSONArray();
        for (int i = 0; i < state.tracks.size(); i++) {
            final Track track = state.tracks.get(i);
            final JSONObject item = new JSONObject();
            item.put("d", track.dialogId);
            item.put("m", track.messageId);
            item.put("c", track.categoryId);
            item.put("t", track.addedAt);
            tracksArray.put(item);
        }
        object.put("tracks", tracksArray);
        return object;
    }

    private static void persist(int account, State state) {
        try {
            prefs().edit().putString(key(account), toJson(state).toString()).apply();
        } catch (Throwable ignore) {
        }
    }

    private static void save(int account, State state) {
        state.updatedAt = System.currentTimeMillis();
        persist(account, state);
        state.version++;
        YunMusicSync.onLocalChanged(account);
    }

    /** 导出当前音乐库 JSON，供跨设备同步使用。 */
    public static String exportJson(int account) {
        synchronized (lock) {
            try {
                return toJson(state(account)).toString();
            } catch (Throwable ignore) {
                return null;
            }
        }
    }

    /** 最近一次修改时间，用于跨设备合并时判断新旧。 */
    public static long getUpdatedAt(int account) {
        synchronized (lock) {
            return state(account).updatedAt;
        }
    }

    /** 老数据没有时间戳时，上传前补一个，避免云端数据被判定为无效。 */
    public static long markUpdatedNow(int account) {
        synchronized (lock) {
            final State state = state(account);
            state.updatedAt = System.currentTimeMillis();
            persist(account, state);
            return state.updatedAt;
        }
    }

    public static boolean hasTracks(int account) {
        synchronized (lock) {
            return !state(account).tracks.isEmpty();
        }
    }

    /** 用云端数据替换本地音乐库（不触发上传，避免回环）。 */
    public static boolean importJson(int account, String raw, long updatedAt) {
        if (TextUtils.isEmpty(raw)) {
            return false;
        }
        synchronized (lock) {
            try {
                final State parsed = new State();
                parse(raw, parsed);
                ensureDefaultCategory(parsed);
                parsed.updatedAt = updatedAt;
                final State old = states.get(account);
                parsed.version = old == null ? 1 : old.version + 1;
                parsed.loaded = true;
                states.put(account, parsed);
                persist(account, parsed);
                return true;
            } catch (Throwable ignore) {
                return false;
            }
        }
    }

    public static int getVersion(int account) {
        synchronized (lock) {
            return state(account).version;
        }
    }

    public static ArrayList<Category> getCategories(int account) {
        synchronized (lock) {
            return new ArrayList<>(state(account).categories);
        }
    }

    public static String getCategoryName(int account, String categoryId) {
        synchronized (lock) {
            final State state = state(account);
            for (int i = 0; i < state.categories.size(); i++) {
                if (state.categories.get(i).id.equals(categoryId)) {
                    return state.categories.get(i).name;
                }
            }
            return CATEGORY_DEFAULT_NAME;
        }
    }

    public static String createCategory(int account, String name) {
        synchronized (lock) {
            final State state = state(account);
            name = name == null ? "" : name.trim();
            if (TextUtils.isEmpty(name)) {
                return null;
            }
            final String id = "c" + System.currentTimeMillis();
            state.categories.add(new Category(id, name));
            save(account, state);
            return id;
        }
    }

    public static boolean renameCategory(int account, String categoryId, String name) {
        synchronized (lock) {
            final State state = state(account);
            name = name == null ? "" : name.trim();
            if (TextUtils.isEmpty(name)) {
                return false;
            }
            for (int i = 0; i < state.categories.size(); i++) {
                if (state.categories.get(i).id.equals(categoryId)) {
                    state.categories.set(i, new Category(categoryId, name));
                    save(account, state);
                    return true;
                }
            }
            return false;
        }
    }

    public static void deleteCategory(int account, String categoryId) {
        synchronized (lock) {
            final State state = state(account);
            if (CATEGORY_DEFAULT.equals(categoryId)) {
                return;
            }
            for (int i = state.categories.size() - 1; i >= 0; i--) {
                if (state.categories.get(i).id.equals(categoryId)) {
                    state.categories.remove(i);
                    break;
                }
            }
            for (int i = 0; i < state.tracks.size(); i++) {
                final Track track = state.tracks.get(i);
                if (categoryId.equals(track.categoryId)) {
                    state.tracks.set(i, new Track(track.dialogId, track.messageId, CATEGORY_DEFAULT, track.addedAt));
                }
            }
            save(account, state);
        }
    }

    public static void addTrack(int account, String categoryId, long dialogId, int messageId) {
        synchronized (lock) {
            final State state = state(account);
            boolean exists = false;
            for (int i = 0; i < state.categories.size(); i++) {
                if (state.categories.get(i).id.equals(categoryId)) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                categoryId = CATEGORY_DEFAULT;
            }
            for (int i = 0; i < state.tracks.size(); i++) {
                final Track track = state.tracks.get(i);
                if (track.dialogId == dialogId && track.messageId == messageId) {
                    if (!categoryId.equals(track.categoryId)) {
                        state.tracks.set(i, new Track(dialogId, messageId, categoryId, track.addedAt));
                        save(account, state);
                    }
                    return;
                }
            }
            state.tracks.add(new Track(dialogId, messageId, categoryId, System.currentTimeMillis()));
            save(account, state);
        }
    }

    public static boolean removeTrack(int account, long dialogId, int messageId) {
        synchronized (lock) {
            final State state = state(account);
            for (int i = 0; i < state.tracks.size(); i++) {
                final Track track = state.tracks.get(i);
                if (track.dialogId == dialogId && track.messageId == messageId) {
                    state.tracks.remove(i);
                    save(account, state);
                    return true;
                }
            }
            return false;
        }
    }

    public static String getTrackCategoryId(int account, long dialogId, int messageId) {
        synchronized (lock) {
            final State state = state(account);
            for (int i = 0; i < state.tracks.size(); i++) {
                final Track track = state.tracks.get(i);
                if (track.dialogId == dialogId && track.messageId == messageId) {
                    return track.categoryId;
                }
            }
            return null;
        }
    }

    public static ArrayList<Track> getTracks(int account, String categoryId) {
        synchronized (lock) {
            final State state = state(account);
            final ArrayList<Track> result = new ArrayList<>();
            for (int i = 0; i < state.tracks.size(); i++) {
                final Track track = state.tracks.get(i);
                if (categoryId.equals(track.categoryId)) {
                    result.add(track);
                }
            }
            return result;
        }
    }

    public static int getCategoryCount(int account, String categoryId) {
        synchronized (lock) {
            final State state = state(account);
            int count = 0;
            for (int i = 0; i < state.tracks.size(); i++) {
                if (categoryId.equals(state.tracks.get(i).categoryId)) {
                    count++;
                }
            }
            return count;
        }
    }
}
