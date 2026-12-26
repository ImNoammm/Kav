#!/usr/bin/env python3
"""Every text of Kav's a rider can see, read from the source, and what Kav's languages still miss.

  tools/texts.py list [OUT.json]       every text: its English with {1} to {9}, its Hebrew, where it is, what fills it
  tools/texts.py check [FILE.json ...] what a language's words miss, have left over or have wrong (default: all of
                                       android/app/src/main/assets/lang); exits 1 when there is anything
  tools/texts.py audit                 the calls and the Hebrew in the source this can't read as a text

A text is T("English", "Hebrew") in the Kotlin code, T.count(...), PayEntry.t(ctx, "English", "Hebrew"), or the two side
by side in a constructor, a listOf or a "to" (PAIRS). A new one needs nothing here unless audit names it.
"""
import json
import os
import re
import sys
from functools import lru_cache
from itertools import product

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ANDROID = os.path.join(ROOT, "android")
LANG = os.path.join(ANDROID, "app/src/main/assets/lang")
HEBREW = re.compile("[\u05d0-\u05ea]")
SLOT = re.compile(r"\{([1-9])\}")
FORMAT = re.compile(r"%[\d.,$]*[a-zA-Z]")
MOST = 256  # ways one call can read, by its ifs
FORMS = {"ar": ["zero", "one", "two", "few", "many", "other"], "ru": ["one", "few", "many", "other"]}


# --- Kotlin, as far as its texts go -------------------------------------------------------------------------------

ESC = {"n": "\n", "t": "\t", "r": "\r", "b": "\b", '"': '"', "'": "'", "\\": "\\", "$": "$"}
OPEN, CLOSE = "([{", ")]}"


@lru_cache(None)
def string(s, i):
    """The string literal at i: its parts, ("s", text) or ("c", from, to) of the code filled in, and where it ends."""
    raw = s.startswith('"""', i)
    i += 3 if raw else 1
    parts, buf = [], []

    def flush():
        if buf:
            parts.append(("s", "".join(buf)))
            buf.clear()

    while True:
        c = s[i]
        if raw and s.startswith('"""', i):
            while s.startswith('""""', i):
                buf.append('"')
                i += 1
            flush()
            return parts, i + 3
        if not raw and c == '"':
            flush()
            return parts, i + 1
        if not raw and c == "\n":
            raise ValueError("a string that doesn't end")
        if not raw and c == "\\":
            if s[i + 1] == "u":
                buf.append(chr(int(s[i + 2:i + 6], 16)))
                i += 6
            else:
                buf.append(ESC[s[i + 1]])
                i += 2
            continue
        if c == "$" and s[i + 1] == "{":
            end = closing(s, i + 1)
            flush()
            parts.append(("c", i + 2, end))
            i = end + 1
            continue
        m = re.compile(r"\$([^\W\d]\w*)").match(s, i) if c == "$" else None
        if m:
            flush()
            parts.append(("c", m.start(1), m.end(1)))
            i = m.end()
            continue
        buf.append(c)
        i += 1


def skip(s, i):
    """Past the comment, string or character at i; i itself when it's code."""
    if s.startswith("//", i):
        e = s.find("\n", i)
        return len(s) if e < 0 else e
    if s.startswith("/*", i):
        depth, i = 1, i + 2
        while depth:
            a, b = s.find("/*", i), s.find("*/", i)
            if b < 0:
                return len(s)
            if 0 <= a < b:
                depth, i = depth + 1, a + 2
            else:
                depth, i = depth - 1, b + 2
        return i
    if s[i] == '"':
        return string(s, i)[1]
    if s[i] == "'":
        m = re.compile(r"'(\\u[0-9a-fA-F]{4}|\\.|[^\\\n])'").match(s, i)
        return m.end() if m else i
    return i


@lru_cache(None)
def closing(s, i):
    """The bracket that closes the one at i."""
    depth = 0
    while i < len(s):
        j = skip(s, i)
        if j != i:
            i = j
            continue
        if s[i] in OPEN:
            depth += 1
        elif s[i] in CLOSE:
            depth -= 1
            if depth == 0:
                return i
        i += 1
    raise ValueError("a bracket that doesn't close")


