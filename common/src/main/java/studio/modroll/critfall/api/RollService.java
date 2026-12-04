package studio.modroll.critfall.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import studio.modroll.critfall.Critfall;
import studio.modroll.critfall.RollRuntime;
import studio.modroll.critfall.api.combat.AttackResult;
import studio.modroll.critfall.api.combat.ContestResult;
import studio.modroll.critfall.api.combat.DamageResult;
import studio.modroll.critfall.api.combat.HazardSaveResult;
import studio.modroll.critfall.api.combat.HealResult;
import studio.modroll.critfall.api.combat.SaveResult;
import studio.modroll.critfall.api.dice.DiceExpression;
import studio.modroll.critfall.api.dice.DiceRoller;
import studio.modroll.critfall.api.dice.RollMode;
import studio.modroll.critfall.api.dice.RollResult;
import studio.modroll.critfall.api.feedback.CheckFeedbackPayload;
import studio.modroll.critfall.api.feedback.ConsequenceLine;
import studio.modroll.critfall.api.feedback.FlavorName;
import studio.modroll.critfall.api.feedback.RollFeedbackPayload;
import studio.modroll.critfall.combat.AttackDice;
import studio.modroll.critfall.combat.AttackPipeline;
import studio.modroll.critfall.combat.CombatEngine;
import studio.modroll.critfall.combat.DamageInterception;
import studio.modroll.critfall.combat.Derivation;
import studio.modroll.critfall.combat.EnchantmentDamage;
import studio.modroll.critfall.combat.Hazards;
import studio.modroll.critfall.combat.HurtFeedback;
import studio.modroll.critfall.combat.Modifiers;
import studio.modroll.critfall.combat.Rules;
import studio.modroll.critfall.data.EntityProfile;
import studio.modroll.critfall.data.ItemProfile;
import studio.modroll.critfall.data.ProfileLookup;
import studio.modroll.critfall.feedback.FeedbackBuilder;
import studio.modroll.critfall.feedback.FeedbackSink;
import studio.modroll.critfall.feedback.FlavorKills;
import studio.modroll.critfall.feedback.HealFeedbackPayload;
import studio.modroll.critfall.outcome.OutcomeExecutor;

/**
 * The public entry point for driving and observing Critfall combat. Other mods and
 * KubeJS scripts use this: roll dice, run a full attack, query effective profiles, suppress the
 * automatic pipeline for entities an orchestrator owns, and emit feedback. All rolls go through the
 * injectable combat roller — this class adds no randomness of its own.
 */
public final class RollService {

    private RollService() {}

    public static RollResult roll(String expression) {
        return RollRuntime.roller().roll(expression);
    }

    public static RollResult roll(DiceExpression expression) {
        return RollRuntime.roller().roll(expression);
    }

    public static DiceRoller roller() {
        return RollRuntime.roller();
    }

    public static DiceRoller feedbackRoller() {
        return RollRuntime.feedbackRoller();
    }

    /**
     * Deterministic-testing seam: forces exact die faces via a scripted roller. Test scope only —
     * rolls are server-authoritative, so this must not be left installed outside a test.
     */
    public static void setRoller(DiceRoller roller) {
        RollRuntime.setRoller(Objects.requireNonNull(roller, "roller"));
    }

    public static void resetRoller() {
        RollRuntime.resetRoller();
    }

    public static void suppress(Entity entity) {
        CombatSuppression.suppress(entity.getUUID());
    }

    public static void release(Entity entity) {
        CombatSuppression.release(entity.getUUID());
    }

    public static boolean isSuppressed(Entity entity) {
        return CombatSuppression.isSuppressed(entity.getUUID());
    }

    /**
     * Whether the hurt currently being applied to {@code target} is a Critfall-driven attack — the
     * damage from {@link #performAttack} (equivalently the internal {@code applyRolledDamage}), as
     * opposed to real-time vanilla or other-mod damage. Query it inside a loader damage listener to
     * exempt Critfall's own driven attacks from your own combat handling. False everywhere else.
     */
    public static boolean isDrivenDamage(LivingEntity target) {
        return DamageInterception.isDrivenApply(target);
    }

