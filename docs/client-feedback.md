# Client feedback (M6)

Critfall's combat resolves entirely on the server. The client feedback module renders that result —
roll readout, narrative flavor lines, sounds, particles — and is **fully optional**: the server works
with vanilla / non-Critfall clients, which fall back to a plain action-bar readout.

## What crosses the wire

Four server→client packets, all registered `optional()` so a client that doesn't understand them is
never disconnected:

- `critfall:roll_feedback_v5` (0.2.20; `_v4` from 0.2.18, `_v3` from 0.2.17, `_v2` from 0.2.15,
  `critfall:roll_feedback` before) — one resolved attack roll:
  outcome, natural d20, attack total, AC, damage, dice notation, an optional flavor-line key, and the
  list of consequences that fired. Since 0.2.6 it also carries the roll mode, the dropped d20 face
  under advantage/disadvantage, and the situational defender-AC modifier (`roll()` and
  `baseArmorClass()` derive from them). Since 0.2.15 it carries the attacker's and the target's names
  for the flavor line's placeholders (`FlavorName`: a mob's type name as its translation key, any
  other name as text). Since 0.2.17 it carries `critMultiplier`, the crit multiplier a hit's dice
  damage carried while Critfall's crits are off (1 otherwise); the readout shows it after the dice,
  `1d8 = 7 ×1.5`, so the number matches the damage dealt. Since 0.2.18 it carries `taken`, the health
  the hit actually took after Resistance, Protection, difficulty and absorption (`TAKEN_UNKNOWN`, -1,
  on a miss, in dry-run, or with damage dice off); the readout shows it after the roll when it differs,
  `1d10+4 = 12 → 7`. Since 0.2.20 it carries the attack's label, which the readout puts first:
  `Fire Bolt: d20 13+5=18 ...`.
- `critfall:save_feedback_v3` (0.2.18; `_v2` from 0.2.15, `critfall:save_feedback` before) — one resolved
  saving throw: natural, total, DC, saved/failed, half/negate, dice, damage, optional flavor key, (0.2.6)
  the same roll mode and dropped face, (0.2.15) the two flavor names, and (0.2.18) `taken`, shown after the
  damage the same way: `FAILED 2d6 = 7 → 3`, `SAVED, half damage 3 → 1.2`.

