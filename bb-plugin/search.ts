import type { BbPluginApi } from "@get-bb/plugin-sdk";
import { around, searchTerms, words } from "./sessions/text.js";

/**
 * The conversations of this BB with every word of a query in their title or messages, each with where a message has it; blank
 * when only the title does. BB finds words by how they begin, and at most 50 conversations, with as many archived ones.
 */
export async function searchThreads(bb: BbPluginApi, query: string) {
  // BB refuses anything shorter.
  if (query.replace(/\s/g, "").length < 2) return new Map<string, string>();
  const { active, archived } = await bb.sdk.threads.search({ query, limitPerGroup: 50 });
  const terms = searchTerms(query);
  return new Map([...active.results, ...archived.results].map(({ thread, matches }) => {
    const message = matches.find(({ sourceKind }) => sourceKind === "user_message" || sourceKind === "assistant_message");
    return [thread.id, message ? around(words(message.text.replace(/<\/?game>/g, "")), terms) : ""];
  }));
}