    /** Fills the single {@link ModifierProvider} slot; a second, different provider replaces the first with a warning. */
    public static void registerModifierProvider(ModifierProvider provider) {
        Objects.requireNonNull(provider, "provider");
        ModifierProvider previous = RollRuntime.setModifierProvider(provider);
        if (previous != null && previous != provider) {
            Critfall.LOG.warn(
                    "Modifier provider {} replaces {}",
                    provider.getClass().getName(),
                    previous.getClass().getName());
        }
    }

    /** Empties the provider slot. */
    public static void clearModifierProvider() {
        RollRuntime.setModifierProvider(null);
    }

    public static Optional<ModifierProvider> modifierProvider() {
        return RollRuntime.modifierProvider();
    }

    /**
     * Adds {@code source} to every defender's AC, after the {@link ModifierProvider}'s modifier and the sources
     * added before it. Any number of mods can add one; adding the same source again changes nothing. Since 0.2.20.
     */
    public static void addArmorClassSource(ArmorClassSource source) {
        RollRuntime.addArmorClassSource(Objects.requireNonNull(source, "source"));
    }

    /** Since 0.2.20. */
    public static void removeArmorClassSource(ArmorClassSource source) {
        RollRuntime.removeArmorClassSource(source);
    }

    /**
     * The AC an attack by {@code attacker} on {@code defender} would roll against now: Critfall's own ({@link
     * #effectiveEntity}), plus the {@link ModifierProvider}'s AC modifier and every {@link ArmorClassSource}.
     * {@code attacker} may be null, as for a hazard attack. Not counted: an attack's own {@link
     * AttackContext#withDefenderAcBonus} and a listener's {@link
     * studio.modroll.critfall.api.event.PostAttackRollEvent#raiseArmorClass}. Since 0.2.20.
     */
    public static int armorClass(LivingEntity defender, LivingEntity attacker) {
        return Modifiers.armorClass(
                RollRuntime.rules(),
                defender,
                attacker,
                effectiveEntity(defender).armorClass());
    }

    /**
     * Gives {@code entity} the entity profile {@code profileId}, ahead of any profile matching its type or
     * tags. Saved with the entity (NBT {@code CritfallProfile}, which {@code /summon} also sets). While no
     * profile with that id is loaded, the type's profile applies. Since 0.2.13.
     */
    public static void setEntityProfile(LivingEntity entity, ResourceLocation profileId) {
        ProfileLookup.assignProfile(entity, Objects.requireNonNull(profileId, "profileId"));
    }

    /** Removes the profile {@link #setEntityProfile} gave {@code entity}; its type's profile applies again. */
    public static void clearEntityProfile(LivingEntity entity) {
        ProfileLookup.assignProfile(entity, null);
    }

    /** The profile id given to {@code entity} by {@link #setEntityProfile} or its NBT, loaded or not. */
    public static Optional<ResourceLocation> entityProfile(LivingEntity entity) {
        return ProfileLookup.assignedProfileId(entity);
    }

    public static EffectiveEntityProfile effectiveEntity(LivingEntity entity) {
        return EffectiveEntityProfile.of(
                ProfileLookup.forEntity(entity),
                entity.getAttributeValue(Attributes.ARMOR),
                entity.getAttributeValue(Attributes.ARMOR_TOUGHNESS),
                entity.getAttributes().hasAttribute(Attributes.ATTACK_DAMAGE)
                        ? entity.getAttributeValue(Attributes.ATTACK_DAMAGE)
                        : 0.0,
                entity instanceof Player);
    }

    /**
     * How {@code entity}'s own Armor Class adds up: 10 plus its armor and toughness parts, or its profile's
     * {@code armor_class}. Use it to show or explain an AC rather than copying the formula, whose divisors are in
     * {@code rules.json}. Since 0.2.18.
     */
    public static ArmorClassBreakdown armorClassBreakdown(LivingEntity entity) {
        return ArmorClassBreakdown.of(
                ProfileLookup.forEntity(entity),
                entity.getAttributeValue(Attributes.ARMOR),
                entity.getAttributeValue(Attributes.ARMOR_TOUGHNESS));
    }

