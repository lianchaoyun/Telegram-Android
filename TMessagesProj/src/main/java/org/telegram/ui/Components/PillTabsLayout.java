package org.telegram.ui.Components;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.ActionBar.Theme;

import java.util.ArrayList;

/**
 * 圆角药丸样式的分类 tab 条。
 *
 * 视觉对齐聊天页的搜索分类 tab（DialogsActivity 里
 * ViewPagerFixed.TabsView + SELECTOR_TYPE_BUBBLE_STYLE）：
 * 选中项是带渐变底和描边的圆角药丸，未选中项只有文字。
 *
 * 与 ScrollSlidingTextTabStrip 的区别：没有下划线指示器，
 * 选中态用背景块表示，因此也不需要 ViewPager 驱动。
 */
public class PillTabsLayout extends HorizontalScrollView {

    public interface Delegate {
        void onTabSelected(int id);

        /** 长按 tab，返回 true 表示已处理（不再走默认行为）。 */
        boolean showOptions(int id, View view);
    }

    private final LinearLayout container;
    private final Theme.ResourcesProvider resourcesProvider;
    private final ArrayList<Integer> tabIds = new ArrayList<>();
    private final ArrayList<TextView> tabViews = new ArrayList<>();

    private Delegate delegate;
    private int selectedId = -1;

    public PillTabsLayout(Context context, Theme.ResourcesProvider resourcesProvider) {
        super(context);
        this.resourcesProvider = resourcesProvider;
        setHorizontalScrollBarEnabled(false);
        setOverScrollMode(OVER_SCROLL_NEVER);
        setClipToPadding(false);

        container = new LinearLayout(context);
        container.setOrientation(LinearLayout.HORIZONTAL);
        container.setGravity(Gravity.CENTER_VERTICAL);
        addView(container, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));

        setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(7),
                AndroidUtilities.dp(12), AndroidUtilities.dp(7));
        setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite, resourcesProvider));
    }

    public void setDelegate(Delegate delegate) {
        this.delegate = delegate;
    }

    public void addTextTab(int id, CharSequence text) {
        final TextView view = new TextView(getContext());
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        view.setGravity(Gravity.CENTER);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setTypeface(AndroidUtilities.bold());
        view.setPadding(AndroidUtilities.dp(14), 0, AndroidUtilities.dp(14), 0);
        view.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, AndroidUtilities.dp(34)));
        view.setTag(id);

        view.setOnClickListener(v -> {
            final int tabId = (Integer) v.getTag();
            if (tabId == selectedId) {
                return;
            }
            selectTab(tabId);
            if (delegate != null) {
                delegate.onTabSelected(tabId);
            }
        });
        view.setOnLongClickListener(v -> {
            final int tabId = (Integer) v.getTag();
            return delegate != null && delegate.showOptions(tabId, v);
        });

        tabIds.add(id);
        tabViews.add(view);
        container.addView(view);
        applyStyle(view, false);
    }

    /** 清空所有 tab。 */
    public void removeTabs() {
        container.removeAllViews();
        tabIds.clear();
        tabViews.clear();
        selectedId = -1;
    }

    /** 兼容 ScrollSlidingTextTabStrip 的调用顺序，实际无需额外处理。 */
    public void finishAddingTabs() {
        updateSelection();
    }

    /** 兼容 ScrollSlidingTextTabStrip.resetTab()。 */
    public void resetTab() {
        selectedId = -1;
    }

    /**
     * 设置初始选中项，不回调 onTabSelected
     * （避免重建列表时重复刷新）。
     */
    public void setInitialTabId(int id) {
        selectedId = id;
        updateSelection();
    }

    /** 主动切换选中项，会回调 delegate。 */
    public void selectTab(int id) {
        if (id < 0 || id >= tabIds.size()) {
            return;
        }
        selectedId = id;
        updateSelection();
    }

    public int getSelectedId() {
        return selectedId;
    }

    private void updateSelection() {
        for (int i = 0; i < tabViews.size(); i++) {
            applyStyle(tabViews.get(i), tabIds.get(i) == selectedId);
        }
    }

    private void applyStyle(TextView view, boolean selected) {
        final int accent = Theme.getColor(Theme.key_profile_tabSelectedLine, resourcesProvider);
        final GradientDrawable background = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{
                        withAlpha(accent, 0x46),
                        withAlpha(accent, 0x1C)});
        background.setCornerRadius(AndroidUtilities.dpf2(12));
        if (selected) {
            background.setStroke(AndroidUtilities.dp(1), accent);
            view.setTextColor(Theme.getColor(Theme.key_profile_tabSelectedText, resourcesProvider));
        } else {
            view.setTextColor(Theme.getColor(Theme.key_profile_tabText, resourcesProvider));
        }
        view.setBackground(background);
    }

    /** 给颜色加透明度，保留 RGB 不变。 */
    private static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }
}
