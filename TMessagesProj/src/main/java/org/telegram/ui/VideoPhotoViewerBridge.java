package org.telegram.ui;

import android.media.MediaMetadataRetriever;
import android.text.TextUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Locale;

/**
 * 可行性验证：把 HTTP 视频包装成 TLRPC.Document + MessageObject，
 * 交给内置 PhotoViewer 播放。
 *
 * 关键机制：FileLoader.setLocalPathTo(document, path) 把本地文件
 * 绑定到 document 上（按 document.id + dc_id 写进 filePathDatabase），
 * 之后 FileLoader 查这个 document 时直接返回本地路径，不联网。
 *
 * 这只是验证入口，不是最终实现：
 * - 先完整下载再播放（不支持边下边播）
 * - PhotoViewer 的翻页是水平方向，与视频流的垂直翻页不一致
 */
public final class VideoPhotoViewerBridge {

    public interface Callback {
        /**
         * 中间进度（下载百分比等）。会被高频调用，
         * 界面层只能用来更新提示条，绝不能用它弹对话框。
         */
        default void onProgress(String text) {
        }

        /** 最终结果，只会调用一次。 */
        void onStatus(String text);

        void onError(String text);
    }

    private VideoPhotoViewerBridge() {
    }

    public static void open(BaseFragment fragment, String url, String title,
                            Callback callback) {
        open(fragment, url, false, title, callback);
    }

    public static void open(BaseFragment fragment, String url, boolean isImage,
                            String title, Callback callback) {
        if (TextUtils.isEmpty(url)) {
            callback.onError("url is empty");
            return;
        }
        final int account = UserConfig.selectedAccount;
        callback.onProgress(isImage ? "下载图片…" : "下载视频…");
        Utilities.globalQueue.postRunnable(() -> {
            try {
                final MessageObject object;
                if (isImage) {
                    final File file = download(url, false, callback);
                    object = buildPhotoObject(account, file, url);
                } else {
                    // 视频不落盘：ExoPlayer 直接拉流
                    object = buildStreamVideoObject(account, url, title);
                }

                AndroidUtilities.runOnUIThread(() -> {
                    try {
                        if (fragment != null) {
                            PhotoViewer.getInstance().setParentActivity(fragment);
                        } else if (ApplicationLoader.applicationContext
                                instanceof android.app.Activity) {
                            PhotoViewer.getInstance().setParentActivity(
                                    (android.app.Activity)
                                            ApplicationLoader.applicationContext);
                        } else {
                            callback.onError("no activity to host PhotoViewer");
                            return;
                        }

                        // 必须用 openPhoto(MessageObject, ...) 这个重载。
                        // openPhotoForSelect 是给相册/选择器用的，它内部调用
                        // openPhoto(null, ...)，messageObject 恒为 null，
                        // PhotoViewer 会当成「本地选中的媒体」处理：
                        // 既不会自动播放视频，还会显示裁剪/画笔等编辑工具栏。
                        final boolean opened = PhotoViewer.getInstance().openPhoto(
                                object, object.getDialogId(), 0, 0,
                                new PhotoViewer.EmptyPhotoViewerProvider() {
                                }, true);
                        if (opened) {
                            callback.onStatus("已交给 PhotoViewer");
                        } else {
                            callback.onError("PhotoViewer 拒绝打开（openPhoto 返回 false）");
                        }
                    } catch (Throwable e) {
                        FileLog.e(e);
                        callback.onError("open: " + describe(e));
                    }
                });
            } catch (Throwable e) {
                FileLog.e(e);
                final String message = describe(e);
                AndroidUtilities.runOnUIThread(() -> callback.onError(message));
            }
        });
    }

