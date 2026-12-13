// APP-UI-CONTRACT — the Visualizer as a UI of the UI App. The shell renders `Screen` for every path under /visualizer.
import type { UiModule, UiScreenProps } from "@cql-databricks/ui-kit/contract.ts";
import { MeasureWorkspace } from "./measures/MeasureWorkspace.tsx";
import { VISUALIZER_ID } from "./ui-id.ts";
import "./measures/measures.css";

function VisualizerScreen({ chrome }: UiScreenProps) {
  return <MeasureWorkspace chrome={chrome} />;
}

export const ui: UiModule = { id: VISUALIZER_ID, Screen: VisualizerScreen };