The 0.2.15 roll and save packets gained fields, so they moved to new channel names, as the check
packet did in 0.2.14, and the 0.2.17, 0.2.18 and 0.2.20 roll packets and the 0.2.18 save packet moved
again for the same reason. A server
only sends a packet on a channel the client has, so an older client gets the action-bar text (which
shows the multiplier and the damage taken too) instead of a packet it cannot read.
- `critfall:check_feedback_v3` (0.2.25; `check_feedback_v2` from 0.2.14, `critfall:check_feedback` in 0.2.13) —
  one labelled save, check, or hazard attack: kind, label, natural, total, DC (or AC), success, crit, roll mode
  and dropped face, the damage dice and amount when it dealt damage, and since 0.2.14 the save key (for the
  save's name) and whether the outcome is hidden (no DC or result shown, and none sent). Since 0.2.25 a natural
  0 is a save that failed without a roll. Add-ons send it through
  `RollService.sendCheckFeedback`; hazards send it too. A client without this channel gets the
  action-bar text instead, so an older Critfall client keeps working: the 0.2.14 packet gained fields,
  so it moved to a new channel name rather than reach a 0.2.13 client that cannot read it.
- `critfall:heal_feedback` (0.2.20) — one heal from `RollService.performHeal`: label, dice, the roll, and
  the health actually gained. A client without it, an older Critfall one included, gets the action bar text.

The payloads carry only flat primitives + translation keys; the client builds all text from them.

## What the roll readout shows

The line stays terse when there is nothing extra to say, and spends characters only when there is:

| Situation | Readout |
|-----------|---------|
| Plain roll | `d20 13+3=16 vs AC 10 — HIT 1d6+1 = 5` |
| Damage taken differs from the roll | `d20 15+6=21 vs AC 20 — HIT 2d6+2 = 12 → 4.8` |
| Advantage / disadvantage | `d20 adv 7/18 → 18+4=22 vs AC 14 — HIT 1d8 = 6` |
| Situational defender-AC modifier | `d20 13+3=16 vs AC 17 (10+7) — MISS` |
| Saving throw with advantage | `save d20 adv 6/17 → 17+2=19 vs DC 13 — SAVED, no damage` |
| Hazard save | `Spike trap: save d20 8+2=10 vs DC 13 — FAILED 2d6 = 7` |
| Hazard attack | `Dart trap: d20 15+5=20 vs AC 14 — HIT 1d4 = 3` |
| An add-on's check | `Perception: check d20 14+3=17 vs DC 15 — SUCCESS` |
| An AC raised after the roll (Shield) | `d20 13+3=16 vs AC 19 (14+5) — MISS` |
| A driven attack with a label | `Fire Bolt: d20 13+5=18 vs AC 12 — HIT 1d10 = 6` |
| A heal | `Cure Wounds: 2d8+3 = 12 healed`, or `2d8+3 = 12 → 5 healed` when less was missing |

Both dice appear only when two were rolled, and the AC split only when the modifier is non-zero, so a
plain attack renders exactly as it did before 0.2.6. The arrow after the roll (0.2.18) is the health the
hit actually took, shown only when Resistance, Protection, difficulty or absorption changed it (to at most
one decimal). A kill shows the whole hit, not just the health that was left, and a hit nothing got
through says "no damage taken" instead. There is no separate switch: the detail rides
the `rolls` toggle below, and the modless action-bar fallback renders it identically.

## Modless / vanilla clients

A player without the Critfall client mod (or a vanilla client on a Critfall server) still gets a
**plain action-bar readout**, rendered server-side from the same payload — **including the consequence
announcements** ("NAT 1 — no fumble", "FUMBLE — weapon nearly broken!", "CRIT"). Because such a client
has no Critfall language file, every label and consequence uses translation *fallback* text, so it
stays legible in English. Flavor lines and sounds/particles are the only layers a modless client does
not get.

## Client config — `config/critfall/client.json`

Written with defaults on first launch. Each layer toggles independently (kitchen-sink packs hate HUD
spam); turning one off never affects the others.

```json
{
  "format_version": 1,
  "rolls": true,
  "flavor": true,
  "sounds": true,
  "particles": true
}
```

- `rolls` — the compact roll readout on the action bar.
- `flavor` — narrative flavor line in chat (only ever appears on crit/fumble/kill; see anti-spam).
- `sounds` — a short vanilla sound cue by outcome (crit / fumble / hit).
- `particles` — a small vanilla particle burst on crit/fumble.

Unknown keys warn and are ignored; `format_version` enables future migration.

## Server side — `rules.json` `feedback`

The server decides *what* to send and *whether* a flavor line is allowed; it never renders. See
[rules-config.md](rules-config.md#feedback).

- `roll_visibility` — `everyone` / `attacker_only` / `off`: who receives roll feedback at all.
- `flavor.enabled` — master switch for sending flavor lines.
- `flavor.cooldown_ticks` (default `20`) — per-target minimum ticks between non-priority flavor lines.

(The `feedback.sounds` / `feedback.particles` keys once in `rules.json` moved here to the client config,
since rendering is client-side. Old configs carrying them load fine — the keys are ignored with a
warning.)

## Flavor lines & anti-spam

Flavor lines are datapack-driven message pools keyed by weapon category + outcome — see the
`flavor_pool` format in [datapack-formats.md](datapack-formats.md#flavor-pool). To add or replace
lines, ship a `flavor_pool` JSON (data pack) **and** the matching translation keys in a resource pack
`lang` file; the client resolves them, so they localize. A line may contain `{attacker}` and
`{target}`, which the client replaces with the two names from the packet. Every attack picks from its
weapon's pool plus the shared base pool, and a pool can be limited to one dimension, where its lines
replace the normal ones (see [datapack-formats.md](datapack-formats.md#flavor-pool)).

Anti-spam (server-authoritative, so it also throttles packets):

- Flavor lines fire **only on crits, fumbles, and kills** — ordinary hits/misses get the compact
  readout at most.
- **Per-target cooldown** (`feedback.flavor.cooldown_ticks`, default 20): at most one non-priority
  flavor line per target per window.
- **Priority:** a nat-20 crit or nat-1 fumble always sends its flavor line (bypassing and resetting the
  cooldown); a plain kill is gated by the cooldown.
- **Kill chance** (`feedback.flavor.kill_chance_percent`, default 25, since 0.2.17): an ordinary
  killing blow gets a line about 1 in 4 times; a named mob or a boss (`#c:bosses`) always does.

Flavor selection uses a **separate feedback RNG** (`RollService.feedbackRoller()`), not the combat
roller, so a multi-line pool's random pick never perturbs the server-authoritative combat rolls (this
also keeps scripted-RNG GameTests deterministic).

## Kill detection

The "kill" that gates kill-flavor is **observed**, not predicted: a rolled hit's feedback is sent once
the target's `hurt` has fully resolved (Resistance, absorption, a Totem of Undying, other mods' damage
and death handling), and the kill line shows only if the target is dead at that point. A hit the target
survived gets the plain hit readout. A hit that took no health and no absorption (Resistance V, a
shield, another mod cancelling the damage) appends a `no damage taken` consequence
(`critfall.consequence.resisted`) after the rolled damage, unless a Totem of Undying fired during the
hurt. Saving throws use the same kill check but
have no resisted marker.
