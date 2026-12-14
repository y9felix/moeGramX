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

import org.drinkless.tdlib.TdApi;
import org.thunderdog.challegram.emoji.Emoji;
import org.thunderdog.challegram.telegram.Tdlib;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import me.vkryl.core.StringUtils;
import moe.kirao.mgx.MoexConfig;
import tgx.td.Td;

public final class MessageFilterEngine {
  public static final int TYPE_GIF = 8;
  public static final int TYPE_STICKER = 13;
  public static final int TYPE_ANIMATED_STICKER = 15;
  public static final int TYPE_EMOJIS = 19;

  private static final int RESULT_PASS = 0;
  private static final int RESULT_ALLOW = 1;
  private static final int RESULT_HIDE = 2;

  private static final class RuleSet {
    static final RuleSet EMPTY = new RuleSet(Collections.emptyList(), Collections.emptyList());

    final List<Pattern> normal;
    final List<Pattern> reversed;

    RuleSet (List<Pattern> normal, List<Pattern> reversed) {
      this.normal = normal;
      this.reversed = reversed;
    }

    boolean isEmpty () {
      return normal.isEmpty() && reversed.isEmpty();
    }

    static RuleSet compile (@Nullable List<FilterStore.Rule> rules) {
      if (rules == null || rules.isEmpty()) {
        return EMPTY;
      }
      List<Pattern> normal = new ArrayList<>();
      List<Pattern> reversed = new ArrayList<>();
      for (FilterStore.Rule rule : rules) {
        Pattern pattern = rule != null && rule.enabled ? rule.compileOrNull() : null;
        if (pattern != null) {
          if (rule.reversed) {
            reversed.add(pattern);
          } else {
            normal.add(pattern);
          }
        }
      }
      if (normal.isEmpty() && reversed.isEmpty()) {
        return EMPTY;
      }
      return new RuleSet(normal, reversed);
    }

    int evaluate (@NonNull String content) {
      if (isEmpty()) {
        return RESULT_PASS;
      }
      if (!reversed.isEmpty() && matchesAny(reversed, content)) {
        return RESULT_ALLOW;
      }
      return normal.isEmpty() || matchesAny(normal, content) ? RESULT_HIDE : RESULT_PASS;
    }
  }

  private static final class Compiled {
    final RuleSet shared;
    final Map<Long, RuleSet> chats;
    final Set<Long> shadowBanned;
    final int shadowBanHash;

    Compiled (RuleSet shared, Map<Long, RuleSet> chats, Set<Long> shadowBanned) {
      this.shared = shared;
      this.chats = chats;
      this.shadowBanned = shadowBanned;
      this.shadowBanHash = shadowBanned.hashCode();
    }
  }

  private static final class BlockState {
    final Set<Long> ids = Collections.newSetFromMap(new ConcurrentHashMap<>());
    final AtomicInteger version = new AtomicInteger();
    volatile boolean loaded;
    volatile boolean loading;
    int generation;
  }

  private static final ConcurrentHashMap<Integer, BlockState> blockStates =
    new ConcurrentHashMap<>();
  private static volatile Compiled compiled;

  private MessageFilterEngine () {
  }

  private static Compiled getCompiled () {
    Compiled current = compiled;
    if (current != null) {
      return current;
    }
    compiled = buildCompiled();
    return compiled;
  }

  public static void rebuildPatterns () {
    compiled = buildCompiled();
  }

  private static Compiled buildCompiled () {
    FilterStore.State state = FilterStore.snapshot();
    Map<Long, RuleSet> chats = state.chatFilters.isEmpty()
      ? Collections.emptyMap()
      : new HashMap<>(state.chatFilters.size());
    for (Map.Entry<String, List<FilterStore.Rule>> entry : state.chatFilters.entrySet()) {
      long chatId = FilterStore.parseLong(entry.getKey());
      RuleSet ruleSet = chatId != 0 ? RuleSet.compile(entry.getValue()) : RuleSet.EMPTY;
      if (!ruleSet.isEmpty()) {
        chats.put(chatId, ruleSet);
      }
    }
    Set<Long> shadowBanned = state.shadowBannedUserIds.isEmpty()
      ? Collections.emptySet()
      : new HashSet<>(state.shadowBannedUserIds);
    return new Compiled(RuleSet.compile(state.sharedFilters), chats, shadowBanned);
  }

