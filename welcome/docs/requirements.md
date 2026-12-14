# Welcome tour requirements

Requirements the welcome tour owns. Requirements that span features, and the rule for where a requirement lives,
are in [`docs/requirements.md`](../../docs/requirements.md). Each ID is stable, unique across every registry, and
cited from code (`PROC-CITE-REQ`). A requirement that stops being true is deleted, with every citation of it
(`PROC-CURRENT-DEFINITION`).

| ID | Requirement |
|---|---|
| `APP-WELCOME` | The welcome tour is a UI of the UI App (`APP-UI-HOST`) and its intro. It tells the product's story one step at a time: what CQL is, quality management, open medical models, agents, and how it runs. Each step has a tab, a figure, and an Explore now that opens a real place: the example measure in a view and an execution mode, by a Specification Explorer URL (`APP-UI-LINKS`, `APP-DEFAULT-EXAMPLE`), or a published notebook (`SVC-EXAMPLE-NOTEBOOKS`) under the workspace host the backend reports, else its path. It is at `/welcome`, which an install links to (`DEPLOY-FIRST-RUN`). `/` opens it the first time a browser opens the App, and the bar's welcome button opens it from any UI. Closing it returns to where it was opened, else to the home UI. It names no capability the product does not have. |
