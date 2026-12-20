"""Private on-disk index. Times are local watch wall times, not upload times."""
import json
import math
import sqlite3
from datetime import datetime, timedelta

import numpy as np


def safe_place(value):
    if not value:
        return None
    samples = []
    try:
        for record in value.split(";"):
            offset, fix = record.split(",",1) if record.count(",")==4 else ("0",record)
            point = safe_fix(fix)
            if point and 0 <= int(offset) <= 1800:
                samples.append(dict(offset=int(offset), **point))
    except ValueError:
        return None
    return samples or None


def place_at(samples, offset):
    for point in reversed(samples or []):
        delta = offset - point["offset"]
        if 0 <= delta <= 300 and delta + point["age_s"] <= 600:
            return dict(point, age_s=round(delta+point["age_s"]))
    return None


def safe_fix(value):
    if not value:
        return None
    try:
        lat, lon, age, accuracy = map(float, value.split(","))
        if abs(lat) <= 90 and abs(lon) <= 180 and 0 <= age <= 600000 and 0 < accuracy <= 500:
            return dict(lat=round(lat, 3), lon=round(lon, 3), age_s=int(age / 1000), accuracy_m=int(accuracy))
    except ValueError:
        pass
    return None


def speaker(start, end, turns):
    overlap, index = max(((min(end, b) - max(start, a), s) for a, b, s in turns), default=(0, 0))
    return f"S{index+1}" if overlap > 0 else "?"


def windows(rows):
    result = []
    for a, b, who, text in rows:
        if result:
            start, end, last, words = result[-1]
            if who == last and a - end < 6 and b - start < 35 and len(words) + len(text) < 400:
                result[-1] = (start, b, who, (words + " " + text.strip()).strip())
                continue
        result.append((a, b, who, text.strip()))
    return result


class Archive:
    def __init__(self, db):
        self.db = db
        db.row_factory = sqlite3.Row
        db.executescript("""
        PRAGMA journal_mode=WAL;
        PRAGMA foreign_keys=ON;
        CREATE TABLE IF NOT EXISTS clips (
          name TEXT PRIMARY KEY, started TEXT NOT NULL, duration REAL NOT NULL,
          place TEXT, speakers TEXT, indexed TEXT DEFAULT CURRENT_TIMESTAMP
        );
        CREATE TABLE IF NOT EXISTS segments (
          clip TEXT REFERENCES clips(name) ON DELETE CASCADE,
          at TEXT, offset REAL, duration REAL, speaker TEXT, words TEXT, embedding BLOB
        );
        CREATE INDEX IF NOT EXISTS segment_time ON segments(at);
        CREATE INDEX IF NOT EXISTS segment_clip ON segments(clip);
        CREATE TABLE IF NOT EXISTS days (
          day TEXT PRIMARY KEY, revision INTEGER, report TEXT
        );
        """)

    def done(self, name):
        return bool(self.db.execute("SELECT 1 FROM clips WHERE name=?", (name,)).fetchone())

    def store(self, name, started, duration, rows, speakers, place):
        with self.db:
            if not self.db.execute("INSERT OR IGNORE INTO clips(name,started,duration,place,speakers) VALUES(?,?,?,?,?)",
                                   (name, started, duration, json.dumps(place), json.dumps(speakers))).rowcount:
                return
            for a, b, who, text, v in rows:
                at = datetime.fromisoformat(started) + timedelta(seconds=float(a))
                self.db.execute("INSERT INTO segments VALUES(?,?,?,?,?,?,?)", (
                    name, at.strftime("%F %T"), float(a), float(b-a), who, text,
                    np.asarray(v, dtype='<f4').tobytes()))

    def counts(self):
        r = self.db.execute("SELECT count(*),coalesce(sum(duration),0),max(started) FROM clips").fetchone()
        return dict(clips=r[0], seconds=round(r[1]), latest=r[2],
                    segments=self.db.execute("SELECT count(*) FROM segments").fetchone()[0],
                    reports=self.db.execute("SELECT count(*) FROM days").fetchone()[0])

    def search(self, text, vector, day, limit):
        query = "SELECT rowid,embedding,words FROM segments"
        params = ()
        if day:
            query += " WHERE at >= ? AND at < ?"
            params = (day, day + "z")
        cursor = self.db.execute(query, params)
        best = []
        vec = np.asarray(vector, dtype=np.float32)
        while batch := cursor.fetchmany(512):
            matrix = np.frombuffer(b''.join(r[1] for r in batch), dtype='<f4').reshape(len(batch), -1)
            scores = matrix @ vec
            best.extend((float(score) + (0.25 if text.casefold() in r[2].casefold() else 0), r[0])
                        for score, r in zip(scores, batch) if math.isfinite(score))
            best = sorted(best, reverse=True)[:limit]
        hits = []
        for score, rid in best:
            r = self.db.execute("""SELECT at,offset,speaker,words,clip,place FROM segments
                                 JOIN clips ON clip=name WHERE segments.rowid=?""", (rid,)).fetchone()
            hit = dict(r)
            hit["score"] = round(score, 3)
            hit["place"] = place_at(json.loads(hit["place"]), hit["offset"])
            hits.append(hit)
        return hits


def voiced_ranges(words, duration):
    """Whisper word times, with context for segmentation, in original seconds."""
    ranges = []
    for a,b,_ in words:
        lo,hi = max(0, float(a)-1),min(duration, float(b)+1)
        if ranges and lo <= ranges[-1][1]+1:
            ranges[-1] = ranges[-1][0], max(ranges[-1][1],hi)
        elif hi > lo:
            ranges.append((lo,hi))
    return ranges
