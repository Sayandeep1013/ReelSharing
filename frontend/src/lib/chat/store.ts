// This browser's copy of the chats, in IndexedDB. The account is the truth; this is a copy for
// reading, searching, renaming and deleting without waiting. Wiped at sign-out.
import type { Chat, ChatMessage } from "./types";

const DB = "reelsharing-chats";
const VERSION = 1;

let opening: Promise<IDBDatabase> | null = null;

function open(): Promise<IDBDatabase> {
  if (opening) return opening;
  opening = new Promise((resolve, reject) => {
    if (typeof indexedDB === "undefined") { reject(new Error("no IndexedDB")); return; }
    const req = indexedDB.open(DB, VERSION);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains("chats")) db.createObjectStore("chats", { keyPath: "id" });
      if (!db.objectStoreNames.contains("messages")) {
        db.createObjectStore("messages", { keyPath: "id" }).createIndex("by_chat", "chat_id");
      }
      if (!db.objectStoreNames.contains("meta")) db.createObjectStore("meta");
    };
    req.onsuccess = () => {
      const db = req.result;
      db.onversionchange = () => { db.close(); opening = null; };
      resolve(db);
    };
    req.onerror = () => { opening = null; reject(req.error); };
    req.onblocked = () => { opening = null; reject(new Error("blocked")); };
  });
  return opening;
}

function done(tx: IDBTransaction): Promise<void> {
  return new Promise((resolve, reject) => {
    tx.oncomplete = () => resolve();
    tx.onerror = () => reject(tx.error);
    tx.onabort = () => reject(tx.error);
  });
}

function all<T>(req: IDBRequest): Promise<T> {
  return new Promise((resolve, reject) => {
    req.onsuccess = () => resolve(req.result as T);
    req.onerror = () => reject(req.error);
  });
}

export async function loadAll(): Promise<{ chats: Chat[]; messages: ChatMessage[] }> {
  const db = await open();
  const tx = db.transaction(["chats", "messages"], "readonly");
  const [chats, messages] = await Promise.all([
    all<Chat[]>(tx.objectStore("chats").getAll()),
    all<ChatMessage[]>(tx.objectStore("messages").getAll()),
  ]);
  return { chats, messages };
}

export async function put(chats: Chat[], messages: ChatMessage[]) {
  if (!chats.length && !messages.length) return;
  const db = await open();
  const tx = db.transaction(["chats", "messages"], "readwrite");
  chats.forEach((c) => tx.objectStore("chats").put(c));
  messages.forEach((m) => tx.objectStore("messages").put(m));
  await done(tx);
}

/** Drops chats and their messages. */
export async function drop(chatIds: string[]) {
  if (!chatIds.length) return;
  const db = await open();
  const tx = db.transaction(["chats", "messages"], "readwrite");
  const index = tx.objectStore("messages").index("by_chat");
  for (const id of chatIds) {
    tx.objectStore("chats").delete(id);
    const keys = await all<IDBValidKey[]>(index.getAllKeys(id));
    keys.forEach((k) => tx.objectStore("messages").delete(k));
  }
  await done(tx);
}

export async function dropMessages(ids: string[]) {
  if (!ids.length) return;
  const db = await open();
  const tx = db.transaction("messages", "readwrite");
  ids.forEach((id) => tx.objectStore("messages").delete(id));
  await done(tx);
}

export async function getMeta<T>(key: string): Promise<T | undefined> {
  const db = await open();
  return all<T | undefined>(db.transaction("meta", "readonly").objectStore("meta").get(key));
}

export async function setMeta(key: string, value: unknown) {
  const db = await open();
  const tx = db.transaction("meta", "readwrite");
  tx.objectStore("meta").put(value, key);
  await done(tx);
}

/** Everything gone: at sign-out, and when another account signs in on this browser. */
export async function wipeChats() {
  if (typeof indexedDB === "undefined") return;
  if (opening) {
    try { (await opening).close(); } catch { /* never opened */ }
    opening = null;
  }
  await new Promise<void>((resolve) => {
    const req = indexedDB.deleteDatabase(DB);
    req.onsuccess = req.onerror = req.onblocked = () => resolve();
  });
}
