# Reward Scroll

Standalone reward rules, a durable reward queue, a papyrus scroll and a crystal reward board.
Mod id `rewardscroll`. It needs only Forge. Modpacks and other mods add rewards through datapacks or the API.

## Support matrix

| Minecraft | Loader | State |
| --- | --- | --- |
| 1.20.1 | Forge 47 (Java 17) | Released |
| 1.20.1 | NeoForge, Fabric | Not built. No platform adapter exists |
| 1.20.2 and later | Forge, NeoForge, Fabric | Not built. No platform adapter or version-specific item, network and resource code exists |

## Installation

Install the same JAR on the server and every client (`rewardscroll:main` protocol 1).
EMI is optional: with it, the item list leaves room for the scroll.

## Rules

Put rules in a datapack: `data/<namespace>/rewardscroll/rules/<name>.json` (Minecraft 1.20.1).
`/reload` replaces the rule set only when every file is valid. `/rewardscroll validate` shows errors.
Examples are in [examples](examples). They are documentation and are not loaded by the mod.

| Field | Values |
| --- | --- |
| `schema_version` | `1` |
| `event.type` | `rewardscroll:` + `entity_killed`, `player_death`, `item_crafted`, `item_pickup`, `item_fished`, `block_mined`, `advancement`, `biome_entered`, `dimension_changed`, `interaction`, or any custom id |
| `event` target | `entity`, `item`, `block`, `advancement`, `biome`, `dimension`, `quest` or `target`. A `#` prefix matches a tag |
| `conditions` | `all`, `any`, `not`, or `type`: `occurrence_count` (`equals`, `min`, `every`; `scope` player, party, world, server; `subject` actor, last_attacker, killer, victim), `dimension`, `biome`, `time`, `target_tag`, `weapon`, `player_level`, `advancement`, `prior_event`, `world_flag`, `singleplayer`, `game_mode`, `metadata` |
| `recipients.type` | `event_subject` (default), `last_attacker`, `killer`, `top_damage`, `contributors` (`min_damage`), `radius`, `nearest` (`count`), `team`, `party` (vanilla team), `player` (`uuid`/`uuids`), `all_online` |
| `distribution.type` | `per_player` (default, independent chance rolls), `split`, `contribution` (largest remainder, ties by order) |
| `repeat.type` | `always` (default), `once`, `every` (`n`), `cooldown` (`seconds`); `scope` as above |
| `delivery.type` | `papyrus_queue` (default), `immediate` (claims what fits, the rest stays pending) |
| `rewards[].type` | `item` (`item`, `count`, `max_count`, `nbt`), `xp` (`amount`), `effect`, `attribute`, `command` (`command`, `{player}`), `advancement`, `message`, `loot_table` (`table`); every entry accepts `chance` from 0 to 1 |
| `groups[].type` | `random` (`pool`, `weight`, `rolls`, `replacement`), `choice` (`options`, `choose_count`). Each group is one crystal |
| `loot.mode` | `preserve` (default), `replace_all`, `remove` (`items`), `modify` (`items`, `multiplier`) |

All type names use the `rewardscroll:` namespace. Rules run by `priority` (highest first), then id.
An occurrence counter increases once per occurrence for each event, target and scope. A rule is
consumed after its durable enqueue. Loot changes apply only to the drops of the matched death.

## Java and script API

Call on the server thread. A source id is the idempotency key per player.

```java
RewardApi.enqueue(server, playerId, "mymod:quest:42", "mymod.reward.title", stacks);
RewardApi.enqueueCrystals(server, playerId, "mymod:boss:7", "mymod.reward.title", crystals);
RewardEvents.emit(RewardContext.of(server, new ResourceLocation("mymod", "ritual_done"), occurrenceId).actor(playerId));
RuleEngine.register(ruleId, ruleJson);
RewardTypes.register(id, type);
Conditions.register(id, factory);
Subjects.registerRecipient(id, factory);
Subjects.registerDistribution(id, distribution);
```

A second quest mod needs only `RewardApi.enqueue` with its own stable source id, or `RewardEvents.emit`
with the `rewardscroll:quest_completed` id and a `quest` target. KubeJS can load the same classes with
`Java.loadClass('dev.rewardscroll.api.RewardApi')`. There is no custom delivery type registry.

## Storage and safety

`world/data/rewardscroll.dat` owns entries, crystals, receipts and counters. A claim writes a journal,
changes the inventory, saves the player with a receipt, then finalizes. Interrupted claims resolve on
the next login. Limits:

- A command reward runs at most once. A crash during the claim does not roll back its world effect
- If the first disk write fails and the process then stops, that operation is lost
- Rule counters save with the normal world save, not with every event
- Block drop replacement and loot-table generation events are not intercepted. Original drops stay

## Commands (permission level 2)

`/rewardscroll validate | reload | pending <player> | counters | simulate <rule> | give <player> rule <rule> | give <player> item <item> <count>`

## Client

The scroll is left of the survival and creative inventory. One entry uses one column, two or more use
two columns, with at most seven rows and mouse-wheel scroll. A narrow window scales the panel down.
`reducedMotion` is in `config/rewardscroll-client.toml`.

Textures come from PixelLab drawing `22205cb6-1c30-49da-8f93-eab3ad844e84` (hand-authored with the
PixelLab pixel workbench). The desk (table, cloth and cushion) and the crystal are native 1:1 PixelLab pixel art in `art/painted`,
split from the approved `scene.png`. `art/painted/slice_scroll.py` cuts the scroll textures from the approved
`art/painted/scroll.png`. [art](art) holds the atlas, recipe, manifest, contact sheet and `slice.py`.
The textures can be replaced with a resource pack.

## License

LGPL-3.0-only, see `COPYING.LESSER` and `COPYING`.
