// APP-VISUALIZER-URL, KNOWLEDGE-LINK-IDENTIFIER — a URL opens the Visualizer on what it names: `?open=Name@version`
// opens that version, `?open=Name` the newest the location holds, and `?env=` the environment. What a link names that
// the reader can't open fails in the page, saying what it named, rather than opening something else.

import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { MemoryRouter, useLocation } from "react-router-dom";
import type { Definition } from "../catalog.ts";
import { currentEnvironment, setCurrentEnvironment } from "../environment.ts";
import { MeasureWorkspace } from "./MeasureWorkspace.tsx";

const cql = (v: string) => `library Example version '${v}'\n\ndefine "Initial Population": true\n`;
const example = (version: string, title: string): Definition => ({
  id: `Example@${version}`, name: "Example", version, location: "store:example.knowledge", title,
  src: `v${version}`, cat: "measure", status: "pub", stat: "", statk: "", mine: false, meta: "", desc: "",
  source: cql(version),
});

const { fetchCurrentVersion } = vi.hoisted(() => ({ fetchCurrentVersion: vi.fn() }));

vi.mock("../library-client.ts", () => ({
  fetchDefinitions: async () => [example("1.0.0", "Example One"), example("2.0.0", "Example Two")],
  fetchLibrarySource: async (_n: string, v: string) => cql(v),
  fetchCurrentVersion,
  fetchSpecification: async () => null,
  fetchDataRequirements: async () => [],
  fetchFolder: async () => ({ entries: [] }),
  fetchLocations: async () => ({ stores: [], folders: [] }),
}));

vi.mock("../run-client.ts", () => ({
  fetchEnvironments: async () => [
    { name: "prod", default: true, catalogs: ["prod"] }, { name: "uat", default: false, catalogs: ["uat"] }],
  fetchWarehouses: async () => ({ warehouses: [], default: null }),
  reopenResults: async () => ({ found: false }),
  runMeasureStreaming: async () => ({ ok: false, error: "no runs in this test" }),
}));

vi.mock("../authoring/diagnostics.ts", () => ({
  translate: async () => ({ ok: false, elm: "", diagnostics: ["not compiled in this test"] }),
}));

beforeEach(() => {
  const store = new Map<string, string>();
  vi.stubGlobal("localStorage", {
    getItem: (k: string) => store.get(k) ?? null,
    setItem: (k: string, v: string) => { store.set(k, v); },
    removeItem: (k: string) => { store.delete(k); },
  });
  fetchCurrentVersion.mockReset();
});
afterEach(() => { vi.unstubAllGlobals(); setCurrentEnvironment(null); });

/** The router's URL, rendered so a test can read what the workspace wrote. */
function Url() {
  const { search } = useLocation();
  return <output data-testid="url">{search}</output>;
}

function open(search: string) {
  // The workspace reads `window.location` as well as the router (`setParams`), as it does under the browser's router.
  const url = `/measures/define?${search}`;
  window.history.replaceState(null, "", url);
  return render(
    <MemoryRouter initialEntries={[url]}>
      <MeasureWorkspace chrome={{ onToggleWelcome: vi.fn(), welcomeOpen: false, theme: "light", onThemeChange: vi.fn() }} />
      <Url />
    </MemoryRouter>);
}

describe("a link to a library (KNOWLEDGE-LINK-IDENTIFIER)", () => {
  it("opens exactly the version a versioned link names", async () => {
    open("open=Example%401.0.0");
    expect(await screen.findByText("Example One")).toBeTruthy();
    expect(fetchCurrentVersion).not.toHaveBeenCalled();
  });

  it("opens the version the server names current when the link names the library alone", async () => {
    fetchCurrentVersion.mockResolvedValue("2.0.0");
    open("open=Example");
    expect(await screen.findByText("Example Two")).toBeTruthy();
    expect(fetchCurrentVersion).toHaveBeenCalledWith("Example", null);
    expect(screen.queryByText("Example One")).toBeNull();
  });

  it("says the library can't be opened, rather than opening another", async () => {
    fetchCurrentVersion.mockRejectedValue(new Error("no library Missing in the default environment"));
    open("open=Missing");
    expect(await screen.findByText("This link can't be opened.")).toBeTruthy();
    expect(screen.getByText("no library Missing in the default environment")).toBeTruthy();
    expect(screen.queryByText("Example One")).toBeNull();
    expect(screen.queryByText("Example Two")).toBeNull();
  });
});

describe("a link to an environment (APP-VISUALIZER-URL)", () => {
  it("opens in the environment the link names", async () => {
    open("env=uat&open=Example%401.0.0");
    await screen.findByText("Example One");
    await waitFor(() => expect(currentEnvironment()).toBe("uat"));
  });

  it("opens in the default when the link names none", async () => {
    open("open=Example%401.0.0");
    await screen.findByText("Example One");
    await waitFor(() => expect(currentEnvironment()).toBe("prod"));
  });

  it("writes a picked environment into the URL, and takes it out again for the default", async () => {
    open("open=Example%401.0.0");
    await screen.findByText("Example One");
    await waitFor(() => expect(currentEnvironment()).toBe("prod"));
    const pick = (name: string) => {
      fireEvent.click(screen.getByRole("button", { name: "Execution control" }));
      fireEvent.click(screen.getByRole("button", { name: /^Environment:/ }));
      fireEvent.click(within(screen.getByRole("listbox", { name: "Environment" })).getByRole("option", { name: new RegExp(name) }));
    };
    pick("uat");
    await waitFor(() => expect(new URLSearchParams(screen.getByTestId("url").textContent ?? "").get("env")).toBe("uat"));
    expect(currentEnvironment()).toBe("uat");
    pick("prod");
    await waitFor(() => expect(new URLSearchParams(screen.getByTestId("url").textContent ?? "").get("env")).toBeNull());
    expect(currentEnvironment()).toBe("prod");
  });

  it("says the environment can't be seen, naming the ones the reader can", async () => {
    open("env=nope&open=Example%401.0.0");
    expect(await screen.findByText(
      "This link opens the environment nope, which you can't see. You can see: prod, uat.")).toBeTruthy();
  });
});
