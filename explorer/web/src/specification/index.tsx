// APP-MODULE-CONTRACT — the Specification module. The shell renders `Screen` for every path under /explorer.
import type { Module, ScreenProps } from "../kit/contract.ts";
import { MeasureWorkspace } from "./measures/MeasureWorkspace.tsx";
import { SPECIFICATION_ID } from "./module-id.ts";
import "./measures/measures.css";

function SpecificationScreen({ chrome }: ScreenProps) {
  return <MeasureWorkspace chrome={chrome} />;
}

export const MODULE: Module = { id: SPECIFICATION_ID, title: "Specification", Screen: SpecificationScreen };
