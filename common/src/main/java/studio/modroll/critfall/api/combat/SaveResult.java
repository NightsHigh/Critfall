package studio.modroll.critfall.api.combat;

import studio.modroll.critfall.api.dice.RollDetail;

/**
 * The target's saving throw against a save-based spell: meets-it-beats-it, no
 * nat-1/nat-20 special cases (5e saves have none). The damage consequence is applied by the caller. A save that
 * failed without a roll has {@code natural} 0.
 */
public record SaveResult(int natural, int saveTotal, int dc, RollDetail roll) {

    public SaveResult(int natural, int saveTotal, int dc) {
        this(natural, saveTotal, dc, RollDetail.normal(natural));
    }

    /** A save that fails without a roll, as {@link studio.modroll.critfall.api.event.HazardRollEvent#failSave} makes one. Since 0.2.25. */
    public static SaveResult automaticFailure(int dc) {
        return new SaveResult(0, Math.min(0, dc - 1), dc);
    }

    /** False for a save that failed without a roll. Since 0.2.25. */
    public boolean rolled() {
        return natural > 0;
    }

    /** The save modifier the roll actually used. */
    public int saveBonus() {
        return saveTotal - natural;
    }

    public boolean saved() {
        return saveTotal >= dc;
    }
}
