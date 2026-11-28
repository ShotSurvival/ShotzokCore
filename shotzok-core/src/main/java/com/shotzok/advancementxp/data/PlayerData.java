package com.shotzok.advancementxp.data;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public final class PlayerData {
    private final UUID uuid;
    private String name;
    private int level;
    private long xp;
    private int rebirths;
    private final Set<String> rewardedAdvancements;
    private final Set<Integer> claimedRewards;
    private ChallengeAwardProof challengeAwardProof;
    private ChallengeResetProof challengeResetProof;
    private ChallengeKeyAwardProof challengeKeyAwardProof;
    private PendingAdvancementKeyReward pendingAdvancementKeyReward;

    public PlayerData(UUID uuid, String name, int level, long xp, Set<String> rewardedAdvancements, Set<Integer> claimedRewards) {
        this(uuid, name, level, xp, 0, rewardedAdvancements, claimedRewards);
    }

    public PlayerData(UUID uuid, String name, int level, long xp, int rebirths,
            Set<String> rewardedAdvancements, Set<Integer> claimedRewards) {
        this(
                uuid,
                name,
                level,
                xp,
                rebirths,
                rewardedAdvancements,
                claimedRewards,
                ChallengeAwardProof.initial(),
                ChallengeResetProof.initial());
    }

    public PlayerData(
            UUID uuid,
            String name,
            int level,
            long xp,
            int rebirths,
            Set<String> rewardedAdvancements,
            Set<Integer> claimedRewards,
            ChallengeAwardProof challengeAwardProof
    ) {
        this(
                uuid,
                name,
                level,
                xp,
                rebirths,
                rewardedAdvancements,
                claimedRewards,
                challengeAwardProof,
                ChallengeResetProof.initial());
    }

    public PlayerData(
            UUID uuid,
            String name,
            int level,
            long xp,
            int rebirths,
            Set<String> rewardedAdvancements,
            Set<Integer> claimedRewards,
            ChallengeAwardProof challengeAwardProof,
            ChallengeResetProof challengeResetProof
    ) {
        this(uuid, name, level, xp, rebirths, rewardedAdvancements,
                claimedRewards, challengeAwardProof, challengeResetProof,
                ChallengeKeyAwardProof.initial(), null);
    }

    public PlayerData(
            UUID uuid,
            String name,
            int level,
            long xp,
            int rebirths,
            Set<String> rewardedAdvancements,
            Set<Integer> claimedRewards,
            ChallengeAwardProof challengeAwardProof,
            ChallengeResetProof challengeResetProof,
            ChallengeKeyAwardProof challengeKeyAwardProof,
            PendingAdvancementKeyReward pendingAdvancementKeyReward
    ) {
        this.uuid = uuid;
        this.name = name;
        this.level = Math.max(1, level);
        this.xp = Math.max(0L, xp);
        this.rebirths = Math.max(0, rebirths);
        this.rewardedAdvancements = new HashSet<>(rewardedAdvancements);
        this.claimedRewards = new HashSet<>(claimedRewards);
        this.challengeAwardProof = java.util.Objects.requireNonNull(
                challengeAwardProof,
                "challengeAwardProof");
        this.challengeResetProof = java.util.Objects.requireNonNull(
                challengeResetProof,
                "challengeResetProof");
        this.challengeKeyAwardProof = java.util.Objects.requireNonNull(
                challengeKeyAwardProof,
                "challengeKeyAwardProof");
        this.pendingAdvancementKeyReward = pendingAdvancementKeyReward;
    }

    public UUID uuid() {
        return uuid;
    }

    public String name() {
        return name;
    }

    public void setName(String name) {
        if (name != null && !name.isBlank()) {
            this.name = name;
        }
    }

    public int level() {
        return level;
    }

    public void setLevel(int level) {
        this.level = Math.max(1, level);
    }

    public long xp() {
        return xp;
    }

    public void setXp(long xp) {
        this.xp = Math.max(0L, xp);
    }

    public int rebirths() {
        return rebirths;
    }

    public void setRebirths(int rebirths) {
        this.rebirths = Math.max(0, rebirths);
    }

    public Set<String> rewardedAdvancements() {
        return rewardedAdvancements;
    }

    public Set<Integer> claimedRewards() {
        return claimedRewards;
    }

    public ChallengeAwardProof challengeAwardProof() {
        return challengeAwardProof;
    }

    public void setChallengeAwardProof(ChallengeAwardProof proof) {
        this.challengeAwardProof = java.util.Objects.requireNonNull(
                proof,
                "proof");
    }

    public ChallengeResetProof challengeResetProof() {
        return challengeResetProof;
    }

    public void setChallengeResetProof(ChallengeResetProof proof) {
        this.challengeResetProof = java.util.Objects.requireNonNull(
                proof,
                "proof");
    }

    public ChallengeKeyAwardProof challengeKeyAwardProof() {
        return challengeKeyAwardProof;
    }

    public void setChallengeKeyAwardProof(ChallengeKeyAwardProof proof) {
        this.challengeKeyAwardProof = java.util.Objects.requireNonNull(proof, "proof");
    }

    public java.util.Optional<PendingAdvancementKeyReward> pendingAdvancementKeyReward() {
        return java.util.Optional.ofNullable(pendingAdvancementKeyReward);
    }

    public void setPendingAdvancementKeyReward(PendingAdvancementKeyReward reward) {
        this.pendingAdvancementKeyReward = reward;
    }
}
