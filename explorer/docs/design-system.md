# Design System

The UI's tokens, type scale and component rules (`APP-DESIGN-SYSTEM`, `APP-STYLE-GUIDE`). Token values live in `explorer/web/src/kit/theme.css`, which holds the Databricks palette and the semantic set. The `--t*` aliases, the resets and the top bar that every UI shares live in `explorer/web/src/kit/chrome.css`. The Explorer's components live in `explorer/web/src/specification/measures/measures.css`. This page names tokens rather than values, so it does not drift from the CSS.

## Type

Three font stacks, one per role. `chrome.css` exposes them as `--f-serif`, `--f-ui` and `--f-mono`, which alias `--font-spec`, `--font-ui` and `--font-code` in `theme.css`:

| Role | Token | Used for |
|---|---|---|
| spec (serif) | `--f-serif` | headlines, titles, large numbers |
| ui (sans) | `--f-ui` | all chrome: body, controls, labels, menus, buttons, tabs |
| code (mono) | `--f-mono` | CQL source, counts, OIDs, versions |

Use mono only for code or machine data. Words read as prose, such as buttons and field labels, are sans. Uppercase micro-labels may use mono.

### Type Scale

| Step | Size | Weight | Use |
|---|---|---|---|
| `display` | 30px | 700 sans / 400 serif | hero and spec titles, the large population number |
| `title` | 21px | 700 / 400 serif | module titles, `h2` |
| `name` | 19px | 600 serif | Specification headings: population, define, resource type |
| `subtitle` | 16px | 600 / 400 serif | `h3`, popover heads, section titles |
| `body` | 14px | 400 | default prose |
| `control` | 13px | 500 to 600 | buttons, tabs, list rows, menu items |
| `meta` | 12px | 500 | secondary meta, chips, table cells |
| `caption` | 11px | 500 to 600 | counts, fine print, badges |
| `micro` | 9.5px | 700 mono | eyebrows, section labels, uppercase and letter-spaced |

New styles pick the nearest step. The current CSS also uses some in-between sizes, such as 10px, 11.5px and 12.5px, and the spec title is 31px. Line height is 1.5 for chrome and about 1.6 for reading prose. Use `font-variant-numeric: tabular-nums` for numbers (`.tnum`) and `text-wrap: balance` for headings.

## Color

The role tokens below alias the semantic set in `theme.css`. Each one has a light and a dark value, set in `chrome.css`.

| Role | Token | Meaning |
|---|---|---|
| ground | `--canvas` | app background |
| surface | `--panel` | card and document surface |
| surface 2 | `--panel-2` | hover fill, insets |
| ink | `--tink` | primary text |
| ink 2 | `--tink-2` | all quiet text: meta, counts, supporting text, placeholders |
| faint | `--tfaint` | rules, separators, disabled marks. Never text |
| line | `--tline` | borders |
| line 2 | `--tline-2` | inner dividers, hover borders |
| accent | `--tacc` | the one bold accent |
| good | `--tgood` | numerator, met, pass |
| good filled | `--tgood-f` | solid green fill. The same in both registers |
| info | `--tinfo` | denominator, informational |
| warn | `--twarn` | exceptions, caution |
| fail | `--tfail` | exclusions, failure |
| excluded | `--texcl` | out of population |
| explain | `--texpl-w` | the on-state of a two-state bar button |

Most roles have a wash token (`-w`, for example `--tgood-w`) for chip and pill backgrounds. `--tacc-h` and `--tacc-w` cover the accent's hover and selection wash.

### Text Roles

Text has two inks, `--tink` and `--tink-2`, so every grey passes 4.5:1 (`APP-STYLE-GUIDE`). A role that must stand out takes ink and weight. It never takes a lighter grey, because two greys that both pass look the same.

| Role | Style | Examples |
|---|---|---|
| pane title | ink, 600 | Whole document, a selected definition's name |
| label | ink, 500 or more, uppercase micro | Initial Population, last data refresh, table heads |
| meta | ink 2, mono | Measure, version, QICore |
| number | ink 2, mono | a rate, a nav count |
| supporting | ink 2, sans | a quiet sentence, an inactive tab |

Separators such as `·` and `›` use `--tfaint`.

- Spend the accent once per view: on the one primary action, or the active nav element.
- Semantic colors encode state, never decoration.
- Use `--tinfo` as the second color for calm secondary information, not as another accent.

## Dark and Light

Both ship. Dark applies to the workspace (`.mw`) only. The OS preference is the default, and the theme toggle sets `data-mw-theme="light"` or `data-mw-theme="dark"` on `.mw`. Dark uses navy grounds, lighter navy surfaces, and its own semantic hues tuned for contrast.

