package com.shotzok.economy.bank;

import com.shotzok.core.message.*;
import com.shotzok.core.sound.*;
import com.shotzok.economy.money.MoneyAmount;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.*;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;

record BankConfig(YamlConfiguration yaml, int taxBasisPoints, int taxPeriodDays, long denomination, int maximumBills,
                  long enderLimit, Map<String, Button> buttons, List<Step> steps, DupeWebhookConfig webhook,
                  Map<String, ConfiguredMessage> messages, Map<String, ConfiguredSound> sounds) {
    static BankConfig read(YamlConfiguration yaml) throws IOException {
        try {
            if (yaml.getInt("config-version") != 1 || !yaml.isBoolean("enabled")) throw new IOException("Invalid bank version/enabled");
            TaxSchedule tax = TaxSchedule.read(yaml);
            int rate = tax.dailyBasisPoints();
            int paymentRate = new BigDecimal(text(yaml, "tax.payment-percent")).movePointRight(2).intValueExact();
            if (paymentRate < 0 || paymentRate >= 10000) throw new IOException("Payment tax must be below 100 percent");
            long denomination = MoneyAmount.parse(text(yaml, "cash.denomination")).cents();
            if (yaml.contains("cash.sell-payout-threshold")) {
                MoneyAmount.parse(text(yaml, "cash.sell-payout-threshold"));
            }
            long limit = MoneyAmount.parse(text(yaml, "cash.ender-chest-limit")).cents();
            int bills = yaml.getInt("cash.maximum-bills-per-bundle");
            if (denomination <= 0 || bills < 1 || bills > 64 || yaml.getInt("tax.sweep-page-size") < 1
                    || yaml.getInt("tax.sweep-page-size") > 100 || !yaml.isBoolean("cash.block-dropped-portals")
                    || !yaml.isInt("cash.drop-delay-millis") || yaml.getInt("cash.drop-delay-millis") < 0
                    || yaml.getInt("cash.drop-delay-millis") > 10_000) throw new IOException("Invalid bank limit");
            MoneyAmount.ofCents(Math.multiplyExact(denomination, bills));
            material(yaml, "cash.material"); text(yaml, "cash.name"); lore(yaml, "cash.lore");
            if (yaml.contains("cash.glint") && !yaml.isBoolean("cash.glint")) {
                throw new IOException("cash.glint must be true or false");
            }
            for (String mode : List.of("bank", "cash", "both")) text(yaml, "funding-labels." + mode);
            for (String key : List.of("currency-symbol", "permissions.use", "permissions.reload", "permissions.review", "permissions.resolve",
                    "withdraw-input.label", "withdraw-input.submit", "withdraw-input.cancel", "withdraw-input.cancel-word", "gui.title", "gui.amount-title", "webhook.environment-variable", "webhook.title", "webhook.content")) text(yaml, key);
            Map<String, Button> buttons = new HashMap<>();
            for (String name : List.of("balance", "deposit", "withdraw", "shop-funding", "auction-funding", "back", "close", "amount", "cancel", "confirm", "input")) {
                String path = "gui." + name;
                if (!yaml.isInt(path + ".slot")) throw new IOException("Invalid slot: " + path);
                int slot = yaml.getInt(path + ".slot"); if (slot != HIDDEN && (slot < 0 || slot >= 27)) throw new IOException("Slot must be -1 (hidden) or 0..26: " + path);
                buttons.put(name, new Button(slot, material(yaml, path + ".material"), text(yaml, path + ".name"), lore(yaml, path + ".lore")));
            }
            unique(buttons, "balance", "deposit", "withdraw", "shop-funding", "auction-funding", "back");
            unique(buttons, "balance", "deposit", "withdraw", "shop-funding", "auction-funding", "close");
            unique(buttons, "amount", "cancel", "confirm"); unique(buttons, "input", "cancel");
            for (String name : List.of("increase", "decrease")) {
                String path = "gui." + name;
                buttons.put(name, new Button(-1, material(yaml, path + ".material"), text(yaml, path + ".name"), lore(yaml, path + ".lore")));
            }
            var stepSection = yaml.getConfigurationSection("gui.steps");
            if (stepSection == null || stepSection.getKeys(false).isEmpty()) throw new IOException("Missing Bank quantity steps");
            Set<Integer> used = new HashSet<>();
            for (String name : List.of("amount", "cancel", "confirm")) if (buttons.get(name).slot() != HIDDEN) used.add(buttons.get(name).slot());
            List<Step> steps = new ArrayList<>();
            for (String key : stepSection.getKeys(false)) {
                int amount = Integer.parseInt(key);
                int plus = yaml.getInt("gui.steps." + key + ".plus-slot", -1), minus = yaml.getInt("gui.steps." + key + ".minus-slot", -1);
                if (amount < 1 || amount > 2304 || plus < HIDDEN || plus > 26 || minus < HIDDEN || minus > 26
                        || plus != HIDDEN && !used.add(plus) || minus != HIDDEN && !used.add(minus))
                    throw new IOException("Invalid or overlapping Bank quantity step");
                steps.add(new Step(amount, plus, minus));
            }
            Map<String, ConfiguredMessage> messages = new HashMap<>();
            for (String key : List.of("withdraw-menu-limit", "withdrawn", "deposited", "withdraw-amount", "deposit-amount", "deposit-too-many", "legacy-deposit", "withdraw-input", "review-expired", "review-failed", "review-input", "review-invalid-player", "review-invalid-input", "payment-summary", "player-only", "no-permission", "unavailable", "usage", "inventory-full", "insufficient-funds",
                    "busy", "success", "no-cash", "invalid-cash", "cash-frozen", "recovery-hold", "ender-limit", "restricted", "reloaded",
                    "reload-failed", "dupe-usage", "case-detail", "case-event", "case-history-next", "case-updated", "resolution-confirm", "resolution-complete", "resolution-rejected")) {
                messages.put(key, ConfiguredMessageAdapter.read(yaml, "messages." + key, MessageDelivery.ACTION_BAR));
            }
            messages.put("tax-reserved", yaml.contains("messages.tax-reserved")
                    ? ConfiguredMessageAdapter.read(yaml, "messages.tax-reserved", MessageDelivery.ACTION_BAR)
                    : messages.get("insufficient-funds"));
            // Optional keys, not in the shipped bank.yml: code defaults keep older owner files valid.
            optionalMessage(yaml, messages, "balance-limit", "&cThis would take your balance over the maximum Money balance");
            optionalMessage(yaml, messages, "retry", "&eThat transfer could not be prepared. Please try again");
            optionalMessage(yaml, messages, "drop-cooldown", "&eDropping cash has a short delay");
            Map<String, ConfiguredSound> sounds = new HashMap<>();
            validateReview(yaml);
            for (String key : List.of("open", "navigate", "success", "failure")) sounds.put(key, ConfiguredSoundAdapter.read(yaml, "sounds." + key));
            return new BankConfig(yaml, rate, tax.periodDays(), denomination, bills, limit, Map.copyOf(buttons), List.copyOf(steps), DupeWebhookConfig.read(yaml), Map.copyOf(messages), Map.copyOf(sounds));
        } catch (RuntimeException failure) { throw new IOException("Invalid bank.yml", failure); }
    }
    String text(String path) { return yaml.getString(path); }
    boolean cashGlint() { return yaml.getBoolean("cash.glint", true); }
    private static void optionalMessage(YamlConfiguration yaml, Map<String, ConfiguredMessage> messages, String key, String fallback) throws IOException {
        messages.put(key, yaml.contains("messages." + key)
                ? ConfiguredMessageAdapter.read(yaml, "messages." + key, MessageDelivery.ACTION_BAR)
                : new ConfiguredMessage(fallback, MessageDelivery.ACTION_BAR));
    }
    private static void validateReview(YamlConfiguration yaml) throws IOException {
        for (String title : List.of("list", "detail", "history", "notes", "evidence", "confirm", "input")) text(yaml, "review.titles." + title);
        for (String group : List.of("labels", "statuses", "filters", "reasons", "actions", "effects", "input", "failures")) {
            var section = yaml.getConfigurationSection("review." + group);
            if (section == null || section.getKeys(false).isEmpty()) throw new IOException("Missing review group: " + group);
            for (String key : section.getKeys(false)) text(yaml, "review." + group + "." + key);
        }
        for (String key : List.of("unknown-player", "unassigned", "system", "console", "frozen", "released", "existing-holders", "assigned-note", "location-player", "location-ender", "location-cursor", "location-container", "location-item")) text(yaml, "review.labels." + key);
        for (String key : List.of("OPEN", "INVESTIGATING", "RESOLVED", "DISMISSED")) text(yaml, "review.statuses." + key);
        for (String key : List.of("OPEN", "INVESTIGATING", "CLOSED", "ALL")) text(yaml, "review.filters." + key);
        for (String key : List.of("DUPLICATE", "REUSE")) text(yaml, "review.reasons." + key);
        for (String key : List.of("ASSIGN", "NOTE", "RESOLVE", "DISMISS", "RELEASE", "REISSUE", "DUPLICATE", "REUSE", "UNKNOWN")) text(yaml, "review.actions." + key);
        for (String key : List.of("RELEASE", "REISSUE", "RESOLVE")) text(yaml, "review.effects." + key);
        for (String key : List.of("recipient", "reason", "note", "submit", "cancel", "cancel-word")) text(yaml, "review.input." + key);
        text(yaml, "review.failures.DEFAULT");
        Map<String, Button> review = new HashMap<>();
        for (String key : List.of("entry", "event", "empty", "filter", "close", "previous", "next", "summary", "assign", "evidence", "notes", "history",
                "release", "reissue", "resolve", "back", "history-back", "add-note", "evidence-text", "confirm-summary", "confirm", "cancel", "input-chat")) {
            String path = "review.buttons." + key;
            int slot = yaml.getInt(path + ".slot", -1);
            if (slot < 0 || slot > 53) throw new IOException("Invalid review slot: " + key);
            review.put(key, new Button(slot, material(yaml, path + ".material"), text(yaml, path + ".name"), lore(yaml, path + ".lore")));
        }
        for (String key : List.of("filter", "close", "previous", "next", "history-back", "add-note"))
            if (review.get(key).slot() < 45) throw new IOException("Review list controls require slots 45..53");
        unique(review, "filter", "close", "previous", "next"); unique(review, "history-back", "add-note", "previous", "next");
        String[][] screens = {{"summary", "assign", "evidence", "notes", "history", "release", "reissue", "resolve", "back"},
                {"summary", "evidence-text", "back"}, {"confirm-summary", "confirm", "cancel"}, {"input-chat", "back"}};
        for (var screen : screens) { unique(review, screen); for (String key : screen) if (review.get(key).slot() >= 27) throw new IOException("Review detail slot exceeds 26"); }
    }
    long sellPayoutThreshold() {
        return MoneyAmount.parse(yaml.getString("cash.sell-payout-threshold", "1000.00")).cents();
    }

    private static String text(YamlConfiguration yaml, String path) throws IOException {
        if (!yaml.isString(path)) throw new IOException("Expected text: " + path); return yaml.getString(path);
    }
    private static Material material(YamlConfiguration yaml, String path) throws IOException {
        Material material = Material.getMaterial(text(yaml, path));
        if (material == null || !material.isItem() || material.isAir()) throw new IOException("Invalid material: " + path); return material;
    }
    private static List<String> lore(YamlConfiguration yaml, String path) throws IOException {
        if (!(yaml.get(path) instanceof List<?> values) || values.stream().anyMatch(value -> !(value instanceof String))) throw new IOException("Invalid lore: " + path);
        return values.stream().map(String.class::cast).toList();
    }
    private static void unique(Map<String, Button> buttons, String... names) throws IOException {
        Set<Integer> slots = new HashSet<>();
        for (String name : names) if (buttons.get(name).slot() != HIDDEN && !slots.add(buttons.get(name).slot())) throw new IOException("Overlapping bank slot: " + name);
    }
    record Step(int amount, int plusSlot, int minusSlot) { }
    /** A slot of -1 hides that button or quantity step. */
    static final int HIDDEN = -1;
    record Button(int slot, Material material, String name, List<String> lore) { }
}