def top(s, a, b):
    """The code between a and b outside brackets, strings and comments: (place, character)."""
    i = a
    while i < b:
        j = skip(s, i)
        if j != i:
            i = j
        elif s[i] in OPEN:
            i = closing(s, i) + 1
        else:
            yield i, s[i]
            i += 1


def split(s, a, b, at):
    out, start = [], a
    for i, c in top(s, a, b):
        if c == at:
            out.append((start, i))
            start = i + 1
    out.append((start, b))
    return out


def trim(s, a, b):
    while a < b:
        if s[a].isspace():
            a += 1
        elif s.startswith("//", a) or s.startswith("/*", a):
            a = skip(s, a)
        else:
            break
    # What's left at the end: white space, or a comment after the code.
    end, i = a, a
    while i < b:
        j = skip(s, i)
        if s[i].isspace():
            i += 1
        elif j != i and s[i] == "/":
            i = j
        else:
            i = end = j if j != i else i + 1
    return a, min(end, b)


def words(s, a, b, want):
    """Where the word want stands outside brackets."""
    return [i for i, c in top(s, a, b) if s.startswith(want, i)
            and not (s[i - 1].isalnum() or s[i - 1] in "_.") and not re.match(r"\w", s[i + len(want):i + len(want) + 1])]


def one_line(code):
    return re.sub(r"\s+", " ", code).strip()


# A reading of an expression: ({condition: which way}, [parts]), parts being ("s", text) and ("c", code, place).
def read(s, a, b):
    """Every way the expression between a and b can read as a text; None when it isn't one."""
    a, b = trim(s, a, b)
    if a >= b:
        return None
    if re.compile(r"if\s*\(").match(s, a):
        p = s.index("(", a)
        q = closing(s, p)
        els, deep = None, 0
        ifs, elses = words(s, q + 1, b, "if"), words(s, q + 1, b, "else")
        for i in sorted(ifs + elses):
            if i in ifs:
                deep += 1
            elif deep:
                deep -= 1
            else:
                els = i
                break
        if els is None:
            return None
        cond = one_line(s[p + 1:q])
        return branches(s, [(cond + " ? yes", q + 1, els), (cond + " ? no", els + 4, b)], cond)
    m = re.compile(r"when\s*(\(|\{)").match(s, a)
    if m:
        p, subject = m.end() - 1, ""
        if s[p] == "(":
            q = closing(s, p)
            subject, p = one_line(s[p + 1:q]), trim(s, q + 1, b)[0]
        q = closing(s, p)
        if q + 1 < b:
            return None
        return branches(s, [(one_line(s[c:d]), e, f) for c, d, e, f in arms(s, p + 1, q)], "when " + subject)
    if s[a] == "(" and closing(s, a) == b - 1:
        return read(s, a + 1, b - 1)
    # Anything looser than a + makes it code: a ?: b, a == b, a to b.
    flat = [(i, c) for i, c in top(s, a, b)]
    text = "".join(c for _, c in flat)
    if re.search(r"\?:|==|!=|&&|\|\||->|[<>=]", text) or words(s, a, b, "to"):
        return None
    ways = [({}, [])]
    found = False
    for c, d in split(s, a, b, "+"):
        c, d = trim(s, c, d)
        if c < d and s[c] == '"' and string(s, c)[1] == d:
            found = True
            more = template(s, string(s, c)[0])
        else:
            whole = c < d and s[c] == "(" and closing(s, c) == d - 1
            inner = read(s, c, d) if whole or c > a and re.compile(r"(if|when)\b").match(s, c) else None
            found = found or inner is not None
            more = inner or [({}, [("c", one_line(s[c:d]), c)])]
        ways = joined(ways, more)
    return ways if found else None


def arms(s, a, b):
    """A when's branches: (condition from, to, body from, to)."""
    arrows = [i for i, c in top(s, a, b) if s.startswith("->", i)]
    starts = []
    for k, i in enumerate(arrows):
        low = arrows[k - 1] + 2 if k else a
        cut = low
        if k:
            for j, c in top(s, low, i):
                if c in "\n;" and s[low:j].strip():
                    # A list of conditions goes on over a line that ends with a comma.
                    if not s[low:j].rstrip().endswith(","):
                        cut = j + 1
        starts.append(cut)
    out = []
    for k, i in enumerate(arrows):
        end = starts[k + 1] if k + 1 < len(arrows) else b
        out.append((*trim(s, starts[k], i), i + 2, end))
    return out


