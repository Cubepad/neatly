"""Checks the merge rules in sync.md. Random devices edit, tick, move, pin, label, lock, delete and
undo one note, with wrong clocks and folder copies that arrive late, out of order or not at all.
Afterwards:
  - every device must show the same note
  - no text may be gone unless someone who could see it replaced or deleted it
  - for every part of the note, the newest change must have won

Run: python simulate.py [runs] [first seed]
"""
import random
import sys

# A stamp is (time, device). A "seen" is {device: time of its latest change included}.


def covers(seen, stamp):
    return stamp[1] in seen and seen[stamp[1]] >= stamp[0]


def join_seen(a, b):
    return {d: max(a.get(d, t), b.get(d, t)) for d, t in {**a, **b}.items()}


def within(a, b):
    return all(covers(b, (t, d)) for d, t in a.items())


def newest(a, b):
    """Merges two sets of parts. Each part is (stamp, value) and the higher stamp wins."""
    return {k: max((p[k] for p in (a, b) if k in p), key=lambda part: part[0]) for k in {**a, **b}}


class Content:
    """Title, text and checklist: the parts a locked note hides."""

    def __init__(self, parts, items, removed, seen, sealed=False):
        self.parts, self.all_items, self.removed, self.seen, self.sealed = parts, items, removed, seen, sealed

    @property
    def items(self):
        """Items that show. Removed ones stay in the file, hidden, until every device has the removal."""
        return {i: x for i, x in self.all_items.items() if item_shows(x, self.removed.get(i, {}))}

    def shown(self):
        """{what's on screen: its stamp}"""
        out = {self.parts["title"][1]: self.parts["title"][0]}
        stamp, (is_list, text) = self.parts["body"]
        if is_list:
            out.update({i["text"][1]: i["text"][0] for i in self.items.values()})
        else:
            out[text] = stamp
        return out

    def view(self):
        order = sorted(self.items, key=lambda i: (self.items[i]["pos"][1], i))
        return (self.parts["title"][1], self.parts["body"][1],
                [(i, self.items[i]["text"][1], self.items[i]["checked"][1]) for i in order])


def item_shows(item, removed):
    """New text, or an untick, that the removal didn't know about brings an item back."""
    return not covers(removed, item["text"][0]) or (not item["checked"][1] and not covers(removed, item["checked"][0]))


def join_content(a, b):
    removed = {i: join_seen(a.removed.get(i, {}), b.removed.get(i, {})) for i in {**a.removed, **b.removed}}
    items = {}
    for i in {**a.all_items, **b.all_items}:
        x, y = a.all_items.get(i), b.all_items.get(i)
        if x and y:
            items[i] = newest(x, y)
        else:
            item, other = (x, b) if x else (y, a)
            if not all(covers(other.seen, stamp) for stamp, _ in item.values()):  # else it was removed and cleared
                items[i] = item
    removed = {i: seen for i, seen in removed.items() if i in items}
    return Content(newest(a.parts, b.parts), items, removed, join_seen(a.seen, b.seen), a.sealed or b.sealed)


class Note:
    """meta: pin, colour, labels, photos, locked. contents: usually one, more while a locked one waits."""

    def __init__(self, meta, contents, deleted):
        self.meta, self.contents, self.deleted = meta, contents, deleted

    @property
    def gone(self):
        """Deleted for good, with nothing here that the deletion didn't know about."""
        return within(self.changes(), self.deleted)

    def everything(self):
        return join_seen(self.changes(), self.deleted)

    def changes(self):
        seen = {}
        for c in self.contents:
            seen = join_seen(seen, c.seen)
        for (at, by), _ in self.meta.values():
            seen[by] = max(at, seen.get(by, at))
        return seen