  private static BlockState blockState (int accountId) {
    BlockState state = blockStates.get(accountId);
    if (state != null) {
      return state;
    }
    BlockState created = new BlockState();
    BlockState existing = blockStates.putIfAbsent(accountId, created);
    return existing != null ? existing : created;
  }

  public static void ensureBlockListLoaded (@Nullable Tdlib tdlib) {
    boolean canLoad = tdlib != null &&
      MoexConfig.filtersEnabled &&
      MoexConfig.filtersHideBlocked &&
      tdlib.isAuthorized();
    if (!canLoad) {
      return;
    }
    BlockState state = blockState(tdlib.id());
    if (state.loaded || state.loading) {
      return;
    }
    final int generation;
    synchronized (state) {
      if (state.loaded || state.loading) {
        return;
      }
      state.loading = true;
      generation = state.generation;
    }
    loadBlockListPage(tdlib, state, 0, generation, new HashSet<>());
  }

  private static void loadBlockListPage (
    @NonNull Tdlib tdlib,
    @NonNull BlockState state,
    int offset,
    int generation,
    @NonNull Set<Long> blockedIds
  ) {
    TdApi.GetBlockedMessageSenders request =
      new TdApi.GetBlockedMessageSenders(new TdApi.BlockListMain(), offset, 100);
    tdlib.send(request, (senders, error) -> {
      if (error != null || senders == null) {
        synchronized (state) {
          if (generation == state.generation) {
            state.loading = false;
          }
        }
        return;
      }
      int count = senders.senders != null ? senders.senders.length : 0;
      for (int i = 0; i < count; i++) {
        long senderId = Td.getSenderId(senders.senders[i]);
        if (senderId != 0) {
          blockedIds.add(senderId);
        }
      }
      if (count > 0 && offset + count < senders.totalCount) {
        synchronized (state) {
          if (generation != state.generation) {
            return;
          }
        }
        loadBlockListPage(tdlib, state, offset + count, generation, blockedIds);
        return;
      }
      boolean changed = false;
      synchronized (state) {
        if (generation != state.generation) {
          return;
        }
        for (Long id : blockedIds) {
          TdApi.Chat cached = tdlib.chat(id);
          if ((cached == null || isMainBlockList(cached.blockList)) && state.ids.add(id)) {
            changed = true;
          }
        }
        for (Long id : new ArrayList<>(state.ids)) {
          if (!blockedIds.contains(id) && !tdlib.chatFullyBlocked(id) && state.ids.remove(id)) {
            changed = true;
          }
        }
        state.loaded = true;
        state.loading = false;
      }
      if (changed) {
        state.version.incrementAndGet();
        if (MoexConfig.filtersEnabled && MoexConfig.filtersHideBlocked) {
          MoexConfig.instance().notifyFiltersChanged();
        }
      }
    });
  }

  public static void onChatBlockListUpdated (
    int accountId,
    long chatId,
    boolean wasMainBlocked,
    @Nullable TdApi.BlockList blockList
  ) {
    boolean isMain = isMainBlockList(blockList);
    BlockState state = blockState(accountId);
    boolean cacheChanged;
    synchronized (state) {
      cacheChanged = isMain ? state.ids.add(chatId) : state.ids.remove(chatId);
    }
    if (wasMainBlocked != isMain || cacheChanged) {
      state.version.incrementAndGet();
      if (MoexConfig.filtersEnabled && MoexConfig.filtersHideBlocked) {
        MoexConfig.instance().notifyFiltersChanged();
      }
    }
  }

  public static void clearBlockList (int accountId) {
    BlockState state = blockStates.get(accountId);
    if (state == null) {
      return;
    }
    synchronized (state) {
      state.generation++;
      state.loaded = false;
      state.loading = false;
      state.ids.clear();
    }
    state.version.incrementAndGet();
  }

