# Screens

How the Specification Explorer's screen is laid out, and how a reader moves around it. The measure's figures are in [specification.md](specification.md) and [analytics.md](analytics.md). Visual tokens are in [design-system.md](design-system.md).

## Top Bar

The top bar has three zones (`EXPLORER-TOP-BAR`).

- **Left:** the Open button (`APP-HOME`), then a breadcrumb of the open measure, its title over its source line.
- **Centre:** the Specification and Analytics switch (`APP-PANE-TABS`), then the compute controls: the execution parameter dropdowns and the execution control.
- **Right:** on the Specification tab only, its tools: the CQL toggle, Expand all CQL and Export PDF. Then the Genie panel's button, and the app toggles for the welcome tour and Appearance.

The Export PDF button, in the Specification tab's tools after Expand all CQL, prints the Specification through the browser, which saves it as a PDF. The PDF holds the whole document, with its figures and inline charts, and names the environment and the refresh its figures come from (`SPEC-EXPORT-PDF`).

The right zone aligns to its end, so the Specification tab's tools leave when the reader moves to Analytics, and no other control moves. The Open page shows only the left and right zones. Every centre control is 30px high, and the zones never overlap at any width. The breadcrumb gives way first, by its ellipsis. Below 880px of bar width, the run status shows its dot only and the Open button shows its glyph only. Below 700px, the centre's gaps and the view switch narrow. A hidden word stays the control's accessible name and tooltip.

Controls keep their places when others change (`APP-STABLE-LAYOUT`). Within a tab, controls appear always and disable when idle. Active state uses color or underline, never weight or size.

The Specification and Analytics switch is one segmented control, with role `tab` on each segment. The arrow keys move between segments, wrapping, and select the one they land on. Its segments set the view in the URL (`APP-URL-ROUTING`). The Specification segment returns to the view the reader last had on it (`APP-LOGIC-VIEW`).

## Panes

The left and right panes each have a one-button size control that cycles through normal, expanded, collapsed and back to normal (`APP-PANE-STATE`). When collapsed, a pane shows a rail of its tab glyphs, and clicking one both expands the pane and selects that tab.

Every tab in the right pane is always selectable (`APP-INSPECTOR`). Its body names what it has, or, if it is empty, why. The layout does not reflow when tabs become available. The right pane's tabs hold data about the selected definition, its return type, runtime profile and terminology bindings (`APP-WORKBENCH`). Pane scope is resolved once per tab.

The tab strips use one control (`APP-PANE-TABS`), and a tab is a button in the strip, styled as meta text with constant weight, so switching does not reflow.

## Navigation

The define nav is a tree with indentation per level. Section headings have a distinct size and case, and a vertical guide rail connects each heading to its rows (`APP-NAV-DEPTH`). The nav filters definitions by type, population membership and return type. A badge shows active filters, and selecting a definition highlights its dependencies (`APP-NAV-FILTER`).

Every nav row shows the same figure as its section, resolved by the page's figure resolver. Share is a data bar, right-aligned and growing leftward from the figure, in a track of fixed width (`APP-NAV-METRIC`). Every top-level section, library group and definition is collapsible on its own, with a caret. An Expand all / Collapse all control drives whichever sections are present (`APP-SPEC-COLLAPSE`).

The define nav and the Specification page render one model, derived from the compiled ELM, so the two cannot disagree (`APP-SPEC-MODEL`). The Scope tab lists a scope's libraries (`DOC-SCOPE-OPEN`).

## Open Page and Quick Switcher

The Open page, `/explorer/open`, lists the libraries of one source, so the reader can choose one to read (`APP-HOME`). A source is the picked environment's knowledge, one of its stores, or a workspace folder that the reader browses one level at a time with a breadcrumb. Changing the source browses and opens nothing (`DOC-OPEN-SAVE`). Recent is a rail in the page's left space. Each library reopens at its own location, and the open library is marked. Neither the query nor the kind filter narrows Recent.

The main column lists the folder's subfolders, then each measure as a card and the libraries as a compact list. A card shows its title, then chips for the facts its measure declares (`BIND-DISCOVER-MEASURE-FACTS`): the scoring, Higher is better or Lower is better, what one result is about (Per patient or Per encounter), and the data model. Then come two lines of description, the CQL name and the version. The foot shows its size and older versions as their own buttons. A fact the measure does not declare has no chip. The chips take no semantic hue, and the card has no colored edge.

A query that matches only a description shows the passage around the match, marked. More info opens the card across the row, with the whole description, the CQL library and version, the data model, where it is read from, and its versions. The open library is marked once.

The quick switcher opens any library without leaving the screen (`APP-OPEN-PALETTE`). Its shortcut is ⌘K on macOS and Ctrl+K elsewhere. It is a centred dialog, and its search field has focus when it opens. With no query, it lists Recent, then the source's folders, measures and libraries. A query matches a library's name, title and description, and a name or title match ranks first. Older versions of a library fold under the newest. The arrow keys move, Enter opens, and Escape closes and returns focus to where it was. Browse all goes to the Open page.

