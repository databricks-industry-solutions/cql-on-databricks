# Design System

This page sets the UI's tokens, type scale, and component rules (`APP-DESIGN-SYSTEM`, `APP-STYLE-GUIDE`). Token values live in `explorer/web/src/kit/theme.css`, which holds the Databricks palette and the semantic set. The `--t*` aliases, the resets, and the top bar that every module shares live in `explorer/web/src/kit/chrome.css`. The Specification's components live in `explorer/web/src/specification/measures/measures.css`. It names colors by token, so it always matches the CSS, and gives sizes in pixels. [screens.md](screens.md) describes how the screen behaves, and this page covers only how it looks.

## Type

The UI uses three font stacks, one per role. `chrome.css` exposes them as `--f-serif`, `--f-ui`, and `--f-mono`, which alias `--font-spec`, `--font-ui`, and `--font-code` in `theme.css`. `--f-serif-display`, the serif for display titles, aliases the same serif stack.

| Role | Token | Used For |
|---|---|---|
| spec (serif) | `--f-serif` | headlines and titles |
| ui (sans) | `--f-ui` | all chrome: body, controls, labels, menus, buttons, and tabs |
| code (mono) | `--f-mono` | CQL source, counts, large figures, OIDs, and versions |

Use mono only for code or machine data. Words that read as prose, such as buttons and field labels, are sans. Uppercase micro-labels may use mono.

### Type Scale

| Step | Size | Weight | Use |
|---|---|---|---|
| `display` | 30px | 700 mono / 400 serif | hero titles, the large population number |
| `title` | 21px | 700 / 400 serif | module titles, `h2` |
| `name` | 19px | 600 serif | Specification headings: population, define, resource type |
| `subtitle` | 16px | 600 / 400 serif | `h3`, popover heads, section titles |
| `body` | 14px | 400 | default prose |
| `control` | 13px | 500 to 600 | buttons, tabs, list rows, menu items |
| `meta` | 12px | 500 | secondary meta, chips, table cells |
| `caption` | 11px | 500 to 600 | counts, fine print, badges |
| `micro` | 9.5px | 700 mono | eyebrows and section labels, uppercase and letter-spaced |

New styles pick the nearest step. The current CSS also uses in-between sizes, such as 10px, 11.5px, and 12.5px, and the Specification's title is its own step, 31px serif at 600. Line height is 1.5 for chrome and about 1.6 for reading prose. Use `font-variant-numeric: tabular-nums` for numbers (`.tnum`) and `text-wrap: balance` for headings.

## Color

The role tokens below alias the semantic set in `theme.css`. Each one has a light and a dark value, set in `chrome.css`.

| Role | Token | Meaning |
|---|---|---|
| ground | `--canvas` | app background |
| surface | `--panel` | card and document surface |
| surface 2 | `--panel-2` | hover fill, insets |
| ink | `--tink` | primary text |
| ink 2 | `--tink-2` | all quiet text: meta, counts, supporting text, and placeholders |
| faint | `--tfaint` | rules, separators, and disabled marks. Never text |
| line | `--tline` | borders |
| line 2 | `--tline-2` | inner dividers, hover borders, and hover fills |
| accent | `--tacc` | the one bold accent |
| good | `--tgood` | numerator, met, and pass |
| good filled | `--tgood-f` | solid green fill. The same in both themes |
| info | `--tinfo` | denominator and informational |
| warn | `--twarn` | exceptions and caution |
| fail | `--tfail` | exclusions and failure |
| excluded | `--texcl` | out of population |
| explain | `--texpl-w` | the on-state of a two-state button |

Most roles have a wash token (`-w`, for example `--tgood-w`) for chip and pill backgrounds. `--tacc-h` and `--tacc-w` cover the accent's hover and selection wash.

### Text Roles

Text has two inks, `--tink` and `--tink-2`, so every gray passes 4.5:1 (`APP-STYLE-GUIDE`). A role that must stand out takes ink and weight, never a lighter gray, because two grays that both pass look the same.

| Role | Style | Examples |
|---|---|---|
| pane title | ink, 600 | Whole document, a selected definition's name |
| label | ink, 500 or more, uppercase micro | Initial Population, last data refresh, table heads |
| meta | ink 2, mono | Measure, version, QICore |
| number | ink 2, mono | a rate, a nav count |
| supporting | ink 2, sans | a quiet sentence, an inactive tab |

Separators such as `·` and `›` use `--tfaint`.

- **One Accent:** Spend the accent once per view, on the one primary action or the active nav element.
- **Semantic Colors:** Semantic colors encode state, never decoration.
- **Second Color:** Use `--tinfo` as the second color for calm secondary information, not as another accent.

## Dark and Light

