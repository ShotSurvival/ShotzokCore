package com.shotzok.settings;

import java.util.List;

public final class SettingsKeys {
    public static final String PUBLIC_CHAT = "public-chat";
    public static final String PRIVATE_MESSAGES = "private-messages";
    public static final String ADVANCEMENT_MESSAGES = "advancement-messages";
    public static final String SCOREBOARD = "scoreboard";
    public static final String SCOREBOARD_KEYS = "scoreboard-keys";
    public static final String SCOREBOARD_MONEY = "scoreboard-money";
    public static final String SCOREBOARD_REBIRTH = "scoreboard-rebirth";
    public static final String SCOREBOARD_LEVEL = "scoreboard-level";
    public static final String SCOREBOARD_PLAYTIME = "scoreboard-playtime";
    public static final String SCOREBOARD_PING = "scoreboard-ping";
    public static final String SCOREBOARD_KILLS = "scoreboard-kills";
    public static final String SCOREBOARD_DEATHS = "scoreboard-deaths";
    public static final String ADVANCEMENT_XP_FEEDBACK = "advancementxp-feedback";
    public static final String PASSIVE_KEY_NOTIFICATIONS = "passive-key-notifications";
    public static final String NIGHT_VISION = "night-vision";
    public static final String DEATH_MESSAGES = "death-messages";
    public static final String MOB_SPAWNING = "mob-spawning";
    public static final String MOB_TARGETING = "mob-targeting";
    public static final String PHANTOM_TARGETING = "phantom-targeting";
    public static final String CHALLENGE_AUTO_CLAIM = "challenge-auto-claim";
    public static final String TPA_AUTO_ACCEPT = "tpa-auto-accept";
    public static final String TPA_CHAT_MESSAGES = "tpa-chat-messages";
    public static final String OUTGOING_TPA_CONFIRMATION = "outgoing-tpa-confirmation";
    public static final String INCOMING_TPA_CONFIRMATION = "incoming-tpa-confirmation";
    public static final String RECEIVE_TPA_REQUESTS = "receive-tpa-requests";
    public static final String RECEIVE_TPA_HERE_REQUESTS = "receive-tpahere-requests";
    public static final String RECEIVE_PAYMENTS = "receive-payments";
    public static final String PAYMENT_CHAT_MESSAGES = "payment-chat-messages";
    public static final String SELL_CASH_PAYOUT = "sell-cash-payout";
    public static final String AUCTION_PURCHASE_CONFIRMATION =
            "auction-purchase-confirmation";
    public static final String AUCTION_SOUNDS = "auction-sounds";
    public static final String AUCTION_SOLD_NOTIFICATIONS =
            "auction-sold-notifications";

    private static final List<String> ORDERED = List.of(
            PUBLIC_CHAT,
            PRIVATE_MESSAGES,
            ADVANCEMENT_MESSAGES,
            DEATH_MESSAGES,
            SCOREBOARD,
            SCOREBOARD_MONEY,
            SCOREBOARD_KEYS,
            SCOREBOARD_KILLS,
            SCOREBOARD_DEATHS,
            SCOREBOARD_PLAYTIME,
            SCOREBOARD_PING,
            ADVANCEMENT_XP_FEEDBACK,
            PASSIVE_KEY_NOTIFICATIONS,
            NIGHT_VISION,
            MOB_SPAWNING,
            MOB_TARGETING,
            PHANTOM_TARGETING,
            CHALLENGE_AUTO_CLAIM,
            TPA_AUTO_ACCEPT,
            TPA_CHAT_MESSAGES,
            OUTGOING_TPA_CONFIRMATION,
            INCOMING_TPA_CONFIRMATION,
            RECEIVE_TPA_REQUESTS,
            RECEIVE_TPA_HERE_REQUESTS,
            RECEIVE_PAYMENTS,
            PAYMENT_CHAT_MESSAGES,
            SELL_CASH_PAYOUT,
            AUCTION_PURCHASE_CONFIRMATION,
            AUCTION_SOUNDS,
            AUCTION_SOLD_NOTIFICATIONS
    );

    private SettingsKeys() {
    }

    public static List<String> ordered() {
        return ORDERED;
    }

