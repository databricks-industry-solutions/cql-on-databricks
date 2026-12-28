# Screens

The Specification module's screen is a top bar over three columns: the left pane, the reading column, and the right pane. This page covers how the screen is laid out and how a reader moves around it. The document and its figures are in [specification.md](specification.md), the Analytics tab is in [analytics.md](analytics.md), and the visual rules are in [design-system.md](design-system.md).

## Top Bar

The top bar has three zones that never overlap at any width (`EXPLORER-TOP-BAR`).

- **Left:** The Open button (`APP-HOME`), then a breadcrumb of the open measure, its title over its source line.
- **Center:** The Specification and Analytics switch (`APP-PANE-TABS`), then the execution parameter dropdowns and the execution control.
- **Right:** With a measure open, the Specification tab's tools (the CQL toggle, Expand all CQL, and Export PDF), then the Genie panel's button. Last come the app's own toggles for the welcome tour and Appearance.

The right zone is right-aligned, so the Specification tab's tools disappear on Analytics and no other control moves (`APP-STABLE-LAYOUT`). The Open page shows only the left zone and the app toggles. When the bar narrows, the breadcrumb shortens first, with an ellipsis. Below 880px of bar width, the run status shows its dot only and the Open button its glyph only. Below 700px, the center's gaps and the view switch narrow. A hidden word stays the control's accessible name and tooltip.

The Specification and Analytics switch is one segmented control, with role `tab` on each segment. The arrow keys move between segments, wrapping, and select the one they land on. Each segment sets the view in the URL (`APP-URL-ROUTING`), and the Specification segment returns to the view the reader last had on it (`APP-LOGIC-VIEW`).

Export PDF prints the Specification through the browser, which saves it as a PDF. The PDF holds the whole document, with its figures and inline charts, and names the environment and the refresh its figures come from (`SPEC-EXPORT-PDF`).

## Panes

The left and right panes each have a one-button size control that cycles through normal, expanded, collapsed, and back to normal (`APP-PANE-STATE`). A collapsed pane shows a rail of its tab glyphs, and clicking one both expands the pane and selects that tab.

The right pane holds data about the selected definition in three tabs: Details, Demographics, and Terminology (`APP-WORKBENCH`). The selection is resolved once, in the chip at the pane's head, and every tab reads it. Every tab is always selectable, and its body says what it has or, if it's empty, why, so the layout doesn't reflow when a tab gains content (`APP-INSPECTOR`).

## Navigation

The left pane has two tabs: Outline, which lists the definitions in published order, and Composition, a tree rooted at the populations (`SPEC-NAV-COMPOSITION`). While a scope is open, a Scope tab lists its libraries (`DOC-SCOPE-OPEN`). The nav and the document render one model, derived from the compiled ELM, so the two always agree (`APP-SPEC-MODEL`).

The nav indents each level, gives section headings a distinct size and case, and connects each heading to its rows with a vertical guide rail (`APP-NAV-DEPTH`). A text filter narrows it by what the reader types, and a filter popover by Type, Population, and Data type, with a badge on the filter icon that counts the active categories. Selecting a definition highlights its dependencies (`APP-NAV-FILTER`). Every row shows the same figure as its section in the document, with its share as a data bar of fixed width that grows leftward from the figure (`APP-NAV-METRIC`).

## Open Page and Quick Switcher

The Open page, `/explorer/open`, lists the libraries of one source, so the reader can choose one to read (`APP-HOME`). A source is the picked environment's knowledge, one of its stores, or a workspace folder that the reader browses one level at a time with a breadcrumb. Changing the source browses and opens nothing (`DOC-OPEN-SAVE`). A Recent rail on the left lists recently opened libraries. Each one reopens at its own location, and the open library is marked. Neither the query nor the kind filter narrows Recent.

The main column lists the folder's subfolders, then each measure as a card, then the other libraries as a compact list. A card shows its title, then a chip for each fact its measure declares (`BIND-DISCOVER-MEASURE-FACTS`): the scoring, Higher is better or Lower is better, what one result is about (Per patient or Per encounter), and the data model. A fact the measure doesn't declare has no chip. Two lines of description, the CQL name, and the version follow, and the card's foot shows its size and its older versions as their own buttons. A query that matches only a description shows the passage around the match, marked. More info opens the card across the row, with the whole description, the CQL library and version, the data model, where it's read from, and its versions.

The quick switcher opens any library without leaving the screen (`APP-OPEN-PALETTE`). Its shortcut is ⌘K on macOS and Ctrl+K elsewhere, and its search field has focus when it opens. With no query, it lists Recent, then the source's folders, measures, and libraries. A query matches a library's name, title, and description, and a name or title match ranks first. Older versions of a library fold under the newest. The arrow keys move, Enter opens, and Escape closes and returns focus to where it was. Browse all goes to the Open page.