  public static void invalidateBlockLists () {
    for (BlockState state : blockStates.values()) {
      synchronized (state) {
        state.generation++;
        state.loaded = false;
        state.loading = false;
      }
    }
  }

  private static boolean isMainBlockList (@Nullable TdApi.BlockList list) {
    return list != null && list.getConstructor() == TdApi.BlockListMain.CONSTRUCTOR;
  }

  private static boolean isMainBlocked (@NonNull Tdlib tdlib, long id) {
    ensureBlockListLoaded(tdlib);
    BlockState state = blockStates.get(tdlib.id());
    return (state != null && state.ids.contains(id)) || tdlib.chatFullyBlocked(id);
  }

  public static int getShadowBanStateHash (@Nullable Tdlib tdlib) {
    if (!MoexConfig.filtersEnabled) {
      return 0;
    }
    int blockVersion = 0;
    if (MoexConfig.filtersHideBlocked && tdlib != null) {
      ensureBlockListLoaded(tdlib);
      BlockState state = blockStates.get(tdlib.id());
      blockVersion = (state != null ? state.version.get() : 0) + 1;
    }
    int hash = 17;
    hash = 31 * hash + getCompiled().shadowBanHash;
    hash = 31 * hash + (MoexConfig.filtersHideBlocked ? 1 : 0);
    hash = 31 * hash + blockVersion;
    return hash == 0 ? 1 : hash;
  }

  public static boolean isShadowBannedUser (@Nullable Tdlib tdlib, long userId) {
    return MoexConfig.filtersEnabled && isShadowBannedOrBlocked(tdlib, getCompiled(), userId);
  }

  public static boolean isShadowBannedSender (
    @Nullable Tdlib tdlib,
    @Nullable TdApi.MessageSender senderId
  ) {
    return senderId != null && isShadowBannedUser(tdlib, Td.getSenderId(senderId));
  }

  public static boolean isShadowBannedChat (@Nullable Tdlib tdlib, @Nullable TdApi.Chat chat) {
    if (!MoexConfig.filtersEnabled || chat == null) {
      return false;
    }
    if (MoexConfig.filtersHideBlocked && isMainBlockList(chat.blockList)) {
      return true;
    }
    if (isShadowBannedUser(tdlib, chat.id)) {
      return true;
    }
    if (chat.type == null) {
      return false;
    }
    int type = chat.type.getConstructor();
    if (type == TdApi.ChatTypePrivate.CONSTRUCTOR) {
      return isShadowBannedUser(tdlib, ((TdApi.ChatTypePrivate) chat.type).userId);
    }
    if (type == TdApi.ChatTypeSecret.CONSTRUCTOR) {
      return isShadowBannedUser(tdlib, ((TdApi.ChatTypeSecret) chat.type).userId);
    }
    return false;
  }

  public static @Nullable TdApi.MessageReaction filterReaction (
    @Nullable Tdlib tdlib,
    @NonNull TdApi.MessageReaction reaction
  ) {
    if (reaction.recentSenderIds == null || reaction.recentSenderIds.length == 0) {
      return reaction;
    }
    List<TdApi.MessageSender> kept = null;
    for (int i = 0; i < reaction.recentSenderIds.length; i++) {
      TdApi.MessageSender senderId = reaction.recentSenderIds[i];
      if (isShadowBannedSender(tdlib, senderId)) {
        if (kept == null) {
          kept = new ArrayList<>(reaction.recentSenderIds.length - 1);
          for (int j = 0; j < i; j++) {
            kept.add(reaction.recentSenderIds[j]);
          }
        }
      } else if (kept != null) {
        kept.add(senderId);
      }
    }
    if (kept == null) {
      return reaction;
    }
    int removedCount = reaction.recentSenderIds.length - kept.size();
    int newTotal = Math.max(0, reaction.totalCount - removedCount);
    if (newTotal == 0 && !reaction.isChosen) {
      return null;
    }
    return new TdApi.MessageReaction(
      reaction.type,
      newTotal,
      reaction.isChosen,
      reaction.usedSenderId,
      kept.toArray(new TdApi.MessageSender[0])
    );
  }