def branches(s, list_, key):
    out = []
    for name, a, b in list_:
        a, b = trim(s, a, b)
        if a < b and s[a] == "{" and closing(s, a) == b - 1:
            a, b = trim(s, a + 1, b - 1)
        if s[a:b] == "null":
            continue
        ways = read(s, a, b)
        if ways is None:
            ways = [({}, [("c", one_line(s[a:b]), a)])]
        out += [({**w, key: name}, p) for w, p in ways]
    # Only code on every side: a value, not a text.
    if not any(k == "s" for _, p in out for k, *_ in p) and not any(not p for _, p in out):
        return None
    return out


def plain(code):
    """What a few of Kav's own helpers put in a text, where it's words and nothing is filled in; None for anything else."""
    m = re.fullmatch(r'T\.ltr\("([^"$]*)"\)', code)
    if m:
        return m.group(1)
    m = re.fullmatch(r"megabytes\((\d+)\)", code)
    if m:
        return m.group(1) + " MB"
    # The hyphen between a Hebrew prefix and a name in Hebrew letters.
    return "" if code.startswith("heMark(") else None


def template(s, parts):
    ways = [({}, [])]
    for p in parts:
        if p[0] == "s":
            more = [({}, [p])]
        elif plain(one_line(s[p[1]:p[2]])) is not None:
            more = [({}, [("s", plain(one_line(s[p[1]:p[2]])))])]
        else:
            more = read(s, p[1], p[2]) or [({}, [("c", one_line(s[p[1]:p[2]]), p[1])])]
        ways = joined(ways, more)
    return ways


def joined(a, b):
    out = []
    for (w, p), (v, q) in product(a, b):
        if all(w.get(k, x) == x for k, x in v.items()):
            out.append(({**w, **v}, p + q))
    if len(out) > MOST:
        raise ValueError("too many ways to read it")
    return out


def calls(s, a=0, b=None):
    """Every call and every infix "to" in the code, in what's filled into its strings too: (name, place, argument spans)."""
    b = len(s) if b is None else b
    i = a
    while i < b:
        if s[i] == '"':
            parts, e = string(s, i)
            for p in parts:
                if p[0] == "c":
                    yield from calls(s, p[1], p[2])
            i = e
            continue
        j = skip(s, i)
        if j != i:
            i = j
            continue
        if s[i] == "(":
            m = re.compile(r"([\w.]*)\s*(?:<[^<>()]*>)?$").search(s, max(a, i - 80), i)
            name = m.group(1) if m else ""
            yield name, (m.start(1) if name else i), split(s, i + 1, closing(s, i), ",")
        i += 1


def literals(s, a=0, b=None):
    """Every string literal, those inside what's filled in too: (place, end, its own words)."""
    b = len(s) if b is None else b
    i = a
    while i < b:
        if s[i] == '"':
            parts, e = string(s, i)
            yield i, e, "".join(p[1] for p in parts if p[0] == "s")
            for p in parts:
                if p[0] == "c":
                    yield from literals(s, p[1], p[2])
            i = e
            continue
        j = skip(s, i)
        i = j if j != i else i + 1


# --- What's a text ------------------------------------------------------------------------------------------------

