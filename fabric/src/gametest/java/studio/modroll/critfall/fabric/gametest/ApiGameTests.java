package studio.modroll.critfall.fabric.gametest;

import java.util.function.Consumer;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.LivingEntity;
import studio.modroll.critfall.gametest.ApiScenarios;

/** Fabric registration shim: delegates to the shared {@link ApiScenarios} bodies. */
public class ApiGameTests implements FabricGameTest {

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void drivenHitAppliesRolledDamageOnce(GameTestHelper helper) {
        ApiScenarios.drivenHitAppliesRolledDamageOnce(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void drivenMissAppliesNoDamage(GameTestHelper helper) {
        ApiScenarios.drivenMissAppliesNoDamage(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void defenderAcBonusTurnsHitIntoMiss(GameTestHelper helper) {
        ApiScenarios.defenderAcBonusTurnsHitIntoMiss(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void negativeDefenderAcBonusTurnsMissIntoHit(GameTestHelper helper) {
        ApiScenarios.negativeDefenderAcBonusTurnsMissIntoHit(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void suppressedTargetIgnoredByAutoPipeline(GameTestHelper helper) {
        ApiScenarios.suppressedTargetIgnoredByAutoPipeline(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void postAttackListenerCanZeroOutDamage(GameTestHelper helper) {
        ApiScenarios.postAttackListenerCanZeroOutDamage(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void drivenAttackMatchesAutoPipelineOnArmoredTarget(GameTestHelper helper) {
        ApiScenarios.drivenAttackMatchesAutoPipelineOnArmoredTarget(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void drivenAttackKeepsArmorReductionWhenBypassFlagOff(GameTestHelper helper) {
        ApiScenarios.drivenAttackKeepsArmorReductionWhenBypassFlagOff(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void combatInteractionFiresOnNormalHit(GameTestHelper helper) {
        ApiScenarios.combatInteractionFiresOnNormalHit(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void combatInteractionFiresWhenRollCancelsDamage(GameTestHelper helper) {
        ApiScenarios.combatInteractionFiresWhenRollCancelsDamage(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void combatInteractionFiresBeforeListenerCancel(GameTestHelper helper) {
        ApiScenarios.combatInteractionFiresBeforeListenerCancel(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void combatInteractionFiresForSuppressedParticipants(GameTestHelper helper) {
        ApiScenarios.combatInteractionFiresForSuppressedParticipants(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void drivenAttacksBypassInvulnerabilityFrames(GameTestHelper helper) {
        ApiScenarios.drivenAttacksBypassInvulnerabilityFrames(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void vanillaDamageStillRespectsInvulnerabilityFrames(GameTestHelper helper) {
        ApiScenarios.vanillaDamageStillRespectsInvulnerabilityFrames(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void listenerDetectsDrivenDamage(GameTestHelper helper) {
        ApiScenarios.listenerDetectsDrivenDamage(helper, DamageObserver::install);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void contestResolvesWinnerAndTotals(GameTestHelper helper) {
        ApiScenarios.contestResolvesWinnerAndTotals(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void contestTieGoesToOpponent(GameTestHelper helper) {
        ApiScenarios.contestTieGoesToOpponent(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void contestAppliesRollModePerSide(GameTestHelper helper) {
        ApiScenarios.contestAppliesRollModePerSide(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void drivenAdvantageResultReportsBothDice(GameTestHelper helper) {
        ApiScenarios.drivenAdvantageResultReportsBothDice(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void drivenDisadvantageResultReportsBothDice(GameTestHelper helper) {
        ApiScenarios.drivenDisadvantageResultReportsBothDice(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void rollDetailAndAcSplitReachTheFeedbackPayload(GameTestHelper helper) {
        ApiScenarios.rollDetailAndAcSplitReachTheFeedbackPayload(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void plainDrivenAttackPayloadCarriesNoRollDetail(GameTestHelper helper) {
        ApiScenarios.plainDrivenAttackPayloadCarriesNoRollDetail(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void savingThrowWithAdvantageReportsBothDice(GameTestHelper helper) {
        ApiScenarios.savingThrowWithAdvantageReportsBothDice(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void contestCarriesPerSideRollDetail(GameTestHelper helper) {
        ApiScenarios.contestCarriesPerSideRollDetail(helper);
    }

    /** Bridges a shared-scenario observer to Fabric's {@code ALLOW_DAMAGE}, registered once. */
    private static final class DamageObserver {

        private static volatile Consumer<LivingEntity> active;

        static {
            ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
                Consumer<LivingEntity> observer = active;
                if (observer != null) {
                    observer.accept(entity);
                }
                return true;
            });
        }

        static AutoCloseable install(Consumer<LivingEntity> observer) {
            active = observer;
            return () -> active = null;
        }
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void attackAdvantageAndDisadvantageCancel(GameTestHelper helper) {
        ApiScenarios.attackAdvantageAndDisadvantageCancel(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void attackTwoAdvantagesAreStillAdvantage(GameTestHelper helper) {
        ApiScenarios.attackTwoAdvantagesAreStillAdvantage(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void attackModeReplacementStillWorks(GameTestHelper helper) {
        ApiScenarios.attackModeReplacementStillWorks(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void attackBonusShowsInTheReadout(GameTestHelper helper) {
        ApiScenarios.attackBonusShowsInTheReadout(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void attackRerollOnesRerollsANaturalOne(GameTestHelper helper) {
        ApiScenarios.attackRerollOnesRerollsANaturalOne(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void listenerReplacesTheDamageDice(GameTestHelper helper) {
        ApiScenarios.listenerReplacesTheDamageDice(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void addedDamageLandsAfterAHit(GameTestHelper helper) {
        ApiScenarios.addedDamageLandsAfterAHit(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void addedDamageFollowsTheCritRule(GameTestHelper helper) {
        ApiScenarios.addedDamageFollowsTheCritRule(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void addedDamageSkipsAMiss(GameTestHelper helper) {
        ApiScenarios.addedDamageSkipsAMiss(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void critOnHitMakesAHitACrit(GameTestHelper helper) {
        ApiScenarios.critOnHitMakesAHitACrit(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void addedDamageLandsOnTheAutomaticPath(GameTestHelper helper) {
        ApiScenarios.addedDamageLandsOnTheAutomaticPath(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void armorClassBreakdownMatchesTheEffectiveArmorClass(GameTestHelper helper) {
        ApiScenarios.armorClassBreakdownMatchesTheEffectiveArmorClass(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void armorClassBreakdownLeavesOutOneSlot(GameTestHelper helper) {
        ApiScenarios.armorClassBreakdownLeavesOutOneSlot(helper);
    }

    @GameTest(template = FabricGameTest.EMPTY_STRUCTURE)
    public void drivenAttackReadoutNamesItsLabel(GameTestHelper helper) {
        ApiScenarios.drivenAttackReadoutNamesItsLabel(helper);
    }
}
