# Design system

The Explorer's tokens, type scale and component rules (`APP-DESIGN-SYSTEM`, `APP-STYLE-GUIDE`). Token values live in `explorer/web/src/kit/theme.css`. The `--t*` tokens, the resets and the bar every module shares live in `explorer/web/src/kit/chrome.css`. The Specification's components live in `explorer/web/src/specification/measures/measures.css`.

## Type

Three font stacks, one per role (`--font-spec`, `--font-ui`, `--font-code` in `theme.css`):

| Role | Stack starts with | Used for |
|---|---|---|
| spec (serif) | `ui-serif, "Iowan Old Style", Palatino` | headlines, titles, large numbers |
| ui (sans) | `"DM Sans", ui-sans-serif, system-ui` | all chrome: body, controls, labels, menus, buttons, tabs |
| code (mono) | `"DM Mono", "JetBrains Mono", ui-monospace` | CQL source, counts, OIDs, versions |

Use mono only for code or machine data. Words read as prose, such as buttons and field labels, are sans.
Uppercase micro-labels may use mono.

### Type scale

| Step | Size | Weight | Use |
|---|---|---|---|
| `display` | 30px | 700 sans / 400 serif | hero and spec titles, the large population number |
| `title` | 21px | 700 / 400 serif | module titles, `h2` |
| `name` | 19px | 600 serif | Specification headings: population, define, resource type |
| `subtitle` | 16px | 600 / 400 serif | `h3`, popover heads, section titles |
| `body` | 14px | 400 | default prose |
| `control` | 13px | 500–600 | buttons, tabs, list rows, menu items |
| `meta` | 12px | 500 | secondary meta, chips, table cells |
| `caption` | 11px | 500–600 | counts, fine print, badges |
| `micro` | 9.5px | 700 mono | eyebrows, section labels, uppercase and letter-spaced |

New styles pick the nearest step. The current CSS also uses some in-between sizes, such as 10px, 11.5px
and 12.5px, and the spec title is 31px. Line height is 1.5 for chrome and about 1.6 for reading prose. Use
`font-variant-numeric: tabular-nums` for numbers (`.tnum`) and `text-wrap: balance` for headings.

## Color

Colors come from the Databricks palette in `theme.css`: `--lava #FF3621`, `--navy #1B3139`,
`--green #00875C`, `--blue #2272B4`, `--maroon #98102A`, plus navy and oat neutrals.

| Role | Light | Dark | Meaning |
|---|---|---|---|
| ground | `#F9F7F4` (oat-light) | navy-900 | app background |
| surface | `#FFFFFF` | navy | card and document surface |
| surface-2 | `#F1F0EC` | navy-700 | hover fill, insets |
| ink | navy `#1B3139` | oat-light | primary text |
| ink-2 | `#4E636B` | navy-300 | all quiet text: meta, counts, supporting text, placeholders |
| faint | navy-400 | navy-400 | rules, separators, disabled marks; never text |
| line | `#DCE0E2` | oat-light at 14% | borders |
| line-2 | `#EAE9E4` | oat-light at 8% | inner dividers |
| accent (`--tacc`) | lava `#FF3621` | `#FF5F46` | the one bold accent |
| good (`--tgood`) | green `#00875C` | `#42BA91` | numerator, met, pass |
| good-filled (`--tgood-f`) | green `#00875C` | green `#00875C` | solid green fill; does not change in dark |
| info (`--tinfo`) | blue `#2272B4` | `#4299E0` | denominator, informational |
| warn (`--twarn`) | `#7D5319` | `#FCBA33` | exceptions, caution |
| fail (`--tfail`) | maroon `#98102A` | `#BF7080` | exclusions, failure |
| excluded (`--texcl`) | `#4E636B` | navy-400 | out of population |
| explain (`--texpl-w`) | ink at 3.5% | ink at 3.5% | On-state of a two-state bar button |

Most roles have a wash token (`-w`, for example `--tgood-w`) for chip and pill backgrounds.

### Text roles

Text has two inks, `ink` and `ink-2`, so every grey passes 4.5:1 (`APP-STYLE-GUIDE`). A role that must stand out takes
ink and weight. It never takes a lighter grey, because two greys that both pass look the same.

| Role | Style | Examples |
|---|---|---|
| pane title | ink, 600 | Whole document, a selected definition's name |
| label | ink, 500 or more, uppercase micro | INITIAL POPULATION, LAST DATA REFRESH, table heads |
| meta | ink-2, mono | Measure · v1.0.0 · QICore |
| number | ink-2, mono | 8.2%, a nav count |
| supporting | ink-2, sans | a quiet sentence, an inactive tab |

Separators such as `·` and `›` use `faint`.

- Spend the accent once per view: the one primary action, or the active nav element.
- Semantic colors encode state, never decoration.
- Use `info` as the second color for calm secondary information, not another accent.

## Dark and light

Both ship. Dark applies to the workspace (`.mw`) only. The OS preference is the default
(`@media (prefers-color-scheme: dark)`), and the theme toggle sets `data-mw-theme="light|dark"` on `.mw`.
Dark uses navy grounds, lighter navy surfaces, and its own semantic hues tuned for contrast.

