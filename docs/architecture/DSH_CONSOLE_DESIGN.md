# DSH console visual system: what we adopted, and what is still unproven

Status: **design contract + implementation record.** The visual acceptance it promises is NOT
reached; see §5. Written 2026-11-11.

Chinese summary（中文摘要）: 控制台（MCA 自己的 Compose 页面，不是官方 DSH 页）建立了单一度量契约与
共享行组件，做法参照一个外部社区客户端的信息架构纪律。代码已编译、几何与纪律已由 14 例测试钉住，
但**真机观感对比未取得**，因此视觉验收仍为 NOT_RUN。

## 1. Why the console needed its own system

The console was a flat list of `DshConsoleSection(title, rows)` rendered as plain label/value text
rows, with page padding and section gaps written as literal `dp` at each call site. Nothing tied
those numbers together, so every new section was free to invent its own rhythm.

The reference client we compared against (external, AGPL-3.0, semantics only — no code or text
copied) does the opposite: one `SettingsMetrics` class owns the whole geometry, one shared row
widget renders every entry, and each group carries one colour identity.

## 2. The contract we adopted

`DshConsoleMetrics` (feature/dsh-workspace/.../ui/DshConsoleMetrics.kt) is geometry only:

| value | dp | why |
| --- | --- | --- |
| inset | 16 | card edge to leading slot, also trailing inset |
| iconSlot | 32 | a row without an icon keeps the slot, so text never shifts |
| iconGlyph | 18 | glyph inside a filled disc |
| lineGlyph | 20 | standalone line icon / chevron |
| iconGap | 12 | slot to text |
| textStart | 60 | `inset + iconSlot + iconGap` |
| rowHeight / rowHeightTwoLine | 52 / 64 | minimum height with and without a subtitle |
| groupHorizontal / pageGutter | 16 / 16 | must stay equal, so a stacked group adds no second gutter |
| groupSpacing | 24 | owned by the group, so pages must not add an arrangement gap |
| sectionHeaderTop | 24 | owned by the page, once, above the first group |
| rowSeparatorInset | = textStart | a divider starts under the text column, not under the icon |

Colour, typography, shape and icon identity deliberately stay OUT of this file: the row
composables read every colour from `MaterialTheme.colorScheme`, so a parallel palette cannot
appear.

## 3. Components

`DshConsoleRows.kt` provides `DshConsoleGroup` (optional header + card body), `DshConsoleTile`
(the row: icon · title(+subtitle) · value · trailing; tappable only when `onClick != null`),
`DshConsoleIconDisc`, `DshConsoleLineIcon`, `DshConsoleValueChip`, `DshConsoleRowSeparator`, plus
`DshConsoleGroupHue` (AI / ABILITIES / APPEARANCE / GENERAL / HOSTS / HELP) and
`DshConsoleValueTone` (NEUTRAL / GOOD / WARN / BAD / INFO).

One group = one hue is structural, not a convention: the group publishes its hue through a
`staticCompositionLocalOf`, and a tile with `hue = null` inherits it.

Known theme limitation, recorded rather than hidden: `McaTheme` mirrors `tertiary` onto
`secondary`, so `APPEARANCE` and `ABILITIES` currently resolve to the same container pair. That is
the existing single-accent decision, not a new palette; the enum-to-role mapping in
`DshConsoleIconDisc` is the only place to change if a third hue is ever introduced.

## 4. Integration, and what did not change

`DshConsoleScreen.kt` renders each projection section through `DshConsoleGroup`, one
`DshConsoleTile` per row and `DshConsoleRowSeparator` between them, with the page padding switched
to `DshConsoleMetrics` constants. The projection's own `DshConsoleTone` enum was NOT renamed: a
private `toValueTone()` adapter sits at the projection/visual boundary, because the tone belongs to
the frozen projection contract asserted by `DshConsoleProjectorTest`.

Every intent, label and disabled rule is unchanged. No row was added, removed or reordered.

## 5. Verification, precisely

Enforced by `DshConsoleRowsTest`, 14 executed JVM cases, 0 skipped, 0 failed:

- geometry identities (`textStart == inset + iconSlot + iconGap` == 60dp, `rowSeparatorInset ==
  textStart`, `groupHorizontal == pageGutter`, the 52/64 pair, the 24dp rhythm, glyphs smaller than
  the slot, every metric strictly positive);
- enum rosters (6 hues, 5 tones, exact names) so rotating hues cannot silently change;
- source-text discipline on `DshConsoleRows.kt`: no `Color(0x`, no numeric `.dp`/`.sp` literal, must
  use `MaterialTheme.colorScheme` and `DshConsoleMetrics`;
- source-text discipline on `DshConsoleScreen.kt`: must use `DshConsoleGroup` / `DshConsoleTile` /
  the three metrics constants, and must NOT contain the old `Arrangement.spacedBy(20` or
  `vertical = 12.dp`.

Now proven on a real device (2026-11-11, artifacts in
`artifacts/dsh-verify/20261111-0400-console/`):

- The console page renders end to end: 运行状态 就绪 / 第 7-8 代 / loopback origin / 首帧已渲染 /
  模型绑定 已绑定, plus 命令执行, 账号 and 手机能力 groups. Bringing it to a device exposed two
  long-standing defects, both now fixed: a capability detail that exceeded the contract's
  200-character bound (it failed EVERY snapshot, so the page showed an error instead of the
  console), and an unbounded value text that squeezed the title column to one character per line.
- HARD_LOCK 9.3: two judged rounds are recorded, both dark - default text scale
  (`dark-console.png`) and 1.3 text scale (`largfont-dark-console.png`). Rhythm, separators, tone
  legibility and the large-font stress of the title/value split all pass.

Still NOT_RUN, stated rather than assumed:
- the light/dark pairing at 1.3 text scale;
- landscape / tablet three-column reflow of the console;
- measured contrast ratios (the judgement above is visual, not numeric);
- exercising the console's own action rows.

## 6. To close it

Reach the console on a device carrying this build, capture the section list in light and dark, at
default and enlarged font scale, and compare the rhythm against the table in §2. Until then this
document is a contract plus a test suite, not a visual acceptance.