# Hebrew in the source that no rider reads as one of Kav's texts, by file and what the line has: the ministry's own form,
# names to look for in the timetable, what other apps and sites write. audit lists any other.
NOT_TEXTS = [
    # What's looked for in other people's words: names in the timetable, addresses, alerts, places, what Rav-Pass shows.
    ("data/Addresses.kt", ""), ("data/GoogleAlerts.kt", ""), ("data/GoogleMaps.kt", ""), ("data/RideAlerts.kt", ""),
    ("data/Search.kt", ""), ("data/TownHub.kt", ""), ("data/Metronit.kt", ""), ("data/RavPassProfiles.kt", ""), ("data/RavPassTicket.kt", ""),
    ("data/KavPlan.kt", "LATE_WORDS"), ("data/UsualRideTimes.kt", "NO_SERVICE|HOURS"), ("data/PlacePhotos.kt", ""), ("ui/Common.kt", "Regex"), ("ui/LiveText.kt", 's == "now"'),
    ("ui/Lines.kt", r'agencyOf\(route\) ==|^\s*"[^"]+" -> T\('), ("ui/StreetView.kt", "ONE_FINGER"), ("ui/Home.kt", "SAVED_STARTS"),
    # An operator's name (names are not in this list) and Sababus's colors.
    ("ui/Operators.kt", ""),
    # The Hebrew a pair's own Hebrew is made with.
    ("ui/RavPass.kt", "he(In|From|Of): String"), ("ui/DirectionsOnline.kt", r'-> "מ|-> heJoin'),
    # The ministry's form, filled in Hebrew whatever Kav is in.
    ("ui/Report.kt", ""),
    # Each language by its own name, and a link's page, which is in English or Hebrew.
    ("ui/Settings.kt", r'listOf\("English"'), ("ui/Strings.kt", "HE"), ("ui/ExtensionsScreen.kt", "English · "), ("ui/ShareSheet.kt", r"if \(he\)"),
]
# The same where they stand in pairs as English and Hebrew do.
NOT_PAIRS = re.compile(r"data/(GoogleMaps|RavPassProfiles|RavPassTicket|PlacePhotos)\.kt|ui/Strings\.kt")

# T with something other than two texts, each for a reason: the texts are where the value is made (an enum's, a list's),
# or they are in the rider's own language of the two (What's new, the start notice).
NOT_READ = [
    ("data/KavPlan.kt", "T(en, he)"), ("data/StartNotice.kt", "T(en["), ("data/Updates.kt", "T(en, he)"), ("data/WhatsNew.kt", "T(o.optString"),
    ("ui/Accent.kt", "T(nameEn, nameHe)"), ("ui/DirectionsOnline.kt", "T(HERE[0], HERE[1])"), ("ui/RavPass.kt", "T(en, he)"),
    ("ui/Report.kt", "T(en, he)"), ("ui/Report.kt", "T(enDetail, heDetail)"),
]


class File:
    def __init__(self, path):
        self.path = os.path.relpath(path, ROOT)
        self.s = open(path, encoding="utf-8").read()
        self.claimed = []

    def line(self, i):
        return self.s.count("\n", 0, i) + 1


def sources():
    for at, dirs, names in os.walk(ANDROID):
        dirs[:] = sorted(d for d in dirs if d not in ("build", "test", "androidTest", "checks", ".gradle"))
        for n in sorted(names):
            if n.endswith((".kt", ".java")):
                yield File(os.path.join(at, n))


def keyed(way_en, way_he):
    """A pair's key, its Hebrew, and what fills each slot."""
    en, he, slots = "", "", []
    for p in way_en:
        if p[0] == "s":
            en += p[1]
        else:
            slots.append(p[1])
            en += "{%d}" % len(slots)
    free = list(range(len(slots)))
    codes = [p[1] for p in way_he if p[0] == "c"]
    given, other = {}, {}
    for k, c in enumerate(codes):
        same = next((n for n in free if slots[n] == c), None)
        if same is not None:
            given[k] = same
            free.remove(same)
    # The rest in order: PayApp.current.label() in English is PayApp.current.he in Hebrew.
    for k, c in enumerate(codes):
        if k not in given:
            if c in slots:
                given[k] = slots.index(c)
            elif free:
                given[k] = free.pop(0)
                other[given[k] + 1] = c
            else:
                given[k] = None
    k = 0
    for p in way_he:
        if p[0] == "s":
            he += p[1]
        else:
            he += "{%d}" % (given[k] + 1) if given[k] is not None else "{?%s}" % p[1]
            k += 1
    return en, he, slots, other


COUNTED = re.compile(r"(^|\W)(n|size|count\w*|minutes?|mins?|left|days?|hours?|stops|total|toInt\(\)|\w*(Count|Minutes|Min|Stops|Days|Size))\W*$")


def is_count(en, k, code):
    after = en.split("{%d}" % k, 1)[1]
    return bool(COUNTED.search(code)) and bool(re.match(r"[ \u00a0]?(more |other |live |saved |new )?[a-z]", after))


