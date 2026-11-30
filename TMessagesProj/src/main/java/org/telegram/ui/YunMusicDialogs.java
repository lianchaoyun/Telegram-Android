package org.telegram.ui;

import android.content.Context;
import android.text.TextUtils;
import android.util.TypedValue;
import android.widget.FrameLayout;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.YunMusicStore;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;

import java.util.ArrayList;

/**
 * 音乐分类相关的弹窗：从聊天里添加歌曲、新建/重命名/删除分类。
 */
public final class YunMusicDialogs {

    private YunMusicDialogs() {
    }

    public static void showAddToCategory(BaseFragment fragment, MessageObject message) {
        if (fragment == null || fragment.getParentActivity() == null || message == null || !message.isMusic()) {
            return;
        }
        final long dialogId = message.getDialogId();
        final int messageId = message.getId();
        if (dialogId == 0 || messageId <= 0) {
            return;
        }
        final int account = fragment.getCurrentAccount();
        final ArrayList<YunMusicStore.Category> categories = YunMusicStore.getCategories(account);
        if (categories.isEmpty()) {
            return;
        }
        if (categories.size() == 1) {
            // 只有默认分类时直接加入，不弹框
            addTrack(fragment, account, categories.get(0).id, dialogId, messageId);
            return;
        }
        final CharSequence[] items = new CharSequence[categories.size()];
        for (int i = 0; i < categories.size(); i++) {
            items[i] = categories.get(i).name;
        }

        final AlertDialog.Builder builder = new AlertDialog.Builder(fragment.getParentActivity());
        builder.setTitle("添加到我的音乐");
        builder.setItems(items, (dialog, which) ->
                addTrack(fragment, account, categories.get(which).id, dialogId, messageId));
        final AlertDialog dialog = builder.create();
        dialog.setCanceledOnTouchOutside(true);
        fragment.showDialog(dialog);
    }

    private static void addTrack(BaseFragment fragment, int account, String categoryId, long dialogId, int messageId) {
        YunMusicStore.addTrack(account, categoryId, dialogId, messageId);
        final String name = YunMusicStore.getCategoryName(account, categoryId);
        BulletinFactory.of(fragment)
                .createSimpleBulletin(R.raw.contact_check, "已添加到「" + name + "」")
                .show();
    }

    public static void showCreateCategory(BaseFragment fragment, Utilities.Callback<String> callback) {
        final int account = fragment == null ? 0 : fragment.getCurrentAccount();
        showInputDialog(fragment, "新建分类", "分类名称", null, name -> {
            final String categoryId = YunMusicStore.createCategory(account, name);
            if (categoryId != null && callback != null) {
                callback.run(categoryId);
            }
        });
    }

    public static void showCategoryActions(BaseFragment fragment, YunMusicStore.Category category, Runnable onChanged) {
        if (fragment == null || fragment.getParentActivity() == null || category == null) {
            return;
        }
        final int account = fragment.getCurrentAccount();
        final boolean isDefault = YunMusicStore.CATEGORY_DEFAULT.equals(category.id);
        final CharSequence[] items = isDefault
                ? new CharSequence[]{"重命名"}
                : new CharSequence[]{"重命名", "删除分类"};
        final AlertDialog.Builder builder = new AlertDialog.Builder(fragment.getParentActivity());
        builder.setTitle(category.name);
        builder.setItems(items, (dialog, which) -> {
            if (which == 0) {
                showInputDialog(fragment, "重命名分类", "分类名称", category.name, name -> {
                    if (YunMusicStore.renameCategory(account, category.id, name) && onChanged != null) {
                        onChanged.run();
                    }
                });
            } else {
                showDeleteCategory(fragment, account, category, onChanged);
            }
        });
        final AlertDialog dialog = builder.create();
        dialog.setCanceledOnTouchOutside(true);
        fragment.showDialog(dialog);
    }

    private static void showDeleteCategory(BaseFragment fragment, int account, YunMusicStore.Category category, Runnable onChanged) {
        final AlertDialog.Builder builder = new AlertDialog.Builder(fragment.getParentActivity());
        builder.setTitle("删除分类");
        builder.setMessage("「" + category.name + "」中的歌曲会移动到「默认分类」。");
        builder.setPositiveButton("删除", (dialog, which) -> {
            YunMusicStore.deleteCategory(account, category.id);
            if (onChanged != null) {
                onChanged.run();
            }
        });
        builder.setNegativeButton("取消", null);
        fragment.showDialog(builder.create());
    }

    private static void showInputDialog(BaseFragment fragment, String title, String hint, String initial, Utilities.Callback<String> callback) {
        if (fragment == null || fragment.getParentActivity() == null) {
            return;
        }
        final Context context = fragment.getParentActivity();

        final EditTextBoldCursor editText = new EditTextBoldCursor(context);
        editText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        editText.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        editText.setHintText(hint);
        editText.setHintColor(Theme.getColor(Theme.key_dialogTextHint));
        editText.setBackgroundDrawable(Theme.createEditTextDrawable(context, true));
        editText.setPadding(0, AndroidUtilities.dp(6), 0, AndroidUtilities.dp(6));
        editText.setSingleLine(true);
        if (initial != null) {
            editText.setText(initial);
            editText.setSelection(initial.length());
        }

        final FrameLayout container = new FrameLayout(context);
        container.setPadding(AndroidUtilities.dp(24), AndroidUtilities.dp(8), AndroidUtilities.dp(24), 0);
        container.addView(editText, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        final AlertDialog.Builder builder = new AlertDialog.Builder(context);
        builder.setTitle(title);
        builder.setView(container);
        builder.setPositiveButton("确定", (dialog, which) -> {
            final String value = editText.getText().toString().trim();
            if (!TextUtils.isEmpty(value) && callback != null) {
                callback.run(value);
            }
        });
        builder.setNegativeButton("取消", null);
        fragment.showDialog(builder.create());
    }
}