class Device:
    def __init__(self, name, clock_error, log):
        self.name, self.clock_error, self.log = name, clock_error, log
        self.note, self.history, self.vault_open = None, set(), True

    # ---- What a person does ----

    def stamp(self, clock):
        known = self.note.everything().values() if self.note else []
        return max([clock + self.clock_error] + [t + 1 for t in known]), self.name

    def readable(self):
        """The content a person can see and edit now, or None."""
        if not self.note or self.note.gone:
            return None
        if self.vault_open:
            self.settle()
            return self.note.contents[0]
        # With a version still waiting, an edit would wrongly claim to include it.
        waiting = len(self.note.contents) > 1 or self.note.contents[0].sealed or self.note.meta["locked"][1]
        return None if waiting else self.note.contents[0]

    def write(self, clock, content, meta=None, parts=None, items=None, remove=()):
        s = self.stamp(clock)
        for k, v in (meta or {}).items():
            self.note.meta[k] = (s, v)
            self.log.wrote(("meta", k), s)
        new = None
        if content:
            new = Content(dict(content.parts), {i: dict(x) for i, x in content.all_items.items()},
                          dict(content.removed), {**content.seen, self.name: s[0]}, content.sealed)
            before = content.shown()
            for k, v in (parts or {}).items():
                new.parts[k] = (s, v)
                self.log.wrote(("part", k), s)
            for i, changes in (items or {}).items():
                if i in new.removed:  # it came back: count its text as new, or a tick would hide it again
                    changes = {"text": new.all_items[i]["text"][1], **changes}
                new.all_items.setdefault(i, {}).update({k: (s, v) for k, v in changes.items()})
                for k in changes:
                    self.log.wrote(("item", i, k), s)
            for i in remove:
                new.removed[i] = dict(new.seen)
            self.log.dropped |= set(before) - set(new.shown())
            self.note.contents = [new if c is content else c for c in self.note.contents]
        return new

    def create(self, clock, texts):
        s = self.stamp(clock)
        items = {f"i{n}": {"text": (s, t), "checked": (s, False), "pos": (s, n * 1000)} for n, t in enumerate(texts[1:])}
        parts = {"title": (s, texts[0]), "body": (s, (True, ""))}
        self.note = Note({"locked": (s, False), "pinned": (s, False)}, [Content(parts, items, {}, {self.name: s[0]})], {})

    def set_locked(self, clock, locked):
        c = self.readable()
        self.write(clock, c, meta={"locked": locked}).sealed = locked

    def delete(self):
        for c in self.note.contents:
            self.log.dropped |= set(c.shown())
        self.note.deleted = self.note.everything()

    def undo_delete(self, clock, texts):
        """Puts the note back with every part newly stamped, over whatever is left of it."""
        s = self.stamp(clock)
        old = self.note.contents[0] if self.note.contents else Content({}, {}, {}, {})
        self.note.meta.update({"locked": (s, False), "pinned": (s, False)})
        parts = {"title": (s, texts[0]), "body": (s, (False, texts[1]))}
        seen = {**self.note.everything(), self.name: s[0]}
        self.note.contents = [Content(parts, old.all_items, {i: seen for i in old.all_items}, seen)]
        for k in parts:
            self.log.wrote(("part", k), s)

    # ---- Syncing ----

    def settle(self):
        """Joins the versions this device can read."""
        kept, locked = [], self.note.meta.get("locked", (None, False))[1]
        # Of two equal entries, the one that's locked or readable like the note comes first and stays.
        for c in sorted(self.note.contents, key=lambda c: c.sealed != locked):
            for n, k in enumerate(kept):
                if within(c.seen, k.seen) and not within(k.seen, c.seen):
                    break
                if within(k.seen, c.seen):
                    kept[n] = k if within(c.seen, k.seen) else c
                    break
                if self.vault_open or not (c.sealed or k.sealed):
                    kept[n] = self.join_and_save(k, c)
                    break
            else:
                kept.append(c)
        again = len(kept) < len(self.note.contents) and len(kept) > 1
        self.note.contents = kept
        if again:
            self.settle()
        elif self.vault_open and kept and kept[0].sealed != locked:
            c = kept[0]
            self.note.contents = [Content(c.parts, c.all_items, c.removed, c.seen, locked)]

    def join_and_save(self, a, b):
        merged = join_content(a, b)
        for side, other in ((a, b), (b, a)):
            if any(t not in merged.shown() and not covers(other.seen, s) for t, s in side.shown().items()):
                self.history |= set(side.shown())
        return merged

    def merge(self, other):
        if self.note is None:
            self.note = Note({}, [], {})
        mine, theirs = self.note, other
        deleted = join_seen(mine.deleted, theirs.deleted)
        self.note = Note(newest(mine.meta, theirs.meta), mine.contents + theirs.contents, deleted)
        self.settle()

    def forget_removals(self, copies):
        """Clears what's been removed once every device's file includes the removal and every change to it."""
        if self.note.gone:
            if self.note.contents and all(n and n.gone and within(self.note.changes(), n.deleted) for n in copies):
                self.log.forgotten += 1
                self.note = Note({}, [], self.note.deleted)
            return
        if len(self.note.contents) != 1 or any(not n or len(n.contents) != 1 for n in copies):
            return
        c = self.note.contents[0]
        done = [i for i, seen in c.removed.items() if i not in c.items and all(
            within(seen, n.contents[0].seen) and all(covers(n.contents[0].seen, s) for s, _ in c.all_items[i].values()) for n in copies)]
        if done:
            self.log.forgotten += len(done)
            self.note.contents = [Content(c.parts, {i: x for i, x in c.all_items.items() if i not in done},
                                          {i: s for i, s in c.removed.items() if i not in done}, c.seen, c.sealed)]