## Spacing, radius, shadow

- Radius: 6–8px for small controls, 9px for inputs and toolbar controls, 10–12px for cards, 12px for
  popovers, `999px` for pills.
- Shadow: `--tshadow` for cards, `--pshadow` for popovers and menus.
- Spacing: flex or grid `gap`, in steps of 4, 6, 8, 12, 16 and 24px.
- Layout: white panels on the oat ground.
- Selecting or toggling must not shift siblings. Reserve space for the on-state. Don't change weight or
  size.

## Icons

Icons come from `lucide-react`, re-exported under semantic names in `explorer/web/src/kit/icons.tsx`. Don't use
Unicode glyphs or ad-hoc SVG. Add a new icon there. The one exception is a product's own mark that lucide does
not have, such as `Genie`: it is copied from the Databricks design system into `icons.tsx`, with its source.

- Sizes: 14px inline with text, 15–16px standalone, 18–22px feature glyph.
- Dismiss: `X`. Disclosure: `ChevronDown`, rotated when open. Confirmation: `Check`.
- `Genie`, Genie One's own mark from the Databricks design system, marks what opens or asks Genie (the Genie panel).

Icon-only buttons get a `--tline` hairline and a 9px radius at rest, and `--tline-2` on hover. The only
fill is the icon itself, in the accent when active.

## Controls

### Buttons

| Variant | Look | When |
|---|---|---|
| primary | accent fill, white text | the one primary action per view |
| secondary | surface fill, hairline border | ordinary actions |
| ghost | no fill until hover | toolbar and chrome, icon-only controls |

Buttons use the `control` step, weight 600 and an 8px radius. Disabled is `opacity: .45`.

### Links

Links use the accent color, underlined on hover, and are for navigation. Links that leave the app are
anchors with `target="_blank" rel="noreferrer noopener"`. Never render an in-app primary action as accent
text. Run is a button.

### Tabs

- Lens bar: switches views within an artifact. The active tab has an accent underline only, at constant
  weight, so switching doesn't reflow.
- Pane tabs: switch the arrangement within a pane. Same style as the lens bar.
- View switch: Specification and Analytics as one segmented control, first in the top bar's centre zone. 30px high
  with the bar's outline and radius, sans `ui` 12.5px at one weight, the active segment in the accent wash.
  Same size and place on both tabs, and no height taken from the canvas (`APP-PANE-TABS`, `APP-URL-ROUTING`). The
  Specification tab's document and CQL source are not tabs: an icon toggle in the right zone chooses between them
  (`APP-LOGIC-VIEW`).

### Toolbar

Toolbar controls are outlined, not raised: no fill at rest, a `--tline` hairline, a 9px radius and a 30px
height. On hover, `--tline-2`. A two-state control that is on uses the `--texpl-w` wash.

- The execution control is segmented: a play button (Refresh), then the status label and a caret that opens
  its menu. The menu picks the environment, the warehouse and Automatic. The status label has a fixed width,
  so a new status never moves the bar.
- Expand or Collapse all CQL is an icon toggle at the top right of the Specification's header, not in the bar.
  It is pressed while every block is expanded (`SPEC-CQL-FOLD-ALL`).
- Parameter dropdowns set the execution parameters. The trigger shows the current value, and the popover lists
  the options. Today the measurement period is the only one (`APP-EXEC-PARAMS`).
- The top bar holds the theme, help and tour toggles.

### Waits

A wait with no measured progress shows the breathing arc (`Wait.tsx`): a lava arc on a `--tline` track that grows
and shrinks as it turns. Loading, opening, compiling and reading all use it (`APP-WAIT-INDICATOR`).

- Page size: 30px, above the words, for a wait that fills a page or pane (`PageWait`).
- Inline size: 14px, before the words, for a wait in a line of text (`Spinner`).
- With reduced motion, the arc stops turning and fades slowly.

A run has measured progress, so it shows the hairline bar on the execution control instead (`APP-COMPUTE-ACTIVITY`).

### Menus and popovers

A titled head (`subtitle`) and rows (optional glyph, name, trailing tag), on the `--panel` surface with
`--pshadow`. Row hover fills with `--panel-2`. The active row uses the accent wash only.

The Open page (`APP-HOME`) is white cards on the oat ground: measure cards in a grid, libraries as a compact
list, and the open library in the accent once. The bar's Open button takes the accent wash while the page is the
screen.

The quick switcher (`APP-OPEN-PALETTE`) is the one dialog. It is centred over a scrim, 680px wide, with the
search field on top and a footer of key caps (`kbd`). It uses the same rows. The open library takes the accent
wash, and the keyboard cursor is a `--tinfo` inset ring, so the two never look alike.

## Building the HTML page

`npm run doc:design -w @cql-databricks/explorer` builds `explorer/docs/design-system.html` from this file and
`design-system.tmpl.html` (`explorer/scripts/build-design-doc.mjs`). The output is not gitignored.
