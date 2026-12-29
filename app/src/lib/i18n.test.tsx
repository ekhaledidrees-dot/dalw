import { isValidElement, type ReactNode } from "react";
import { afterEach, describe, expect, it } from "vitest";
import { CATALOGS as LOADED, type Catalog, LANGUAGES, type Language, type PluralEntry, loadLanguage, setLanguage, t, tr } from "./i18n";
import { LANGUAGE_PLACES } from "./land";

await Promise.all(LANGUAGES.map(({ code }) => loadLanguage(code)));
const CATALOGS = LOADED as Record<Language, Catalog>;

// The app's own code (no tests, no demo data), as text.
const SOURCES = import.meta.glob(["../**/*.{ts,tsx}", "!../**/*.test.{ts,tsx}", "!../lib/mock.ts"], {
  query: "?raw",
  import: "default",
  eager: true,
}) as Record<string, string>;

/** Every literal key passed to t(), tr() or tk() in the app's code. */
function usedKeys(): Map<string, string> {
  const keys = new Map<string, string>();
  const call = /\b(?:t|tr|tk)\(\s*(?:"((?:\\.|[^"\\])*)"|'((?:\\.|[^'\\])*)'|`((?:\\.|[^`\\$])*)`)/g;
  for (const [file, code] of Object.entries(SOURCES)) {
    for (const m of code.matchAll(call)) {
      const raw = m[1] ?? m[2] ?? m[3] ?? "";
      const key = m[1] !== undefined ? (JSON.parse(`"${raw}"`) as string) : raw.replace(/\\(.)/g, "$1");
      keys.set(key, file);
    }
  }
  return keys;
}

const placeholders = (s: string) => [...s.matchAll(/\{(\w+)\}/g)].map((m) => m[1]).sort();
const forms = (entry: string | PluralEntry) => (typeof entry === "string" ? [entry] : Object.values(entry));

describe("translations", () => {
  const keys = usedKeys();


  it("finds the texts the code translates", () => {
    expect(keys.size).toBeGreaterThan(300);
  });

  for (const { code } of LANGUAGES) {
    if (code === "en") continue;
    it(`${code} has every text, with the same placeholders`, () => {
      const catalog = CATALOGS[code];
      const missing = [...keys.keys()].filter((k) => !(k in catalog));
      expect(missing, `missing in ${code}.json`).toEqual([]);
      for (const [key, entry] of Object.entries(catalog)) {
        for (const form of forms(entry)) {
          expect(placeholders(form), `${code}: ${JSON.stringify(key)}`).toEqual(placeholders(key));
          expect(form.trim(), `${code}: empty translation of ${JSON.stringify(key)}`).not.toBe("");
        }
        if (typeof entry !== "string") expect(entry.other, `${code}: ${key} needs "other"`).toBeTruthy();
      }
    });
    it(`${code} has no texts the code no longer uses`, () => {
      const unused = Object.keys(CATALOGS[code]).filter((k) => !keys.has(k));
      expect(unused, `unused in ${code}.json`).toEqual([]);
    });
  }

  it("plural texts have English forms and plural forms everywhere", () => {
    const pluralKeys = [...keys.keys()].filter((k) => LANGUAGES.some(({ code }) => typeof CATALOGS[code][k] === "object"));
    for (const k of pluralKeys) {
      const en = CATALOGS.en[k] as PluralEntry | undefined;
      expect(en?.one && en?.other, `en.json needs one/other for ${k}`).toBeTruthy();
      expect(placeholders(k), `${k} must use {count}`).toContain("count");
      for (const { code } of LANGUAGES) expect(typeof CATALOGS[code][k], `${code}: ${k} must be plural`).toBe("object");
    }
    for (const k of Object.keys(CATALOGS.en)) expect(keys.has(k), `en.json: unused ${k}`).toBe(true);
  });
});

describe("t()", () => {
  afterEach(() => setLanguage("en"));


  it("falls back to the English text and fills placeholders", () => {
    setLanguage("cs");
    expect(t("A text nobody translated {x}", { x: 5 })).toBe("A text nobody translated 5");
  });





  it("places every language on the setup guide's globe", () => {
    for (const { code } of LANGUAGES) expect(LANGUAGE_PLACES[code], code).toBeDefined();
  });





  it("tr() puts React nodes into the text", () => {
    const parts = tr("Click {button} to go on", { button: <b>Next</b> }) as ReactNode[];
    expect(parts).toHaveLength(3);
    const inner = (n: ReactNode) => (isValidElement<{ children: ReactNode }>(n) ? n.props.children : n);
    expect(inner(parts[0])).toBe("Click ");
    expect(isValidElement(inner(parts[1]))).toBe(true);
    expect(inner(parts[2])).toBe(" to go on");
  });
});