    public static boolean value(PlayerSettings settings, String key) {
        return switch (key) {
            case PUBLIC_CHAT -> settings.publicChat();
            case PRIVATE_MESSAGES -> settings.privateMessages();
            case ADVANCEMENT_MESSAGES -> settings.advancementMessages();
            case SCOREBOARD -> settings.scoreboard();
            case SCOREBOARD_KEYS -> settings.scoreboardKeys();
            case SCOREBOARD_MONEY -> settings.scoreboardMoney();
            case SCOREBOARD_REBIRTH -> settings.scoreboardRebirth();
            case SCOREBOARD_LEVEL -> settings.scoreboardLevel();
            case SCOREBOARD_PLAYTIME -> settings.scoreboardPlaytime();
            case SCOREBOARD_PING -> settings.scoreboardPing();
            case SCOREBOARD_KILLS -> settings.scoreboardKills();
            case SCOREBOARD_DEATHS -> settings.scoreboardDeaths();
            case ADVANCEMENT_XP_FEEDBACK -> settings.advancementXpFeedback();
            case PASSIVE_KEY_NOTIFICATIONS -> settings.passiveKeyNotifications();
            case NIGHT_VISION -> settings.nightVision();
            case DEATH_MESSAGES -> settings.deathMessages();
            case MOB_SPAWNING -> settings.mobSpawning();
            case MOB_TARGETING -> settings.mobTargeting();
            case PHANTOM_TARGETING -> settings.phantomTargeting();
            case CHALLENGE_AUTO_CLAIM -> settings.challengeAutoClaim();
            case TPA_AUTO_ACCEPT -> settings.tpaAutoAccept();
            case TPA_CHAT_MESSAGES -> settings.tpaChatMessages();
            case OUTGOING_TPA_CONFIRMATION -> settings.outgoingTpaConfirmation();
            case INCOMING_TPA_CONFIRMATION -> settings.incomingTpaConfirmation();
            case RECEIVE_TPA_REQUESTS -> settings.receiveTpaRequests();
            case RECEIVE_TPA_HERE_REQUESTS -> settings.receiveTpaHereRequests();
            case RECEIVE_PAYMENTS -> settings.receivePayments();
            case PAYMENT_CHAT_MESSAGES -> settings.paymentChatMessages();
            case SELL_CASH_PAYOUT -> settings.sellCashPayout();
            case AUCTION_PURCHASE_CONFIRMATION -> settings.auctionPurchaseConfirmation();
            case AUCTION_SOUNDS -> settings.auctionSounds();
            case AUCTION_SOLD_NOTIFICATIONS -> settings.auctionSoldNotifications();
            default -> false;
        };
    }

    public static PlayerSettings toggled(PlayerSettings settings, String key) {
        if (!ORDERED.contains(key)) {
            return settings;
        }
        return new PlayerSettings(
                toggledValue(settings.publicChat(), key, PUBLIC_CHAT),
                toggledValue(settings.privateMessages(), key, PRIVATE_MESSAGES),
                toggledValue(settings.advancementMessages(), key, ADVANCEMENT_MESSAGES),
                toggledValue(settings.scoreboard(), key, SCOREBOARD),
                toggledValue(settings.scoreboardKeys(), key, SCOREBOARD_KEYS),
                toggledValue(settings.scoreboardRebirth(), key, SCOREBOARD_REBIRTH),
                toggledValue(settings.scoreboardLevel(), key, SCOREBOARD_LEVEL),
                toggledValue(settings.scoreboardPlaytime(), key, SCOREBOARD_PLAYTIME),
                toggledValue(settings.scoreboardPing(), key, SCOREBOARD_PING),
                toggledValue(settings.advancementXpFeedback(), key, ADVANCEMENT_XP_FEEDBACK),
                toggledValue(settings.passiveKeyNotifications(), key, PASSIVE_KEY_NOTIFICATIONS),
                toggledValue(settings.nightVision(), key, NIGHT_VISION),
                toggledValue(settings.deathMessages(), key, DEATH_MESSAGES),
                toggledValue(settings.mobSpawning(), key, MOB_SPAWNING),
                toggledValue(settings.mobTargeting(), key, MOB_TARGETING),
                toggledValue(settings.phantomTargeting(), key, PHANTOM_TARGETING),
                toggledValue(settings.challengeAutoClaim(), key, CHALLENGE_AUTO_CLAIM),
                toggledValue(settings.tpaAutoAccept(), key, TPA_AUTO_ACCEPT),
                toggledValue(settings.tpaChatMessages(), key, TPA_CHAT_MESSAGES),
                toggledValue(settings.outgoingTpaConfirmation(), key, OUTGOING_TPA_CONFIRMATION),
                toggledValue(settings.incomingTpaConfirmation(), key, INCOMING_TPA_CONFIRMATION),
                toggledValue(settings.receiveTpaRequests(), key, RECEIVE_TPA_REQUESTS),
                toggledValue(settings.receiveTpaHereRequests(), key, RECEIVE_TPA_HERE_REQUESTS),
                toggledValue(settings.scoreboardMoney(), key, SCOREBOARD_MONEY),
                toggledValue(settings.receivePayments(), key, RECEIVE_PAYMENTS),
                toggledValue(
                        settings.auctionPurchaseConfirmation(),
                        key,
                        AUCTION_PURCHASE_CONFIRMATION),
                toggledValue(settings.auctionSounds(), key, AUCTION_SOUNDS),
                toggledValue(
                        settings.auctionSoldNotifications(),
                        key,
                        AUCTION_SOLD_NOTIFICATIONS),
                toggledValue(settings.scoreboardKills(), key, SCOREBOARD_KILLS),
                toggledValue(settings.scoreboardDeaths(), key, SCOREBOARD_DEATHS),
                toggledValue(settings.paymentChatMessages(), key,
                        PAYMENT_CHAT_MESSAGES),
                toggledValue(settings.sellCashPayout(), key, SELL_CASH_PAYOUT)
        );
    }

    public static PlayerSettings withValue(PlayerSettings settings, String key, boolean value) {
        return value(settings, key) == value ? settings : toggled(settings, key);
    }

    private static boolean toggledValue(boolean current, String requested, String key) {
        return requested.equals(key) ? !current : current;
    }
}