def constants(files):
    out = {}
    for f in files:
        for m in re.finditer(r"\bval (\w+)(?:: String)? = (?=\")", f.s):
            parts, _ = string(f.s, m.end())
            if len(parts) == 1 and parts[0][0] == "s":
                out.setdefault(m.group(1), set()).add(parts[0][1])
    return {k: next(iter(v)) for k, v in out.items() if len(v) == 1}


def collect():
    files = list(sources())
    const = constants(files)
    texts, unread, stats = {}, [], {"T(": 0, "T( read": 0, "T.count(": 0, "t(ctx": 0, "pairs": 0}

    def add(f, place, en, he, slots, kind, counts=(), other=None):
        if not en.strip():
            return
        t = texts.setdefault(en, {"en": en, "he": {}, "slots": {}})
        t["he"].setdefault(he, []).append({"at": "%s:%d" % (f.path, f.line(place)), "from": kind,
                                           **({"code": {str(i + 1): c for i, c in enumerate(slots)}} if slots else {}),
                                           **({"hebrew code": {str(i): c for i, c in other.items()}} if other else {})})
        for i, c in enumerate(slots, 1):
            q = t["slots"].setdefault(str(i), {"count": False})
            q["count"] = q["count"] or i in counts or is_count(en, i, c)

    def pair(f, place, a, b, kind):
        s = f.s
        try:
            en, he = read(s, *a), read(s, *b)
        except (ValueError, KeyError, IndexError) as x:
            unread.append((f, place, str(x)))
            return False
        if en is None:
            en = named(f, place, a, const)
        if he is None and en is not None:
            he = prefixed(s, b)
        if en is None or he is None:
            return False
        for (w, p), (v, q) in product(en, he):
            if all(w.get(k, x) == x for k, x in v.items()):
                add(f, place, *keyed(p, q)[:3], kind, other=keyed(p, q)[3])
        f.claimed += [a, b]
        return True

    for f in files:
        s = f.s
        if f.path.endswith(".java"):
            continue
        for name, place, args in calls(s):
            last = name.split(".")[-1]
            args = [(x, y) for x, y in (trim(s, x, y) for x, y in args) if x < y]
            args = [(trim(s, re.compile(r"\w+\s*=(?!=)\s*").match(s, x).end(), y) if re.compile(r"\w+\s*=(?!=)\s*").match(s, x) else (x, y)) for x, y in args]
            if s[max(0, place - 40):place].rstrip().endswith("fun"):
                continue
            if name in ("T", "uk.noammm.kav.ui.T"):
                stats["T("] += 1
                if len(args) == 2 and (days(f, place, args, add) or pair(f, place, args[0], args[1], "T")):
                    stats["T( read"] += 1
                else:
                    unread.append((f, place, "not two texts"))
            elif name.endswith("T.count"):
                stats["T.count("] += 1
                try:
                    a = [read(s, *x) for x in args[1:]]
                    if len(a) != 4 or any(x is None or len(x) != 1 for x in a):
                        raise ValueError("not four texts")
                except ValueError as x:
                    unread.append((f, place, str(x)))
                    continue
                n = ("c", one_line(s[slice(*args[0])]), place)
                add(f, place, *keyed(a[0][0][1], a[1][0][1])[:3], "count, one")
                add(f, place, *keyed([n, ("s", " ")] + a[2][0][1], [n, ("s", " ")] + a[3][0][1])[:3], "count", counts=(1,))
                f.claimed += args[1:]
            elif last == "t" and len(args) == 3:
                stats["t(ctx"] += 1
                if not pair(f, place, args[1], args[2], "t"):
                    unread.append((f, place, "not two texts"))
            elif name.endswith("T.own"):   # always in Kav's own two languages
                f.claimed += args
            elif not NOT_PAIRS.search(f.path) and not (name in ("setOf", ".put") or name == "listOf" and f.path.endswith("ui/Settings.kt")):
                k = 0
                while k < len(args):
                    k += 1
                    x, y = args[k - 1]
                    # "English" to "Hebrew"
                    to = [i for i in words(s, x, y, "to")]
                    if to:
                        x, y, z, w = *trim(s, x, to[-1]), *trim(s, to[-1] + 2, y)
                        if s[x:y].startswith("(") or not both(s, (x, y), (z, w)):
                            continue
                        if pair(f, x, (x, y), (z, w), "to"):
                            stats["pairs"] += 1
                    elif k < len(args) and both(s, args[k - 1], args[k]):
                        if pair(f, x, args[k - 1], args[k], name or "()"):
                            stats["pairs"] += 1
                            k += 1
    return files, texts, unread, stats


