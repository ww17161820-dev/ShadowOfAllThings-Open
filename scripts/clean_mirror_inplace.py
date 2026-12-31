#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""从现有 libshadow_system_ro.so 物理重打纯净镜像（原地逐条修复，不依赖外部原始语料）。

做法：
 1. 直接遍历现有 SQLite 镜像的 1,032,659 行；
 2. 对每个文本字段按 DataSanitizer 同一套规则逐条修复（剥 HTML 标签/实体、
    压平重复标点、清控制符与损坏字符、剔除乱码碎片），正文 BLOB 解压后修复再压缩回写；
 3. 同步维护 FTS5 trigram 索引（delete 旧值 + insert 新值）；
 4. 四类资产行数与所有计数口径 100% 不变（不删品类、不减条目）；
 5. 输出新的字节数与 SHA-256，供 manifest / CI / 单测刷新。

用法：python3 scripts/clean_mirror_inplace.py <mirror.so> [--dry-run]
"""
import hashlib, json, re, sqlite3, sys, time, zlib

HTML_TAG = re.compile(r'<(?:!--[\s\S]*?--|!DOCTYPE[^>]*|/?[a-zA-Z][a-zA-Z0-9]*(\s[^<>]*)?/?)\s*>', re.I)
HTML_ENT = re.compile(r'&(?:nbsp|amp|lt|gt|quot|apos|#\d+|#x[0-9a-fA-F]+);')
PUNC_RUN = re.compile(r'([！!。？?，,～~、])\1+')
MOJI = re.compile('[\u00c0-\u00ff\u00a1-\u00bf\u2010-\u2015\u2020\u2021\u20ac\u2022]{3,}')
CTRL = re.compile('[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]')
SPACE = re.compile('[ \t]{2,}')
NLSPACE = re.compile(' *\n *')
ENTITY = {'nbsp':' ','amp':'&','lt':'<','gt':'>','quot':'"','apos':"'"}

def clean(s):
    if not isinstance(s, str):
        s = '' if s is None else str(s)
    if not s: return s
    s = HTML_TAG.sub(' ', s)
    def dec(m):
        name = m.group(0)[1:-1]
        if name.lower() in ENTITY: return ENTITY[name.lower()]
        try:
            code = int(name[2:],16) if name.lower().startswith('#x') else int(name[1:])
            return chr(code) if 1 <= code <= 0x10ffff and not (0xd800 <= code <= 0xdfff) else ' '
        except Exception: return ' '
    s = HTML_ENT.sub(dec, s)
    s = PUNC_RUN.sub(lambda m: m.group(1), s)
    s = CTRL.sub('', s)
    s = MOJI.sub(lambda m: '' if any('\u00c0' <= c <= '\u00ff' for c in m.group(0)) else m.group(0), s)
    s = s.replace('\ufffd', '')
    s = SPACE.sub(' ', s)
    s = NLSPACE.sub('\n', s)
    return s.strip()

def dec_blob(v):
    if v is None: return ''
    if isinstance(v, bytes):
        try: return zlib.decompress(v).decode('utf-8','replace')
        except Exception: return ''
    return str(v)

def enc_blob(s):
    return zlib.compress(s.encode('utf-8'), 6)

def sha256(path):
    h = hashlib.sha256()
    with open(path,'rb') as f:
        for chunk in iter(lambda: f.read(1024*1024), b''): h.update(chunk)
    return h.hexdigest()

def main():
    path = sys.argv[1]
    dry = '--dry-run' in sys.argv
    con = sqlite3.connect(path)
    con.execute('PRAGMA journal_mode=DELETE')
    con.execute('PRAGMA synchronous=OFF')
    con.execute('PRAGMA cache_size=-200000')
    stats = {}
    # (table, id列, [(文本列, 是否zlib)], fts表, fts列, rowid列)
    plans = [
        ('knowledge','id',[('title',False),('content',True),('tags',False),('sub_tags',False),
                           ('stage',False),('source',False)],
         'knowledge_fts',['title','sub_tags']),
        ('chatbook','id',[('question',False),('answer',True),('tags',False)],
         'chatbook_fts',['question']),
        ('skills','id',[('name',False),('summary',False),('cat',False),('hits',False),('body',True),
                        ('src',False),('url',False),('risk',False),('license_status',False),('security_review',False)],
         'skills_fts',['name','summary']),
        ('career_cards','id',[('name',False),('industry',False),('position',False),
                              ('scenario',False),('goal',False),('keywords',False),
                              ('sop',True),('script',True),('steps',False),('source',False)],
         'career_fts',['name','keywords']),
    ]
    for table, idcol, cols, fts, fts_cols in plans:
        t0 = time.time(); changed = 0; total = 0; fts_changed = 0
        names = [c for c,_ in cols]
        cur = con.execute(f"SELECT {idcol},{','.join(names)} FROM {table}")
        updates = []
        fts_ops = []
        for row in cur:
            total += 1
            rid = row[0]
            vals = {}
            for i,(c,isblob) in enumerate(cols):
                orig = row[i+1]
                if not isblob and orig is not None and not isinstance(orig, str):
                    vals[c] = orig  # 数值列保持原值与类型，不参与文本净化
                    continue
                raw = dec_blob(orig) if isblob else (orig or '')
                vals[c] = clean(raw)
            def before(i, c):
                o = row[i+1]
                if cols[i][1]: return dec_blob(o)
                if o is None: return ''
                return o if isinstance(o, str) else str(o)
            if all(vals[c] == before(i, c) for i,c in enumerate(names)):
                continue
            changed += 1
            if not dry:
                sets, args = [], []
                for c,isblob in cols:
                    sets.append(f"{c}=?")
                    args.append(enc_blob(vals[c]) if isblob else vals[c])
                args.append(rid)
                updates.append((f"UPDATE {table} SET {','.join(sets)} WHERE {idcol}=?", args))
                # FTS5 普通表：先 delete 旧值，再 insert 新值（rowid 与源表 id 一致）
                old_fts = [row[names.index(f)+1] or '' for f in fts_cols]
                new_fts = [vals.get(f, old_fts[i]) for i,f in enumerate(fts_cols)]
                if old_fts != new_fts:
                    fts_changed += 1
                    delq = f"DELETE FROM {fts} WHERE rowid=?"
                    insq = f"INSERT INTO {fts}(rowid,{','.join(fts_cols)}) VALUES(?,{','.join('?' for _ in fts_cols)})"
                    fts_ops.append((delq,[rid]))
                    fts_ops.append((insq,[rid]+new_fts))
        if not dry:
            con.execute('BEGIN')
            try:
                for q,a in updates: con.execute(q,a)
                # 普通 FTS5 表用 DELETE + INSERT 维护 trigram 索引
                for q,a in fts_ops: con.execute(q,a)
                con.commit()
            except Exception:
                con.rollback()
                raise
        stats[table] = {'rows':total,'repaired':changed,'fts_reindexed':fts_changed,
                        'seconds':round(time.time()-t0,1)}
        print(table, stats[table], flush=True)
    con.close()
    info = {'bytes':__import__('os').path.getsize(path),'sha256':sha256(path),'stats':stats,'dry_run':dry}
    print('RESULT', json.dumps(info, ensure_ascii=False), flush=True)

if __name__ == '__main__': main()
