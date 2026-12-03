package org.telegram.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.PagerSnapHelper;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.messenger.YunVideoApi;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.CombinedDrawable;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.ActionBar.SimpleTextView;
import org.telegram.ui.Components.PlayPauseDrawable;
import org.telegram.ui.Components.VideoPlayer;
import org.telegram.ui.Components.VideoPlayerSeekBar;

import java.util.ArrayList;
import java.util.Locale;

/**
 * 短视频信息流：竖向整屏切换，视频自动播放、图片直接展示。
 * random 模式：每次进入随机 seed；ordered 模式：从挑选页按列表顺序继续。
 */
public class VideoFeedActivity extends BaseFragment {

    private static final int MENU_LIST = 1;
    private static final int MENU_REFRESH = 2;
    private static final int MENU_BROWSER = 3;
    private static final int MENU_COPY = 4;
    /** 验证用：把当前视频交给内置 PhotoViewer 播放。 */
    private static final int MENU_PV = 5;
    /** 验证用：只检查数据准备（下载/包装/绑定），不打开 PhotoViewer。 */
    private static final int MENU_VERIFY = 6;

    private final boolean hasMainTabs;
    private final boolean pushed;
    private final boolean orderedMode;
    private final String interest;
    private final int startIndex;

    private int seed;
    private int nextPage;
    private boolean loading;
    private boolean ended;

    /** 全局静音状态，切换页面保持一致。 */
    private boolean muted;

    private final ArrayList<YunVideoApi.Item> items = new ArrayList<>();
    /** 当前存活的页面（含已滚出屏幕但尚未被回收的），用于统一暂停/释放播放器。 */
    private final ArrayList<VideoPageView> livePages = new ArrayList<>();
    /** updateActivePage 的固定 Runnable，配合 removeCallbacks 做去重。 */
    private final Runnable updateActiveRunnable = this::updateActivePage;

    private RecyclerView listView;
    private LinearLayoutManager layoutManager;
    private PagerSnapHelper snapHelper;
    private Adapter adapter;
    private ProgressBar loadingView;
    private TextView emptyView;
    private ActionBarMenuItem menuItem;
    private YunVideoApi.Item activeItem;
    /** 当前页在 items 中的位置，交给 PhotoViewer 做起始索引。 */
    private int activeIndex;
    /** 打开 PhotoViewer 时预下载的条数（含当前条）。 */
    private static final int PRELOAD_COUNT = 5;

    public VideoFeedActivity() {
        this(null);
    }

    public VideoFeedActivity(Bundle args) {
        super(args);
        hasMainTabs = args != null && args.getBoolean("hasMainTabs", false);
        pushed = args != null && args.getBoolean("pushed", false);
        orderedMode = args != null && args.getBoolean("ordered", false);
        interest = args != null ? args.getString("interest", null) : null;
        seed = args != null ? args.getInt("seed", 0) : 0;
        startIndex = args != null ? args.getInt("startIndex", 0) : 0;
        nextPage = args != null ? args.getInt("nextPage", 0) : 0;
        final String itemsJson = args != null ? args.getString("items", null) : null;
        if (!TextUtils.isEmpty(itemsJson)) {
            try {
                final JSONArray array = new JSONArray(itemsJson);
                for (int i = 0; i < array.length(); i++) {
                    final JSONObject object = array.optJSONObject(i);
                    if (object != null) {
                        items.add(YunVideoApi.Item.fromJson(object));
                    }
                }
            } catch (Throwable ignore) {
            }
        }
    }

