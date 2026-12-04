package studio.modroll.critfall.api.event;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.LivingEntity;
import studio.modroll.critfall.api.AttackContext;
import studio.modroll.critfall.api.combat.ExtraDamage;
import studio.modroll.critfall.api.dice.DiceExpression;
import studio.modroll.critfall.api.dice.RollMode;

/**
 * Fired before the d20 is rolled. Listeners may raise/lower the attack bonus, force
 * advantage/disadvantage, or cancel the attack entirely (a canceled attack deals no damage and runs
 * no outcome tables). Since 0.2.14 they can also {@link #grantAdvantage grant advantage} or {@link
 * #imposeDisadvantage impose disadvantage}, combined the 5e way like {@link HazardRollEvent}, {@link #addBonus
 * add a bonus} and {@link #rerollOnes reroll a natural 1}. Since 0.2.24 they can {@link #damageDice(DiceExpression)
 * replace the damage dice} and {@link #addDamage add damage of another type}, and since 0.2.25 {@link #critOnHit make a
 * hit a crit}. {@code attacker}/{@code target} may be null in tests.
 */
public final class PreAttackRollEvent {

    private final LivingEntity attacker;
    private final LivingEntity target;
    private final AttackContext context;
    private int attackBonus;
    private boolean advantage;
    private boolean disadvantage;
    private boolean rerollOnes;
    private boolean canceled;
    private boolean critOnHit;
    private DiceExpression damageDice;
    private final List<ExtraDamage> extraDamage = new ArrayList<>();

    /** {@code mode} is the attack's own mode, and counts as one source of advantage or disadvantage. */
    public PreAttackRollEvent(
            LivingEntity attacker, LivingEntity target, AttackContext context, int attackBonus, RollMode mode) {
        this(attacker, target, context, attackBonus, mode, DiceExpression.parse("0"));
    }

    /** {@code damageDice} are what a hit rolls, the provider's modifier included. Since 0.2.24. */
    public PreAttackRollEvent(
            LivingEntity attacker,
            LivingEntity target,
            AttackContext context,
            int attackBonus,
            RollMode mode,
            DiceExpression damageDice) {
        this.attacker = attacker;
        this.target = target;
        this.context = context;
        this.attackBonus = attackBonus;
        this.damageDice = Objects.requireNonNull(damageDice, "damageDice");
        mode(mode);
    }

    public LivingEntity attacker() {
        return attacker;
    }

    public LivingEntity target() {
        return target;
    }

    public AttackContext context() {
        return context;
    }

    public int attackBonus() {
        return attackBonus;
    }

    /** Replaces the attack bonus, including what {@link #addBonus} added so far. */
    public void attackBonus(int value) {
        this.attackBonus = value;
    }

    /**
     * Adds {@code amount} to the attack bonus. Bonuses from several listeners add up; a negative amount is a
     * penalty. The readout's modifier includes it. Since 0.2.14.
     */
    public void addBonus(int amount) {
        this.attackBonus += amount;
    }

    /**
     * The mode the d20 will roll with, from every source so far (the attack's own, earlier listeners' {@link
     * #grantAdvantage} and {@link #imposeDisadvantage}, or the last {@link #mode(RollMode)}): advantage alone
     * rolls with advantage, disadvantage alone with disadvantage, and both, or neither, roll normally.
     */
    public RollMode mode() {
        if (advantage == disadvantage) {
            return RollMode.NORMAL;
        }
        return advantage ? RollMode.ADVANTAGE : RollMode.DISADVANTAGE;
    }

    /**
     * Replaces the mode, dropping every source so far: {@link #mode()} then reads {@code value}. Later
     * listeners' {@link #grantAdvantage} and {@link #imposeDisadvantage} combine with it.
     */
    public void mode(RollMode value) {
        advantage = value == RollMode.ADVANTAGE;
        disadvantage = value == RollMode.DISADVANTAGE;
    }

    /** Adds a source of advantage. Several count as one. Since 0.2.14. */
    public void grantAdvantage() {
        advantage = true;
    }

    /** Adds a source of disadvantage. Several count as one. Since 0.2.14. */
    public void imposeDisadvantage() {
        disadvantage = true;
    }

    /**
     * A natural 1 on the attack's d20 is rolled again, once, and the new roll stands even if it is another 1
     * (the halfling's Luck). With advantage or disadvantage it happens when the kept die is a 1, and only that
     * die rolls again. Several listeners asking still reroll once. Since 0.2.14.
     */
    public void rerollOnes() {
        rerollOnes = true;
    }

    /** Whether a listener called {@link #rerollOnes}. Since 0.2.14. */
    public boolean rerollsOnes() {
        return rerollOnes;
    }

    /** The dice a hit rolls, the provider's modifier included, as earlier listeners left them. Since 0.2.24. */
    public DiceExpression damageDice() {
        return damageDice;
    }

    /**
     * Replaces the dice a hit rolls, modifier included: a druid's staff that hits with a d8 and the caster's
     * modifier. The crit rule, the readout and the outcome tables use them. Since 0.2.24.
     */
    public void damageDice(DiceExpression dice) {
        this.damageDice = Objects.requireNonNull(dice, "dice");
    }

    /**
     * Adds {@code dice} of {@code type} to the attack: rolled when it hits, by the crit rule on a crit, and dealt
     * right after the hit as damage of its own type, so the target's resistances to that type apply. Each shows
     * its own readout line, {@code Divine Smite: 2d8 = 9 damage}, and is rolled even with {@code damage_dice}
     * off. Nothing is added under dry run. Since 0.2.24.
     *
     * @param label names the damage in its readout: a translation key, or plain text; empty for none
     */
    public void addDamage(String label, DiceExpression dice, ResourceKey<DamageType> type) {
        extraDamage.add(new ExtraDamage(label, dice, type));
    }

    /** What listeners added with {@link #addDamage}, in order. Since 0.2.24. */
    public List<ExtraDamage> extraDamage() {
        return List.copyOf(extraDamage);
    }

    /**
     * A hit is a crit, whatever the d20 shows, as against a paralyzed creature from close by: the crit rule rolls its
     * damage. A miss stays a miss, and with crits off a hit stays a hit. Since 0.2.25.
     */
    public void critOnHit() {
        critOnHit = true;
    }

    /** Whether a listener called {@link #critOnHit}. Since 0.2.25. */
    public boolean critsOnHit() {
        return critOnHit;
    }

    public void cancel() {
        this.canceled = true;
    }

    public boolean isCanceled() {
        return canceled;
    }
}