A library opened from a workspace folder is read as the signed-in user (`APP-WORKSPACE-FOLDER`). A failed read shows its error (`KNOWLEDGE-FAIL-LOUD`). Nothing the explorer opens is written back (`APP-READ-ONLY`).

## CQL Source

The Specification tab shows the logic in two views, the document and the CQL source (`APP-LOGIC-VIEW`). The CQL toggle is an icon button, pressed while the CQL source shows. Its accessible name is CQL source in both states, and its tooltip says what a press does: Show the CQL source or Show the document.

The CQL source shows the CQL of the open library and of every library it includes, read-only. It has one card per library, the open library first, then an Included libraries break and each include in the order the translator resolved them (`APP-DEP-NAV`). Each card is its full height and never scrolls vertically, so the pane's scroll is the only one. The code does not soft-wrap. A long line scrolls sideways inside its card, and each line is numbered. A card's header names the library, its version, its line count and its role, and stays pinned while its code is on screen. An include longer than 300 lines starts folded to its header and a button that opens it in full.

Selecting a define in the nav keeps the reader there: the define's library unfolds, and its statement is marked and scrolled into view. A heading lands on the open library's header. Switching views keeps the selected define. The view is in the URL: `/explorer/define` for the document, and `/explorer/cql` for the CQL source.

A citation opens its CQL block. Each block is closed by default, and the Expand all CQL control sets every block at once (`SPEC-CQL-FOLD-ALL`, `SPEC-CQL-VIEW`).

Each criterion section behaves like a notebook cell, with a hover hairline margin bar and context actions: Run, Copy, Genie and Focus mode (`APP-SPEC-CELLS`).

## Genie Panel

The Genie panel hosts Genie One's View in a full-height panel at the right edge of the workspace (`APP-GENIE-PANEL`). It is opened from the bar, or with Control and the backtick key, and it sits over the inspector.

Each question is one `view_ask` call to the Genie One MCP server. The Specification Explorer's backend makes the call as the signed-in user (`SEC-OBO`), in an MCP Apps session it holds for that user. A follow-up continues the same Genie conversation, and each turn links into Genie One. The View runs in a sandboxed frame on the UI App's own origin, through the MCP Apps host SDK. The frame allows `allow-same-origin`, `'unsafe-eval'` and the domains its resource declares. The backend forwards only the View's own tools and resource.

What is open goes at the top of the question as text, behind a removable chip, because `view_ask` takes only the question. That is the environment, the library and version, the location, the define, the period and the page's link (`APP-EXPLORER-URL`). Genie One reaches the agent's tools when the agent is connected (`DEPLOY-AGENT-REGISTRATION`). A deployment that did not set the panel up says so in the panel (`DEPLOY-WITHOUT-ADMIN`).

## Links

The address bar always links to what is on screen. The view is the path, `define`, `cql` or `analytics`. Its query parameters are `section` (the Analytics section), `env` (an environment by name, else the default), `at` (a location, `RUN-ADDRESS-LOCATION`), `open` (a library as `Name@version`, or `Name` for its newest version, `KNOWLEDGE-LINK-IDENTIFIER`), `crit` (a define) and `mode` (the execution mode, `static` or `deck`). The Specification Explorer reads `mode` once, when it opens, and then drops it from the address. Picking an environment writes `env`, and removes it for the default. The environment is kept nowhere else.

A link to an environment the reader cannot see, or to a library the location does not hold, fails in the page. The page says what the link named. For an environment, it names the ones the reader can see. Whoever opens a link runs it as themselves, on the data they can read, and Refresh says so (`APP-EXPLORER-URL`). Every path under a UI is that UI's, so a reload or a shared link opens the same screen (`APP-UI-URLS`).

## Environment and Compute

The execution control sits at the top of the page. It holds a Refresh button with a play icon, then a trigger with a fixed-width status label and a caret (`APP-EXECUTION-PILL`). The trigger opens a menu of the environment, the SQL warehouse and the update mode. Its tooltip names all three and the full status. The compute pill lists the SQL warehouses the signed-in user can see. The default is the deployment's warehouse, and SQL warehouses with unlimited queries are excluded (`APP-COMPUTE-TARGET`).

The reader can change the measurement period and any parameters the measure declares. Each is a dropdown in the toolbar's parameter bar. The measurement period offers the current calendar year and the four before it, and no other year (`APP-EXEC-PARAMS`). The measure opens in the default environment, in Automatic (`DOC-ENVIRONMENT-PICKER`, `APP-UPDATE-MODE`).

The execution control's status label names the step while work runs. A hairline progress bar runs along the trigger's bottom edge from a run's compile until the figures arrive (`APP-COMPUTE-ACTIVITY`). A failed figure read is a failed status. Each error banner has a close button, and closing hides that one failure, while the next failure shows again (`APP-ERROR-DISMISS`).

Every wait with no measured progress shows the same breathing arc, and the design system specifies its sizes and reduced-motion behavior (`APP-WAIT-INDICATOR`, [design-system.md](design-system.md)).