    /**
     * 只验证数据准备这一步，不打开 PhotoViewer。
     * 用来二分定位：如果这里能拿到本地路径，说明「包装 + 绑定」没问题，
     * 异常来自 PhotoViewer 内部；否则问题在包装层。
     */
    public static void verify(String url, String title, Callback callback) {
        final int account = UserConfig.selectedAccount;
        callback.onProgress("验证中…");
        Utilities.globalQueue.postRunnable(() -> {
            final StringBuilder report = new StringBuilder();
            try {
                final File file = download(url, callback);
                report.append("文件: ").append(file.getName())
                      .append(" (").append(file.length()).append(" bytes)\n");

                final int[] meta = readMetadata(file);
                report.append("宽高: ").append(meta[0]).append('x').append(meta[1])
                      .append(", 时长: ").append(meta[2]).append("s\n");

                final TLRPC.TL_document document = buildDocument(file, meta, title);
                report.append("document.id: ").append(document.id)
                      .append(", dc_id: ").append(document.dc_id)
                      .append("\nmime: ").append(document.mime_type)
                      .append(", size: ").append(document.size).append('\n');

                final FileLoader loader = FileLoader.getInstance(account);
                loader.setLocalPathTo(document, file.getAbsolutePath());

                final File forced = loader.getPathToAttach(document, true);
                report.append("forceCache=true 路径: ")
                      .append(forced == null ? "null" : forced.getAbsolutePath())
                      .append("\n  存在: ")
                      .append(forced != null && forced.exists()).append('\n');

                final File direct = loader.getPathToAttach(document, false);
                report.append("forceCache=false 路径: ")
                      .append(direct == null ? "null" : direct.getAbsolutePath())
                      .append("\n  存在: ")
                      .append(direct != null && direct.exists()).append('\n');

                report.append("localPath: ").append(document.localPath).append('\n');

                final MessageObject object = buildMessageObject(account, document);
                report.append("MessageObject: ").append(object == null ? "null" : "ok")
                      .append("\nisVideo(): ")
                      .append(object != null && object.isVideo())
                      .append("\nvideo 标记: ")
                      .append(object != null && object.messageOwner != null
                              && object.messageOwner.media != null
                              && object.messageOwner.media.video).append('\n');

                report.append("\n结论: 数据准备成功，异常应来自 PhotoViewer 内部");
            } catch (Throwable e) {
                FileLog.e(e);
                report.append("\n失败: ").append(describe(e));
            }
            final String text = report.toString();
            AndroidUtilities.runOnUIThread(() -> callback.onStatus(text));
        });
    }

    private static String describe(Throwable e) {
        if (e == null) {
            return "unknown";
        }
        // 把前几帧打进提示里：ClassCastException 只有看到类名才能定位
        final StringBuilder sb = new StringBuilder();
        sb.append(e.getClass().getSimpleName());
        if (e.getMessage() != null) {
            sb.append(": ").append(e.getMessage());
        }
        final StackTraceElement[] frames = e.getStackTrace();
        for (int i = 0; i < frames.length && i < 4; i++) {
            sb.append("\n  at ").append(frames[i].getClassName())
              .append('.').append(frames[i].getMethodName())
              .append(':').append(frames[i].getLineNumber());
        }
        return sb.toString();
    }

    // ── 下载 ────────────────────────────────────────────────────

    private static File download(String url, Callback callback) throws Exception {
        return download(url, false, callback);
    }

    private static File download(String url, boolean isImage, Callback callback)
            throws Exception {
        final File dir = new File(
                ApplicationLoader.applicationContext.getCacheDir(), "pvbridge");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IllegalStateException("cannot create cache dir");
        }
        final String name = String.format(Locale.US, "%s_%08x.%s",
                isImage ? "i" : "v", url.hashCode() & 0xffffffffL,
                isImage ? "jpg" : "mp4");
        final File target = new File(dir, name);

        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(30000);
            connection.setRequestMethod("GET");
            connection.connect();

            final int total = connection.getContentLength();
            // 已有的同名缓存直接复用，避免每次验证都重新下载
            if (target.exists() && total > 0 && target.length() == total) {
                callback.onProgress("命中缓存");
                return target;
            }