    @Override
    public View createView(Context context) {
        actionBar.setAllowOverlayTitle(true);
        actionBar.setOccupyStatusBar(true);
        // 不能设成 TRANSPARENT：overlay 模式下 ActionBarLayout 会保留上一层
        // Fragment 的 ActionBar，背景全透明时那层的标题和菜单按钮会直接透出来
        // （表现为「能看到后面的标题和按钮」，以及标题旁边多出来的半个字）。
        // 用半透明黑既遮挡下层，又不至于在视频上压出突兀的黑条。
        actionBar.setBackgroundColor(0xB3000000);
        actionBar.setTitleColor(Color.WHITE);
        actionBar.setItemsColor(Color.WHITE, false);
        actionBar.setTitle("视频");
        // 显式清空 subtitle：ActionBarLayout 在 overlay 模式下会把上一个
        // Fragment 的 subtitle 残留下来，和标题并排显示成「X 视频」。
        actionBar.setSubtitle(null);
        actionBar.setSubtitleColor(Color.TRANSPARENT);
        if (!hasMainTabs || pushed) {
            actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        }
        menuItem = actionBar.createMenu().addItem(10, R.drawable.ic_ab_other);
        menuItem.addSubItem(MENU_LIST, R.drawable.msg_actions, "列表");
        if (!orderedMode) {
            menuItem.addSubItem(MENU_REFRESH, R.drawable.ic_ab_other, "换一批");
        }
        menuItem.addSubItem(MENU_BROWSER, R.drawable.msg_openin, "浏览器打开");
        menuItem.addSubItem(MENU_COPY, R.drawable.msg_copy, "复制链接");
        // 验证入口：传给内置 PhotoViewer，用来确认「HTTP 视频能否复用原版播放器」
        menuItem.addSubItem(MENU_PV, R.drawable.msg_media, "用原版播放器打开");
        menuItem.addSubItem(MENU_VERIFY, R.drawable.msg_info, "验证数据准备(不打开)");
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == MENU_LIST) {
                    if (pushed) {
                        finishFragment();
                    } else {
                        showPicker();
                    }
                } else if (id == MENU_REFRESH) {
                    refresh();
                } else if (id == MENU_BROWSER) {
                    openActiveInBrowser();
                } else if (id == MENU_COPY) {
                    copyActiveLink();
                } else if (id == MENU_PV) {
                    openInPhotoViewer();
                } else if (id == MENU_VERIFY) {
                    verifyPhotoViewerData();
                }
            }
        });

        final FrameLayout container = new FrameLayout(context);
        container.setBackgroundColor(Color.BLACK);
        if (hasMainTabs && !pushed) {
            container.setPadding(0, AndroidUtilities.dp(56) + AndroidUtilities.statusBarHeight, 0, 0);
        }

        listView = new RecyclerView(context);
        layoutManager = new LinearLayoutManager(context);
        listView.setLayoutManager(layoutManager);
        listView.setAdapter(adapter = new Adapter(context));
        listView.setBackgroundColor(Color.BLACK);
        snapHelper = new PagerSnapHelper();
        snapHelper.attachToRecyclerView(listView);
        listView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    updateActivePage();
                    maybeLoadMore();
                }
            }
        });
        container.addView(listView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        loadingView = new ProgressBar(context);
        loadingView.getIndeterminateDrawable().setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN);
        container.addView(loadingView, LayoutHelper.createFrame(
                LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER));

        emptyView = new TextView(context);
        emptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        emptyView.setTextColor(0xFFAAAAAA);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setVisibility(View.GONE);
        container.addView(emptyView, LayoutHelper.createFrame(
                LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER));

        fragmentView = container;
        if (items.isEmpty()) {
            loadingView.setVisibility(View.VISIBLE);
            loadFirstPage();
        } else {
            loadingView.setVisibility(View.GONE);
            restoreInitialPosition();
        }
        return fragmentView;
    }

    private void restoreInitialPosition() {
        listView.post(() -> {
            if (startIndex > 0 && startIndex < items.size()) {
                layoutManager.scrollToPositionWithOffset(startIndex, 0);
            }
            listView.removeCallbacks(updateActiveRunnable);
            listView.post(updateActiveRunnable);
        });
    }

    private void loadFirstPage() {
        if (loading) {
            return;
        }
        loading = true;
        YunVideoApi.fetch(seed, 0, 20, interest, (list, outSeed, error) -> {
            loading = false;
            if (loadingView != null) {
                loadingView.setVisibility(View.GONE);
            }
            if (adapter == null) {
                return;
            }
            seed = outSeed;
            nextPage = 1;
            items.clear();
            if (!error) {
                items.addAll(list);
            }
            adapter.notifyDataSetChanged();
            ended = list.isEmpty();
            updateEmptyView(error);
            if (!items.isEmpty()) {
                listView.post(() -> {
                    if (startIndex > 0 && startIndex < items.size()) {
                        layoutManager.scrollToPositionWithOffset(startIndex, 0);
                    }
                    listView.removeCallbacks(updateActiveRunnable);
                    listView.post(updateActiveRunnable);
                });
                AndroidUtilities.runOnUIThread(this::updateActivePage, 500);
                // 数据一到就直接进内置播放器：列表只是数据入口，
                // 真正的播放/浏览全部由 PhotoViewer 负责。
                AndroidUtilities.runOnUIThread(this::autoOpenPhotoViewer, 600);
            }
        });
    }

    private void loadMore() {
        if (loading || ended) {
            return;
        }
        loading = true;
        YunVideoApi.fetch(seed, nextPage, 20, interest, (list, outSeed, error) -> {
            loading = false;
            if (adapter == null || items.isEmpty()) {
                return;
            }
            if (error || list.isEmpty()) {
                ended = true;
                return;
            }
            final int start = items.size();
            items.addAll(list);
            adapter.notifyItemRangeInserted(start, list.size());
            nextPage++;
        });
    }

    private void maybeLoadMore() {
        if (layoutManager == null) {
            return;
        }
        final int last = layoutManager.findLastVisibleItemPosition();
        if (last >= items.size() - 3) {
            loadMore();
        }
    }

    private void refresh() {
        seed = 0;
        nextPage = 0;
        ended = false;
        items.clear();
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
        updateEmptyView(false);
        if (loadingView != null) {
            loadingView.setVisibility(View.VISIBLE);
        }
        loadFirstPage();
    }

    private void showPicker() {
        final Bundle args = new Bundle();
        args.putBoolean("hasMainTabs", hasMainTabs);
        if (!TextUtils.isEmpty(interest)) {
            args.putString("interest", interest);
        }
        presentFragment(new VideoPickerActivity(args));
    }

    private void updateEmptyView(boolean error) {
        if (emptyView == null) {
            return;
        }
        if (items.isEmpty()) {
            emptyView.setText(error ? "加载失败，点右上角「换一批」重试" : "暂无内容");
            emptyView.setVisibility(View.VISIBLE);
        } else {
            emptyView.setVisibility(View.GONE);
        }
    }

    private void updateActivePage() {
        if (listView == null || snapHelper == null || layoutManager == null) {
            return;
        }
        final View snap = snapHelper.findSnapView(layoutManager);
        if (snap != null) {
            final int position = layoutManager.getPosition(snap);
            if (position >= 0 && position < items.size()) {
                activeItem = items.get(position);
                activeIndex = position;
            }
        }
        // 必须先遍历 livePages 全部停掉，而不是只看 listView 的可见子 View：
        // 已滚出屏幕但还没被回收的页面不在 getChildAt 里，
        // 它们的播放器会一直保持 active 并继续出声
        // （表现为「刷了几个视频，声音还是第一个视频的」）。
        for (int i = 0; i < livePages.size(); i++) {
            final VideoPageView page = livePages.get(i);
            if (page != snap) {
                page.setActive(false);
            }
        }
        if (snap instanceof VideoPageView) {
            ((VideoPageView) snap).setActive(true);
        }
    }

    private void openActiveInBrowser() {
        if (activeItem != null && getParentActivity() != null) {
            Browser.openUrlInSystemBrowser(getParentActivity(), activeItem.playbackUrl());
        }
    }

    /** PhotoViewer 验证是否正在进行，避免重复点击叠出多个任务。 */
    private boolean pvBusy;
    /** 本次进入页面是否已自动打开过 PhotoViewer，避免返回后又被弹出来。 */
    private boolean autoOpened;

    /** 数据加载完成后自动进入内置播放器（形态 B：列表仅作数据入口）。 */
    private void autoOpenPhotoViewer() {
        if (autoOpened || pvBusy || items.isEmpty() || activeItem == null) {
            return;
        }
        autoOpened = true;
        openInPhotoViewer();
    }

    /** 验证入口：把当前视频包装成 TL 对象交给内置 PhotoViewer。 */
    private void openInPhotoViewer() {
        if (activeItem == null || pvBusy) {
            return;
        }
        // 交给 PhotoViewer 前先停掉列表里的播放器，
        // 否则两个播放器会同时出声。
        pauseAllPlayers();
        pvBusy = true;
        // 预下载当前条及后面几条，一次性交给 PhotoViewer，
        // 这样可以像原版一样左右滑动浏览。
        VideoPhotoViewerBridge.openList(this, items, activeIndex, PRELOAD_COUNT,
                new VideoPhotoViewerBridge.Callback() {
                    @Override
                    public void onProgress(String text) {
                        // 进度高频回调，只能 Toast，不能弹框
                        showShortToast(text);
                    }

                    @Override
                    public void onStatus(String text) {
                        pvBusy = false;
                        showShortToast(text);
                    }

                    @Override
                    public void onError(String text) {
                        pvBusy = false;
                        showLongMessage("原版播放器", "失败: " + text);
                    }
                });
    }

    private void verifyPhotoViewerData() {
        if (activeItem == null || pvBusy) {
            return;
        }
        pvBusy = true;
        VideoPhotoViewerBridge.verify(activeItem.playbackUrl(), activeItem.title,
                new VideoPhotoViewerBridge.Callback() {
                    @Override
                    public void onProgress(String text) {
                        showShortToast(text);
                    }

                    @Override
                    public void onStatus(String text) {
                        pvBusy = false;
                        showLongMessage("数据准备验证", text);
                    }

                    @Override
                    public void onError(String text) {
                        pvBusy = false;
                        showLongMessage("数据准备验证", "失败: " + text);
                    }
                });
    }

    /** 强制走 Toast，用于高频进度回调。 */
    private void showShortToast(String text) {
        if (text == null) {
            return;
        }
        AndroidUtilities.runOnUIThread(() -> {
            try {
                final Context context = getParentActivity() != null
                        ? getParentActivity()
                        : org.telegram.messenger.ApplicationLoader.applicationContext;
                android.widget.Toast.makeText(context, text,
                        android.widget.Toast.LENGTH_SHORT).show();
            } catch (Throwable ignore) {
                // 页面已销毁，忽略
            }
        });
    }

    private void showLongMessage(String title, String message) {
        AndroidUtilities.runOnUIThread(() -> {
            try {
                final Context context = getParentActivity() != null
                        ? getParentActivity()
                        : org.telegram.messenger.ApplicationLoader.applicationContext;
                new android.app.AlertDialog.Builder(context)
                        .setTitle(title)
                        .setMessage(message)
                        .setPositiveButton("关闭", null)
                        .show();
            } catch (Throwable ignore) {
                // 页面已销毁，忽略
            }
        });
    }

    private void copyActiveLink() {
        if (activeItem != null) {
            AndroidUtilities.addToClipboard(activeItem.playbackUrl());
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        pauseAllPlayers();
    }

    @Override
    public void onResume() {
        super.onResume();
        listView.removeCallbacks(updateActiveRunnable);
        listView.post(updateActiveRunnable);
    }

    private void pauseAllPlayers() {
        if (listView == null) {
            return;
        }
        // 先按可见子 View 处理（覆盖当前屏），
        // 再补一遍存活页面 —— 被 RecyclerView 回收进池、但尚未走
        // onViewRecycled 的页面不在 getChildAt 里，只遍历可见子 View
        // 会漏掉它们，表现为「退出后还有声音」。
        for (int i = 0; i < listView.getChildCount(); i++) {
            final View child = listView.getChildAt(i);
            if (child instanceof VideoPageView) {
                ((VideoPageView) child).setActive(false);
            }
        }
        for (int i = 0; i < livePages.size(); i++) {
            livePages.get(i).setActive(false);
        }
    }

    /**
     * 页面销毁时必须释放所有播放器。
     * RecyclerView 只会对「被回收的 ViewHolder」调 onViewRecycled，
     * 而退出时仍在屏幕上显示的页面永远等不到那个回调 ——
     * 它们的 ExoPlayer 会一直持有 MediaCodec 并继续出声。
     */
    @Override
    public void onFragmentDestroy() {
        super.onFragmentDestroy();
        for (int i = 0; i < livePages.size(); i++) {
            livePages.get(i).release();
        }
        livePages.clear();
        if (listView != null) {
            for (int i = 0; i < listView.getChildCount(); i++) {
                final View child = listView.getChildAt(i);
                if (child instanceof VideoPageView) {
                    ((VideoPageView) child).release();
                }
            }
        }
    }

    private class Adapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

        private final Context context;

        Adapter(Context context) {
            this.context = context;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            final VideoPageView page = new VideoPageView(context);
            page.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            livePages.add(page);
            return new RecyclerView.ViewHolder(page) {
            };
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            ((VideoPageView) holder.itemView).bind(items.get(position));
            // 去重：一次滑动会触发多次 bind，如果每次都 post，
            // updateActivePage 会连续执行很多遍，控制层反复显隐就是闪烁来源。
            listView.removeCallbacks(updateActiveRunnable);
            listView.post(updateActiveRunnable);
        }

        @Override
        public void onViewRecycled(@NonNull RecyclerView.ViewHolder holder) {
            // 只释放播放器，不从 livePages 移除：
            // 该 ViewHolder 之后从复用池取出时不会重新走 onCreateViewHolder，
            // 移出追踪表就再也覆盖不到它，退出时必然漏释放。
            ((VideoPageView) holder.itemView).release();
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }

    /**
     * 单页完整播放器：封面 + 视频 + 控制层（播放/暂停、进度条、时间、静音、缓冲、错误重试），
     * 支持双击缩放与放大后拖动，未放大时不拦截竖向翻页。
     */
    private class VideoPageView extends FrameLayout {

        private final ImageView imageView;
        private final AspectRatioFrameLayout videoContainer;
        private final ImageView videoCoverView;
        private final TextureView textureView;
        private final View bottomScrim;
        private final FrameLayout controlsView;
        private final View centerButton;
        private final PlayPauseDrawable playPauseDrawable;
        private final TextView titleView;
        private final TextView subtitleView;
        private final FrameLayout controlBar;
        private final View seekbarView;
        private final VideoPlayerSeekBar videoPlayerSeekBar;
        private final SimpleTextView timeView;
        private final ImageView muteButton;
        private final BufferingView bufferView;
        private final LinearLayout errorContainer;
        private final TextView errorView;

        private YunVideoApi.Item item;
        private VideoPlayer player;
        private boolean active;
        private boolean controlsVisible = true;
        private boolean firstFrameRendered;
        private boolean isVideoPage;
        /** 当前已加载进播放器的媒体地址，用于跳过重复 prepare。 */
        private String preparedUrl;
        private float extraScale = 1f;
        private float extraTx, extraTy;
        private float lastTouchX, lastTouchY;
        /** 水平拖动调进度时的起始位置与手势起点。 */
        private float downX, downY;
        private float seekStartProgress;
        private boolean seeking;
        /** 长按倍速是否生效中。 */
        private boolean speedBoosted;

        /** 加载圈的延迟显示时长：低于这个时间出画就不显示，避免切页闪一下。 */
        private static final long kBufferDelayMs = 350;
        // 用方法引用而不是 lambda 体：bufferView 是 final 且要在构造器里赋值，
        // 直接在字段初始化器里访问会被判定为「可能尚未初始化」。
        private final Runnable showBufferRunnable = this::onShowBuffer;

        private final ScaleGestureDetector scaleDetector;
        private final GestureDetector gestureDetector;

        private final Runnable hideControlsRunnable = () -> {
            if (active && player != null && player.isPlaying()) {
                hideControls(true);
            }
        };

        private final Runnable progressRunnable = new Runnable() {
            @Override
            public void run() {
                if (!active || player == null) {
                    return;
                }
                updateProgress();
                postDelayed(this, 500);
            }
        };

        VideoPageView(Context context) {
            super(context);
            setBackgroundColor(Color.BLACK);

            imageView = new ImageView(context);
            imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            imageView.setVisibility(View.GONE);
            addView(imageView, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

            // 与内置 PhotoViewer 相同：AspectRatioFrameLayout 按视频比例测量并居中，TextureView 只负责渲染
            videoContainer = new AspectRatioFrameLayout(context);
            videoContainer.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
            addView(videoContainer, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.CENTER));

            videoCoverView = new ImageView(context);
            videoCoverView.setScaleType(ImageView.ScaleType.CENTER_CROP);
            videoContainer.addView(videoCoverView, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

            textureView = new TextureView(context);
            textureView.setOpaque(false);
            videoContainer.addView(textureView, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

            // 顶部渐变遮罩始终添加，不再只在 pushed 时加：
            // 作为 tab 页显示时没有这层遮罩，白色标题会直接压在亮色画面上，
            // 也会让下层 ActionBar 的内容更容易透出来。
            final View topScrim = new View(context);
            topScrim.setBackground(new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0xCC000000, 0x00000000}));
            addView(topScrim, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT,
                    96 + AndroidUtilities.statusBarHeight, Gravity.TOP));

            bottomScrim = new View(context);
            bottomScrim.setBackground(new GradientDrawable(
                    GradientDrawable.Orientation.BOTTOM_TOP,
                    new int[]{0xE6000000, 0x00000000}));
            addView(bottomScrim, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, 240, Gravity.BOTTOM));

            controlsView = new FrameLayout(context);
            addView(controlsView, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

            // 与内置播放器同款中央播放按钮：circle_big + PlayPauseDrawable（带播放/暂停切换动画）
            playPauseDrawable = new PlayPauseDrawable(28);
            playPauseDrawable.setDuration(200);
            final Drawable circleDrawable = ContextCompat.getDrawable(context, R.drawable.circle_big).mutate();
            final CombinedDrawable combinedDrawable = new CombinedDrawable(circleDrawable, playPauseDrawable);
            centerButton = new View(context) {
                @Override
                protected void onDraw(Canvas canvas) {
                    combinedDrawable.setBounds(0, 0, getWidth(), getHeight());
                    combinedDrawable.draw(canvas);
                }
            };
            combinedDrawable.setCallback(centerButton);
            playPauseDrawable.setParent(centerButton);
            centerButton.setOnClickListener(v -> togglePlayback());
            controlsView.addView(centerButton, LayoutHelper.createFrame(64, 64, Gravity.CENTER));

            final LinearLayout bottomBar = new LinearLayout(context);
            bottomBar.setOrientation(LinearLayout.VERTICAL);
            final int bottomPadding = hasMainTabs && !pushed
                    ? AndroidUtilities.dp(DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS + 4)
                    : AndroidUtilities.navigationBarHeight + AndroidUtilities.dp(8);
            bottomBar.setPadding(AndroidUtilities.dp(16), 0, AndroidUtilities.dp(8), bottomPadding);
            controlsView.addView(bottomBar, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.BOTTOM));

            titleView = new TextView(context);
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            titleView.setTextColor(Color.WHITE);
            titleView.setTypeface(AndroidUtilities.bold());
            titleView.setMaxLines(2);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            titleView.setShadowLayer(AndroidUtilities.dp(2), 0, AndroidUtilities.dp(1), 0x99000000);
            final LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            titleParams.bottomMargin = AndroidUtilities.dp(2);
            bottomBar.addView(titleView, titleParams);

            subtitleView = new TextView(context);
            subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            subtitleView.setTextColor(0xCCFFFFFF);
            subtitleView.setSingleLine(true);
            subtitleView.setEllipsize(TextUtils.TruncateAt.END);
            final LinearLayout.LayoutParams subtitleParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            subtitleParams.bottomMargin = AndroidUtilities.dp(4);
            bottomBar.addView(subtitleView, subtitleParams);

            // 与内置 VideoPlayerControlFrameLayout 一致：48dp 底部控制条，seekbar 全宽 + 右上时间
            controlBar = new FrameLayout(context) {
                @Override
                public boolean onTouchEvent(MotionEvent event) {
                    if (videoPlayerSeekBar.onTouch(event.getAction(), event.getX() - AndroidUtilities.dp(2), event.getY())) {
                        requestDisallowInterceptTouchEvent(true);
                        seekbarView.invalidate();
                        return true;
                    }
                    return true;
                }

                @Override
                protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                    super.onMeasure(widthMeasureSpec, heightMeasureSpec);
                    final CharSequence text = timeView.getText();
                    final int timeWidth = text == null ? 0
                            : (int) Math.ceil(timeView.getPaint().measureText(text.toString()));
                    videoPlayerSeekBar.setSize(getMeasuredWidth() - AndroidUtilities.dp(2 + 14) - timeWidth, getMeasuredHeight());
                }
            };
            bottomBar.addView(controlBar, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, AndroidUtilities.dp(48)));

            seekbarView = new View(context) {
                @Override
                protected void onDraw(Canvas canvas) {
                    videoPlayerSeekBar.draw(canvas, this);
                }
            };
            // 左侧留出静音按钮的位置（40dp 按钮 + 8dp 左边距 + 8dp 间隙），
            // 否则进度条从 x=0 开始绘制，会被静音按钮压住左端，看起来是重叠。
            controlBar.addView(seekbarView, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT,
                    Gravity.LEFT | Gravity.TOP, 56, 0, 0, 0));

            videoPlayerSeekBar = new VideoPlayerSeekBar(seekbarView);
            videoPlayerSeekBar.setHorizontalPadding(AndroidUtilities.dp(2));
            videoPlayerSeekBar.setColors(0x33FFFFFF, 0x33FFFFFF, Color.WHITE, Color.WHITE, Color.WHITE, 0x59FFFFFF);
            videoPlayerSeekBar.setDelegate(new VideoPlayerSeekBar.SeekBarDelegate() {
                @Override
                public void onSeekBarDrag(float progress) {
                    if (player != null) {
                        final long duration = player.getDuration();
                        if (duration > 0) {
                            player.seekTo((long) (duration * progress));
                        }
                    }
                    updateProgress();
                    scheduleHideControls();
                }

                @Override
                public void onSeekBarContinuousDrag(float progress) {
                    removeCallbacks(hideControlsRunnable);
                    if (player != null) {
                        final long duration = player.getDuration();
                        if (duration > 0) {
                            timeView.setText(formatTime((long) (duration * progress)) + " / " + formatTime(duration));
                        }
                    }
                }
            });

            timeView = new SimpleTextView(context);
            timeView.setTextColor(0xFFFFFFFF);
            timeView.setGravity(Gravity.RIGHT | Gravity.TOP);
            timeView.setTextSize(14);
            timeView.setText("0:00 / 0:00");
            controlBar.addView(timeView, LayoutHelper.createFrame(
                    LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.RIGHT | Gravity.TOP, 0, 15, 12, 0));

            muteButton = new ImageView(context);
            muteButton.setScaleType(ImageView.ScaleType.CENTER);
            muteButton.setImageResource(R.drawable.outline_profile_mute_24);
            muteButton.setOnClickListener(v -> toggleMute());
            controlBar.addView(muteButton, LayoutHelper.createFrame(40, 40, Gravity.LEFT | Gravity.CENTER_VERTICAL, 8, 0, 0, 0));

            // 与内置播放器同款加载圈：circle_big 底 + load_big 旋转
            bufferView = new BufferingView(context);
            bufferView.setVisibility(View.GONE);
            addView(bufferView, LayoutHelper.createFrame(64, 64, Gravity.CENTER));

            errorContainer = new LinearLayout(context);
            errorContainer.setOrientation(LinearLayout.VERTICAL);
            errorContainer.setGravity(Gravity.CENTER);
            errorContainer.setVisibility(View.GONE);
            addView(errorContainer, LayoutHelper.createFrame(
                    LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER));

            errorView = new TextView(context);
            errorView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            errorView.setTextColor(Color.WHITE);
            errorView.setGravity(Gravity.CENTER);
            errorContainer.addView(errorView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            final TextView retryView = new TextView(context);
            retryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            retryView.setTextColor(Color.WHITE);
            retryView.setTypeface(AndroidUtilities.bold());
            retryView.setText("重试");
            final GradientDrawable retryBackground = new GradientDrawable();
            retryBackground.setCornerRadius(AndroidUtilities.dp(16));
            retryBackground.setColor(0x33FFFFFF);
            retryView.setBackground(retryBackground);
            retryView.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(8),
                    AndroidUtilities.dp(20), AndroidUtilities.dp(8));
            final LinearLayout.LayoutParams retryParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            retryParams.topMargin = AndroidUtilities.dp(14);
            errorContainer.addView(retryView, retryParams);
            errorContainer.setOnClickListener(v -> retryPlayback());

            gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
                @Override
                public boolean onSingleTapConfirmed(MotionEvent e) {
                    // 形态 B：单击直接交给内置 PhotoViewer 播放/查看。
                    // 列表页只负责浏览与选片，实际播放走原版播放器。
                    openInPhotoViewer();
                    return true;
                }

                @Override
                public boolean onDoubleTap(MotionEvent e) {
                    if (extraScale > 1.01f) {
                        extraScale = 1f;
                        extraTx = 0f;
                        extraTy = 0f;
                    } else {
                        extraScale = 2f;
                        extraTx = (getWidth() / 2f - e.getX()) * (extraScale - 1f);
                        extraTy = (getHeight() / 2f - e.getY()) * (extraScale - 1f);
                    }
                    clampAndApply();
                    return true;
                }

                @Override
                public void onLongPress(MotionEvent e) {
                    // 长按 2 倍速，松手恢复（在 ACTION_UP 里还原）
                    if (!isVideoPage || player == null || seeking || speedBoosted) {
                        return;
                    }
                    if (!player.getPlayWhenReady()) {
                        return;
                    }
                    speedBoosted = true;
                    player.setPlaybackSpeed(2f);
                    showControls();
                }
            });
            scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override
                public boolean onScaleBegin(ScaleGestureDetector detector) {
                    requestParentDisallowIntercept(true);
                    return true;
                }

                @Override
                public boolean onScale(ScaleGestureDetector detector) {
                    final float newScale = Math.max(1f, Math.min(4f, extraScale * detector.getScaleFactor()));
                    final float factor = newScale / extraScale;
                    if (factor != 1f) {
                        final float focusX = detector.getFocusX();
                        final float focusY = detector.getFocusY();
                        extraTx = focusX - (focusX - extraTx) * factor;
                        extraTy = focusY - (focusY - extraTy) * factor;
                        extraScale = newScale;
                        clampAndApply();
                    }
                    return true;
                }
            });
            setOnTouchListener((v, event) -> {
                final int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    lastTouchX = event.getX();
                    lastTouchY = event.getY();
                    downX = event.getX();
                    downY = event.getY();
                    seeking = false;
                    if (player != null && player.getDuration() > 0) {
                        seekStartProgress =
                                player.getCurrentPosition() / (float) player.getDuration();
                    } else {
                        seekStartProgress = 0f;
                    }
                    if (extraScale > 1.01f) {
                        requestParentDisallowIntercept(true);
                    }
                } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
                    requestParentDisallowIntercept(true);
                } else if (action == MotionEvent.ACTION_MOVE) {
                    final float dx = event.getX() - downX;
                    final float dy = event.getY() - downY;
                    if (extraScale > 1.01f && !scaleDetector.isInProgress()) {
                        // 放大后：拖动平移画面
                        extraTx += event.getX() - lastTouchX;
                        extraTy += event.getY() - lastTouchY;
                        clampAndApply();
                    } else if (isVideoPage && !scaleDetector.isInProgress()
                            && player != null && player.getDuration() > 0
                            && Math.abs(dx) > AndroidUtilities.dp(8)
                            && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                        // 水平拖动：调进度（竖直方向留给翻页）
                        if (!seeking) {
                            seeking = true;
                            requestParentDisallowIntercept(true);
                            removeCallbacks(hideControlsRunnable);
                        }
                        final long duration = player.getDuration();
                        final float delta = dx / Math.max(1f, getWidth());
                        final float target =
                                Math.max(0f, Math.min(1f, seekStartProgress + delta));
                        videoPlayerSeekBar.setProgress(target);
                        seekbarView.invalidate();
                        timeView.setText(formatTime((long) (duration * target))
                                        + " / " + formatTime(duration));
                        showControls();
                    }
                    lastTouchX = event.getX();
                    lastTouchY = event.getY();
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    if (seeking) {
                        seeking = false;
                        if (player != null && player.getDuration() > 0) {
                            player.seekTo((long) (player.getDuration()
                                                  * videoPlayerSeekBar.getProgress()));
                        }
                        updateProgress();
                        scheduleHideControls();
                    }
                    if (speedBoosted) {
                        speedBoosted = false;
                        if (player != null) {
                            player.setPlaybackSpeed(1f);
                        }
                    }
                    if (extraScale <= 1.01f) {
                        requestParentDisallowIntercept(false);
                    }
                }
                scaleDetector.onTouchEvent(event);
                gestureDetector.onTouchEvent(event);
                // 必须返回 true：返回 false 时事件没有被消费，
                // RecyclerView 接管后 GestureDetector 收不到完整的 DOWN→UP，
                // 单击/双击/长按全部失效（只剩翻页和进度条可用）。
                // 返回 true 不影响翻页 —— 父容器仍可在 MOVE 时通过
                // onInterceptTouchEvent 抢走事件。
                return true;
            });
        }

        private void requestParentDisallowIntercept(boolean disallow) {
            final ViewGroup parent = (ViewGroup) getParent();
            if (parent != null) {
                parent.requestDisallowInterceptTouchEvent(disallow);
            }
        }

        /**
         * 延迟显示加载圈。
         * 视频通常几十毫秒就出画，如果切页瞬间就显示，
         * 每次切换都会闪一下旋转图标，观感很差。
         */
        private void showBufferDelayed() {
            removeCallbacks(showBufferRunnable);
            postDelayed(showBufferRunnable, kBufferDelayMs);
        }

        private void onShowBuffer() {
            if (!firstFrameRendered && bufferView != null) {
                bufferView.setVisibility(View.VISIBLE);
            }
        }

        private void hideBuffer() {
            removeCallbacks(showBufferRunnable);
            if (bufferView.getVisibility() != View.GONE) {
                bufferView.setVisibility(View.GONE);
            }
        }

        private String formatTime(long ms) {
            if (ms < 0) {
                ms = 0;
            }
            final long totalSeconds = ms / 1000;
            return String.format(Locale.US, "%d:%02d", totalSeconds / 60, totalSeconds % 60);
        }

        void bind(YunVideoApi.Item item) {
            // 判断是不是同一个视频被重新绑定（滑走再滑回会走这里）。
            // 同一个视频不能清 preparedUrl / firstFrameRendered，
            // 否则会重新加载并把进度归零，画面也会因为 alpha 被重置而变黑。
            final boolean sameItem = this.item != null && item != null
                    && this.item.id == item.id && item.id != 0;
            if (player != null) {
                player.pause();
            }
            stopProgressUpdates();
            this.item = item;
            active = false;
            if (!sameItem) {
                firstFrameRendered = false;
                preparedUrl = null;   // 换了内容，下次激活必须重新加载
            }
            extraScale = 1f;
            extraTx = 0f;
            extraTy = 0f;
            isVideoPage = item.isVideo() && item.isSupportedVideo();
            final boolean isImagePage = item.isImage();

            imageView.setScaleX(1f);
            imageView.setScaleY(1f);
            imageView.setTranslationX(0f);
            imageView.setTranslationY(0f);
            videoContainer.setScaleX(1f);
            videoContainer.setScaleY(1f);
            videoContainer.setTranslationX(0f);
            videoContainer.setTranslationY(0f);
            videoContainer.setAspectRatio(0f, 0);
            videoContainer.setVisibility(isImagePage ? View.GONE : View.VISIBLE);
            imageView.setVisibility(isImagePage ? View.VISIBLE : View.GONE);

            errorContainer.setVisibility(View.GONE);
            hideBuffer();
            // 用 alpha 控制画面显隐，不改 visibility：
            // 1) GONE 的 View 不参与测量，宽高为 0，ExoPlayer 拿到 0x0 的
            //    Surface 后只输出音频（表现为「有声音没图像」）；
            // 2) 在 INVISIBLE / VISIBLE 之间切换会触发 SurfaceTexture
            //    重建，ExoPlayer 仍往旧 Surface 写，画面就冻在第一帧，
            //    反复切换还会闪烁。
            // 同一个视频被重新绑定时 firstFrameRendered 仍为 true，
            // 这里要直接恢复可见，否则会一直透明（看起来像黑屏）。
            textureView.setAlpha(firstFrameRendered ? 1f : 0f);
            videoCoverView.setVisibility(firstFrameRendered ? View.GONE : View.VISIBLE);
            bottomScrim.setVisibility(isVideoPage ? View.VISIBLE : View.GONE);
            centerButton.setVisibility(isVideoPage ? View.VISIBLE : View.GONE);
            controlBar.setVisibility(isVideoPage ? View.VISIBLE : View.GONE);

            // 同一个视频重新绑定时保留进度显示，只有换内容才归零
            if (!sameItem) {
                videoPlayerSeekBar.setProgress(0f);
                videoPlayerSeekBar.setBufferedProgress(0f);
                seekbarView.invalidate();
                timeView.setText("0:00 / 0:00");
            }

            titleView.setText(item.title);
            subtitleView.setText(TextUtils.isEmpty(item.group) ? "" : item.group);
            if (isImagePage) {
                YunVideoApi.loadImage(item.coverFull(), imageView);
            } else {
                YunVideoApi.loadImage(item.coverFull(), videoCoverView);
            }

            updateMuteIcon();
            controlsVisible = true;
            controlsView.setAlpha(1f);
            controlsView.setVisibility(View.VISIBLE);
            bottomScrim.setAlpha(1f);
            updatePlayButton();

            // 这里不再直接 prepareVideo()：
            // 绑定发生在预加载阶段，此时页面多半还没激活。
            // 真正的加载交给 setActive(true)，避免每一页都建播放器。
        }

        private void prepareVideo() {
            if (item == null || !isVideoPage) {
                return;
            }
            errorContainer.setVisibility(View.GONE);
            try {
                ensurePlayer();
                // 形态 B：列表页只做静音预览，声音交给 PhotoViewer。
                // 否则列表在播、点开又播一次，两路声音会叠在一起。
                player.setMute(true);
                final String url = item.playbackUrl();
                // 同一页面反复 setActive 时不要重新加载媒体源，
                // 否则来回滑动会把播放进度重置到 0。
                if (!url.equals(preparedUrl)) {
                    preparedUrl = url;
                    // 延迟显示加载圈：多数视频几十毫秒就出画，
                    // 立即显示会让每次切页都闪一下转圈。
                    showBufferDelayed();
                    player.preparePlayer(Uri.parse(url), "other");
                } else if (firstFrameRendered) {
                    // 已加载过同一地址：直接恢复画面，不要重新 prepare
                    textureView.setAlpha(1f);
                    videoCoverView.setVisibility(View.GONE);
                    hideBuffer();
                }
                if (active) {
                    player.play();
                    startProgressUpdates();
                } else {
                    player.pause();
                }
            } catch (Throwable e) {
                showPlaybackError(null);
            }
        }

        /** 复用与内置播放器相同的 VideoPlayer，切换视频只更换媒体源，避免反复绑定 Surface。 */
        private void ensurePlayer() {
            if (player != null) {
                return;
            }
            // pauseOther 必须为 true（内置默认）：
            // 它让 VideoPlayer 在新实例创建时自动暂停其它所有播放器，
            // 是「退出后仍在出声 / 两个视频同时响」的最后一道保障。
            player = new VideoPlayer();
            player.setDelegate(new VideoPlayer.VideoPlayerDelegate() {
                @Override
                public void onStateChanged(boolean playWhenReady, int playbackState) {
                    if (player == null) {
                        return;
                    }
                    if (playbackState == 2) {
                        // 播放中短暂 rebuffer 不立刻显示，避免频繁闪烁
                        if (!firstFrameRendered) {
                            showBufferDelayed();
                        }
                    } else if (playbackState == 3 || playbackState == 4) {
                        hideBuffer();
                    }
                    updatePlayButton();
                    if (playbackState == 3) {
                        if (controlsVisible) {
                            scheduleHideControls();
                        }
                    }
                }

                @Override
                public void onError(VideoPlayer videoPlayer, Exception e) {
                    showPlaybackError(e);
                }

                @Override
                public void onVideoSizeChanged(int width, int height, int unappliedRotationDegrees, float pixelWidthHeightRatio) {
                    // 与 PhotoViewer 一致：按比例测量并交给 AspectRatioFrameLayout 居中，同时处理旋转信息
                    final float ratio = height == 0 ? 1f : (width * pixelWidthHeightRatio) / height;
                    videoContainer.setAspectRatio(ratio, unappliedRotationDegrees);
                    clampAndApply();
                }

                @Override
                public void onRenderedFirstFrame() {
                    firstFrameRendered = true;
                    // 只调 alpha，不动 visibility —— 见 bind() 里的说明
                    textureView.setAlpha(1f);
                    videoCoverView.setVisibility(View.GONE);
                    hideBuffer();
                    // 首次出画后清掉封面缓存位图引用，避免同一页面反复绑定
                    // 不同视频时旧封面残留在下一帧前面
                    videoCoverView.setImageDrawable(null);
                }
            });
            player.setTextureView(textureView);
            player.setLooping(true);
        }

        private void retryPlayback() {
            errorContainer.setVisibility(View.GONE);
            videoPlayerSeekBar.setProgress(0f);
            videoPlayerSeekBar.setBufferedProgress(0f);
            seekbarView.invalidate();
            timeView.setText("0:00 / 0:00");
            showControls();
            // 重试必须强制重新加载：preparedUrl 与当前地址相同会被跳过
            preparedUrl = null;
            firstFrameRendered = false;
            prepareVideo();
        }

        private void showPlaybackError(Exception e) {
            hideBuffer();
            hideControls(false);
            centerButton.setVisibility(View.GONE);
            final String detail = e == null ? "" : " (" + e.getClass().getSimpleName() + ")";
            errorView.setText("无法播放" + detail);
            errorContainer.setVisibility(View.VISIBLE);
        }

        private void togglePlayback() {
            if (player == null) {
                return;
            }
            if (player.getPlayWhenReady()) {
                player.pause();
                removeCallbacks(hideControlsRunnable);
                updatePlayButton();
            } else {
                player.play();
                updatePlayButton();
                scheduleHideControls();
            }
        }

        private void toggleMute() {
            muted = !muted;
            if (player != null) {
                player.setMute(muted);
            }
            updateMuteIcon();
        }

        private void updateMuteIcon() {
            muteButton.setImageResource(muted
                    ? R.drawable.outline_profile_unmute_24
                    : R.drawable.outline_profile_mute_24);
        }

        private void updatePlayButton() {
            if (centerButton == null) {
                return;
            }
            final boolean playing = player != null && player.getPlayWhenReady();
            playPauseDrawable.setPause(playing, true);
            centerButton.invalidate();
        }

        private void showControls() {
            controlsVisible = true;
            if (isVideoPage) {
                centerButton.setVisibility(errorContainer.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            }
            controlsView.setVisibility(View.VISIBLE);
            controlsView.animate().cancel();
            controlsView.animate().alpha(1f).setDuration(180).start();
            bottomScrim.animate().cancel();
            bottomScrim.setAlpha(0f);
            if (isVideoPage) {
                bottomScrim.setVisibility(View.VISIBLE);
                bottomScrim.animate().alpha(1f).setDuration(180).start();
            }
            updatePlayButton();
            scheduleHideControls();
        }

        private void hideControls(boolean animated) {
            controlsVisible = false;
            removeCallbacks(hideControlsRunnable);
            controlsView.animate().cancel();
            if (animated) {
                controlsView.animate().alpha(0f).setDuration(180).withEndAction(() -> {
                    if (!controlsVisible) {
                        controlsView.setVisibility(View.GONE);
                    }
                }).start();
                bottomScrim.animate().cancel();
                bottomScrim.animate().alpha(0f).setDuration(180).withEndAction(() -> {
                    if (!controlsVisible && isVideoPage) {
                        bottomScrim.setVisibility(View.GONE);
                    }
                }).start();
            } else {
                controlsView.setAlpha(0f);
                controlsView.setVisibility(View.GONE);
                bottomScrim.setAlpha(0f);
                if (isVideoPage) {
                    bottomScrim.setVisibility(View.GONE);
                }
            }
        }

        private void scheduleHideControls() {
            removeCallbacks(hideControlsRunnable);
            if (active && controlsVisible && player != null && player.isPlaying()) {
                postDelayed(hideControlsRunnable, 3500);
            }
        }

        private void startProgressUpdates() {
            removeCallbacks(progressRunnable);
            updateProgress();
            postDelayed(progressRunnable, 500);
        }

        private void stopProgressUpdates() {
            removeCallbacks(progressRunnable);
        }

        private void updateProgress() {
            if (player == null) {
                return;
            }
            updateTimeText();
            final long duration = player.getDuration();
            final long position = Math.max(0, player.getCurrentPosition());
            if (duration > 0 && !videoPlayerSeekBar.isDragging()) {
                videoPlayerSeekBar.setProgress(position / (float) duration);
            }
            videoPlayerSeekBar.setBufferedProgress(Math.max(0, Math.min(100, player.getBufferedPercentage())) / 100f);
            seekbarView.invalidate();
        }

        private void updateTimeText() {
            if (player == null) {
                timeView.setText("0:00 / 0:00");
                return;
            }
            final long duration = player.getDuration();
            final long position = Math.max(0, player.getCurrentPosition());
            timeView.setText(formatTime(position) + " / " + formatTime(duration));
        }

        void setActive(boolean value) {
            if (active == value) {
                return;
            }
            active = value;
            // 列表内不再播放：播放全部交给内置 PhotoViewer。
            // 这里只负责在失去焦点时停掉残留的播放器与进度刷新。
            if (player != null) {
                player.pause();
            }
            if (!value) {
                stopProgressUpdates();
                hideControls(false);
            }
        }

        void release() {
            removeCallbacks(progressRunnable);
            removeCallbacks(hideControlsRunnable);
            removeCallbacks(showBufferRunnable);
            if (player != null) {
                player.releasePlayer(false);
                player = null;
            }
            // 播放器已销毁，之前的媒体源不再有效
            preparedUrl = null;
            firstFrameRendered = false;
        }

        private void clampAndApply() {
            final View target = item != null && item.isImage() ? imageView : videoContainer;
            if (extraScale <= 1.01f) {
                extraScale = 1f;
                extraTx = 0f;
                extraTy = 0f;
            } else {
                final float maxX = Math.max(0f, target.getWidth() * (extraScale - 1f) / 2f);
                final float maxY = Math.max(0f, target.getHeight() * (extraScale - 1f) / 2f);
                extraTx = Math.max(-maxX, Math.min(maxX, extraTx));
                extraTy = Math.max(-maxY, Math.min(maxY, extraTy));
            }
            applyTransform();
        }

        private void applyTransform() {
            if (item == null) {
                return;
            }
            final View target = item.isImage() ? imageView : videoContainer;
            target.setScaleX(extraScale);
            target.setScaleY(extraScale);
            target.setTranslationX(extraTx);
            target.setTranslationY(extraTy);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            clampAndApply();
        }

        /** 与内置 PhotoViewer 同款缓冲圈：circle_big 底 + load_big 旋转。 */
        private class BufferingView extends View {

            private final Drawable circle;
            private final Drawable load;
            private long lastTime;
            private float angle;

            BufferingView(Context context) {
                super(context);
                circle = ContextCompat.getDrawable(context, R.drawable.circle_big);
                load = ContextCompat.getDrawable(context, R.drawable.load_big);
                lastTime = System.currentTimeMillis();
            }

            @Override
            protected void onDraw(Canvas canvas) {
                final long now = System.currentTimeMillis();
                angle += (now - lastTime) * 360f / 3000f;
                lastTime = now;
                final int w = getWidth();
                final int h = getHeight();
                circle.setBounds(0, 0, w, h);
                circle.draw(canvas);
                final int lw = load.getIntrinsicWidth();
                final int lh = load.getIntrinsicHeight();
                canvas.save();
                canvas.rotate(angle, w / 2f, h / 2f);
                load.setBounds((w - lw) / 2, (h - lh) / 2, (w + lw) / 2, (h + lh) / 2);
                load.draw(canvas);
                canvas.restore();
                if (getVisibility() == View.VISIBLE) {
                    postInvalidateOnAnimation();
                }
            }
        }
    }
}
