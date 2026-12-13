// APP-GENIE-PANEL, DEPLOY-WITHOUT-ADMIN, APP-STABLE-LAYOUT — the Genie panel: off says so, a question carries the
// context, a follow-up continues the conversation, and the chip and Escape behave like the workspace's overlays.

import { act, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";

const status = vi.fn();
const ask = vi.fn();

vi.mock("../genie-client.ts", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../genie-client.ts")>()),
  fetchGenieStatus: () => status(),
  askGenie: (question: string, conversationId?: string) => ask(question, conversationId),
}));
// The View itself is exercised in GenieView.test.tsx; here it only marks where a turn rendered.
vi.mock("./GenieView.tsx", () => ({ GenieView: () => <div data-testid="genie-view" /> }));

const { GeniePanel } = await import("./GeniePanel.tsx");

const CONTEXT = { environment: "default", library: "Lib", version: "1.0.0", define: "Numerator" };

function start(conversationId: string) {
  return {
    tool: { name: "view_ask", inputSchema: { type: "object" } },
    arguments: {},
    result: { content: [], structuredContent: { conversation_id: conversationId, deep_link: `https://genie.example/${conversationId}` } },
    resource: { uri: "ui://genie/mcp-app.html", text: "<html></html>" },
  };
}

async function submit(text: string) {
  const input = await screen.findByLabelText("Ask Genie");
  fireEvent.change(input, { target: { value: text } });
  await act(async () => { fireEvent.submit(input.closest("form")!); });
}

beforeEach(() => {
  status.mockReset();
  ask.mockReset();
});

describe("a deployment without Genie", () => {
  it("says so where the conversation would be, and offers no input", async () => {
    status.mockResolvedValue({ enabled: false, reason: "Genie is not set up on this deployment." });
    render(<GeniePanel open onClose={() => undefined} context={CONTEXT} theme="light" />);
    expect(await screen.findByRole("status")).toHaveTextContent("Genie is not set up on this deployment.");
    expect(screen.queryByLabelText("Ask Genie")).toBeNull();
  });
});

describe("asking", () => {
  beforeEach(() => status.mockResolvedValue({ enabled: true, reason: null }));

  it("sends the context with the question, and renders the View with a link into Genie One", async () => {
    ask.mockResolvedValue(start("c1"));
    render(<GeniePanel open onClose={() => undefined} context={CONTEXT} theme="light" />);
    await submit("What does it count?");
    const [question, conversationId] = ask.mock.calls[0]!;
    expect(question).toContain("library: Lib@1.0.0");
    expect(question).toContain("define: Numerator");
    expect(question.endsWith("Question: What does it count?")).toBe(true);
    expect(conversationId).toBeUndefined();
    expect(await screen.findByTestId("genie-view")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Open in Genie One" })).toHaveAttribute("href", "https://genie.example/c1");
  });

  it("continues the same conversation for a follow-up, and starts over on New conversation", async () => {
    ask.mockResolvedValue(start("c1"));
    render(<GeniePanel open onClose={() => undefined} context={CONTEXT} theme="light" />);
    await submit("First?");
    await waitFor(() => expect(screen.getByTestId("genie-view")).toBeInTheDocument());
    await submit("And then?");
    expect(ask.mock.calls[1]![1]).toBe("c1");
    fireEvent.click(screen.getByRole("button", { name: "New conversation" }));
    await submit("Fresh?");
    expect(ask.mock.calls[2]![1]).toBeUndefined();
  });

  it("asks without the context once the chip is removed", async () => {
    ask.mockResolvedValue(start("c1"));
    render(<GeniePanel open onClose={() => undefined} context={CONTEXT} theme="light" />);
    fireEvent.click(await screen.findByTitle("Ask without this context"));
    await submit("Broader?");
    expect(ask.mock.calls[0]![0]).toBe("Broader?");
  });

  it("shows Genie One's refusal on the turn", async () => {
    ask.mockRejectedValue(new Error("Genie One refused tools/list (403): missing ai-gateway"));
    render(<GeniePanel open onClose={() => undefined} context={CONTEXT} theme="light" />);
    await submit("Q?");
    expect(await screen.findByRole("alert")).toHaveTextContent("missing ai-gateway");
  });

  it("closes on Escape, like every other overlay", async () => {
    const onClose = vi.fn();
    render(<GeniePanel open onClose={onClose} context={CONTEXT} theme="light" />);
    fireEvent.keyDown(await screen.findByLabelText("Ask Genie"), { key: "Escape" });
    expect(onClose).toHaveBeenCalled();
  });

  it("renders nothing while closed", () => {
    const { container } = render(<GeniePanel open={false} onClose={() => undefined} context={CONTEXT} theme="light" />);
    expect(container).toBeEmptyDOMElement();
  });
});
