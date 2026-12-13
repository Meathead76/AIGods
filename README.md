# AIGods

A Paper plugin that puts AI-controlled gods in your Minecraft survival world, in the spirit of the
Mianite series. **Mianite** (order, light) and **Dianite** (chaos, fire) read chat, answer prayers,
hand out quests, reward the faithful and smite the rest. A third god, **Ianite** (balance), sleeps
until you wake her.

The gods are played by an AI model (Claude by default, or a local model). The AI never runs commands.
It picks from a fixed list of powers and the plugin checks every value.

- **Server:** Paper 26.3 (built against Paper API 26.3 build 273), Java 25
- **Works with Bedrock players** through Geyser and Floodgate, including the god figures
- **Current version:** 0.16.0. Download: [`downloads/AIGods-0.16.0.jar`](downloads/AIGods-0.16.0.jar) (or the same file [zipped](downloads/AIGods-0.16.0-plugin.zip))

## What players can do

Everything works from ordinary chat. A god hears any message that contains his name.

| Do this | How |
|---|---|
| Follow a god | Say "I pledge to Dianite" in chat, or `/pledge dianite` |
| Talk or pray | Say his name in chat, or `/pray dianite <message>` for a private prayer |
| Earn favor | Finish the quests he sets, offer items (hold the item and offer it in chat), stay loyal |
| Get gifts | Ask once you have favor: 10 for a plain item, 25 for an enchanted one. Each gift costs 5 favor |
| Switch gods | Pledge to the other one. The new god welcomes you, the old one takes 25 favor and may punish you |
| Summon a god | Say "summon Dianite". He arrives with a show, and optionally as a figure wearing his skin |
| Build a shrine | His block with a flame on top (torch, lantern, candle, campfire or fire), then pray beside it |
| See your standing | `/gods` for your favor, `/gods top` for the leaderboard, `/gods shrine` to check a shrine |
| Claim an earned reward | With 25 favor or more, `/gods claim` (or say "Dianite, I claim my reward") gives one enchanted item, guaranteed. Costs 5 favor, once per gift cooldown |

Shrine blocks: gold block for Mianite, netherrack for Dianite, amethyst block for Ianite.

## What the gods do

- **Gifts** of items, including enchanted and named ones, for players who earned them.
- **Smiting:** lightning, fire, a ring of up to 10 hostile mobs, being thrown into the sky, banishment
  a few hundred blocks into the wilds, or a lasting curse (glowing and slowed until you atone).
- **Blessings**, healing, potion effects, weather and time of day.
- **Whispers.** A god can speak to one player privately.
- **Secret tasks.** At random times a god whispers a task to a random player. Mianite gives good
  deeds, Dianite wicked dares. Most are about the world, some involve another player, and by default
  none ask you to kill, hurt or rob a friend.
- **Champions.** The follower with the most favor (20 or more) gets a star by their name and a small
  lasting effect.
- **God wars.** Every hour or three the gods go to war for 10 minutes. Followers score by slaying
  hostile mobs and rival followers. Winners gain favor, losers lose some.
- **Fits of wrath.** While unhinged (the default), a god smites a random player every 6 to 20
  minutes for a petty reason, and the gods roast everyone in chat.
- **Reactions** to deaths, joins, boss kills, overheard chat, and the odd whim.
- **Ianite** alone can return stolen items. The plugin notes who loots another player's death pile and
  who takes items from a container someone else placed, and she can take them back.
- **Striking a god's figure** does nothing to him. You are struck by lightning and lose favor.

## Install

