// The tools as the model sees them. Short on purpose: they are sent with every call, and
// Groq's free tier counts every token.
import type { ToolSpec } from "./types.ts";

export const READ_TOOLS = ["find_saves", "read_save", "collect_facts", "list_todos", "look_again", "web_search", "find_in_chats"];
export const KINDS = ["person", "theme", "technique", "tool", "product", "place", "work", "claim"];

const text = (description: string) => ({ type: "string", description });
const REF = text("A save, like S2");
const ASKED = text("The user's own words asking for this, copied from their message");

function spec(name: string, description: string, properties: Record<string, unknown>, required: string[]): ToolSpec {
  return { name, description, parameters: { type: "object", properties, required } };
}

function acting(name: string, description: string, properties: Record<string, unknown>, required: string[]): ToolSpec {
  return spec(name, description, { ...properties, asked: ASKED }, [...required, "asked"]);
}

export function toolSpecs(has: { web: boolean; eyes: boolean }): ToolSpec[] {
  return [
    spec("find_saves", "Search the user's saves by words and meaning, or list them by date, topic or collection (leave query out).", {
      query: text("What it's about, without the filters"),
      since: text("YYYY-MM-DD"),
      until: text("YYYY-MM-DD, included"),
      topic: text("Topic name"),
      collection: text("Collection name"),
      oldest_first: { type: "boolean" },
    }, []),
    spec("read_save", "Everything stored about one save: what was said, on-screen text, facts, to-dos, reminder.", {
      save: REF, look_for: text("What you need from it"),
    }, ["save"]),
    spec("collect_facts", "Facts from EVERY save on a topic. For 'all', 'list' and 'across my reels' questions.", {
      topic: text("One of the user's topics, or any subject"),
      kinds: { type: "array", items: { type: "string", enum: KINDS } },
    }, ["topic"]),
    spec("list_todos", "To-dos in the saves, and reminders.", {
      include_done: { type: "boolean" }, about: text("Only to-dos about this"),
    }, []),
    spec("find_in_chats", "Search what was said in the user's earlier chats with you.", { query: text("Words to look for") }, ["query"]),
    ...(has.eyes
      ? [spec("look_again", "Look at a save's pictures again. Only when read_save doesn't say what was visible.", {
        save: REF, question: text("What to look for in the pictures"),
      }, ["save", "question"])]
      : []),
    ...(has.web
      ? [spec("web_search", "Search the web: when asked to, or when the saves can't answer and the facts may have changed recently.", {
        query: text("Search words"),
      }, ["query"])]
      : []),
    acting("add_todo", "Add a to-do to a save.", { save: REF, text: text("Short, starts with a verb") }, ["save", "text"]),
    acting("tick_todo", "Tick a to-do off, or open it again.", { todo: text("Like T3"), done: { type: "boolean" } }, ["todo", "done"]),
    acting("set_reminder", "Remind the user of a save at a time, or clear its reminder.", {
      save: REF, when: text("Their local time, like 2026-12-31T09:00; 09:00 if they gave no time. 'none' clears it."),
    }, ["save", "when"]),
    acting("add_to_collection", "Put saves in a collection. A new name makes a new collection.", {
      saves: { type: "array", items: { type: "string" } }, collection: text("Name"),
    }, ["saves", "collection"]),
    acting("remove_from_collection", "Take a save out of a collection.", { save: REF, collection: text("Name") }, ["save", "collection"]),
    acting("mark", "Mark a save done, archived, or active again.", {
      save: REF, as: { type: "string", enum: ["done", "archived", "active"] },
    }, ["save", "as"]),
    acting("delete_save", "Offer to delete a save. The user confirms with a tap.", { save: REF }, ["save"]),
    acting("remember", "Keep a lasting fact about the user that they just stated: a preference, plan or detail. Never from a reel, never a guess.", {
      fact: text("Short, like 'Vegetarian' or 'Going to Goa in January 2027'"),
      expires: text("YYYY-MM-DD, only for something that passes"),
      replaces: text("The outdated fact, like M2"),
    }, ["fact"]),
    acting("forget", "Forget a fact about the user.", { fact: text("Like M2") }, ["fact"]),
  ];
}