## Spacing, Radius, and Shadow

- Radius: 6 to 8px for small controls, 9px for inputs and toolbar controls, 10 to 12px for cards, 12px for popovers, and 999px for pills.
- Shadow: `--tshadow` for cards, `--pshadow` for popovers and menus.
- Spacing: flex or grid `gap`, in steps of 4, 6, 8, 12, 16 and 24px.
- Layout: white panels on the oat ground.
- Selecting or toggling must not shift siblings. Reserve space for the on-state. Don't change weight or size.

## Icons

Icons come from `lucide-react`, re-exported under semantic names in `explorer/web/src/kit/icons.tsx`. Don't use Unicode glyphs or ad-hoc SVG. Add a new icon there. The one exception is a product's own mark that lucide does not have, such as `Genie`. That mark is copied from the Databricks design system into `icons.tsx`, with its source.

- Sizes: 14px inline with text, 15 to 16px standalone, 18 to 22px feature glyph.
- Dismiss: `X`. Disclosure: `ChevronDown`, rotated when open. Confirmation: `Check`.
- `Genie` marks what opens or asks Genie, such as the Genie panel.

Icon-only buttons get a `--tline` hairline and a 9px radius at rest, and `--tline-2` on hover. The only fill is the icon itself, in the accent when active.

## Controls

### Buttons

| Variant | Look | When |
|---|---|---|
| primary | accent fill, white text | the one primary action per view |
| secondary | surface fill, hairline border | ordinary actions |
| ghost | no fill until hover | toolbar and chrome, icon-only controls |

Buttons use the `control` step, weight 600 and an 8px radius. Disabled is `opacity: .45`.

### Links

Links use the accent color, underlined on hover, and are for navigation. Links that leave the app are anchors with `target="_blank" rel="noreferrer noopener"`. Never render an in-app primary action as accent text. Run is a button.

### Tabs

- Lens bar: switches views within an artifact. The active tab has an accent underline only, at constant weight, so switching doesn't reflow.
- Pane tabs: switch the arrangement within a pane. Same style as the lens bar.
- View switch: Specification and Analytics as one segmented control, first in the top bar's center zone. It is 30px high, with the bar's outline and radius, sans `control` text at one weight, and the active segment in the accent wash. It has the same size and place on both tabs, and it takes no height from the canvas (`APP-PANE-TABS`, `APP-URL-ROUTING`). The Specification tab's document and CQL source are not tabs. An icon toggle in the right zone chooses between them (`APP-LOGIC-VIEW`).

### Toolbar

Toolbar controls are outlined, not raised: no fill at rest, a `--tline` hairline, a 9px radius and a 30px height. On hover, `--tline-2`. A two-state control that is on uses the `--texpl-w` wash.

- The execution control is segmented: a play button (Refresh), then the status label and a caret that opens its menu. The menu picks the environment, the warehouse and Automatic. The status label has a fixed width, so a new status never moves the bar.
- Expand or Collapse all CQL is an icon toggle at the top right of the Specification's header, not in the bar. It is pressed while every block is expanded (`SPEC-CQL-FOLD-ALL`).
- Parameter dropdowns set the execution parameters. The trigger shows the current value, and the popover lists the options. The measurement period is the only one today (`APP-EXEC-PARAMS`).
- The top bar holds the theme, help and tour toggles.

### Waits

A wait with no measured progress shows the breathing arc (`Wait.tsx`): a lava arc on a `--tline` track that grows and shrinks as it turns. Loading, opening, compiling and reading all use it (`APP-WAIT-INDICATOR`).

- Page size: 30px, above the words, for a wait that fills a page or pane (`PageWait`).
- Inline size: 14px, before the words, for a wait in a line of text (`Spinner`).
- With reduced motion, the arc stops turning and fades slowly.

A run has measured progress, so it shows the hairline bar on the execution control instead (`APP-COMPUTE-ACTIVITY`).

### Menus and Popovers

A titled head (`subtitle`) and rows (optional glyph, name, trailing tag), on the `--panel` surface with `--pshadow`. Row hover fills with `--panel-2`. The active row uses the accent wash only.

The Open page (`APP-HOME`) is white cards on the oat ground: measure cards in a grid, libraries as a compact list, and the open library in the accent once. The bar's Open button takes the accent wash while the page is the screen.

The quick switcher (`APP-OPEN-PALETTE`) is the one dialog. It is centered over a scrim, 680px wide, with the search field on top and a footer of key caps (`kbd`). It uses the same rows. The open library takes the accent wash, and the keyboard cursor is a `--tinfo` inset ring, so the two never look alike.
