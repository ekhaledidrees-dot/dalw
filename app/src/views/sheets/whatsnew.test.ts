import { describe, expect, it } from "vitest";
import { bringsNews } from "./WhatsNewSheet";

describe("What's new after an update", () => {
  it("opens only when the update brings something it lists", () => {
    expect(bringsNews("0.9.0")).toBe(true);
    expect(bringsNews("1.0.0")).toBe(false);
  });
});
