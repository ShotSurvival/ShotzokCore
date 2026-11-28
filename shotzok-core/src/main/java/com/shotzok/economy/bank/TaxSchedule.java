package com.shotzok.economy.bank;

import java.io.IOException;
import java.math.BigDecimal;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * The bank-tax schedule from {@code bank.yml}: a rate charged at each collection on the balance
 * held at that moment, and a collection period in whole UTC days.
 *
 * <p>Two forms are accepted. The original {@code tax.daily-percent} alone means that rate per
 * day, collected every midnight UTC. Adding {@code tax.period-hours} (a multiple of 24) together
 * with {@code tax.period-percent} charges that percentage per period instead, collected at every
 * period boundary; for example {@code period-hours: 48} with {@code period-percent: "3.00"}.
 * The rate is stored per day in the Money database, so the per-period rate must split into a
 * whole number of basis points per day (3.00% per 48 hours is 1.50% per day).
 */
record TaxSchedule(int dailyBasisPoints, int periodDays) {
    static TaxSchedule read(YamlConfiguration yaml) throws IOException {
        boolean periodic = yaml.contains("tax.period-hours") || yaml.contains("tax.period-percent");
        if (!periodic) {
            int daily = basisPoints(yaml, "tax.daily-percent");
            if (daily < 0 || daily > 10_000) throw new IOException("Daily tax must be 0..100 percent");
            return new TaxSchedule(daily, 1);
        }
        if (!yaml.isInt("tax.period-hours")) {
            throw new IOException("tax.period-hours must be a whole number of hours");
        }
        int hours = yaml.getInt("tax.period-hours");
        if (hours % 24 != 0 || hours / 24 < BankTaxAccrual.MINIMUM_PERIOD_DAYS
                || hours / 24 > BankTaxAccrual.MAXIMUM_PERIOD_DAYS) {
            throw new IOException("tax.period-hours must be a multiple of 24 from 24 to 720");
        }
        int days = hours / 24;
        int perPeriod = basisPoints(yaml, "tax.period-percent");
        if (perPeriod < 0 || perPeriod > 10_000) throw new IOException("tax.period-percent must be 0..100");
        if (perPeriod % days != 0) {
            throw new IOException("tax.period-percent must split evenly into whole 0.01% steps per day"
                    + " (for example 3.00 per 48 hours is 1.50 per day)");
        }
        return new TaxSchedule(perPeriod / days, days);
    }

    /** The rate charged per collection period, in basis points. */
    int periodBasisPoints() {
        return dailyBasisPoints * periodDays;
    }

    private static int basisPoints(YamlConfiguration yaml, String path) throws IOException {
        String text = yaml.getString(path);
        if (text == null || text.isBlank()) throw new IOException("Missing " + path);
        try {
            return new BigDecimal(text.trim()).movePointRight(2).intValueExact();
        } catch (ArithmeticException | NumberFormatException invalid) {
            throw new IOException(path + " must be a percentage with at most two decimals", invalid);
        }
    }
}
