package dev.reelsharing.share;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

/**
 * The vault on the phone (docs/local-first-sync.md). The UI reads only from here.
 *
 *   notes   one row per save: the server's row as JSON, with changes still waiting in
 *           the outbox already applied, plus a few columns to sort and search by
 *   outbox  changes made on the phone, in order, until the server confirms them
 *   meta    sync cursor, visit memory, small cached answers
 *   chat    questions and answers (docs/ai-chat.md), and what became of each answer's actions
 */
final class VaultDb extends SQLiteOpenHelper {
    private static final int VERSION = 3;
    private static VaultDb instance;

    static synchronized VaultDb get(Context context) {
        if (instance == null) instance = new VaultDb(context.getApplicationContext());
        return instance;
    }

    private VaultDb(Context context) {
        super(context, "vault.db", null, VERSION);
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE notes ("
                + " id TEXT PRIMARY KEY,"
                + " created_at INTEGER NOT NULL,"     // epoch ms, newest first in lists
                + " updated_at TEXT,"                 // the server's value, as sent
                + " search TEXT NOT NULL DEFAULT '',"  // lower-case words for local search
                + " json TEXT NOT NULL)");
        db.execSQL("CREATE INDEX notes_created ON notes(created_at DESC)");
        db.execSQL("CREATE TABLE outbox ("
                + " seq INTEGER PRIMARY KEY AUTOINCREMENT,"
                + " op_id TEXT NOT NULL UNIQUE,"
                + " type TEXT NOT NULL,"
                + " note_id TEXT NOT NULL,"
                + " args TEXT NOT NULL DEFAULT '{}',"
                + " at TEXT NOT NULL,"
                + " attempts INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE INDEX outbox_note ON outbox(note_id)");
        db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT)");
        createChat(db);
        createChats(db);
    }

    /** The account's chats as the server last said (title, pinned, deleted), and what this phone changed meanwhile. */
    private static void createChats(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE chats ("
                + " id TEXT PRIMARY KEY,"
                + " title TEXT NOT NULL DEFAULT '',"
                + " pinned INTEGER NOT NULL DEFAULT 0,"
                + " deleted INTEGER NOT NULL DEFAULT 0,"
                + " updated_at INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE chat_ops ("
                + " seq INTEGER PRIMARY KEY AUTOINCREMENT,"
                + " op_id TEXT NOT NULL UNIQUE,"
                + " type TEXT NOT NULL,"              // rename | pin | delete
                + " chat_id TEXT NOT NULL,"
                + " title TEXT,"
                + " pinned INTEGER)");
    }

    private static void createChat(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE chat ("
                + " id TEXT PRIMARY KEY,"
                + " chat_id TEXT NOT NULL,"
                + " role TEXT NOT NULL,"              // user | assistant
                + " created_at INTEGER NOT NULL,"     // epoch ms
                + " state TEXT NOT NULL DEFAULT '',"  // a question: asking | failed | '' once answered
                + " text TEXT NOT NULL,"
                + " data TEXT NOT NULL DEFAULT '{}',"
                + " applied TEXT NOT NULL DEFAULT '{}')");  // action id -> what happened, and how to undo it
        db.execSQL("CREATE INDEX chat_order ON chat(chat_id, created_at)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Add to what's there; never drop the outbox.
        if (oldVersion < 2) {
            createChat(db);
            // Saves now come with their topics: download everything once more. What's here stays meanwhile.
            db.execSQL("DELETE FROM meta WHERE key = 'cursor'");
        }
        if (oldVersion < 3) createChats(db);   // chats now reach every device (docs/ai-chat.md)
    }
}