  public static @NonNull TdApi.Message[] filterChunk (
    @NonNull Tdlib tdlib,
    @NonNull TdApi.Message[] messages,
    int minIndex,
    int maxIndex,
    @NonNull long[] maxFilteredOut
  ) {
    List<TdApi.Message> visible = new ArrayList<>(maxIndex - minIndex + 1);
    for (int index = minIndex; index <= maxIndex; ) {
      TdApi.Message message = messages[index];
      if (message == null) {
        index++;
        continue;
      }
      if (message.mediaAlbumId != 0) {
        List<TdApi.Message> album = new ArrayList<>();
        long albumId = message.mediaAlbumId;
        long maxAlbumMessageId = 0;
        while (
          index <= maxIndex &&
          messages[index] != null &&
          messages[index].mediaAlbumId == albumId
        ) {
          album.add(messages[index]);
          if (messages[index].id > maxAlbumMessageId) {
            maxAlbumMessageId = messages[index].id;
          }
          index++;
        }
        if (!isFilteredAlbum(tdlib, album)) {
          visible.addAll(album);
        } else if (maxAlbumMessageId > maxFilteredOut[0]) {
          maxFilteredOut[0] = maxAlbumMessageId;
        }
      } else {
        if (!isFiltered(tdlib, message)) {
          visible.add(message);
        } else if (message.id > maxFilteredOut[0]) {
          maxFilteredOut[0] = message.id;
        }
        index++;
      }
    }
    return visible.toArray(new TdApi.Message[0]);
  }

  public static boolean isBroadcastChannel (@NonNull Tdlib tdlib, long chatId) {
    if (tdlib.isChannel(chatId)) {
      return true;
    }
    TdApi.Chat chat = tdlib.chat(chatId);
    return chat != null &&
      chat.type != null &&
      chat.type.getConstructor() == TdApi.ChatTypeSupergroup.CONSTRUCTOR &&
      ((TdApi.ChatTypeSupergroup) chat.type).isChannel;
  }

  public static boolean isFiltered (@NonNull Tdlib tdlib, @Nullable TdApi.Message message) {
    boolean skip = !MoexConfig.filtersEnabled ||
      message == null ||
      message.content == null ||
      isOwnMessage(tdlib, message);
    if (skip) {
      return false;
    }
    Compiled state = getCompiled();
    if (
      isSenderFiltered(tdlib, state, message.senderId) ||
      isShadowBannedOrBlocked(tdlib, state, message.viaBotUserId)
    ) {
      return true;
    }
    if (!isFilterableContent(message.content) || !hasContentRules(tdlib, state, message.chatId)) {
      return false;
    }
    StringBuilder builder = new StringBuilder();
    appendContent(builder, message.content);
    return evaluateRules(tdlib, state, message.chatId, builder.toString());
  }

  public static boolean isFilteredAlbum (
    @NonNull Tdlib tdlib,
    @NonNull List<TdApi.Message> messages
  ) {
    if (!MoexConfig.filtersEnabled || messages.isEmpty() || messages.get(0) == null) {
      return false;
    }
    TdApi.Message first = messages.get(0);
    Compiled state = getCompiled();
    boolean viaBlocked = false;
    for (TdApi.Message message : messages) {
      if (message == null) {
        continue;
      }
      if (isOwnMessage(tdlib, message)) {
        return false;
      }
      if (!viaBlocked && isShadowBannedOrBlocked(tdlib, state, message.viaBotUserId)) {
        viaBlocked = true;
      }
    }
    if (viaBlocked || isSenderFiltered(tdlib, state, first.senderId)) {
      return true;
    }
    if (!hasContentRules(tdlib, state, first.chatId)) {
      return false;
    }
    StringBuilder builder = new StringBuilder();
    for (TdApi.Message message : messages) {
      if (message != null && message.content != null) {
        appendContent(builder, message.content);
      }
    }
    return evaluateRules(tdlib, state, first.chatId, builder.toString());
  }

