package com.shotzok.settings;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SettingsKeysTest {
    @Test
    void challengeAutoClaimToggleWorksWithoutAQuestSetting() {
        PlayerSettings original = defaults();
        PlayerSettings toggled = SettingsKeys.toggled(original, SettingsKeys.CHALLENGE_AUTO_CLAIM);

        assertTrue(toggled.challengeAutoClaim());
    }

    @Test
    void archivedQuestAutoClaimKeyIsNotExposedOrToggleable() {
        PlayerSettings original = defaults();

        assertFalse(SettingsKeys.ordered().contains("quest-auto-claim"));
        assertSame(original, SettingsKeys.toggled(original, "quest-auto-claim"));
    }

    @Test
    void retiredJoinLeaveSettingIsNotExposedOrToggleable() {
        PlayerSettings original = defaults();

        assertFalse(SettingsKeys.ordered().contains("join-leave-messages"));
        assertSame(original, SettingsKeys.toggled(original, "join-leave-messages"));
    }

    @Test
    void tpaConfirmationTogglesAreIndependent() {
        PlayerSettings outgoingDisabled = SettingsKeys.toggled(defaults(), SettingsKeys.OUTGOING_TPA_CONFIRMATION);

        assertFalse(outgoingDisabled.outgoingTpaConfirmation());
        assertTrue(outgoingDisabled.incomingTpaConfirmation());
    }

    @Test
    void incomingTpaTypesCanBeDisabledIndependently() {
        PlayerSettings tpaDisabled = SettingsKeys.toggled(defaults(), SettingsKeys.RECEIVE_TPA_REQUESTS);

        assertFalse(tpaDisabled.receiveTpaRequests());
        assertTrue(tpaDisabled.receiveTpaHereRequests());
    }

    @Test
    void tpaAutoAcceptDefaultsOffAndTogglesIndependently() {
        PlayerSettings auto = SettingsKeys.toggled(defaults(), SettingsKeys.TPA_AUTO_ACCEPT);

        assertTrue(auto.tpaAutoAccept());
        assertTrue(auto.receiveTpaRequests());
        assertTrue(auto.receiveTpaHereRequests());
    }

    @Test
    void tpaMessagesCanBeDisabledWithoutChangingAutoAccept() {
        PlayerSettings disabled = SettingsKeys.toggled(defaults(), SettingsKeys.TPA_CHAT_MESSAGES);

        assertFalse(disabled.tpaChatMessages());
        assertFalse(disabled.tpaAutoAccept());
    }

    @Test
    void passiveKeyNotificationCanBeDisabledIndependently() {
        PlayerSettings disabled = SettingsKeys.toggled(defaults(), SettingsKeys.PASSIVE_KEY_NOTIFICATIONS);

        assertFalse(disabled.passiveKeyNotifications());
        assertTrue(disabled.advancementXpFeedback());
    }

    @Test
    void scoreboardLinesCanBeToggledIndependently() {
        PlayerSettings keysHidden = SettingsKeys.toggled(defaults(), SettingsKeys.SCOREBOARD_KEYS);

        assertFalse(keysHidden.scoreboardKeys());
        assertTrue(keysHidden.scoreboardRebirth());
        assertTrue(keysHidden.scoreboardLevel());
        assertTrue(keysHidden.scoreboardPlaytime());
        assertTrue(keysHidden.scoreboardPing());
        assertTrue(keysHidden.scoreboardKills());
        assertTrue(keysHidden.scoreboardDeaths());
        assertTrue(keysHidden.scoreboard());
    }

    @Test
    void combatScoreboardLinesToggleIndependently() {
        PlayerSettings killsHidden = SettingsKeys.toggled(
                defaults(), SettingsKeys.SCOREBOARD_KILLS);
        PlayerSettings bothHidden = SettingsKeys.toggled(
                killsHidden, SettingsKeys.SCOREBOARD_DEATHS);

        assertFalse(bothHidden.scoreboardKills());
        assertFalse(bothHidden.scoreboardDeaths());
        assertTrue(bothHidden.scoreboardKeys());
        assertTrue(bothHidden.scoreboardPlaytime());
    }

    @Test
    void moneyAndReceivePaymentsAreIndependentAuthoritativeSettings() {
        PlayerSettings defaults = defaults();
        assertTrue(defaults.scoreboardMoney());
        assertTrue(defaults.receivePayments());

        PlayerSettings moneyHidden =
                SettingsKeys.toggled(defaults, SettingsKeys.SCOREBOARD_MONEY);
        PlayerSettings paymentsDisabled =
                SettingsKeys.toggled(moneyHidden, SettingsKeys.RECEIVE_PAYMENTS);

        assertFalse(paymentsDisabled.scoreboardMoney());
        assertFalse(paymentsDisabled.receivePayments());
        assertTrue(paymentsDisabled.scoreboardKeys());
        assertTrue(paymentsDisabled.scoreboard());
    }

    @Test
    void auctionPreferencesToggleIndependentlyAndDefaultOn() {
        PlayerSettings original = defaults();
        assertTrue(original.auctionPurchaseConfirmation());
        assertTrue(original.auctionSounds());
        assertTrue(original.auctionSoldNotifications());

        PlayerSettings confirmationDisabled = SettingsKeys.toggled(
                original, SettingsKeys.AUCTION_PURCHASE_CONFIRMATION);
        PlayerSettings soundsDisabled = SettingsKeys.toggled(
                confirmationDisabled, SettingsKeys.AUCTION_SOUNDS);
        PlayerSettings notificationsDisabled = SettingsKeys.toggled(
                soundsDisabled, SettingsKeys.AUCTION_SOLD_NOTIFICATIONS);

        assertFalse(notificationsDisabled.auctionPurchaseConfirmation());
        assertFalse(notificationsDisabled.auctionSounds());
        assertFalse(notificationsDisabled.auctionSoldNotifications());
        assertTrue(notificationsDisabled.receivePayments());
    }

    @Test
    void mobSpawningCanBeDisabledWithoutChangingMobTargeting() {
        PlayerSettings spawningDisabled = SettingsKeys.toggled(defaults(), SettingsKeys.MOB_SPAWNING);

        assertFalse(spawningDisabled.mobSpawning());
        assertTrue(spawningDisabled.mobTargeting());
    }

    private PlayerSettings defaults() {
        return new PlayerSettings(true, true, true, true, true, true, true, true, true, true, true, false, true, true, true, true, false, false, true, true, true, true, true);
    }
}
