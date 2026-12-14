// APP-UI-CONTRACT — the Specification Explorer as a UI of the UI App. The shell renders `Screen` for every path under /explorer.
import type { UiModule, UiScreenProps } from "@cql-databricks/ui-kit/contract.ts";
import { MeasureWorkspace } from "./measures/MeasureWorkspace.tsx";
import { EXPLORER_ID } from "./ui-id.ts";
import "./measures/measures.css";

function ExplorerScreen({ chrome }: UiScreenProps) {
  return <MeasureWorkspace chrome={chrome} />;
}

export const ui: UiModule = { id: EXPLORER_ID, Screen: ExplorerScreen };
