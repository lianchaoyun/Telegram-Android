package org.telegram.messenger;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.text.TextUtils;
import android.util.LruCache;
import android.widget.ImageView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;

/**
 * 短视频数据源：直接使用自建服务里的媒体接口（数据来自 yun.resource 表）。
 * 接口：GET /api/yunhub/media?formats=video&formats=image&size&seed&page&interests
 */
public final class YunVideoApi {

    public static class Item {
        public long id;
        public String url = "";
        public String coverUrl = "";
        public String title = "";
        public String group = "";
        public String type = "video";

        public boolean isVideo() {
            return "video".equals(type);
        }

        public boolean isImage() {
            return "image".equals(type);
        }

        /** 只保留客户端能正常播放的视频容器，其余（rmvb/wmv/avi/ts 等）跳过。 */
        public boolean isSupportedVideo() {
            final String lower = url == null ? "" : url.toLowerCase();
            return lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".m4v")
                    || lower.endsWith(".webm") || lower.endsWith(".mkv");
        }

        public String playbackUrl() {
            return absolute(url);
        }

        public String coverFull() {
            return absolute(TextUtils.isEmpty(coverUrl) ? url : coverUrl);
        }

        public String toJson() {
            try {
                final JSONObject object = new JSONObject();
                object.put("id", id);
                object.put("url", url);
                object.put("cover", coverUrl);
                object.put("title", title);
                object.put("group", group);
                object.put("type", type);
                return object.toString();
            } catch (Throwable ignore) {
                return "{}";
            }
        }

        public static Item fromJson(JSONObject object) {
            final Item item = new Item();
            item.id = object.optLong("id");
            item.url = clean(object.optString("url", ""));
            item.coverUrl = clean(object.optString("cover_url", clean(object.optString("cover", ""))));
            item.title = clean(object.optString("title", ""));
            item.group = clean(object.optString("group_name", clean(object.optString("group", ""))));
            item.type = clean(object.optString("type", "video"));
            if (TextUtils.isEmpty(item.type)) {
                item.type = "video";
            }
            return item;
        }

