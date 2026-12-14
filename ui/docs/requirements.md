# UI App requirements

Requirements the UI App owns: the one Databricks App that serves every UI, and the shell and kit they share.
Requirements that span features, and the rule for where a requirement lives, are in
[`docs/requirements.md`](../../docs/requirements.md). Each ID is stable, unique across every registry, and cited
from code (`PROC-CITE-REQ`). A requirement that stops being true is deleted, with every citation of it
(`PROC-CURRENT-DEFINITION`).

A UI is one product surface people open in a browser: the Specification Explorer, the welcome tour, a review UI. The UI App is
the Databricks App `cql-databricks-ui` that serves them all.

| ID | Requirement |
|---|---|
| `APP-UI-HOST` | One Databricks App, `cql-databricks-ui`, serves every UI. It serves the UIs that `uis.json` lists (`ui/server/src/cql_databricks_ui/uis.json`), in that order: each UI's id, its title, its npm package and, for a UI with routes of its own, the Python module that exposes its `UI`. The list also names the home UI and the intro. The server reads the list at startup and the shell's build reads the same file, so the browser and the server serve the same UIs. Neither the server's code nor the shell's names a UI: a UI is added by listing it. A bad id, a repeated id, a `home` or `intro` that names no listed UI, or a server module whose `UI` is missing or carries another id fails the App at startup and the shell's build. |
| `APP-UI-CONTRACT` | A UI's server exposes one `UI` value: its id, the user API scopes its routes call with, and a `mount` that builds its routers from what the host shares (the compiler's client and the environments). A mount also names the stores its responses depend on, which move the cache revision (`PERF-CACHE-REVISION`), and which of its GETs a browser may cache, as an allowlist. A UI's web package exports one `ui` value: its id and the screen the shell renders. The shell hands every screen the chrome every UI shares: the reader's appearance and the intro's toggle. The kit (`ui/kit`) holds what every UI shares: this contract, the top bar, the theme store, the icons, the design tokens and the data cache. A UI depends on the kit and the host's contract, and the host imports no UI. |
| `APP-UI-URLS` | A UI's id is the first segment of its paths (`/explorer/define`) and the prefix of its routes (`/api/explorer/...`). The host serves `/`, `/assets` and the routes every UI shares: `/api/health`, `/api/workspace-host`, `/api/environments`, `/api/cache/...` and `/api/debug/...`. The host refuses a UI that serves a route outside its own prefix. `/` opens the intro the first time a browser opens it, and the home UI after that. A path whose first segment names no UI fails in the page, saying what it named and listing the UIs; nothing else opens in its place. Every path under a UI is that UI's, so a reload or a shared link opens the same screen. |
| `APP-UI-LINKS` | A UI reaches another UI only by a URL, as any link would, never by importing it or sharing its state. The welcome tour opens the Specification Explorer by a Specification Explorer URL (`APP-EXPLORER-URL`). |
| `APP-UI-SCOPES` | A user API scope belongs to the App, not to one UI, so the App declares the host's scopes and every hosted UI's together, and no more. Each UI declares its own in its `UI`, and a test fails when the bundle's `user_api_scopes` differ from their union. A UI that needs a new scope widens every UI's token, and every user consents to the new set once. |
