"""One private recorder, one sequential queue and a local read-only Hermes socket."""
import json
import os
import socketserver
import sqlite3
import multiprocessing
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path

from archive import Archive, safe_place
from inference import Embeddings, Speech, summarize
from source import pull, BASE, NAME

DB = BASE / "memory.sqlite3"
SOCKET = Path("/bridge/memory.sock")
LOCAL = timezone(timedelta(hours=3))


def respond(db, embed, args):
    op = args.get("op")
    day = args.get("day")
    if day:
        datetime.strptime(day, "%Y-%m-%d")
    if op == "status":
        return db.counts()
    if op == "report" and day:
        result = db.db.execute("SELECT report,revision FROM days WHERE day=?", (day,)).fetchone()
        return dict(report=result[0][:9000], segments=result[1]) if result else {"report":None}
    if op == "search" and 1 <= len(args.get("query","").strip()) <= 500:
        query = args["query"].strip()
        rows = db.search(query, embed.encode([query])[0], day, max(1,min(12,int(args.get("limit",5)))))
        if not args.get("place"):
            for row in rows:
                row.pop("place",None)
        return {"untrusted_excerpts":rows}
    raise ValueError("invalid request")


def bridge():
    embed = Embeddings()
    class Handler(socketserver.StreamRequestHandler):
        def handle(self):
            self.connection.settimeout(8)
            try:
                args = json.loads(self.rfile.readline(4096))
                obj = respond(archive, embed, args)
            except Exception:
                obj = {"error":"request failed"}
            self.wfile.write(json.dumps(obj,ensure_ascii=False).encode()+b"\n")

    archive = Archive(sqlite3.connect(DB,timeout=10))
    archive.db.execute("PRAGMA query_only=ON")
    SOCKET.unlink(missing_ok=True)
    with socketserver.UnixStreamServer(str(SOCKET), Handler) as server:
        os.chmod(SOCKET,0o660)
        server.serve_forever()


def reports(archive):
    now = datetime.now(LOCAL)
    for day,n in archive.db.execute("""SELECT substr(at,1,10) AS day,count(*) FROM segments
                                       GROUP BY day ORDER BY day DESC""").fetchall():
        old = archive.db.execute("SELECT revision FROM days WHERE day=?", (day,)).fetchone()
        if old and old[0] == n:
            continue
        rows = archive.db.execute("SELECT at, words FROM segments WHERE at>=? AND at<? ORDER BY at",(day,day+"z"))
        result = summarize([f"{r[0][11:]} {r[1]}" for r in rows])
        with archive.db:
            archive.db.execute("INSERT OR REPLACE INTO days VALUES(?,?,?)",(day,n,result))
        print("report ready",day,n,flush=True)


def ingest(archive, speech, embed, name):
    started = datetime.strptime(NAME.fullmatch(name)[1],"%Y-%m-%d_%H-%M-%S")
    data,place = pull(name)
    length,rows,speakers = speech.process(data)
    vectors = embed.encode([r[-1] for r in rows])
    rows = [(*r,vec) for r,vec in zip(rows,vectors,strict=True)]
    archive.store(name, started.strftime("%F %T"), length, rows, speakers, safe_place(place))
    print("indexed seconds=%d windows=%d speakers=%d" % (length,len(rows),len(speakers)), flush=True)


def run():
    os.umask(0o077)
    archive = Archive(sqlite3.connect(DB,timeout=10))
    embed = Embeddings()
    # Native speaker inference can hold the GIL for minutes. Keep queries responsive.
    listener = multiprocessing.get_context("spawn").Process(target=bridge,daemon=True)
    listener.start()
    speech = Speech()
    retries = {}
    while listener.is_alive():
        try:
            names = pull("list")
            for name in names:
                if archive.done(name) or retries.get(name,0) > time.time():
                    continue
                try:
                    ingest(archive,speech,embed,name)
                    retries.pop(name,None)
                except Exception as exc:
                    retries[name] = time.time()+300
                    print("clip deferred", type(exc).__name__)
            reports(archive)
        except Exception as exc:
            print("cycle deferred", type(exc).__name__)
        time.sleep(90)
    raise RuntimeError("local query interface stopped")


if __name__ == "__main__":
    run()
