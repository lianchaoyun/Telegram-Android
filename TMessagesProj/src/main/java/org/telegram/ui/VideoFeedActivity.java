package org.telegram.ui;

import android.content.Context;
import android.graphics.Color;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.messenger.YunVideoApi;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.LayoutHelper;

import java.util.ArrayList;

/**
 * 视频 tab 的入口。
 *
 * 它本身不展示任何内容：拉到数据后直接把条目交给内置 PhotoViewer，
 * 由 PhotoViewer 负责播放、翻页、进度、缩放等全部交互。
 * 关闭播放器即退出本页。
 */
public class VideoFeedActivity extends BaseFragment {

    private static final int MENU_LIST = 1;
    private static final int MENU_REFRESH = 2;

    /** 打开播放器时预下载的条数（含当前条）。 */
    private static final int PRELOAD_COUNT = 5;

    private final boolean hasMainTabs;
    private final boolean pushed;
    private final boolean orderedMode;
    private final String interest;
    private final int startIndex;

    /** 网络未就绪时的自动重试次数与间隔。 */
    private static final int MAX_RETRY = 3;
    private static final long RETRY_DELAY_MS = 1500;

    private int seed;
    private int nextPage;
    private boolean loading;
    private boolean pvBusy;
    private int retryCount;

    private final ArrayList<YunVideoApi.Item> items = new ArrayList<>();

