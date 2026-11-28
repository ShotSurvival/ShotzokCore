package com.shotzok.keyshop;

import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * A module's old per-file Keys currency option, kept readable but no longer
 * obeyed.
 *
 * <p>There is one Keys currency id: {@code keyshop.yml}'s {@code currency},
 * served by {@code ShotzokCorePlugin.keyCurrency()}, and the only id the
 * Keyshop deposit path accepts. Kill Rewards ({@code rewards.currency}) and
 * Free Keys ({@code campaign.currency}) each used to carry their own copy of
 * that id, which is exactly how one copy silently drifts: rename the Keys
 * currency and every payout reading a stale copy is rejected. The old keys
 * stay in owner files - removing owner keys is not ours to do - but a value
 * that disagrees with the real Keys currency is reported once and ignored.
 */
public final class LegacyKeyCurrencySetting {
    private final String location;
    private final Consumer<String> warning;
    private final AtomicBoolean warned = new AtomicBoolean();

    /**
     * @param location the file and path of the old option, for the warning,
     *                 e.g. {@code "kill-rewards.yml rewards.currency"}
     */
    public LegacyKeyCurrencySetting(String location, Consumer<String> warning) {
        this.location = Objects.requireNonNull(location, "location");
        this.warning = Objects.requireNonNull(warning, "warning");
    }

    /**
     * The currency to pay in: always {@code keyCurrency}. Warns once per
     * instance when the old option names something else.
     *
     * @param configured  the old option's value, or {@code null} when absent
     * @param keyCurrency the one Keys currency id; blank while Keyshop is not
     *                    loaded, in which case nothing is compared and the
     *                    blank id makes the deposit fail rather than guess
     */
    public String resolve(String configured, String keyCurrency) {
        String authoritative = keyCurrency == null ? "" : keyCurrency;
        if (configured != null
                && !configured.isBlank()
                && !authoritative.isBlank()
                && !configured.trim().toLowerCase(Locale.ROOT)
                        .equals(authoritative.trim().toLowerCase(Locale.ROOT))
                && warned.compareAndSet(false, true)) {
            warning.accept(location + " is '" + configured
                    + "' but the Keys currency is '" + authoritative
                    + "' (keyshop.yml currency). The old option is ignored; "
                    + "payouts use the Keys currency.");
        }
        return authoritative;
    }
}