  public static boolean isFilteredInlineReply (
    @NonNull Tdlib tdlib,
    long chatId,
    long originChatId,
    @Nullable TdApi.MessageOrigin origin,
    @Nullable TdApi.MessageContent content,
    @Nullable TdApi.TextQuote quote
  ) {
    if (!MoexConfig.filtersEnabled || chatId == 0) {
      return false;
    }
    Compiled state = getCompiled();
    if (origin != null) {
      int constructor = origin.getConstructor();
      if (constructor == TdApi.MessageOriginUser.CONSTRUCTOR) {
        long userId = ((TdApi.MessageOriginUser) origin).senderUserId;
        if (userId != 0 && userId == tdlib.myUserId()) {
          return false;
        }
        if (isShadowBannedOrBlocked(tdlib, state, userId)) {
          return true;
        }
      } else if (constructor == TdApi.MessageOriginChat.CONSTRUCTOR) {
        long senderChatId = ((TdApi.MessageOriginChat) origin).senderChatId;
        if (isShadowBannedOrBlocked(tdlib, state, senderChatId)) {
          return true;
        }
      } else if (constructor == TdApi.MessageOriginChannel.CONSTRUCTOR) {
        long channelId = ((TdApi.MessageOriginChannel) origin).chatId;
        if (isShadowBannedOrBlocked(tdlib, state, channelId)) {
          return true;
        }
      }
    }
    boolean checkChat = hasContentRules(tdlib, state, chatId);
    boolean checkOrigin = originChatId != 0 &&
      originChatId != chatId &&
      hasContentRules(tdlib, state, originChatId);
    if (!checkChat && !checkOrigin) {
      return false;
    }
    StringBuilder builder = new StringBuilder();
    if (content != null) {
      appendContent(builder, content);
    }
    if (quote != null && quote.text != null) {
      if (content == null && isOnlyEmoji(quote.text)) {
        appendPart(builder, "<type>" + TYPE_EMOJIS + "</type>");
      }
      appendPart(builder, quote.text.text);
    }
    String text = builder.toString();
    return (checkChat && evaluateRules(tdlib, state, chatId, text)) ||
      (checkOrigin && evaluateRules(tdlib, state, originChatId, text));
  }

  private static boolean isOwnMessage (@NonNull Tdlib tdlib, @NonNull TdApi.Message message) {
    if (message.isOutgoing) {
      return true;
    }
    long myUserId = tdlib.myUserId();
    return myUserId != 0 &&
      message.senderId != null &&
      message.senderId.getConstructor() == TdApi.MessageSenderUser.CONSTRUCTOR &&
      ((TdApi.MessageSenderUser) message.senderId).userId == myUserId;
  }

  private static boolean isShadowBannedOrBlocked (
    @Nullable Tdlib tdlib,
    @NonNull Compiled state,
    long id
  ) {
    if (id == 0) {
      return false;
    }
    return state.shadowBanned.contains(id) ||
      (MoexConfig.filtersHideBlocked && tdlib != null && isMainBlocked(tdlib, id));
  }

  private static boolean isSenderFiltered (
    @NonNull Tdlib tdlib,
    @NonNull Compiled state,
    @Nullable TdApi.MessageSender senderId
  ) {
    return senderId != null && isShadowBannedOrBlocked(tdlib, state, Td.getSenderId(senderId));
  }

  private static boolean isSharedScopeMatch (@NonNull Tdlib tdlib, long chatId) {
    if (isBroadcastChannel(tdlib, chatId)) {
      return MoexConfig.filtersInChannels;
    }
    TdApi.Chat chat = tdlib.chat(chatId);
    boolean isGroup = chat != null && chat.type != null
      ? tdlib.isMultiChat(chat)
      : tdlib.isMultiChat(chatId);
    return isGroup ? MoexConfig.filtersInGroups : MoexConfig.filtersInChats;
  }

  private static boolean hasContentRules (
    @NonNull Tdlib tdlib,
    @NonNull Compiled state,
    long chatId
  ) {
    return state.chats.containsKey(chatId) ||
      (!state.shared.isEmpty() && isSharedScopeMatch(tdlib, chatId));
  }