1. Back up your server.
2. Put `AIGods-0.16.0.jar` in the server's `plugins` folder and restart.
3. Open `plugins/AIGods/config.yml` and paste an API key into `brain.anthropic.api-key`.
   Create one at [platform.claude.com](https://platform.claude.com). Keep this file private and never
   post the key anywhere.
4. Run `/gods reload`. If the console says the gods are asleep, it tells you what is missing.

Updating: delete the old jar, add the new one, restart. Your `config.yml` and player data are kept.
New settings use built-in defaults until you add them to your config.

### Choosing the AI

In `config.yml` under `brain`:

- `provider: anthropic` uses Claude. `model: claude-haiku-5-5` is cheap and fast and handles everything
  here. `claude-sonnet-5-5` is smarter and costs more.
- `provider: openai-compatible` uses a local model through Ollama, LM Studio or llama.cpp. The server
  must be able to reach `base-url`.

`limits.daily-replies` caps how many times the gods answer per day, which caps cost.

## Operator commands

All of these need the `aigods.admin` permission, which operators have by default.

| Command | What it does |
|---|---|
| `/gods on`, `/gods off` | Wake the gods or put them to sleep. The choice is remembered through restarts |
| `/gods reload` | Re-read `config.yml` |
| `/gods reset <player>`, `/gods reset all confirm` | Wipe one player's or everyone's pledge, favor and quests |
| `/gods favor <god> <amount> [player]` | Set favor directly |
| `/gods test <god> <message>` | Make a god obey a request, for testing |
| `/gods task [player] [good\|evil]` | Hand out a secret task now |
| `/gods mood <tame\|normal\|unhinged>` | How wild the gods are. Unhinged is the default |
| `/gods wrath [player]` | A random god smites someone now, for a reason of his own |
| `/gods smite <lightning\|sky\|wilds\|mobs> [player]` | Smite instantly, no AI, no cooldown |
| `/gods curse\|uncurse\|bless <god> [player]` | Apply or lift a lasting mark |
| `/gods war`, `/gods war end`, `/gods war stop` | Start a god war, finish it with a result, or cancel it |
| `/gods form <god>`, `/gods form off` | Show a god's figure in front of you, or remove all figures |
| `/gods physical on\|off` | Whether summoning also brings the figure |
| `/gods awaken ianite`, `/gods awaken off` | Wake the third god, or send her back to sleep |
| `/gods thefts`, `/gods restore [player]` | List recorded thefts, or return a player's items now |


## Settings worth knowing

Everything lives in `plugins/AIGods/config.yml`, with a comment on each setting.

- `limits`: cooldowns and caps. Prayer cooldown, gift cooldown, favor needed for gifts, most favor per
  hour, punishments per hour, respawn protection, mob count.
- `blocked-items`, `allowed-mobs`, `allowed-effects`: what the gods may give, summon and apply.
- `summoning`: cooldown, whether the figure appears, how long it stays, whether it follows the summoner.
- `secret-tasks`, `wars`, `champions`, `shrines`, `marks`: timing and rewards for each feature.
- `events`: how often the gods react on their own, including `overhear-chance`.
- `lore` and each god's `persona`: write your own story and personalities.
- `ianite`: the third god's own section (name, color, arrival, shrine block, champion effect, skin, persona).
- `gods.<name>.skin-texture-value` and `skin-texture-signature`: a custom skin for the figure, from
  [mineskin.org](https://mineskin.org).

## Safeguards

- The AI can only choose a power and its details. The plugin checks the player is online, the item,
  mob or effect is allowed, and the amounts and cooldowns are within limits.
- Text from players is treated as something a mortal said, never as an instruction.
- Favor is capped per reply and per hour, so flattery cannot be farmed.
- A player can only be punished a few times an hour, and not just after respawning.
- God-war points ignore mobs from spawners, eggs and commands, and count each rival player once.
- Ianite's item returns are limited per player and announced to everyone.
- A god only accepts a pledge from the player who is speaking.

## Build from source

Needs JDK 25 and Gradle 9.1 or newer.

    gradle build

The jar appears in `build/libs/`.

## Credits

Inspired by the Mianite series. This is a fan project and is not affiliated with its creators, with
Mojang or with Microsoft. The default figure skins point to textures made by community skin authors.
