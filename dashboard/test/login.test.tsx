import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { Login } from "../src/pages/Login";
import { mockApi } from "./mockApi";

describe("sign in", () => {
  it("checks the token before keeping it", async () => {
    mockApi({ "GET /api/flags": () => ({ status: 401, body: { detail: "missing or wrong bearer token" } }) });
    sessionStorage.clear();
    const onLogin = vi.fn();
    render(<Login onLogin={onLogin} />);
    fireEvent.change(screen.getByLabelText("Admin token"), { target: { value: "wrong" } });
    fireEvent.click(screen.getByText("Sign in"));
    expect((await screen.findByRole("alert")).textContent).toBe("missing or wrong bearer token");
    expect(onLogin).not.toHaveBeenCalled();
    expect(sessionStorage.getItem("rollout.session")).toBeNull();
  });

  it("keeps a working token for the session only", async () => {
    mockApi({ "GET /api/flags": [] });
    sessionStorage.clear();
    const onLogin = vi.fn();
    render(<Login onLogin={onLogin} />);
    fireEvent.change(screen.getByLabelText("Admin token"), { target: { value: "right" } });
    fireEvent.change(screen.getByLabelText("Your name, for the audit log"), { target: { value: "ann" } });
    fireEvent.click(screen.getByText("Sign in"));
    await waitFor(() => expect(onLogin).toHaveBeenCalledWith({ token: "right", actor: "ann" }));
    expect(localStorage.length).toBe(0);
  });
});
