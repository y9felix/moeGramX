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
package moe.kirao.mgx.filter;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.Gson;

import org.thunderdog.challegram.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import moe.kirao.mgx.MoexConfig;

public final class FilterStore {
  private static final Gson GSON = new Gson();

  public static final class Rule {
    public String pattern;
    public boolean enabled;
    public boolean caseInsensitive;
    public boolean reversed;

    public Rule () {
      this("", true, false, false);
    }

    public Rule (
      @NonNull String pattern,
      boolean enabled,
      boolean caseInsensitive,
      boolean reversed
    ) {
      this.pattern = pattern;
      this.enabled = enabled;
      this.caseInsensitive = caseInsensitive;
      this.reversed = reversed;
    }

    public @NonNull Pattern compile () throws PatternSyntaxException {
      int flags = Pattern.MULTILINE;
      if (caseInsensitive) {
        flags |= Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
      }
      return Pattern.compile(pattern != null ? pattern : "", flags);
    }

    public @Nullable Pattern compileOrNull () {
      if (pattern == null || pattern.isEmpty()) {
        return null;
      }
      try {
        return compile();
      } catch (PatternSyntaxException ignored) {
        return null;
      }
    }
  }

  public static final class State {
    public List<Rule> sharedFilters = new ArrayList<>();
    public Map<String, List<Rule>> chatFilters = new LinkedHashMap<>();
    public List<Long> shadowBannedUserIds = new ArrayList<>();
  }

  private static @Nullable State cachedState;

  private FilterStore () {
  }

  private static State loadLocked () {
    if (cachedState != null) {
      return cachedState;
    }
    State loaded = new State();
    String raw = MoexConfig.instance().getString(MoexConfig.KEY_FILTERS_DATA, null);
    if (raw != null && !raw.isEmpty()) {
      try {
        State parsed = GSON.fromJson(raw, State.class);
        if (parsed != null) {
          loaded = sanitize(parsed);
        }
      } catch (Exception e) {
        Log.e("Failed to parse filters data", e);
      }
    }
    cachedState = loaded;
    return loaded;
  }

  private static void mutate (Runnable action) {
    synchronized (FilterStore.class) {
      State state = loadLocked();
      action.run();
      MoexConfig config = MoexConfig.instance();
      boolean isEmpty = state.sharedFilters.isEmpty() &&
        state.chatFilters.isEmpty() &&
        state.shadowBannedUserIds.isEmpty();
      if (isEmpty) {
        config.remove(MoexConfig.KEY_FILTERS_DATA);
      } else {
        config.putString(MoexConfig.KEY_FILTERS_DATA, GSON.toJson(state));
      }
    }
    MessageFilterEngine.rebuildPatterns();
    MoexConfig.instance().notifyFiltersChanged();
  }

  private static @Nullable List<Rule> listForLocked (long chatId, boolean create) {
    State state = loadLocked();
    if (chatId == 0) {
      return state.sharedFilters;
    }
    String key = String.valueOf(chatId);
    List<Rule> list = state.chatFilters.get(key);
    if (list == null && create) {
      list = new ArrayList<>();
      state.chatFilters.put(key, list);
    }
    return list;
  }

  static synchronized State snapshot () {
    return sanitize(loadLocked());
  }

  public static synchronized @NonNull List<Rule> getRules (long chatId) {
    List<Rule> list = listForLocked(chatId, false);
    if (list == null || list.isEmpty()) {
      return Collections.emptyList();
    }
    return new ArrayList<>(list);
  }

  public static synchronized int getRuleCount (long chatId) {
    List<Rule> list = listForLocked(chatId, false);
    return list != null ? list.size() : 0;
  }

  public static synchronized int getTotalRuleCount () {
    State state = loadLocked();
    int total = state.sharedFilters.size();
    for (List<Rule> rules : state.chatFilters.values()) {
      total += rules.size();
    }
    return total;
  }

  public static synchronized @NonNull long[] getFilteredChatIds () {
    Set<String> keys = loadLocked().chatFilters.keySet();
    long[] chatIds = new long[keys.size()];
    int index = 0;
    for (String key : keys) {
      chatIds[index++] = parseLong(key);
    }
    return chatIds;
  }

  public static void saveRule (long chatId, int index, @Nullable Rule rule) {
    mutate(() -> {
      List<Rule> list = listForLocked(chatId, index < 0 && rule != null);
      if (list == null) {
        return;
      }
      if (index < 0) {
        if (rule != null) {
          list.add(rule);
        }
      } else if (index < list.size()) {
        if (rule != null) {
          list.set(index, rule);
        } else {
          list.remove(index);
          if (chatId != 0 && list.isEmpty() && cachedState != null) {
            cachedState.chatFilters.remove(String.valueOf(chatId));
          }
        }
      }
    });
  }

  public static void toggleRule (long chatId, int index) {
    mutate(() -> {
      List<Rule> list = listForLocked(chatId, false);
      if (list != null && index >= 0 && index < list.size()) {
        Rule rule = list.get(index);
        list.set(index, new Rule(rule.pattern, !rule.enabled, rule.caseInsensitive, rule.reversed));
      }
    });
  }

  public static synchronized @NonNull long[] getShadowBannedUserIds () {
    List<Long> list = loadLocked().shadowBannedUserIds;
    long[] result = new long[list.size()];
    for (int i = 0; i < list.size(); i++) {
      result[i] = list.get(i);
    }
    return result;
  }

  public static synchronized int getShadowBannedCount () {
    return loadLocked().shadowBannedUserIds.size();
  }

  public static synchronized boolean isUserShadowBanned (long userId) {
    return userId != 0 && loadLocked().shadowBannedUserIds.contains(userId);
  }

  public static void setShadowBanned (long userId, boolean banned) {
    if (userId == 0) {
      return;
    }
    mutate(() -> {
      State state = loadLocked();
      if (banned) {
        if (!state.shadowBannedUserIds.contains(userId)) {
          state.shadowBannedUserIds.add(userId);
        }
      } else {
        state.shadowBannedUserIds.remove(Long.valueOf(userId));
      }
    });
  }

  private static State sanitize (@NonNull State source) {
    State result = new State();
    result.sharedFilters = cleanRules(source.sharedFilters);
    if (source.chatFilters != null) {
      for (Map.Entry<String, List<Rule>> entry : source.chatFilters.entrySet()) {
        long chatId = parseLong(entry.getKey());
        List<Rule> rules = chatId != 0 ? cleanRules(entry.getValue()) : Collections.emptyList();
        if (!rules.isEmpty()) {
          result.chatFilters.put(String.valueOf(chatId), rules);
        }
      }
    }
    if (source.shadowBannedUserIds != null) {
      Set<Long> uniqueIds = new LinkedHashSet<>();
      for (Long userId : source.shadowBannedUserIds) {
        if (userId != null && userId != 0) {
          uniqueIds.add(userId);
        }
      }
      result.shadowBannedUserIds.addAll(uniqueIds);
    }
    return result;
  }

  private static List<Rule> cleanRules (@Nullable List<Rule> source) {
    List<Rule> result = new ArrayList<>();
    if (source == null) {
      return result;
    }
    for (Rule rule : source) {
      if (rule != null && rule.pattern != null && !rule.pattern.isEmpty()) {
        result.add(new Rule(rule.pattern, rule.enabled, rule.caseInsensitive, rule.reversed));
      }
    }
    return result;
  }

  static long parseLong (@Nullable String value) {
    if (value == null) {
      return 0;
    }
    try {
      return Long.parseLong(value);
    } catch (NumberFormatException ignored) {
      return 0;
    }
  }
}
