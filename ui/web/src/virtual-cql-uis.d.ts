// APP-UI-HOST — the module vite.config.ts builds from uis.json.
declare module "virtual:cql-uis" {
  import type { UiModule } from "@cql-databricks/ui-kit/contract.ts";
  export interface ListedUi { id: string; title: string; ui: UiModule }
  export const uis: ListedUi[];
  export const home: string;
  export const intro: string | null;
}
