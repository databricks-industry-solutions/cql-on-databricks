# Welcome tour

The welcome tour is a UI of the [UI App](../ui/README.md). It tells the product's story one step at a time, and each
step ends in a real place: the example measure in the Specification Explorer, or a published notebook.

## What it does

- Steps. Each step has a tab, a figure and an Explore now. The steps are `WELCOME_STEPS` in `src/steps.ts`: add a
  step there and it appears in the tour.
- Intro. `uis.json` lists the tour as the UI App's intro, so `/` opens it the first time a browser opens the App,
  and the bar's welcome button opens it from any UI (`APP-WELCOME`).
- Links. It opens the Specification Explorer by a Specification Explorer URL, never by an import (`APP-UI-LINKS`).

It has no server of its own: it reads the workspace host from the UI App's `/api/workspace-host`.

## Layout

| Path | What it is |
|---|---|
| `src/index.tsx` | The `ui` value the UI App's shell renders (`APP-UI-CONTRACT`) |
| `src/Welcome.tsx` | The tour |
| `src/steps.ts` | The steps, and where each Explore now goes |
| `src/figures/` | The steps' figures |

## Build and test

From the repository root:

```bash
npm run test -w @cql-databricks/welcome
```

The UI App's shell builds the tour with every other UI (`npm run ui:build`). Its requirements are in
[docs/requirements.md](docs/requirements.md).