    /**
     * {@link #armorClassBreakdown(LivingEntity)} as if {@code slot} were empty: without the armor and toughness
     * modifiers (enchantments included) of the item {@code entity} has there. The entity is not changed. Compare
     * the two to see what one piece of equipment adds to the AC. Since 0.2.18.
     */
    public static ArmorClassBreakdown armorClassBreakdown(LivingEntity entity, EquipmentSlot slot) {
        ItemStack stack = entity.getItemBySlot(Objects.requireNonNull(slot, "slot"));
        return ArmorClassBreakdown.of(
                ProfileLookup.forEntity(entity),
                valueWithout(entity, Attributes.ARMOR, stack, slot),
                valueWithout(entity, Attributes.ARMOR_TOUGHNESS, stack, slot));
    }

    // Removes the stack's modifiers from a copy of the attribute by id, as vanilla does when the item comes off.
    private static double valueWithout(
            LivingEntity entity, Holder<Attribute> attribute, ItemStack stack, EquipmentSlot slot) {
        AttributeInstance copy = new AttributeInstance(attribute, ignored -> {});
        copy.replaceFrom(entity.getAttribute(attribute));
        stack.forEachModifier(slot, (modified, modifier) -> {
            if (modified.equals(attribute)) {
                copy.removeModifier(modifier.id());
            }
        });
        return copy.getValue();
    }

    public static EffectiveItemProfile effectiveItem(ItemStack stack) {
        return EffectiveItemProfile.of(ProfileLookup.forItem(stack), 0.0);
    }

    public static SaveResult savingThrow(LivingEntity target, int saveBonus, int dc) {
        return savingThrow(target, saveBonus, dc, RollMode.NORMAL);
    }

    public static SaveResult savingThrow(LivingEntity target, int saveBonus, int dc, RollMode mode) {
        return CombatEngine.resolveSave(RollRuntime.roller(), saveBonus, dc, mode);
    }

    /** Resolves a contested check between two entities via {@link ContestContext}; see {@link ContestResult} for the tie rule. */
    public static ContestResult contest(LivingEntity initiator, LivingEntity opponent, ContestContext ctx) {
        return CombatEngine.resolveContest(
                RollRuntime.roller(),
                ctx.initiatorBonus(),
                ctx.initiatorMode(),
                ctx.opponentBonus(),
                ctx.opponentMode());
    }

    public static List<ConsequenceLine> fireOutcomes(
            LivingEntity attacker,
            LivingEntity target,
            AttackResult result,
            DiceExpression damageDice,
            ItemStack weapon) {
        return OutcomeExecutor.run(
                attacker,
                target,
                result,
                damageDice,
                RollRuntime.rules(),
                RollRuntime.roller(),
                weapon,
                ProfileLookup.forItem(weapon),
                ProfileLookup.forEntity(attacker));
    }

    public static void sendRollFeedback(LivingEntity attacker, LivingEntity target, RollFeedbackPayload payload) {
        FeedbackSink.get()
                .roll(attacker, target, payload, RollRuntime.rules().feedback().visibility());
    }

    /**
     * Shows a save or check ({@link CheckFeedbackPayload#save}, {@link CheckFeedbackPayload#check}, or since
     * 0.2.14 {@link CheckFeedbackPayload#hiddenCheck}) to {@code roller} when it is a player, in Critfall's
     * readout, unless {@code roll_visibility} is off. Since 0.2.13.
     */
    public static void sendCheckFeedback(LivingEntity roller, CheckFeedbackPayload payload) {
        FeedbackSink.get()
                .check(
                        roller,
                        Objects.requireNonNull(payload, "payload"),
                        RollRuntime.rules().feedback().visibility());
    }

