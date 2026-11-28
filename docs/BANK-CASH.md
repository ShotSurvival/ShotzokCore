# Bank and Cash operations

The bank is the existing Money account. Keys remain separate. See
[SHOTZOKCORE](SHOTZOKCORE.md#bank-physical-cash-and-dupe-review) for the behavior
contract. Bank and cash state lives in the Money SQLite database (schema
versions 10–12); configuration is the strict `bank.yml` (`config-version: 1`).

Permissions (all names are configurable under `permissions` in `bank.yml`):
`shotzokcore.bank.use` (default true) for player Bank access,
`shotzokcore.bank.reload` (default op) for `/bank reload` and `/dupe reload`,
and `shotzokcore.dupe.review` / `shotzokcore.dupe.resolve` (default op) for
cash case review; see [Staff workflow](#staff-workflow).

## Player commands and menus

- `/bank`: balance, available balance, next tax charge, deposit, withdraw,
  and independent Shop/Auction funding choices.
- `/withdraw [amount]` and `/deposit [bills]`: direct aliases for `/bank withdraw`
  and `/bank deposit`. `/withdraw` opens the amount menu; `/withdraw 5k` withdraws
  $5,000, `/deposit` deposits all held bills, and `/deposit 3` deposits three.
  `/deposit all` deposits every valid cash stack in the 36 storage slots in one
  transfer (unreadable stacks stay put). `/withdraw all` withdraws as many whole bills
  as the available balance pays for and the inventory can hold, topping up existing
  same-denomination stacks first.
  Aliases share the original permissions, validation and durable transfer flow.
- `/bank withdraw <amount>`: money amounts such as `2k`, `90k` or `100000`.
  The amount must be positive and an exact multiple of the bill denomination.
  Larger withdrawals produce multiple stacks of up to 64 bills, subject to free
  inventory slots. `/bank withdraw` and the GUI button open a Money Shop-style
  selection screen: preview at 13, Cancel at 4, Withdraw/total at 22 and the same
  +/-1, 8, 16, 32 buttons. The menu caps selections at one stack (default 64),
  including custom input; larger amounts are available through the direct command.
  Clicking the preview opens custom amount entry; clients
  without dialogs get a chest button for private chat with cancel and a two-minute
  timeout. Custom entry updates the selection; the Withdraw button confirms it.
  Successful withdrawals retain the selected amount, like Money Shop purchases.
  A 53-item stack has 53 independently authenticated claims, a $1000 Bill(s) name
  and Total: $53,000 lore. Normal split/merge gestures partition these identities.
  The bill and withdraw-preview names remain configurable in `bank.yml`.
  Changing the display template does not invalidate existing cash; old stacks
  receive the current name when reconstructed by a normal split/merge gesture.
- `/bank deposit`: deposits the whole cash stack in the main hand only.
- Right-click cash in the main hand to deposit one bill. Sneak + right-click
  deposits that held stack only; other inventory slots and the offhand are untouched.
  Cash never activates the clicked block or enters an entity. The existing permission,
  inventory barrier, authentication, frozen-cash checks and durable deposit apply.
  Legacy bundles still require a whole-stack deposit; a single-bill click cannot split them.
- `/bank deposit <bills>`: deposits exactly that many bills from the held stack;
  `/bank deposit 3` with five held bills leaves two. Other slots never contribute.
  An empty/non-cash hand does nothing; requesting more bills than held is rejected.
  Legacy bundles remain depositable as a whole; newly withdrawn cash uses individual bills.
- Successful deposits and withdrawals show their committed amount, such as
  `Deposited $3k` or `Withdrew $2k`, only after durable completion. Formatting never
  rounds the completed value down; exact full amounts are used when needed.

Cash inside containers must be taken out before deposit/purchase. Cash only
requires enough loose cash; Cash then bank uses available loose cash first.
Only the required whole bills are exchanged from physical stacks; the remaining
bills stay cash. Legacy bundle items are still exchanged as a whole. Change and the full converted value of a rejected
purchase remain in the bank, as stated in the funding preference lore. Defaults
remain Bank only for both purchase types. Preferences use playerdata PDC, shared
by Bank and `/settings` → Economy through one `FundingPreferences` implementation.
Old bundles retain their value and remain depositable in full. Existing unfinished
rebundle journals still recover normally; new Bank actions only deposit or withdraw.
Physical cash has an enchantment shine by default, controlled by optional
`cash.glint: true` in `bank.yml` (missing means true). It is a visual override,
not a new enchantment or a change to a bill's authenticated claim. Existing
loose cash updates in online player/ender inventories, on the cursor and in
open real containers, one player per second; a pending cash transfer is never
modified. Offline and unloaded cash updates when it is next accessible, and
cash stored inside a shulker or other container item updates after removal.
Players split and combine physical bills through ordinary inventory gestures. Cash inside vanilla bundle items
can be redeemed after removal, but new insertion is blocked because vanilla
bundle interactions split stack counts without partitioning bill identities.
Invalid and frozen cash both display `This cash is invalid` in a red action bar.

The shared inventory barrier holds items during an exchange. A durable SQLite
plan precedes every inventory mutation. An independent read of primary saved
playerdata must prove the operation receipt before completion. Shop's journal
and Auction's delivery entitlement continue to recover purchased items.
Deposit capacity is checked before cash removal and reserved against concurrent
incoming Money credits, so another payment cannot fill that space mid-transfer.

## Sell earnings as cash

`/settings` → Economy → **Sell Earnings as Cash** defaults on. A completed sale
strictly above `bank.yml`'s optional `cash.sell-payout-threshold` (default `$1,000`)
converts its whole-bill portion through the normal durable withdrawal flow.
For example, `$2,500.37` produces two `$1,000` bills and leaves `$500.37` banked.
Exactly `$1,000` stays banked. The existing bill denomination remains authoritative.
With the preference off, all earnings remain in the bank. Sell GUI and Sell Axe
share the same completed-receipt notification; Challenge progress retains the full sale.
The sale's `+%total%` action bar stays visible when cash is delivered; the
internal withdrawal does not send a second `Withdrew` action bar or Bank success
sound. Direct `/withdraw` still gives its normal feedback.

The withdrawal is capped by that sale's total, available bank funds and inventory
capacity, topping up compatible bill stacks first. Cash that does not fit stays
banked. Conversion runs only for an online player in their ordinary inventory
view, with Bank access and no competing item transfer. Offline, busy or disabled
Bank paths leave the already committed earnings banked. A restart before cash
preparation also leaves earnings banked; once prepared, the existing cash journal
and saved-playerdata proof recover delivery. A deterministic sale-specific cash
operation prevents a repeated payout request from withdrawing twice. Sell waits
for cash delivery before returning to its origin menu. No historical
receipt scan converts older sales or unrelated bank funds.

A `bank.yml` without `cash.sell-payout-threshold` uses the code-level `$1,000`
fallback, and stored player settings default the preference on. Category
layouts in an existing `settings.yml` are never rewritten: to show the toggle in
a customized file, add the `settings.sell-cash-payout` label and list
`sell-cash-payout` in the Economy category yourself.

## Tax

Bank tax is charged at collection time. At every collection boundary (every UTC
midnight by default, or every `period-hours / 24`th UTC midnight counted from
the Unix epoch) the account is charged the per-period rate on the balance it
holds at that moment: 5% of the balance at midnight by default
(`tax.daily-percent: "5.00"`), or for example 3% per 48 hours with
`tax.period-hours: 48` and `tax.period-percent: "3.00"`. `period-hours` must be
a multiple of 24 from 24 to 720, and the per-period rate must divide into whole
0.01% steps per day. How long the money sat in the bank during the period does
not matter; a deposit made a minute before collection pays the full rate and
money spent before collection pays nothing. Sub-cent remainders carry forward
to the next collection, including on an empty account, and a charge can never
exceed the balance. Offline periods compound one collection at a time and catch
up before any posting; a bounded sweep also processes offline balances. Polling
frequency never changes the result, and a replayed or restarted collection is
never charged twice. No tax predates initial activation.

Nothing accrues between collections, so nothing is reserved: the whole balance
is available to withdraw, pay or spend. The Bank menu's `%tax%` (and
`%tax-exact%`) is the next charge, i.e. what the next collection would take if
the balance stayed as it is now; it rises after a credit and falls after a
debit.

The switch from the earlier time-weighted rule is a one-time transition. An
account whose stored state still holds whole cents accrued under that rule
keeps them reserved until its first collection under this build, so a debit
still cannot spend them. At that collection only the sub-cent carry is kept:
the old whole cents are dropped (forgiven) and the ordinary charge on the
balance at that moment applies instead, never both. A withdrawal blocked by
such legacy reserved tax uses `messages.tax-reserved` with exact
`%available%`, `%tax%` and optional `%balance%` values from a fresh Bank
snapshot. Ordinary insufficient funds retains its own message. A `bank.yml`
without this optional key uses its insufficient-funds message instead; the
loader does not insert the new section.

The initial default daily rate is 5%; later rate changes start next midnight
UTC. A second rate for that same boundary replaces the pending one (Money
schema 12), because a rate that has not started has charged nothing; changing
back to the running rate cancels the pending change. Effective rates stay
immutable. The rate in force when a collection boundary is reached applies to
that collection (a change effective at the boundary itself applies from the
next one). Set the rate to zero to end future charges. `/pay` separately burns
`tax.payment-percent` (default 3%, rounded down to cents): $1,000,000 sent gives
$970,000 to the recipient.
Sinks are accounting records, not treasury accounts that staff can spend.

## Staff workflow

Discord case alerts use a configurable rich embed: status colour, case
number, value, cash state, usernames, assigned reviewer, detection evidence,
latest update, an in-game review command and the case update timestamp. Names and
evidence pass through the same readable presentation as the review GUI. The
`webhook.embed` templates support Discord Markdown; dynamic values are literal
and mentions disabled. Fields are bounded within the
[Discord embed limits](https://docs.discord.com/developers/resources/message#embed-object-embed-limits).
Delivery uses [confirmed webhook execution](https://docs.discord.com/developers/resources/webhook#execute-webhook)
before acknowledging the case revision. Retries retain the existing backoff and
at-least-once semantics. A `bank.yml` without `webhook.embed`, or with
`webhook.embed.enabled: false`, sends the plain-text `webhook.title` and
`webhook.content` template instead. When the Discord bot is enabled and
`channels.dupes` is set in `discord.yml`, the bot delivers dupe cases instead of
the webhook (see [DISCORD](DISCORD.md#staff-cases-and-delivery)).

`/dupe` opens a 54-slot Reports-style queue with 45 cases per page. Its filter
cycles Open / Investigating / Closed / All. Previous and next preserve the queue
context. Clicking opens a separate 27-slot detail screen; it does not assign the
case or send an audit dump to chat. Assignment is an explicit button.

Evidence, Notes and History have dedicated screens. Event pages contain up to ten
entries with usernames, dates, readable actions and wrapped detail text. Internal
UUIDs are resolved at display time and remain unchanged in the audit trail. Unknown
names display Unknown player. Notes do not reassign or reopen a case. Supported
clients get native text inputs; the chest fallback offers private chat input with
cancellation and a two-minute timeout. Confirmations expire after 30 seconds and
bind the recipient, action, reason, operation and exact case revision.

Release cash, Return value to bank and Close case explain their different effects
before confirmation. A status-only closure does not release money. Case membership
groups a duplicated stack into one incident rather than creating one alert per bill.
Existing schema-10 cases are backfilled into schema 11 without changing their evidence.
Advanced commands remain available; `/dupe view` and `/dupe history` open menus for
players. Console output retains concise command support.

```text
/dupe view <case>
/dupe history <case> [before-event]
/dupe note <case> <text>
/dupe resolve <case> <reason>
/dupe dismiss <case> <reason>
/dupe release <case> <reason>
/dupe reissue <case> <known-player> <reason>
/dupe confirm <code>
/dupe retry <online-player>
```

Review requires `shotzokcore.dupe.review`. Financial resolution, status closure
and recovery retry require `shotzokcore.dupe.resolve`. Both default to operators.
Resolve/dismiss records a status without releasing frozen value. Release is an
explicit false-positive decision; related open cases block it. Reissue retires
unspent frozen claims and credits their existing backing to a named player's
bank, never minting new money. Both require a reason, a 30-second confirmation,
unchanged case revision and permission recheck. Replayed decisions apply once.
Reissue supports at most 2,304 outstanding bill claims per decision and refuses spent
backing or unfinished inventory transfers.

Confirmed copies freeze together, including rebundled descendants. Failed
authentication cannot freeze authentic claims. Bounded live observations cover
online inventories, ender chests, opened containers and newly dropped items.
Personal and ender storage is observed only through its owner's UUID and slot.
Opening an ender chest or inspecting it/the inventory through staff tools does
not create another observation location. The open-container pass covers world
storage; separate slots and separate owners remain distinct for copy detection.
One player is scanned per second, at most 1,024 item observations per second; a
larger scan (many full shulkers) finishes over the following seconds. A flag
always re-reads the earlier location live, so it needs simultaneous copies.
Unseen offline/unloaded storage is not exhaustively scanned. Copied items cannot
be redeemed twice, but detecting a spent copy cannot reverse an already-completed
innocent trade. There is no guarantee that Minecraft can never copy an item,
no automatic player ban, and no blanket high-ping restriction.

An ambiguous save or a freeze during a pending transfer can leave that player
held for review. `/dupe retry` repeats existing proof checks; it never overrides
an inventory mismatch. A reviewed release can allow a frozen pending transfer
to finish before retry. Preserve Money including WAL and primary-world playerdata
together; never delete pending rows, recreate backing, or restore only one side.

## Configuration and deployment

`bank.yml` is installed on first start if absent. Existing files are strict and
never merged. `/bank reload` or `/dupe reload` validates the complete candidate.
`enabled: false` hides player Bank access while protections, recovery and recorded
tax obligations continue. The shipped `settings.yml` includes a Bank button; an
existing `settings.yml` is preserved, so add that button yourself if you want it.

To enable webhook alerts, put a Discord webhook URL in the environment variable
named by `webhook.environment-variable` (default `SHOTSURVIVAL_DUPE_WEBHOOK`)
for the server process and restart. The shared Reports HTTPS dispatcher
disables mentions and never logs the endpoint. Durable per-case notification
versions coalesce updates and retry with bounded backoff. A crash after Discord
accepts but before the local acknowledgement may repeat a notification. Without
an endpoint, cases are still stored locally, just without alerts.

Before upgrading, back up plugin data and primary-world playerdata together and
install the jar while the server is stopped. Never hot-unload it. On a test
server, check Java and Bedrock menu navigation, transfer/restart recovery,
cash-funded purchases, both portal types, ender-chest click/drag/hotbar/bundle
paths, piston behavior and staff alerts. Automated tests do not cover sound,
colour or in-game feel.

## Cash in inventories

Cash gestures preserve each bill's original identity. Inventory clicks support
whole-stack pickup, right-click half pickup, single-bill placement, merging to
64, shift transfer, double-click collection and controlled single/whole-stack
dropping. Player and hopper pickup plus hopper transfer partition identities as
well. Native dropped-item merging remains blocked. Ender-chest checks count
individual bill values and cash in shulkers, bundles and other container items;
single-bill placement can use the last available space. Ordinary container
moves still use Minecraft saving: duplicate identities resulting from a crash
cannot redeem twice, but world storage is not an atomic cross-container journal.

Multi-slot drags of cash are always cancelled, because Paper restores the
original cursor after a cancelled drag and writing split stacks during the
event would duplicate every bill. On the next tick the plugin re-reads the
restored cursor and, only if it still holds exactly the dragged bills, spreads
them like vanilla: one bill per slot for a right-drag, an even share for a
left-drag. Cash never enters an entity: item frames, allays and armor stands
would copy one item of the held stack together with its full identity list, so
interacting with an entity while holding cash is refused. Copper golems may not
use a container that holds cash, as source or destination, because they split
stacks without an inventory-move event.

Shift-clicking cash in the player's own inventory moves it between main storage
and the hotbar; the 2x2 crafting inputs and restricted inventories stay
protected. Inventory Q, Ctrl+Q and cursor drops throw cash forwards with the
normal pickup delay. The drop goes through the ordinary player-drop event, so
the drop delay (`cash.drop-delay-millis`) and protection listeners apply once.
A cancelled or failed drop restores the original slot or cursor without
duplicating bill identities. Ordinary held-item drops keep the vanilla path.

Withdrawals top up existing stacks of the same denomination first (keeping their
identities, up to 64 each) and only then use empty slots, so withdrawing 17 twice
gives one stack of 34. If the inventory cannot hold the whole withdrawal, the
entire plan is rejected. Completion messages appear only after the
saved-playerdata proof and ledger commit, including after recovery, and recovery
never delivers twice.

Cash and Cash-then-bank checkouts in the Money Shop keep the current purchase
screen open, including its selected quantity. Buy, quantity changes and
navigation wait while cash removal is pending; leaving to the hub waits for both
the cash and the product-delivery barriers. Completion does not reopen a screen
the player has closed.

The earlier split/merge player commands and the Organize Cash button were
removed. New player transfers only create deposit or withdrawal plans; old
rebundle journals are still decoded and recovered, and legacy bundles still
deposit in full.