def both(s, a, b):
    """English beside its Hebrew: only plain strings count, outside T."""
    if not HEBREW.search(s, *b):
        return False
    try:
        en, he = read(s, *a), read(s, *b)
    except (ValueError, KeyError, IndexError):
        return False

    def own(ways):
        return "".join(p[1] for _, w in ways for p in w if p[0] == "s")
    return bool(en and he and not HEBREW.search(own(en)) and re.search("[A-Za-z]", own(en)) and HEBREW.search(own(he)))


def prefixed(s, b):
    """A name after a Hebrew prefix: heJoin("prefix", name), fromPlaceHe(name); or a name that is Hebrew as it is."""
    code = one_line(s[slice(*b)])
    m = re.fullmatch(r'heJoin\("([^"]+)", (\w+)(?:, "[^"]*")?\)', code) or re.fullmatch(r"fromPlaceHe()\((\w+)\)", code)
    if m:
        return [({}, [("s", m.group(1) or "\u05de"), ("c", m.group(2), b[0])])]
    return [({}, [("c", code, b[0])])] if code == "number" else None


def named(f, place, a, const):
    """T(m, "...") in a when's branch: m is what the branch is for, a text or a constant."""
    s = f.s
    if not re.fullmatch(r"\w+", s[slice(*a)]):
        return None
    line = s[s.rfind("\n", 0, place) + 1:place]
    m = re.fullmatch(r"\s*(.+?)\s*->\s*(return )?", line)
    if not m:
        return None
    out = []
    for c in re.findall(r'"[^"]*"|[\w.]+', m.group(1)):
        v = c[1:-1] if c[0] == '"' else const.get(c.split(".")[-1])
        if v is None:
            return None
        out.append(({"when": c}, [("s", v)]))
    return out


def days(f, place, args, add):
    """T(listOf("Sun", ...)[d], listOf("...", ...)[d]): each with its own."""
    s, lists = f.s, []
    for a, b in args:
        m = re.compile(r"listOf\(").match(s, a)
        if not m or not s[closing(s, m.end() - 1) + 1:b].startswith("["):
            return False
        ways = [read(s, *x) for x in split(s, m.end(), closing(s, m.end() - 1), ",")]
        if any(w is None or len(w) != 1 for w in ways):
            return False
        lists.append([w[0][1] for w in ways])
    if len(lists[0]) != len(lists[1]):
        return False
    for en, he in zip(*lists):
        add(f, place, *keyed(en, he)[:3], "T")
    f.claimed += args
    return True


def android():
    """Android's own strings: by module and name, the English and the Hebrew."""
    out = []
    for module in ("app", "pay"):
        res = os.path.join(ANDROID, module, "src/main/res")
        he = {}
        for lang in ("values-iw", "values"):
            at = os.path.join(res, lang)
            for n in sorted(os.listdir(at)):
                src = open(os.path.join(at, n), encoding="utf-8").read()
                for name, v in re.findall(r'<string name="(\w+)">(.*?)</string>', src, re.S):
                    v = v.replace("\\'", "'").replace("&amp;", "&")
                    if lang == "values-iw":
                        he[name] = v
                    else:
                        out.append({"module": module, "name": name, "en": v, "he": he.get(name, v)})
    return out


def unclaimed(files):
    for f in files:
        for a, b, own in literals(f.s):
            if HEBREW.search(own) and not any(x <= a and b <= y for x, y in f.claimed):
                line = f.s[f.s.rfind("\n", 0, a) + 1:(f.s.find("\n", a) + 1 or len(f.s) + 1) - 1]
                if not any(f.path.endswith(p) and re.search(r, line) for p, r in NOT_TEXTS):
                    yield f, a, line.strip()


def unanswered(unread):
    return [(f, i, why) for f, i, why in unread if not any(f.path.endswith(p) and f.s.startswith(c, i) for p, c in NOT_READ)]


