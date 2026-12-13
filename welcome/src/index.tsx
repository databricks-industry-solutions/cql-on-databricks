// APP-WELCOME, APP-UI-CONTRACT — the welcome tour as a UI of the UI App. `uis.json` lists it as the intro, so `/`
// opens it on first run and the bar's welcome button toggles it.
import type { UiModule, UiScreenProps } from "@cql-databricks/ui-kit/contract.ts";
import { themeAttr } from "@cql-databricks/ui-kit/theme.ts";
import { Welcome } from "./Welcome.tsx";
import "./welcome.css";

function WelcomeScreen({ chrome }: UiScreenProps) {
  // The tour closes the way its bar button does: back where the reader opened it from, else the home UI.
  const close = chrome.intro?.onToggle ?? (() => {});
  return <Welcome onClose={close} theme={themeAttr(chrome.theme)} />;
}

export const ui: UiModule = { id: "welcome", Screen: WelcomeScreen };
