# Critfall Public API

Everything a mod or KubeJS script needs lives in **`studio.modroll.critfall.api`** and its
subpackages (`.event`, `.dice`, `.combat`, `.feedback`). Nothing outside `api` is required to
consume Critfall — every type appearing in an `api` signature is itself in `api` (since 0.2.1).
The API is **loader-agnostic** — it works identically on NeoForge and (from M8) Fabric — and is
covered by the semantic-versioning promise: it will not break without a major version bump.

All rolls are server-authoritative and go through Critfall's injectable combat RNG, so the API adds
no randomness of its own and stays deterministic under test.

The `api` subpackages:

| Package | Types |
|---------|-------|
| `api.dice` | `DiceExpression`, `DiceRoller`, `RollResult`, `DieRoll`, `RollMode`, `RollDetail`, `DiceParseException` |
| `api.combat` | `AttackResult`, `AttackOutcome`, `SaveResult`, `ContestResult`, `ContestSide`, `HazardSaveResult`, `HealResult`, `SuccessDamage` |
| `api.feedback` | `RollFeedbackPayload`, `CheckFeedbackPayload`, `ConsequenceLine`, `FlavorName` |
| `api.event` | the events below |

## `RollService`

The static entry point (`studio.modroll.critfall.api.RollService`).

### Dice

```java
RollResult r = RollService.roll("2d6+3");   // or roll(DiceExpression)
int total = r.total();
```

### Deterministic testing (the RNG seam)

`RollService.setRoller(DiceRoller)` replaces the roller behind every combat roll, so an external
mod's tests can force exact die faces — a nat 1, a nat 20 — the same way Critfall's own tests do.
Build a `DiceRoller` on your own scripted `java.util.random.RandomGenerator` (have `nextInt(bound)`
return `face - 1`) and restore afterwards:

```java
RollService.setRoller(new DiceRoller(myScriptedGenerator)); // next d20 shows the face you script
try {
    AttackResult result = RollService.performAttack(attacker, target, ctx); // e.g. a forced crit
} finally {
    RollService.resetRoller();
}
```

**Test scope only.** Rolls are server-authoritative; swapping the server's RNG in normal gameplay
changes combat for everyone on it. `resetRoller()` restores the default randomly seeded roller.

### Effective-profile queries

The resolved combat stats for any entity/item — the datapack profile value, or the attribute-derived
fallback when a field is absent. These are exactly the values the live pipeline uses.

```java
EffectiveEntityProfile eff = RollService.effectiveEntity(livingEntity);
int ac        = eff.armorClass();
int atkBonus  = eff.attackBonus();
int saveBonus = eff.saveBonus();
Optional<DiceExpression> melee  = eff.meleeDamage();
Optional<DiceExpression> ranged = eff.rangedDamage();
int critRange = eff.critRange();

EffectiveItemProfile item = RollService.effectiveItem(itemStack);

// How the AC adds up (since 0.2.18), instead of copying the formula and its rules.json divisors:
ArmorClassBreakdown ac = RollService.armorClassBreakdown(livingEntity);
ac.derived();       // true: base 10 + armorPart + toughnessPart; false: the profile's armor_class
ac.armorPart();     // floor(armor / balance.armor_ac_divisor), 0 for a profile AC
ac.toughnessPart(); // floor(toughness / balance.toughness_ac_divisor)
ac.total();         // equals eff.armorClass()
// The same as if that slot were empty; the entity keeps its item. Compare to see what the chestplate adds:
ArmorClassBreakdown noChest = RollService.armorClassBreakdown(livingEntity, EquipmentSlot.CHEST);
```