class Log:
    def __init__(self):
        self.texts, self.dropped, self.writes, self.forgotten = [], set(), {}, 0

    def text(self):
        self.texts.append(f"t{len(self.texts)}")
        return self.texts[-1]

    def wrote(self, part, stamp):
        self.writes.setdefault(part, []).append(stamp)


def act(r, d, clock, log):
    """One random thing a person might do."""
    what = r.choice("title body add add retext retext tick tick tick move remove remove clear convert pin label label "
                    "lock lock vault vault delete undo".split())
    if what == "vault":
        d.vault_open = not d.vault_open
        return
    if d.note.gone:
        if what == "undo" and len(d.note.contents) < 2:
            d.undo_delete(clock, [log.text(), log.text()])
        return
    if what in ("pin", "label"):
        d.write(clock, None, meta={"pinned" if what == "pin" else "label" + r.choice("xyz"): r.random() < 0.5})
        return
    c = d.readable()
    if not c:
        return
    is_list, some = c.parts["body"][1][0], sorted(c.items)
    if what == "title":
        d.write(clock, c, parts={"title": log.text()})
    elif what == "body" and not is_list:
        d.write(clock, c, parts={"body": (False, log.text())})
    elif what == "convert":
        if is_list:
            d.write(clock, c, parts={"body": (False, log.text())}, remove=some)
        else:
            new = {f"{d.name}{len(log.texts)}": {"text": log.text(), "checked": False, "pos": n} for n in range(2)}
            d.write(clock, c, parts={"body": (True, "")}, items=new, remove=some)
    elif what == "add" and is_list:
        d.write(clock, c, items={f"{d.name}{len(log.texts)}": {"text": log.text(), "checked": False, "pos": r.randint(0, 5000)}})
    elif what in ("retext", "tick", "move", "remove") and is_list and some:
        i = r.choice(some)
        if what == "remove":
            d.write(clock, c, remove=[i])
        else:
            change = {"retext": {"text": log.text()} if what == "retext" else None,
                      "tick": {"checked": not c.items[i]["checked"][1]}, "move": {"pos": r.randint(0, 5000)}}[what]
            d.write(clock, c, items={i: change})
    elif what == "clear" and is_list:
        d.write(clock, c, remove=[i for i in some if c.items[i]["checked"][1]])
    elif what == "lock" and len(d.note.contents) == 1:
        d.set_locked(clock, not d.note.meta["locked"][1])
    elif what == "delete" and len(d.note.contents) == 1 and r.random() < 0.4:
        d.delete()


def snapshot(note):
    return Note(dict(note.meta), list(note.contents), dict(note.deleted)) if note else None


def run(seed, log):
    r = random.Random(seed)
    devices = [Device(n, r.choice([0, 0, 0, -500, 500, 10**6]), log) for n in "abcd"[: r.choice([2, 2, 3, 4])]]
    clock, files = 10**9, {}
    devices[0].create(clock, [log.text() for _ in range(4)])
    for _ in range(r.randint(3, 60)):
        clock += r.randint(0, 20)
        d, what = r.choice(devices), r.random()
        if what < 0.55:
            if d.note:
                act(r, d, clock, log)
        elif what < 0.8:  # some of the others' files reach this device
            files.update({(o.name, d.name): snapshot(o.note) for o in devices if o is not d and r.random() < 0.6})
        else:
            others = [files.get((o.name, d.name)) for o in devices if o is not d]
            for n in r.sample(others, len(others)):
                if n:
                    d.merge(n)
            if d.note:
                d.forget_removals(others)

    for d in devices:
        d.vault_open = True
    for _ in range(30):  # everyone online, with locked notes opened
        before = [look(d) for d in devices]
        for d in r.sample(devices, len(devices)):
            for o in r.sample(devices, len(devices)):
                if o is not d and o.note:
                    d.merge(o.note)
        if before == [look(d) for d in devices]:
            break
    else:
        return "never settles"

    end = devices[0].note
    if any(look(d) != look(devices[0]) for d in devices):
        return "devices disagree"
    saved = set().union(*(d.history for d in devices))
    shown = set() if end.gone else set(end.contents[0].shown())
    lost = set(log.texts) - log.dropped - shown
    if lost - saved:
        return "text lost"
    if lost and end.gone:
        return "conflict text deleted with its note"  # a known limit
    if not end.gone:
        c = end.contents[0]
        for part, stamps in log.writes.items():
            now = {"meta": lambda k: end.meta.get(k), "part": lambda k: c.parts.get(k),
                   "item": lambda i, k: c.items.get(i, {}).get(k)}[part[0]](*part[1:])
            gone = join_seen(end.deleted, c.removed.get(part[1], {}))
            if now and any(s > now[0] and not covers(gone, s) for s in stamps):
                return "newest change didn't win"
    return None


