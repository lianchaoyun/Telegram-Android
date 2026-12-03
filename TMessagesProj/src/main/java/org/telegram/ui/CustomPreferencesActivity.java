package org.telegram.ui;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.R;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.YunPrefs;
import org.telegram.messenger.browser.Browser;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.CustomServerConfig;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.Switch;

/**
 * 自定义页：把服务器、应用图标与名称、实验室和底部 tab 开关收拢到一处。
 * 只新增页面，不改上游的设置结构。
 */
public class CustomPreferencesActivity extends BaseFragment {

    private LinearLayout serverValueView;
    private LinearLayout tabsCard;
    private LinearLayout videoBaseRow;

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle("自定义");
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        ScrollView scrollView = new ScrollView(context);
        scrollView.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));
        scrollView.setFillViewport(true);

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(16), AndroidUtilities.dp(16), AndroidUtilities.dp(24));
        scrollView.addView(root, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT));

        root.addView(createHeroCard(context), cardParams(0));

        LinearLayout versionCard = createCard(context);
        LinearLayout versionRow = new LinearLayout(context);
        versionRow.setOrientation(LinearLayout.HORIZONTAL);
        versionRow.setGravity(Gravity.CENTER_VERTICAL);
        versionRow.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(10), AndroidUtilities.dp(16), AndroidUtilities.dp(10));

        TextView versionView = new TextView(context);
        versionView.setText("客户端版本 " + BuildVars.BUILD_VERSION_STRING + " (" + SharedConfig.buildVersion() + ")");
        versionView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        versionView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        versionRow.addView(versionView, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView checkView = new TextView(context);
        checkView.setText("检查更新");
        checkView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        checkView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText));
        checkView.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(4), AndroidUtilities.dp(8), AndroidUtilities.dp(4));
        checkView.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), Theme.RIPPLE_MASK_ALL));
        checkView.setOnClickListener(v -> {
            if (getParentActivity() instanceof LaunchActivity) {
                ((LaunchActivity) getParentActivity()).checkAppUpdate(true, null);
                Toast.makeText(getParentActivity(), "正在检查更新…", Toast.LENGTH_SHORT).show();
            }
        });
        versionRow.addView(checkView);

        TextView downloadView = new TextView(context);
        downloadView.setText("下载页");
        downloadView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        downloadView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText));
        downloadView.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(4), AndroidUtilities.dp(8), AndroidUtilities.dp(4));
        downloadView.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), Theme.RIPPLE_MASK_ALL));
        downloadView.setOnClickListener(v -> {
            if (getParentActivity() != null) {
                Browser.openUrlInSystemBrowser(getParentActivity(), "http://192.168.8.101/apps/download/");
            }
        });
        versionRow.addView(downloadView);

        versionCard.addView(versionRow);
        root.addView(versionCard, cardParams(12));

        LinearLayout connectCard = createCard(context);
        serverValueView = addClickableRow(context, connectCard, "服务器", "连接地址与端口", v -> {
            CustomServerConfig.showDialog(getParentActivity(), currentAccount, false, () -> {
                if (serverValueView != null) {
                    updateServerValue(serverValueView);
                }
            });
        });
        // 视频接口地址紧跟「服务器」：两者都是服务端地址配置
        videoBaseRow = addClickableRow(context, connectCard, "视频接口地址", "短视频与图片的服务器地址", v -> showVideoBaseUrlDialog());
        updateVideoBaseRow();
        addClickableRow(context, connectCard, "应用图标与名称", "切换桌面名称与图标", v -> {
            presentFragment(new IconNameActivity());
        });
        root.addView(connectCard, cardParams(12));

        tabsCard = createCard(context);
        addSwitchRow(context, tabsCard, "聊天", YunPrefs.isTabVisible(YunPrefs.TAB_CHATS), (view, checked) -> {
            YunPrefs.setTabVisible(YunPrefs.TAB_CHATS, checked);
            showRestartHint();
        });
        addSwitchRow(context, tabsCard, "联系人", YunPrefs.isTabVisible(YunPrefs.TAB_CONTACTS), (view, checked) -> {
            YunPrefs.setTabVisible(YunPrefs.TAB_CONTACTS, checked);
            showRestartHint();
        });
        addSwitchRow(context, tabsCard, "通话", getUserConfig().showCallsTab, (view, checked) -> {
            getUserConfig().setShowCallsTab(checked);
            showRestartHint();
        });
        addSwitchRow(context, tabsCard, "音乐", YunPrefs.isTabVisible(YunPrefs.TAB_MUSIC), (view, checked) -> {
            YunPrefs.setTabVisible(YunPrefs.TAB_MUSIC, checked);
            showRestartHint();
        });
        addSwitchRow(context, tabsCard, "视频", YunPrefs.isTabVisible(YunPrefs.TAB_VIDEO), (view, checked) -> {
            YunPrefs.setTabVisible(YunPrefs.TAB_VIDEO, checked);
            showRestartHint();
        });
        addSwitchRow(context, tabsCard, "设置", YunPrefs.isTabVisible(YunPrefs.TAB_SETTINGS), (view, checked) -> {
            YunPrefs.setTabVisible(YunPrefs.TAB_SETTINGS, checked);
            showRestartHint();
        });
        addStaticRow(context, tabsCard, "我的", "固定显示，不可关闭", true);
        root.addView(tabsCard, cardParams(12));

        TextView hint = new TextView(context);
        hint.setText("修改底部 tab 后需要重启应用才会生效。隐藏的 tab 无法通过左右滑动进入。「我的」页面也可以进入设置。");
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hint.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        hint.setLineSpacing(AndroidUtilities.dp(2), 1f);
        hint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hintParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hintParams.topMargin = AndroidUtilities.dp(16);
        root.addView(hint, hintParams);

        fragmentView = scrollView;
        return fragmentView;
    }

    private void updateServerValue(LinearLayout row) {
        TextView value = (TextView) row.getChildAt(1);
        String summary = ConnectionsManager.getCustomServerSummary(currentAccount);
        value.setText(summary == null || summary.isEmpty() ? "官方服务器" : summary);
    }

    private void showRestartHint() {
        if (getParentActivity() != null) {
            Toast.makeText(getParentActivity(), "重启应用后生效", Toast.LENGTH_SHORT).show();
        }
    }

    private View createHeroCard(Context context) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable background = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF3B82F6, 0xFF6FB1FF});
        background.setCornerRadius(AndroidUtilities.dp(20));
        card.setBackground(background);
        card.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(20), AndroidUtilities.dp(20), AndroidUtilities.dp(20));

        TextView title = new TextView(context);
        title.setText("自定义");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        title.setTextColor(0xFFFFFFFF);
        title.setTypeface(AndroidUtilities.getTypeface("fonts/rmedium.ttf"));
        card.addView(title);

        TextView subtitle = new TextView(context);
        subtitle.setText("服务器 · 图标名称 · 实验室 · 底部 tab");
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        subtitle.setTextColor(0xCCFFFFFF);
        LinearLayout.LayoutParams subtitleParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        subtitleParams.topMargin = AndroidUtilities.dp(6);
        card.addView(subtitle, subtitleParams);
        return card;
    }

    private LinearLayout createCard(Context context) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable background = new GradientDrawable();
        background.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        background.setCornerRadius(AndroidUtilities.dp(16));
        card.setBackground(background);
        return card;
    }

    private LinearLayout addClickableRow(Context context, LinearLayout card, String title, String subtitle, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(12), AndroidUtilities.dp(16), AndroidUtilities.dp(12));
        row.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), Theme.RIPPLE_MASK_ALL));
        row.setOnClickListener(onClick);

        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        row.addView(texts, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView titleView = new TextView(context);
        titleView.setText(title);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        titleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        texts.addView(titleView);

        TextView subtitleView = new TextView(context);
        subtitleView.setText(subtitle);
        subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        subtitleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        texts.addView(subtitleView);

        TextView value = new TextView(context);
        value.setText("");
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        value.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        value.setGravity(Gravity.END);
        row.addView(value, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        if ("服务器".equals(title)) {
            updateServerValue(row);
        }

        card.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        addDivider(context, card);
        return row;
    }

    private void updateVideoBaseRow() {
        if (videoBaseRow != null && videoBaseRow.getChildCount() > 1) {
            final View value = videoBaseRow.getChildAt(1);
            if (value instanceof TextView) {
                ((TextView) value).setText(YunPrefs.getVideoBaseUrl());
            }
        }
    }

    private void showVideoBaseUrlDialog() {
        if (getParentActivity() == null) {
            return;
        }
        final EditTextBoldCursor editText = new EditTextBoldCursor(getParentActivity());
        editText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        editText.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        editText.setHintTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteHintText));
        editText.setBackgroundDrawable(Theme.createEditTextDrawable(getParentActivity(), true));
        editText.setText(YunPrefs.getVideoBaseUrl());
        editText.setHint(YunPrefs.VIDEO_BASE_URL_DEFAULT);
        editText.setSelection(editText.getText().length());

        final LinearLayout wrapper = new LinearLayout(getParentActivity());
        wrapper.setOrientation(LinearLayout.VERTICAL);
        wrapper.setPadding(AndroidUtilities.dp(24), AndroidUtilities.dp(8), AndroidUtilities.dp(24), 0);
        wrapper.addView(editText, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(getParentActivity())
                .setTitle("视频接口地址")
                .setView(wrapper)
                .setPositiveButton("保存", (dialog, which) -> {
                    String value = editText.getText().toString().trim();
                    while (value.endsWith("/")) {
                        value = value.substring(0, value.length() - 1);
                    }
                    if (TextUtils.isEmpty(value) || (!value.startsWith("http://") && !value.startsWith("https://"))) {
                        Toast.makeText(getParentActivity(), "请输入 http:// 或 https:// 开头的地址", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    YunPrefs.setVideoBaseUrl(value);
                    updateVideoBaseRow();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void addInfoRow(Context context, LinearLayout card, String label, String value, boolean divider) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(14), AndroidUtilities.dp(16), AndroidUtilities.dp(14));

        TextView labelView = new TextView(context);
        labelView.setText(label);
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        labelView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        row.addView(labelView, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView valueView = new TextView(context);
        valueView.setText(value);
        valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        valueView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        valueView.setGravity(Gravity.END);
        row.addView(valueView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        card.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        if (divider) {
            addDivider(context, card);
        }
    }

    private void addActionRow(Context context, LinearLayout card, String title, String subtitle, boolean primary, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(12), AndroidUtilities.dp(16), AndroidUtilities.dp(12));
        row.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), Theme.RIPPLE_MASK_ALL));
        row.setOnClickListener(onClick);

        TextView titleView = new TextView(context);
        titleView.setText(title);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        titleView.setTextColor(primary ? Theme.getColor(Theme.key_windowBackgroundWhiteBlueText) : Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        row.addView(titleView);

        TextView subtitleView = new TextView(context);
        subtitleView.setText(subtitle);
        subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        subtitleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        row.addView(subtitleView);

        card.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        addDivider(context, card);
    }

    private void addSwitchRow(Context context, LinearLayout card, String title, boolean checked, final org.telegram.ui.Components.Switch.OnCheckedChangeListener listener) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(10), AndroidUtilities.dp(16), AndroidUtilities.dp(10));

        TextView titleView = new TextView(context);
        titleView.setText(title);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        titleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        row.addView(titleView, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Switch switchView = new Switch(context, resourceProvider);
        switchView.setColors(Theme.key_switchTrack, Theme.key_switchTrackChecked, Theme.key_windowBackgroundWhite, Theme.key_windowBackgroundWhite);
        switchView.setChecked(checked, false);
        switchView.setOnCheckedChangeListener(listener);
        // Switch 组件本身不处理触摸，必须由行/开关自己切换
        final Switch toggle = switchView;
        row.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), Theme.RIPPLE_MASK_ALL));
        row.setOnClickListener(v -> toggle.setChecked(!toggle.isChecked(), true));
        switchView.setOnClickListener(v -> toggle.setChecked(!toggle.isChecked(), true));
        row.addView(switchView, new LinearLayout.LayoutParams(
                AndroidUtilities.dp(37), AndroidUtilities.dp(22)));

        card.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        addDivider(context, card);
    }

    private void addStaticRow(Context context, LinearLayout card, String title, String subtitle, boolean last) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(12), AndroidUtilities.dp(16), AndroidUtilities.dp(12));

        TextView titleView = new TextView(context);
        titleView.setText(title);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        titleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        row.addView(titleView, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView value = new TextView(context);
        value.setText(subtitle);
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        value.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        row.addView(value);

        card.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        if (!last) {
            addDivider(context, card);
        }
    }

    private void addDivider(Context context, LinearLayout card) {
        View line = new View(context);
        line.setBackgroundColor(Theme.getColor(Theme.key_divider));
        LinearLayout.LayoutParams lineParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, AndroidUtilities.dp(1)));
        lineParams.leftMargin = AndroidUtilities.dp(16);
        card.addView(line, lineParams);
    }

    private LinearLayout.LayoutParams cardParams(int topMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = AndroidUtilities.dp(topMargin);
        return params;
    }
}
