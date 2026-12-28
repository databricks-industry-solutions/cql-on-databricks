// APP-WELCOME, APP-MODULE-CONTRACT — the welcome tour, a module of the Explorer. The shell lists it as the intro, so `/`
// opens it on first run and the bar's welcome button toggles it.
import type { Module, ScreenProps } from "../kit/contract.ts";
import { themeAttr } from "../kit/theme.ts";
import { Welcome } from "./Welcome.tsx";
import "./welcome.css";

function WelcomeScreen({ chrome }: ScreenProps) {
  // The tour closes the way its bar button does: back where the reader opened it from, else the home module.
  const close = chrome.intro?.onToggle ?? (() => {});
  return <Welcome onClose={close} theme={themeAttr(chrome.theme)} />;
}

export const MODULE: Module = { id: "welcome", title: "Welcome", Screen: WelcomeScreen };