  private static boolean evaluateRules (
    @NonNull Tdlib tdlib,
    @NonNull Compiled state,
    long chatId,
    @NonNull String content
  ) {
    RuleSet chatRules = state.chats.get(chatId);
    if (chatRules != null) {
      int result = chatRules.evaluate(content);
      if (result != RESULT_PASS) {
        return result == RESULT_HIDE;
      }
    }
    return !state.shared.isEmpty() &&
      isSharedScopeMatch(tdlib, chatId) &&
      state.shared.evaluate(content) == RESULT_HIDE;
  }

  private static boolean matchesAny (@NonNull List<Pattern> patterns, @NonNull String text) {
    for (int i = 0, count = patterns.size(); i < count; i++) {
      if (patterns.get(i).matcher(text).find()) {
        return true;
      }
    }
    return false;
  }

  // Excludes chat service messages so reversed content rules do not hide system events
  private static boolean isFilterableContent (@NonNull TdApi.MessageContent content) {
    switch (content.getConstructor()) {
      case TdApi.MessageText.CONSTRUCTOR:
      case TdApi.MessageAnimatedEmoji.CONSTRUCTOR:
      case TdApi.MessageAnimation.CONSTRUCTOR:
      case TdApi.MessageAudio.CONSTRUCTOR:
      case TdApi.MessageDocument.CONSTRUCTOR:
      case TdApi.MessagePhoto.CONSTRUCTOR:
      case TdApi.MessageSticker.CONSTRUCTOR:
      case TdApi.MessageVideo.CONSTRUCTOR:
      case TdApi.MessageVideoNote.CONSTRUCTOR:
      case TdApi.MessageVoiceNote.CONSTRUCTOR:
      case TdApi.MessageLocation.CONSTRUCTOR:
      case TdApi.MessageLiveLocation.CONSTRUCTOR:
      case TdApi.MessageVenue.CONSTRUCTOR:
      case TdApi.MessageContact.CONSTRUCTOR:
      case TdApi.MessageDice.CONSTRUCTOR:
      case TdApi.MessageGame.CONSTRUCTOR:
      case TdApi.MessagePoll.CONSTRUCTOR:
      case TdApi.MessageCall.CONSTRUCTOR:
      case TdApi.MessageUnsupported.CONSTRUCTOR:
      case TdApi.MessageStory.CONSTRUCTOR:
      case TdApi.MessagePaidMedia.CONSTRUCTOR:
      case TdApi.MessageChecklist.CONSTRUCTOR:
      case TdApi.MessageInvoice.CONSTRUCTOR:
      case TdApi.MessageGiveaway.CONSTRUCTOR:
      case TdApi.MessageGiveawayWinners.CONSTRUCTOR:
      case TdApi.MessageGiveawayPrizeStars.CONSTRUCTOR:
      case TdApi.MessagePremiumGiftCode.CONSTRUCTOR:
      case TdApi.MessageGift.CONSTRUCTOR:
      case TdApi.MessageUpgradedGift.CONSTRUCTOR:
      case TdApi.MessageStakeDice.CONSTRUCTOR:
      case TdApi.MessageRichMessage.CONSTRUCTOR:
      case TdApi.MessageWidget.CONSTRUCTOR:
        return true;
      default:
        return Td.textOrCaption(content) != null;
    }
  }

