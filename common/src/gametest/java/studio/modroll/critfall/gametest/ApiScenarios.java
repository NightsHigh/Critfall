package studio.modroll.critfall.gametest;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Consumer;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.monster.Husk;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import studio.modroll.critfall.RollRuntime;
import studio.modroll.critfall.api.ArmorClassBreakdown;
import studio.modroll.critfall.api.AttackContext;
import studio.modroll.critfall.api.AttackDelivery;
import studio.modroll.critfall.api.ContestContext;
import studio.modroll.critfall.api.RollService;
import studio.modroll.critfall.api.combat.AttackOutcome;
import studio.modroll.critfall.api.combat.AttackResult;
import studio.modroll.critfall.api.combat.ContestResult;
import studio.modroll.critfall.api.combat.ContestSide;
import studio.modroll.critfall.api.combat.SaveResult;
import studio.modroll.critfall.api.dice.DiceExpression;
import studio.modroll.critfall.api.dice.DiceRoller;
import studio.modroll.critfall.api.dice.RollDetail;
import studio.modroll.critfall.api.dice.RollMode;
import studio.modroll.critfall.api.event.CombatInteractionEvent;
import studio.modroll.critfall.api.event.CritfallEvents;
import studio.modroll.critfall.api.event.PreAttackRollEvent;
import studio.modroll.critfall.api.feedback.RollFeedbackPayload;
import studio.modroll.critfall.combat.CombatText;
import studio.modroll.critfall.combat.FumbleCooldowns;
import studio.modroll.critfall.combat.Rules;
import studio.modroll.critfall.feedback.CapturingFeedbackSink;
import studio.modroll.critfall.feedback.DamageFeedbackPayload;
import studio.modroll.critfall.feedback.FeedbackSink;

/**
 * Drives combat purely through the public API: the automatic damage interception is
 * suppressed, and {@link RollService#performAttack} rolls, applies damage, and reports the result.
 * Scripted RNG exhaustion proves exactly one roll happens (no double-roll from the auto pipeline).
 */
public final class ApiScenarios {

    private static final String TEMPLATE = "empty";
    private static final float VANILLA_HIT = 3.0F;

    public static void drivenHitAppliesRolledDamageOnce(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        RollService.suppress(husk);
        RollService.suppress(pig);
        withRolls(
                helper,
                () -> {
                    // 13 + 3 (husk profile) = 16 vs AC 10 (pig) -> hit; 1d4+1 rolls 4 -> 5 damage.
                    AttackContext ctx = AttackContext.melee(
                            helper.getLevel().damageSources().mobAttack(husk), husk.getMainHandItem());
                    AttackResult result = RollService.performAttack(husk, pig, ctx);
                    if (result.outcome() != AttackOutcome.HIT) {
                        helper.fail("expected HIT, got " + result.outcome());
                    }
                    expectHealth(helper, pig, pig.getMaxHealth() - 5.0F);
                },
                13,
                4);
        cleanup(husk, pig);
        helper.succeed();
    }

    public static void drivenMissAppliesNoDamage(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        RollService.suppress(husk);
        RollService.suppress(pig);
        withRolls(
                helper,
                () -> {
                    // 5 + 3 = 8 vs AC 10 -> miss; no damage dice drawn.
                    AttackContext ctx = AttackContext.melee(
                            helper.getLevel().damageSources().mobAttack(husk), husk.getMainHandItem());
                    AttackResult result = RollService.performAttack(husk, pig, ctx);
                    if (result.outcome() != AttackOutcome.MISS) {
                        helper.fail("expected MISS, got " + result.outcome());
                    }
                    expectHealth(helper, pig, pig.getMaxHealth());
                },
                5);
        cleanup(husk, pig);
        helper.succeed();
    }

    public static void defenderAcBonusTurnsHitIntoMiss(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        RollService.suppress(husk);
        RollService.suppress(pig);
        withRolls(
                helper,
                () -> {
                    // 13 + 3 = 16 would beat the pig's base AC 10, but +7 cover lifts it to 17 -> miss.
                    AttackContext ctx = AttackContext.melee(
                                    helper.getLevel().damageSources().mobAttack(husk), husk.getMainHandItem())
                            .withDefenderAcBonus(7);
                    AttackResult result = RollService.performAttack(husk, pig, ctx);
                    if (result.outcome() != AttackOutcome.MISS) {
                        helper.fail("expected MISS, got " + result.outcome());
                    }
                    if (result.armorClass() != 17 || result.defenderAcBonus() != 7 || result.baseArmorClass() != 10) {
                        helper.fail("expected AC 10 (+7) = 17, got " + result.baseArmorClass() + " (+"
                                + result.defenderAcBonus() + ") = " + result.armorClass());
                    }
                    expectHealth(helper, pig, pig.getMaxHealth());
                },
                13);
        cleanup(husk, pig);
        helper.succeed();
    }

    public static void negativeDefenderAcBonusTurnsMissIntoHit(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        RollService.suppress(husk);
        RollService.suppress(pig);
        withRolls(
                helper,
                () -> {
                    // 5 + 3 = 8 would miss the pig's base AC 10, but -2 (flanked) drops it to 8 -> hit; 1d4+1 rolls 4
                    // -> 5.
                    AttackContext ctx = AttackContext.melee(
                                    helper.getLevel().damageSources().mobAttack(husk), husk.getMainHandItem())
                            .withDefenderAcBonus(-2);
                    AttackResult result = RollService.performAttack(husk, pig, ctx);
                    if (result.outcome() != AttackOutcome.HIT) {
                        helper.fail("expected HIT, got " + result.outcome());
                    }
                    if (result.armorClass() != 8 || result.defenderAcBonus() != -2 || result.baseArmorClass() != 10) {
                        helper.fail("expected AC 10 (-2) = 8, got " + result.baseArmorClass() + " ("
                                + result.defenderAcBonus() + ") = " + result.armorClass());
                    }
                    expectHealth(helper, pig, pig.getMaxHealth() - 5.0F);
                },
                5,
                4);
        cleanup(husk, pig);
        helper.succeed();
    }

