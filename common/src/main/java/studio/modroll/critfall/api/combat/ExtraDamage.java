package studio.modroll.critfall.api.combat;

import java.util.Objects;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.damagesource.DamageType;
import studio.modroll.critfall.api.dice.DiceExpression;

/**
 * Damage added to one attack with {@link studio.modroll.critfall.api.event.PreAttackRollEvent#addDamage}. Since 0.2.24.
 *
 * @param label names the damage in its readout: a translation key, or plain text; empty for none
 * @param type the damage's own type, which decides the target's resistances to it
 */
public record ExtraDamage(String label, DiceExpression dice, ResourceKey<DamageType> type) {

    public ExtraDamage {
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(dice, "dice");
        Objects.requireNonNull(type, "type");
    }
}
