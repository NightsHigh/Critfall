package studio.modroll.critfall.combat;

import java.util.List;
import java.util.Optional;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import studio.modroll.critfall.RollRuntime;
import studio.modroll.critfall.api.HazardAttack;
import studio.modroll.critfall.api.HazardSave;
import studio.modroll.critfall.api.combat.AttackOutcome;
import studio.modroll.critfall.api.combat.AttackResult;
import studio.modroll.critfall.api.combat.DamageResult;
import studio.modroll.critfall.api.combat.ExtraDamage;
import studio.modroll.critfall.api.combat.HazardSaveResult;
import studio.modroll.critfall.api.combat.SaveResult;
import studio.modroll.critfall.api.combat.SuccessDamage;
import studio.modroll.critfall.api.dice.DiceExpression;
import studio.modroll.critfall.api.dice.DiceRoller;
import studio.modroll.critfall.api.dice.RollResult;
import studio.modroll.critfall.api.event.CritfallEvents;
import studio.modroll.critfall.api.event.HazardRollEvent;
import studio.modroll.critfall.api.feedback.CheckFeedbackPayload;
import studio.modroll.critfall.data.ProfileLookup;
import studio.modroll.critfall.feedback.DamageFeedbackPayload;
import studio.modroll.critfall.feedback.FeedbackSink;

/**
 * Damage with no living attacker ({@link HazardSave}, {@link HazardAttack}), behind {@link
 * studio.modroll.critfall.api.RollService#performHazardSave} and {@code performHazardAttack}. The rolls use
 * the combat roller; the damage is applied like a driven attack ({@link
 * DamageInterception#applyRolledDamage}) after the target's resistances and the global multiplier, and the
 * readout goes to the target. Each fires {@link HazardRollEvent} before its d20, but no attack events or
 * outcome tables: there is no attacker.
 */
public final class Hazards {

    private Hazards() {}

    /** A save rolled by {@link #rollSave}: its result, and the damage dice when it takes damage. */
    public record RolledSave(SaveResult save, Optional<RollResult> damage) {}

    /**
     * The target saves (provider modifier, else {@code ownSaveBonus}, plus listeners' bonuses); a fail rolls the dice,
     * a success too when it takes half. A hazard with no damage rolls none.
     */
    public static RolledSave rollSave(LivingEntity target, HazardSave hazard, int ownSaveBonus) {
        Rules rules = RollRuntime.rules();
        DiceRoller roller = RollRuntime.roller();
        int saveBonus = Modifiers.saveBonus(rules, target, hazard.saveKey(), ownSaveBonus);
        HazardRollEvent event = CritfallEvents.fireHazardRoll(new HazardRollEvent(target, hazard));
        SaveResult save = event.failsSave()
                ? SaveResult.automaticFailure(hazard.dc())
                : CombatEngine.resolveSave(
                        roller, saveBonus + event.bonus(), hazard.dc(), event.mode(), event.rerollsOnes());
        boolean takesDamage = !save.saved() || hazard.onSuccess() == SuccessDamage.HALF;
        Optional<RollResult> damage = takesDamage && hazard.dealsDamage()
                ? Optional.of(hazard.rolledDamage().orElseGet(() -> roller.roll(hazard.damage())))
                : Optional.empty();
        return new RolledSave(save, damage);
    }

    /** Applies a rolled save's damage, a success's halved, and shows the readout. */
    public static HazardSaveResult landSave(LivingEntity target, HazardSave hazard, RolledSave rolled) {
        Rules rules = RollRuntime.rules();
        DamageSource source =
                source(target, hazard.damageType(), hazard.source().orElse(null));
        SaveResult save = rolled.save();
        float damage = 0;
        if (rolled.damage().isPresent()) {
            // A failed save always hurts; the floor comes before resistances, so immunity still stands.
            damage = Math.max(CombatEngine.MIN_HIT_DAMAGE, rolled.damage().get().total())
                    * multiplier(rules, target, source);
            if (save.saved()) {
                damage = (float) Math.floor(damage / 2);
            }
        }
        apply(target, source, damage);
        CheckFeedbackPayload payload = new CheckFeedbackPayload(
                CheckFeedbackPayload.Kind.SAVE,
                hazard.label(),
                save.natural(),
                save.saveTotal(),
                save.dc(),
                save.saved(),
                false,
                save.roll().mode(),
                save.roll().dropped(),
                hazard.dealsDamage() ? hazard.damage().toString() : "",
                (int) damage,
                hazard.saveKey(),
                false);
        FeedbackSink.get().check(target, payload, rules.feedback().visibility());
        return new HazardSaveResult(save, (int) damage);
    }

