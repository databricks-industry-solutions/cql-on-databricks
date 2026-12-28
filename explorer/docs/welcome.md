# Welcome Tour

The welcome tour is the Explorer's Welcome module and its intro (`APP-WELCOME`). It tells the product's story in five steps (What CQL is, Quality management, Open medical models, Agents, and How it works), and each step has a tab, a figure, and one or two links into the product.

- **Links:** A link opens either the example measure, by an Explorer URL such as `/explorer/define?mode=static` (`APP-MODULE-LINKS`), or a published notebook in a new tab. A notebook link uses the workspace host from the App's `/api/workspace-host`. When the deployment reports no host, the tour shows the notebook's path as text instead.
- **Opening:** `/welcome` opens the tour, and an install links to it (`DEPLOY-FIRST-RUN`). The shell lists the tour as the intro in `web/src/shell/modules.ts`, so the first visit to `/` redirects to it, and later visits go to the Specification. The bar's welcome button opens it from any module.
- **Closing:** Closing the tour returns to where it was opened, or else to the Specification.
- **Adding a Step:** The steps are `WELCOME_STEPS` in `web/src/welcome/steps.ts`. A step added there appears in the tour. The tour has no server routes.

| Path | What It Is |
|---|---|
| `web/src/welcome/index.tsx` | The `MODULE` value the shell renders (`APP-MODULE-CONTRACT`) |
| `web/src/welcome/Welcome.tsx` | The tour |
| `web/src/welcome/steps.ts` | The steps and their links |
| `web/src/welcome/figures/` | The steps' figures |