        private static String clean(String value) {
            if (value == null || "null".equalsIgnoreCase(value)) {
                return "";
            }
            return value;
        }
    }

    public interface Callback {
        void onResult(ArrayList<Item> items, int seed, boolean error);
    }

    private static String absolute(String path) {
        if (TextUtils.isEmpty(path)) {
            return "";
        }
        if (path.startsWith("http://") || path.startsWith("https://")) {
            return path;
        }
        return YunPrefs.getVideoBaseUrl() + path;
    }

    /**
     * 独立的网络线程池。
     *
     * 不能用 Utilities.globalQueue：那是单线程串行队列，一个慢请求会把
     * 后面的列表加载、封面下载、PhotoViewer 的进度判断全部堵在队里，
     * 表现为一直转圈加载不出来。
     */
    private static final java.util.concurrent.ExecutorService networkPool =
            java.util.concurrent.Executors.newFixedThreadPool(3);

    /** 最近一次列表请求的失败原因，供界面显示和排查。 */
    public static volatile String lastError;

    /** 最近一次请求实际走的网络（wifi / default），供界面诊断显示。 */
    public static volatile String lastUsedNetwork;

    /**
     * 打开一个只走局域网（WiFi）的连接。
     *
     * Telegram 连不上服务器时，系统可能把 WiFi 判为「受限网络」，
     * 部分 ROM 会顺手把 App 流量切到移动数据。一旦切走，
     * 192.168.x.x 就完全不可达 —— 表现就是「视频列表加载不出来，
     * 但浏览器访问同一地址正常」。
     *
     * 这里显式绑定到 WiFi 网络，绕开系统的互联网可用性判断。
     * 绑定网络后不会使用系统代理，所以不必再设 Proxy.NO_PROXY。
     */
    public static HttpURLConnection openLanConnection(String url) throws Exception {
        try {
            final android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager) org.telegram.messenger
                            .ApplicationLoader.applicationContext.getSystemService(
                                    android.content.Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                for (final android.net.Network network : cm.getAllNetworks()) {
                    final android.net.NetworkCapabilities caps =
                            cm.getNetworkCapabilities(network);
                    if (caps != null && caps.hasTransport(
                            android.net.NetworkCapabilities.TRANSPORT_WIFI)) {
                        lastUsedNetwork = "wifi";
                        return (HttpURLConnection) network.openConnection(new URL(url));
                    }
                }
                lastUsedNetwork = "default(无 WiFi 网络)";
            } else {
                lastUsedNetwork = "default(无 ConnectivityManager)";
            }
        } catch (Throwable e) {
            FileLog.e(e);
            lastUsedNetwork = "default(" + e.getClass().getSimpleName() + ")";
        }
        // 没有 WiFi 网络时退回默认网络，并强制不走代理
        return (HttpURLConnection) new URL(url)
                .openConnection(java.net.Proxy.NO_PROXY);
    }

    public static void fetch(int seed, int page, int size, String interest, Callback callback) {
        final int requestSeed = seed;
        final int requestPage = page;
        final int requestSize = size;
        final String requestInterest = interest;
        networkPool.execute(() -> {
            ArrayList<Item> result = new ArrayList<>();
            int outSeed = requestSeed;
            boolean error = false;
            HttpURLConnection connection = null;
            try {
                StringBuilder url = new StringBuilder(YunPrefs.getVideoBaseUrl())
                        .append("/api/yunhub/media?formats=video&formats=image")
                        .append("&size=").append(requestSize)
                        .append("&page=").append(requestPage)
                        .append("&seed=").append(Math.max(0, requestSeed));
                if (!TextUtils.isEmpty(requestInterest)) {
                    url.append("&interests=").append(URLEncoder.encode(requestInterest, "UTF-8"));
                }
                // 绑定 WiFi 网络 + 不走代理：局域网请求不该受
                // Telegram 连接状态、系统受限网络判断、代理设置影响。
                lastUsedNetwork = "wifi-bound";
                connection = openLanConnection(url.toString());
                connection.setConnectTimeout(4000);
                connection.setReadTimeout(8000);
                connection.setRequestMethod("GET");
                final InputStream in = connection.getInputStream();
                final String body = readFully(in);
                in.close();
                final JSONObject response = new JSONObject(body);
                if (response.optInt("errcode", -1) == 0) {
                    if (response.has("seed")) {
                        outSeed = response.optInt("seed", requestSeed);
                    }
                    final JSONArray data = response.optJSONArray("data");
                    if (data != null) {
                        for (int i = 0; i < data.length(); i++) {
                            final JSONObject object = data.optJSONObject(i);
                            if (object == null) {
                                continue;
                            }
                            final Item item = Item.fromJson(object);
                            if (item.isImage()) {
                                result.add(item);
                            } else if (item.isVideo() && item.isSupportedVideo()) {
                                result.add(item);
                            }
                        }
                    }
                } else {
                    error = true;
                }
            } catch (Throwable e) {
                FileLog.e(e);
                lastError = e.getClass().getSimpleName()
                        + (TextUtils.isEmpty(e.getMessage())
                            ? "" : ": " + e.getMessage());
                error = true;
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
            final ArrayList<Item> finalResult = result;
            final int finalSeed = outSeed;
            final boolean finalError = error;
            AndroidUtilities.runOnUIThread(() -> callback.onResult(finalResult, finalSeed, finalError));
        });
    }

    private static String readFully(InputStream in) throws Exception {
        final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        final byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
        return out.toString("UTF-8");
    }

    // ── 封面图片加载 ──────────────────────────────────────────────

    private static final LruCache<String, Bitmap> imageCache = new LruCache<String, Bitmap>(24 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };

    public static void loadImage(String url, ImageView view) {
        if (view == null) {
            return;
        }
        if (TextUtils.isEmpty(url)) {
            view.setImageDrawable(null);
            return;
        }
        final Bitmap cached = imageCache.get(url);
        if (cached != null) {
            view.setTag(url);
            view.setImageBitmap(cached);
            return;
        }
        view.setTag(url);
        view.setImageDrawable(null);
        networkPool.execute(() -> {
            final Bitmap bitmap = downloadBitmap(url);
            if (bitmap == null) {
                return;
            }
            imageCache.put(url, bitmap);
            AndroidUtilities.runOnUIThread(() -> {
                if (url.equals(view.getTag())) {
                    view.setImageBitmap(bitmap);
                }
            });
        });
    }

    private static Bitmap downloadBitmap(String url) {
        HttpURLConnection connection = null;
        try {
            connection = openLanConnection(url);
            connection.setConnectTimeout(6000);
            connection.setReadTimeout(10000);
            connection.setRequestMethod("GET");
            final InputStream in = connection.getInputStream();
            final BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(in, null, bounds);
            in.close();

            int sample = 1;
            final int maxSide = Math.max(bounds.outWidth, bounds.outHeight);
            while (maxSide / sample > 1600) {
                sample *= 2;
            }

            connection.disconnect();
            connection = openLanConnection(url);
            connection.setConnectTimeout(6000);
            connection.setReadTimeout(10000);
            final InputStream in2 = connection.getInputStream();
            final BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sample;
            final Bitmap bitmap = BitmapFactory.decodeStream(in2, null, options);
            in2.close();
            return bitmap;
        } catch (Throwable ignore) {
            return null;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }
}