# --- A language's words ---------------------------------------------------------------------------------------------

def pattern(key):
    """A key as Kav's own code matches it (ext/Languages.kt): its own words and its slots; None when it can't be."""
    slots = SLOT.findall(key)
    parts = re.split(r"\{[1-9]\}", key)
    if len(set(slots)) != len(slots) or not all(parts[1:-1]) or not re.search(r"[^\W\d_]", "".join(parts)):
        return None
    return parts, slots


def fits(p, text):
    parts, slots = p
    if len(text) < sum(map(len, parts)) + len(slots) or not text.startswith(parts[0]) or not text.endswith(parts[-1]):
        return False
    end, at = len(text) - len(parts[-1]), len(parts[0])
    for i in range(len(slots)):
        nxt = end if i == len(slots) - 1 else text.find(parts[i + 1], at + 1)
        if nxt <= at or nxt > end:
            return False
        at = nxt + (len(parts[i + 1]) if i < len(slots) - 1 else 0)
    return True


def source_problems(texts):
    """Keys Kav couldn't tell apart, or couldn't match at all."""
    pats = {k: pattern(k) for k in texts if SLOT.search(k)}
    for k, p in pats.items():
        if p is None:
            yield "%r: nothing between two of its slots, or no words of its own (%s)" % (k, where(texts[k]))
    order = sorted((k for k in pats if pats[k]), key=lambda k: -sum(map(len, pats[k][0])))
    for k in order:
        for fill in ("7", "Xy 7"):
            text = SLOT.sub(lambda m: fill, k)
            got = next((q for q in order if fits(pats[q], text)), None)
            if text in texts:
                yield "%r reads as the text %r when %r is filled in" % (k, text, fill)
            elif got != k:
                yield "%r is taken for %r (%s)" % (k, got, where(texts[k]))


def where(t):
    return ", ".join(sorted({a["at"].split("/")[-1] for ats in t["he"].values() for a in ats}))


def check(path, texts, strings):
    """What's wrong with a language's words, and what's worth a look."""
    lang = os.path.basename(path).split(".")[0]
    forms = FORMS.get(lang)
    bad, look = [], []

    def twice(pairs):
        for k in {k for k, _ in pairs if sum(k == q for q, _ in pairs) > 1}:
            bad.append("TWICE %r" % k)
        return dict(pairs)
    try:
        words_ = json.load(open(path, encoding="utf-8"), object_pairs_hook=twice)
    except ValueError as x:
        return ["NOT JSON %s" % x], []

    def text(k, v, slots, by=None, form=None, unsaid=()):
        if not isinstance(v, str) or not v.strip():
            bad.append("EMPTY %r" % k)
            return
        used = set(SLOT.findall(v))
        # Arabic's zero, one and two are said without the number; Russian's one is 21 and 31 too.
        free = {by} if form in ("zero", "one", "two") and lang == "ar" else set()
        # Nor what the Hebrew it goes with doesn't say ("in a minute" for the 1).
        free |= set(unsaid)
        if used - slots:
            bad.append("SLOTS %r: %r has {%s}, which the English doesn't" % (k, v, "} {".join(sorted(used - slots))))
        if slots - used - free:
            bad.append("SLOTS %r: %r is missing {%s}" % (k, v, "} {".join(sorted(slots - used - free))))
        if sorted(FORMAT.findall(k)) != sorted(FORMAT.findall(v)):
            bad.append("FORMAT %r: %r doesn't have the same %%s and %%d" % (k, v))
        # Arabic's "and" is written onto the word after it.
        if k == " and " and v.strip() and v[0] == " ":
            return
        if re.match(r"\s*", k).group() != re.match(r"\s*", v).group() or re.search(r"\s*$", k).group() != re.search(r"\s*$", v).group():
            bad.append("SPACE %r: %r doesn't begin or end with the same white space" % (k, v))
        if HEBREW.search(v):
            look.append("HEBREW %r: %r" % (k, v))
        if re.search(" [\u2013\u2014] ", v):
            bad.append("DASH %r: %r" % (k, v))

    def value(k, v, slots, counts, unsaid=()):
        if isinstance(v, dict):
            by = str(v.get("by", ""))
            if by not in slots:
                bad.append("COUNT %r: \"by\" isn't one of its slots" % k)
                return
            for f in sorted(set(v) - {"by"} - set(forms or v)):
                bad.append("COUNT %r: no such form: %s" % (k, f))
            for f in (forms or ["other"]):
                if f not in v:
                    bad.append("COUNT %r: the form %r is missing" % (k, f))
            for f, x in v.items():
                if f != "by":
                    text(k, x, slots, by, f, unsaid)
        else:
            text(k, v, slots, unsaid=unsaid)
            if counts and isinstance(v, str):
                look.append("COUNTED? %r: %r has one form for every number" % (k, v))

    for k, t in texts.items():
        if k not in words_:
            if not t["same"]:
                bad.append("MISSING %r (%s)" % (k, where(t)))
            continue
        v, slots = words_[k], set(SLOT.findall(k))
        counts = any(s["count"] for s in t["slots"].values())
        if isinstance(v, dict) and "he" in v:
            if set(v) != {"he"} or not isinstance(v["he"], dict):
                bad.append("MEANINGS %r: \"he\" and nothing else" % k)
                continue
            for h in t["he"]:
                if h not in v["he"]:
                    bad.append("MISSING %r where the Hebrew is %r (%s)" % (k, h, where(t)))
            for h, x in v["he"].items():
                if h not in t["he"]:
                    bad.append("LEFT OVER %r where the Hebrew is %r" % (k, h))
                value(k, x, slots, counts, slots - set(SLOT.findall(h)))
        else:
            value(k, v, slots, counts)
            if len(t["he"]) > 1:
                look.append("MEANINGS? %r: %r for all of %s" % (k, v, " | ".join(t["he"])))
    for k in words_:
        if k not in texts:
            bad.append("LEFT OVER %r" % k)
    for module, name in sorted({(s["module"], s["name"]) for s in strings}) if forms else ():
        at = os.path.join(ANDROID, module, "src/main/res", "values-" + lang)
        own = "".join(open(os.path.join(at, n), encoding="utf-8").read() for n in os.listdir(at)) if os.path.isdir(at) else ""
        if '<string name="%s">' % name not in own:
            bad.append("ANDROID %s: %s/%s isn't in values-%s" % (lang, module, name, lang))
    return bad, look