  private static void appendContent (
    @NonNull StringBuilder builder,
    @NonNull TdApi.MessageContent content
  ) {
    int constructor = content.getConstructor();
    if (constructor == TdApi.MessageSticker.CONSTRUCTOR) {
      TdApi.MessageSticker stickerMessage = (TdApi.MessageSticker) content;
      boolean isAnimated = stickerMessage.sticker != null &&
        stickerMessage.sticker.format != null &&
        (stickerMessage.sticker.format.getConstructor() == TdApi.StickerFormatTgs.CONSTRUCTOR ||
          stickerMessage.sticker.format.getConstructor() == TdApi.StickerFormatWebm.CONSTRUCTOR);
      int typeTag = isAnimated ? TYPE_ANIMATED_STICKER : TYPE_STICKER;
      appendPart(builder, "<type>" + typeTag + "</type>");
    } else if (constructor == TdApi.MessagePoll.CONSTRUCTOR) {
      TdApi.Poll poll = ((TdApi.MessagePoll) content).poll;
      if (poll != null) {
        if (poll.question != null) {
          appendPart(builder, poll.question.text);
        }
        if (poll.options != null) {
          for (TdApi.PollOption option : poll.options) {
            if (option != null && option.text != null && option.text.text != null) {
              appendPart(builder, "\uD83D\uDD18 " + option.text.text);
            }
          }
        }
      }
    } else {
      TdApi.FormattedText formattedText = Td.textOrCaption(content);
      if (constructor == TdApi.MessageAnimation.CONSTRUCTOR) {
        appendPart(builder, "<type>" + TYPE_GIF + "</type>");
      } else if (
        constructor == TdApi.MessageAnimatedEmoji.CONSTRUCTOR ||
        (constructor == TdApi.MessageText.CONSTRUCTOR && isOnlyEmoji(formattedText))
      ) {
        appendPart(builder, "<type>" + TYPE_EMOJIS + "</type>");
      }
      if (formattedText != null) {
        appendPart(builder, formattedText.text);
      }
    }
  }

  private static boolean isOnlyEmoji (@Nullable TdApi.FormattedText formattedText) {
    if (formattedText == null || StringUtils.isEmpty(formattedText.text)) {
      return false;
    }
    String text = formattedText.text;
    int length = text.length();
    // state[0] = cursor index, state[1] = 0 (no emoji yet), 1 (found emoji), -1 (non-emoji text)
    int[] state = {0, 0};
    if (formattedText.entities != null) {
      for (TdApi.TextEntity entity : formattedText.entities) {
        if (entity == null || entity.type == null) {
          continue;
        }
        switch (entity.type.getConstructor()) {
          case TdApi.TextEntityTypeBold.CONSTRUCTOR:
          case TdApi.TextEntityTypeItalic.CONSTRUCTOR:
          case TdApi.TextEntityTypeUnderline.CONSTRUCTOR:
          case TdApi.TextEntityTypeStrikethrough.CONSTRUCTOR:
          case TdApi.TextEntityTypeSpoiler.CONSTRUCTOR:
            continue;
          case TdApi.TextEntityTypeCustomEmoji.CONSTRUCTOR: {
            int start = Math.max(0, Math.min(entity.offset, length));
            int end = Math.max(start, Math.min(entity.offset + entity.length, length));
            if (start < state[0]) {
              continue;
            }
            if (!checkEmojiSlice(text, state[0], start, state)) {
              return false;
            }
            if (end > start) {
              state[1] = 1;
            }
            state[0] = end;
            continue;
          }
          default:
            return false;
        }
      }
    }
    return checkEmojiSlice(text, state[0], length, state) && state[1] == 1;
  }

  private static boolean checkEmojiSlice (String text, int start, int end, int[] state) {
    if (start >= end) {
      return true;
    }
    state[0] = start;
    Emoji.instance().replaceEmoji(text, start, end, null, (input, code, info, position, length) -> {
      if (length <= 0 || state[1] < 0) {
        return true;
      }
      for (int i = state[0]; i < position; i++) {
        if (!Character.isWhitespace(text.charAt(i))) {
          state[1] = -1;
          return true;
        }
      }
      state[0] = Math.max(state[0], Math.min(position + length, end));
      state[1] = 1;
      return true;
    }, true);
    if (state[1] < 0) {
      return false;
    }
    for (int i = state[0]; i < end; i++) {
      if (!Character.isWhitespace(text.charAt(i))) {
        return false;
      }
    }
    state[0] = end;
    return true;
  }

  private static void appendPart (@NonNull StringBuilder builder, @Nullable String part) {
    if (part == null || part.isEmpty()) {
      return;
    }
    if (builder.length() > 0) {
      builder.append('\n');
    }
    builder.append(part);
  }
}
