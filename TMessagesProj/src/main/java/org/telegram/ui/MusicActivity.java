package org.telegram.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.ImageLoader;
import org.telegram.messenger.MediaController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.YunMusicStore;
import org.telegram.messenger.YunMusicSync;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.CubicBezierInterpolator;
import org.telegram.ui.Components.FragmentContextView;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.ScrollSlidingTextTabStrip;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;

/**
 * 音乐 tab：样式和交互对齐聊天页——顶部搜索、分类 tab、简洁列表行、长按弹出菜单。
 * 歌曲来自聊天里长按「添加到音乐」加入的分类，播放复用 Telegram 现有的 MediaController。
 */
public class MusicActivity extends BaseFragment implements NotificationCenter.NotificationCenterDelegate {

    private static final int[] AVATAR_COLORS = {
            0xFF6C9CE8, 0xFF7BC862, 0xFFF2A94C, 0xFFE5786E, 0xFF9B7BE0, 0xFF57B7C9
    };

    private final boolean hasMainTabs;

    private final ArrayList<MessageObject> messages = new ArrayList<>();
    private final HashMap<String, MessageObject> resolvedCache = new HashMap<>();
    private final ArrayList<YunMusicStore.Category> displayedCategories = new ArrayList<>();
    private final ArrayList<MessageObject> searchPool = new ArrayList<>();

    private String selectedId = YunMusicStore.CATEGORY_DEFAULT;
    private int loadToken;
    private boolean loading;
    private int lastStoreVersion = -1;

    private boolean searching;
    private String searchQuery = "";
    private int searchLoadToken;
    private boolean searchPoolLoading;
    private boolean searchPoolLoaded;

    private RecyclerListView listView;
    private Adapter adapter;
    private ScrollSlidingTextTabStrip tabsStrip;
    private TextView emptyView;
    private ActionBarMenuItem menuItem;
    private ActionBarMenuItem searchItem;

    public MusicActivity() {
        this(null);
    }

    public MusicActivity(Bundle args) {
        super(args);
        hasMainTabs = args != null && args.getBoolean("hasMainTabs", false);
    }

    @Override
    public boolean onFragmentCreate() {
        getNotificationCenter().addObserver(this, NotificationCenter.fileLoaded);
        getNotificationCenter().addObserver(this, NotificationCenter.fileLoadFailed);
        getNotificationCenter().addObserver(this, NotificationCenter.fileLoadProgressChanged);
        return super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        getNotificationCenter().removeObserver(this, NotificationCenter.fileLoaded);
        getNotificationCenter().removeObserver(this, NotificationCenter.fileLoadFailed);
        getNotificationCenter().removeObserver(this, NotificationCenter.fileLoadProgressChanged);
        super.onFragmentDestroy();
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (listView == null) {
            return;
        }
        if (id == NotificationCenter.fileLoaded || id == NotificationCenter.fileLoadFailed) {
            if (adapter != null) {
                adapter.notifyDataSetChanged();
            }
        } else if (id == NotificationCenter.fileLoadProgressChanged) {
            for (int i = 0; i < listView.getChildCount(); i++) {
                final View child = listView.getChildAt(i);
                if (child instanceof MusicRowCell) {
                    ((MusicRowCell) child).updateDownloadState();
                }
            }
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (tabsStrip == null) {
            return;
        }
        if (searching) {
            if (lastStoreVersion != YunMusicStore.getVersion(currentAccount)) {
                searchPoolLoaded = false;
                loadSearchPool();
            }
        } else if (lastStoreVersion != YunMusicStore.getVersion(currentAccount)) {
            rebuildChips();
            reload();
        } else if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
        YunMusicSync.sync(currentAccount, () -> {
            if (tabsStrip == null) {
                return;
            }
            if (searching) {
                searchPoolLoaded = false;
                loadSearchPool();
            } else {
                rebuildChips();
                reload();
            }
        });
    }

    @Override
    public View createView(Context context) {
        // 聊天 tab 隐藏时聊天主题资源不会被 DialogsActivity 初始化，
        // 播放器/播放控制条里的播放按钮绘制时会因为相关资源为空而闪退
        Theme.createChatResources(context, false);

        actionBar.setAllowOverlayTitle(true);
        actionBar.setOccupyStatusBar(true);
        actionBar.setBackgroundColor(Color.TRANSPARENT);
        actionBar.setTitleColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        actionBar.setItemsColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText), false);
        actionBar.setTitle("音乐");
        if (!hasMainTabs) {
            actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        }