Both themes ship. Dark applies to the workspace (`.mw`) only. The OS preference is the default, and the Appearance toggle sets `data-mw-theme="light"` or `data-mw-theme="dark"` on `.mw`. Dark uses navy grounds, lighter navy surfaces, and its own semantic hues tuned for contrast.

## Spacing, Radius, and Shadow

- **Radius:** 6 to 8px for small controls, 9px for inputs and toolbar controls, 10 to 12px for cards, 12px for popovers, and 999px for pills.
- **Shadow:** `--tshadow` for cards, and `--pshadow` for popovers and menus.
- **Spacing:** Flex or grid `gap`, in steps of 4, 6, 8, 12, 16, and 24px.
- **Layout:** White panels on the oat ground.
- **Stable Layout:** Selecting or toggling never shifts siblings. Reserve space for the on-state, and don't change weight or size (`APP-STABLE-LAYOUT`).

## Icons

Icons come from `lucide-react`, re-exported under semantic names in `explorer/web/src/kit/icons.tsx`. Don't use Unicode glyphs or ad hoc SVG, and add a new icon there. The one exception is a product's own mark that lucide doesn't have, such as `Genie`, which is copied from the Databricks design system into `icons.tsx` with its source.

- **Sizes:** 14px inline with text, 15 to 16px standalone, and 18 to 22px for a feature glyph.
- **Common Icons:** `X` dismisses, `ChevronDown` discloses (rotated when open), and `Check` confirms.
- **Genie:** `Genie` marks what opens or asks Genie, such as the Genie panel's button.

## Controls

### Buttons

| Variant | Look | When |
|---|---|---|
| primary | accent fill, white text | the one primary action per view |
| secondary | surface fill, hairline border | ordinary actions |
| ghost | no fill until hover | toolbar and chrome, icon-only controls |

Buttons use the `control` step, weight 600, and an 8px radius. A disabled button fades and keeps its size.

The bar's icon-only buttons (`.mw-icon-btn`) are outlined, not raised: 30px square, a `--tline` hairline, a 9px radius, and no fill at rest. Hover fills them with `--tline-2`, and a pressed two-state button takes the `--texpl-w` wash with its glyph in the accent. A disabled one keeps its outline and size, and only its glyph fades.

### Links

Links use the accent color, are underlined on hover, and are for navigation. A link that leaves the App is an anchor with `target="_blank" rel="noreferrer noopener"`. Never render an in-app primary action as accent text: Refresh is a button.

### Tabs

- **Pane Tabs:** A tab is a button in the strip, styled as meta text. The active tab has an accent underline only, at constant weight, so switching doesn't reflow.
- **View Switch:** Specification and Analytics are one segmented control, first in the top bar's center zone. It's 30px high, with the bar's outline and radius, sans `control` text at one weight, and the active segment in the accent wash. It has the same size and place on both tabs, and it takes no height from the canvas (`APP-PANE-TABS`).

### Top Bar

- **Execution Control:** A play button (Refresh), then the status label and a caret, as one segmented control. The status label is a fixed 150px wide, so a new status never moves the bar.
- **Parameter Dropdowns:** The trigger shows the current value, and the popover lists the options (`APP-EXEC-PARAMS`).
- **Specification Tools:** The CQL toggle, Expand all CQL, and Export PDF are icon buttons in the right zone. Expand all CQL is pressed while every block is expanded (`SPEC-CQL-FOLD-ALL`).

### Waits

A wait with no measured progress shows the breathing arc (`explorer/web/src/specification/measures/Wait.tsx`): a lava arc on a `--tline` track that grows and shrinks as it turns. Loading, opening, compiling, and reading all use it (`APP-WAIT-INDICATOR`).

- **Page Size:** 30px, above the words, for a wait that fills a page or pane (`PageWait`).
- **Inline Size:** 14px, before the words, for a wait in a line of text (`Spinner`).
- **Reduced Motion:** The arc stops turning and fades slowly.

A run has measured progress, so it shows the hairline bar on the execution control instead (`APP-COMPUTE-ACTIVITY`).

### Menus and Popovers

A menu or popover has a titled head (`subtitle`) and rows (an optional glyph, a name, and a trailing tag), on the `--panel` surface with `--pshadow`. Row hover fills with `--panel-2`, and the active row uses the accent wash only.

The Open page (`APP-HOME`) is white cards on the oat ground: measure cards in a grid, other libraries as a compact list, and the open library in the accent once. The bar's Open button takes the accent wash while the page is the screen.

The quick switcher (`APP-OPEN-PALETTE`) is centered over a scrim, 680px wide, with the search field on top and a footer of key caps (`kbd`), and it uses the same rows. The open library takes the accent wash, and the keyboard cursor is a `--tinfo` inset ring, so the two never look alike.
