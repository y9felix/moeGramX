/*
 * This file is created under moeGramX project development under GPLv3 license.
 * Copyright © Kira Roubin (jplie), 2026 (kira@kirao.cat)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 *
 */
package moe.kirao.mgx.ui;

import android.content.Context;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.drinkless.tdlib.TdApi;
import org.thunderdog.challegram.R;
import org.thunderdog.challegram.component.base.SettingView;
import org.thunderdog.challegram.component.user.UserView;
import org.thunderdog.challegram.core.Lang;
import org.thunderdog.challegram.data.TGFoundChat;
import org.thunderdog.challegram.data.TGUser;
import org.thunderdog.challegram.navigation.HeaderView;
import org.thunderdog.challegram.navigation.ViewController;
import org.thunderdog.challegram.telegram.Tdlib;
import org.thunderdog.challegram.theme.ColorId;
import org.thunderdog.challegram.tool.Screen;
import org.thunderdog.challegram.tool.Strings;
import org.thunderdog.challegram.tool.UI;
import org.thunderdog.challegram.ui.ChatsController;
import org.thunderdog.challegram.ui.ContactsController;
import org.thunderdog.challegram.ui.ListItem;
import org.thunderdog.challegram.ui.RecyclerViewController;
import org.thunderdog.challegram.ui.SettingsAdapter;
import org.thunderdog.challegram.util.SenderPickerDelegate;
import org.thunderdog.challegram.v.CustomRecyclerView;
import org.thunderdog.challegram.widget.BetterChatView;
import org.thunderdog.challegram.widget.MaterialEditTextGroup;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.PatternSyntaxException;

import me.vkryl.core.StringUtils;
import moe.kirao.mgx.MoexConfig;
import moe.kirao.mgx.filter.FilterStore;
import moe.kirao.mgx.filter.MessageFilterEngine;
import tgx.td.Td;

