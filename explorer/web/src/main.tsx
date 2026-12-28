// APP-EXPLORER-HOST — the Explorer's web SPA: every module, one router, the chrome they share.
// APP-URL-ROUTING — BrowserRouter enables URL-driven navigation so refresh preserves state.
import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { BrowserRouter } from "react-router-dom";
// The shared styles load FIRST, before any module's: a module's rule of equal specificity then wins, as its own.
import "./kit/theme.css";
import "./kit/chrome.css";
import { installRevisionRefresh } from "./kit/data-cache.ts";
import { home, intro, modules } from "./shell/modules.ts";
import { Shell } from "./shell/Shell.tsx";

// PERF-CLIENT-REVISION — re-check the server's revision when the tab becomes visible again, which is
// the one moment the revision header cannot cover (returning to a tab issues no request). Installed
// HERE because the data cache is app-lifetime: a component's mount is not, and installing per mount
// would add and drop the listener on every navigation.
installRevisionRefresh();

const root = document.getElementById("root");
if (!root) throw new Error("missing #root");
createRoot(root).render(
  <StrictMode>
    <BrowserRouter>
      <Shell modules={modules} home={home} intro={intro} />
    </BrowserRouter>
  </StrictMode>,
);
