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
 */
final class VaultDb extends SQLiteOpenHelper {
    private static final int VERSION = 1;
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
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Version 1 is the first. Later versions add migrations here; never drop the outbox.
    }
}