def in_trash(note):
    """An edit made without knowing the note was in the trash takes it back out."""
    seen = note.meta.get("trash", (None, None))[1]
    return seen is not None and all(within(c.seen, seen) for c in note.contents)


def look(d):
    if not d.note or d.note.gone:
        return "deleted" if d.note else None
    meta = {k: v for k, (_, v) in d.note.meta.items()}
    return meta, [(c.view(), c.sealed) for c in d.note.contents]


def examples():
    """The everyday cases, checked exactly."""
    def pair():
        log = Log()
        a, b = Device("a", 0, log), Device("b", 0, log)
        a.create(1000, ["Shopping", "Milk", "Eggs", "Bread"])
        b.merge(snapshot(a.note))
        return a, b

    def sync(a, b):
        x, y = snapshot(a.note), snapshot(b.note)
        a.merge(y), b.merge(x)
        assert look(a) == look(b), (look(a), look(b))
        return a.note.contents[0]

    a, b = pair()  # ticking different items
    a.write(2000, a.readable(), items={"i0": {"checked": True}})
    b.write(2001, b.readable(), items={"i1": {"checked": True}})
    assert [i[2] for i in sync(a, b).view()[2]] == [True, True, False] and not a.history | b.history

    a, b = pair()  # pinning and labelling, later than an edit elsewhere
    b.write(2000, b.readable(), parts={"title": "Shopping for Friday"})
    a.write(3000, None, meta={"pinned": True, "labelx": True})
    assert sync(a, b).parts["title"][1] == "Shopping for Friday" and not a.history | b.history
    assert b.note.meta["pinned"][1] and b.note.meta["labelx"][1]

    a, b = pair()  # both change the same title: one shows, the other is saved
    a.write(2000, a.readable(), parts={"title": "Groceries"})
    b.write(2001, b.readable(), parts={"title": "Food"})
    assert sync(a, b).parts["title"][1] == "Food" and "Groceries" in a.history and "Groceries" in b.history

    a, b = pair()  # an item removed on one device and reworded on the other stays, and can be ticked
    a.write(2000, a.readable(), remove=["i0"])
    b.write(2001, b.readable(), items={"i0": {"text": "Oat milk"}})
    sync(a, b)
    a.write(3000, a.readable(), items={"i0": {"checked": True}})
    assert ("i0", "Oat milk", True) in sync(a, b).view()[2]

    a, b = pair()  # moved to the trash on one device
    b.write(1500, None, meta={"pinned": True})
    a.write(2000, None, meta={"trash": dict(a.note.contents[0].seen)})
    sync(a, b)
    assert in_trash(a.note) and in_trash(b.note)
    a, b = pair()  # the same, while the other device edits the text
    a.write(2000, None, meta={"trash": dict(a.note.contents[0].seen)})
    b.write(1900, b.readable(), items={"i0": {"text": "Oat milk"}})
    sync(a, b)
    assert not in_trash(a.note) and not in_trash(b.note)

    a, b = pair()  # deleting for good against an edit the deletion didn't know about, then without one
    a.delete()
    b.write(2000, b.readable(), items={"i0": {"text": "Oat milk"}})
    assert "Oat milk" in sync(a, b).shown()
    a.delete()
    b.merge(snapshot(a.note))
    assert look(a) == look(b) == "deleted" and a.note.contents
    a.forget_removals([snapshot(b.note)])
    assert not a.note.contents

    a, b = pair()  # locking on one device while the other edits, with locked notes closed there
    a.set_locked(2000, True)
    b.write(2001, b.readable(), items={"i0": {"text": "Oat milk"}})
    b.vault_open = False
    b.merge(snapshot(a.note))
    assert b.readable() is None and len(b.note.contents) == 2
    b.vault_open = True
    assert "Oat milk" in b.readable().shown() and len(b.note.contents) == 1 and b.note.contents[0].sealed
    print("examples: ok")


if __name__ == "__main__":
    runs = int(sys.argv[1]) if len(sys.argv) > 1 else 20_000
    first = int(sys.argv[2]) if len(sys.argv) > 2 else 0
    examples()
    found, forgotten = {}, 0
    for seed in range(first, first + runs):
        log = Log()
        problem = run(seed, log)
        forgotten += log.forgotten
        if problem:
            found.setdefault(problem, []).append(seed)
    print(f"{runs} runs, {forgotten} removals cleared:", {p: (len(s), s[:3]) for p, s in found.items()} or "no problems")
    sys.exit(1 if set(found) - {"conflict text deleted with its note"} else 0)
