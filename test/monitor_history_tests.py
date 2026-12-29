#!/usr/bin/env python3
import io
import json
import re
import sqlite3
import sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

DAY = 86_400_000
KEEP_DAYS = 90
NOW = 2_000_000_000_000
CUTOFF = NOW - KEEP_DAYS * DAY
PASSED = 0


def check(condition, message):
    global PASSED
    if not condition:
        raise AssertionError(message)
    PASSED += 1


def export_csv(connection, sql):
    rows = connection.execute(sql)
    output = io.StringIO()
    output.write(",".join(column[0] for column in rows.description) + "\n")
    for row in rows:
        output.write(",".join("" if value is None else str(value) for value in row) + "\n")
    return output.getvalue()


def markers(connection):
    return [row[0] for row in connection.execute(
        "SELECT marker FROM intervals ORDER BY end_utc_ms, rowid"
    )]


def check_brightness(store):
    # Execute the actual report projection with two scales in a single mode.
    projection = store.split('String sql = ', 1)[1].split('+ filter.clause()', 1)[0]
    sql = "".join(json.loads(token) for token in re.findall(r'"[^"]*"', projection))
    sql += " GROUP BY peak_hz, quality"
    schema = store.split('db.execSQL(', 1)[1].split(');', 1)[0]
    db = sqlite3.connect(":memory:")
    db.execute("".join(json.loads(token) for token in re.findall(r'"[^"]*"', schema)))
    db.execute("ALTER TABLE intervals ADD COLUMN brightness_max INTEGER")
    insert = ("INSERT INTO intervals(end_utc_ms,interactive,quality,peak_hz,duration_ms,"
              "brightness_raw,brightness_max) VALUES(1,1,'VALID',165,?,?,?)")
    db.executemany(insert, [(100, 50, 255), (300, 150, 255)])
    row = db.execute(sql, (0, 1, 165)).fetchone()
    check(row[16:] == (125, 255), "weight raw brightness by duration and keep scale")
    db.execute(insert, (400, 803, 4095))
    row = db.execute(sql, (0, 1, 165)).fetchone()
    check(row[16] is None and row[3] == 800, "mixed scales keep duration but hide raw average")
    db.execute("UPDATE intervals SET brightness_max=NULL WHERE brightness_max=4095")
    check(db.execute(sql, (0, 1, 165)).fetchone()[16] is None, "unknown scale cannot be averaged")
    db.close()


def main():
    root = Path(sys.argv[1]).resolve() if len(sys.argv) > 1 else Path(__file__).resolve().parents[1]
    store = (root / "src/com/ltpo165/app/MonitorStore.java").read_text(encoding="utf-8")
    check_brightness(store)
    export = re.search(r'open\(\)\.rawQuery\("(SELECT \* FROM intervals [^"]+)"', store)[1]
    retention = re.search(r'db\.delete\("intervals", "([^"]+)"', store)[1]
    check(f"KEEP_DAYS = {KEEP_DAYS};" in store and "KEEP_DAYS * DAY" in store,
          "expected 90-day retention")
    check("newSingleThreadExecutor()" in store and
          'getWritableDatabase().delete("intervals", null, null)' in store,
          "clear must delete all history on the serial store")

    db = sqlite3.connect(":memory:", check_same_thread=False)
    db.execute("CREATE TABLE intervals (end_utc_ms INTEGER, marker INTEGER, note TEXT)")
    # Deliberately make an unspecified tie order disagree with insertion order.
    db.execute("CREATE INDEX ties ON intervals(end_utc_ms, marker DESC, note)")
    db.executemany("INSERT INTO intervals VALUES (?,?,?)", [
        (CUTOFF - 1, 1, "expired"),
        (CUTOFF, 2, None),
        (CUTOFF + 10, 3, "first tie"),
        (CUTOFF + 10, 4, "second tie"),
        (NOW, 5, "newest"),
    ])
    db.execute("DELETE FROM intervals WHERE " + retention, (str(CUTOFF),))
    check(markers(db) == [2, 3, 4, 5],
          "retention must delete older rows, retain the boundary, and stabilize ties")

    expected = (
        "end_utc_ms,marker,note\n"
        f"{CUTOFF},2,\n"
        f"{CUTOFF + 10},3,first tie\n"
        f"{CUTOFF + 10},4,second tie\n"
        f"{NOW},5,newest\n"
    )
    check(export_csv(db, export) == expected, "CSV header, null cells, and chronological order")

    with ThreadPoolExecutor(max_workers=1) as worker:
        queued_write = worker.submit(
            lambda: db.execute("INSERT INTO intervals VALUES (?,?,?)", (NOW + 1, 6, "queued"))
        )
        before_clear = worker.submit(export_csv, db, export)
        clear = worker.submit(lambda: db.execute("DELETE FROM intervals"))
        after_clear = worker.submit(export_csv, db, export)
        queued_write.result()
        check(before_clear.result() == expected + f"{NOW + 1},6,queued\n",
              "export queued after a write must include it")
        clear.result()
        check(after_clear.result() == "end_utc_ms,marker,note\n",
              "clear queued after writes must leave no surviving history")

    db.close()
    print(f"ALL {PASSED} MONITOR HISTORY SQLITE TESTS PASSED!")


if __name__ == "__main__":
    main()