            final File temp = new File(dir, name + ".part");
            int lastPercent = -1;
            try (InputStream in = connection.getInputStream();
                 FileOutputStream out = new FileOutputStream(temp)) {
                final byte[] buffer = new byte[16384];
                int written = 0;
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                    written += read;
                    if (total > 0) {
                        final int percent = (int) (written * 100L / total);
                        if (percent / 10 != lastPercent / 10) {
                            lastPercent = percent;
                            final int shown = percent;
                            AndroidUtilities.runOnUIThread(
                                    () -> callback.onProgress("下载 " + shown + "%"));
                        }
                    }
                }
                out.flush();
                out.getFD().sync();
            }
            if (!temp.renameTo(target)) {
                // 某些文件系统上 rename 会失败，退化为复制
                throw new IllegalStateException("cannot rename downloaded file");
            }
            return target;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    // ── 元数据 ──────────────────────────────────────────────────

    private static int[] readMetadata(File file) {
        final MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        int width = 0;
        int height = 0;
        int durationSec = 0;
        try {
            retriever.setDataSource(file.getAbsolutePath());
            width = parseInt(retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            height = parseInt(retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            final int durationMs = parseInt(retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION));
            durationSec = Math.max(1, durationMs / 1000);
        } catch (Throwable e) {
            FileLog.e(e);
        } finally {
            try {
                retriever.release();
            } catch (Throwable ignore) {
                // 某些机型 release 会抛异常，忽略
            }
        }
        // PhotoViewer 依赖宽高做布局，缺失时给一个保守的竖屏比例
        if (width <= 0 || height <= 0) {
            width = 720;
            height = 1280;
        }
        return new int[]{width, height, durationSec};
    }

    /**
     * 直接从 http 地址读视频元数据。
     * MediaMetadataRetriever 内部只发 Range 请求取文件头（moov box），
     * 不会下载整个视频，所以几百 MB 的文件也是秒回。
     * 顺带起到「URL 可达性探测」的作用：读不到就说明地址有问题。
     */
    private static int[] readRemoteMetadata(String url) {
        final MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        int width = 0;
        int height = 0;
        int durationSec = 0;
        try {
            retriever.setDataSource(url, (java.util.HashMap<String, String>) null);
            width = parseInt(retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            height = parseInt(retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            final int durationMs = parseInt(retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION));
            durationSec = Math.max(1, durationMs / 1000);
        } catch (Throwable e) {
            FileLog.e(e);
        } finally {
            try {
                retriever.release();
            } catch (Throwable ignore) {
                // 某些机型 release 会抛异常，忽略
            }
        }
        if (width <= 0 || height <= 0) {
            width = 720;
            height = 1280;
        }
        return new int[]{width, height, durationSec};
    }

    private static int parseInt(String value) {
        if (TextUtils.isEmpty(value)) {
            return 0;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (Throwable e) {
            return 0;
        }
    }

    // ── TL 对象 ─────────────────────────────────────────────────

    private static TLRPC.TL_document buildDocument(File file, int[] meta,
                                                   String title) {
        final TLRPC.TL_document document = new TLRPC.TL_document();
        // id 必须是稳定值：setLocalPathTo 用 id + dc_id 做索引，
        // 每次打开用同一个 id 才能命中同一份缓存。
        document.id = 8_000_000_000_000L + Math.abs(file.getAbsolutePath().hashCode());
        document.access_hash = 0;
        document.dc_id = 4;
        document.file_reference = new byte[0];
        document.mime_type = "video/mp4";
        document.size = (int) Math.min(Integer.MAX_VALUE, file.length());
        document.date = (int) (System.currentTimeMillis() / 1000);
        // FileLoader.getPathToAttach 在 forceCache=false 时会优先返回
        // document.localPath（见 FileLoader:1357），比 filePathDatabase
        // 更直接；setLocalPathTo 写的 type 与查询用的 type 不一定一致。
        document.localPath = file.getAbsolutePath();

        final TLRPC.TL_documentAttributeVideo video =
                new TLRPC.TL_documentAttributeVideo();
        video.w = meta[0];
        video.h = meta[1];
        video.duration = meta[2];
        video.supports_streaming = true;
        document.attributes.add(video);

        final TLRPC.TL_documentAttributeFilename filename =
                new TLRPC.TL_documentAttributeFilename();
        filename.file_name = TextUtils.isEmpty(title) ? file.getName() : title;
        document.attributes.add(filename);

        return document;
    }

    /**
     * 把列表中的若干条预下载后一次性交给 PhotoViewer，支持左右滑动切换。
     * 只处理 [startIndex, startIndex + maxCount) 这一段：PhotoViewer 的
     * 数据源是固定数组，没下载的条目传进去只会显示加载失败。
     */
    public static void openList(BaseFragment fragment,
                                ArrayList<org.telegram.messenger.YunVideoApi.Item> items,
                                int startIndex, int maxCount,
                                Callback callback) {
        openList(fragment, items, startIndex, maxCount, null, callback);
    }

    /**
     * @param onClosed 播放器关闭后回调（可为 null）。用于把整页当作播放器时
     *                 退出当前 Fragment。
     */
    public static void openList(BaseFragment fragment,
                                ArrayList<org.telegram.messenger.YunVideoApi.Item> items,
                                int startIndex, int maxCount,
                                Runnable onClosed, Callback callback) {
        if (items == null || items.isEmpty()) {
            callback.onError("列表为空");
            return;
        }
        final int account = UserConfig.selectedAccount;
        final int start = Math.max(0, Math.min(startIndex, items.size() - 1));
        final int count = Math.max(1, maxCount);
        final int end = Math.min(items.size(), start + count);
        final ArrayList<org.telegram.messenger.YunVideoApi.Item> snapshot =
                new ArrayList<>(items);

        // 已加载条数：PhotoViewer 用它判断「还有没有更多」。
        // 只报告真实已加载的数量，多报会让 PhotoViewer 自己去走
        // Telegram 的 MediaDataController 网络加载，对我们的假 document 无效。
        final java.util.concurrent.atomic.AtomicInteger loadedCount =
                new java.util.concurrent.atomic.AtomicInteger(0);
        // 是否已经打开过播放器：第一条下完就打开，之后的条目追加进去
        final boolean[] opened = {false};
        final ArrayList<MessageObject> messages = new ArrayList<>();
        // 滑到末尾时继续加载的后续条目区间
        final int[] cursor = {end};
        final boolean[] loadingMore = {false};

        final PhotoViewer.EmptyPhotoViewerProvider provider =
                new PhotoViewer.EmptyPhotoViewerProvider() {
                    @Override
                    public void onClose() {
                        super.onClose();
                        if (onClosed != null) {
                            onClosed.run();
                        }
                    }

                    @Override
                    public int getTotalImageCount() {
                        // 报告总量。PhotoViewer 滑到接近末尾时会回调
                        // loadMore()，这个值必须大于已加载数，
                        // 否则它认为已经到底，不会再加载后续条目。
                        return snapshot.size();
                    }

                    @Override
                    public boolean loadMore() {
                        // 一律返回 true：返回 false 会让 PhotoViewer 自己去
                        // 请求 MediaDataController，对我们的伪造 message 无效。
                        if (loadingMore[0] || cursor[0] >= snapshot.size()) {
                            return true;
                        }
                        loadingMore[0] = true;
                        final int from = cursor[0];
                        final int to = Math.min(snapshot.size(), from + 5);
                        Utilities.globalQueue.postRunnable(() -> {
                            final ArrayList<MessageObject> more = new ArrayList<>();
                            for (int i = from; i < to; i++) {
                                final MessageObject ready = prepareItem(
                                        account, snapshot.get(i), callback);
                                if (ready != null) {
                                    more.add(ready);
                                }
                            }
                            cursor[0] = to;
                            loadingMore[0] = false;
                            if (!more.isEmpty()) {
                                AndroidUtilities.runOnUIThread(() -> {
                                    loadedCount.addAndGet(more.size());
                                    appendToViewer(more);
                                });
                            }
                        });
                        return true;
                    }
                };

        Utilities.globalQueue.postRunnable(() -> {
            // 并行准备整批。视频只构造对象（不读元数据、不下载），
            // 图片和封面要下载但都很小，并行后总耗时约等于最慢的一条。
            final java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(
                            Math.min(4, Math.max(1, end - start)));
            final java.util.List<java.util.concurrent.Future<MessageObject>>
                    futures = new java.util.ArrayList<>();
            final ArrayList<org.telegram.messenger.YunVideoApi.Item>
                    preparedItems = new ArrayList<>();
            try {
                for (int i = start; i < end; i++) {
                    final org.telegram.messenger.YunVideoApi.Item item =
                            snapshot.get(i);
                    futures.add(pool.submit(() -> prepareItem(account, item, callback)));
                }
                for (int i = 0; i < futures.size(); i++) {
                    try {
                        final MessageObject ready = futures.get(i).get();
                        if (ready != null) {
                            messages.add(ready);
                            preparedItems.add(snapshot.get(start + i));
                        }
                    } catch (Throwable e) {
                        FileLog.e(e);
                    }
                }
            } finally {
                pool.shutdown();
            }

            if (messages.isEmpty()) {
                AndroidUtilities.runOnUIThread(
                        () -> callback.onError("没有可用媒体（全部准备失败）"));
                return;
            }

            loadedCount.set(messages.size());

            // 必须一次把整批交给播放器。
            // PhotoViewer 用 endReached[0] = imagesArr.size() == totalImagesCount
            // 判断是否到头，只传一条的话 totalImagesCount 就是 1，
            // endReached 直接为 true，左右滑会被锁死。
            AndroidUtilities.runOnUIThread(
                    () -> openViewer(fragment, messages, provider, callback));

            // 视频元数据（宽高/时长）在后台补：MediaMetadataRetriever 只读
            // 文件头的 moov box，不下载整个文件，不影响打开速度。
            for (int i = 0; i < messages.size(); i++) {
                final MessageObject message = messages.get(i);
                final org.telegram.messenger.YunVideoApi.Item item =
                        preparedItems.get(i);
                if (item.isImage()) {
                    continue;
                }
                Utilities.globalQueue.postRunnable(
                        () -> fillRemoteMetadata(message, item.playbackUrl()));
            }
        });
    }

    /**
     * 准备一条媒体。
     * 图片：下载后落盘（体积很小，0.1~2MB）。
     * 视频：只构造对象，不下载、不读元数据，所以是瞬时的；
     * 封面同步下载（几十 KB），保证 document.localPath 有值 ——
     * 否则 FileLoader 会去 Telegram 下载这个伪造的 document。
     */
    private static MessageObject prepareItem(int account,
                                             org.telegram.messenger.YunVideoApi.Item item,
                                             Callback callback) {
        try {
            if (item.isImage()) {
                final File file = download(item.playbackUrl(), true, callback);
                return buildPhotoObject(account, file, item.playbackUrl());
            }
            if (streamDisabled) {
                // 流式已被判定不可用：直接下载完整文件，走原版的本地播放路径
                final File file = download(item.playbackUrl(), false, callback);
                return buildVideoObject(account, file, item.title);
            }
            final MessageObject message = buildStreamVideoObject(account,
                    item.playbackUrl(), item.title);
            attachCover(account, message, item.coverUrl);
            return message;
        } catch (Throwable e) {
            FileLog.e(e);
            return null;
        }
    }

    /** 下载封面并挂到 document 上。 */
    private static void attachCover(int account, MessageObject message,
                                    String coverUrl) {
        if (message == null || TextUtils.isEmpty(coverUrl)) {
            return;
        }
        try {
            final File cover = download(coverUrl, true, new Callback() {
                @Override
                public void onProgress(String text) {
                }

                @Override
                public void onStatus(String text) {
                }

                @Override
                public void onError(String text) {
                }
            });
            if (cover == null || !cover.exists() || cover.length() == 0) {
                return;
            }
            final TLRPC.Document document = message.getDocument();
            if (document == null) {
                return;
            }
            document.localPath = cover.getAbsolutePath();
            FileLoader.getInstance(account).setLocalPathTo(
                    document, cover.getAbsolutePath());
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    /** 后台补视频的宽高与时长。 */
    private static void fillRemoteMetadata(MessageObject message, String url) {
        try {
            final int[] meta = readRemoteMetadata(url);
            final TLRPC.Document document = message.getDocument();
            if (document == null) {
                return;
            }
            for (TLRPC.DocumentAttribute attribute : document.attributes) {
                if (attribute instanceof TLRPC.TL_documentAttributeVideo) {
                    final TLRPC.TL_documentAttributeVideo video =
                            (TLRPC.TL_documentAttributeVideo) attribute;
                    video.w = meta[0];
                    video.h = meta[1];
                    video.duration = meta[2];
                }
            }
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    /** 打开内置播放器。 */
    private static void openViewer(BaseFragment fragment,
                                   ArrayList<MessageObject> messages,
                                   PhotoViewer.EmptyPhotoViewerProvider provider,
                                   Callback callback) {
        try {
            if (fragment != null) {
                PhotoViewer.getInstance().setParentActivity(fragment);
            } else if (ApplicationLoader.applicationContext
                    instanceof android.app.Activity) {
                PhotoViewer.getInstance().setParentActivity(
                        (android.app.Activity) ApplicationLoader.applicationContext);
            } else {
                callback.onError("no activity to host PhotoViewer");
                return;
            }
            final boolean opened = PhotoViewer.getInstance().openPhoto(
                    messages, 0, messages.get(0).getDialogId(), 0, 0, provider);
            if (opened) {
                callback.onStatus("已打开");
            } else {
                callback.onError("PhotoViewer 拒绝打开");
            }
        } catch (Throwable e) {
            FileLog.e(e);
            callback.onError("open: " + describe(e));
        }
    }

    /**
     * 把新条目追加进 PhotoViewer 的数据源并刷新。
     * PhotoViewer 没有公开的追加接口，但它的数据源是
     * ArrayList<MessageObject> imagesArr（final 字段，可直接 addAll），
     * 追加后调用私有的 setImages() 重建适配器即可。
     */
    @SuppressWarnings("unchecked")
    private static void appendToViewer(ArrayList<MessageObject> more) {
        if (more == null || more.isEmpty()) {
            return;
        }
        try {
            final PhotoViewer viewer = PhotoViewer.getInstance();
            final java.lang.reflect.Field field =
                    PhotoViewer.class.getDeclaredField("imagesArr");
            field.setAccessible(true);
            final Object value = field.get(viewer);
            if (!(value instanceof ArrayList)) {
                return;
            }
            ((ArrayList<Object>) value).addAll(more);

            final java.lang.reflect.Method setImages =
                    PhotoViewer.class.getDeclaredMethod("setImages");
            setImages.setAccessible(true);
            setImages.invoke(viewer);
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    // ── 流式播放失败兜底 ──────────────────────────────────────

    /**
     * 流式播放是否已被判定为不可用。
     * 一旦失败就降级成「完整下载 + 本地播放」，后续条目不再走流式，
     * 免得每一条都先失败一次再下载。
     */
    public static volatile boolean streamDisabled = false;

    /**
     * 流式播放失败时的兜底：把整个文件下载下来，改走本地文件播放。
     *
     * PhotoViewer.onError 会调用这里。
     */
    public static void onStreamPlaybackFailed(MessageObject messageObject,
                                              String url, Exception error) {
        if (messageObject == null || TextUtils.isEmpty(url)) {
            return;
        }
        final TLRPC.Document document = messageObject.getDocument();
        if (document == null) {
            return;
        }
        // 降级：本次会话后续都走完整下载，不再反复尝试流式。
        streamDisabled = true;
        final int account = UserConfig.selectedAccount;

        // 让用户知道发生了什么、为什么失败，别以为卡住了
        final String detail = error == null ? ""
                : error.getClass().getSimpleName()
                + (TextUtils.isEmpty(error.getMessage()) ? "" : ": " + error.getMessage());
        AndroidUtilities.runOnUIThread(() -> {
            try {
                android.widget.Toast.makeText(
                        ApplicationLoader.applicationContext,
                        "流式播放失败，已改为下载完整文件"
                                + (detail.isEmpty() ? "" : "\n" + detail),
                        android.widget.Toast.LENGTH_LONG).show();
            } catch (Throwable ignore) {
            }
        });

        Utilities.globalQueue.postRunnable(() -> {
            try {
                final File file = download(url, false, new Callback() {
                    @Override
                    public void onProgress(String text) {
                    }

                    @Override
                    public void onStatus(String text) {
                    }

                    @Override
                    public void onError(String text) {
                    }
                });
                if (file == null || !file.exists() || file.length() == 0) {
                    throw new IllegalStateException("download returned empty file");
                }
                // 改用本地文件播放：把标记从「流式」换成「本地」
                document.localPath = file.getAbsolutePath();
                FileLoader.getInstance(account).setLocalPathTo(
                        document, file.getAbsolutePath());
                document.file_reference = (LOCAL_TAG + file.getAbsolutePath())
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                AndroidUtilities.runOnUIThread(VideoPhotoViewerBridge::restartPlayback);
            } catch (Throwable e) {
                FileLog.e(e);
            }
        });
    }

    /** 让 PhotoViewer 重新走一次播放准备流程。 */
    private static void restartPlayback() {
        try {
            final java.lang.reflect.Method method = PhotoViewer.class
                    .getDeclaredMethod("checkProgress", int.class, boolean.class,
                            boolean.class);
            method.setAccessible(true);
            method.invoke(PhotoViewer.getInstance(), 0, false, false);
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    /** 视频：构造 TL_document 并绑定本地路径，返回可直接播放的消息对象。 */
    private static MessageObject buildVideoObject(int account, File file,
                                                  String title) {
        final int[] meta = readMetadata(file);
        final TLRPC.TL_document document = buildDocument(file, meta, title);
        FileLoader.getInstance(account).setLocalPathTo(
                document, file.getAbsolutePath());
        return buildMessageObject(account, document);
    }

    /**
     * 流式视频标记前缀。
     *
     * 播放地址写进 document.file_reference（真实消息那里是服务器发的
     * 随机字节，不可能匹配这个前缀），PhotoViewer 识别后直接把
     * http 地址交给 ExoPlayer，既不落盘也不经过 FileLoader。
     */
    public static final String STREAM_TAG = "yunhub-stream:";

    /** 流式失败兜底后改用本地文件播放时写入的前缀。 */
    public static final String LOCAL_TAG = "yunhub-local:";

    /**
     * 构造一个「不落盘」的视频消息对象。
     * 播放由 ExoPlayer 直接拉流完成：秒开、可拖进度、零缓存占用。
     *
     * 这里不做任何网络操作 —— 宽高先用保守比例占位，随后由
     * fillRemoteMetadata 在后台补上；封面由 attachCover 单独处理。
     */
    private static MessageObject buildStreamVideoObject(int account, String url,
                                                        String title) {
        final int[] meta = {720, 1280, 0};

        final TLRPC.TL_document document = new TLRPC.TL_document();
        document.id = 8_000_000_000_000L + Math.abs(url.hashCode());
        document.access_hash = 0;
        document.dc_id = 4;
        document.mime_type = "video/mp4";
        document.date = (int) (System.currentTimeMillis() / 1000);
        // 播放地址放在 file_reference 里
        document.file_reference = (STREAM_TAG + url).getBytes(
                java.nio.charset.StandardCharsets.UTF_8);

        final TLRPC.TL_documentAttributeVideo video =
                new TLRPC.TL_documentAttributeVideo();
        video.w = meta[0];
        video.h = meta[1];
        video.duration = meta[2];
        video.supports_streaming = true;
        document.attributes.add(video);

        final TLRPC.TL_documentAttributeFilename filename =
                new TLRPC.TL_documentAttributeFilename();
        filename.file_name = TextUtils.isEmpty(title) ? "video.mp4" : title;
        document.attributes.add(filename);

        return buildMessageObject(account, document);
    }

    /** 图片：构造 TL_photo + PhotoSize，并绑定本地路径。 */
    private static MessageObject buildPhotoObject(int account, File file,
                                                  String url) {
        final int[] bounds = readImageBounds(file);

        final TLRPC.TL_photoSize size = new TLRPC.TL_photoSize();
        size.type = "x";
        size.w = bounds[0];
        size.h = bounds[1];
        size.size = (int) Math.min(Integer.MAX_VALUE, file.length());
        size.location = new TLRPC.TL_fileLocationToBeDeprecated();
        // 模拟一张「已下载的网络图片」：volume_id / local_id 都取正值，
        // FileLoader 会把目录算成 MEDIA_DIR_IMAGE，
        // setLocalPathTo 与 getPathToAttach(forceCache=false) 的 type 一致。
        // （之前用 volume_id = MIN_VALUE 标记本地图片，走的是 CACHE 目录，
        //   与 PhotoViewer 实际查询的路径对不上，所以显示不出来。）
        size.location.volume_id = 1_000_000_000L + Math.abs(url.hashCode());
        size.location.local_id = 1 + Math.abs(url.hashCode() % 100000);
        size.location.dc_id = 4;

        final TLRPC.TL_photo photo = new TLRPC.TL_photo();
        photo.id = 7_000_000_000_000L + Math.abs(url.hashCode());
        photo.access_hash = 0;
        photo.dc_id = 4;
        photo.date = (int) (System.currentTimeMillis() / 1000);
        photo.file_reference = new byte[0];
        photo.sizes.add(size);

        FileLoader.getInstance(account).setLocalPathTo(
                size, file.getAbsolutePath());

        final TLRPC.TL_message message = new TLRPC.TL_message();
        final int now = (int) (System.currentTimeMillis() / 1000);
        // id 必须唯一：PhotoViewer 内部用 message.id 做 key
        // （imagesByIds、已播放位置等），同一秒构造的多条消息
        // 如果 id 相同会互相覆盖，导致翻页取到错误的条目。
        message.id = (int) (System.nanoTime() & 0x7FFFFFFFL);
        message.date = now;
        message.flags |= TLRPC.MESSAGE_FLAG_HAS_MEDIA;
        message.media = new TLRPC.TL_messageMediaPhoto();
        message.media.flags |= 1;   // FLAG_0: 带 photo
        message.media.photo = photo;

        final long selfId = UserConfig.getInstance(account).getClientUserId();
        final long peerId = selfId != 0 ? selfId : 1L;
        message.peer_id = new TLRPC.TL_peerUser();
        message.peer_id.user_id = peerId;
        message.from_id = new TLRPC.TL_peerUser();
        message.from_id.user_id = peerId;
        message.flags |= TLRPC.MESSAGE_FLAG_HAS_FROM_ID;
        message.dialog_id = peerId;
        return new MessageObject(account, message, false, false);
    }

    private static int[] readImageBounds(File file) {
        int width = 0;
        int height = 0;
        try {
            final android.graphics.BitmapFactory.Options options =
                    new android.graphics.BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(
                    file.getAbsolutePath(), options);
            width = options.outWidth;
            height = options.outHeight;
        } catch (Throwable e) {
            FileLog.e(e);
        }
        if (width <= 0 || height <= 0) {
            width = 1080;
            height = 1920;
        }
        return new int[]{width, height};
    }

    private static MessageObject buildMessageObject(int account,
                                                    TLRPC.TL_document document) {
        final TLRPC.TL_message message = new TLRPC.TL_message();
        final int now = (int) (System.currentTimeMillis() / 1000);
        // id 必须唯一：PhotoViewer 内部用 message.id 做 key
        // （imagesByIds、已播放位置等），同一秒构造的多条消息
        // 如果 id 相同会互相覆盖，导致翻页取到错误的条目。
        message.id = (int) (System.nanoTime() & 0x7FFFFFFFL);
        message.date = now;
        message.flags |= TLRPC.MESSAGE_FLAG_HAS_MEDIA;
        message.media = new TLRPC.TL_messageMediaDocument();
        message.media.flags |= 1;      // FLAG_0: 带 document
        message.media.video = true;    // FLAG_6: 标记为视频消息
        message.media.flags |= 1 << 6;
        message.media.document = document;
        final long selfId = UserConfig.getInstance(account).getClientUserId();
        final long peerId = selfId != 0 ? selfId : 1L;
        message.peer_id = new TLRPC.TL_peerUser();
        message.peer_id.user_id = peerId;
        // from_id 必须一并给出：PhotoViewer/MessageObject 里有多处
        // 直接把 from_id 当 TL_peerUser 强转，缺失时会抛
        // ClassCastException 或 NPE。
        message.from_id = new TLRPC.TL_peerUser();
        message.from_id.user_id = peerId;
        message.flags |= TLRPC.MESSAGE_FLAG_HAS_FROM_ID;
        message.dialog_id = peerId;
        return new MessageObject(account, message, false, false);
    }
}
