# ShotzokCore — Feature Knowledge Base

**Audience:** Players, staff, server operators, and support bots that answer player questions.

This document describes ShotzokCore's features from the player's and staff member's point of view: what exists in Minecraft, in the Discord bot, and in the staff tools, and how people use them. ShotzokCore was written for the ShotSurvival server, so some default texts and examples still name it. For architecture, storage, configuration and the reasoning behind each design, see [SHOTZOKCORE.md](SHOTZOKCORE.md).

Features can be restricted by rank, staff access, or the server operator's configuration. Prices, rewards, limits, timers, and presentation are configurable. Numbers described as **defaults** are the shipped values, not a guarantee of any particular server's current settings; on a running server, the in-game menus and staff announcements take precedence.

## Contents

1. [Feature overview](#1-feature-overview)
2. [Menus, help, and getting started](#2-menus-help-and-getting-started)
3. [Money, Keys, and player payments](#3-money-keys-and-player-payments)
4. [Bank and physical cash](#4-bank-and-physical-cash)
5. [Selling items and checking their worth](#5-selling-items-and-checking-their-worth)
6. [Money Shop](#6-money-shop)
7. [Key Shop, cosmetics, and special gear](#7-key-shop-cosmetics-and-special-gear)
8. [Auction House](#8-auction-house)
9. [Bounties](#9-bounties)
10. [Challenges and Key rewards](#10-challenges-and-key-rewards)
11. [Homes, spawn, and teleport requests](#11-homes-spawn-and-teleport-requests)
12. [Random teleport and regional double jump](#12-random-teleport-and-regional-double-jump)
13. [Personal settings and social controls](#13-personal-settings-and-social-controls)
14. [Profiles, leaderboards, and ranks](#14-profiles-leaderboards-and-ranks)
15. [Events and tournaments](#15-events-and-tournaments)
16. [Player reports and bug reports](#16-player-reports-and-bug-reports)
17. [Staff moderation tools](#17-staff-moderation-tools)
18. [Cash protection and dupe review](#18-cash-protection-and-dupe-review)
19. [Administration, broadcasts, and maintenance](#19-administration-broadcasts-and-maintenance)
20. [Discord account linking](#20-discord-account-linking)
21. [Discord commands and public information](#21-discord-commands-and-public-information)
22. [Discord staff tools, announcements, and rank roles](#22-discord-staff-tools-announcements-and-rank-roles)
23. [Minecraft command quick reference](#23-minecraft-command-quick-reference)
24. [Important boundaries and common questions](#24-important-boundaries-and-common-questions)

## 1. Feature overview

| Area | Existing capabilities |
| --- | --- |
| Getting started | Main menu, getting-started guide, rules, official links, rank information |
| Economy | Money balances, taxed player payments, bank, physical cash, daily bank tax |
| Trading | Sell menu, sell history, item-worth catalogue, Money Shop, Key Shop, Auction House |
| Rewards | Advancement Keys, repeatable daily Challenges, AFK rewards, PvP rewards, Free Keys campaigns |
| Travel | Homes, spawn, player teleport requests, random teleport, RTP portals |
| Personalization | Cosmetic tags and colors, scoreboard choices, chat preferences, night vision, mob preferences |
| Competition | Bounties, public statistics, leaderboards, events, staged tournaments |
| Player support | Player reports, bug reports, report tracking |
| Staff | Moderation panel, freeze, inventory tools, LiteBans punishment menus, vanish, case review |
| Administration | Secured admin panel, economy oversight, reward campaigns, maintenance, broadcasts |
| Discord | Account linking, profiles, balances, auction browsing, staff case actions, status announcements, optional rank roles |

The server operator can customize the experience, including menu names, icons, descriptions, messages, sounds, shop offerings, rewards, limits, and Discord announcement presentation. A feature's appearance may therefore differ from examples without changing its basic purpose.

## 2. Menus, help, and getting started

### Main menu

`/menu` is the central hub. It provides access to features such as Profile, Rules, Homes, Guide, Spawn, Auction House, Challenges, Ranks, Leaderboards, Key Shop, TPA, Settings, Sell, RTP, and Bank.

Supported clients can also reach the server menu through pause-screen quick actions. Back buttons generally return to the menu a player came from; opening a feature directly does not require going through the main menu first.

### Guide and rules

- `/guide` and `/help` open the getting-started guide.
- New players receive an introductory guide reminder.
- `/rules` presents server rules in readable categories, including Fair Play, Bugs & Exploits, Trading & Server Info, and Agreement.
- The server operator writes the actual rule wording. Feature availability is not permission to break a server rule.

### Update notes

`/whatsnew` (aliases `/updates` and `/changelog`) opens a book with the latest update notes. `/whatsnew review` lets a player leave a review of the update; staff read reviews with `/whatsnew reviews`, and the Discord bot can post them to a channel.

### Official links

`/store`, `/discord`, and `/website` provide clickable links to the corresponding official destination. `/discord` also has account-linking options, explained later.

### Java and Bedrock experience

Menus and text-entry flows offer alternatives for clients that cannot display newer Minecraft forms. Depending on the feature and client, players may see a chest menu, a form, or another supported input method. Bedrock player names are supported in player lookups, including their server-added prefix.

## 3. Money, Keys, and player payments

### The two currencies

| Currency | What it is used for |
| --- | --- |
| **Money** | The dollar balance used for the bank, Money Shop, Auction House, player payments, and bounties |
| **Keys** | A separate balance used for Key Shop products and certain features such as paid teleport requests |

Physical cash is **Money in item form**. It is not a third currency, and the bank does not create a separate bank-only balance.

### Checking Money

`/balance`, `/bal`, and `/money` show Money balances. Looking up another known player depends on the available command access. Profiles and the scoreboard can also show Money and Keys.

Compact amounts such as `5k` mean 5,000. Commands that accept money amounts can offer compact input; follow the command's displayed usage when unsure.

### Paying another player

`/pay <player> <amount>` transfers Money to another known player. Offline payments are supported and enabled in the current defaults, although the server operator can restrict payments to online recipients.

- Self-payments are rejected.
- A recipient can disable incoming player payments with `/paytoggle` or the matching setting.
- Ignoring a player also blocks payments from that player.
- Disabling incoming `/pay` transfers does not disable ordinary system credits such as Auction House sale proceeds.

**Default payment tax: 3%.** The sender pays the entered amount and the recipient receives the amount after tax. For example, sending $1,000,000 gives the recipient $970,000. The tax leaves the economy; it is not paid to staff or another player.

Player-payment tax is separate from daily bank tax.

## 4. Bank and physical cash

### Bank menu

`/bank` shows the player's Money balance, the amount currently available to spend, and the next daily tax charge. It also provides deposit and withdrawal controls and separate payment preferences for the Money Shop and Auction House.

### Physical bills

The default bill is worth **$1,000**. Each Minecraft item represents one bill, and ordinary stacks contain up to 64 bills.

The default item name is **$1000 Bill(s)**. Its lore shows the stack's total value, so 53 bills represent $53,000.

Examples:

- 1 bill = $1,000.
- 5 bills = $5,000.
- 53 bills = $53,000.
- 64 bills = $64,000.

The item name identifies the bill denomination. The tooltip shows the stack's total value. Players split and combine bills using normal inventory actions, including ordinary split clicks, dragging, shift-clicking between valid inventory areas, and dropping a whole stack with Ctrl+Q.

There are no player-facing cash split or merge commands, and no Organise Cash button is required.

### Withdrawing

| Command | Result |
| --- | --- |
| `/bank withdraw` or `/withdraw` | Opens the withdrawal amount menu |
| `/bank withdraw 5k` or `/withdraw 5k` | Withdraws $5,000 as five bills |
| `/bank withdraw 90k` | Withdraws $90,000 as multiple stacks, if inventory space allows |

Withdrawal input is a **money amount**, not a bill count. It must be a positive whole multiple of the bill denomination. With $1,000 bills, $5,000 is valid and $5,900 is not.

The withdrawal menu follows the Money Shop quantity-selection style, with adjustment buttons, a preview, custom amount entry, Cancel, and Withdraw. Custom input selects the amount; pressing Withdraw confirms it. The default menu selection is limited to one stack, while the direct command supports larger withdrawals across multiple stacks. Successful withdrawals retain the chosen amount for convenient repeat use.

Only the available bank balance can be withdrawn. Enough inventory space is also required.

### Depositing

Deposits use **only the cash held in the main hand**.

| Command | Result |
| --- | --- |
| `/bank deposit` or `/deposit` | Deposits the entire held cash stack |
| `/bank deposit 3` or `/deposit 3` | Deposits three bills from the held stack |

For example, holding five bills and using `/deposit 3` adds $3,000 to the bank and leaves two bills in hand. An empty hand or a non-cash item deposits nothing. Other inventory slots do not contribute, and requesting more bills than held is rejected.

Deposit input is a **bill count**, unlike withdrawal input. Cash stored inside a shulker or other container must be taken out before depositing.

Success messages state the completed money amount, such as “Deposited $3k” or “Withdrew $2k.”

### Paying with cash

Money Shop purchases and Auction House purchases each have an independent funding preference:

1. **Bank only:** use available Money in the bank.
2. **Cash only:** use loose cash in the inventory.
3. **Cash then bank:** use loose cash first and the available bank balance for the rest.

These choices appear in both `/bank` and `/settings` → Economy and stay synchronized. The default is Bank only.

Only the necessary whole bills are used. Any change is credited to the bank. For example, paying $1,500 with two $1,000 bills leaves $500 in the bank. The shop does not produce smaller physical denominations as change.

Cash inside containers is not automatically spent. If cash has already been exchanged for a purchase that subsequently cannot complete, its converted value can remain in the bank rather than returning as physical bills.

### Storage and handling rules

- Cash can be carried and stored in ordinary supported storage, including chests and shulker boxes.
- The default ender chest cash limit is **$1,000,000**, counting cash inside contained shulkers as well.
- Cash cannot be newly inserted into vanilla bundle items.
- Cash and containers holding cash cannot be sold through `/sell` or listed on the Auction House.
- Cash cannot be used as a crafting ingredient or renamed through an anvil.
- Renaming ordinary paper does not create valid money.
- Dropped cash and dropped containers holding cash cannot pass through portals. Players carrying cash may travel through portals.
- Pistons cannot move or break shulker boxes containing cash.
- Dispensers cannot dispense cash or containers holding it.
- A short drop delay limits rapid repeated cash drops; the default is 0.3 seconds.

Cash remains a physical possession. Keeping it outside the bank avoids bank tax, but it can be lost or stolen through ordinary permitted gameplay. Storing cash in a base does not make the base or its contents protected.

### Daily bank tax

**Default daily rate: 5%. Physical cash is untaxed.**

Tax is charged once per collection, at midnight **UTC** by default, on the Money that is in the bank at that moment. How long the money sat in the bank during the day does not matter.

For example, a $100,000 balance at midnight is charged $5,000 at the default rate. Money deposited a minute before midnight pays the full rate; money withdrawn or spent before midnight pays nothing.

Important details:

- Nothing builds up between collections, so nothing is reserved: the whole balance is available to withdraw, pay, or spend.
- The tax figure in `/bank` is the next charge, meaning what the next collection would take if the balance stayed as it is. It rises after a deposit and falls after a withdrawal.
- A charge never exceeds the balance.
- Offline players follow the same rules. Missed collections are applied one at a time, so each later charge applies to the balance left after the earlier one.
- The operator can change the rate or collect less often (for example every 48 hours). A rate change starts at the next collection.
- Tax is deleted from the economy. There is no tax collector, player treasury, or staff payout.

## 5. Selling items and checking their worth

### Sell menu

`/sell` opens a 45-slot selling inventory. Players move items into it using normal inventory interactions. **Closing the menu normally submits the sale**; there is no separate Confirm Sale button.

- Only eligible items are sold.
- Payouts go to the player's bank Money balance. With the **Sell Earnings as Cash** setting (on by default), a sale above $1,000 is paid partly as physical bills: its whole-bill portion is delivered as cash if the inventory has room, and the rest, including anything that does not fit, stays in the bank.
- An empty sale pays nothing and charges nothing.
- Prices are based on the eligible material and quantity. Enchantments or decorative text do not automatically increase the server's buyback price.
- Renamed items are generally excluded, with specific exceptions for supported special items.
- Cash cannot be sold as an ordinary item.
- Disconnections and interrupted flows are handled differently from a normal player closing the menu; they are not an invitation to duplicate a sale.

### Selling containers

A filled shulker can have its eligible contents sold while its unsellable contents remain. The box is returned rather than being consumed merely because its contents were sold. An already-empty, eligible shulker can itself be sold.

Other filled containers and items holding contents are more restricted. Do not assume every nested item or every container is accepted; the sale rules protect contents that should not be sold.

### Sale history

`/sell history` opens a paginated history of completed sales, allowing players to review recent sales and their proceeds.

### Worth catalogue

`/worth` and `/prices` open the server's item-price catalogue. `/worth <item name>` looks up an item or opens matching results.

The catalogue supports search, categories, and sorting by name or price. Categories include blocks, tools, food, combat items, potions, books, ingredients, and utilities.

Item tooltips can also show the sale worth of a stack. This is the server's sell value, **not** an Auction House seller's asking price and not a promise that every item inside a container will be valued together.

### Sell Axe

The Key Shop includes a special Sell Axe. Breaking an eligible chest with it sells eligible contents using the normal Sell rules while leaving the chest in place.

- Normal, trapped, and double chests are supported.
- Right-clicking still opens the chest normally.
- It does not turn every storage block into a selling chest; barrels, ender chests, and placed shulkers are excluded.
- A chest in use by another viewer cannot be sold this way.
- Normal protection rules still apply.
- These completed sales can contribute to applicable Challenges.

The Sell Axe is timed gear. Its current product information states its price and lifetime.

## 6. Money Shop

`/shop` lets players choose between the Money Shop and Key Shop. `/moneyshop` opens the Money Shop directly.

The Money Shop sells ordinary Minecraft supplies for Money. The default catalogue includes:

- Obsidian.
- End crystals.
- Respawn anchors.
- Glowstone.
- Ender pearls.
- Golden apples.
- Experience bottles.
- Shulker boxes.
- Ender chests.

Selecting an item opens a quantity menu with a preview, total price, adjustment buttons, Cancel, and Buy. The quantity controls include steps of 1, 8, 16, and 32. Quantity and space checks respect the item's stacking limits.

After a successful purchase, the quantity menu stays open for repeat purchases. This applies to cash-funded purchases as well as bank-funded purchases.

The purchased items are ordinary usable supplies. Payment follows the player's Shop funding preference, including bank-only, cash-only, or cash-then-bank payment.

## 7. Key Shop, cosmetics, and special gear

`/keyshop` and the Minecraft command `/keys` open the Key Shop. Purchases use **Keys**, not Money.

### Cosmetics

The shop supports purchasable cosmetic tags, suffixes, and tag colors. Players can buy an item, then equip or unequip an owned cosmetic through the shop.

Owned cosmetics remain owned; switching to another cosmetic does not mean buying the previous one again. Products can also be free, featured, or offered for a limited selling period. An owned cosmetic can remain usable after it is no longer offered for sale.

Cosmetic colors affect the supported cosmetic text. They should not be described as automatically recoloring every rank prefix or every appearance of a player's name.

### Gear and supplies

The shop can sell special equipment, including enhanced enchantments, armor appearances, timed gear, limited-use tools, the Sell Axe, and ordinary supplies included in the catalogue.

The product's displayed information is the authority on its exact enchantments, price, and restrictions. A dramatic item name alone does not imply an extra ability such as area mining or cutting down an entire tree.

### Timed gear

Some items have a real-time lifetime. Their timer continues while the owner is offline and while the item is stored in a chest or listed on the Auction House.

- The lifetime is shown before purchase.
- The item can show its remaining time afterward.
- Trading, storing, or listing it does not restart its lifetime.
- Expired special gear is no longer usable as an active product.

### Block-limited tools

Some tools have a maximum number of blocks they can break. Their remaining allowance decreases when they successfully break blocks; blocked or cancelled breaks do not use the allowance.

A tool can have both a time limit and a block limit. In that case, reaching either limit ends its use. These products should not be described as permanent tools.

## 8. Auction House

### Browsing and buying

`/ah` or `/auction` opens the Auction House. It is a **fixed-price marketplace**, not a bidding system.

Listings show the item, quantity, asking price, seller, and time remaining. Players can search, change sorting, and navigate pages. Sorting includes newest listings and price order.

Purchases use the buyer's Auction funding preference. A personal setting controls the purchase confirmation step. Sellers receive Money automatically when a sale completes, including while offline.

The default Auction House has **no listing fee and no sale tax**. Daily bank tax can still apply to Money subsequently held in the seller's bank.

### Listing items

`/ah sell <price>` offers the item stack held in the main hand. The price is for that listing's **entire stack**, not a per-item price. The listing flow includes confirmation.

The default allowance is six active listings, with a higher rank allowance of fifteen. The default listing lifetime is 24 hours, or seven days for the rank. The server operator may change these limits.

Cash and cash-filled containers cannot be listed. Items must meet the Auction House's eligibility rules; supported special gear is handled according to its own restrictions.

### Search

Players can search directly with `/ah <search terms>` as well as through the menu. Search understands item names, quantities, supported enchantment names and levels, and items inside shulkers.

`/ah <playername>` shows that player's active listings. Exact known player names take precedence over item search; matching ignores letter case and includes offline and Bedrock players. `/auction <playername>` works too.

Examples include:

- `/ah stone 64`
- `/ah stone stack`
- `/ah effi 5, unbreak 3, mend pickaxe`
- `/ah prot 4 shulkers`

When several conditions describe an item inside a shulker, the matching item must satisfy those conditions together. Unrelated contents do not combine into an imaginary matching item.

### Shulker previews

Right-clicking a shulker listing opens a read-only view of its contents. Previewing does not purchase the listing or allow the viewer to take items from it.

### Managing listings and returns

Players have views for their active listings, history, and claimable returns.

- Cancelling a listing returns the item or makes it available to claim.
- Expired listings return through the claim process.
- If the inventory is full, a return remains claimable rather than being dropped on the ground.
- Sale proceeds are paid automatically; sellers do not need to claim their Money manually.
- Timed special gear keeps aging during a listing, and its remaining lifetime is not refreshed by a sale.

Discord also offers read-only Auction House browsing. Buying and listing take place in Minecraft.

## 9. Bounties

`/bounty` opens the bounty board. `/bounties` is an alias.

Players can browse, search, sort, and add Money to a bounty. Sorting includes highest amount, lowest amount, newest, and player name.

`/bounty add` opens the placement flow. `/bounty add <player> <amount>` directly places the entered amount on a known player. Known offline targets and self-bounties are supported.

- Contributions from multiple players increase the same target's total bounty.
- Placing a bounty spends bank Money.
- The full bounty goes to one eligible recipient; there are no assist shares.
- The default has no bounty tax or fee.

### Who receives the bounty?

Normally, the qualifying player responsible for the death receives it. Recent attackers can count even when the final damage is indirect, such as a fall after being hit. Projectiles and supported indirect attacks are recognized. The default recent-attacker window is 60 seconds.

**If there is no qualifying recent player attacker, the victim receives their own bounty on death.** This includes an otherwise uncredited environmental or mob death under the existing rules.

Alternate accounts are not excluded from bounty claims by this feature. Do not promise household or linked-account protection against bounty claims.

Bounty payouts do not count as Challenge sale earnings.

## 10. Challenges and Key rewards

### Advancement rewards

Completing eligible Minecraft advancements awards **Keys**. Rewards vary by advancement; the default reward for an eligible advancement without a special amount is three Keys.

Recipe unlocks are excluded. An advancement that has already received its reward does not pay a second time merely because the player repeats it.

These rewards do not operate a custom Level, XP, or Rebirth progression system.

### Daily Challenges

`/challenges` opens the active Challenges. `/challenge` is also supported.

The standard daily selection contains five shared targets:

- Three farming targets.
- One mob-drop target.
- One mining target.

Everyone sees the same selected targets, but each player's progress is personal. The menu shows the target, progress, remaining earnings, reward, completion status, and reset countdown.

**Progress comes from Money earned by selling the relevant materials through the Sell system.** Holding items, harvesting crops, mining blocks, or killing mobs does not directly complete a target. The resulting eligible items must be sold.

For example, a crop Challenge measures the Money earned from selling its specified crop. A mob Challenge measures sales of its specified drops. Player payments, Auction House income, bounties, and unrelated sales do not count.

### Repeatable claims

- Reaching a target makes one reward claim available.
- Claiming awards Keys.
- Challenges can be completed repeatedly during the same cycle.
- Extra qualifying earnings carry toward further runs in that cycle.
- The reward itself does not add extra Money to the sale proceeds.

Players can click a ready Challenge to claim it. Players with the appropriate unlock can enable **Challenge auto-claim** in `/settings`; having the unlock does not automatically turn the preference on.

### Pinning and reset

Right-click a current Challenge to pin it to the scoreboard. Only one can be pinned at once. Pinning another replaces it, and right-clicking the pinned Challenge removes the pin. The pin survives reconnecting during the same daily cycle.

The current default reset is **02:00 Europe/Brussels**. The menu's countdown should be used for the actual next reset. This is separate from the bank's midnight-UTC tax settlement.

Authorized staff can change today's active selection and manage which Challenges are eligible for future daily selections.

### AFK and passive Keys

Designated AFK areas reward eligible accounts while they remain inside. The default is **one Key every 60 seconds**.

An eligible rank can also receive passive Keys outside the AFK area. Being inside the area does not stack two simultaneous versions of the same reward. Leaving eligibility or disconnecting resets the current waiting period.

Rewards are per account. Accounts do not use a master-account payout group, and two accounts sharing an internet connection are not automatically merged into one reward recipient.

### PvP kill Keys

Eligible player kills can award Keys. Defaults are ten Keys for the normal reward tier and twenty for the higher tier.

Repeated kills of the same victim by the same killer are limited. The current defaults include a 60-minute cooldown and at most one rewarded kill of that victim per rolling 24 hours; staff can adjust these limits. A valid in-game kill can therefore happen without granting another Key reward.

### Free Keys campaigns

`/freekeys` claims the currently active Free Keys promotion when the player is eligible. It does not create a promotion or provide unlimited repeat claims.

Staff can create immediate or scheduled campaigns, set duration and claim caps, select eligibility conditions, and review participation and payout history. Eligibility can distinguish everyone, newer players, or players under a playtime limit. Campaigns can use once-per-campaign or lifetime claim restrictions.

Only one campaign is active or scheduled at a time. Staff can extend or stop it through the campaign controls.

## 11. Homes, spawn, and teleport requests

### Homes

`/home` opens home management. Players can save their current location, name or rename a home, teleport to it, and delete it with confirmation.

The current default allowance is **three homes**, with a higher rank allowance of **nine**. If a rank expires, previously created homes above the new allowance remain usable and manageable; deleting one does not preserve the right to recreate that extra slot.

Home travel has a warmup and cooldown. Defaults include a five-second warmup and a 30-second cooldown, with a shorter cooldown for an eligible rank.

### Spawn

`/spawn` returns the player to the designated server spawn, subject to its warmup and cooldown. New players can begin at the server spawn; returning players are not universally reset to spawn on every login.

For the shared movement-sensitive warmups, moving roughly one block away from the starting position cancels the teleport. Looking around is allowed. Small movements count toward displacement from the starting point rather than resetting the tolerance with every step.

### Player teleport requests

| Command | Purpose |
| --- | --- |
| `/tpa` | Opens the teleport-request selection flow |
| `/tpa <player>` | Requests to teleport to that player |
| `/tpahere <player>` | Requests that the player teleports to you |
| `/tpaccept [player]` | Accepts a pending request |
| `/tpdeny [player]` or `/tpadeny [player]` | Denies a pending request |
| `/tpacancel` or `/tpcancel` | Withdraws your outgoing request |

Without a specified sender, acceptance uses the newest applicable request. Settings allow players to control incoming requests, confirmations, chat feedback, and safe auto-accept.

Teleport requests can have a Key cost, but the **current default is free**. When a cost is enabled, the requester pays when the teleport succeeds. The receiver does not pay simply for accepting. Failed or cancelled travel does not become a successful charge.

Travel includes a warmup. Movement, damage, disconnection, or an invalid destination can cancel it. Normal cooldowns prevent request spam, with shorter values available to eligible ranks.

### Destination safety

Unsafe destinations can require an explicit warning confirmation. Examples include lava, dangerous ground, missing floor, cramped spaces, and insufficient room around the destination.

Auto-accept applies to safe requests; it does not silently approve unsafe travel. The destination is checked again before teleporting, and a newly unsafe destination can cancel the attempt.

## 12. Random teleport and regional double jump

### Random teleport

`/rtp` finds a safe random destination. The feature is free and has a warmup and cooldown.

The current default search area is a 10,000-by-10,000-block square around the selected center, **including the center area**. There is no mandatory 4,000-block empty ring around spawn.

RTP considers the destination's floor, hazards, space, height, and world border. Searching begins during the countdown, but finding and preparing a destination may still take additional time. The feature does not promise zero loading delay or zero ping spikes.

Defaults for the command include a five-second warmup and a ten-second cooldown for players with the rank benefit; other players share a 60-second cooldown across `/rtp` and RTP portals. Movement or damage can cancel the attempt.

### RTP portals

Staff can define portal regions that start a random teleport into a chosen destination area. Portal timing and destinations can differ from the command's settings. Leaving a portal during its pending travel can cancel the attempt.

The command and portals share player cooldown protection; they are not two independent ways to bypass a waiting period.

### Regional double jump

Double jump works in designated regions for eligible Survival or Adventure players. Double-tapping jump gives a forward and upward boost. Different access tiers can have different boost strengths.

This is a regional movement perk, not unrestricted flight everywhere on the server. Staff can create and manage the eligible regions.

## 13. Personal settings and social controls

`/settings` groups persistent player preferences into categories. Some choices require a rank or other unlock.

| Category | Available preferences |
| --- | --- |
| Economy | Incoming payments, payment chat feedback, Sell Earnings as Cash, auction confirmations, auction sounds, sold-item notifications, Shop funding, Auction funding |
| Scoreboard | Main scoreboard switch and individual Money, Keys, kills, deaths, playtime, and ping lines |
| Chat | Public chat, private messages, advancement announcements, death messages |
| Notifications | Advancement Key reward feedback and passive Key notifications |
| Visuals | Night vision |
| General | Nearby hostile spawning preferences, mob targeting, phantom targeting, Challenge auto-claim |
| Teleport requests | Safe auto-accept, chat feedback, outgoing and incoming confirmations, receiving TPA and TPAHere requests |

The Bank and Settings menus show the same funding choices. `/paytoggle` and the incoming-payment setting also control the same preference.

### Night vision

`/nightvision` or `/nv` changes the persistent night-vision preference. When enabled, it is restored as appropriate after joining, respawning, or effects that remove it. Turning the setting off stops that automatic restoration.

### Mob preferences

Mob-targeting settings can stop new targeting and clear existing targets. Spawning preferences affect supported nearby hostile spawning; they do not mean all mobs, all spawners, spawn eggs, and every special encounter are globally disabled.

Phantom targeting is a separate choice. These options remain subject to the server operator's availability and rank choices.

### Ignoring a player

`/ignore <player>` blocks supported social interactions from that player, including public-chat visibility, private messages, teleport requests, and player payments. `/unignore <player>` reverses it.

Ignore is personal and one-sided, and it survives a player changing their name. It does not make the player invulnerable, remove bounties, or replace a staff punishment.

## 14. Profiles, leaderboards, and ranks

### Profiles

`/profile` displays the player's Money, Keys, playtime, survival statistics, and equipped cosmetics. Supported information includes deaths, mob kills, and player kills.

Playtime displays days from 24 hours onward, for example `1d 2h 15m`. This format is shared by profiles, the scoreboard, and leaderboards, including their Discord views.

`/profile <player>` opens another known player's profile when that access is available. Discord also offers public profile lookups.

### Leaderboards

`/leaderboards`, `/leaderboard`, and `/lbs` provide ranked views for Money, Keys, playtime, player kills, deaths, and mob kills. Players can browse pages and see their own position where provided.

Leaderboard results may take a short time to reflect recent changes. A Money leaderboard is a bank-balance leaderboard, not a valuation of every cash bill stored in every base.

### Rank information

- `/ranks` or `/rank` shows the available ranks and advertised perks.
- `/checkrank` shows the player's current rank and remaining duration, distinguishing temporary and permanent ranks.
- Rank-based perks can include extra homes, shorter travel cooldowns, passive Keys, increased kill rewards, Challenge auto-claim access, and cosmetics.
- The actual rank and perk combination depends on the server's current offerings.

### Creator rank

`/creator` explains the Creator rank and application process. The feature presents eligible content platforms, audience or viewing requirements, and expectations such as content about the server, visible server information, and genuine analytics.

Players apply through the advertised Discord process. Meeting a displayed statistic is not an automatic grant; staff review and the current published criteria still apply.

## 15. Events and tournaments

### Joining an event

`/event` joins an event when its entry window is open. `/event status` shows its state, and `/event leave` leaves it. Leaving a competitive round can count as forfeiting.

Events support reusable choices for kits, world theme, arena size, shrinking borders, minimum and maximum participants, winners, entry timing, combat rules, and rewards. Themes include Plains, Desert, and Snow.

### Player belongings and the lobby

Players' normal belongings and relevant player state are set aside for the event and restored afterward. This includes inventory, equipment, ender chest, location, and relevant survival state. Event equipment is separate from the player's normal items, and the event ender chest starts empty.

The pre-game lobby restricts damage, hunger, commands, and item interactions as appropriate. If too few players join, the event can cancel instead of starting an invalid match.

### Competitive rounds

- Participants receive the selected kit and starting positions.
- A preparation period can hold players in place before combat begins.
- Combat and item rules depend on the event preset.
- The world border can shrink over time.
- Death eliminates a player without dropping their normal survival belongings into the match.
- Disconnections can eliminate the player or use the preset's reconnect grace period.
- Events may support several winners; applicable remaining-health rules determine placement.
- If nobody survives, there is no invented winner or automatic prize recipient.

Authorized staff can spectate without becoming a contestant, receiving a kit, or earning the event reward. Spectators cannot interfere with the match.

Stopping an event or interrupting it with a server restart restores participants through the event recovery process. An interrupted match does not simply continue unattended as though nothing happened.

### Three-stage tournaments

The tournament format uses three different event presets and a fixed original roster:

1. **First qualifier:** the first winner advances to the final.
2. **Second qualifier:** the remaining original contestants compete for the second final place.
3. **Final:** the two qualifiers play a first-to-X series, with a chosen target from one to ten wins.

At least three original participants are required. Late outsiders do not join the second qualifier or final. Staff advance the qualifying stages; final rematches can continue automatically when both finalists are available.

Each final point starts with a fresh kit and arena. If a finalist is unavailable, the series can pause with its score retained. The tournament's champion receives the final reward; qualifying stages do not also pay the ordinary standalone-event prizes.

## 16. Player reports and bug reports

### Submitting a report

- `/report <player> [details]` reports a player.
- `/bug [details]` reports a server issue without requiring a player target.

The reporting flow supports categories, explanatory details, and evidence links. Self-reports through the player-report route are rejected.

Submission cooldowns and duplicate-report limits reduce spam. Default limits include a 60-second submission cooldown and a longer five-minute window for equivalent duplicates.

Successful submissions receive a case reference. Reports remain available for staff even when a Discord notification cannot be delivered immediately.

### Staff handling

`/reports` gives authorized staff a review queue for player and bug reports. Cases can be assigned, investigated, noted, and given an outcome such as Resolved or Rejected. History records the case's handling.

The Discord bot can announce cases and let authorized staff work on them there. Players can privately check their own submissions through Discord `/myreports` after linking their account.

A submitted report is an allegation or issue to review, not an automatic punishment.

## 17. Staff moderation tools

### Moderation panel

`/modpanel`, with alias `/mod`, opens the staff player browser. `/modpanel <known player>` opens that player's actions directly.

The browser supports All, Online, Frozen, and Offline views. Offline lookups use search. Player entries provide useful context such as online status, world, ping, and whether they are frozen. Navigation preserves the current search and page.

Available tools include freezing and unfreezing, kicking with confirmation, viewing or managing inventories and ender chests, and punishment selection where enabled.

### Helper panel

`/helperpanel` gives helpers a smaller staff menu in the same style. They can
search online and known offline players, open reports, view account-mute status,
choose an allowed mute preset and confirm an unmute. Reports include a return
button to the helper screen they came from.

Mute status shows the reason, staff member, remaining time and scope. Each helper
only gets the actions their existing permissions allow. LiteBans still decides
punishment duration and whether that helper can remove a mute. This panel does
not offer bans, kicks, freezing or inventory editing.

### Inventory access

`/invsee` and `/ecsee` provide authorized access to an online player's inventory and ender chest. **These moderation views are editable**, so staff must treat them as management tools, not harmless previews.

Separate authorized tools can clear inventories or ender chests. Access to one staff function does not automatically authorize every other function.

### LiteBans punishment menus

When LiteBans is available, the moderation panel offers ban and mute presets from the server's existing LiteBans choices. Staff can inspect reasons, durations, and escalation ladders before confirming.

LiteBans determines the actual applicable punishment step and respects the moderator's authority and target protections. The menu does not promise that a displayed ladder's first step will always be used next.

Custom reasons are separately restricted and show the punishment's consequences before confirmation. If LiteBans is unavailable, the rest of the panel can still work while these punishment choices are unavailable.

### Text moderation

Automatic moderation covers supported sign edits and anvil item names. It can recognize prohibited wording and advertising, including common obfuscation, while allowing approved destinations.

A blocked sign edit can have the affected side censored, and a blocked anvil name cannot be applied. Depending on the server's policy, a matching rule can also trigger its chosen punishment. If punishment handling is unavailable, blocking the text does not imply that a ban or mute succeeded.

This should not be advertised as proof that every type of chat or every communication channel is automatically moderated by this feature.

### Staff vanish

`/vanish` hides authorized staff from ordinary player visibility and supported public player lists. The preference can persist across reconnects.

Vanished staff are restricted from actions that would let invisible observation interfere with play, including attacking, breaking or placing blocks, taking or dropping items, and ordinary collisions.

Container inspection while vanished uses read-only views. That differs from the explicitly editable moderation inventory tools.

## 18. Cash protection and dupe review

### Player-facing behavior

Cash is checked before it can be used as valid money. Confirmed duplicate copies cannot be redeemed repeatedly for extra bank Money.

Suspicious cash can be frozen while staff review it. Trying to spend or deposit invalid or frozen cash displays a red action-bar message: **“This cash is invalid.”**

Normal inventory splitting and stacking are supported. Legitimate inventory actions are not intended to require manual staff approval.

### Detection limits

The feature observes cash in places such as online inventories, ender chests, opened containers, and newly dropped items. It does not continuously search every offline player's inventory or every unopened container in the world.

Important boundaries:

- It does not guarantee that Minecraft can never produce a copied item.
- Blocking repeat redemption does not undo every trade completed before a suspicious copy is discovered.
- A flag does not automatically ban a player or prove deliberate cheating.
- There is no blanket rule that players above a particular ping cannot carry or drop cash.

### Staff review

`/dupe` opens a case queue with Open, Investigating, Closed, and All filters. Staff can open a case, inspect evidence, read notes and history, and explicitly assign a reviewer. Merely viewing a case does not claim it.

Cases use readable player names, times, values, cash state, and staff actions. Related duplicated bills can be grouped into one incident rather than becoming a separate report for every bill.

The main outcomes have different meanings:

| Action | Meaning |
| --- | --- |
| Close or resolve the case | Records the review outcome; does not by itself make frozen cash spendable |
| Release cash | Explicitly allows the affected valid cash to be used again after review |
| Return value to bank | Returns the eligible frozen value to a chosen player's bank and retires the old cash's ability to redeem that value |

Financial decisions require the appropriate authority, a reason, and confirmation. They are not an unlimited compensation button. Staff should check the case history before retrying an action whose outcome is unclear.

Discord can deliver detailed case alerts and provide these controlled review actions to eligible staff.

## 19. Administration, broadcasts, and maintenance

### Secured admin panel

`/adminpanel` or `/apanel` provides higher-level administration with additional personal verification. `/adminpanel lock` ends the remembered verified session.

Depending on authorization, the panel provides player oversight, cosmetic ownership management, server status, spawn management, maintenance controls, Free Keys campaigns, and guarded player-data reset tools.

Destructive actions have confirmation steps. A full player reset can affect ordinary belongings, balances or rewards, statistics, and advancements; it is not a routine moderation shortcut.

### Economy oversight

Authorized staff can inspect Money activity and transaction history, perform reasoned balance adjustments, and inspect Auction House listings, history, and held returns.

Staff can cancel an active auction through the supported flow and return the seller's item. This does not mean already-completed purchases can simply be reversed from a listing browser.

### Broadcasts

`/broadcast` or `/broadcast gui` opens broadcast presets. `/broadcast <message>` sends a custom announcement when authorized. `/bcast` is an alias.

Broadcast access is separate from the secured admin panel and does not itself grant access to unrelated administration tools.

### Maintenance

`/maintenance on` and `/maintenance off` control maintenance mode. Maintenance changes the server-list presentation and restricts entry to players allowed to bypass it.

Discord presence and status announcements follow maintenance changes when the bot is connected. Turning maintenance off announces normal availability again.

### Purchase notifications

The server can notify players about rank or Key purchases. Notifications can appear immediately for online players or be held until the player next joins. This is player feedback, not an in-game checkout or payment-processing feature.

## 20. Discord account linking

Linking connects one Minecraft account to one Discord account. An account cannot be linked to several accounts on the other side at once.

### Linking steps

1. In Minecraft, use `/discord link`.
2. Copy the short, five-letter code from the clickable message.
3. In Discord, use `/link` and enter that code, for example `/link code:ABCDE`.

Successful redemption completes the link. Players do not need a third confirmation back in Minecraft.

Codes are temporary and single-use. The default lifetime is five minutes. Requesting a new code replaces the previous one, and a server restart invalidates outstanding codes. Letter case does not matter when entering a code.

### Unlinking

Use `/discord unlink` in Minecraft and complete the short clickable confirmation. The Discord `/unlink` command privately explains this process.

Unlink confirmations expire, and a relinking cooldown discourages account swapping. The default confirmation window is 60 seconds and the default relinking cooldown is five minutes.

Unlinking ends the account connection; it does not erase the player's Minecraft progress. Optional linked-rank Discord roles are removed through the role-management process.

## 21. Discord commands and public information

These commands belong to **Discord**, not Minecraft. Discord presents named options when a command is selected.

| Discord command | What it does |
| --- | --- |
| `/profile me` | Shows the caller's linked Minecraft profile |
| `/profile player player:<name>` | Shows a known Minecraft player's public profile |
| `/profile user user:<user>` | Shows the public profile linked to a Discord user |
| `/balance [player] [user]` | Shows public bank Money; no target means the caller's linked account |
| `/keys [player] [user]` | Shows public Keys; no target means the caller's linked account |
| `/server` | Shows availability, visible player count, address, and Minecraft version |
| `/online` | Shows a paginated list of visible online players |
| `/top category:<category>` | Shows a Money, Keys, kills, deaths, or playtime leaderboard |
| `/events` | Shows the current event's name, phase, and participant count |
| `/auction [search]` | Browses current Auction House listings without buying |
| `/watch add search:<query>`, `/watch list`, `/watch remove id:<id>` | Saves up to three Auction House searches and sends private alerts for new matching listings |
| `/notifications show`, `/notifications set category:<category> enabled:<true/false>` | Turns private auction-watch, event, and report-update messages on or off |
| `/myreports` | Privately lists the caller's own reports and their status |
| `/help` | Explains commands and account linking |
| `/link code:<code>` | Redeems the code issued in Minecraft |
| `/unlink` | Privately explains how to unlink in Minecraft |
| `/staff` | Opens the private staff dashboard when authorized |
| `/case type:<report/bug/dupe> id:<case>` | Privately opens a specific staff case when authorized |
| `/analytics [period] [player]` | Private staff analytics, when Analytics is enabled and authorized |
| Apps → Report message (right-click a message) | Reports a Discord message to staff; requires a linked account |

### Public versus private information

Money and Keys are intentionally public. Public profiles do not disclose private homes, coordinates, IP addresses, or staff notes.

Discord Money is the player's **bank balance**, not bank Money plus every physical bill in their inventory or base. Profiles and leaderboards can take a short time to refresh; profile figures can lag by roughly 30 seconds.

Vanished staff are excluded from public online lists and counts, and a profile does not reveal their hidden online status. Missing information is shown as unavailable rather than automatically reported as zero.

### Discord auction browsing

Auction embeds show item names, quantities, asking prices, sellers, and time remaining, with search context, refresh controls, and pagination. The current default presentation uses five offers per page.

Search follows the in-game Auction House search behavior. Listings can disappear when sold or expired, so refreshing may change the results.

Discord does not let players buy, list, bid, or move auction items. Use Minecraft `/ah` for transactions.

### Button sessions

Personal page controls belong to the person who opened them. They expire after a short period, normally five minutes. Re-running the command opens a fresh view.

Linking responses, personal report lists, and staff dashboards use private responses where appropriate.

## 22. Discord staff tools, announcements, and rank roles

### Staff access

Discord staff access requires all of the following:

- Membership in the intended server with an approved staff role.
- A linked Minecraft account.
- The corresponding in-game staff authority for the requested case or action.

Having Discord administrator status alone does not replace these requirements. Linking a normal player account does not grant staff powers. Multiple Discord staff roles can be accepted.

### Staff dashboard and cases

`/staff` provides private categories for player reports, bugs, and dupe cases. Staff can browse open work, open a case, refresh it, and navigate pages.

Case views can show player names, status, assigned reviewer, category or detection reason, evidence, notes, history, and relevant cash values. Depending on the case type and staff authority, buttons support claiming, investigating, adding a note, resolving, rejecting, and viewing history.

Cash release and return-to-bank actions require additional authority, a reason, and a separate confirmation. Returning value also identifies the intended recipient.

These actions affect the same cases reviewed in Minecraft. A Minecraft menu that was already open may need reopening to show an external update. Changed cases require fresh review rather than accepting an outdated button action.

### Case announcements

The bot can handle announcements for player reports, bug reports, and cash-dupe cases in their designated channels. Rich embeds present the relevant details and update as a case changes.

A temporary Discord outage does not erase a report or settle a cash case. Staff can continue using the corresponding Minecraft review tools when available.

Discord staff tools do not provide unrestricted remote commands or automatically apply bans merely because a case is resolved.

### Server status

The bot's normal presence advertises the server address configured in `discord.yml` (`presence.playable`). During maintenance it indicates that the server is in maintenance; during a planned restart it indicates that the server is restarting.

The status channel supports a new embed for meaningful state changes:

| State change | Default color |
| --- | --- |
| Server ready or maintenance turned off | Green |
| Maintenance turned on | Blue |
| Planned restart | Yellow |
| Normal stop | Red |

Changing player counts does not create a fresh status announcement every time. Titles, text, colors, and presentation are configurable.

The bot's availability follows the Minecraft server. It disconnects when that server stops. A sudden crash cannot be expected to send a warning beforehand, and an announced restart is a status message, not a promise of an exact return time.

### Optional rank-to-Discord roles

The bot can give linked players selected Discord roles based on their current Minecraft rank or entitlement. Survival+ is one possible use, and additional ranks can be supported.

- Eligible linked players receive the corresponding managed role.
- Expired or removed eligibility causes that role to be removed on a later check.
- Minecraft players do not have to be online for their eligibility to be checked.
- Unlinking also triggers cleanup of managed roles.
- Checks normally happen about once a minute, but availability and processing delays can extend that.
- If the Minecraft server or bot is offline, role changes wait until it is available again.
- Discord role changes do not grant or renew a Minecraft rank.

This capability is optional and must be enabled for the operator's chosen ranks and roles. Its existence does not mean every rank already has an active Discord role assignment. Roles managed this way follow the player's eligibility, even if someone manually adds one; unrelated Discord roles are left alone.

## 23. Minecraft command quick reference

Angle brackets indicate an amount, name, or other value the player supplies. Square brackets indicate an optional value. Exact availability depends on access and enabled features.

| Purpose | Minecraft commands |
| --- | --- |
| Main menu | `/menu` |
| Help and rules | `/guide`, `/help`, `/rules` |
| Update notes | `/whatsnew`, `/whatsnew review` |
| Official links | `/store`, `/discord`, `/website` |
| Player settings | `/settings`, `/nightvision`, `/nv` |
| Social blocking | `/ignore <player>`, `/unignore <player>` |
| Profiles | `/profile`, `/profile <player>` |
| Rank information | `/ranks`, `/rank`, `/checkrank`, `/creator` |
| Leaderboards | `/leaderboards`, `/leaderboard`, `/lbs` |
| Money balance | `/balance`, `/bal`, `/money` |
| Player payments | `/pay <player> <amount>`, `/paytoggle` |
| Bank | `/bank` |
| Withdraw cash | `/bank withdraw [amount]`, `/withdraw [amount]` |
| Deposit held cash | `/bank deposit [bill count]`, `/deposit [bill count]` |
| Shop chooser | `/shop` |
| Money Shop | `/moneyshop` |
| Key Shop | `/keyshop`, `/keys` |
| Sell and history | `/sell`, `/sell history` |
| Item prices | `/worth`, `/prices`, `/worth <item>` |
| Auction House | `/ah`, `/ah <search>`, `/ah sell <price>` |
| Bounties | `/bounty`, `/bounties`, `/bounty add`, `/bounty add <player> <amount>` |
| Challenges | `/challenges`, `/challenge` |
| Active Key promotion | `/freekeys` |
| Home management | `/home` |
| Spawn | `/spawn` |
| Random teleport | `/rtp` |
| Request travel | `/tpa`, `/tpa <player>`, `/tpahere <player>` |
| Answer requests | `/tpaccept [player]`, `/tpdeny [player]`, `/tpadeny [player]` |
| Cancel outgoing request | `/tpacancel`, `/tpcancel` |
| Events | `/event`, `/event status`, `/event leave` |
| Player and bug reports | `/report <player> [details]`, `/bug [details]` |
| Link or unlink Discord | `/discord link`, `/discord unlink` |

### Staff entry points

These are staff tools, not ordinary player commands.

| Area | Entry points |
| --- | --- |
| Moderation | `/modpanel`, `/mod`, `/modpanel <player>`, `/helperpanel [player]` |
| Inventory management | `/invsee`, `/ecsee`, `/invclear`, `/ecclear` |
| Vanish | `/vanish` |
| Reports and bugs | `/reports` |
| Server analytics | `/analytics` |
| Cash case review | `/dupe` |
| Secured administration | `/adminpanel`, `/apanel`, `/adminpanel lock` |
| Broadcasts | `/broadcast`, `/broadcast gui`, `/broadcast <message>`, `/bcast` |
| Maintenance | `/maintenance on`, `/maintenance off` |
| Challenge selection | `/challenge admin` |
| Event management and spectating | `/event`, `/event spectate` |
| RTP portal management | `/rtpportal` |
| AFK region management | `/afkarea` |
| Double-jump regions | `/doublejump`, `/djump` |

Staff menus expose the applicable actions and confirmations. This reference does not grant permission to use an action just because it lists the command.

## 24. Important boundaries and common questions

### Features that should not be described as current

- The custom **Level, XP, and Rebirth progression** has been retired. Do not recommend `/level`, `/axp`, `/advancementxp`, or `/rebirth` as active features. Normal Minecraft experience still exists.
- The separate **Daily Quests** system is retired. Active daily progression uses Challenges.
- There is no current player **alt/master-account management** flow through `/alt` or `/alts`.
- There are no player cash **split/merge commands** or Organise Cash button.
- There is no Discord `/challenges` command.
- Discord does not offer cash withdrawal, player payments, auction purchases, unrestricted remote commands, or automatic bans from cash flags.
- The Auction House does not support bids; purchases use fixed prices.
- Rank-role linking does not mean Discord can grant Minecraft ranks.
- A perk description in a rank advert should not be expanded into an unrelated feature that this reference does not describe.

### Is the bank a new currency?

No. It is the existing Money balance. Physical cash is that Money withdrawn into bills. Keys are separate.

### Why can someone have Money but be unable to withdraw the displayed total?

Withdrawals require a valid multiple of the bill denomination and sufficient inventory space. Check `/bank` for the actual available amount. (An account that still carries tax reserved under an older version's time-based tax rule keeps that amount reserved until its next collection.)

### Does `/deposit 3` mean $3,000 or three stacks?

It means three bills from the stack in the main hand. At the default $1,000 denomination, that is $3,000. It does not mean three stacks.

### Can the bank withdraw more than one stack?

Yes. Use an amount with the direct command, such as `/withdraw 90k`. The default menu selector itself is capped at one stack.

### Does withdrawing before midnight avoid tax?

Yes, for the withdrawn amount. Tax is charged only on the balance held at the collection moment, and physical cash is untaxed. Cash, however, can be lost or stolen through ordinary gameplay.

### Who receives tax?

Nobody. Daily bank tax and the payment tax remove Money from circulation.

### Are cash and Keys included in `/balance`?

No. It reports bank Money. Physical cash and Keys are separate from that displayed balance.

### Why does `/keys` do something different in Minecraft and Discord?

Minecraft `/keys` opens the Key Shop. Discord `/keys` looks up a Key balance. Always specify the platform when giving instructions.

### Why did mining or killing mobs not progress a Challenge?

Challenges measure earnings from selling their specified materials. The action that obtains an item is not itself the qualifying sale.

### Does buying a special item make it permanent?

Not necessarily. Some special items have time limits, block limits, or both. Read the product's information before buying, including when buying it from another player.

### Does an auction seller need to claim their Money?

No. Sale proceeds are credited automatically. Item claims are for returns such as cancelled or expired listings.

### Does a dupe flag prove the player cheated?

No. Staff must review the evidence. Frozen cash and a case record are not an automatic ban or proof of intent.

### Does closing a dupe case release its cash?

No. Closing the case and releasing frozen value are separate decisions.

### Can a linked Discord account see everyone's private information?

No. Public profiles deliberately include Money and Keys, but not private homes, locations, IP addresses, or staff notes. Staff cases require both approved Discord access and the corresponding Minecraft authority.

### What should a bot do when a detail is uncertain?

Use this reference to identify existing features and the correct platform or command. For live prices, exact rank benefits, current events, active promotions, or changed rules, point the player to the relevant current menu or staff announcement. Do not invent a command, promise that an optional feature is enabled, or turn an adjustable default into a permanent guarantee.
