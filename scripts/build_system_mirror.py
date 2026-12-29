#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""构建期预编译只读系统镜像 SQLite（FTS5 trigram + 二元组倒排 + zlib 压缩正文）。

产出：
  libshadow_system_ro.so（本质是 SQLite 数据库文件，安装期由 Android 解压到 nativeLibraryDir，
  App 以只读方式 0 拷贝直接挂载）
  system_mirror_manifest.json（条数、大小、SHA-256、表清单）
"""
import argparse
import array
import collections
import gzip
import hashlib
import json
import os
import re
import sqlite3
import sys
import time
import zlib

KIND_KNOWLEDGE = 1
KIND_CHATBOOK = 2
KIND_SKILLS = 3
KIND_CAREER = 4

LATIN_RE = re.compile(r"[a-z0-9][a-z0-9_+.#-]{1,24}")
CJK_RE = re.compile(r"[\u4e00-\u9fff]+")


def terms_of(*parts, cap=24):
    counts = collections.Counter()
    for part in parts:
        if not part:
            continue
        low = str(part).lower()
        for m in LATIN_RE.findall(low):
            w = m.strip("._-")
            if len(w) >= 2:
                counts[w] += 1
        for run in CJK_RE.findall(low):
            if len(run) == 1:
                counts[run] += 1
            else:
                for i in range(len(run) - 1):
                    counts[run[i:i + 2]] += 1
    return [t for t, _ in counts.most_common(cap)]


def enc_ids(ids):
    out = bytearray()
    prev = 0
    for doc_id in ids:
        delta = doc_id - prev if prev else doc_id
        prev = doc_id
        while True:
            b = delta & 0x7F
            delta >>= 7
            if delta:
                out.append(b | 0x80)
            else:
                out.append(b)
                break
    return bytes(out)


def zc(text: str) -> bytes:
    return zlib.compress((text or "").encode("utf-8"), 6)


def read_gz(path):
    with gzip.open(path, "rt", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                yield json.loads(line)


def build(args):
    started = time.time()
    out_path = args.out
    if os.path.exists(out_path):
        os.remove(out_path)
    for suffix in ("-journal", "-wal", "-shm"):
        p = out_path + suffix
        if os.path.exists(p):
            os.remove(p)

    con = sqlite3.connect(out_path)
    con.execute("PRAGMA page_size=4096")
    con.execute("PRAGMA journal_mode=OFF")
    con.execute("PRAGMA synchronous=OFF")
    con.execute("PRAGMA temp_store=MEMORY")
    con.execute("PRAGMA cache_size=-200000")
    con.execute("PRAGMA locking_mode=EXCLUSIVE")

    con.executescript(
        """
        CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT NOT NULL);
        CREATE TABLE knowledge(
          id INTEGER PRIMARY KEY,
          library TEXT NOT NULL,
          title TEXT NOT NULL,
          stage INTEGER NOT NULL,
          tags TEXT NOT NULL DEFAULT '',
          sub_tags TEXT NOT NULL DEFAULT '',
          content BLOB NOT NULL,
          source TEXT NOT NULL DEFAULT '',
          verified INTEGER NOT NULL DEFAULT 0,
          authority_checked INTEGER NOT NULL DEFAULT 0
        );
        CREATE INDEX idx_knowledge_lib ON knowledge(library, stage);
        CREATE TABLE chatbook(
          id INTEGER PRIMARY KEY,
          question TEXT NOT NULL,
          answer BLOB NOT NULL,
          tags TEXT NOT NULL DEFAULT ''
        );
        CREATE TABLE skills(
          id INTEGER PRIMARY KEY,
          name TEXT NOT NULL,
          summary TEXT NOT NULL DEFAULT '',
          cat TEXT NOT NULL DEFAULT '',
          src TEXT NOT NULL DEFAULT '',
          url TEXT NOT NULL DEFAULT '',
          body BLOB NOT NULL,
          risk TEXT NOT NULL DEFAULT 'safe',
          hits TEXT NOT NULL DEFAULT '',
          len INTEGER NOT NULL DEFAULT 0,
          uses INTEGER NOT NULL DEFAULT 0,
          body_state TEXT NOT NULL DEFAULT ''
        );
        CREATE INDEX idx_skills_cat ON skills(cat);
        CREATE TABLE career_cards(
          id INTEGER PRIMARY KEY,
          kind TEXT NOT NULL,
          name TEXT NOT NULL,
          industry TEXT NOT NULL DEFAULT '',
          position TEXT NOT NULL DEFAULT '',
          scenario TEXT NOT NULL DEFAULT '',
          goal TEXT NOT NULL DEFAULT '',
          keywords TEXT NOT NULL DEFAULT '',
          sop BLOB NOT NULL,
          script BLOB NOT NULL,
          steps BLOB NOT NULL,
          source TEXT NOT NULL DEFAULT ''
        );
        CREATE INDEX idx_career_kind ON career_cards(kind);
        CREATE INDEX idx_career_ind ON career_cards(industry, position);
        CREATE VIRTUAL TABLE knowledge_fts USING fts5(title, sub_tags, tokenize='trigram');
        CREATE VIRTUAL TABLE chatbook_fts USING fts5(question, tokenize='trigram');
        CREATE VIRTUAL TABLE skills_fts USING fts5(name, summary, tokenize='trigram');
        CREATE VIRTUAL TABLE career_fts USING fts5(name, keywords, tokenize='trigram');
        CREATE TABLE bigram(
          term TEXT NOT NULL,
          kind INTEGER NOT NULL,
          postings BLOB NOT NULL,
          PRIMARY KEY(term, kind)
        ) WITHOUT ROWID;
        """
    )

    postings = collections.defaultdict(lambda: array.array("I"))
    counts = collections.Counter()

    def add_terms(kind, doc_id, terms):
        for t in terms:
            postings[(kind, t)].append(doc_id)

    # ---------------- knowledge
    kdir = args.knowledge_dir
    global_id = 0
    for lib in ["encyclopedia", "reality", "work", "programming", "game", "troubleshooting", "security"]:
        path = os.path.join(kdir, f"{lib}.ndjson.gz")
        batch, fts_batch = [], []
        for row in read_gz(path):
            global_id += 1
            title = row.get("title", "")
            content = row.get("content", "")
            sub_tags = ",".join(row.get("sub_tags") or [])
            tags = ",".join(row.get("tags") or [])
            source = row.get("source", "")
            batch.append((
                global_id, lib, title, int(row.get("tier", row.get("stage", 1)) or 1),
                tags, sub_tags, zc(content), source,
                1 if row.get("verified") else 0,
                1 if row.get("authority_checked") else 0,
            ))
            fts_batch.append((global_id, title, sub_tags))
            add_terms(KIND_KNOWLEDGE, global_id, terms_of(title, sub_tags, tags, content[:160]))
            if len(batch) >= 2000:
                con.executemany("INSERT INTO knowledge VALUES(?,?,?,?,?,?,?,?,?,?)", batch)
                con.executemany("INSERT INTO knowledge_fts(rowid,title,sub_tags) VALUES(?,?,?)", fts_batch)
                batch, fts_batch = [], []
                con.commit()
            if global_id % 100000 == 0:
                print(f"  knowledge {global_id} rows  elapsed {time.time()-started:.0f}s", flush=True)
        if batch:
            con.executemany("INSERT INTO knowledge VALUES(?,?,?,?,?,?,?,?,?,?)", batch)
            con.executemany("INSERT INTO knowledge_fts(rowid,title,sub_tags) VALUES(?,?,?)", fts_batch)
            con.commit()
        counts["knowledge_" + lib] = con.execute(
            "SELECT COUNT(*) FROM knowledge WHERE library=?", (lib,)
        ).fetchone()[0]
    counts["knowledge"] = con.execute("SELECT COUNT(*) FROM knowledge").fetchone()[0]
    print(f"knowledge done: {counts['knowledge']}  elapsed {time.time()-started:.0f}s", flush=True)

    # ---------------- chatbook
    cb_id = 0
    batch, fts_batch = [], []
    for row in read_gz(args.chatbook):
        cb_id += 1
        q = row.get("q", "")
        a = row.get("a", "")
        tags = row.get("t", "") or row.get("c", "")
        batch.append((cb_id, q, zc(a), tags))
        fts_batch.append((cb_id, q))
        add_terms(KIND_CHATBOOK, cb_id, terms_of(q, tags, cap=20))
        if len(batch) >= 1500:
            con.executemany("INSERT INTO chatbook VALUES(?,?,?,?)", batch)
            con.executemany("INSERT INTO chatbook_fts(rowid,question) VALUES(?,?)", fts_batch)
            batch, fts_batch = [], []
            con.commit()
        if cb_id % 100000 == 0:
            print(f"  chatbook {cb_id} rows  elapsed {time.time()-started:.0f}s", flush=True)
    if batch:
        con.executemany("INSERT INTO chatbook VALUES(?,?,?,?)", batch)
        con.executemany("INSERT INTO chatbook_fts(rowid,question) VALUES(?,?)", fts_batch)
        con.commit()
    counts["chatbook"] = con.execute("SELECT COUNT(*) FROM chatbook").fetchone()[0]
    print(f"chatbook done: {counts['chatbook']}  elapsed {time.time()-started:.0f}s", flush=True)

    # ---------------- skills
    sk_id = 0
    batch, fts_batch = [], []
    for row in read_gz(args.skills):
        sk_id += 1
        body = row.get("b", "")
        name = row.get("n", "")
        summary = row.get("d", "")
        cat = row.get("c", "")
        batch.append((
            int(row.get("i", sk_id)), name, summary, cat, row.get("s", ""), row.get("u", ""),
            zc(body), "safe", "", len(body), 0, row.get("body_state", ""),
        ))
        fts_batch.append((int(row.get("i", sk_id)), name, summary))
        add_terms(KIND_SKILLS, int(row.get("i", sk_id)), terms_of(name, summary, cat, row.get("t", "")))
        if len(batch) >= 500:
            con.executemany("INSERT INTO skills VALUES(?,?,?,?,?,?,?,?,?,?,?,?)", batch)
            con.executemany("INSERT INTO skills_fts(rowid,name,summary) VALUES(?,?,?)", fts_batch)
            batch, fts_batch = [], []
            con.commit()
    if batch:
        con.executemany("INSERT INTO skills VALUES(?,?,?,?,?,?,?,?,?,?,?,?)", batch)
        con.executemany("INSERT INTO skills_fts(rowid,name,summary) VALUES(?,?,?)", fts_batch)
        con.commit()
    counts["skills"] = con.execute("SELECT COUNT(*) FROM skills").fetchone()[0]
    counts["skills_empty_body"] = sum(
        1 for (b,) in con.execute("SELECT body FROM skills")
        if not zlib.decompress(b).strip()
    )
    print(f"skills done: {counts['skills']}  elapsed {time.time()-started:.0f}s", flush=True)

    # ---------------- career cards
    career_id = 0
    batch, fts_batch = [], []
    for row in read_gz(args.career):
        career_id += 1
        cid = int(row.get("id", career_id))
        name = row.get("name", "")
        keywords = ",".join(row.get("keywords") or [])
        steps_json = json.dumps(row.get("steps") or [], ensure_ascii=False, separators=(",", ":"))
        batch.append((
            cid, row.get("kind", ""), name, row.get("industry", ""), row.get("position", ""),
            row.get("scenario", ""), row.get("goal", ""), keywords,
            zc(row.get("sop", "")), zc(row.get("script", "")), zc(steps_json),
            row.get("source", ""),
        ))
        fts_batch.append((cid, name, keywords))
        add_terms(KIND_CAREER, cid, terms_of(name, row.get("goal", ""), keywords))
        if len(batch) >= 500:
            con.executemany("INSERT INTO career_cards VALUES(?,?,?,?,?,?,?,?,?,?,?,?)", batch)
            con.executemany("INSERT INTO career_fts(rowid,name,keywords) VALUES(?,?,?)", fts_batch)
            batch, fts_batch = [], []
            con.commit()
    if batch:
        con.executemany("INSERT INTO career_cards VALUES(?,?,?,?,?,?,?,?,?,?,?,?)", batch)
        con.executemany("INSERT INTO career_fts(rowid,name,keywords) VALUES(?,?,?)", fts_batch)
        con.commit()
    counts["career"] = con.execute("SELECT COUNT(*) FROM career_cards").fetchone()[0]
    counts["career_old"] = con.execute("SELECT COUNT(*) FROM career_cards WHERE kind='old'").fetchone()[0]
    counts["career_work"] = con.execute("SELECT COUNT(*) FROM career_cards WHERE kind='work'").fetchone()[0]
    counts["career_template"] = con.execute("SELECT COUNT(*) FROM career_cards WHERE kind='template'").fetchone()[0]
    print(f"career done: {counts['career']}  elapsed {time.time()-started:.0f}s", flush=True)

    # ---------------- bigram postings
    print(f"writing bigram postings: {len(postings)} terms", flush=True)
    batch = []
    written = 0
    total_postings = 0
    for (kind, term), ids in postings.items():
        if not ids:
            continue
        batch.append((term, kind, enc_ids(ids)))
        total_postings += len(ids)
        if len(batch) >= 4000:
            con.executemany("INSERT INTO bigram(term,kind,postings) VALUES(?,?,?)", batch)
            written += len(batch)
            batch = []
            if written % 200000 == 0:
                print(f"  bigram {written}/{len(postings)}  elapsed {time.time()-started:.0f}s", flush=True)
    if batch:
        con.executemany("INSERT INTO bigram(term,kind,postings) VALUES(?,?,?)", batch)
    con.commit()
    counts["bigram_terms"] = con.execute("SELECT COUNT(*) FROM bigram").fetchone()[0]
    counts["bigram_postings"] = total_postings

    # ---------------- meta & optimize
    meta = {
        "schema_version": "11602",
        "version_name": "1.16.2-ultra",
        "built_at": "2026-12-24",
        "knowledge": str(counts["knowledge"]),
        "chatbook": str(counts["chatbook"]),
        "skills": str(counts["skills"]),
        "career": str(counts["career"]),
        "libraries": json.dumps({k.replace("knowledge_", ""): v for k, v in counts.items() if k.startswith("knowledge_")}, ensure_ascii=False),
    }
    con.executemany("INSERT OR REPLACE INTO meta(k,v) VALUES(?,?)", list(meta.items()))
    con.commit()
    con.execute("PRAGMA optimize")
    con.commit()
    con.close()

    # 确保没有残留 journal/wal，保证只读直挂
    for suffix in ("-journal", "-wal", "-shm"):
        p = out_path + suffix
        if os.path.exists(p):
            os.remove(p)

    size = os.path.getsize(out_path)
    sha = hashlib.sha256()
    with open(out_path, "rb") as f:
        for chunk in iter(lambda: f.read(8 * 1024 * 1024), b""):
            sha.update(chunk)
    manifest = {
        "file": os.path.basename(out_path),
        "path": out_path,
        "bytes": size,
        "mb": round(size / 1048576, 2),
        "sha256": sha.hexdigest(),
        "counts": counts,
        "elapsed_s": round(time.time() - started, 1),
    }
    with open(args.manifest, "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
    print(json.dumps(manifest, ensure_ascii=False), flush=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--knowledge-dir", required=True)
    ap.add_argument("--chatbook", required=True)
    ap.add_argument("--skills", required=True)
    ap.add_argument("--career", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--manifest", required=True)
    args = ap.parse_args()
    build(args)


if __name__ == "__main__":
    main()
