package org.telegram.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.PorterDuff;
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
import android.widget.ProgressBar;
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
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.VideoPlayer;

import java.util.ArrayList;

/**
 * 短视频信息流：竖向整屏切换，视频自动播放、图片直接展示。
 * random 模式：每次进入随机 seed；ordered 模式：从挑选页按列表顺序继续。
 */
public class VideoFeedActivity extends BaseFragment {

    private static final int MENU_LIST = 1;
    private static final int MENU_REFRESH = 2;
    private static final int MENU_BROWSER = 3;
    private static final int MENU_COPY = 4;

    private final boolean hasMainTabs;
    private final boolean pushed;
    private final boolean orderedMode;
    private final String interest;
    private final int startIndex;

    private int seed;
    private int nextPage;
    private boolean loading;
    private boolean ended;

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

    /** 单页：封面 + 视频/图片 + 底部信息 + 菜单，按下不拦截滑动。 */
    private class VideoPageView extends FrameLayout {

        private final ImageView coverView;
        private final TextureView textureView;
        private final ProgressBar progressView;
        private final TextView errorView;
        private final TextView titleView;
        private final TextView subtitleView;

        private YunVideoApi.Item item;
        private VideoPlayer player;
        private boolean active;
        private int videoWidth, videoHeight;

        private final ScaleGestureDetector scaleDetector;
        private final GestureDetector gestureDetector;
        private float extraScale = 1f;
        private float extraTx, extraTy;
        private float lastTouchX, lastTouchY;

        VideoPageView(Context context) {
            super(context);
            setBackgroundColor(Color.BLACK);

            coverView = new ImageView(context);
            coverView.setScaleType(ImageView.ScaleType.CENTER_CROP);
            addView(coverView, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

            textureView = new TextureView(context);
            textureView.setOpaque(false);
            addView(textureView, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

            final View scrim = new View(context);
            scrim.setBackground(new GradientDrawable(
                    GradientDrawable.Orientation.BOTTOM_TOP,
                    new int[]{0xD9000000, 0x00000000}));
            addView(scrim, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, 180, Gravity.BOTTOM));

            titleView = new TextView(context);
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            titleView.setTextColor(Color.WHITE);
            titleView.setTypeface(AndroidUtilities.bold());
            titleView.setMaxLines(2);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            addView(titleView, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT,
                    Gravity.LEFT | Gravity.BOTTOM, 16, 0, 72, bottomInfoMarginDp() + 22));

            subtitleView = new TextView(context);
            subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            subtitleView.setTextColor(0xCCFFFFFF);
            subtitleView.setSingleLine(true);
            addView(subtitleView, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT,
                    Gravity.LEFT | Gravity.BOTTOM, 16, 0, 72, bottomInfoMarginDp()));

            progressView = new ProgressBar(context);
            progressView.getIndeterminateDrawable().setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN);
            progressView.setVisibility(View.GONE);
            addView(progressView, LayoutHelper.createFrame(
                    LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER));

            errorView = new TextView(context);
            errorView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            errorView.setTextColor(Color.WHITE);
            errorView.setGravity(Gravity.CENTER);
            errorView.setVisibility(View.GONE);
            addView(errorView, LayoutHelper.createFrame(
                    LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER));

            gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
                @Override
                public boolean onSingleTapConfirmed(MotionEvent e) {
                    togglePlayback();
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
                scaleDetector.onTouchEvent(event);
                gestureDetector.onTouchEvent(event);
                final int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    lastTouchX = event.getX();
                    lastTouchY = event.getY();
                } else if (action == MotionEvent.ACTION_MOVE) {
                    if (extraScale > 1.01f && !scaleDetector.isInProgress()) {
                        extraTx += event.getX() - lastTouchX;
                        extraTy += event.getY() - lastTouchY;
                        clampAndApply();
                    }
                    lastTouchX = event.getX();
                    lastTouchY = event.getY();
                }
                return scaleDetector.isInProgress() || extraScale > 1.01f;
            });
        }

        /** LayoutHelper 的边距单位是 dp，这里不能用 px。 */
        private float bottomInfoMarginDp() {
            if (pushed) {
                return AndroidUtilities.navigationBarHeight / AndroidUtilities.density + 16;
            }
            return hasMainTabs ? DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS + 12 : 16;
        }

        void bind(YunVideoApi.Item item) {
            release();
            this.item = item;
            active = false;
            extraScale = 1f;
            extraTx = 0f;
            extraTy = 0f;
            coverView.setScaleX(1f);
            coverView.setScaleY(1f);
            coverView.setTranslationX(0f);
            coverView.setTranslationY(0f);
            errorView.setVisibility(View.GONE);
            progressView.setVisibility(View.GONE);
            coverView.setVisibility(View.VISIBLE);
            textureView.setVisibility(item.isVideo() && item.isSupportedVideo() ? View.VISIBLE : View.GONE);
            titleView.setText(item.title);
            subtitleView.setText(TextUtils.isEmpty(item.group) ? "" : item.group);
            coverView.setScaleType(item.isImage() ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
            YunVideoApi.loadImage(item.coverFull(), coverView);

            if (item.isVideo() && item.isSupportedVideo()) {
                prepareVideo();
            }
        }

        private void prepareVideo() {
            try {
                player = new VideoPlayer(false, false);
                player.setDelegate(new VideoPlayer.VideoPlayerDelegate() {
                    @Override
                    public void onStateChanged(boolean playWhenReady, int playbackState) {
                        if (playbackState == 3 || playbackState == 4) {
                            progressView.setVisibility(View.GONE);
                        } else if (playbackState == 2 && active) {
                            progressView.setVisibility(View.VISIBLE);
                        }
                    }

                    @Override
                    public void onError(VideoPlayer videoPlayer, Exception e) {
                        showPlaybackError(e);
                    }

                    @Override
                    public void onVideoSizeChanged(int width, int height, int unappliedRotationDegrees, float pixelWidthHeightRatio) {
                        videoWidth = width;
                        videoHeight = height;
                        updateTextureMatrix();
                    }

                    @Override
                    public void onRenderedFirstFrame() {
                        textureView.setVisibility(View.VISIBLE);
                        coverView.setVisibility(View.GONE);
                        progressView.setVisibility(View.GONE);
                    }
                });
                player.setTextureView(textureView);
                player.setLooping(true);
                player.preparePlayer(Uri.parse(item.playbackUrl()), "other");
                if (active) {
                    player.play();
                } else {
                    player.pause();
                }
            } catch (Throwable e) {
                showPlaybackError();
            }
        }

        private void showPlaybackError() {
            showPlaybackError(null);
        }

        private void showPlaybackError(Exception e) {
            if (progressView != null) {
                progressView.setVisibility(View.GONE);
            }
            if (errorView != null) {
                final String detail = e == null ? "" : " (" + e.getClass().getSimpleName() + ")";
                errorView.setText("无法播放" + detail + " · 点击用浏览器打开");
                errorView.setVisibility(View.VISIBLE);
            }
        }

        void setActive(boolean value) {
            if (active == value) {
                return;
            }
            active = value;
            if (player != null) {
                if (value) {
                    player.play();
                } else {
                    player.pause();
                }
            }
        }

        void release() {
            if (player != null) {
                player.releasePlayer(false);
                player = null;
            }
        }

        private void togglePlayback() {
            if (player != null) {
                if (player.isPlaying()) {
                    player.pause();
                } else {
                    player.play();
                }
            }
        }

        private void clampAndApply() {
            if (extraScale <= 1.01f) {
                extraScale = 1f;
                extraTx = 0f;
                extraTy = 0f;
            } else {
                final float maxX = Math.max(0f, getWidth() * (extraScale - 1f) / 2f);
                final float maxY = Math.max(0f, getHeight() * (extraScale - 1f) / 2f);
                extraTx = Math.max(-maxX, Math.min(maxX, extraTx));
                extraTy = Math.max(-maxY, Math.min(maxY, extraTy));
            }
            if (item != null && item.isVideo()) {
                updateTextureMatrix();
            }
            coverView.setScaleX(extraScale);
            coverView.setScaleY(extraScale);
            coverView.setTranslationX(extraTx);
            coverView.setTranslationY(extraTy);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            updateTextureMatrix();
        }

        private void updateTextureMatrix() {
            if (textureView == null || videoWidth <= 0 || videoHeight <= 0) {
                return;
            }
            final float viewW = getWidth();
            final float viewH = getHeight();
            if (viewW <= 0 || viewH <= 0) {
                return;
            }
            final float baseScale = Math.min(viewW / videoWidth, viewH / videoHeight);
            final float scale = baseScale * extraScale;
            final float dx = (viewW - videoWidth * scale) / 2f + extraTx;
            final float dy = (viewH - videoHeight * scale) / 2f + extraTy;
            final Matrix matrix = new Matrix();
            matrix.setScale(scale, scale);
            matrix.postTranslate(dx, dy);
            textureView.setTransform(matrix);
        }
    }
}
