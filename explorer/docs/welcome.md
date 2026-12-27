# Welcome Tour

The welcome tour is the Explorer's Welcome module, and it tells the product's story one step at a time (`APP-WELCOME`). Each step ends in a real place: the example measure in the Specification, or a published notebook.

- **Steps:** Each step has a tab, a figure, and an Explore now. The steps are `WELCOME_STEPS` in `web/src/welcome/steps.ts`. To add a step, add it there, and it appears in the tour.
- **Explore Now:** Explore now opens an Explorer URL, under the workspace host the backend reports, or a published notebook's path if the host is unknown. It never opens an import (`APP-UI-LINKS`).
- **Opening:** `/welcome` opens the tour, which an install links to (`DEPLOY-FIRST-RUN`). The shell lists the tour as the Explorer's intro (`web/src/shell/modules.ts`), so `/` opens it the first time a browser opens the App, and the Specification after that. The bar's welcome button opens it from any module.
- **Closing:** Closing the tour returns to where it was opened, else to the Specification.
- **Workspace Host:** The tour has no routes of its own. It reads the workspace host from the App's `/api/workspace-host`.

| Path | What it is |
|---|---|
| `web/src/welcome/index.tsx` | The `MODULE` value the shell renders (`APP-UI-CONTRACT`) |
| `web/src/welcome/Welcome.tsx` | The tour |
| `web/src/welcome/steps.ts` | The steps, and where each Explore now goes |
| `web/src/welcome/figures/` | The steps' figures |
