// What a tool was given and returned is shown only when its row is opened, so the start of it will do.
const LONGEST = 2_000;

export const brief = (text: string) => text.length > LONGEST ? `${text.slice(0, LONGEST)}…` : text;

export const briefArguments = (given: unknown) =>
  Object.fromEntries(Object.entries(given && typeof given === "object" && !Array.isArray(given) ? given : {}).map(([key, value]) => {
    if (typeof value === "string") return [key, brief(value)];
    const written = JSON.stringify(value) ?? "";
    return [key, written.length > LONGEST ? brief(written) : value];
  }));

export const oneLine = (text: string, longest = 200) => text.replace(/\s+/g, " ").trim().slice(0, longest);

/** The words of a Markdown message, for the few lines that show the last thing said. */
export const words = (markdown: string) =>
  oneLine(markdown.replace(/```[\s\S]*?```/g, " ").replace(/\[([^\]]+)\]\([^)]*\)/g, "$1").replace(/\*\*|`|^#+ /gm, ""), 400);

/** What a search looks for: every one of these, in any order. */
export const searchTerms = (query: string) => query.toLowerCase().split(/\s+/).filter(Boolean);

export function hasTerms(terms: string[], ...texts: string[]) {
  const text = texts.join("\n").toLowerCase();
  return terms.every((term) => text.includes(term));
}

/** One line of a text that starts shortly before the first of the terms in it. */
export function around(text: string, terms: string[]) {
  const line = text.replace(/\s+/g, " ").trim(), lower = line.toLowerCase();
  const at = Math.min(...terms.map((term) => lower.indexOf(term)).filter((index) => index >= 0));
  if (at < 24 || at === Infinity) return line.slice(0, 200);
  const space = line.indexOf(" ", at - 20);
  const from = space >= 0 && space < at ? space + 1 : at - 20;
  return `…${line.slice(from, from + 200)}`;
}