def main():
    what = sys.argv[1] if len(sys.argv) > 1 else "check"
    files, texts, unread, stats = collect()
    for k, t in texts.items():
        # Said the same in every language: only signs, or a name the Hebrew leaves in Latin letters.
        t["same"] = list(t["he"]) == [k]
    odd = ["UNREAD %s:%d: %s: %s" % (f.path, f.line(i), why, one_line(f.s[i:i + 120])) for f, i, why in unanswered(unread)]
    odd += ["HEBREW %s:%d: %s" % (f.path, f.line(i), line[:200]) for f, i, line in unclaimed(files)]
    odd += ["SOURCE " + x for x in source_problems(texts)]
    if what == "audit":
        print(", ".join("%s %d" % x for x in stats.items()) + ", texts %d" % len(texts))
        print("\n".join(odd))
        return 1 if odd else 0
    if what == "list":
        out = {"texts": [{"en": k, "he": [{"he": h, "at": ats} for h, ats in t["he"].items()], "slots": t["slots"],
                          "same": t["same"], "piece": k != k.strip()} for k, t in texts.items()], "android": android()}
        json.dump(out, open(sys.argv[2], "w", encoding="utf-8") if len(sys.argv) > 2 else sys.stdout, ensure_ascii=False, indent=1)
        return 0
    if what != "check":
        print(__doc__)
        return 2
    paths = [p for p in sys.argv[2:] if not p.startswith("-")]
    if not paths:
        paths = [os.path.join(LANG, n) for n in sorted(os.listdir(LANG))]
    wrong = len(odd)
    print("\n".join(odd)) if odd else None
    for p in paths:
        bad, look = check(p, texts, android())
        wrong += len(bad)
        print("%s: %d wrong, %d worth a look" % (os.path.basename(p), len(bad), len(look)))
        print("\n".join(["  " + x for x in bad] + ["  look: " + x for x in look]))
    return 1 if wrong else 0


if __name__ == "__main__":
    sys.exit(main())
