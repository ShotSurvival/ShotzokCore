package com.shotzok.economy.money.persistence;

import com.shotzok.economy.money.LedgerDirection;
import com.shotzok.economy.money.LedgerPosting;
import com.shotzok.economy.money.MoneyAccountRef;
import com.shotzok.economy.money.MoneyOperationType;
import com.shotzok.economy.money.MoneySystemAccount;
import com.shotzok.economy.money.MoneySystemAccountPolicy;
import com.shotzok.economy.money.MoneyTransactionRequest;
import com.shotzok.economy.money.MoneyTransactionStatus;
import com.shotzok.economy.money.PlayerMoneyAccount;
import java.math.BigInteger;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class MoneyTransactionValidator {
    private final long maximumTransactionCents;

    MoneyTransactionValidator(long maximumTransactionCents) {
        this.maximumTransactionCents = maximumTransactionCents;
    }

    ValidationResult validate(MoneyTransactionRequest request) {
        return validate(request, false);
    }

    ValidationResult validatePersisted(MoneyTransactionRequest request) {
        return validate(request, true);
    }

    private ValidationResult validate(
            MoneyTransactionRequest request,
            boolean persistedHistory
    ) {
        List<LedgerPosting> postings = request.postings();
        if (postings.size() < 2) {
            return invalid(MoneyTransactionStatus.INVALID_REQUEST, "POSTING_COUNT");
        }
        if (!persistedHistory && !request.reason().liveWriteAllowed()) {
            return invalid(MoneyTransactionStatus.INVALID_REQUEST, "DORMANT_TRANSACTION_REASON");
        }

        Set<String> accountKeys = new HashSet<>();
        Set<MoneySystemAccount> systemAccounts = new HashSet<>();
        BigInteger debits = BigInteger.ZERO;
        BigInteger credits = BigInteger.ZERO;
        for (LedgerPosting posting : postings) {
            if (!posting.amount().isPositive()) {
                return invalid(MoneyTransactionStatus.INVALID_AMOUNT, "AMOUNT_NOT_POSITIVE");
            }
            if (posting.amount().cents() > maximumTransactionCents) {
                return invalid(MoneyTransactionStatus.INVALID_AMOUNT, "AMOUNT_LIMIT");
            }
            if (!accountKeys.add(posting.account().stableKey())) {
                return invalid(MoneyTransactionStatus.INVALID_REQUEST, "DUPLICATE_ACCOUNT");
            }
            BigInteger amount = BigInteger.valueOf(posting.amount().cents());
            if (posting.direction() == LedgerDirection.DEBIT) {
                debits = debits.add(amount);
            } else {
                credits = credits.add(amount);
            }
            if (posting.account() instanceof MoneySystemAccount systemAccount) {
                systemAccounts.add(systemAccount);
                if (!directionAllowed(systemAccount.policy(), posting.direction())) {
                    return invalid(MoneyTransactionStatus.INVALID_REQUEST, "SYSTEM_ACCOUNT_DIRECTION");
                }
            }
        }

        BigInteger maximum = BigInteger.valueOf(maximumTransactionCents);
        if (debits.signum() == 0
                || !debits.equals(credits)
                || debits.compareTo(maximum) > 0) {
            return invalid(MoneyTransactionStatus.INVALID_REQUEST, "UNBALANCED_POSTINGS");
        }
        boolean reasonAcceptsAccounts = persistedHistory
                ? request.reason().acceptsPersisted(systemAccounts)
                : request.reason().accepts(systemAccounts);
        if (!reasonAcceptsAccounts) {
            return invalid(MoneyTransactionStatus.INVALID_REQUEST, "REASON_ACCOUNT_MISMATCH");
        }
        if (!operationShapeValid(request)) {
            return invalid(MoneyTransactionStatus.INVALID_REQUEST, "OPERATION_SHAPE");
        }
        return ValidationResult.success();
    }

    private boolean operationShapeValid(MoneyTransactionRequest request) {
        List<LedgerPosting> postings = request.postings();
        return switch (request.operationType()) {
            case CREDIT_FROM_SYSTEM -> postings.size() == 2
                    && postings.stream().anyMatch(posting ->
                    posting.account() instanceof MoneySystemAccount
                            && posting.direction() == LedgerDirection.DEBIT)
                    && postings.stream().anyMatch(posting ->
                    posting.account() instanceof PlayerMoneyAccount
                            && posting.direction() == LedgerDirection.CREDIT);
            case DEBIT_TO_SYSTEM -> postings.size() == 2
                    && postings.stream().anyMatch(posting ->
                    posting.account() instanceof PlayerMoneyAccount
                            && posting.direction() == LedgerDirection.DEBIT)
                    && postings.stream().anyMatch(posting ->
                    posting.account() instanceof MoneySystemAccount
                            && posting.direction() == LedgerDirection.CREDIT);
            case PLAYER_TRANSFER -> request.reason().name().equals("PLAYER_TRANSFER")
                    && postings.size() == 2
                    && postings.stream().allMatch(posting -> posting.account() instanceof PlayerMoneyAccount)
                    && postings.stream().filter(posting -> posting.direction() == LedgerDirection.DEBIT).count() == 1
                    && postings.stream().filter(posting -> posting.direction() == LedgerDirection.CREDIT).count() == 1;
            case BALANCED_POSTING -> true;
        };
    }

    private boolean directionAllowed(
            MoneySystemAccountPolicy policy,
            LedgerDirection direction
    ) {
        return switch (policy) {
            case SOURCE_ONLY -> direction == LedgerDirection.DEBIT;
            case SINK_ONLY -> direction == LedgerDirection.CREDIT;
            case BIDIRECTIONAL -> true;
        };
    }

    private ValidationResult invalid(MoneyTransactionStatus status, String failureCode) {
        return new ValidationResult(false, status, failureCode);
    }

    record ValidationResult(
            boolean valid,
            MoneyTransactionStatus status,
            String failureCode
    ) {
        static ValidationResult success() {
            return new ValidationResult(true, MoneyTransactionStatus.APPLIED, "");
        }
    }
}
