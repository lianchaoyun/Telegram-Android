package org.telegram.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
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
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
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
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.VideoPlayer;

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

    private static final int SEEK_MAX = 1000;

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

    private RecyclerView listView;
    private LinearLayoutManager layoutManager;
    private PagerSnapHelper snapHelper;
    private Adapter adapter;
    private ProgressBar loadingView;
    private TextView emptyView;
    private ActionBarMenuItem menuItem;
    private YunVideoApi.Item activeItem;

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
        actionBar.setBackgroundColor(Color.TRANSPARENT);
        actionBar.setTitleColor(Color.WHITE);
        actionBar.setItemsColor(Color.WHITE, false);
        actionBar.setTitle("视频");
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
            listView.post(this::updateActivePage);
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
                    listView.post(VideoFeedActivity.this::updateActivePage);
                });
                AndroidUtilities.runOnUIThread(this::updateActivePage, 500);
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
            }
        }
        for (int i = 0; i < listView.getChildCount(); i++) {
            final View child = listView.getChildAt(i);
            if (child instanceof VideoPageView) {
                ((VideoPageView) child).setActive(child == snap);
            }
        }
    }

    private void openActiveInBrowser() {
        if (activeItem != null && getParentActivity() != null) {
            Browser.openUrlInSystemBrowser(getParentActivity(), activeItem.playbackUrl());
        }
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
        listView.post(this::updateActivePage);
    }

    private void pauseAllPlayers() {
        if (listView == null) {
            return;
        }
        for (int i = 0; i < listView.getChildCount(); i++) {
            final View child = listView.getChildAt(i);
            if (child instanceof VideoPageView) {
                ((VideoPageView) child).setActive(false);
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
            return new RecyclerView.ViewHolder(page) {
            };
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            ((VideoPageView) holder.itemView).bind(items.get(position));
            listView.post(VideoFeedActivity.this::updateActivePage);
        }

        @Override
        public void onViewRecycled(@NonNull RecyclerView.ViewHolder holder) {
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
        private final ImageView playButton;
        private final TextView titleView;
        private final TextView subtitleView;
        private final LinearLayout seekRow;
        private final TextView positionView;
        private final TextView durationView;
        private final SeekBar seekBar;
        private final ImageView muteButton;
        private final ProgressBar bufferView;
        private final LinearLayout errorContainer;
        private final TextView errorView;

        private YunVideoApi.Item item;
        private VideoPlayer player;
        private boolean active;
        private boolean controlsVisible = true;
        private boolean seeking;
        private boolean firstFrameRendered;
        private boolean isVideoPage;
        private float extraScale = 1f;
        private float extraTx, extraTy;
        private float lastTouchX, lastTouchY;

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

            if (pushed) {
                final View topScrim = new View(context);
                topScrim.setBackground(new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{0x99000000, 0x00000000}));
                addView(topScrim, LayoutHelper.createFrame(
                        LayoutHelper.MATCH_PARENT, 96, Gravity.TOP));
            }

            bottomScrim = new View(context);
            bottomScrim.setBackground(new GradientDrawable(
                    GradientDrawable.Orientation.BOTTOM_TOP,
                    new int[]{0xE6000000, 0x00000000}));
            addView(bottomScrim, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, 240, Gravity.BOTTOM));

            controlsView = new FrameLayout(context);
            addView(controlsView, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

            playButton = new ImageView(context);
            playButton.setScaleType(ImageView.ScaleType.CENTER);
            playButton.setImageResource(R.drawable.ic_action_pause);
            final GradientDrawable playBackground = new GradientDrawable();
            playBackground.setShape(GradientDrawable.OVAL);
            playBackground.setColor(0x59000000);
            playButton.setBackground(playBackground);
            playButton.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(16),
                    AndroidUtilities.dp(16), AndroidUtilities.dp(16));
            playButton.setOnClickListener(v -> togglePlayback());
            controlsView.addView(playButton, LayoutHelper.createFrame(72, 72, Gravity.CENTER));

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

            seekRow = new LinearLayout(context);
            seekRow.setOrientation(LinearLayout.HORIZONTAL);
            seekRow.setGravity(Gravity.CENTER_VERTICAL);
            bottomBar.addView(seekRow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, AndroidUtilities.dp(40)));

            positionView = new TextView(context);
            positionView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            positionView.setTextColor(Color.WHITE);
            positionView.setGravity(Gravity.CENTER);
            positionView.setMinWidth(AndroidUtilities.dp(36));
            positionView.setText("0:00");
            seekRow.addView(positionView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            seekBar = new SeekBar(context);
            seekBar.setMax(SEEK_MAX);
            seekBar.setProgressDrawable(createSeekBarDrawable());
            final GradientDrawable thumb = new GradientDrawable();
            thumb.setShape(GradientDrawable.OVAL);
            thumb.setColor(Color.WHITE);
            thumb.setSize(AndroidUtilities.dp(12), AndroidUtilities.dp(12));
            seekBar.setThumb(thumb);
            seekBar.setThumbOffset(0);
            seekBar.setSplitTrack(false);
            seekBar.setPadding(0, 0, 0, 0);
            final LinearLayout.LayoutParams seekParams = new LinearLayout.LayoutParams(0, AndroidUtilities.dp(30), 1f);
            seekParams.leftMargin = AndroidUtilities.dp(6);
            seekParams.rightMargin = AndroidUtilities.dp(6);
            seekRow.addView(seekBar, seekParams);
            seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    if (fromUser && player != null) {
                        final long duration = player.getDuration();
                        if (duration > 0) {
                            positionView.setText(formatTime(duration * progress / SEEK_MAX));
                        }
                    }
                }

                @Override
                public void onStartTrackingTouch(SeekBar bar) {
                    seeking = true;
                    removeCallbacks(hideControlsRunnable);
                }

                @Override
                public void onStopTrackingTouch(SeekBar bar) {
                    seeking = false;
                    if (player != null) {
                        final long duration = player.getDuration();
                        if (duration > 0) {
                            player.seekTo(duration * bar.getProgress() / SEEK_MAX);
                        }
                    }
                    updateProgress();
                    scheduleHideControls();
                }
            });

            durationView = new TextView(context);
            durationView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            durationView.setTextColor(0xCCFFFFFF);
            durationView.setGravity(Gravity.CENTER);
            durationView.setMinWidth(AndroidUtilities.dp(36));
            durationView.setText("0:00");
            seekRow.addView(durationView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            muteButton = new ImageView(context);
            muteButton.setScaleType(ImageView.ScaleType.CENTER);
            muteButton.setImageResource(R.drawable.outline_profile_mute_24);
            muteButton.setPadding(AndroidUtilities.dp(7), AndroidUtilities.dp(7),
                    AndroidUtilities.dp(7), AndroidUtilities.dp(7));
            muteButton.setOnClickListener(v -> toggleMute());
            seekRow.addView(muteButton, new LinearLayout.LayoutParams(
                    AndroidUtilities.dp(38), AndroidUtilities.dp(38)));

            bufferView = new ProgressBar(context);
            bufferView.getIndeterminateDrawable().setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN);
            bufferView.setVisibility(View.GONE);
            addView(bufferView, LayoutHelper.createFrame(
                    LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER));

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
                    if (!isVideoPage) {
                        return false;
                    }
                    if (controlsVisible) {
                        hideControls(true);
                    } else {
                        showControls();
                    }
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
                    if (extraScale > 1.01f) {
                        requestParentDisallowIntercept(true);
                    }
                } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
                    requestParentDisallowIntercept(true);
                } else if (action == MotionEvent.ACTION_MOVE) {
                    if (extraScale > 1.01f && !scaleDetector.isInProgress()) {
                        extraTx += event.getX() - lastTouchX;
                        extraTy += event.getY() - lastTouchY;
                        clampAndApply();
                    }
                    lastTouchX = event.getX();
                    lastTouchY = event.getY();
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    if (extraScale <= 1.01f) {
                        requestParentDisallowIntercept(false);
                    }
                }
                scaleDetector.onTouchEvent(event);
                gestureDetector.onTouchEvent(event);
                return scaleDetector.isInProgress() || extraScale > 1.01f;
            });
        }

        private void requestParentDisallowIntercept(boolean disallow) {
            final ViewGroup parent = (ViewGroup) getParent();
            if (parent != null) {
                parent.requestDisallowInterceptTouchEvent(disallow);
            }
        }

        private Drawable createSeekBarDrawable() {
            final GradientDrawable background = new GradientDrawable();
            background.setColor(0x33FFFFFF);
            background.setCornerRadius(AndroidUtilities.dp(2));
            final GradientDrawable secondary = new GradientDrawable();
            secondary.setColor(0x59FFFFFF);
            secondary.setCornerRadius(AndroidUtilities.dp(2));
            final GradientDrawable progress = new GradientDrawable();
            progress.setColor(Color.WHITE);
            progress.setCornerRadius(AndroidUtilities.dp(2));
            final LayerDrawable layers = new LayerDrawable(new Drawable[]{
                    background,
                    new ClipDrawable(secondary, Gravity.LEFT, ClipDrawable.HORIZONTAL),
                    new ClipDrawable(progress, Gravity.LEFT, ClipDrawable.HORIZONTAL)
            });
            layers.setLayerHeight(0, AndroidUtilities.dp(3));
            layers.setLayerGravity(0, Gravity.CENTER_VERTICAL);
            layers.setLayerHeight(1, AndroidUtilities.dp(3));
            layers.setLayerGravity(1, Gravity.CENTER_VERTICAL);
            layers.setLayerHeight(2, AndroidUtilities.dp(3));
            layers.setLayerGravity(2, Gravity.CENTER_VERTICAL);
            return layers;
        }

        private String formatTime(long ms) {
            if (ms < 0) {
                ms = 0;
            }
            final long totalSeconds = ms / 1000;
            return String.format(Locale.US, "%d:%02d", totalSeconds / 60, totalSeconds % 60);
        }

        void bind(YunVideoApi.Item item) {
            if (player != null) {
                player.pause();
            }
            stopProgressUpdates();
            this.item = item;
            active = false;
            firstFrameRendered = false;
            extraScale = 1f;
            extraTx = 0f;
            extraTy = 0f;
            seeking = false;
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
            bufferView.setVisibility(View.GONE);
            videoCoverView.setVisibility(View.VISIBLE);
            textureView.setVisibility(View.GONE);
            bottomScrim.setVisibility(isVideoPage ? View.VISIBLE : View.GONE);
            playButton.setVisibility(isVideoPage ? View.VISIBLE : View.GONE);
            seekRow.setVisibility(isVideoPage ? View.VISIBLE : View.GONE);

            seekBar.setProgress(0);
            seekBar.setSecondaryProgress(0);
            positionView.setText("0:00");
            durationView.setText("0:00");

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

            if (isVideoPage) {
                prepareVideo();
            }
        }

        private void prepareVideo() {
            if (item == null || !isVideoPage) {
                return;
            }
            errorContainer.setVisibility(View.GONE);
            bufferView.setVisibility(firstFrameRendered ? View.GONE : View.VISIBLE);
            try {
                ensurePlayer();
                player.setMute(muted);
                player.preparePlayer(Uri.parse(item.playbackUrl()), "other");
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
            player = new VideoPlayer(false, false);
            player.setDelegate(new VideoPlayer.VideoPlayerDelegate() {
                @Override
                public void onStateChanged(boolean playWhenReady, int playbackState) {
                    if (player == null) {
                        return;
                    }
                    if (playbackState == 2) {
                        if (!firstFrameRendered) {
                            bufferView.setVisibility(View.VISIBLE);
                        }
                    } else if (playbackState == 3 || playbackState == 4) {
                        bufferView.setVisibility(View.GONE);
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
                    textureView.setVisibility(View.VISIBLE);
                    videoCoverView.setVisibility(View.GONE);
                    bufferView.setVisibility(View.GONE);
                }
            });
            player.setTextureView(textureView);
            player.setLooping(true);
        }

        private void retryPlayback() {
            errorContainer.setVisibility(View.GONE);
            seekBar.setProgress(0);
            seekBar.setSecondaryProgress(0);
            positionView.setText("0:00");
            durationView.setText("0:00");
            showControls();
            prepareVideo();
        }

        private void showPlaybackError(Exception e) {
            bufferView.setVisibility(View.GONE);
            hideControls(false);
            playButton.setVisibility(View.GONE);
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
            if (playButton == null) {
                return;
            }
            final boolean playing = player != null && player.getPlayWhenReady();
            playButton.setImageResource(playing ? R.drawable.ic_action_pause : R.drawable.ic_action_play);
        }

        private void showControls() {
            controlsVisible = true;
            if (isVideoPage) {
                playButton.setVisibility(errorContainer.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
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
            final long duration = player.getDuration();
            final long position = Math.max(0, player.getCurrentPosition());
            if (!seeking) {
                if (duration > 0) {
                    seekBar.setProgress((int) Math.min(SEEK_MAX, position * SEEK_MAX / duration));
                    durationView.setText(formatTime(duration));
                }
                positionView.setText(formatTime(position));
            }
            seekBar.setSecondaryProgress(Math.max(0, Math.min(100, player.getBufferedPercentage())) * SEEK_MAX / 100);
        }

        void setActive(boolean value) {
            if (active == value) {
                return;
            }
            active = value;
            if (player == null) {
                return;
            }
            if (value) {
                player.play();
                showControls();
                startProgressUpdates();
            } else {
                player.pause();
                stopProgressUpdates();
                hideControls(false);
            }
        }

        void release() {
            removeCallbacks(progressRunnable);
            removeCallbacks(hideControlsRunnable);
            if (player != null) {
                player.releasePlayer(false);
                player = null;
            }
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
    }
}