    /**
     * Applies damage {@code attacker} rolled with no roll to hit (at least 1, then the target's resistances and the global
     * multiplier), credited to {@code attacker}, and shows the readout to {@code attacker}.
     */
    public static DamageResult landDamage(
            LivingEntity attacker,
            LivingEntity target,
            String label,
            DiceExpression dice,
            RollResult roll,
            ResourceKey<DamageType> type) {
        return new DamageResult(roll, land(attacker, target, label, dice, roll.total(), type));
    }

    /** Deals the damage listeners added to a hit, each after the other, while the target lives. */
    public static void landExtras(LivingEntity attacker, LivingEntity target, List<AttackPipeline.Extra> extras) {
        for (AttackPipeline.Extra extra : extras) {
            if (!target.isAlive()) {
                return;
            }
            ExtraDamage damage = extra.damage();
            land(attacker, target, damage.label(), damage.dice(), extra.rolled(), damage.type());
        }
    }

    private static int land(
            LivingEntity attacker,
            LivingEntity target,
            String label,
            DiceExpression dice,
            int rolled,
            ResourceKey<DamageType> type) {
        Rules rules = RollRuntime.rules();
        DamageSource source = source(target, type, attacker);
        float damage = Math.max(CombatEngine.MIN_HIT_DAMAGE, rolled) * multiplier(rules, target, source);
        float before = target.getHealth();
        apply(target, source, damage);
        DamageFeedbackPayload payload = new DamageFeedbackPayload(
                label, dice.toString(), (int) damage, Math.max(0.0F, before - target.getHealth()));
        FeedbackSink.get().damage(attacker, target, payload, rules.feedback().visibility());
        return (int) damage;
    }

    /**
     * The hazard rolls against the target's AC ({@code ownArmorClass} plus the provider's modifier and the AC
     * sources), with listeners' bonuses. A hazard with no damage hits for none.
     */
    public static AttackResult attack(LivingEntity target, HazardAttack hazard, int ownArmorClass) {
        Rules rules = RollRuntime.rules();
        DamageSource source = source(target, hazard.damageType(), null);
        int armorClass = Modifiers.armorClass(rules, target, null, ownArmorClass);
        HazardRollEvent event = CritfallEvents.fireHazardRoll(new HazardRollEvent(target, hazard));
        // A hazard has no vanilla amount to fall back on, so it rolls its dice even with damage_dice off;
        // a natural 1 just misses: a trap cannot fumble.
        CombatEngine.AttackInput input = new CombatEngine.AttackInput(
                hazard.attackBonus() + event.bonus(),
                armorClass,
                event.mode(),
                hazard.damage(),
                20,
                true,
                0,
                event.rerollsOnes());
        AttackResult rolled = CombatEngine.resolveAttack(RollRuntime.roller(), withDamageDice(rules), input);

        float damage = rolled.isHit() && hazard.dealsDamage() ? rolled.damage() * multiplier(rules, target, source) : 0;
        AttackResult result = rolled.withDamage((int) damage);
        apply(target, source, damage);
        CheckFeedbackPayload payload = new CheckFeedbackPayload(
                CheckFeedbackPayload.Kind.ATTACK,
                hazard.label(),
                result.natural(),
                result.attackTotal(),
                result.armorClass(),
                result.isHit(),
                result.outcome() == AttackOutcome.CRIT,
                result.roll().mode(),
                result.roll().dropped(),
                hazard.dealsDamage() ? hazard.damage().toString() : "",
                result.damage());
        FeedbackSink.get().check(target, payload, rules.feedback().visibility());
        return result;
    }

    /** Like a player's attack, a hazard's source is both the direct and the causing entity. */
    private static DamageSource source(LivingEntity target, ResourceKey<DamageType> type, Entity cause) {
        return new DamageSource(
                target.level()
                        .registryAccess()
                        .registryOrThrow(Registries.DAMAGE_TYPE)
                        .getHolderOrThrow(type),
                cause);
    }

    /** The target profile's resist/immune/vulnerable multiplier for the source, times the global multiplier. */
    private static float multiplier(Rules rules, LivingEntity target, DamageSource source) {
        float profile = ProfileLookup.forEntity(target)
                .map(p -> ProfileLookup.damageMultiplier(p, source))
                .orElse(1.0f);
        return profile * (float) rules.balance().globalDamageMultiplier();
    }

    private static void apply(LivingEntity target, DamageSource source, float damage) {
        if (damage > 0) {
            DamageInterception.applyRolledDamage(target, source, damage);
        }
    }

    private static Rules withDamageDice(Rules r) {
        return r.damageDice()
                ? r
                : new Rules(
                        r.attackRolls(),
                        true,
                        r.crits(),
                        r.fumbles(),
                        r.spells(),
                        r.fallbacks(),
                        r.feedback(),
                        r.balance(),
                        r.dryRun(),
                        r.modifierProviders(),
                        r.advantageSources());
    }
}
