// RUN-CLIENT-RESULT-SETS — synthetic reader responses cannot assemble mixed selections.
import { act, renderHook, waitFor } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { useSelectionDerivations, type SelectionDerivationRequest } from "./selection-derivations.ts";

const api = vi.hoisted(() => ({ fetchMeasureMetrics: vi.fn(), fetchCohortFlow: vi.fn() }));
vi.mock("../library-client.ts", () => api);

const request: SelectionDerivationRequest = {
  library: "Synthetic", version: "1",
  scope: { environment: "synthetic", periodStart: "2026-01-01", periodEnd: "2026-12-31", draft: "durable.first" },
  defines: [{ name: "Output", library: "Synthetic", resultType: "Boolean", cohort: { allOf: [], noneOf: [] } }],
  gates: [], scoring: null,
};
function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => { resolve = done; });
  return { promise, resolve };
}
beforeEach(() => { Object.values(api).forEach((fn) => fn.mockReset()); });

describe("complete-selection derivations (RUN-CLIENT-RESULT-SETS)", () => {
  it("never discovers figures without a selected handle", () => {
    const { result } = renderHook(() => useSelectionDerivations(null));
    expect(result.current.metrics).toBeNull();
    expect(api.fetchMeasureMetrics).not.toHaveBeenCalled();
  });

  it("drops old figures immediately and ignores late responses from another selection", async () => {
    const old = deferred<object>();
    api.fetchMeasureMetrics.mockReturnValueOnce(old.promise).mockResolvedValueOnce({ selection: "second" });
    const { result, rerender } = renderHook(({ input }) => useSelectionDerivations(input), {
      initialProps: { input: request },
    });
    rerender({ input: { ...request, scope: { ...request.scope, draft: "durable.second" } } });
    expect(result.current.metrics).toBeNull();
    await waitFor(() => expect(result.current.metrics).toEqual({ selection: "second" }));
    await act(async () => { old.resolve({ selection: "first" }); });
    expect(result.current.metrics).toEqual({ selection: "second" });
    expect(api.fetchMeasureMetrics.mock.calls[1]![3].draft).toBe("durable.second");
  });

  it("shows no figures and no error when the selection has none, never a partial measure", async () => {
    api.fetchMeasureMetrics.mockResolvedValue(null);
    const { result } = renderHook(() => useSelectionDerivations(request));
    await waitFor(() => expect(api.fetchMeasureMetrics).toHaveBeenCalled());
    await act(async () => {});
    expect(result.current).toEqual({ metrics: null, flow: null, error: null, loading: false });
  });

  it("reports a failed read with the server's error, without retaining a partial measure", async () => {
    api.fetchMeasureMetrics.mockRejectedValue(new Error("warehouse unavailable"));
    const { result } = renderHook(() => useSelectionDerivations(request));
    await waitFor(() => expect(result.current.error).toBe("warehouse unavailable"));
    expect(result.current.metrics).toBeNull();
    expect(result.current.loading).toBe(false);
  });
});

describe("figure loading (APP-COMPUTE-ACTIVITY)", () => {
  it("is loading from the first render of a request until its figures settle", async () => {
    const metrics = deferred<object>();
    api.fetchMeasureMetrics.mockReturnValue(metrics.promise);
    const { result } = renderHook(() => useSelectionDerivations(request));
    expect(result.current.loading).toBe(true);
    await act(async () => {});
    expect(result.current.loading).toBe(true);
    await act(async () => { metrics.resolve({ selection: "first" }); });
    expect(result.current.loading).toBe(false);
    expect(result.current.metrics).toEqual({ selection: "first" });
  });

  it("is loading again as soon as the selection changes", async () => {
    api.fetchMeasureMetrics.mockResolvedValueOnce({ selection: "first" }).mockReturnValueOnce(new Promise(() => {}));
    const { result, rerender } = renderHook(({ input }) => useSelectionDerivations(input), {
      initialProps: { input: request },
    });
    await waitFor(() => expect(result.current.loading).toBe(false));
    rerender({ input: { ...request, scope: { ...request.scope, draft: "durable.second" } } });
    expect(result.current.loading).toBe(true);
    expect(result.current.metrics).toBeNull();
  });

  it("is not loading with no request", () => {
    expect(renderHook(() => useSelectionDerivations(null)).result.current.loading).toBe(false);
  });
});
