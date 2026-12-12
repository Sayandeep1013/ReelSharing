package dev.reelsharing.share;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * What the chat asks the phone to do. Each action goes through the vault's own change queue, so it
 * works at once and uploads later like a tap would, and returns how to undo it. Facts about the user
 * are already stored on the server when the answer arrives; only their undo is work.
 */
final class ChatActions {
    static final String DONE = "done";
    static final String UNDONE = "undone";
    static final String FAILED = "failed";
    static final String ASK = "ask";       // delete: nothing happens until the user taps
    static final String KEPT = "kept";

    private ChatActions() {}

    /** Carry one action out. Returns {"s": outcome, "undo": what puts it back, "why": text}. */
    static JSONObject apply(Vault vault, JSONObject action) throws JSONException {
        String note = action.optString("note_id");
        JSONObject args = action.optJSONObject("args");
        if (args == null) args = new JSONObject();
        JSONObject before = note.isEmpty() ? null : vault.note(note);
        JSONObject undo = new JSONObject();
        switch (action.optString("type")) {
            case "action_add":
                if (!vault.addAction(note, args.optString("action_id"), args.optString("text"))) {
                    return failed("That save already has 12 open to-dos.");
                }
                break;
            case "action_done":
                vault.setActionDone(note, args.optString("action_id"), args.optBoolean("done"));
                break;
            case "remind":
                undo.put("at", before == null ? -1 : Times.parse(before.optString("remind_at")));
                vault.setReminder(note, args.isNull("remind_at") ? -1 : Times.parse(args.optString("remind_at")));
                break;
            case "collection_add": {
                String name = args.optString("name");
                int known = vault.storedCollections().length();
                String id = args.optString("collection_id");
                if (id.isEmpty() || vault.collection(id) == null) {
                    String made = vault.createCollection(name);
                    if (made == null) return failed("You have the most collections there can be.");
                    id = made;
                }
                undo.put("collection_id", id).put("made", vault.storedCollections().length() > known);
                vault.addToCollection(note, id, name);
                break;
            }
            case "collection_remove":
                vault.removeFromCollection(note, args.optString("collection_id"));
                break;
            case "state":
                undo.put("user_state", before == null ? "opened" : before.optString("user_state", "opened"));
                vault.setState(note, args.optString("user_state"));
                break;
            case "delete":
                return new JSONObject().put("s", ASK);
            case "remember":
            case "forget":
                break;
            default:
                return failed("This version of the app can't do that. Update ReelSharing.");
        }
        return new JSONObject().put("s", DONE).put("undo", undo);
    }

    /** Put it back. May use the network (facts about the user), so never on the UI thread. */
    static void undo(Vault vault, ReelClient client, JSONObject action, JSONObject outcome) throws Exception {
        String note = action.optString("note_id");
        JSONObject args = action.optJSONObject("args");
        if (args == null) args = new JSONObject();
        JSONObject undo = outcome.optJSONObject("undo");
        if (undo == null) undo = new JSONObject();
        switch (action.optString("type")) {
            case "action_add":
                vault.deleteAction(note, args.optString("action_id"));
                break;
            case "action_done":
                vault.setActionDone(note, args.optString("action_id"), !args.optBoolean("done"));
                break;
            case "remind":
                vault.setReminder(note, undo.optLong("at", -1));
                break;
            case "collection_add": {
                String id = undo.optString("collection_id");
                vault.removeFromCollection(note, id);
                // The chat made this collection for that one save: don't leave an empty one behind.
                if (undo.optBoolean("made") && vault.notesIn(id).length() == 0) vault.deleteCollection(id);
                break;
            }
            case "collection_remove":
                vault.addToCollection(note, args.optString("collection_id"), args.optString("name"));
                break;
            case "state":
                vault.setState(note, undo.optString("user_state", "opened"));
                break;
            case "remember":
                client.chat(new JSONObject().put("action", "memory_delete").put("id", args.optString("memory_id")));
                if (!args.optString("replaced").isEmpty()) remember(client, args.optString("replaced"));
                break;
            case "forget":
                remember(client, args.optString("text"));
                break;
            default:
                break;
        }
    }

    private static void remember(ReelClient client, String text) throws Exception {
        try {
            client.chat(new JSONObject().put("action", "memory_save").put("text", text));
        } catch (ReelClient.ApiError e) {
            if (e.status != 409) throw e;   // already back on the list
        }
    }

    private static JSONObject failed(String why) throws JSONException {
        return new JSONObject().put("s", FAILED).put("why", why);
    }
}
