#!/usr/bin/env python3
"""Offline per-key touch offset + autocorrect-revert analysis for a NanoVoice training export.

Usage: python3 tools/analyze_touch_offsets.py ~/.local/share/nanovoice-training/export.zip

Reads only typing_events.jsonl from the export (no data is written back). Prints:
  1. Recovered key geometry (key centers and key size in normalized keyboard coordinates).
  2. Typed->intended substitution counts mined from autocorrections and X<BS>Y self-corrections.
  3. Per-key intended-touch centroid offsets in key units (dx: + right, dy: + down), with
     n >= MIN_N and a conservative clamp, as a Kotlin map ready to paste into
     AdaptiveTouchCalibrator.SEED_OFFSETS.
  4. Tokens the user reverted autocorrect on (candidates for the slang allowlist; review for PII).
"""
import collections
import json
import re
import statistics as st
import sys
import zipfile

MIN_N = 20
SHRINK = 0.6          # only apply 60% of the measured shift (conservative)
CLAMP = 0.30          # never seed more than 0.30 key widths/heights
ROWS = ["qwertyuiop", "asdfghjkl", "zxcvbnm"]
LETTERS = set("".join(ROWS))


def qwerty_distance(a, b):
    """Distance in key widths on the canonical grid used by QwertyGeometry.kt."""
    def coord(c):
        for r, row in enumerate(ROWS):
            if c in row:
                return row.index(c) + (0.5, 1.0, 2.0)[r], r * 1.25
        return None
    pa, pb = coord(a), coord(b)
    if pa is None or pb is None:
        return 99.0
    return ((pa[0] - pb[0]) ** 2 + (pa[1] - pb[1]) ** 2) ** 0.5


def load(path):
    with zipfile.ZipFile(path) as z:
        with z.open("typing_events.jsonl") as f:
            return [json.loads(line) for line in f if line.strip()]


def fit_axis(taps, pos_key, off_key):
    """Least-squares fit pos = center + size * offset (offset is relative to the landed key)."""
    xs = [t[off_key] for t in taps]
    ys = [t[pos_key] for t in taps]
    mx, my = st.mean(xs), st.mean(ys)
    sxx = sum((x - mx) ** 2 for x in xs)
    size = sum((x - mx) * (y - my) for x, y in zip(xs, ys)) / sxx
    return my - size * mx, size


def letter_taps(r):
    return [t for t in r["tap_points"] if len(t["ch"]) == 1 and t["ch"].lower() in LETTERS]


def main(path):
    rows = load(path)
    by_key = collections.defaultdict(list)
    for r in rows:
        for t in letter_taps(r):
            by_key[t["ch"].lower()].append(t)

    centers, kw, kh = {}, [], []
    for c in LETTERS:
        if len(by_key[c]) < 5:
            continue
        cx, w = fit_axis(by_key[c], "nx", "dx")
        cy, h = fit_axis(by_key[c], "ny", "dy")
        centers[c] = (cx, cy)
        kw.append(w)
        kh.append(h)
    key_w, key_h = st.median(kw), st.median(kh)
    print(f"key size (normalized): w={key_w:.4f} h={key_h:.4f}")

    # (tap, intended_char) samples
    samples = []
    confusions = collections.Counter()
    for r in rows:
        taps = letter_taps(r)
        trace = r["keystroke_trace"]
        raw = r["raw_typed"].lower()
        final = r["final_word"].lower()
        et = r["event_type"]
        if not taps:
            continue
        if "<BS" not in trace and raw == final and len(taps) == len(raw) and et in (
            "clean_word", "autocorrect_reverted"
        ):
            samples += [(t, t["ch"].lower()) for t in taps]
            continue
        if et == "autocorrect_accepted" and "<BS" not in trace and len(raw) == len(final) == len(taps):
            diffs = [i for i in range(len(raw)) if raw[i] != final[i]]
            if len(diffs) == 1 and final[diffs[0]] in LETTERS:
                i = diffs[0]
                confusions[(raw[i], final[i])] += 1
                samples.append((taps[i], final[i]))
            continue
        if et == "typo_self_corrected":
            # tap sequence aligned with the trace: "X<BS>Y" means tap X was meant to be Y
            toks = re.findall(r"<[A-Z_]+>|.", trace)
            ti = 0
            prev_tap = None
            for k, tok in enumerate(toks):
                if tok.startswith("<"):
                    single_bs = (
                        tok == "<BS>"
                        and prev_tap is not None
                        and (k == 0 or toks[k - 1] != "<BS>")
                        and k + 1 < len(toks)
                        and not toks[k + 1].startswith("<")
                        and (k + 2 >= len(toks) or not toks[k + 2].startswith("<BS"))
                    )
                    if single_bs:
                        nxt = toks[k + 1].lower()
                        typed = prev_tap["ch"].lower()
                        if nxt in LETTERS and nxt != typed:
                            confusions[(typed, nxt)] += 1
                            samples.append((prev_tap, nxt))
                    prev_tap = None
                    continue
                if ti < len(taps) and taps[ti]["ch"] == tok:
                    prev_tap = taps[ti]
                    ti += 1
                else:
                    prev_tap = None

    print("\nTop typed->intended substitutions:")
    for (a, b), n in confusions.most_common(25):
        print(f"  {a} -> {b}: {n}")
    seed_conf = [
        f'"{a}{b}" to {n}' for (a, b), n in confusions.most_common()
        if n >= 3 and qwerty_distance(a, b) <= 1.55
    ]
    print("\nKotlin SEED_CONFUSIONS (adjacent keys, n >= 3):")
    print("        " + ", ".join(seed_conf))

    print(f"\nPer-key intended-touch offsets (key units, n >= {MIN_N}, x{SHRINK} shrink, clamp ±{CLAMP}):")
    per = collections.defaultdict(list)
    for t, c in samples:
        if c not in centers:
            continue
        ox = (t["nx"] - centers[c][0]) / key_w
        oy = (t["ny"] - centers[c][1]) / key_h
        if abs(ox) <= 1.5 and abs(oy) <= 1.5:
            per[c].append((ox, oy))
    seed = {}
    for row in ROWS:
        for c in row:
            pts = per.get(c, [])
            if not pts:
                continue
            mx = st.mean(p[0] for p in pts)
            my = st.mean(p[1] for p in pts)
            applied = ""
            if len(pts) >= MIN_N:
                sx = max(-CLAMP, min(CLAMP, mx * SHRINK))
                sy = max(-CLAMP, min(CLAMP, my * SHRINK))
                seed[c] = (round(sx, 3), round(sy, 3), len(pts))
                applied = f"-> seed ({sx:+.3f}, {sy:+.3f})"
            print(f"  {c}: n={len(pts):5d} mean=({mx:+.3f}, {my:+.3f}) {applied}")

    print("\nKotlin seed:")
    for c, (sx, sy, n) in seed.items():
        print(f"        '{c}' to KeyOffset({sx}f, {sy}f), // n={n}")

    reverts = collections.Counter(
        r["raw_typed"] + " -> " + r["committed_word"] for r in rows if r["autocorrect_reverted"]
    )
    print(f"\nAutocorrect reverts ({sum(reverts.values())}):")
    for k, n in reverts.most_common():
        print(f"  {n:3d}  {k}")


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "export.zip")
