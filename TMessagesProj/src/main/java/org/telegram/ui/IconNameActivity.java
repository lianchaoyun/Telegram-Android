package org.telegram.ui;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;

import java.util.ArrayList;

/**
 * 定制页面：分别选择桌面名称和桌面图标。
 * 组合在 AndroidManifest 里预先声明为 activity-alias，这里只负责启用其中一个、禁用其余。
 */
public class IconNameActivity extends BaseFragment {

    private static final String PREFS = "yun_icon_choice";

    private static final String[] NAME_IDS = {"Yun", "Yunai", "Xiaowu", "XiaowuCn", "Xiaoyixian", "Telegram"};
    private static final String[] NAME_LABELS = {"Yun", "Yunai", "xiaowu", "小舞", "小医仙", "Telegram"};
    private static final String[] NAME_DESC = {"默认名称", "Yun 变体", "小舞拼音", "角色名", "角色名", "官方名称"};

    private static final String[] ICON_IDS = {"A", "B", "C", "D"};
    private static final String[] ICON_LABELS = {"白裙", "金裙", "紫发", "默认"};
    private static final int[] ICON_RES = {
            R.mipmap.icon_a_launcher,
            R.mipmap.icon_b_launcher,
            R.mipmap.icon_c_launcher,
            R.mipmap.icon_a_launcher
    };

    private LinearLayout content;
    private String currentName = "Yun";
    private String currentIcon = "D";

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String aliasOf(String nameId, String iconId) {
        if ("Yun".equals(nameId) && "D".equals(iconId)) {
            return "org.telegram.messenger.DefaultIcon";
        }
        return "org.telegram.messenger.Pick" + nameId + iconId;
    }

    private static ArrayList<String> allAliases() {
        ArrayList<String> out = new ArrayList<>();
        out.add("org.telegram.messenger.DefaultIcon");
        for (String n : NAME_IDS) {
            for (String i : ICON_IDS) {
                if ("Yun".equals(n) && "D".equals(i)) {
                    continue;
                }
                out.add(aliasOf(n, i));
            }
        }
        return out;
    }

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle("应用图标与名称");
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        currentName = prefs().getString("name", "Yun");
        currentIcon = prefs().getString("icon", "D");

        ScrollView scrollView = new ScrollView(context);
        scrollView.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));
        scrollView.setFillViewport(true);

        content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(12), AndroidUtilities.dp(16), AndroidUtilities.dp(24));
        scrollView.addView(content, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT));

        rebuild(context);

        fragmentView = scrollView;
        return fragmentView;
    }

    private void rebuild(Context context) {
        content.removeAllViews();

        TextView hint = new TextView(context);
        hint.setText("名称和图标可以任意搭配，切换后桌面图标会立即变化（部分启动器会短暂关闭应用）。");
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        hint.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        hint.setLineSpacing(AndroidUtilities.dp(2), 1f);
        content.addView(hint, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, AndroidUtilities.dp(14)));

        addSectionTitle(context, "名称");
        LinearLayout nameCard = createCard(context);
        for (int i = 0; i < NAME_IDS.length; i++) {
            final String id = NAME_IDS[i];
            addRow(context, nameCard, NAME_LABELS[i], NAME_DESC[i], null, id.equals(currentName), () -> {
                currentName = id;
                apply();
                rebuild(context);
            });
            if (i != NAME_IDS.length - 1) {
                addDivider(context, nameCard);
            }
        }
        content.addView(nameCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, AndroidUtilities.dp(16)));

        addSectionTitle(context, "图标");
        LinearLayout iconCard = createCard(context);
        for (int i = 0; i < ICON_IDS.length; i++) {
            final String id = ICON_IDS[i];
            Drawable preview = ApplicationLoader.applicationContext.getDrawable(ICON_RES[i]);
            addRow(context, iconCard, ICON_LABELS[i], i == 3 ? "默认图标（与白裙相同）" : "人物头像", preview, id.equals(currentIcon), () -> {
                currentIcon = id;
                apply();
                rebuild(context);
            });
            if (i != ICON_IDS.length - 1) {
                addDivider(context, iconCard);
            }
        }
        content.addView(iconCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        TextView footer = new TextView(context);
        footer.setText("当前：" + labelOf(NAME_LABELS, NAME_IDS, currentName) + " · " + labelOf(ICON_LABELS, ICON_IDS, currentIcon));
        footer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        footer.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        footer.setGravity(Gravity.CENTER);
        content.addView(footer, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, AndroidUtilities.dp(18), 0, 0));
    }

    private static String labelOf(String[] labels, String[] ids, String id) {
        for (int i = 0; i < ids.length; i++) {
            if (ids[i].equals(id)) {
                return labels[i];
            }
        }
        return id;
    }

    private void apply() {
        prefs().edit().putString("name", currentName).putString("icon", currentIcon).apply();
        try {
            final String pkg = ApplicationLoader.applicationContext.getPackageName();
            final PackageManager pm = ApplicationLoader.applicationContext.getPackageManager();
            final String target = aliasOf(currentName, currentIcon);
            pm.setComponentEnabledSetting(new ComponentName(pkg, target),
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
            for (String alias : allAliases()) {
                if (!alias.equals(target)) {
                    pm.setComponentEnabledSetting(new ComponentName(pkg, alias),
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
                }
            }
        } catch (Exception e) {
            Toast.makeText(ApplicationLoader.applicationContext, "切换失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void addSectionTitle(Context context, String title) {
        TextView view = new TextView(context);
        view.setText(title);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        view.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        view.setPadding(AndroidUtilities.dp(6), 0, 0, AndroidUtilities.dp(8));
        content.addView(view, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
    }

    private LinearLayout createCard(Context context) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable background = new GradientDrawable();
        background.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        background.setCornerRadius(AndroidUtilities.dp(14));
        card.setBackground(background);
        return card;
    }

    private void addDivider(Context context, LinearLayout card) {
        View divider = new View(context);
        divider.setBackgroundColor(0x14000000);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1);
        lp.leftMargin = AndroidUtilities.dp(16);
        lp.rightMargin = AndroidUtilities.dp(16);
        divider.setLayoutParams(lp);
        card.addView(divider);
    }

    private void addRow(Context context, LinearLayout card, String title, String subtitle,
                        Drawable preview, boolean checked, Runnable onTap) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(12), AndroidUtilities.dp(16), AndroidUtilities.dp(12));

        if (preview != null) {
            ImageView image = new ImageView(context);
            image.setImageDrawable(preview);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(AndroidUtilities.dp(40), AndroidUtilities.dp(40));
            lp.rightMargin = AndroidUtilities.dp(12);
            image.setLayoutParams(lp);
            row.addView(image);
        }

        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView name = new TextView(context);
        name.setText(title);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        name.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        texts.addView(name, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        if (subtitle != null && subtitle.length() > 0) {
            TextView sub = new TextView(context);
            sub.setText(subtitle);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            sub.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
            texts.addView(sub, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }
        row.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

        TextView check = new TextView(context);
        check.setText(checked ? "✓" : "");
        check.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        check.setTextColor(Theme.getColor(Theme.key_featuredStickers_addButton));
        row.addView(check, LayoutHelper.createLinear(AndroidUtilities.dp(24), LayoutHelper.WRAP_CONTENT));

        row.setOnClickListener(v -> onTap.run());
        card.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
    }
}
