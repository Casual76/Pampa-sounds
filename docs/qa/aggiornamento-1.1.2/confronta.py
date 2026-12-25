"""Confronta i dati di Pampa Sounds prima (1.1.2) e dopo (1.2.0) l'aggiornamento.

Uso: python confronta.py <cartella prima> <cartella dopo>
Ogni cartella contiene `databases` e `datastore`, copiate dal dispositivo ad app ferma.
Legge soltanto. Esce con 0 se non si e' perso niente.
"""
import pathlib, sqlite3, sys

TABLES = {"sessions": "id", "session_stats": "sessionId, weighting", "samples": "sessionId, second"}
errors = []


def check(ok, text):
    print("ok   " if ok else "NO   ", text)
    if not ok:
        errors.append(text)


before, after = (pathlib.Path(p) for p in sys.argv[1:3])
db = [sqlite3.connect(p / "databases" / "sounds.db") for p in (before, after)]
version = [c.execute("PRAGMA user_version").fetchone()[0] for c in db]
check(version == [1, 2], f"versione del database: {version[0]} -> {version[1]} (atteso 1 -> 2)")
for table, key in TABLES.items():
    columns = ", ".join(row[1] for row in db[0].execute(f"PRAGMA table_info({table})"))
    old, new = (c.execute(f"SELECT {columns} FROM {table} ORDER BY {key}").fetchall() for c in db)
    check(bool(old) and old == new, f"{table}: {len(old)} righe prima, {len(new)} dopo, contenuto {'uguale' if old == new else 'DIVERSO'}")
if version[1] == 2:
    ids = [row[0] for row in db[1].execute("SELECT syncId FROM sessions WHERE deletedAt IS NULL")]
    total = db[1].execute("SELECT COUNT(*) FROM sessions").fetchone()[0]
    check(len(ids) == total and all(ids) and len(set(ids)) == total, f"nessuna sessione segnata come cancellata, {len(set(ids))} identificativi diversi")
check(db[1].execute("PRAGMA integrity_check").fetchone()[0] == "ok", "database integro")
meter = [(p / "datastore" / "meter.preferences_pb").read_bytes() for p in (before, after)]
check(meter[0] == meter[1], "impostazioni del fonometro identiche")
print("\nESITO:", "niente perso" if not errors else f"{len(errors)} problemi")
sys.exit(1 if errors else 0)