    /**
     * {@code target} rolls a saving throw against {@code hazard}: d20 plus the {@link ModifierProvider}'s
     * modifier for {@link HazardSave#saveKey()}, else the target's {@code save_bonus}, against the DC. A fail
     * takes the rolled damage (at least 1), a success half or none; a hazard with {@link HazardSave#NO_DAMAGE}
     * deals none either way (since 0.2.14). {@link studio.modroll.critfall.api.event.HazardRollEvent} listeners
     * may change the roll mode, add a bonus or reroll a natural 1 first. Applies the damage, shows the readout
     * (naming the save) to the target, and returns both. Since 0.2.13.
     */
    public static HazardSaveResult performHazardSave(LivingEntity target, HazardSave hazard) {
        return rollHazardSave(target, hazard).land();
    }

    /**
     * {@link #performHazardSave} in two steps: the save, its {@link studio.modroll.critfall.api.event.HazardRollEvent}
     * and the damage dice now, the damage and the readout when it {@link Rolled#land lands}. Resistances count as
     * they stand then. Since 0.2.21.
     */
    public static Rolled<HazardSaveResult> rollHazardSave(LivingEntity target, HazardSave hazard) {
        Objects.requireNonNull(hazard, "hazard");
        Hazards.RolledSave rolled =
                Hazards.rollSave(target, hazard, effectiveEntity(target).saveBonus());
        return new Rolled<>(() -> Hazards.landSave(target, hazard, rolled));
    }

    /**
     * {@code hazard} rolls to hit {@code target}'s AC (with the {@link ModifierProvider}'s AC modifier,
     * asked with a null attacker). A hit applies the rolled damage, a crit the server's crit rule; a
     * natural 1 is a plain miss. {@link studio.modroll.critfall.api.event.HazardRollEvent} listeners may
     * change the roll mode, add a bonus or reroll a natural 1 first. Shows the readout to the target. The
     * result's {@code damage()} is what Critfall applied: none for a hazard with no damage. Since 0.2.13.
     */
    public static AttackResult performHazardAttack(LivingEntity target, HazardAttack hazard) {
        return Hazards.attack(
                target,
                Objects.requireNonNull(hazard, "hazard"),
                effectiveEntity(target).armorClass());
    }

    /**
     * {@code healer} heals {@code target} by {@code dice}, rolled on the combat roller (a negative total heals
     * nothing), and the readout shows it to the healer and, under {@code roll_visibility: everyone}, to the target:
     * {@code Cure Wounds: 2d8+3 = 12 healed}. {@code healer} may be the target. The heal goes through vanilla's
     * {@code heal}, so it stops at the target's maximum health, does nothing to a dead target, and on NeoForge
     * fires {@code LivingHealEvent}. Since 0.2.20.
     *
     * @param label names the heal in the readout: a translation key, or plain text; empty for none
     */
    public static HealResult performHeal(LivingEntity healer, LivingEntity target, String label, DiceExpression dice) {
        return rollHeal(healer, target, label, dice).land();
    }

    /** {@link #performHeal} in two steps: the dice now, the heal and the readout when it {@link Rolled#land lands}. Since 0.2.21. */
    public static Rolled<HealResult> rollHeal(
            LivingEntity healer, LivingEntity target, String label, DiceExpression dice) {
        Objects.requireNonNull(healer, "healer");
        Objects.requireNonNull(label, "label");
        RollResult roll = RollRuntime.roller().roll(Objects.requireNonNull(dice, "dice"));
        return new Rolled<>(() -> heal(healer, target, label, dice, roll));
    }

    private static HealResult heal(
            LivingEntity healer, LivingEntity target, String label, DiceExpression dice, RollResult roll) {
        float before = target.getHealth();
        if (roll.total() > 0) {
            target.heal(roll.total());
        }
        float healed = Math.max(0.0F, target.getHealth() - before);
        FeedbackSink.get()
                .heal(
                        healer,
                        target,
                        new HealFeedbackPayload(label, dice.toString(), roll.total(), healed),
                        RollRuntime.rules().feedback().visibility());
        return new HealResult(roll, healed);
    }