    public static void suppressedTargetIgnoredByAutoPipeline(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        RollService.suppress(pig);
        // No rolls scripted: if the auto pipeline rolled, ScriptedRandom would throw. Vanilla applies.
        Rules before = RollRuntime.rules();
        RollRuntime.setRoller(new DiceRoller(ScriptedRandom.ofDieFaces()));
        RollRuntime.setRules(Rules.DEFAULTS);
        FumbleCooldowns.clear();
        try {
            pig.hurt(helper.getLevel().damageSources().mobAttack(husk), VANILLA_HIT);
            expectHealth(helper, pig, pig.getMaxHealth() - VANILLA_HIT);
        } finally {
            RollRuntime.setRoller(new DiceRoller(new Random()));
            RollRuntime.setRules(before);
            cleanup(husk, pig);
        }
        helper.succeed();
    }

    public static void postAttackListenerCanZeroOutDamage(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        RollService.suppress(husk);
        RollService.suppress(pig);
        CritfallEvents.onPostAttackRoll(e -> e.finalDamage(0));
        try {
            withRolls(
                    helper,
                    () -> {
                        // Hits (13+3 vs 10) and rolls damage (4), but the listener zeroes it -> no health lost.
                        AttackContext ctx = AttackContext.melee(
                                helper.getLevel().damageSources().mobAttack(husk), husk.getMainHandItem());
                        RollService.performAttack(husk, pig, ctx);
                        expectHealth(helper, pig, pig.getMaxHealth());
                    },
                    13,
                    4);
        } finally {
            CritfallEvents.clearListeners();
            cleanup(husk, pig);
        }
        helper.succeed();
    }

