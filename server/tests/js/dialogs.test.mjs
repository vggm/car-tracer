import test from "node:test";
import assert from "node:assert/strict";
import { readdirSync, readFileSync } from "node:fs";

// The phone app is a WebView without dialogs: there confirm() returns false at once and alert() shows nothing.
test("the panel never uses browser dialogs", () => {
  const dir = new URL("../../app/web/js/", import.meta.url);
  for (const file of readdirSync(dir).filter((f) => f.endsWith(".js"))) {
    const code = readFileSync(new URL(file, dir), "utf8").replace(/^\s*\/\/.*$/gm, "");
    assert.doesNotMatch(code, /(?<![\w.])(?:window\.)?(?:confirm|alert|prompt)\(/, file);
  }
});
