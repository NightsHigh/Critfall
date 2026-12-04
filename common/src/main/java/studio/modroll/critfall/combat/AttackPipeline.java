package studio.modroll.critfall.combat;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import studio.modroll.critfall.api.AttackContext;
import studio.modroll.critfall.api.combat.AttackOutcome;
import studio.modroll.critfall.api.combat.AttackResult;
import studio.modroll.critfall.api.combat.ExtraDamage;
import studio.modroll.critfall.api.dice.DiceExpression;
import studio.modroll.critfall.api.dice.DiceRoller;
import studio.modroll.critfall.api.dice.RollMode;
import studio.modroll.critfall.api.event.CritfallEvents;
import studio.modroll.critfall.api.event.PostAttackRollEvent;
import studio.modroll.critfall.api.event.PreAttackRollEvent;
import studio.modroll.critfall.api.feedback.ConsequenceLine;
import studio.modroll.critfall.data.EntityProfile;
import studio.modroll.critfall.data.ItemProfile;
import studio.modroll.critfall.outcome.OutcomeExecutor;

/**
 * The single, loader-agnostic attack-resolution path: fire
 * {@link PreAttackRollEvent}, roll via {@link CombatEngine}, fire {@link PostAttackRollEvent} plus
 * the crit/fumble events, then run outcome tables. Both the automatic {@code DamageEventHandler} and
 * {@link studio.modroll.critfall.api.RollService#performAttack} call this, so listeners see every attack
 * and the two paths cannot drift. The caller applies the resulting damage (event mutation on the
 * automatic path, {@code hurt} on the API path) and sends feedback.
 */
public final class AttackPipeline {

    private AttackPipeline() {}

    /**
     * The resolved to-hit/damage inputs. {@code mode} is the base roll mode before any listener
     * override. {@code jumpAttack} marks that base as a jump attack's advantage, which a listener's
     * disadvantage cancels instead of replacing ({@link JumpAttacks#withJumpAdvantage}).
     */
    public record Params(
            int attackBonus,
            int armorClass,
            DiceExpression damageDice,
            int critRange,
            RollMode mode,
            boolean fumbleSuppressed,
            int defenderAcBonus,
            boolean jumpAttack) {

        /** Driven attacks: no jump attack, listeners' mode stands as set. */
        public Params(
                int attackBonus,
                int armorClass,
                DiceExpression damageDice,
                int critRange,
                RollMode mode,
                boolean fumbleSuppressed,
                int defenderAcBonus) {
            this(attackBonus, armorClass, damageDice, critRange, mode, fumbleSuppressed, defenderAcBonus, false);
        }

        CombatEngine.AttackInput toInput(
                int bonus, RollMode rollMode, boolean rerollOnes, DiceExpression dice, boolean critOnHit) {
            return new CombatEngine.AttackInput(
                    bonus,
                    armorClass,
                    rollMode,
                    dice,
                    critOnHit ? 1 : critRange,
                    fumbleSuppressed,
                    defenderAcBonus,
                    rerollOnes);
        }
    }

    /**
     * @param apply false when a listener canceled the pre-event or vetoed the post-event — the caller
     *     then applies no damage and runs no feedback; {@code result} still carries what was resolved
     *     (a MISS placeholder for a pre-cancel)
     * @param damageDice the dice the hit rolled, as listeners left them
     * @param extras what listeners added with {@code addDamage}, rolled; empty unless the attack hit
     */
    public record Bundle(
            AttackResult result,
            List<ConsequenceLine> consequences,
            boolean apply,
            DiceExpression damageDice,
            List<Extra> extras) {}

    public record Extra(ExtraDamage damage, int rolled) {}

    public static Bundle resolve(
            LivingEntity attacker,
            LivingEntity target,
            AttackContext ctx,
            Params params,
            Rules rules,
            DiceRoller roller,
            ItemStack weapon,
            Optional<ItemProfile> weaponProfile,
            Optional<EntityProfile> attackerProfile) {

        PreAttackRollEvent pre = CritfallEvents.firePreAttackRoll(
                attacker, target, ctx, params.attackBonus(), params.mode(), params.damageDice());
        DiceExpression dice = pre.damageDice();
        if (pre.isCanceled()) {
            AttackResult canceled = new AttackResult(
                    AttackOutcome.MISS,
                    0,
                    0,
                    params.armorClass() + params.defenderAcBonus(),
                    params.defenderAcBonus(),
                    0);
            return new Bundle(canceled, List.of(), false, dice, List.of());
        }

        RollMode mode = params.jumpAttack() ? JumpAttacks.withJumpAdvantage(pre.mode()) : pre.mode();
        AttackResult result = CombatEngine.resolveAttack(
                roller, rules, params.toInput(pre.attackBonus(), mode, pre.rerollsOnes(), dice, pre.critsOnHit()));

        PostAttackRollEvent post = CritfallEvents.firePostAttackRoll(attacker, target, ctx, result);
        result = post.result();
        if (post.isVetoed()) {
            return new Bundle(result, List.of(), false, dice, List.of());
        }
        result = result.withDamage(Math.max(0, post.finalDamage()));

        if (result.outcome() == AttackOutcome.CRIT) {
            CritfallEvents.fireCrit(attacker, target, ctx, result);
        } else if (result.outcome() == AttackOutcome.FUMBLE) {
            CritfallEvents.fireFumble(attacker, target, ctx, result);
        }

        List<ConsequenceLine> consequences = rules.dryRun().enabled()
                ? List.of()
                : OutcomeExecutor.run(
                        attacker, target, result, dice, rules, roller, weapon, weaponProfile, attackerProfile);
        return new Bundle(result, consequences, true, dice, extras(roller, rules, result, pre.extraDamage()));
    }

    private static List<Extra> extras(DiceRoller roller, Rules rules, AttackResult result, List<ExtraDamage> added) {
        if (!result.isHit() || rules.dryRun().enabled()) {
            return List.of();
        }
        List<Extra> extras = new ArrayList<>();
        for (ExtraDamage damage : added) {
            int rolled = result.outcome() == AttackOutcome.CRIT
                    ? CombatEngine.critDamage(roller, rules.crits().rule(), damage.dice(), new ArrayList<>())
                    : roller.roll(damage.dice()).total();
            extras.add(new Extra(damage, rolled));
        }
        return extras;
    }
}