    /**
     * {@code attacker} deals {@code dice} of {@code type} to {@code target} with no roll to hit, as Magic Missile does:
     * at least 1, then the target's resistances and the global multiplier, hurt as a driven attack is. Shows the
     * readout to {@code attacker} and, under {@code roll_visibility: everyone}, to the target: {@code Magic Missile:
     * 3d4+3 = 9 damage}. Since 0.2.22.
     *
     * @param label names the damage in the readout: a translation key, or plain text; empty for none
     */
    public static DamageResult performDamage(
            LivingEntity attacker,
            LivingEntity target,
            String label,
            DiceExpression dice,
            ResourceKey<DamageType> type) {
        return rollDamage(attacker, target, label, dice, type).land();
    }

    /** {@link #performDamage} in two steps: the dice now, the damage and the readout when it {@link Rolled#land lands}. Since 0.2.22. */
    public static Rolled<DamageResult> rollDamage(
            LivingEntity attacker,
            LivingEntity target,
            String label,
            DiceExpression dice,
            ResourceKey<DamageType> type) {
        Objects.requireNonNull(attacker, "attacker");
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(type, "type");
        RollResult roll = RollRuntime.roller().roll(Objects.requireNonNull(dice, "dice"));
        return new Rolled<>(() -> Hazards.landDamage(attacker, target, label, dice, roll, type));
    }

    /** Resolves an attack (fires the pre/post/crit/fumble events) WITHOUT applying damage or feedback. */
    public static AttackResult attackRoll(LivingEntity attacker, LivingEntity target, AttackContext ctx) {
        return resolve(attacker, target, ctx, damageDice(attacker, target, ctx)).result();
    }

    /**
     * Drives a full attack: rolls, applies damage, runs outcome tables, and emits feedback. Damage
     * is applied the same way as the automatic pipeline: the attack roll's AC already stood in for
     * armor, so vanilla armor reduction is bypassed (under {@code balance.
     * disable_vanilla_armor_reduction}) and the {@code hurt} never re-rolls. Callers orchestrating
     * an entity's combat should still {@link #suppress} the participants so OTHER real-time damage
     * stands down. The readout names the attack by {@link AttackContext#withLabel its label}, when it has one.
     * Returns the resolved {@link AttackResult}.
     */
    public static AttackResult performAttack(LivingEntity attacker, LivingEntity target, AttackContext ctx) {
        return rollAttack(attacker, target, ctx).land();
    }

    /**
     * {@link #performAttack} in two steps: the attack and damage rolls, their events and the outcome tables now, the
     * damage and the readout when it {@link Rolled#land lands}. Since 0.2.21.
     */
    public static Rolled<AttackResult> rollAttack(LivingEntity attacker, LivingEntity target, AttackContext ctx) {
        AttackPipeline.Bundle bundle = resolve(attacker, target, ctx, damageDice(attacker, target, ctx));
        return new Rolled<>(() -> land(attacker, target, ctx, bundle));
    }

    private static AttackResult land(
            LivingEntity attacker, LivingEntity target, AttackContext ctx, AttackPipeline.Bundle bundle) {
        AttackResult result = bundle.result();
        if (!bundle.apply()) {
            return result; // canceled/vetoed by a listener
        }
        Rules rules = RollRuntime.rules();
        List<ConsequenceLine> consequences = bundle.consequences();
        float taken = RollFeedbackPayload.TAKEN_UNKNOWN;
        if (result.isHit() && result.damage() > 0) {
            HurtFeedback.Result hurt = HurtFeedback.observe(
                    target, () -> DamageInterception.applyRolledDamage(target, ctx.source(), result.damage()));
            if (hurt.negated()) {
                consequences = new ArrayList<>(consequences);
                consequences.add(ConsequenceLine.of(ConsequenceLine.RESISTED));
            }
            taken = hurt.taken();
        }
        boolean isKill = result.isHit() && !target.isAlive();
        RollFeedbackPayload payload = FeedbackBuilder.buildAttack(
                        result,
                        isKill,
                        bundle.damageDice().toString(),
                        rules.damageDice(),
                        consequences,
                        ProfileLookup.forFlavor(attacker, ctx.weapon(), ctx.delivery()),
                        FlavorName.of(attacker),
                        FlavorName.of(target),
                        rules,
                        RollRuntime.feedbackRoller(),
                        target.getUUID(),
                        target.level().getGameTime(),
                        1.0F,
                        FlavorKills.alwaysFlavored(target),
                        taken)
                .withLabel(ctx.label());
        FeedbackSink.get().roll(attacker, target, payload, rules.feedback().visibility());
        Hazards.landExtras(attacker, target, bundle.extras());
        return result;
    }