A library opened from a workspace folder is read as the signed-in user, a failed read shows its error (`KNOWLEDGE-FAIL-LOUD`), and nothing the Explorer opens is written back (`APP-READ-ONLY`).

## CQL Source

The Specification tab shows the logic in two views, the document and the CQL source (`APP-LOGIC-VIEW`). The CQL toggle is an icon button, pressed while the CQL source shows. Its accessible name is CQL source in both states, and its tooltip says what a press does: Show the CQL source or Show the document. The view is in the URL: `/explorer/define` for the document, and `/explorer/cql` for the CQL source.

The CQL source shows the CQL of the open library and of every library it includes, read-only, with one card per library. The open library comes first, then an Included libraries break, then each include in the order the translator resolved them (`APP-DEP-NAV`). Each card is its full height, so the pane's scroll is the only one. The code doesn't soft-wrap, so a long line scrolls sideways inside its card, and each line is numbered. A card's header shows the library, its version, its line count, and its role, and stays pinned while its code is on screen. An include longer than 300 lines starts folded to its header and a button that opens it in full.

In the CQL source, selecting a define in the nav keeps the reader there: the define's library unfolds, and its statement is marked and scrolled into view. A heading lands on the open library's header. Switching views keeps the selected define.

## Genie Panel

The Genie panel hosts Genie One's View in a full-height panel at the right edge of the workspace, over the inspector (`APP-GENIE-PANEL`). It opens from the bar's Genie button, or with Control and the backtick key.

A question starts with one `view_ask` call to the Genie One MCP server, and the View then follows the answer through its own tools. The Explorer's backend makes every call as the signed-in user (`SEC-OBO`), in an MCP Apps session it holds for that user, and forwards only the View's own tools and resource. A follow-up continues the same Genie conversation, and each turn links into Genie One. The View runs in a sandboxed frame on the Explorer App's own origin, through the MCP Apps host SDK. The frame's sandbox allows `allow-same-origin`, and its Content-Security-Policy allows `'unsafe-eval'` and the domains the View's resource declares.

Because `view_ask` takes only the question, the Explorer adds what is open to the top of the question as text, behind a removable chip: the environment, the library and version, the location, the define, the period, and the page's link (`APP-EXPLORER-URL`). Genie One reaches the agent's tools when the agent is connected (`DEPLOY-AGENT-REGISTRATION`). If the deployment didn't set the panel up, the panel says so (`DEPLOY-WITHOUT-ADMIN`).

## Environment and Compute

The execution control is a Refresh button with a play icon, then a trigger with a fixed-width status label and a caret (`APP-EXECUTION-PILL`). The trigger opens a menu of the environment, the SQL warehouse, and the update mode, and its tooltip names all three and the full status. The warehouse list holds the SQL warehouses the signed-in user can see, except REALTIME ones, because they run only read queries and every run writes tables. The default is the deployment's warehouse (`APP-COMPUTE-TARGET`).

A measure opens in the default environment, in the Automatic update mode, so it starts processing on open (`DOC-ENVIRONMENT-PICKER`, `APP-UPDATE-MODE`). The measurement period is a dropdown beside the execution control, and it offers the current calendar year and the four before it (`APP-EXEC-PARAMS`).

While work runs, the status label names the step, and a hairline progress bar runs along the trigger's bottom edge from a run's compile until the figures arrive (`APP-COMPUTE-ACTIVITY`). If the figures can't be read, the status shows a failure. Each error banner has a close button, which hides that failure only, and the next failure shows again (`APP-ERROR-DISMISS`).

## Links

The address bar always links to what is on screen (`APP-EXPLORER-URL`). The view is the path: `open`, `define`, `cql`, or `analytics`. Every query parameter is optional.

| Parameter | Sets |
|---|---|
| `env` | The environment, by name. The default environment when absent |
| `at` | The location (`RUN-ADDRESS-LOCATION`) |
| `open` | The library, as `Name@version`, or `Name` for its newest version (`KNOWLEDGE-LINK-IDENTIFIER`) |
| `crit` | The selected define |
| `nav` | The left pane's tab: `outline`, `composition`, or `scope` |
| `section` | The Analytics section |
| `mode` | The execution mode a link opens in, `static` or `deck`. The Explorer reads it once, when it opens, and then drops it from the address |

Picking an environment writes `env`, and picking the default removes it. The environment is kept nowhere else. A link to an environment the reader can't see, or to a library the location doesn't hold, fails in the page, which says what the link named and, for an environment, lists the ones the reader can see. Whoever opens a link runs it as themselves, on the data they can read, and Refresh's tooltip says so. Every path under a module is that module's, so a reload or a shared link opens the same screen (`APP-MODULE-URLS`).