public class SettingsFiltersController
  extends RecyclerViewController<SettingsFiltersController.Args>
  implements View.OnClickListener,
  SenderPickerDelegate,
  MoexConfig.SettingsChangeListener,
  SettingsAdapter.TextChangeListener {

  private static final int MODE_FILTERS = 0;
  private static final int MODE_RULES = 1;
  private static final int MODE_SHADOW_BAN = 2;
  private static final int MODE_EDIT = 3;

  public static final class Args {
    final int mode;
    final long chatId;
    final int ruleIndex;

    Args (int mode, long chatId, int ruleIndex) {
      this.mode = mode;
      this.chatId = chatId;
      this.ruleIndex = ruleIndex;
    }
  }

  private SettingsAdapter adapter;
  private final Set<Long> requestedIds = new HashSet<>();
  private ListItem editExpressionItem;
  private @Nullable MaterialEditTextGroup editExpressionView;
  private String editExpression = "";
  private boolean editEnabled = true;
  private boolean editCaseInsensitive;
  private boolean editReversed;

  public SettingsFiltersController (@NonNull Context context, Tdlib tdlib) {
    super(context, tdlib);
  }

  private int getMode () {
    return getArguments() != null ? getArguments().mode : MODE_FILTERS;
  }

  private long getTargetChatId () {
    return getArguments() != null ? getArguments().chatId : 0;
  }

  private int getRuleIndex () {
    return getArguments() != null ? getArguments().ruleIndex : -1;
  }

  public static void openShadowBan (@NonNull ViewController<?> host) {
    openMode(host, MODE_SHADOW_BAN, 0, -1);
  }

  private static void openMode (
    @NonNull ViewController<?> host,
    int mode,
    long chatId,
    int ruleIndex
  ) {
    SettingsFiltersController controller =
      new SettingsFiltersController(host.context(), host.tdlib());
    controller.setArguments(new Args(mode, chatId, ruleIndex));
    host.navigateTo(controller);
  }

  @Override
  public void setArguments (Args args) {
    super.setArguments(args);
    if (args == null || args.mode != MODE_EDIT || args.ruleIndex < 0) {
      return;
    }
    List<FilterStore.Rule> rules = FilterStore.getRules(args.chatId);
    if (args.ruleIndex < rules.size()) {
      FilterStore.Rule rule = rules.get(args.ruleIndex);
      editExpression = rule.pattern != null ? rule.pattern : "";
      editEnabled = rule.enabled;
      editCaseInsensitive = rule.caseInsensitive;
      editReversed = rule.reversed;
    }
  }

  @Override
  public int getId () {
    return R.id.controller_filters;
  }

  @Override
  public CharSequence getName () {
    int mode = getMode();
    if (mode == MODE_SHADOW_BAN) {
      return Lang.getString(R.string.FiltersShadowBan);
    }
    if (mode == MODE_EDIT) {
      int titleRes = getRuleIndex() >= 0 ? R.string.FiltersEditFilter : R.string.FiltersAddFilter;
      return Lang.getString(titleRes);
    }
    if (mode == MODE_RULES) {
      String title = tdlib.chatTitle(getTargetChatId());
      return !StringUtils.isEmpty(title) ? title : Lang.getString(R.string.FiltersChatFilters);
    }
    return Lang.getString(R.string.MessageFilters);
  }

  @Override
  protected int getMenuId () {
    int mode = getMode();
    if (mode == MODE_FILTERS) {
      return 0;
    }
    return mode == MODE_EDIT ? R.id.menu_filterEdit : R.id.menu_filterList;
  }

  @Override
  public void fillMenuItems (int id, HeaderView header, LinearLayout menu) {
    if (id == R.id.menu_filterList) {
      header.addButton(
        menu,
        R.id.menu_btn_filterAdd,
        R.drawable.baseline_add_24,
        getHeaderIconColorId(),
        this,
        Screen.dp(49f)
      );
    } else if (id == R.id.menu_filterEdit) {
      header.addButton(
        menu,
        R.id.menu_btn_filterHelp,
        R.drawable.baseline_info_24,
        getHeaderIconColorId(),
        this,
        Screen.dp(49f)
      );
      header.addButton(
        menu,
        R.id.menu_btn_filterSave,
        R.drawable.baseline_check_24,
        getHeaderIconColorId(),
        this,
        Screen.dp(49f)
      );
    } else {
      super.fillMenuItems(id, header, menu);
    }
  }

  @Override
  public void onMenuItemPressed (int id, View view) {
    if (id == R.id.menu_btn_filterAdd) {
      if (getMode() == MODE_SHADOW_BAN) {
        ContactsController controller = new ContactsController(context, tdlib);
        controller.setArguments(new ContactsController.Args(this));
        controller.setAllowBots(true);
        controller.setAllowChats(false, true);
        navigateTo(controller);
      } else {
        openMode(this, MODE_EDIT, getTargetChatId(), -1);
      }
    } else if (id == R.id.menu_btn_filterHelp) {
      openAlert(R.string.MessageFilters, R.string.FiltersHelpText);
    } else if (id == R.id.menu_btn_filterSave) {
      saveRule();
    } else {
      super.onMenuItemPressed(id, view);
    }
  }

  @Override
  protected void onCreateView (Context context, CustomRecyclerView recyclerView) {
    adapter = new SettingsAdapter(this) {
      @Override
      protected void setValuedSetting (ListItem item, SettingView view, boolean isUpdate) {
        int id = item.getId();
        if (id == R.id.btn_filterChatItem) {
          long chatId = item.getLongId();
          String title = tdlib.chatTitle(chatId);
          view.setName(!StringUtils.isEmpty(title) ? title : String.valueOf(chatId));
          view.setData(formatCount(
            FilterStore.getRuleCount(chatId),
            R.string.FiltersCountSingle,
            R.string.FiltersCountPlural
          ));
        } else if (id == R.id.btn_filterRuleItem && item.getData() instanceof FilterStore.Rule) {
          FilterStore.Rule rule = (FilterStore.Rule) item.getData();
          view.setName(rule.pattern);
          view.setTextColorId(rule.enabled ? ColorId.text : ColorId.textLight);
          view.setData(buildRuleSummary(rule));
        } else if (id == R.id.btn_shadowBanUserPlaceholder) {
          view.setName("ID " + item.getLongId());
          view.setData(item.getLongId() < 0 ? R.string.Channel : R.string.FiltersUserLabel);
        }
      }

      @Override
      protected void setChatData (ListItem item, int position, BetterChatView chatView) {
        if (item.getData() instanceof TGFoundChat) {
          chatView.setChat((TGFoundChat) item.getData());
        }
      }

      @Override
      protected void setUser (ListItem item, int position, UserView userView, boolean isUpdate) {
        if (item.getData() instanceof TGUser) {
          userView.setUser((TGUser) item.getData());
        }
      }

      @Override
      protected void modifyEditText (
        ListItem item,
        ViewGroup parent,
        MaterialEditTextGroup editText
      ) {
        if (item.getId() == R.id.edit_filterExpression) {
          editExpressionView = editText;
          int inputType = InputType.TYPE_CLASS_TEXT |
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS |
            InputType.TYPE_TEXT_FLAG_MULTI_LINE;
          editText.getEditText().setInputType(inputType);
          editText.getEditText().setMaxLines(4);
        }
      }
    };

    if (getMode() == MODE_EDIT) {
      adapter.setTextChangeListener(this);
      editExpressionItem = new ListItem(
        ListItem.TYPE_EDITTEXT,
        R.id.edit_filterExpression,
        0,
        R.string.FiltersExpression
      ).setStringValue(editExpression);
      List<ListItem> items = new ArrayList<>();
      items.add(new ListItem(ListItem.TYPE_EMPTY_OFFSET_SMALL));
      addSection(items, Collections.singletonList(editExpressionItem));
      addSection(items, Arrays.asList(
        new ListItem(
          ListItem.TYPE_CHECKBOX_OPTION,
          R.id.btn_filterOptEnabled,
          0,
          R.string.FiltersOptionEnable,
          R.id.btn_filterOptEnabled,
          editEnabled
        ),
        new ListItem(
          ListItem.TYPE_CHECKBOX_OPTION,
          R.id.btn_filterOptCaseInsensitive,
          0,
          R.string.FiltersOptionCaseInsensitive,
          R.id.btn_filterOptCaseInsensitive,
          editCaseInsensitive
        ),
        new ListItem(
          ListItem.TYPE_CHECKBOX_OPTION,
          R.id.btn_filterOptReversed,
          0,
          R.string.FiltersOptionReversed,
          R.id.btn_filterOptReversed,
          editReversed
        )
      ));
      items.add(new ListItem(ListItem.TYPE_DESCRIPTION, 0, 0, R.string.FiltersReversedHint));
      adapter.setItems(items, false);
    } else {
      MoexConfig.instance().addSettingsListener(this);
      rebuildCells();
    }
    recyclerView.setAdapter(adapter);
  }

  @Override
  public void onFocus () {
    super.onFocus();
    if (getMode() != MODE_EDIT) {
      rebuildCells();
    }
  }

  @Override
  public void destroy () {
    super.destroy();
    MoexConfig.instance().removeSettingsListener(this);
  }

  @Override
  public void onSettingsChanged (String key, Object newSettings, Object oldSettings) {
    if (getMode() != MODE_EDIT && MoexConfig.KEY_FILTERS_CHANGED.equals(key)) {
      runOnUiThreadOptional(this::rebuildCells);
    }
  }

  private void rebuildCells () {
    if (adapter == null) {
      return;
    }
    List<ListItem> items = new ArrayList<>();
    int mode = getMode();
    if (mode == MODE_RULES) {
      buildRuleItems(items, getTargetChatId());
    } else if (mode == MODE_SHADOW_BAN) {
      buildShadowBanItems(items);
    } else {
      buildFiltersItems(items);
    }
    adapter.setItems(items, false);
  }

  private void buildFiltersItems (@NonNull List<ListItem> items) {
    items.add(new ListItem(ListItem.TYPE_EMPTY_OFFSET_SMALL));
    items.add(new ListItem(ListItem.TYPE_HEADER, 0, 0, R.string.FiltersShared));
    List<ListItem> sharedRows = new ArrayList<>();
    sharedRows.add(new ListItem(
      ListItem.TYPE_SETTING,
      R.id.btn_filterAddRule,
      R.drawable.baseline_add_24,
      R.string.FiltersAddFilter
    ).setTextColorId(ColorId.textNeutral));
    addRuleRows(sharedRows, FilterStore.getRules(0));
    addSection(items, sharedRows);

    items.add(new ListItem(ListItem.TYPE_HEADER, 0, 0, R.string.FiltersChatFilters));
    long[] chatIds = FilterStore.getFilteredChatIds();
    List<ListItem> chatRows = new ArrayList<>(chatIds.length + 1);
    chatRows.add(new ListItem(
      ListItem.TYPE_SETTING,
      R.id.btn_filterSelectChat,
      R.drawable.baseline_add_24,
      R.string.FiltersAddChat
    ).setTextColorId(ColorId.textNeutral));
    for (long chatId : chatIds) {
      String subtitle = formatCount(
        FilterStore.getRuleCount(chatId),
        R.string.FiltersCountSingle,
        R.string.FiltersCountPlural
      );
      chatRows.add(
        buildChatRow(chatId, R.id.btn_filterChatItem, R.id.btn_filterChatItem, subtitle)
      );
    }
    addSection(items, chatRows);
  }

  private void buildRuleItems (@NonNull List<ListItem> items, long chatId) {
    List<FilterStore.Rule> rules = FilterStore.getRules(chatId);
    if (rules.isEmpty()) {
      items.add(new ListItem(ListItem.TYPE_EMPTY, 0, 0, R.string.FiltersChatEmpty));
      return;
    }
    items.add(new ListItem(ListItem.TYPE_EMPTY_OFFSET_SMALL));
    List<ListItem> rows = new ArrayList<>(rules.size());
    addRuleRows(rows, rules);
    addSection(items, rows);
    items.add(new ListItem(ListItem.TYPE_DESCRIPTION, 0, 0, R.string.FiltersChatScopeHint));
  }

  private static void addRuleRows (
    @NonNull List<ListItem> target,
    @NonNull List<FilterStore.Rule> rules
  ) {
    for (int i = 0; i < rules.size(); i++) {
      target.add(new ListItem(ListItem.TYPE_VALUED_SETTING_COMPACT, R.id.btn_filterRuleItem)
        .setIntValue(i)
        .setData(rules.get(i)));
    }
  }

  private void buildShadowBanItems (@NonNull List<ListItem> items) {
    long[] ids = FilterStore.getShadowBannedUserIds();
    if (ids.length == 0) {
      items.add(new ListItem(ListItem.TYPE_EMPTY, 0, 0, R.string.FiltersShadowBanEmpty));
      return;
    }
    items.add(new ListItem(ListItem.TYPE_EMPTY_OFFSET_SMALL));
    List<ListItem> rows = new ArrayList<>(ids.length);
    for (long id : ids) {
      if (id < 0) {
        rows.add(buildChatRow(
          id,
          R.id.btn_shadowBanUser,
          R.id.btn_shadowBanUserPlaceholder,
          Lang.getString(R.string.Channel)
        ));
      } else {
        TdApi.User user = tdlib.cache().user(id);
        if (user != null) {
          TGUser tgUser = new TGUser(tdlib, user);
          boolean isBot = user.type != null &&
            user.type.getConstructor() == TdApi.UserTypeBot.CONSTRUCTOR;
          tgUser.setCustomStatus(Lang.getString(isBot ? R.string.Bot : R.string.FiltersUserLabel));
          rows.add(new ListItem(ListItem.TYPE_USER, R.id.btn_shadowBanUser)
            .setLongId(id)
            .setData(tgUser));
        } else {
          rows.add(new ListItem(
            ListItem.TYPE_VALUED_SETTING_COMPACT,
            R.id.btn_shadowBanUserPlaceholder
          ).setLongId(id));
          if (requestedIds.add(id)) {
            tdlib.send(new TdApi.GetUser(id), (loadedUser, error) -> {
              if (loadedUser != null) {
                runOnUiThreadOptional(this::rebuildCells);
              }
            });
          }
        }
      }
    }
    addSection(items, rows);
  }

  private static void addSection (@NonNull List<ListItem> target, @NonNull List<ListItem> rows) {
    target.add(new ListItem(ListItem.TYPE_SHADOW_TOP));
    for (int i = 0; i < rows.size(); i++) {
      if (i > 0) {
        target.add(new ListItem(ListItem.TYPE_SEPARATOR_FULL));
      }
      target.add(rows.get(i));
    }
    target.add(new ListItem(ListItem.TYPE_SHADOW_BOTTOM));
  }

  private ListItem buildChatRow (
    long chatId,
    int itemId,
    int placeholderId,
    @NonNull String subtitle
  ) {
    if (tdlib.chat(chatId) != null) {
      TGFoundChat foundChat = new TGFoundChat(tdlib, null, chatId, false);
      foundChat.setForcedSubtitle(subtitle);
      return new ListItem(ListItem.TYPE_CHAT_BETTER, itemId)
        .setLongId(chatId)
        .setData(foundChat);
    }
    if (requestedIds.add(chatId)) {
      tdlib.chat(chatId, chat -> {
        if (chat != null) {
          runOnUiThreadOptional(this::rebuildCells);
        }
      });
    }
    return new ListItem(ListItem.TYPE_VALUED_SETTING_COMPACT, placeholderId).setLongId(chatId);
  }

  @Override
  public void onTextChanged (int id, ListItem item, MaterialEditTextGroup view) {
    if (id != R.id.edit_filterExpression) {
      return;
    }
    editExpressionView = view;
    editExpression = view.getText() != null ? view.getText().toString() : "";
    item.setStringValue(editExpression);
    view.setInErrorState(false);
  }

  @Override
  public void onClick (View view) {
    int id = view.getId();
    ListItem item = (ListItem) view.getTag();
    if (id == R.id.btn_filterAddRule) {
      openMode(this, MODE_EDIT, 0, -1);
    } else if (id == R.id.btn_filterSelectChat) {
      ChatsController controller = new ChatsController(context, tdlib);
      controller.setArguments(new ChatsController.Arguments((chat, onDone) -> {
        openMode(controller, MODE_RULES, chat.id, -1);
        return false;
      }));
      navigateTo(controller);
    } else if (id == R.id.btn_filterChatItem && item != null && item.getLongId() != 0) {
      openMode(this, MODE_RULES, item.getLongId(), -1);
    } else if (id == R.id.btn_filterRuleItem) {
      onRuleClicked(item);
    } else if (id == R.id.btn_shadowBanUser || id == R.id.btn_shadowBanUserPlaceholder) {
      onShadowBanUserClicked(item);
    } else if (item != null && id == R.id.btn_filterOptEnabled) {
      editEnabled = adapter.toggleView(view);
      item.setSelected(editEnabled);
    } else if (item != null && id == R.id.btn_filterOptCaseInsensitive) {
      editCaseInsensitive = adapter.toggleView(view);
      item.setSelected(editCaseInsensitive);
    } else if (item != null && id == R.id.btn_filterOptReversed) {
      editReversed = adapter.toggleView(view);
      item.setSelected(editReversed);
    }
  }

  private void saveRule () {
    if (editExpressionView != null && editExpressionView.getText() != null) {
      editExpression = editExpressionView.getText().toString();
    } else if (editExpressionItem != null && editExpressionItem.getStringValue() != null) {
      editExpression = editExpressionItem.getStringValue();
    }
    if (editExpression == null || editExpression.isEmpty()) {
      if (editExpressionView != null) {
        editExpressionView.setInErrorState(true);
      }
      UI.showToast(R.string.FiltersExpressionEmpty, Toast.LENGTH_SHORT);
      return;
    }
    FilterStore.Rule rule =
      new FilterStore.Rule(editExpression, editEnabled, editCaseInsensitive, editReversed);
    try {
      rule.compile();
    } catch (PatternSyntaxException e) {
      if (editExpressionView != null) {
        editExpressionView.setInErrorState(true);
      }
      UI.showToast(
        Lang.getString(R.string.FiltersInvalidRegex, e.getDescription()),
        Toast.LENGTH_LONG
      );
      return;
    }
    FilterStore.saveRule(getTargetChatId(), getRuleIndex(), rule);
    hideSoftwareKeyboard();
    navigateBack();
  }

  private void onRuleClicked (ListItem item) {
    if (item == null || !(item.getData() instanceof FilterStore.Rule)) {
      return;
    }
    int ruleIndex = item.getIntValue();
    FilterStore.Rule rule = (FilterStore.Rule) item.getData();
    long chatId = getTargetChatId();
    int toggleLabel = rule.enabled ? R.string.FiltersDisable : R.string.FiltersEnableAction;
    int toggleIcon = rule.enabled ? R.drawable.baseline_eye_off_24 : R.drawable.baseline_check_24;
    showOptions(
      rule.pattern,
      new int[] {R.id.btn_edit, R.id.btn_filterRuleToggle, R.id.btn_delete},
      getStrings(R.string.Edit, toggleLabel, R.string.Delete),
      new int[] {OptionColor.NORMAL, OptionColor.NORMAL, OptionColor.RED},
      new int[] {R.drawable.baseline_edit_24, toggleIcon, R.drawable.baseline_delete_24},
      (optionView, optionId) -> {
        if (optionId == R.id.btn_edit) {
          openMode(this, MODE_EDIT, chatId, ruleIndex);
        } else if (optionId == R.id.btn_filterRuleToggle) {
          FilterStore.toggleRule(chatId, ruleIndex);
        } else if (optionId == R.id.btn_delete) {
          FilterStore.saveRule(chatId, ruleIndex, null);
        }
        return true;
      }
    );
  }

  private void onShadowBanUserClicked (ListItem item) {
    if (item == null || item.getLongId() == 0) {
      return;
    }
    long id = item.getLongId();
    String name = id < 0 ? tdlib.chatTitle(id) : tdlib.cache().userName(id);
    int profileIcon = id < 0 ? R.drawable.baseline_info_24 : R.drawable.baseline_person_24;
    showOptions(
      StringUtils.isEmpty(name) ? "ID " + id : name,
      new int[] {R.id.btn_openProfile, R.id.btn_delete},
      getStrings(R.string.OpenProfile, R.string.Delete),
      new int[] {OptionColor.NORMAL, OptionColor.RED},
      new int[] {profileIcon, R.drawable.baseline_delete_24},
      (optionView, optionId) -> {
        if (optionId == R.id.btn_openProfile) {
          if (id < 0) {
            tdlib.ui().openChatProfile(this, id, null, null);
          } else {
            tdlib.ui().openPrivateProfile(this, id, null);
          }
        } else if (optionId == R.id.btn_delete) {
          FilterStore.setShadowBanned(id, false);
        }
        return true;
      }
    );
  }

  @Override
  public boolean allowGlobalSearch () {
    return true;
  }

  @Override
  public String getUserPickTitle () {
    return Lang.getString(R.string.FiltersShadowBan);
  }

  @Override
  public boolean onSenderPick (
    ContactsController controller,
    View view,
    TdApi.MessageSender senderId
  ) {
    if (senderId == null) {
      return false;
    }
    long targetId = Td.getSenderId(senderId);
    boolean isUnsupportedChat =
      senderId.getConstructor() == TdApi.MessageSenderChat.CONSTRUCTOR &&
      !MessageFilterEngine.isBroadcastChannel(tdlib, targetId);
    if (targetId == 0 || isUnsupportedChat) {
      UI.showToast(R.string.FiltersShadowBanUserOnly, Toast.LENGTH_SHORT);
      return false;
    }
    if (FilterStore.isUserShadowBanned(targetId)) {
      UI.showToast(R.string.FiltersShadowBanAlreadyAdded, Toast.LENGTH_SHORT);
      return false;
    }
    CharSequence confirmTitle = Lang.getStringBold(
      R.string.FiltersShadowBanConfirm,
      Strings.wrapRtlLtr(tdlib.senderName(senderId))
    );
    controller.showOptions(
      confirmTitle,
      new int[] {R.id.btn_shadowBanUser, R.id.btn_cancel},
      getStrings(R.string.FiltersShadowBan, R.string.Cancel),
      new int[] {OptionColor.RED, OptionColor.NORMAL},
      new int[] {R.drawable.baseline_block_24, R.drawable.baseline_cancel_24},
      (optionView, optionId) -> {
        if (optionId == R.id.btn_shadowBanUser) {
          FilterStore.setShadowBanned(targetId, true);
          controller.navigateBack();
        }
        return true;
      }
    );
    return false;
  }

  private static String[] getStrings (int... resourceIds) {
    String[] result = new String[resourceIds.length];
    for (int i = 0; i < resourceIds.length; i++) {
      result[i] = Lang.getString(resourceIds[i]);
    }
    return result;
  }

  private static @NonNull String buildRuleSummary (@NonNull FilterStore.Rule rule) {
    StringBuilder builder = new StringBuilder(
      Lang.getString(rule.enabled ? R.string.FiltersFlagEnabled : R.string.FiltersFlagDisabled)
    );
    String separator = Lang.getConcatSeparator();
    if (rule.caseInsensitive) {
      builder.append(separator).append(Lang.getString(R.string.FiltersOptionCaseInsensitive));
    }
    if (rule.reversed) {
      builder.append(separator).append(Lang.getString(R.string.FiltersOptionReversed));
    }
    return builder.toString();
  }

  static @NonNull String formatCount (int count, int singleRes, int pluralRes) {
    return Lang.getString(count == 1 ? singleRes : pluralRes, count);
  }
}