    private static AttackPipeline.Bundle resolve(
            LivingEntity attacker, LivingEntity target, AttackContext ctx, DiceExpression dice) {
        EffectiveEntityProfile targetEff = effectiveEntity(target);
        int attackBonus = ctx.attackBonusOverride()
                .orElseGet(() -> Modifiers.attackBonus(
                        RollRuntime.rules(),
                        attacker,
                        target,
                        ctx.delivery(),
                        effectiveEntity(attacker).attackBonus()));
        int armorClass = Modifiers.armorClass(RollRuntime.rules(), target, attacker, targetEff.armorClass());
        int critRange = critRange(attacker, ctx);
        return AttackPipeline.resolve(
                attacker,
                target,
                ctx,
                new AttackPipeline.Params(
                        attackBonus, armorClass, dice, critRange, ctx.mode(), false, ctx.defenderAcBonus()),
                RollRuntime.rules(),
                RollRuntime.roller(),
                ctx.weapon(),
                ProfileLookup.forItem(ctx.weapon(), ctx.delivery()),
                ProfileLookup.forEntity(attacker));
    }

    /** Explicit override as given, else Critfall's own dice with the provider's modifier. */
    private static DiceExpression damageDice(LivingEntity attacker, LivingEntity target, AttackContext ctx) {
        if (ctx.damageDiceOverride().isPresent()) {
            return ctx.damageDiceOverride().get();
        }
        return Modifiers.damageDice(
                RollRuntime.rules(), attacker, ctx.delivery(), ownDamageDice(attacker, target, ctx));
    }

    /** Item profile, else entity profile (by delivery), else derived. */
    private static DiceExpression ownDamageDice(LivingEntity attacker, LivingEntity target, AttackContext ctx) {
        Optional<ItemProfile> item = ProfileLookup.forItem(ctx.weapon(), ctx.delivery());
        double attackDamage = attacker.getAttributes().hasAttribute(Attributes.ATTACK_DAMAGE)
                ? attacker.getAttributeValue(Attributes.ATTACK_DAMAGE)
                : 0.0;
        // A melee swing adds the weapon's enchantment damage, as the automatic melee path does.
        double weaponDamage = ctx.isRanged()
                ? attackDamage
                : attackDamage + EnchantmentDamage.bonus(ctx.weapon(), target, ctx.source(), attackDamage);
        // Empty entity so the resolver yields the ITEM dice only — we then apply the correct entity
        // dice by delivery (melee vs. ranged), which AttackDice.resolve does not distinguish.
        Optional<DiceExpression> itemDice = AttackDice.resolve(item, Optional.<EntityProfile>empty(), weaponDamage)
                .map(AttackDice.Resolved::dice);
        EffectiveEntityProfile eff = effectiveEntity(attacker);
        Optional<DiceExpression> entityDice = ctx.isRanged() ? eff.rangedDamage() : eff.meleeDamage();
        return itemDice.or(() -> entityDice).orElseGet(() -> Derivation.damageDice(Math.max(1.0, weaponDamage)));
    }

    private static int critRange(LivingEntity attacker, AttackContext ctx) {
        Optional<ItemProfile> item = ProfileLookup.forItem(ctx.weapon(), ctx.delivery());
        if (item.isPresent() && item.get().critRange().isPresent()) {
            return item.get().critRange().getAsInt();
        }
        return effectiveEntity(attacker).critRange();
    }
}