    private ProgressBar loadingView;
    private TextView statusView;
    private ActionBarMenuItem menuItem;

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
        // 挑选页会把「点的那一批」连同索引一起传进来。
        // 必须沿用这份数据，否则重新拉取会得到另一批内容，
        // 索引相同但条目不同 —— 表现就是「点开 A 却在播 B」。
        final String itemsJson = args != null ? args.getString("items", null) : null;
        if (!TextUtils.isEmpty(itemsJson)) {
            try {
                final org.json.JSONArray array = new org.json.JSONArray(itemsJson);
                for (int i = 0; i < array.length(); i++) {
                    final org.json.JSONObject object = array.optJSONObject(i);
                    if (object != null) {
                        items.add(YunVideoApi.Item.fromJson(object));
                    }
                }
            } catch (Throwable ignore) {
                // 解析失败就退回重新拉取
            }
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        // 从其它页面切回来时 ActionBar 的 overlay 状态可能被别的页面改过，
        // 这里重新压一遍，避免标题又被「连接中」盖掉。
        if (actionBar != null) {
            actionBar.setAllowOverlayTitle(false);
            actionBar.setTitle("视频");
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        // 离开本页时把 overlay 能力还给其它页面，
        // 否则聊天页看不到 Telegram 自身的连接状态提示。
        if (actionBar != null) {
            actionBar.setAllowOverlayTitle(true);
        }
    }

    @Override
    public View createView(Context context) {
        // 必须关掉 overlay 标题：Telegram 未连接时 LaunchActivity 会用
        // setTitleOverlayText 把「连接中」盖在 ActionBar 上，
        // 开着 overlay 就会顶掉本页的「视频」标题。
        // 本页不依赖 Telegram 连接，不需要这个提示。
        actionBar.setAllowOverlayTitle(false);
        actionBar.setOccupyStatusBar(true);
        actionBar.setBackgroundColor(0xB3000000);
        actionBar.setTitleColor(Color.WHITE);
        actionBar.setItemsColor(Color.WHITE, false);
        actionBar.setTitle("视频");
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
                    items.clear();
                    seed = 0;
                    loadAndOpen();
                }
            }
        });

        final FrameLayout container = new FrameLayout(context);
        container.setBackgroundColor(Color.BLACK);

        loadingView = new ProgressBar(context);
        container.addView(loadingView, LayoutHelper.createFrame(
                44, 44, Gravity.CENTER));

        statusView = new TextView(context);
        statusView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14);
        statusView.setTextColor(0xFFAAAAAA);
        statusView.setGravity(Gravity.CENTER);
        statusView.setVisibility(View.GONE);
        container.addView(statusView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT,
                Gravity.CENTER, 32, 0, 32, 0));

        fragmentView = container;
        if (!items.isEmpty()) {
            // 挑选页已经给了数据，直接用，不再重新拉取
            AndroidUtilities.runOnUIThread(
                    () -> openInPhotoViewer(startIndex > 0 && startIndex < items.size()
                            ? startIndex : 0), 100);
        } else {
            loadAndOpen();
        }
        return fragmentView;
    }

    // ── 加载并直接打开播放器 ────────────────────────────────────

    private void loadAndOpen() {
        if (loading) {
            return;
        }
        loading = true;
        if (loadingView != null) {
            loadingView.setVisibility(View.VISIBLE);
        }
        // 把正在请求的地址和时间显示出来。卡住时能一眼分辨是
        // 「请求发出去了但没回来」还是「根本还没轮到我们」。
        final String base = org.telegram.messenger.YunPrefs.getVideoBaseUrl();
        if (statusView != null) {
            statusView.setVisibility(View.VISIBLE);
            statusView.setText("正在请求\n" + base + "/api/yunhub/media");
        }
        final long startedAt = android.os.SystemClock.elapsedRealtime();
        YunVideoApi.fetch(seed, nextPage, 20, interest, (list, outSeed, error) -> {
            loading = false;
            final long costMs = android.os.SystemClock.elapsedRealtime() - startedAt;
            if (loadingView != null) {
                loadingView.setVisibility(View.GONE);
            }
            if (getParentActivity() == null) {
                return;
            }
            seed = outSeed;
            nextPage = 1;
            items.clear();
            if (!error && list != null) {
                items.addAll(list);
            }
            if (items.isEmpty()) {
                // 网络未就绪时自动重试。Telegram 刚启动、WiFi 还没连上
                // 是最常见的情况，不该让用户手动点「换一批」。
                if (error && retryCount < MAX_RETRY) {
                    retryCount++;
                    showStatus("网络未就绪，正在重试 "
                            + retryCount + "/" + MAX_RETRY + "\n" + base);
                    AndroidUtilities.runOnUIThread(this::loadAndOpen,
                            RETRY_DELAY_MS);
                    return;
                }
                retryCount = 0;
                showStatus(error
                        ? "加载失败（" + (costMs / 1000f) + "s）\n"
                          + (YunVideoApi.lastError == null ? "未知原因" : YunVideoApi.lastError)
                          + "\n" + base
                        : "暂无内容");
                return;
            }
            retryCount = 0;
            if (statusView != null) {
                statusView.setVisibility(View.GONE);
            }
            openInPhotoViewer(startIndex > 0 && startIndex < items.size()
                    ? startIndex : 0);
        });
    }

    private void openInPhotoViewer(int index) {
        if (pvBusy || items.isEmpty()) {
            return;
        }
        pvBusy = true;
        VideoPhotoViewerBridge.openList(this, items, index, PRELOAD_COUNT,
                // 播放器关闭即退出本页：这一页本身没有内容可看
                this::finishFragment,
                new VideoPhotoViewerBridge.Callback() {
                    @Override
                    public void onProgress(String text) {
                        showStatus(text);
                    }

                    @Override
                    public void onStatus(String text) {
                        pvBusy = false;
                        if (statusView != null) {
                            statusView.setVisibility(View.GONE);
                        }
                        if (loadingView != null) {
                            loadingView.setVisibility(View.GONE);
                        }
                    }

                    @Override
                    public void onError(String text) {
                        pvBusy = false;
                        showStatus("打开失败: " + text);
                    }
                });
    }

    private void showStatus(String text) {
        AndroidUtilities.runOnUIThread(() -> {
            if (statusView == null) {
                return;
            }
            statusView.setText(text);
            statusView.setVisibility(View.VISIBLE);
            if (loadingView != null) {
                loadingView.setVisibility(View.VISIBLE);
            }
        });
    }

    private void showPicker() {
        final Bundle args = new Bundle();
        args.putBoolean("hasMainTabs", hasMainTabs);
        if (!TextUtils.isEmpty(interest)) {
            args.putString("interest", interest);
        }
        presentFragment(new VideoPickerActivity(args));
    }
}