These are Critfall's **own** values, as is [`/critfall inspect`](commands.md#critfall-inspect-entity): a
[modifier provider](#modifier-provider) answers per attacker/target pair, which neither can name. The
modifier and AC a roll actually used are on its result: `AttackResult.attackBonus()`,
`AttackResult.armorClass()`, `SaveResult.saveBonus()`.

Since 0.2.20 `RollService.armorClass(defender, attacker)` gives the AC an attack would roll against now:
the own AC above, plus the provider's AC modifier and every [AC source](#ac-sources). `attacker` may be
`null`. It leaves out what belongs to one attack: `AttackContext.withDefenderAcBonus` and a
[raise after the roll](#postattackrollevent--a-reaction-after-the-roll).

### Per-entity profiles

Since 0.2.13 one entity can have its own [entity profile](datapack-formats.md#entity-profile), ahead of
the profile its type or tags match, so a "dungeon zombie" gets its own stats without changing every
zombie.

```java
RollService.setEntityProfile(zombie, ResourceLocation.parse("critfall_depths:dungeon_zombie"));
Optional<ResourceLocation> id = RollService.entityProfile(zombie);   // the assigned id
RollService.clearEntityProfile(zombie);                               // its type's profile again
```

- **Lookup order:** the entity's own profile first, then the type and tag match as before. Every
  Critfall roll and query uses it: the automatic pipeline, `performAttack`, `effectiveEntity`, saves,
  hazards and `/critfall inspect`.
- **Saved with the entity** as the NBT string `CritfallProfile`, so it survives a chunk unload or a
  restart. Packs set the same key with `/summon` (or `/data merge`), with no code:

  ```mcfunction
  summon minecraft:zombie ~ ~ ~ {CritfallProfile:"critfall_depths:dungeon_zombie"}
  ```

- **Any loaded entity profile** can be assigned, whatever its `matches`. A profile with
  `"matches": []` is used only by the entities it is assigned to.
- **An id that is not loaded** (a typo, or a removed pack) keeps the assignment but uses the type's
  profile, with one warning in the log per id.
- Living entities only, and server-side: the client never needs it.

### Driven attacks

`attackRoll` resolves an attack (firing the events below) **without** touching the world.
`performAttack` runs the full pipeline: rolls, applies damage, runs outcome tables, and emits
feedback. Both take an `AttackContext`.

```java
AttackContext ctx = AttackContext.melee(source, weaponStack);
AttackResult result = RollService.attackRoll(attacker, target, ctx);   // resolve only

RollService.suppress(attacker);        // see "Suppression" below
RollService.suppress(target);
AttackResult applied = RollService.performAttack(attacker, target, ctx);
```

`AttackResult` exposes `outcome()` (`MISS`/`FUMBLE`/`HIT`/`CRIT`), `natural()`, `attackTotal()`,
`armorClass()`, `defenderAcBonus()`, `baseArmorClass()`, `damage()`, and `isHit()`. `armorClass()` is
the **effective** AC the roll was made against; `defenderAcBonus()` is the situational modifier that
was applied (see [Defender AC modifier](#defender-ac-modifier)), and `baseArmorClass()` is
`armorClass() - defenderAcBonus()` — the defender's own AC before the modifier, including a
[provided AC modifier](#modifier-provider) and, since 0.2.20, the [AC sources](#ac-sources). With no
modifier set they are equal and `defenderAcBonus()` is `0`. Since 0.2.23, `damageRolls()` lists every damage
die the hit rolled, a crit's extra dice too, so a mod can read the faces (Chromatic Orb leaps on a pair); it is
empty on a miss, with damage dice off, and under the `max_dice` crit rule, which rolls none.

> **Armor note.** `performAttack` applies damage exactly like the automatic pipeline: vanilla armor
> reduces the resulting `hurt` by default, and is bypassed on both paths when
> `balance.disable_vanilla_armor_reduction` is on. No armor-bypassing damage source is needed; API-driven
> and automatic attacks deal identical final damage to an armored target. A player's derived attack
> bonus in `effectiveEntity` includes `balance.player_attack_bonus` (since 0.2.18).

> **Suppression.** The `hurt` inside `performAttack` never re-rolls through the automatic
> interception, suppressed or not. Still call `RollService.suppress(...)` when an orchestrator
> owns an entity's combat, so *other* real-time damage involving it stands down too.

> **Invulnerability frames.** Driven attacks are deliberate, discrete combat events, not the
> accidental rapid-fire that vanilla invulnerability frames guard against, so `performAttack`
> clears the target's hurt cooldown before its damage lands. Each driven attack therefore applies
> its **full rolled damage** even when the target was hit moments earlier — an opportunity attack,
> or several attackers focusing one target in the same round, are never swallowed. The hurt re-arms
> the cooldown just as a normal successful hit would, so vanilla i-frame behaviour for ordinary
> real-time damage is unchanged.

### Rolled now, landed later

Since 0.2.21 each driven roll that hurts or heals also comes in two steps, for something that takes time to
arrive, such as a spell's bolt: roll it as it goes off, land it when it gets there.

```java
Rolled<AttackResult> bolt = RollService.rollAttack(caster, target, ctx);   // the dice and the events, now
// ... the bolt flies ...
AttackResult result = bolt.land();                                          // the damage and the readout
```

- `rollAttack(attacker, target, ctx)`, `rollHazardSave(target, hazard)`, `rollHeal(healer, target, label,
  dice)` and `rollDamage(attacker, target, label, dice, type)` roll exactly as `performAttack`,
  `performHazardSave`, `performHeal` and `performDamage` do: the d20, the damage or
  healing dice, the events (`PreAttackRollEvent`, `PostAttackRollEvent`, `CritEvent`, `FumbleEvent`,
  `HazardRollEvent`) and an attack's outcome tables. Nothing is hurt or healed and no readout is shown yet.
- `land()` applies it and shows the readout, with no dice of its own, so the result is the one rolled. A save's
  resistances, armor and the global multiplier count as they stand when it lands. It lands once; a second
  `land()` throws `IllegalStateException`.
- A roll you never land does nothing more: drop it when the target is gone by the time it would arrive.
- The `perform` calls are `roll...(...).land()`.

Fine-grained helpers are also available: `savingThrow(target, saveBonus, dc)` (and
`savingThrow(target, saveBonus, dc, RollMode)` to roll the save with advantage/disadvantage),
`fireOutcomes(attacker, target, result, damageDice, weapon)`, and
`sendRollFeedback(attacker, target, payload)`.

### Roll detail (how a roll was made)

Every d20 result carries a `RollDetail` describing **how** it was rolled, not just what it landed on:

```java
public record RollDetail(RollMode mode, int kept, OptionalInt dropped)
```

- `mode` — `NORMAL` / `ADVANTAGE` / `DISADVANTAGE`.
- `kept` — the face the check resolved on. Always equal to the result's `natural`.
- `dropped` — the other face when two dice were rolled; **empty** under `NORMAL`, which rolls one
  die and drops nothing. `hasTwoDice()` is the convenience test.

It is on every result, and on both sides of a contest (each side rolls under its own mode):

| Result | Accessor |
|--------|----------|
| `AttackResult` | `roll()` |
| `SaveResult` | `roll()` |
| `ContestResult` | `initiatorRoll()`, `opponentRoll()` |
| `RollFeedbackPayload` | `roll()` (from `rollMode()` + `natural()` + `droppedNatural()`) |
| `SaveFeedbackPayload` | `roll()` |

Reading both dice off an advantage attack to render your own presentation:

```java
AttackContext ctx = AttackContext.melee(source, weapon).withMode(RollMode.ADVANTAGE);
AttackResult result = RollService.performAttack(attacker, target, ctx);

RollDetail roll = result.roll();
if (roll.hasTwoDice()) {
    // e.g. "advantage: 7 / 18, kept 18"
    animateTwoDice(roll.dropped().getAsInt(), roll.kept(), roll.mode());
} else {
    animateOneDie(roll.kept());
}
```

`RollDetail.normal(face)` builds the plain one-die case, which is also what the pre-0.2.6
constructors of `AttackResult`/`SaveResult`/`ContestResult` default to — existing callers are
unaffected.

### Detecting driven damage

`RollService.isDrivenDamage(target)` tells you whether the hurt **currently being applied** to
`target` is a Critfall-driven attack — the damage from `performAttack` — as opposed to real-time
vanilla or other-mod damage. Query it from inside your own loader damage listener to exempt
Critfall's driven attacks from your handling (e.g. a participant-damage cancel that should not fire
on your own driven swings). It is `true` only during the driven `hurt`, on the entity taking it,
and `false` everywhere else.

```java
// NeoForge, inside a LivingIncomingDamageEvent listener:
if (RollService.isDrivenDamage(event.getEntity())) {
    return; // Critfall (or our orchestrator via Critfall) owns this hit — don't cancel it
}
```

Prefer this over inspecting the `DamageSource` or Critfall internals: it is the supported signal and
is covered by the semver promise. `CombatInteractionEvent` does **not** fire for driven damage (see
below), so a damage listener is the right place to distinguish it.

### Contested checks

`RollService.contest(initiator, opponent, ContestContext)` resolves a D&D 5e **opposed roll** — two
entities rolling against each other (Stealth vs Perception, Athletics vs Athletics for a shove or
grapple). Each side rolls a d20 under its own roll mode, adds its bonus, and the higher total wins.

```java
ContestContext ctx = ContestContext.of(stealthBonus, perceptionBonus)   // per-side bonuses
        .withInitiatorMode(RollMode.ADVANTAGE);                          // per-side advantage/disadvantage
ContestResult result = RollService.contest(hider, seeker, ctx);

if (result.winner() == ContestSide.INITIATOR) {   // == result.initiatorWins()
    // the hider stays hidden
}
```

`ContestResult` carries both sides' data for presentation: `initiatorNatural()`, `initiatorTotal()`,
`opponentNatural()`, `opponentTotal()`, plus `winner()` (`ContestSide.INITIATOR`/`OPPONENT`) and the
convenience `initiatorWins()`.

**Tie rule.** Ties go to the **opponent** — 5e's default: the initiator's check *fails* on a tie. This
is exactly `initiatorTotal() > opponentTotal()` deciding `initiatorWins()`. A consumer that wants the
opposite convention compares the two totals from the result itself; Critfall does not gate this behind
a config flag.

**Roll mode per side.** `initiatorMode`/`opponentMode` reuse the normal d20 mechanism
(`NORMAL`/`ADVANTAGE`/`DISADVANTAGE`) independently for each side. The **initiator rolls first**, so a
scripted roller (the [RNG seam](#deterministic-testing-the-rng-seam)) scripts the initiator's die
faces before the opponent's.

**Bonuses are caller-supplied.** `ContestContext` carries `initiatorBonus`/`opponentBonus`; the
consumer decides what a "Stealth" or "Athletics" bonus means. Critfall stays a dice engine and does
**not** model skills or ability scores — building a 5e skill system is out of scope (a design decision
for a separate project). The `initiator`/`opponent` entities are part of the signature for identity and
forward compatibility: a future data-driven per-entity named-modifier map (packs giving a mob a
`"stealth"`/`"athletics"` bonus) could read them without a breaking signature change. That richer option
is **future work**; today, supply the bonuses yourself.

**Feedback.** Contests do not emit a Critfall feedback readout — the attack-shaped
`RollFeedbackPayload` (outcome / AC / damage / dice) does not fit an opposed roll, and different
contests (Stealth vs Perception, a shove) want different presentation. Consumers present the result
themselves from the `ContestResult` fields (both naturals, both totals, and each side's
[roll detail](#roll-detail-how-a-roll-was-made) are exposed for exactly this).

#### Hazards

Since 0.2.13 damage with no living attacker (a trap, a gas cloud, a falling block) rolls through
Critfall too. Both calls roll on the combat roller (so the [RNG seam](#deterministic-testing-the-rng-seam)
forces them), apply the damage, and show the readout to the target.

**Hazard save.** The target rolls a saving throw; a fail takes the rolled damage, a success half
(rounded down) or none.

```java
HazardSave spikes = HazardSave.of(
                "critfall_depths.trap.spikes",       // label: a translation key, or plain text
                DamageTypes.CACTUS,                  // damage type
                ModifierProvider.DEXTERITY_SAVE,     // the save, by ability
                13,                                  // DC
                DiceExpression.parse("2d6"))         // damage
        .withOnSuccess(SuccessDamage.NONE)           // default HALF
        .withMode(RollMode.DISADVANTAGE)             // default NORMAL
        .withId(ResourceLocation.parse("critfall_depths:trap/spikes"));  // optional, since 0.2.14
HazardSaveResult result = RollService.performHazardSave(player, spikes);
result.saved(); result.damage(); result.save();      // save() is the SaveResult
```

**A save with no damage** (since 0.2.14) only decides an effect, such as poisoned on a fail. Give it
`HazardSave.NO_DAMAGE` (a flat `0`): a failed save deals 0 instead of the usual minimum of 1, and the
readout shows no dice. Apply the effect yourself from `result.saved()`.

```java
HazardSave needle = HazardSave.of("critfall_depths.trap.needle", DamageTypes.MAGIC,
        ModifierProvider.CONSTITUTION_SAVE, 13, HazardSave.NO_DAMAGE);
if (!RollService.performHazardSave(player, needle).saved()) {
    player.addEffect(new MobEffectInstance(MobEffects.POISON, 200));
}
// Poison needle: CON save d20 5+0=5 vs DC 13 — FAILED
```

**Hazard attack.** The hazard rolls d20 plus its bonus against the target's AC.

```java
HazardAttack darts = HazardAttack.of("critfall_depths.trap.darts", DamageTypes.ARROW, 5, DiceExpression.parse("1d4"))
        .withMode(RollMode.ADVANTAGE);
AttackResult result = RollService.performHazardAttack(player, darts);
```

- **Save bonus:** the [modifier provider](#modifier-provider)'s `saveModifier(target, saveKey)`, else the
  target's `save_bonus` (`0` without one). `saveKey` names the ability: `ModifierProvider.STRENGTH_SAVE`,
  `DEXTERITY_SAVE`, `CONSTITUTION_SAVE`, `INTELLIGENCE_SAVE`, `WISDOM_SAVE`, `CHARISMA_SAVE`
  (`"critfall:strength"` ...), or your own key. With Checks, map the key to an ability in its
  `save_abilities`, e.g. `"critfall:dexterity": "dex"`.
- **AC:** the target's AC as Critfall computes it, plus the provider's `acModifier(target, null)`, then
  since 0.2.20 each [AC source](#ac-sources). The attacker is `null` for a hazard.
- **Advantage and disadvantage:** `withMode` is the hazard's own source, and
  [`HazardRollEvent`](#hazardrollevent--adjusting-hazard-rolls) listeners add theirs before the d20;
  Critfall combines them the 5e way. Both dice show in the result's `roll()` and the readout.
- **Id** (since 0.2.14): `withId(ResourceLocation)` names the hazard for
  [`HazardRollEvent`](#hazardrollevent--adjusting-hazard-rolls) listeners (`event.id()`), so they can
  match a hazard without parsing its label. Optional: without one, `id()` is empty and nothing else
  changes. The id is not shown in the readout.
- **Source** (since 0.2.19): `HazardSave.withSource(Entity)` names who set the hazard off, such as a breath
  attack or a barrel a player lit. The rolls stay the hazard's, but the hurt comes from the source, both as
  the direct and the causing entity, like a player's attack: the source gets the kill, a player's kill drops
  experience and counts for player only loot, and a mob hurt by it turns on them. A player target is
  protected by the server's PvP and team rules as against any player's attack; the result still reports the
  rolled damage. The death message is the damage type's `death.attack.<id>` with the source as `%2$s`, so
  pick a type that names the attacker, such as `DamageTypes.PLAYER_EXPLOSION`. Without a source, `source()`
  is empty and nothing changes. A `HazardAttack` has no source yet.

  ```java
  HazardSave breath = HazardSave.of("Fire breath", DamageTypes.FIREBALL,
          ModifierProvider.DEXTERITY_SAVE, 13, DiceExpression.parse("2d6")).withSource(player);
  RollService.performHazardSave(target, breath);
  ```
- **One damage roll for an area** (since 0.2.20): `HazardSave.withRolledDamage(RollResult)` takes a roll
  you made instead of rolling the damage again, so every creature in an area takes the same roll (the 5e
  rule for a Fireball), each with its own save. A failed save takes the roll's total (at least 1), a success
  half or none, each after its own resistances. Roll the hazard's own dice: the readout names them.
  Without it each target rolls its own damage, as before.

  ```java
  DiceExpression dice = DiceExpression.parse("8d6");
  HazardSave fireball = HazardSave.of("spell.critfall_spells.fireball", fireType,
                  ModifierProvider.DEXTERITY_SAVE, dc, dice)
          .withSource(caster)
          .withRolledDamage(RollService.roll(dice));
  for (LivingEntity target : inTheArea) {
      RollService.performHazardSave(target, fireball);   // Fireball: DEX save d20 8+2=10 vs DC 15 — FAILED 8d6 = 28
  }
  ```
- **Bonuses and rerolls** (since 0.2.14): listeners can `addBonus(int)` to the save or attack total and
  `rerollOnes()`; see [`HazardRollEvent`](#hazardrollevent--adjusting-hazard-rolls).
- **Crits and fumbles:** a natural 20 hits and uses the server's crit rule (`crits.rule`); a natural 1
  is a plain miss. A hazard cannot fumble, and has no outcome tables.
- **Damage:** a failed save or a hit deals at least 1 before resistances, unless the hazard's damage is
  `HazardSave.NO_DAMAGE` (a flat `0`, since 0.2.14), which deals 0. `dealsDamage()` on either record
  tells which. The target profile's
  `damage_modifiers` for the damage type and `balance.global_damage_multiplier` apply. Then vanilla armor
  reduces it, as it does a driven attack's (since 0.2.18), unless `balance.disable_vanilla_armor_reduction`
  is on; Resistance and absorption apply too. The dice roll even with `damage_dice` off: a hazard has no
  vanilla amount. `HazardSaveResult.damage()` and the attack's `AttackResult.damage()` are what Critfall
  applied, before armor; the readout shows the same.
- **The hurt** is driven damage: it skips the target's hurt cooldown, never re-rolls, and
  [`isDrivenDamage`](#detecting-driven-damage) is `true` during it. Hazards fire
  [`HazardRollEvent`](#hazardrollevent--adjusting-hazard-rolls) and no attack events
  (`PreAttackRollEvent`, `PostAttackRollEvent`, `CritEvent`, `FumbleEvent`, `CombatInteractionEvent`):
  those describe one entity attacking another, and their listeners may expect an attacker.
- **The damage type** must be registered (`minecraft:` or a datapack's); it decides resistances and the
  death message.
- **Readout,** to the target when it is a player, unless `roll_visibility` is `off`:
  `Spike trap: DEX save d20 8+2=10 vs DC 13 — FAILED 2d6 = 7`, `... — SAVED, half damage 3`,
  `Dart trap: d20 15+5=20 vs AC 14 — HIT 1d4 = 3`. Since 0.2.14 a save names its save key
  (`DEX save`); see [save names](#save-names).

### Healing

Since 0.2.20 a heal rolls on the combat roller and shows a readout, as a hit does:

```java
HealResult heal = RollService.performHeal(caster, target, "spell.critfall_spells.cure_wounds",
        DiceExpression.parse("2d8+3"));
heal.roll();     // the RollResult
heal.healed();   // the health the target actually gained
// Cure Wounds: 2d8+3 = 12 healed
```

- **The heal** goes through vanilla's `heal`: it stops at the target's maximum health and does nothing to a
  dead target. On NeoForge it fires `LivingHealEvent`, so another mod can change or stop it. A roll below 0
  heals nothing.
- **Readout,** to the healer when it is a player, and to the target too under `roll_visibility: everyone`
  (once when they are the same), unless `roll_visibility` is `off`. When the target gained less than the
  roll, the readout shows both: `Cure Wounds: 2d8+3 = 12 → 5 healed`. The label is a translation key, or
  plain text; `""` for none. It rides its own optional channel, `critfall:heal_feedback`; a client without
  it gets the same text on the action bar.
- `healer` may be the target itself. The healing is not scaled by `balance.global_damage_multiplier`.

### Damage with no roll to hit

Since 0.2.22 a creature can deal damage that never misses, as Magic Missile does:

```java
DamageResult hit = RollService.performDamage(caster, target, "spell.critfall_spells.magic_missile",
        DiceExpression.parse("3d4+3"), forceDamageType);
hit.roll();     // the RollResult
hit.damage();   // what Critfall applied
// Magic Missile: 3d4+3 = 9 damage
```

- **The damage** is at least 1, then the target's resistances, immunities and vulnerabilities by damage type
  and `balance.global_damage_multiplier`, as a hazard save's is. It hurts as a driven attack does, credited
  to the attacker: no d20, no re-roll, and armor reduces it unless `balance.disable_vanilla_armor_reduction`
  is on. It fires no attack events and no outcome tables, and starts no combat interaction.
- **Readout,** to the attacker when it is a player, and to the target too under `roll_visibility: everyone`,
  unless `roll_visibility` is `off`. When the target lost a different amount, the readout shows both:
  `Magic Missile: 3d4+3 = 9 → 4 damage`. It rides its own optional channel, `critfall:damage_feedback`; a
  client without it gets the same text on the action bar.
- `rollDamage` is the two step form: the dice now, the damage and the readout on `land()`.

## `AttackContext` and `AttackDelivery`

`AttackContext` bundles the delivery method, the damage source, the weapon stack, the roll mode, and
optional overrides. Factories: `AttackContext.melee/projectile/thrown/spell(source, weapon)`.
Wither methods return a copy: `withMode(RollMode)`, `withAttackBonus(int)`, `withDamageDice(...)`,
`withDefenderAcBonus(int)` (see below), and since 0.2.20 `withLabel(String)`.

#### Label

`withLabel(String)` names a driven attack in its readout, so a spell cast through a held wand reads as the
spell: `Fire Bolt: d20 13+5=18 vs AC 12 — HIT 1d10 = 6`. A translation key, or plain text (shown as is when
no translation exists); `""`, the default, for none. Only `performAttack` sends a readout, so only it shows the
label; listeners can read it from the event's `context().label()`. The label is on the wire as
`RollFeedbackPayload.label()`, and `RollFeedbackPayload.withLabel(String)` adds one to a payload you send
yourself with `sendRollFeedback`.

#### Defender AC modifier

`withDefenderAcBonus(int)` applies a situational modifier to the **defender's** AC for this one
attack — cover, prone-at-range, magical protection, or a penalty like flanked/restrained. It is the
honest way to express "this target is harder (or easier) to hit for this attack", rather than a
negative attacker bonus: the two are numerically identical but a negative `withAttackBonus` misreports
a defended target as a weakened attacker in events, feedback, and any consumer inspecting the result.

```java
AttackContext ctx = AttackContext.projectile(source, bow)
        .withDefenderAcBonus(5);   // target is behind half cover
AttackResult result = RollService.performAttack(archer, target, ctx);
// result.baseArmorClass() == target's own AC, result.defenderAcBonus() == 5,
// result.armorClass()     == the effective AC the d20 was compared against.  "AC 14 (+5)"
```

- **Per-attack and non-persistent.** It affects only this `attackRoll`/`performAttack` call; it never
  mutates the entity's profile or carries over to the next attack.
- **Effective AC** for the roll is `RollService.effectiveEntity(target).armorClass() + defenderAcBonus`,
  plus a [modifier provider](#modifier-provider)'s `acModifier` when it gives one, and since 0.2.20 every
  [AC source](#ac-sources). All apply.
- **Negatives are allowed** (situational penalties); the value is not clamped.
- **Defaults to `0`** — existing callers that never call it are unaffected, byte for byte.
- **Interaction with the roll.** The modifier shifts the to-hit *threshold* only; it is independent of
  advantage/disadvantage, which choose the kept d20 face. Crit and fumble are natural-based (a natural
  20 still hits and crits, a natural 1 still misses and can fumble) and so are unaffected by it.
- **Feedback.** Since 0.2.6 the split reaches the wire: `RollFeedbackPayload.defenderAcBonus()` and
  `baseArmorClass()` mirror the result, and Critfall's own readout renders `vs AC 17 (10+7)` when a
  modifier applied (and the plain `vs AC 17` when none did).

`AttackDelivery` is `MELEE | PROJECTILE | THROWN | SPELL`. It disambiguates hybrid items (issue #9):
the delivery is threaded through item-profile and flavor-pool resolution, so a profile/pool with a
`"delivery"` restriction (see docs/datapack-formats.md) only matches attacks delivered that way — a
`THROWN` trident picks the thrown dice and flavor lines, a `MELEE` stab the melee ones. It also
selects the entity profile's ranged vs melee dice: `isRanged()` is true for `PROJECTILE`/`THROWN`.
The automatic pipeline classifies a projectile that is its own launcher (tridents, snowball-likes,
modded throwing weapons that record themselves as the firing weapon) as `THROWN`.

### Modifier provider

Since 0.2.7 another mod can supply the modifiers on Critfall's attack, damage and save rolls without
Critfall depending on it. Since 0.2.8 the damage modifier is added to Critfall's damage dice; in 0.2.7 it
replaced their flat part. Since 0.2.10 it can also add to the defender's AC. Register one `ModifierProvider`, server-side, e.g. at mod construction:

```java
RollService.registerModifierProvider(new ModifierProvider() {
    @Override
    public OptionalInt attackModifier(LivingEntity attacker, LivingEntity target, AttackDelivery delivery) {
        return attacker instanceof Player p ? OptionalInt.of(myToHit(p, delivery.isRanged())) : OptionalInt.empty();
    }
});
```

| Method | Asked for | Effect |
|--------|-----------|--------|
| `attackModifier(attacker, target, delivery)` | every attack roll (melee, projectile, thrown, spell) | **replaces** the to-hit bonus (spell/entity profile `attack_bonus`, else derived) |
| `damageModifier(attacker, delivery)` | every damage roll, including a save spell's | **adds** to Critfall's own damage dice (`DiceExpression.plusModifier`): `1d8+2` with `5` rolls `1d8+7`, with `0` rolls `1d8+2`. A dice-less amount (the derived flat `1`) is left as is |
| `saveModifier(entity, saveKey)` | every saving throw | **replaces** the target's `save_bonus` (else `0`) |
| `acModifier(defender, attacker)` | every attack roll (melee, projectile, thrown, spell), real-time and driven | **adds** to the defender's AC (entity profile `armor_class`, else derived from armor and toughness): AC `10` with `2` is AC `12`, with `-1` AC `9`. Since 0.2.10 |

- **Present applies, empty keeps.** Every method defaults to empty, so implement only what you need.
- **Damage is additive.** Critfall's own dice already carry the weapon and the attacker's buffs: an
  item profile with `modifier_from: attack_damage_attribute` adds a flat bonus from the attack-damage
  attribute plus the weapon's enchantment damage against the target (weapon material, the Strength and
  Weakness effects, Sharpness, Smite, Bane of Arthropods) or, for a launcher, from the vanilla
  projectile damage (draw strength, Power). The provided value stacks on top, so those keep counting.
  Return your mod's own bonus, not a total.
- **AC is additive too.** Return what your mod adds to the defender's AC (a DEX bonus, a shield spell),
  not a full AC. It is not clamped, so a negative value can take the AC below 1. It counts in
  `AttackResult.baseArmorClass()`, and `AttackContext.withDefenderAcBonus` stacks on top: a provided `+2`
  on AC 10 with half cover (`+5`) is `vs AC 17 (12+5)`. Saves have no AC and never ask.
- **Bad answers fall back.** A throw, `null`, a damage modifier that takes the dice's constant beyond
  ±1,000,000, or an AC modifier beyond ±1,000,000 uses Critfall's own bonus or AC and is logged once per
  provider and roll type.
- **A hit always hurts.** A hit's or crit's rolled damage, and a failed save's, is at least 1, with or
  without a provider. The floor comes before `PostAttackRollEvent`, multipliers and resistances, so a
  listener's `finalDamage(0)` or an immunity still stands.
- **`delivery`**: `delivery.isRanged()` is true for `PROJECTILE`/`THROWN`; spell attacks arrive as
  `SPELL`.
- **Save keys** name where the save is rolled: `ModifierProvider.SPELL_SAVE` (`"critfall:spell"`), the
  save against a `"resolution": "save"` spell profile, and since 0.2.13 the key a
  [hazard save](#hazards) names, usually one of the six ability keys (`ModifierProvider.DEXTERITY_SAVE`
  is `"critfall:dexterity"`).
- **A hazard attack has no attacker:** `acModifier(defender, null)`. A provider that reads the attacker
  must allow `null`; one that throws keeps Critfall's AC and is logged once.
- **Explicit API values win.** `AttackContext.withAttackBonus`, `withDamageDice` and the `saveBonus` of
  `RollService.savingThrow` are never sent to the provider.
- **Events still apply.** `PreAttackRollEvent` starts from the provided attack bonus and can change it;
  `PostAttackRollEvent` still adjusts final damage.
- **One slot.** A second provider replaces the first with a warning. `clearModifierProvider()` empties
  the slot; `modifierProvider()` reads it.
- **Server toggle.** `modifier_providers.enabled: false` in `rules.json` ignores any provider (see
  [rules-config.md](rules-config.md#modifier_providers)).
- **Readouts** show the modifier and AC actually used: `d20 13-5=8 vs AC 10`, `HIT 1d6+5 = 9` (`1d6+1`
  plus 4), `save d20 8+5=13 vs DC 13`, `d20 7+3=10 vs AC 12` (AC 10 plus 2).

### AC sources

Since 0.2.20 any number of mods can add to a defender's AC, beside the one provider slot: a spell, a
blessing, a curse. Register an `ArmorClassSource`, server side:

```java
RollService.addArmorClassSource((defender, attacker, armorClassSoFar) ->
        hasShieldOfFaith(defender) ? 2 : 0);

// A floor: Barkskin's "AC can't be less than 17"
RollService.addArmorClassSource((defender, attacker, armorClassSoFar) ->
        hasBarkskin(defender) ? Math.max(0, 17 - armorClassSoFar) : 0);
```

- **Return what you add,** `0` for nothing, negative to lower the AC (Slow). Not clamped.
- **Order:** Critfall's own AC, then the provider's `acModifier`, then each source in the order added.
  `armorClassSoFar` is the AC before your source, so a floor works whatever else applies.
- **Asked** on every attack roll (melee, projectile, thrown, spell; real time and driven), on every
  [hazard attack](#hazards), and by `RollService.armorClass`. `attacker` is `null` for a hazard attack and
  for `armorClass(defender, null)`. An attack's `withDefenderAcBonus` and a
  [raise after the roll](#postattackrollevent--a-reaction-after-the-roll) come on top and are not in
  `armorClassSoFar`.
- **Not counted** in `effectiveEntity`, `armorClassBreakdown` or `/critfall inspect`'s own AC line: those
  stay Critfall's own, like the provider's modifier. Use `RollService.armorClass` to show the AC with
  everything.
- **Do not call** `RollService.armorClass`, `attackRoll` or anything else that asks the sources from inside
  `add`: it would ask your source again.
- **Bad answers:** a source that throws or answers beyond ±1,000,000 counts as `0` and is logged once.
- **Adding the same source twice** adds it once. `RollService.removeArmorClassSource(source)` takes it out.
- **Server toggle:** `modifier_providers.enabled: false` ignores the sources too.
- **Readouts** show the AC with the sources counted: `d20 12+5=17 vs AC 19`.

## Suppression (`CombatSuppression`)

The per-entity "an orchestrator owns this entity's combat" flag. While an entity is
suppressed, Critfall's automatic real-time interception **stands down** for any attack it is
involved in (as attacker or target) — so an external mod (e.g. the turn-based companion) can drive
combat itself via `performAttack`.

```java
RollService.suppress(entity);          // or CombatSuppression.suppress(uuid)
boolean owned = RollService.isSuppressed(entity);
RollService.release(entity);

Set<UUID> all = CombatSuppression.suppressedUuids();   // read-only view, all mods
```

Suppression is in-memory and transient: Critfall clears it internally on server stop.

`suppressedUuids()` is an unmodifiable live view of every suppressed UUID — useful as a global
leak check in tests (assert it is empty once your encounter has released everything).

**Test scope only:** `clearAllForTesting()` (was `clear()`) wipes every mod's suppressions at
once. Never call it in production — release per entity instead.

## Events (`studio.modroll.critfall.api.event`)

Register listeners on `CritfallEvents`. Both the automatic pipeline and `RollService` fire through
it, so a listener sees **every** attack from either path. A listener that throws is caught and logged
— one bad listener cannot break combat.

| Event | When | Listener can |
|-------|------|--------------|
| `CombatInteractionEvent` | a damaging combat interaction is detected, before everything else (since 0.2.2) | observe |
| `PreAttackRollEvent`  | before the d20 | change `attackBonus`, force `mode` (advantage/disadvantage), or `cancel()`; since 0.2.14 also `grantAdvantage()`, `imposeDisadvantage()`, `addBonus(int)`, `rerollOnes()`; since 0.2.24 `damageDice(DiceExpression)` and `addDamage(label, dice, type)`; since 0.2.25 `critOnHit()` |
| `PostAttackRollEvent` | after resolving, before damage | change `finalDamage`, or `veto()`; since 0.2.20 also `raiseArmorClass(int)` |
| `FumbleEvent`         | outcome is a fumble | observe |
| `CritEvent`           | outcome is a crit | observe |
| `HazardRollEvent`     | before the d20 of a [hazard](#hazards) save or attack (since 0.2.13) | `grantAdvantage()`, `imposeDisadvantage()`; since 0.2.14 also `addBonus(int)`, `rerollOnes()`; since 0.2.25 `failSave()` |

```java
import studio.modroll.critfall.api.*;
import studio.modroll.critfall.api.event.*;
import studio.modroll.critfall.api.dice.RollMode;
import studio.modroll.critfall.api.combat.AttackOutcome;

// Grant advantage when the attacker is sneaking (since 0.2.14; before, event.mode(RollMode.ADVANTAGE)):
CritfallEvents.onPreAttackRoll(event -> {
    if (event.attacker() != null && event.attacker().isCrouching()) {
        event.grantAdvantage();
    }
});

// Halve all crit damage:
CritfallEvents.onPostAttackRoll(event -> {
    if (event.result().outcome() == AttackOutcome.CRIT) {
        event.finalDamage(event.finalDamage() / 2);
    }
});
```

On the automatic pipeline `PreAttackRollEvent.mode()` starts as `NORMAL`, or as `ADVANTAGE` for a
player's jump attack (`advantage_sources.jump_attack`, since 0.2.9). For a jump attack, a listener
that sets `DISADVANTAGE` gets a normal roll (5e: advantage and disadvantage cancel), and one that sets
`NORMAL` clears the advantage. Driven attacks (`performAttack`/`attackRoll`) start from the
`AttackContext` mode, and the mode a listener sets is the mode rolled.

### `PreAttackRollEvent` — advantage, bonuses and rerolls

Since 0.2.14 attack rolls take the same sources as [`HazardRollEvent`](#hazardrollevent--adjusting-hazard-rolls),
so add-ons no longer combine advantage and disadvantage themselves.

```java
CritfallEvents.onPreAttackRoll(event -> {
    if (isFlanking(event.attacker(), event.target())) event.grantAdvantage();
    if (isBlinded(event.attacker())) event.imposeDisadvantage();   // with the flank: a normal roll
    if (isBlessed(event.attacker())) event.addBonus(2);
    if (isHalfling(event.attacker())) event.rerollOnes();
});
```

- **`grantAdvantage()`** and **`imposeDisadvantage()`** add a source, combined the 5e way (the table
  under [`HazardRollEvent`](#hazardrollevent--adjusting-hazard-rolls)): several advantages count as one,
  and any advantage with any disadvantage rolls normally. The attack's starting mode (the
  `AttackContext` mode, or a jump attack's advantage) counts as one source.
- **`mode()`** reads the combined result of every source so far.
- **`mode(RollMode)`** still replaces the mode, as before 0.2.14: it drops every source so far, and
  `mode()` then reads the value set. Sources later listeners add combine with it. A listener that only
  ever uses `mode(...)` behaves exactly as it did.
- **`addBonus(int)`** adds to `attackBonus()`; several add up, and a negative amount is a penalty.
  `attackBonus(int)` still replaces the whole bonus, including what `addBonus` added. The bonus is part
  of the attack total, so the readout's modifier shows it: `d20 5+7=12 vs AC 10` for a +3 attacker with
  `addBonus(4)`.
- **`rerollOnes()`** is the halfling's Luck: a natural 1 on the attack d20 is rolled again once, and the
  new roll stands, even another 1. Under advantage or disadvantage it happens when the kept die is a 1,
  and only that die rolls again (advantage with 1 and 1, disadvantage with 1 and 15). The new face is
  what the result and readout show, and what the fumble rules see: only a reroll that lands on 1 again
  can fumble.
  `rerollsOnes()` reads whether any listener asked. It is not a general reroll: other faces and the
  damage dice never reroll.

### `PreAttackRollEvent` — damage dice and added damage

Since 0.2.24 a listener can change what a hit deals, on either path:

```java
CritfallEvents.onPreAttackRoll(event -> {
    if (isEnchantedStaff(event.context().weapon())) {
        event.damageDice(DiceExpression.parse("1d8+3"));             // replaces the staff's dice
    }
    if (isMagicWeapon(event.context().weapon())) {
        event.damageDice(event.damageDice().plusModifier(1));        // +1 to damage
    }
    if (isSmiting(event.attacker())) {
        event.addDamage("spell.example.smite", DiceExpression.parse("2d8"), RADIANT);
    }
});
```

- **`damageDice()`** reads the dice a hit will roll, the provider's modifier included, as earlier listeners
  left them. **`damageDice(DiceExpression)`** replaces them whole. The crit rule, the readout
  (`HIT 1d8+3 = 7`) and the outcome tables use the new dice. With `damage_dice` off a hit deals the vanilla
  amount, so the dice change nothing.
- **`addDamage(label, dice, type)`** adds damage of its own type. It is rolled only when the attack hits, by
  the crit rule on a crit, and even with `damage_dice` off. It is dealt right after the hit, as a hurt of
  `type` from the attacker, so the target's resistances to that type and the global multiplier apply. Each
  shows its own readout line, as damage with no roll to hit does: `Divine Smite: 2d8 = 9 damage`. A target
  the hit killed takes none. Dry run adds nothing. `extraDamage()` lists what listeners added.
- **`critOnHit()`** (since 0.2.25) makes a hit a crit whatever the d20 shows, as a hit on a paralyzed creature
  from close by: the crit rule rolls its damage and `CritEvent` fires. A miss stays a miss, and with crits off a
  hit stays a hit. `critsOnHit()` reads it.

A canceled `PreAttackRollEvent` means the attack does not happen (no damage, no outcome tables).
A vetoed `PostAttackRollEvent` means it resolved but applies no damage and runs no outcome tables.

### `PostAttackRollEvent` — a reaction after the roll

Since 0.2.20 a listener can raise the AC the roll already made is measured against, as Shield does: the
attacker rolled, the defender reacts.

```java
CritfallEvents.onPostAttackRoll(event -> {
    AttackResult roll = event.result();
    boolean shieldHelps = roll.isHit() && roll.natural() != 20 && roll.attackTotal() < roll.armorClass() + 5;
    if (shieldHelps && hasShieldReady(event.target())) {
        event.raiseArmorClass(5);   // d20 13+3=16 vs AC 19 (14+5) — MISS
    }
});
```

- A hit the new AC is above becomes a `MISS`: no damage, `finalDamage()` drops to `0`, and no crit event
  or crit outcome. A natural 20 still hits while `crits.nat20_always_hits` is on.
- `result()` shows the change at once, to this listener and every one after it, so a second reaction sees
  the miss. The raise counts in `armorClass()` and `defenderAcBonus()`, so `baseArmorClass()` stays the
  defender's own AC and the readout shows the split: `vs AC 19 (14+5)`.
- Several raises add up. A negative amount throws; raising a miss only raises the AC shown.
- It works on every attack: a player's or a mob's real time hit, and `attackRoll` and `performAttack`.
  Hazard attacks fire no `PostAttackRollEvent`.

### `HazardRollEvent` — adjusting hazard rolls

Since 0.2.13, fired before the d20 of every `performHazardSave` and `performHazardAttack`. Hazards have no
attacker, so they never fire the attack events above, and a listener there never sees a missing attacker.
This is where an add-on adjusts them: a species trait with advantage on saves against poison, a cursed
item with disadvantage on DEX saves.

```java
CritfallEvents.onHazardRoll(event -> {
    boolean poisonSave = event.save().map(HazardSave::saveKey)
                    .filter(ModifierProvider.CONSTITUTION_SAVE::equals).isPresent()
            && event.damageType() == myPoisonDamageType;
    if (poisonSave && hasPoisonResilience(event.target())) {
        event.grantAdvantage();
    }
});

CritfallEvents.onHazardRoll(event -> {
    if (event.save().map(HazardSave::saveKey).filter(ModifierProvider.DEXTERITY_SAVE::equals).isPresent()
            && isCursed(event.target())) {
        event.imposeDisadvantage();   // with the advantage above on the same save: a normal roll
    }
});
```

**Carries** `target()` (the entity saving or being attacked), `kind()` (`SAVE` or `ATTACK`), `save()` or
`attack()` (the `HazardSave` or `HazardAttack`, the other empty), `damageType()`, `label()`, `mode()`, and
since 0.2.14 `id()`: the hazard's [id](#hazards), empty when it has none.

```java
ResourceLocation POISON_NEEDLE = ResourceLocation.parse("critfall_depths:trap/poison_needle");
CritfallEvents.onHazardRoll(event -> {
    if (event.id().filter(POISON_NEEDLE::equals).isPresent() && hasPoisonResilience(event.target())) {
        event.grantAdvantage();
    }
});
```

- **`grantAdvantage()`** and **`imposeDisadvantage()`** add a source. Listeners never set the mode
  directly, so one add-on cannot overwrite another's. Critfall combines the sources the 5e way:

  | Sources | Roll |
  |---------|------|
  | none | normal |
  | advantage only (any number) | advantage |
  | disadvantage only (any number) | disadvantage |
  | at least one of each | normal |

  Several advantages count as one, so two advantages and one disadvantage still roll normally.
- **The hazard's own mode is a source too:** `withMode(RollMode.DISADVANTAGE)` plus a listener's
  `grantAdvantage()` rolls normally.
- **`mode()`** reads the combined result of every source so far: the hazard's own and earlier
  listeners'. After the last listener it is the mode the d20 rolls with.
- **`addBonus(int)`** (since 0.2.14) adds to the save total (on top of the save bonus) or the attack total
  (on top of the hazard's attack bonus). Several add up, and a negative amount is a penalty; `bonus()`
  reads the sum. It is part of the total, so the readout's modifier shows it: `DEX save d20 10+3=13`.
- **`rerollOnes()`** (since 0.2.14) rerolls a natural 1 once, exactly as on
  [`PreAttackRollEvent`](#preattackrollevent--advantage-bonuses-and-rerolls); `rerollsOnes()` reads it.
- **`failSave()`** (since 0.2.25) fails a save without a roll, as a paralyzed creature's Dexterity save. No d20
  is rolled; a damaging hazard still rolls its damage. The `SaveResult` has natural 0 and `rolled()` false, and
  the readout reads `Spike trap: DEX save — FAILED (automatic) 2d6 = 7`. A hazard attack ignores it;
  `failsSave()` reads it. The readout rides `critfall:check_feedback_v3`, so an older client gets the action bar.
- Everything else is read-only: the DC, save key, attack bonus and damage come from the hazard itself.
- A listener that throws is caught and logged; the sources other listeners added still count.
- Fires once per hazard roll, server-side, before any die is rolled.

### `CombatInteractionEvent` — detecting combat

The supported "combat started" signal: it fires whenever one living entity damages another, so an
orchestrator never needs to touch the raw loader damage events.

```java
CritfallEvents.onCombatInteraction(event -> {
    if (!encounter.isRunning()) {
        encounter.start(event.attacker(), event.target());
    }
});
```

**Fires:**

- Server-side, on both loaders at the same point: after the game's invulnerability checks, before
  mitigation.
- Before everything Critfall does with the damage — so it *always* fires, even when the damage is
  then cancelled (miss, fumble, listener cancel/veto), exempt or always-hits, a vanilla
  passthrough, dry-run, disabled in rules, zero damage, or between suppressed entities (so you can
  see a new mob join an encounter you already own).
- Once per damage event — every swing, every projectile impact. Debounce in the listener if you
  need "a fight began" semantics.

**Never fires for:**

- Environmental damage (no living attacker).
- Damage you apply yourself via `RollService.performAttack`.
- Damage dealt by Critfall's own outcome effects.

**Carries** `attacker()`, `target()`, `source()` (the raw `DamageSource`), and `delivery()`
(`AttackDelivery`, classified like the roll pipeline).

**Observe-only.** Firing changes nothing about combat resolution. Order per damage event:
`CombatInteractionEvent` → `PreAttackRollEvent` → d20 → `PostAttackRollEvent` →
`CritEvent`/`FumbleEvent`.

## Feedback

API consumers emit the same packets the internal pipeline does via
`RollService.sendRollFeedback(attacker, target, payload)` with an
`api.feedback.RollFeedbackPayload`; headless contexts keep the no-op default sink.

### Save and check readouts

Since 0.2.13 an add-on shows its own save or check in Critfall's readout instead of building one.
Roll it however you like (`RollService.savingThrow`, Checks), then:

```java
SaveResult perception = ChecksApi.check(player, perceptionSkill, 15).result();
RollService.sendCheckFeedback(player, CheckFeedbackPayload.check("Perception", perception));
// Perception: check d20 14+3=17 vs DC 15 — SUCCESS

SaveResult save = RollService.savingThrow(player, 2, 13);
RollService.sendCheckFeedback(player, CheckFeedbackPayload.save("Pressure plate", save));
// Pressure plate: save d20 12+2=14 vs DC 13 — SAVED
```

- **Who sees it:** `roller`, when it is a player, unless `roll_visibility` is `off`.
- **Label:** a translation key, or plain text (shown as is when no translation exists); `""` for none.
- **Advantage/disadvantage** show both dice, from the `SaveResult`'s `roll()`.
- `CheckFeedbackPayload` has a `kind` (`SAVE`, `CHECK`, `ATTACK`); the hazard calls send the same
  payload with their damage. Build one by hand for anything the factories do not cover.
- It rides its own optional channel, `critfall:check_feedback_v3` (`check_feedback_v2` from 0.2.14,
  `critfall:check_feedback` in 0.2.13).
  A client without it (vanilla, or an older Critfall) gets the same text on the action bar, rendered
  server-side.

#### Hidden checks

Since 0.2.14 `CheckFeedbackPayload.hiddenCheck(label, result)` shows a check whose outcome the caller
keeps to itself, such as a search: the roll and total, with no DC and no SUCCESS or FAILED.

```java
SaveResult search = ChecksApi.check(player, investigation, 15).result();
RollService.sendCheckFeedback(player, CheckFeedbackPayload.hiddenCheck("Search", search));
// Search: check d20 14+3=17
```

The payload itself carries no DC and no success (`dc()` is `0`, `success()` is `false`,
`outcomeHidden()` is `true`), so a modified client cannot read them either. Advantage still shows both
dice.

#### Save names

Since 0.2.14 a save readout can name the save: `CheckFeedbackPayload.save(label, saveKey, result)`
(or `withSaveKey(key)` on any payload) gives `Trap: DEX save d20 8+2=10 vs DC 13 — FAILED`. Hazard saves
always name theirs. `save(label, result)` without a key reads `save`, as before.

The name is the lang key `critfall.save.<namespace>.<path>` of the save key, so `"critfall:dexterity"`
uses `critfall.save.critfall.dexterity`. Critfall ships names for its own keys:

| Save key | Name |
|----------|------|
| `ModifierProvider.STRENGTH_SAVE` ... `CHARISMA_SAVE` | `STR save`, `DEX save`, `CON save`, `INT save`, `WIS save`, `CHA save` |
| `ModifierProvider.SPELL_SAVE` | `Spell save` |

An add-on with its own keys adds lang entries for them, such as `"critfall.save.checks.luck": "Luck save"`
for `"checks:luck"`. A key with no lang entry shows the key itself: `Trap: checks:luck d20 8+2=10 ...`.

## KubeJS

Critfall does **not** depend on KubeJS, and there is no separate KubeJS module. Modern KubeJS
exposes public Java classes to scripts directly, so a **server script** calls the API above with
`Java.loadClass(...)`. See runnable examples in [`/examples/kubejs/`](../examples/README.md).

Because there are no separate bindings, everything above is available to scripts as soon as Critfall
has it, including the 0.2.14 additions: `grantAdvantage()`, `imposeDisadvantage()`, `addBonus(n)` and
`rerollOnes()` on both events, `event.id()` on `HazardRollEvent`, `HazardSave.NO_DAMAGE`, `withId(...)`,
and `CheckFeedbackPayload.hiddenCheck(...)`.
