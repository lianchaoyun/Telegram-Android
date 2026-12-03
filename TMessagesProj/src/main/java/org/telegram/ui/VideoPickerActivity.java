package org.telegram.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONArray;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.messenger.YunVideoApi;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;

import java.util.ArrayList;

/**
 * 挑选视频：双列封面网格，固定 seed 保证顺序稳定，点开后按列表顺序继续刷。
 */
public class VideoPickerActivity extends BaseFragment {

    private static final int MENU_FILTER = 1;
    private static final int FIXED_SEED = 20240101;

    private final boolean hasMainTabs;
    private String interest;

    private final ArrayList<YunVideoApi.Item> items = new ArrayList<>();
    private RecyclerView gridView;
    private Adapter adapter;
    private boolean loading;
    private boolean ended;
    private int nextPage;

    public VideoPickerActivity() {
        this(null);
    }

    public VideoPickerActivity(Bundle args) {
        super(args);
        hasMainTabs = args != null && args.getBoolean("hasMainTabs", false);
        interest = args != null ? args.getString("interest", null) : null;
    }

    @Override
    public View createView(Context context) {
        actionBar.setAllowOverlayTitle(hasMainTabs);
        actionBar.setOccupyStatusBar(true);
        // 与 VideoFeedActivity 一致：overlay 模式下不能用全透明背景，
        // 否则下一层 Fragment 的标题和菜单会透出来。
        actionBar.setBackgroundColor(hasMainTabs ? 0xB3000000 : Color.BLACK);
        actionBar.setTitleColor(Color.WHITE);
        actionBar.setItemsColor(Color.WHITE, false);
        actionBar.setTitle(hasMainTabs ? "视频" : "列表");
        if (!hasMainTabs) {
            actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        }

        final ActionBarMenuItem menuItem = actionBar.createMenu().addItem(10, R.drawable.ic_ab_other);
        menuItem.addSubItem(11, R.drawable.msg_actions, "随机刷");
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == 10) {
                    showFilterMenu(menuItem);
                } else if (id == 11) {
                    openRandomFeed();
                }
            }
        });

        final FrameLayout container = new FrameLayout(context);
        container.setBackgroundColor(Color.BLACK);
        if (hasMainTabs) {
            container.setPadding(0, AndroidUtilities.dp(56) + AndroidUtilities.statusBarHeight, 0, 0);
        }

        gridView = new RecyclerView(context);
        gridView.setLayoutManager(new GridLayoutManager(context, 2));
        gridView.setAdapter(adapter = new Adapter(context));
        gridView.setBackgroundColor(Color.BLACK);
        gridView.setPadding(0, 0, 0, AndroidUtilities.navigationBarHeight
                + (hasMainTabs ? AndroidUtilities.dp(DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS) : AndroidUtilities.dp(8)));
        gridView.setClipToPadding(false);
        gridView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                final GridLayoutManager manager = (GridLayoutManager) gridView.getLayoutManager();
                if (manager != null && manager.findLastVisibleItemPosition() >= items.size() - 6) {
                    loadMore();
                }
            }
        });
        container.addView(gridView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        fragmentView = container;
        loadFirst();
        return fragmentView;
    }

    private void showFilterMenu(View anchor) {
        final ItemOptions options = ItemOptions.makeOptions(this, anchor);
        options.add(R.drawable.msg_actions, "全部", () -> setFilter(null));
        options.add(R.drawable.msg_actions, "绅士", () -> setFilter("绅士"));
        options.add(R.drawable.msg_actions, "女儿", () -> setFilter("女儿"));
        options.add(R.drawable.msg_actions, "国漫", () -> setFilter("国漫"));
        options.show();
    }

    private void setFilter(String value) {
        if (TextUtils.equals(interest, value)) {
            return;
        }
        interest = value;
        items.clear();
        ended = false;
        nextPage = 0;
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
        loadFirst();
    }

    private void loadFirst() {
        if (loading) {
            return;
        }
        loading = true;
        YunVideoApi.fetch(FIXED_SEED, 0, 30, interest, (list, seed, error) -> {
            loading = false;
            if (adapter == null) {
                return;
            }
            items.clear();
            if (!error) {
                items.addAll(list);
            }
            adapter.notifyDataSetChanged();
            ended = list.isEmpty();
            nextPage = 1;
        });
    }

    private void loadMore() {
        if (loading || ended) {
            return;
        }
        loading = true;
        YunVideoApi.fetch(FIXED_SEED, nextPage, 30, interest, (list, seed, error) -> {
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

    private void openRandomFeed() {
        final Bundle args = new Bundle();
        args.putBoolean("hasMainTabs", false);
        args.putBoolean("pushed", true);
        presentFragment(new VideoFeedActivity(args));
    }

    private void openFeed(int position) {
        final JSONArray array = new JSONArray();
        for (int i = 0; i < items.size(); i++) {
            try {
                array.put(new org.json.JSONObject(items.get(i).toJson()));
            } catch (Throwable ignore) {
            }
        }
        final Bundle args = new Bundle();
        args.putBoolean("hasMainTabs", hasMainTabs);
        args.putBoolean("pushed", true);
        args.putBoolean("ordered", true);
        args.putInt("seed", FIXED_SEED);
        args.putInt("startIndex", position);
        args.putInt("nextPage", nextPage);
        if (!TextUtils.isEmpty(interest)) {
            args.putString("interest", interest);
        }
        args.putString("items", array.toString());
        presentFragment(new VideoFeedActivity(args));
    }

    private class Adapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

        private final Context context;

        Adapter(Context context) {
            this.context = context;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            final Cell cell = new Cell(context);
            cell.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, AndroidUtilities.dp(230)));
            return new RecyclerView.ViewHolder(cell) {
            };
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            ((Cell) holder.itemView).bind(items.get(position), position);
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }

    private class Cell extends FrameLayout {

        private final ImageView coverView;
        private final TextView titleView;
        private final TextView typeView;

        Cell(Context context) {
            super(context);
            setPadding(AndroidUtilities.dp(4), AndroidUtilities.dp(4), AndroidUtilities.dp(4), AndroidUtilities.dp(4));

            final FrameLayout card = new FrameLayout(context);
            final GradientDrawable cardBackground = new GradientDrawable();
            cardBackground.setColor(0xFF151515);
            cardBackground.setCornerRadius(AndroidUtilities.dp(10));
            card.setBackground(cardBackground);
            addView(card, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

            coverView = new ImageView(context);
            coverView.setScaleType(ImageView.ScaleType.CENTER_CROP);
            card.addView(coverView, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

            final View scrim = new View(context);
            scrim.setBackground(new GradientDrawable(
                    GradientDrawable.Orientation.BOTTOM_TOP,
                    new int[]{0xB3000000, 0x00000000}));
            card.addView(scrim, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, 70, Gravity.BOTTOM));

            titleView = new TextView(context);
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            titleView.setTextColor(Color.WHITE);
            titleView.setMaxLines(1);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(titleView, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT,
                    Gravity.LEFT | Gravity.BOTTOM, 10, 0, 10, 8));

            typeView = new TextView(context);
            typeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            typeView.setTextColor(0xCCFFFFFF);
            typeView.setBackgroundColor(0x66000000);
            typeView.setPadding(AndroidUtilities.dp(6), AndroidUtilities.dp(2), AndroidUtilities.dp(6), AndroidUtilities.dp(2));
            card.addView(typeView, LayoutHelper.createFrame(
                    LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT,
                    Gravity.RIGHT | Gravity.TOP, 0, 8, 8, 0));
        }

        void bind(YunVideoApi.Item item, int position) {
            titleView.setText(TextUtils.isEmpty(item.title) ? item.group : item.title);
            typeView.setText(item.isImage() ? "图片" : "视频");
            YunVideoApi.loadImage(item.coverFull(), coverView);
            setOnClickListener(v -> openFeed(position));
        }
    }
}
