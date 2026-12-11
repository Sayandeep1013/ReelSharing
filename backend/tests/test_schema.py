"""supabase/schema.sql sets up a fresh database: it must contain every migration, verbatim."""
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2] / "supabase"


class SchemaHasEveryMigration(unittest.TestCase):
    def test_every_migration_is_copied_into_schema_sql(self):
        schema = (ROOT / "schema.sql").read_text(encoding="utf-8")
        migrations = sorted((ROOT / "migrations").glob("*.sql"))
        self.assertTrue(migrations)
        for migration in migrations:
            with self.subTest(migration=migration.name):
                self.assertIn(f"-- MIGRATION {migration.name}", schema,
                              "Append the new migration to supabase/schema.sql")
                self.assertIn(migration.read_text(encoding="utf-8").strip(), schema,
                              "schema.sql's copy differs from the migration file")


if __name__ == "__main__":
    unittest.main()