        searchItem = actionBar.createMenu().addItem(0, R.drawable.outline_header_search, resourceProvider)
                .setIsSearchField(true)
                .setActionBarMenuItemSearchListener(new ActionBarMenuItem.ActionBarMenuItemSearchListener() {
                    @Override
                    public void onSearchExpand() {
                        if (hasMainTabs) {
                            actionBar.setBackButtonImage(R.drawable.ic_ab_back);
                        }
                        enterSearchMode();
                    }

                    @Override
                    public void onSearchCollapse() {
                        if (hasMainTabs) {
                            actionBar.setBackButtonImage(0);
                        }
                        exitSearchMode();
                    }

                    @Override
                    public void onTextChanged(EditText editText) {
                        searchQuery = editText.getText().toString();
                        if (searchPoolLoaded) {
                            updateSearchResults();
                        } else {
                            loadSearchPool();
                        }
                    }
                });
        searchItem.setSearchFieldHint("搜索音乐");
        searchItem.setContentDescription("搜索");

        menuItem = actionBar.createMenu().addItem(10, R.drawable.ic_ab_other);
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == 1) {
                    YunMusicDialogs.showCreateCategory(MusicActivity.this, categoryId -> {
                        selectedId = categoryId;
                        if (searching) {
                            searchItem.toggleSearch(true);
                        }
                        rebuildChips();
                        reload();
                    });
                } else if (id == 2) {
                    playAll();
                }
            }
        });

        final FrameLayout container = new FrameLayout(context);
        container.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));
        if (hasMainTabs) {
            container.setPadding(0, AndroidUtilities.dp(56) + AndroidUtilities.statusBarHeight, 0, 0);
        }

        final LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        container.addView(root, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        tabsStrip = new ScrollSlidingTextTabStrip(context, resourceProvider);
        tabsStrip.setColors(Theme.key_profile_tabSelectedLine, Theme.key_profile_tabSelectedText,
                Theme.key_profile_tabText, Theme.key_profile_tabSelector);
        tabsStrip.setUseMinimalWidth(true);
        tabsStrip.animationDuration = 320;
        tabsStrip.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        tabsStrip.setDelegate(new ScrollSlidingTextTabStrip.ScrollSlidingTabStripDelegate() {
            @Override
            public void onPageSelected(int id, boolean forward) {
                onTabSelected(id);
            }

            @Override
            public void onPageScrolled(float progress) {
            }

            @Override
            public boolean showOptions(int id, View view) {
                if (id >= 0 && id < displayedCategories.size()) {
                    final YunMusicStore.Category category = displayedCategories.get(id);
                    YunMusicDialogs.showCategoryActions(MusicActivity.this, category, () -> {
                        rebuildChips();
                        reload();
                    });
                    return true;
                }
                return false;
            }
        });
        root.addView(tabsStrip, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48));

        final View divider = new View(context);
        divider.setBackgroundColor(Theme.getColor(Theme.key_divider));
        root.addView(divider, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1));

        final FrameLayout listContainer = new FrameLayout(context);
        root.addView(listContainer, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 0, 1f));

        listView = new RecyclerListView(context, resourceProvider);
        listView.setLayoutManager(new LinearLayoutManager(context));
        listView.setAdapter(adapter = new Adapter(context));
        listView.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));
        listView.setClipToPadding(false);
        final int bottomInset = AndroidUtilities.navigationBarHeight
                + (hasMainTabs ? AndroidUtilities.dp(DialogsActivity.MAIN_TABS_HEIGHT + DialogsActivity.MAIN_TABS_MARGIN) : 0);
        listView.setPadding(0, 0, 0, bottomInset + AndroidUtilities.dp(8));
        listView.setOnItemClickListener((view, position) -> {
            if (position >= 0 && position < messages.size()) {
                playMessage(messages.get(position));
            }
        });
        listContainer.addView(listView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        emptyView = new TextView(context);
        emptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        emptyView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setLineSpacing(AndroidUtilities.dp(4), 1f);
        listContainer.addView(emptyView, LayoutHelper.createFrame(
                LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER));

        // 全局播放控制条：和聊天页一样放在分类 tab 下面，点击直接打开原生播放器页面
        // 注意：FragmentContextView 构造时会读取 fragment.getFragmentView()，必须先赋值 fragmentView
        fragmentView = container;
        final FragmentContextView playerView = new FragmentContextView(context, this, false);
        final FrameLayout playerWrapper = new FrameLayout(context);
        playerWrapper.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        playerWrapper.addView(playerView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        root.addView(playerWrapper, 1, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        rebuildChips();
        reload();
        return fragmentView;
    }

    @Override
    public boolean onBackPressed(boolean invoked) {
        if (searching && searchItem != null) {
            if (invoked) {
                searchItem.toggleSearch(true);
            }
            return false;
        }
        return super.onBackPressed(invoked);
    }

    private void enterSearchMode() {
        searching = true;
        searchQuery = "";
        if (tabsStrip != null) {
            tabsStrip.setVisibility(View.GONE);
        }
        loadSearchPool();
        if (!searchPoolLoaded) {
            messages.clear();
            if (adapter != null) {
                adapter.notifyDataSetChanged();
            }
            updateEmptyView();
        }
    }

    private void exitSearchMode() {
        searching = false;
        searchQuery = "";
        if (tabsStrip != null) {
            tabsStrip.setVisibility(View.VISIBLE);
        }
        rebuildChips();
        reload();
    }

    /** 搜索范围为全部歌曲：把所有分类的歌曲解析到一个池子里，搜索时只做过滤。 */
    private void loadSearchPool() {
        if (searchPoolLoading) {
            return;
        }
        if (searchPoolLoaded && lastStoreVersion == YunMusicStore.getVersion(currentAccount)) {
            updateSearchResults();
            return;
        }
        searchPoolLoading = true;
        searchPoolLoaded = false;
        final int token = ++searchLoadToken;
        lastStoreVersion = YunMusicStore.getVersion(currentAccount);

        final ArrayList<YunMusicStore.Track> refs = new ArrayList<>();
        final HashSet<String> seen = new HashSet<>();
        final ArrayList<YunMusicStore.Category> categories = YunMusicStore.getCategories(currentAccount);
        for (int i = 0; i < categories.size(); i++) {
            final ArrayList<YunMusicStore.Track> tracks = YunMusicStore.getTracks(currentAccount, categories.get(i).id);
            for (int j = 0; j < tracks.size(); j++) {
                final YunMusicStore.Track track = tracks.get(j);
                if (seen.add(track.key())) {
                    refs.add(track);
                }
            }
        }

        final ArrayList<MessageObject> ready = new ArrayList<>();
        final ArrayList<YunMusicStore.Track> missing = new ArrayList<>();
        for (int i = 0; i < refs.size(); i++) {
            final YunMusicStore.Track track = refs.get(i);
            final MessageObject cached = resolvedCache.get(track.key());
            if (cached != null) {
                ready.add(cached);
            } else {
                missing.add(track);
            }
        }

        if (missing.isEmpty()) {
            searchPool.clear();
            searchPool.addAll(ready);
            sortMessages(searchPool);
            searchPoolLoaded = true;
            searchPoolLoading = false;
            if (searching) {
                updateSearchResults();
            }
            return;
        }

        final int account = currentAccount;
        Utilities.globalQueue.postRunnable(() -> {
            final ArrayList<MessageObject> loaded = new ArrayList<>();
            for (int i = 0; i < missing.size(); i++) {
                final MessageObject object = loadTrack(account, missing.get(i));
                if (object != null) {
                    loaded.add(object);
                }
            }
            AndroidUtilities.runOnUIThread(() -> {
                if (token != searchLoadToken) {
                    return;
                }
                for (int i = 0; i < loaded.size(); i++) {
                    resolvedCache.put(keyOf(loaded.get(i)), loaded.get(i));
                }
                searchPool.clear();
                for (int i = 0; i < refs.size(); i++) {
                    final MessageObject object = resolvedCache.get(refs.get(i).key());
                    if (object != null) {
                        searchPool.add(object);
                    }
                }
                sortMessages(searchPool);
                searchPoolLoaded = true;
                searchPoolLoading = false;
                if (searching && YunMusicStore.getVersion(currentAccount) != lastStoreVersion) {
                    searchPoolLoaded = false;
                    loadSearchPool();
                    return;
                }
                if (searching) {
                    updateSearchResults();
                }
            });
        });
    }

    private void updateSearchResults() {
        if (!searching || adapter == null) {
            return;
        }
        final String query = searchQuery == null ? "" : searchQuery.trim().toLowerCase();
        messages.clear();
        if (query.isEmpty()) {
            messages.addAll(searchPool);
        } else {
            for (int i = 0; i < searchPool.size(); i++) {
                final MessageObject object = searchPool.get(i);
                final String title = object.getMusicTitle();
                final String author = object.getMusicAuthor();
                if ((!TextUtils.isEmpty(title) && title.toLowerCase().contains(query))
                        || (!TextUtils.isEmpty(author) && author.toLowerCase().contains(query))) {
                    messages.add(object);
                }
            }
        }
        adapter.notifyDataSetChanged();
        updateEmptyView();
    }

    private int tabIdForSelected() {
        for (int i = 0; i < displayedCategories.size(); i++) {
            if (displayedCategories.get(i).id.equals(selectedId)) {
                return i;
            }
        }
        return 0;
    }

    private void rebuildChips() {
        if (tabsStrip == null) {
            return;
        }
        final ArrayList<YunMusicStore.Category> categories = YunMusicStore.getCategories(currentAccount);
        boolean found = false;
        for (int i = 0; i < categories.size(); i++) {
            if (categories.get(i).id.equals(selectedId)) {
                found = true;
                break;
            }
        }
        if (!found) {
            selectedId = categories.isEmpty() ? YunMusicStore.CATEGORY_DEFAULT : categories.get(0).id;
        }

        displayedCategories.clear();
        tabsStrip.removeTabs();
        tabsStrip.resetTab();
        for (int i = 0; i < categories.size(); i++) {
            displayedCategories.add(categories.get(i));
            tabsStrip.addTextTab(i, categories.get(i).name);
        }
        tabsStrip.finishAddingTabs();
        tabsStrip.setInitialTabId(tabIdForSelected());
        updateMenuItems();
    }

    private void onTabSelected(int tabId) {
        if (tabId < 0 || tabId >= displayedCategories.size()) {
            return;
        }
        final String newId = displayedCategories.get(tabId).id;
        if (!newId.equals(selectedId)) {
            selectedId = newId;
            updateMenuItems();
            reload();
        }
    }

    private void updateMenuItems() {
        if (menuItem == null) {
            return;
        }
        menuItem.removeAllSubItems();
        menuItem.addSubItem(2, R.drawable.msg_filled_data_music, "播放所有");
        menuItem.addSubItem(1, R.drawable.msg_addfolder, "新建分类");
    }

    private void playAll() {
        if (!messages.isEmpty()) {
            playMessage(messages.get(0));
        }
    }

    private void showTrackMenu(MessageObject object, View view) {
        if (object == null || getParentActivity() == null) {
            return;
        }
        final long dialogId = object.getDialogId();
        final int messageId = object.getId();
        ItemOptions.makeOptions(this, view)
                .add(R.drawable.ic_action_play, "播放", () -> playMessage(object))
                .add(R.drawable.msg_delete, "从音乐库移除", true, () -> {
                    YunMusicStore.removeTrack(currentAccount, dialogId, messageId);
                    resolvedCache.remove(keyOf(object));
                    onTracksChanged();
                })
                .show();
    }

    private void onTracksChanged() {
        if (searching) {
            searchPoolLoaded = false;
            loadSearchPool();
        } else {
            rebuildChips();
            reload();
        }
    }

    private void reload() {
        if (adapter == null) {
            return;
        }
        lastStoreVersion = YunMusicStore.getVersion(currentAccount);
        final ArrayList<YunMusicStore.Track> refs = YunMusicStore.getTracks(currentAccount, selectedId);
        loadTracks(refs);
    }

    private void loadTracks(ArrayList<YunMusicStore.Track> refs) {
        final int token = ++loadToken;
        final ArrayList<MessageObject> ready = new ArrayList<>();
        final ArrayList<YunMusicStore.Track> missing = new ArrayList<>();
        final HashSet<String> seen = new HashSet<>();
        for (int i = 0; i < refs.size(); i++) {
            final YunMusicStore.Track track = refs.get(i);
            if (!seen.add(track.key())) {
                continue;
            }
            final MessageObject cached = resolvedCache.get(track.key());
            if (cached != null) {
                ready.add(cached);
            } else {
                missing.add(track);
            }
        }
        messages.clear();
        messages.addAll(ready);
        sortMessages(messages);
        adapter.notifyDataSetChanged();
        loading = !missing.isEmpty();
        updateEmptyView();
        if (missing.isEmpty()) {
            return;
        }

        final int account = currentAccount;
        Utilities.globalQueue.postRunnable(() -> {
            final ArrayList<MessageObject> loaded = new ArrayList<>();
            for (int i = 0; i < missing.size(); i++) {
                final MessageObject object = loadTrack(account, missing.get(i));
                if (object != null) {
                    loaded.add(object);
                }
            }
            AndroidUtilities.runOnUIThread(() -> {
                if (token != loadToken) {
                    return;
                }
                for (int i = 0; i < loaded.size(); i++) {
                    resolvedCache.put(keyOf(loaded.get(i)), loaded.get(i));
                }
                loading = false;
                messages.clear();
                for (int i = 0; i < refs.size(); i++) {
                    final MessageObject object = resolvedCache.get(refs.get(i).key());
                    if (object != null) {
                        messages.add(object);
                    }
                }
                sortMessages(messages);
                adapter.notifyDataSetChanged();
                updateEmptyView();
            });
        });
    }

    private static MessageObject loadTrack(int account, YunMusicStore.Track track) {
        try {
            final TLRPC.Message message = MessagesStorage.getInstance(account)
                    .getMessage(track.dialogId, track.messageId);
            if (message == null) {
                return null;
            }
            message.dialog_id = track.dialogId;
            message.id = track.messageId;
            final MessageObject object = new MessageObject(account, message, false, false);
            return object.isMusic() ? object : null;
        } catch (Throwable ignore) {
            return null;
        }
    }

    private static String keyOf(MessageObject object) {
        return object.getDialogId() + ":" + object.getId();
    }

    /** 与 MediaController.setPlaylist 的排序保持一致，保证列表顺序就是播放顺序。 */
    private static void sortMessages(ArrayList<MessageObject> list) {
        java.util.Collections.sort(list, (o1, o2) -> {
            final int mid1 = o1.getId();
            final int mid2 = o2.getId();
            final long group1 = o1.messageOwner.grouped_id;
            final long group2 = o2.messageOwner.grouped_id;
            if (mid1 < 0 && mid2 < 0) {
                if (group1 != 0 && group1 == group2) {
                    return -Integer.compare(mid1, mid2);
                }
                return Integer.compare(mid2, mid1);
            } else {
                if (group1 != 0 && group1 == group2) {
                    return -Integer.compare(mid2, mid1);
                }
                return Integer.compare(mid1, mid2);
            }
        });
    }

    private void updateEmptyView() {
        if (emptyView == null) {
            return;
        }
        if (messages.isEmpty()) {
            if (searching) {
                if (searchPoolLoading) {
                    emptyView.setText("正在搜索…");
                } else if (searchQuery != null && !searchQuery.trim().isEmpty()) {
                    emptyView.setText("没有找到相关歌曲");
                } else {
                    emptyView.setText("音乐库还是空的\n在聊天里长按音乐消息，选择「添加到音乐」");
                }
            } else if (loading) {
                emptyView.setText("正在加载…");
            } else {
                emptyView.setText("这个分类还没有歌曲\n在聊天里长按音乐消息，选择「添加到音乐」");
            }
            emptyView.setVisibility(View.VISIBLE);
        } else {
            emptyView.setVisibility(View.GONE);
        }
    }

    private boolean playMessage(MessageObject messageObject) {
        if (messageObject == null || messages.isEmpty()) {
            return false;
        }
        return MediaController.getInstance().setPlaylist(
                new ArrayList<>(messages), messageObject, 0, false, null);
    }

    /** 聊天列表式行：左侧圆形音乐图标、歌名/歌手、右侧时长，按下有扩散水波纹。 */
    private class MusicRowCell extends FrameLayout {

        private final TextView titleView;
        private final TextView subtitleView;
        private final TextView durationView;
        private final TextView statusView;
        private final ImageView avatarView;
        private final ImageView menuView;
        private MessageObject currentObject;

        private final Paint ripplePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private ValueAnimator rippleAnimator;
        private float rippleX, rippleY;
        private float rippleRadiusProgress;
        private float rippleAlphaProgress;

        MusicRowCell(Context context) {
            super(context);
            setWillNotDraw(false);
            setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));

            avatarView = new ImageView(context);
            avatarView.setImageResource(R.drawable.msg_filled_data_music);
            avatarView.setColorFilter(Color.WHITE);
            addView(avatarView, LayoutHelper.createFrame(44, 44, Gravity.LEFT | Gravity.CENTER_VERTICAL, 12, 0, 0, 0));

            titleView = new TextView(context);
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
            titleView.setTypeface(AndroidUtilities.bold());
            titleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
            titleView.setSingleLine(true);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            addView(titleView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.LEFT | Gravity.TOP, 68, 11, 64, 0));

            subtitleView = new TextView(context);
            subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            subtitleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
            subtitleView.setSingleLine(true);
            subtitleView.setEllipsize(TextUtils.TruncateAt.END);
            addView(subtitleView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.LEFT | Gravity.TOP, 68, 32, 64, 0));

            durationView = new TextView(context);
            durationView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            durationView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
            addView(durationView, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.RIGHT | Gravity.TOP, 0, 13, 52, 0));

            statusView = new TextView(context);
            statusView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
            statusView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
            addView(statusView, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.RIGHT | Gravity.TOP, 0, 35, 52, 0));

            menuView = new ImageView(context);
            menuView.setImageResource(R.drawable.msg_actions);
            menuView.setColorFilter(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
            menuView.setScaleType(ImageView.ScaleType.CENTER);
            menuView.setContentDescription("更多");
            menuView.setOnClickListener(v -> {
                if (currentObject != null) {
                    showTrackMenu(currentObject, menuView);
                }
            });
            addView(menuView, LayoutHelper.createFrame(40, 48, Gravity.RIGHT | Gravity.CENTER_VERTICAL, 0, 0, 4, 0));
        }

        void setMessageObject(MessageObject object) {
            currentObject = object;
            String title = object.getMusicTitle();
            if (TextUtils.isEmpty(title)) {
                title = object.getMusicAuthor();
            }
            titleView.setText(title == null ? "" : title.replace('\n', ' '));
            final String author = object.getMusicAuthor();
            subtitleView.setText(author == null ? "" : author.replace('\n', ' '));
            final int duration = (int) object.getDuration();
            durationView.setText(duration > 0 ? AndroidUtilities.formatDuration(duration, false) : "");

            final GradientDrawable background = new GradientDrawable();
            background.setShape(GradientDrawable.OVAL);
            background.setColor(AVATAR_COLORS[Math.abs(object.getId()) % AVATAR_COLORS.length]);
            avatarView.setBackground(background);

            object.checkMediaExistance(false);
            updateDownloadState();
        }

        /** 显示下载状态：已下载 / 下载中 xx% / 排队中 / 未下载。 */
        void updateDownloadState() {
            if (currentObject == null || statusView == null) {
                return;
            }
            if (currentObject.attachPathExists || currentObject.mediaExists) {
                statusView.setText("已下载");
                statusView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGreenText));
                return;
            }
            final String fileName = currentObject.getFileName();
            if (!TextUtils.isEmpty(fileName) && FileLoader.getInstance(currentAccount).isLoadingFile(fileName)) {
                final Float progress = ImageLoader.getInstance().getFileProgress(fileName);
                if (progress != null && progress > 0f) {
                    statusView.setText("下载中 " + (int) (progress * 100) + "%");
                } else {
                    statusView.setText("排队中");
                }
                statusView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText));
            } else {
                statusView.setText("未下载");
                statusView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            final int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                rippleX = event.getX();
                rippleY = event.getY();
                startRipple();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                fadeRipple();
            }
            return super.onTouchEvent(event);
        }

        @Override
        public void setPressed(boolean pressed) {
            super.setPressed(pressed);
            if (!pressed) {
                fadeRipple();
            }
        }

        private void startRipple() {
            if (rippleAnimator != null) {
                rippleAnimator.cancel();
            }
            rippleRadiusProgress = 0f;
            rippleAlphaProgress = 1f;
            rippleAnimator = ValueAnimator.ofFloat(0f, 1f);
            rippleAnimator.setDuration(240);
            rippleAnimator.setInterpolator(CubicBezierInterpolator.EASE_OUT);
            rippleAnimator.addUpdateListener(animation -> {
                rippleRadiusProgress = (float) animation.getAnimatedValue();
                invalidate();
            });
            rippleAnimator.start();
        }

        private void fadeRipple() {
            if (rippleAnimator != null) {
                rippleAnimator.cancel();
            }
            if (rippleAlphaProgress <= 0f) {
                return;
            }
            final float startAlpha = rippleAlphaProgress;
            final float startRadius = rippleRadiusProgress;
            rippleAnimator = ValueAnimator.ofFloat(0f, 1f);
            rippleAnimator.setDuration(180);
            rippleAnimator.addUpdateListener(animation -> {
                final float progress = (float) animation.getAnimatedValue();
                rippleAlphaProgress = startAlpha * (1f - progress);
                rippleRadiusProgress = Math.max(startRadius, progress);
                invalidate();
            });
            rippleAnimator.start();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (rippleAlphaProgress > 0f && rippleRadiusProgress > 0f) {
                final float maxRadius = (float) Math.hypot(
                        Math.max(rippleX, getWidth() - rippleX),
                        Math.max(rippleY, getHeight() - rippleY));
                final int color = Theme.getColor(Theme.key_listSelector);
                final int baseAlpha = Math.min(255, (int) (Color.alpha(color) * 2.2f));
                ripplePaint.setColor(color);
                ripplePaint.setAlpha((int) (baseAlpha * rippleAlphaProgress));
                canvas.save();
                canvas.clipRect(0, 0, getWidth(), getHeight());
                canvas.drawCircle(rippleX, rippleY, maxRadius * rippleRadiusProgress, ripplePaint);
                canvas.restore();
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
            final MusicRowCell cell = new MusicRowCell(context);
            cell.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, AndroidUtilities.dp(64)));
            return new RecyclerListView.Holder(cell);
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            ((MusicRowCell) holder.itemView).setMessageObject(messages.get(position));
        }

        @Override
        public int getItemCount() {
            return messages.size();
        }
    }
}