    public static void drivenAttackMatchesAutoPipelineOnArmoredTarget(GameTestHelper helper) {
        Husk attacker = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Husk autoTarget = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 3, 3);
        Husk apiTarget = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 3, 1);
        autoTarget.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
        apiTarget.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
        float autoBefore = autoTarget.getHealth();
        float apiBefore = apiTarget.getHealth();
        CombatScenarios.withRolls(
                helper,
                CombatScenarios.BYPASS_ARMOR,
                () -> {
                    // Automatic pipeline: nat 20 -> crit for exactly 5 (1d4+1 maxed), armor bypassed.
                    autoTarget.hurt(helper.getLevel().damageSources().mobAttack(attacker), VANILLA_HIT);
                },
                20);
        RollService.suppress(attacker);
        RollService.suppress(apiTarget);
        CombatScenarios.withRolls(
                helper,
                CombatScenarios.BYPASS_ARMOR,
                () -> {
                    // API path, same nat 20: the hurt must not double-dip vanilla armor on top of AC.
                    AttackContext ctx = AttackContext.melee(
                            helper.getLevel().damageSources().mobAttack(attacker), attacker.getMainHandItem());
                    AttackResult result = RollService.performAttack(attacker, apiTarget, ctx);
                    if (result.outcome() != AttackOutcome.CRIT) {
                        helper.fail("expected CRIT, got " + result.outcome());
                    }
                },
                20);
        float autoLost = autoBefore - autoTarget.getHealth();
        float apiLost = apiBefore - apiTarget.getHealth();
        if (Math.abs(autoLost - apiLost) > 0.001F) {
            helper.fail("API attack lost " + apiLost + " but automatic attack lost " + autoLost
                    + " — armor double-dip on the API path");
        }
        if (Math.abs(apiLost - 5.0F) > 0.001F) {
            helper.fail("armored target must take the full rolled 5, but lost " + apiLost);
        }
        cleanup(attacker, apiTarget);
        helper.succeed();
    }

    public static void drivenAttackKeepsArmorReductionWhenBypassFlagOff(GameTestHelper helper) {
        Husk attacker = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Husk armored = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 3, 3);
        armored.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
        float before = armored.getHealth();
        Rules base = Rules.DEFAULTS;
        Rules rules = new Rules(
                base.attackRolls(),
                base.damageDice(),
                base.crits(),
                base.fumbles(),
                base.spells(),
                base.fallbacks(),
                base.feedback(),
                new Rules.Balance(1.0, false));
        RollService.suppress(attacker);
        RollService.suppress(armored);
        try {
            CombatScenarios.withRolls(
                    helper,
                    rules,
                    () -> {
                        AttackContext ctx = AttackContext.melee(
                                helper.getLevel().damageSources().mobAttack(attacker), attacker.getMainHandItem());
                        RollService.performAttack(attacker, armored, ctx);
                        float lost = before - armored.getHealth();
                        if (lost <= 0.0F || lost >= 5.0F) {
                            helper.fail("with the bypass flag off, vanilla armor must reduce the 5-damage crit, but "
                                    + lost + " was lost");
                        }
                    },
                    20);
        } finally {
            cleanup(attacker, armored);
        }
        helper.succeed();
    }

    public static void combatInteractionFiresOnNormalHit(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        List<CombatInteractionEvent> seen = new ArrayList<>();
        CritfallEvents.onCombatInteraction(seen::add);
        try {
            withRolls(
                    helper,
                    () -> {
                        // 13 + 3 = 16 vs AC 10 -> hit for 5.
                        pig.hurt(helper.getLevel().damageSources().mobAttack(husk), VANILLA_HIT);
                        expectHealth(helper, pig, pig.getMaxHealth() - 5.0F);
                        expectInteraction(helper, seen, husk, pig, AttackDelivery.MELEE);
                    },
                    13,
                    4);
        } finally {
            CritfallEvents.clearListeners();
            cleanup(husk, pig);
        }
        helper.succeed();
    }

    public static void combatInteractionFiresWhenRollCancelsDamage(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        List<CombatInteractionEvent> seen = new ArrayList<>();
        CritfallEvents.onCombatInteraction(seen::add);
        try {
            withRolls(
                    helper,
                    () -> {
                        // 5 + 3 = 8 vs AC 10 -> miss; the damage is cancelled.
                        pig.hurt(helper.getLevel().damageSources().mobAttack(husk), VANILLA_HIT);
                        expectHealth(helper, pig, pig.getMaxHealth());
                        expectInteraction(helper, seen, husk, pig, AttackDelivery.MELEE);
                    },
                    5);
        } finally {
            CritfallEvents.clearListeners();
            cleanup(husk, pig);
        }
        helper.succeed();
    }

    public static void combatInteractionFiresBeforeListenerCancel(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        List<CombatInteractionEvent> seen = new ArrayList<>();
        boolean[] firedBeforePreAttack = {false};
        CritfallEvents.onCombatInteraction(seen::add);
        CritfallEvents.onPreAttackRoll(e -> {
            firedBeforePreAttack[0] = !seen.isEmpty();
            e.cancel();
        });
        try {
            // No faces scripted: a pre-cancel draws no die.
            withRolls(helper, () -> {
                pig.hurt(helper.getLevel().damageSources().mobAttack(husk), VANILLA_HIT);
                expectHealth(helper, pig, pig.getMaxHealth());
                expectInteraction(helper, seen, husk, pig, AttackDelivery.MELEE);
                if (!firedBeforePreAttack[0]) {
                    helper.fail("the interaction event must fire before PreAttackRollEvent");
                }
            });
        } finally {
            CritfallEvents.clearListeners();
            cleanup(husk, pig);
        }
        helper.succeed();
    }

    public static void combatInteractionFiresForSuppressedParticipants(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        RollService.suppress(husk);
        RollService.suppress(pig);
        List<CombatInteractionEvent> seen = new ArrayList<>();
        CritfallEvents.onCombatInteraction(seen::add);
        try {
            // No faces scripted: the auto pipeline stands down, vanilla applies.
            withRolls(helper, () -> {
                pig.hurt(helper.getLevel().damageSources().mobAttack(husk), VANILLA_HIT);
                expectHealth(helper, pig, pig.getMaxHealth() - VANILLA_HIT);
                expectInteraction(helper, seen, husk, pig, AttackDelivery.MELEE);
            });
        } finally {
            CritfallEvents.clearListeners();
            cleanup(husk, pig);
        }
        helper.succeed();
    }

    public static void drivenAttacksBypassInvulnerabilityFrames(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        RollService.suppress(husk);
        RollService.suppress(pig);
        withRolls(
                helper,
                () -> {
                    // Two driven attacks in the same tick, each 13 + 3 = 16 vs AC 10 -> hit, die 2
                    // -> 3 damage. The second lands inside the target's hurt cooldown and must not
                    // be swallowed by it.
                    AttackContext ctx = AttackContext.melee(
                            helper.getLevel().damageSources().mobAttack(husk), husk.getMainHandItem());
                    AttackResult first = RollService.performAttack(husk, pig, ctx);
                    AttackResult second = RollService.performAttack(husk, pig, ctx);
                    if (first.outcome() != AttackOutcome.HIT || second.outcome() != AttackOutcome.HIT) {
                        helper.fail("expected two HITs, got " + first.outcome() + " and " + second.outcome());
                    }
                    expectHealth(helper, pig, pig.getMaxHealth() - 6.0F);
                },
                13,
                2,
                13,
                2);
        cleanup(husk, pig);
        helper.succeed();
    }

    public static void vanillaDamageStillRespectsInvulnerabilityFrames(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        RollService.suppress(husk);
        RollService.suppress(pig);
        // No faces scripted: suppressed participants take vanilla damage, no rolls.
        withRolls(helper, () -> {
            pig.hurt(helper.getLevel().damageSources().mobAttack(husk), VANILLA_HIT);
            boolean second = pig.hurt(helper.getLevel().damageSources().mobAttack(husk), VANILLA_HIT);
            if (second) {
                helper.fail("a second vanilla hit inside the hurt cooldown must be swallowed");
            }
            expectHealth(helper, pig, pig.getMaxHealth() - VANILLA_HIT);
        });
        cleanup(husk, pig);
        helper.succeed();
    }

    /** Installs a loader damage-event listener observing each hurt entity; close to deactivate. */
    @FunctionalInterface
    public interface DamageObserverInstaller {
        AutoCloseable install(Consumer<LivingEntity> observer);
    }

    public static void listenerDetectsDrivenDamage(GameTestHelper helper, DamageObserverInstaller installer) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        RollService.suppress(husk);
        RollService.suppress(pig);
        List<Boolean> driven = new ArrayList<>();
        AutoCloseable observer = installer.install(target -> {
            if (target == pig) {
                driven.add(RollService.isDrivenDamage(target));
            }
        });
        try {
            withRolls(
                    helper,
                    () -> {
                        // Vanilla hit first (suppressed -> no roll), then a driven attack:
                        // 13 + 3 = 16 vs AC 10 -> hit, die 4 -> 5 damage.
                        pig.hurt(helper.getLevel().damageSources().mobAttack(husk), VANILLA_HIT);
                        AttackContext ctx = AttackContext.melee(
                                helper.getLevel().damageSources().mobAttack(husk), husk.getMainHandItem());
                        RollService.performAttack(husk, pig, ctx);
                    },
                    13,
                    4);
        } finally {
            close(observer);
            cleanup(husk, pig);
        }
        if (RollService.isDrivenDamage(pig)) {
            helper.fail("isDrivenDamage must be false outside a driven hurt");
        }
        if (!List.of(false, true).equals(driven)) {
            helper.fail("expected the listener to see [non-driven, driven] but saw " + driven);
        }
        helper.succeed();
    }

    /**
     * The AC breakdown adds up to the AC attacks roll against: a player with full iron's 15 armor and 2 toughness
     * is 10 + 3 + 0 = 13; a husk's profile sets 9, with no armor parts.
     */
    public static void armorClassBreakdownMatchesTheEffectiveArmorClass(GameTestHelper helper) {
        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        player.getAttribute(Attributes.ARMOR).setBaseValue(15.0);
        player.getAttribute(Attributes.ARMOR_TOUGHNESS).setBaseValue(2.0);
        ArmorClassBreakdown armored = RollService.armorClassBreakdown(player);
        if (!armored.equals(new ArmorClassBreakdown(10, 3, 0, 13, true))) {
            helper.fail("expected 10 + 3 + 0 = 13, derived, was " + armored);
        }
        if (armored.total() != RollService.effectiveEntity(player).armorClass()) {
            helper.fail("the breakdown must add up to the effective AC "
                    + RollService.effectiveEntity(player).armorClass());
        }
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        ArmorClassBreakdown profiled = RollService.armorClassBreakdown(husk);
        if (!profiled.equals(new ArmorClassBreakdown(9, 0, 0, 9, false))) {
            helper.fail("expected the husk profile's AC 9, was " + profiled);
        }
        helper.succeed();
    }

    /**
     * The per-slot breakdown leaves that slot's item out: diamond helmet (3 armor, 2 toughness) and chestplate (8, 2)
     * are 10 + 2 + 1 = 13, 10 without the chestplate, 12 without the helmet, and 13 for the empty boots slot. The
     * player keeps its armor; a profile AC ignores equipment.
     */
    public static void armorClassBreakdownLeavesOutOneSlot(GameTestHelper helper) {
        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        equip(player, EquipmentSlot.HEAD, new ItemStack(Items.DIAMOND_HELMET));
        equip(player, EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
        ArmorClassBreakdown worn = RollService.armorClassBreakdown(player);
        if (!worn.equals(new ArmorClassBreakdown(10, 2, 1, 13, true))) {
            helper.fail("expected 10 + 2 + 1 = 13 with both pieces, was " + worn);
        }
        ArmorClassBreakdown noChest = RollService.armorClassBreakdown(player, EquipmentSlot.CHEST);
        if (!noChest.equals(new ArmorClassBreakdown(10, 0, 0, 10, true))) {
            helper.fail("expected 10 without the chestplate, was " + noChest);
        }
        ArmorClassBreakdown noHead = RollService.armorClassBreakdown(player, EquipmentSlot.HEAD);
        if (!noHead.equals(new ArmorClassBreakdown(10, 2, 0, 12, true))) {
            helper.fail("expected 10 + 2 + 0 = 12 without the helmet, was " + noHead);
        }
        ArmorClassBreakdown noFeet = RollService.armorClassBreakdown(player, EquipmentSlot.FEET);
        if (!noFeet.equals(worn)) {
            helper.fail("an empty slot must not change the breakdown, was " + noFeet);
        }
        if (player.getAttributeValue(Attributes.ARMOR) != 11.0
                || player.getAttributeValue(Attributes.ARMOR_TOUGHNESS) != 4.0
                || !RollService.armorClassBreakdown(player).equals(worn)
                || !player.getItemBySlot(EquipmentSlot.CHEST).is(Items.DIAMOND_CHESTPLATE)) {
            helper.fail("the per-slot breakdown must not change the player");
        }
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        equip(husk, EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
        ArmorClassBreakdown profiled = RollService.armorClassBreakdown(husk, EquipmentSlot.CHEST);
        if (!profiled.equals(new ArmorClassBreakdown(9, 0, 0, 9, false))) {
            helper.fail("expected the husk profile's AC 9 either way, was " + profiled);
        }
        helper.succeed();
    }

    // Wears the item now instead of on the entity's next tick, applying its modifiers as vanilla would.
    private static void equip(LivingEntity entity, EquipmentSlot slot, ItemStack stack) {
        entity.setItemSlot(slot, stack);
        stack.forEachModifier(
                slot, (attribute, modifier) -> entity.getAttribute(attribute).addOrUpdateTransientModifier(modifier));
    }

    public static void contestResolvesWinnerAndTotals(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        withRolls(
                helper,
                () -> {
                    // 15+2=17 beats 10+0=10.
                    ContestResult result = RollService.contest(husk, pig, ContestContext.of(2, 0));
                    if (result.winner() != ContestSide.INITIATOR) {
                        helper.fail("expected INITIATOR to win, got " + result.winner());
                    }
                    if (result.initiatorTotal() != 17 || result.opponentTotal() != 10) {
                        helper.fail("unexpected totals: " + result.initiatorTotal() + " vs " + result.opponentTotal());
                    }
                },
                15,
                10);
        cleanup(husk, pig);
        helper.succeed();
    }

    public static void contestTieGoesToOpponent(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        withRolls(
                helper,
                () -> {
                    // Both total 10 -> tie goes to the opponent.
                    ContestResult result = RollService.contest(husk, pig, ContestContext.of(0, 2));
                    if (result.winner() != ContestSide.OPPONENT || result.initiatorWins()) {
                        helper.fail("a tie must go to the opponent, got " + result.winner());
                    }
                },
                10,
                8);
        cleanup(husk, pig);
        helper.succeed();
    }

    public static void contestAppliesRollModePerSide(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        withRolls(
                helper,
                () -> {
                    // Advantage keeps 18 (of 3/18); disadvantage keeps 4 (of 12/4).
                    ContestContext ctx = ContestContext.of(0, 0)
                            .withInitiatorMode(RollMode.ADVANTAGE)
                            .withOpponentMode(RollMode.DISADVANTAGE);
                    ContestResult result = RollService.contest(husk, pig, ctx);
                    if (result.initiatorNatural() != 18 || result.opponentNatural() != 4) {
                        helper.fail("per-side roll mode not applied: kept " + result.initiatorNatural() + " and "
                                + result.opponentNatural());
                    }
                    if (result.winner() != ContestSide.INITIATOR) {
                        helper.fail("expected INITIATOR to win, got " + result.winner());
                    }
                },
                3,
                18,
                12,
                4);
        cleanup(husk, pig);
        helper.succeed();
    }

    public static void drivenAdvantageResultReportsBothDice(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        RollService.suppress(husk);
        RollService.suppress(pig);
        withRolls(
                helper,
                () -> {
                    // Advantage keeps 18 (of 7/18); 18 + 3 = 21 vs AC 10 -> hit, 1d4+1 rolls 4 -> 5.
                    AttackContext ctx = AttackContext.melee(
                                    helper.getLevel().damageSources().mobAttack(husk), husk.getMainHandItem())
                            .withMode(RollMode.ADVANTAGE);
                    AttackResult result = RollService.performAttack(husk, pig, ctx);
                    expectRollDetail(helper, result.roll(), RollMode.ADVANTAGE, 18, 7);
                    if (result.natural() != 18) {
                        helper.fail("the kept face must be the result's natural, got " + result.natural());
                    }
                },
                7,
                18,
                4);
        cleanup(husk, pig);
        helper.succeed();
    }

    public static void drivenDisadvantageResultReportsBothDice(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        RollService.suppress(husk);
        RollService.suppress(pig);
        withRolls(
                helper,
                () -> {
                    // Disadvantage keeps 3 (of 19/3); 3 + 3 = 6 vs AC 10 -> miss, no damage dice drawn.
                    AttackContext ctx = AttackContext.melee(
                                    helper.getLevel().damageSources().mobAttack(husk), husk.getMainHandItem())
                            .withMode(RollMode.DISADVANTAGE);
                    AttackResult result = RollService.performAttack(husk, pig, ctx);
                    expectRollDetail(helper, result.roll(), RollMode.DISADVANTAGE, 3, 19);
                    if (result.outcome() != AttackOutcome.MISS) {
                        helper.fail("expected MISS, got " + result.outcome());
                    }
                },
                19,
                3);
        cleanup(husk, pig);
        helper.succeed();
    }

    public static void rollDetailAndAcSplitReachTheFeedbackPayload(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        RollService.suppress(husk);
        RollService.suppress(pig);
        CapturingFeedbackSink sink = new CapturingFeedbackSink();
        FeedbackSink previous = FeedbackSink.get();
        FeedbackSink.set(sink);
        try {
            withRolls(
                    helper,
                    () -> {
                        // Advantage keeps 18; 18 + 3 = 21 vs AC 10 (+4) = 14 -> hit, 1d4+1 rolls 4 -> 5.
                        AttackContext ctx = AttackContext.melee(
                                        helper.getLevel().damageSources().mobAttack(husk), husk.getMainHandItem())
                                .withMode(RollMode.ADVANTAGE)
                                .withDefenderAcBonus(4);
                        RollService.performAttack(husk, pig, ctx);
                        RollFeedbackPayload payload = sink.lastRoll();
                        if (payload == null) {
                            helper.fail("the driven attack dispatched no feedback payload");
                            return;
                        }
                        expectRollDetail(helper, payload.roll(), RollMode.ADVANTAGE, 18, 7);
                        if (payload.defenderAcBonus() != 4 || payload.armorClass() != 14) {
                            helper.fail("expected AC 10 (+4) = 14 on the payload, got " + payload.baseArmorClass()
                                    + " (+" + payload.defenderAcBonus() + ") = " + payload.armorClass());
                        }
                        String readout = CombatText.actionBar(payload).getString();
                        if (!readout.contains("7/18") || !readout.contains("vs AC 14 (10+4)")) {
                            helper.fail("the readout must show both dice and the AC split, was: " + readout);
                        }
                    },
                    7,
                    18,
                    4);
        } finally {
            FeedbackSink.set(previous);
        }
        cleanup(husk, pig);
        helper.succeed();
    }

    /** A driven spell attack names the spell in its readout, not the hand that cast it. */
    public static void drivenAttackReadoutNamesItsLabel(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        RollService.suppress(husk);
        RollService.suppress(pig);
        CapturingFeedbackSink sink = new CapturingFeedbackSink();
        FeedbackSink previous = FeedbackSink.get();
        FeedbackSink.set(sink);
        try {
            withRolls(
                    helper,
                    () -> {
                        // 13 + 5 = 18 vs AC 10 hits; 1d10 rolls 6.
                        AttackContext fireBolt = AttackContext.spell(
                                        helper.getLevel().damageSources().indirectMagic(husk, husk),
                                        husk.getMainHandItem())
                                .withAttackBonus(5)
                                .withDamageDice(DiceExpression.parse("1d10"))
                                .withLabel("Fire Bolt");
                        RollService.performAttack(husk, pig, fireBolt);
                        expectHealth(helper, pig, pig.getMaxHealth() - 6.0F);
                        RollFeedbackPayload payload = sink.lastRoll();
                        String readout = payload == null
                                ? null
                                : CombatText.actionBar(payload).getString();
                        if (!"Fire Bolt: d20 13+5=18 vs AC 10 — HIT 1d10 = 6".equals(readout)) {
                            helper.fail("the readout must name the spell, was: " + readout);
                        }
                    },
                    13,
                    6);
        } finally {
            FeedbackSink.set(previous);
        }
        cleanup(husk, pig);
        helper.succeed();
    }

    public static void plainDrivenAttackPayloadCarriesNoRollDetail(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        RollService.suppress(husk);
        RollService.suppress(pig);
        CapturingFeedbackSink sink = new CapturingFeedbackSink();
        FeedbackSink previous = FeedbackSink.get();
        FeedbackSink.set(sink);
        try {
            withRolls(
                    helper,
                    () -> {
                        AttackContext ctx = AttackContext.melee(
                                helper.getLevel().damageSources().mobAttack(husk), husk.getMainHandItem());
                        RollService.performAttack(husk, pig, ctx);
                        RollFeedbackPayload payload = sink.lastRoll();
                        if (payload == null) {
                            helper.fail("the driven attack dispatched no feedback payload");
                            return;
                        }
                        if (payload.rollMode() != RollMode.NORMAL
                                || payload.droppedNatural().isPresent()
                                || payload.defenderAcBonus() != 0) {
                            helper.fail("a plain attack must report a normal one-die roll and no AC modifier, was "
                                    + payload.roll() + " / " + payload.defenderAcBonus());
                        }
                        String readout = CombatText.actionBar(payload).getString();
                        if (readout.contains("(")) {
                            helper.fail("no modifier, no AC split, was: " + readout);
                        }
                    },
                    13,
                    4);
        } finally {
            FeedbackSink.set(previous);
        }
        cleanup(husk, pig);
        helper.succeed();
    }

    public static void savingThrowWithAdvantageReportsBothDice(GameTestHelper helper) {
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        withRolls(
                helper,
                () -> {
                    SaveResult save = RollService.savingThrow(pig, 2, 13, RollMode.ADVANTAGE);
                    expectRollDetail(helper, save.roll(), RollMode.ADVANTAGE, 17, 6);
                    if (!save.saved() || save.saveTotal() != 19) {
                        helper.fail("expected 17 + 2 = 19 vs DC 13 to save, got " + save.saveTotal());
                    }
                },
                6,
                17);
        helper.succeed();
    }

    public static void contestCarriesPerSideRollDetail(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        withRolls(
                helper,
                () -> {
                    ContestContext ctx = ContestContext.of(0, 0)
                            .withInitiatorMode(RollMode.ADVANTAGE)
                            .withOpponentMode(RollMode.DISADVANTAGE);
                    ContestResult result = RollService.contest(husk, pig, ctx);
                    expectRollDetail(helper, result.initiatorRoll(), RollMode.ADVANTAGE, 18, 3);
                    expectRollDetail(helper, result.opponentRoll(), RollMode.DISADVANTAGE, 4, 12);
                },
                3,
                18,
                12,
                4);
        cleanup(husk, pig);
        helper.succeed();
    }

    /**
     * Drives one husk-on-pig attack (husk +3, 1d4+1; pig AC 10) with {@code listener} on {@link
     * PreAttackRollEvent}, and returns the result and the readout.
     */
    private static AttackResult attackWithListener(
            GameTestHelper helper, Consumer<PreAttackRollEvent> listener, String[] readout, int... faces) {
        Struck struck = strike(helper, listener, faces);
        readout[0] = struck.readout();
        return struck.result();
    }

    /** An attack {@link #strike} drove: its result, the pig's lost health, its readout and the last damage line. */
    private record Struck(AttackResult result, float lost, String readout, DamageFeedbackPayload damage) {}

    private static Struck strike(GameTestHelper helper, Consumer<PreAttackRollEvent> listener, int... faces) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        RollService.suppress(husk);
        RollService.suppress(pig);
        CapturingFeedbackSink sink = new CapturingFeedbackSink();
        FeedbackSink previous = FeedbackSink.get();
        FeedbackSink.set(sink);
        CritfallEvents.onPreAttackRoll(listener);
        Struck[] struck = new Struck[1];
        try {
            withRolls(
                    helper,
                    () -> {
                        AttackContext ctx = AttackContext.melee(
                                helper.getLevel().damageSources().mobAttack(husk), husk.getMainHandItem());
                        AttackResult result = RollService.performAttack(husk, pig, ctx);
                        RollFeedbackPayload payload = sink.lastRoll();
                        struck[0] = new Struck(
                                result,
                                pig.getMaxHealth() - pig.getHealth(),
                                payload == null
                                        ? ""
                                        : CombatText.actionBar(payload).getString(),
                                sink.lastDamage());
                    },
                    faces);
        } finally {
            CritfallEvents.clearListeners();
            FeedbackSink.set(previous);
            cleanup(husk, pig);
        }
        return struck[0];
    }

    /** A listener swaps the damage dice: the hit rolls them and the readout shows them. */
    public static void listenerReplacesTheDamageDice(GameTestHelper helper) {
        // 13 + 3 hits AC 10; 1d8+2 rolls 6 -> 8.
        Struck struck = strike(helper, event -> event.damageDice(DiceExpression.parse("1d8+2")), 13, 6);
        if (struck.result().damage() != 8 || Math.abs(struck.lost() - 8.0F) > 0.001F) {
            helper.fail("the hit must roll the new 1d8+2 for 8, got " + struck.result() + ", lost " + struck.lost());
        }
        if (!struck.readout().contains("1d8+2")) {
            helper.fail("the readout must show the new dice, was \"" + struck.readout() + "\"");
        }
        helper.succeed();
    }

    /** Damage a listener adds lands after the hit, as its own type, with its own readout line. */
    public static void addedDamageLandsAfterAHit(GameTestHelper helper) {
        // 13 + 3 hits; 1d4+1 rolls 4 -> 5, then the added 1d4 rolls 2.
        Struck struck = strike(
                helper, event -> event.addDamage("Smite", DiceExpression.parse("1d4"), DamageTypes.MAGIC), 13, 4, 2);
        if (Math.abs(struck.lost() - 7.0F) > 0.001F) {
            helper.fail("the pig must lose the hit's 5 and the added 2, lost " + struck.lost());
        }
        DamageFeedbackPayload line = struck.damage();
        if (line == null
                || !line.label().equals("Smite")
                || !line.diceNotation().equals("1d4")
                || line.dealt() != 2) {
            helper.fail("the added damage must show its own line, Smite: 1d4 = 2, got " + line);
        }
        helper.succeed();
    }

    /** On a crit the added damage follows the crit rule, as the hit's own dice do. */
    public static void addedDamageFollowsTheCritRule(GameTestHelper helper) {
        // A natural 20 under max_dice draws no damage dice: the hit's 1d4+1 is 5, the added 1d4 is 4.
        Struck struck =
                strike(helper, event -> event.addDamage("Smite", DiceExpression.parse("1d4"), DamageTypes.MAGIC), 20);
        if (struck.result().outcome() != AttackOutcome.CRIT || Math.abs(struck.lost() - 9.0F) > 0.001F) {
            helper.fail("a crit must max the added die too, got " + struck.result() + ", lost " + struck.lost());
        }
        helper.succeed();
    }

    /** A miss rolls none of the added damage and deals none. */
    public static void addedDamageSkipsAMiss(GameTestHelper helper) {
        Struck struck =
                strike(helper, event -> event.addDamage("Smite", DiceExpression.parse("1d4"), DamageTypes.MAGIC), 2);
        if (struck.result().isHit() || struck.lost() != 0.0F || struck.damage() != null) {
            helper.fail("a miss must add nothing, got " + struck.result() + ", lost " + struck.lost());
        }
        helper.succeed();
    }

    /** A listener makes a plain hit a crit, and the crit rule rolls its damage; a miss stays a miss. */
    public static void critOnHitMakesAHitACrit(GameTestHelper helper) {
        // 13 + 3 hits AC 10; under max_dice the crit draws no damage dice: 1d4+1 is 5.
        Struck hit = strike(helper, PreAttackRollEvent::critOnHit, 13);
        if (hit.result().outcome() != AttackOutcome.CRIT || hit.result().damage() != 5) {
            helper.fail("the hit must be a crit for 5, got " + hit.result());
        }
        Struck miss = strike(helper, PreAttackRollEvent::critOnHit, 2);
        if (miss.result().isHit()) {
            helper.fail("a miss must stay a miss, got " + miss.result());
        }
        helper.succeed();
    }

    /** A vanilla swing through the automatic pipeline lands the added damage after its hit. */
    public static void addedDamageLandsOnTheAutomaticPath(GameTestHelper helper) {
        Husk husk = CombatScenarios.spawnCalm(helper, EntityType.HUSK, 1, 1);
        Pig pig = CombatScenarios.spawnCalm(helper, EntityType.PIG, 3, 3);
        CritfallEvents.onPreAttackRoll(
                event -> event.addDamage("Smite", DiceExpression.parse("1d4"), DamageTypes.MAGIC));
        try {
            // 13 + 3 hits; 1d4+1 rolls 4 -> 5, then the added 1d4 rolls 2.
            withRolls(helper, () -> pig.hurt(helper.getLevel().damageSources().mobAttack(husk), VANILLA_HIT), 13, 4, 2);
        } finally {
            CritfallEvents.clearListeners();
        }
        expectHealth(helper, pig, pig.getMaxHealth() - 7.0F);
        helper.succeed();
    }

    /** One add-on grants advantage and another imposes disadvantage: 5e cancels them to one die. */
    public static void attackAdvantageAndDisadvantageCancel(GameTestHelper helper) {
        String[] readout = new String[1];
        // One die: 12 + 3 = 15 hits; 1d4+1 rolls 4 -> 5.
        AttackResult result = attackWithListener(
                helper,
                event -> {
                    event.grantAdvantage();
                    event.imposeDisadvantage();
                },
                readout,
                12,
                4);
        if (result.roll().mode() != RollMode.NORMAL || result.roll().hasTwoDice() || result.natural() != 12) {
            helper.fail("advantage and disadvantage must cancel to one die, got " + result);
        }
        helper.succeed();
    }

    /** Two sources of advantage are still advantage: two dice, the higher kept. */
    public static void attackTwoAdvantagesAreStillAdvantage(GameTestHelper helper) {
        String[] readout = new String[1];
        // Advantage keeps 18 of 7/18; 21 hits, 1d4+1 rolls 4 -> 5.
        AttackResult result = attackWithListener(
                helper,
                event -> {
                    event.grantAdvantage();
                    event.grantAdvantage();
                },
                readout,
                7,
                18,
                4);
        expectRollDetail(helper, result.roll(), RollMode.ADVANTAGE, 18, 7);
        helper.succeed();
    }

    /** Replacing the mode, as before 0.2.14, still decides the roll. */
    public static void attackModeReplacementStillWorks(GameTestHelper helper) {
        String[] readout = new String[1];
        // Disadvantage keeps 3 of 19/3; 6 misses AC 10.
        AttackResult result = attackWithListener(helper, event -> event.mode(RollMode.DISADVANTAGE), readout, 19, 3);
        expectRollDetail(helper, result.roll(), RollMode.DISADVANTAGE, 3, 19);
        if (result.isHit()) {
            helper.fail("the replaced disadvantage must keep 3 and miss, got " + result);
        }
        helper.succeed();
    }

    /** A listener's bonus raises the attack total, and the readout's modifier shows it. */
    public static void attackBonusShowsInTheReadout(GameTestHelper helper) {
        String[] readout = new String[1];
        // 5 + 3 = 8 would miss AC 10; with +4 it is 12 and hits. 1d4+1 rolls 4 -> 5.
        AttackResult result = attackWithListener(helper, event -> event.addBonus(4), readout, 5, 4);
        if (!result.isHit() || result.attackTotal() != 12) {
            helper.fail("the +4 must make the total 12 and hit, got " + result);
        }
        if (!readout[0].contains("d20 5+7=12 vs AC 10")) {
            helper.fail("the readout must show the +4 in the modifier, was \"" + readout[0] + "\"");
        }
        helper.succeed();
    }

    /** The halfling's Luck on an attack: the natural 1 rolls again and the new roll stands. */
    public static void attackRerollOnesRerollsANaturalOne(GameTestHelper helper) {
        String[] readout = new String[1];
        // The 1 rerolls to 15: 18 hits, 1d4+1 rolls 4 -> 5. No fumble confirmation is rolled.
        AttackResult result = attackWithListener(helper, PreAttackRollEvent::rerollOnes, readout, 1, 15, 4);
        if (!result.isHit() || result.natural() != 15) {
            helper.fail("the natural 1 must reroll to 15 and hit, got " + result);
        }
        if (!readout[0].contains("d20 15+3=18")) {
            helper.fail("the readout must show the rerolled 15, was \"" + readout[0] + "\"");
        }
        helper.succeed();
    }

    private static void expectRollDetail(
            GameTestHelper helper, RollDetail detail, RollMode mode, int kept, int dropped) {
        if (detail.mode() != mode || detail.kept() != kept || detail.dropped().orElse(-1) != dropped) {
            helper.fail("expected " + mode + " keeping " + kept + " over " + dropped + ", got " + detail);
        }
    }

    private static void close(AutoCloseable closeable) {
        try {
            closeable.close();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void expectInteraction(
            GameTestHelper helper,
            List<CombatInteractionEvent> seen,
            LivingEntity attacker,
            LivingEntity target,
            AttackDelivery delivery) {
        if (seen.size() != 1) {
            helper.fail("expected exactly one combat interaction event, got " + seen.size());
        }
        CombatInteractionEvent event = seen.get(0);
        if (event.attacker() != attacker || event.target() != target) {
            helper.fail("the interaction event carried the wrong participants");
        }
        if (event.delivery() != delivery) {
            helper.fail("expected delivery " + delivery + " but was " + event.delivery());
        }
        if (event.source() == null) {
            helper.fail("the interaction event must carry the damage source");
        }
    }

    private static void withRolls(GameTestHelper helper, Runnable action, int... faces) {
        ScriptedRandom scripted = ScriptedRandom.ofDieFaces(faces);
        Rules before = RollRuntime.rules();
        RollRuntime.setRoller(new DiceRoller(scripted));
        RollRuntime.setRules(Rules.DEFAULTS);
        FumbleCooldowns.clear();
        try {
            action.run();
            if (!scripted.isExhausted()) {
                helper.fail("more or fewer dice were rolled than scripted (a double roll would exhaust early)");
            }
        } finally {
            RollRuntime.setRoller(new DiceRoller(new Random()));
            RollRuntime.setRules(before);
            FumbleCooldowns.clear();
        }
    }

    private static void cleanup(LivingEntity a, LivingEntity b) {
        RollService.release(a);
        RollService.release(b);
    }

    private static void expectHealth(GameTestHelper helper, LivingEntity entity, float expected) {
        if (Math.abs(entity.getHealth() - expected) > 0.001F) {
            helper.fail("expected health " + expected + " but was " + entity.getHealth(), entity);
        }
    }
}
