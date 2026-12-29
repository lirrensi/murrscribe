#!/usr/bin/env python3
"""Generates ../catalog.json (the Git-hosted remote model index the app
fetches in Setup) from core/DefaultCatalog.kt — the bundled fallback.

Run after editing DefaultCatalog.kt:  python scripts/gen_catalog_index.py
Then commit catalog.json and push; phones pick it up on next Setup open
(see app .../setup/RemoteCatalog.kt and docs/CATALOG_INDEX.md).
"""
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "core/src/main/kotlin/com/murrscribe/core/DefaultCatalog.kt"
OUT = ROOT / "catalog.json"

text = SRC.read_text(encoding="utf-8")


def const_str(name):
    m = re.search(rf'const val {name} =\s*"((?:[^"\\]|\\.)*)"', text)
    return m.group(1) if m else None


def const_pair(name):  # private val TOK_EN = 835_554L to "sha"
    m = re.search(rf'val {name} = ([\d_]+)L to\s*\n?\s*"([0-9a-f]{{64}})"', text)
    if not m:
        m = re.search(rf'val {name} = ([\d_]+)L to "([0-9a-f]{{64}})"', text)
    return int(m.group(1).replace("_", "")), m.group(2)


SECTIONS = {n: const_str(n) for n in re.findall(r"const val (SECTION_\w+) =", text)}
TOKENS = {"TOK_EN": const_pair("TOK_EN"), "TOK_MULTI": const_pair("TOK_MULTI")}
WHISPER_MULTI = re.findall(
    r'"([a-z]+)"',
    re.search(r"WHISPER_MULTI = listOf\(([^)]*)\)", text).group(1),
)
TINY_BASE = const_str("TINY_BASE")
SILERO_GZ = const_str("SILERO_GZ")
SILERO_SHA = const_str("SILERO_GZ_SHA")
HF = const_str("HF")


def balance(s, start):
    """start at '(' index; return index just past matching ')' (string-aware)."""
    depth = 0
    i = start
    while i < len(s):
        c = s[i]
        if c == '"':
            i += 1
            while i < len(s) and s[i] != '"':
                if s[i] == "\\":
                    i += 1
                i += 1
        elif c == "(":
            depth += 1
        elif c == ")":
            depth -= 1
            if depth == 0:
                return i + 1
        i += 1
    raise ValueError("unbalanced parens")


def unescape(s):
    return s.replace('\\"', '"').replace("\\\\", "\\")


def arg_str(block, name):
    m = re.search(rf'\b{name} = "((?:[^"\\]|\\.)*)"', block)
    return unescape(m.group(1)) if m else None


def arg_int(block, name):
    m = re.search(rf"\b{name} = ([\d_]+)", block)
    return int(m.group(1).replace("_", "")) if m else None


def arg_list(block, name):
    m = re.search(rf"\b{name} = ", block)
    if not m:
        return None
    rest = block[m.end():]
    if rest.startswith("WHISPER_MULTI"):
        return list(WHISPER_MULTI)
    end = balance(rest, rest.index("("))
    return re.findall(r'"((?:[^"\\]|\\.)*)"', rest[:end])


def hf_file(repo, name, size, sha, gunzip=False):
    return {
        "name": name,
        "sizeBytes": size,
        "sha256": sha,
        "url": f"{HF}/{repo}/resolve/main/{name}",
        "gunzip": gunzip,
    }


# --- split the packs list into top-level pack calls ---
packs_start = text.index("val packs: List<ModelDescriptor> = listOf(")
seg_start = text.index("listOf(", packs_start) + len("listOf(")
seg_end = balance(text, text.index("listOf(", packs_start)) - 1
seg = text[seg_start:seg_end]

blocks = []
i = 0
while True:
    m = re.search(r"\b(tinyPack|whisperPack|sherpaPack)\(", seg[i:])
    if not m:
        break
    start = i + m.start()
    open_paren = seg.index("(", start)
    end = balance(seg, open_paren)
    blocks.append((m.group(1), seg[start:end]))
    i = end

packs = []
for kind, block in blocks:
    pid = arg_str(block, "id")
    common = {
        "id": pid,
        "displayName": arg_str(block, "displayName"),
        "languages": arg_list(block, "languages"),
    }
    if kind == "tinyPack":
        pack_file = arg_str(block, "packFile")
        files = [
            {"name": pack_file, "sizeBytes": arg_int(block, "packSize"),
             "sha256": arg_str(block, "packSha"),
             "url": f"{TINY_BASE}/{pack_file}", "gunzip": True},
            {"name": SILERO_GZ, "sizeBytes": 1_936_861, "sha256": SILERO_SHA,
             "url": f"{TINY_BASE}/{SILERO_GZ}", "gunzip": True},
        ]
        packs.append({**common, "engineId": "tinyasr", "family": "tinyasr-pack",
                      "section": SECTIONS["SECTION_TELEGRAM"], "minRamMb": 1024,
                      "license": "tinyasr engine GPL-3.0; pack per Telegram terms",
                      "files": files})
    elif kind == "whisperPack":
        repo, prefix = arg_str(block, "repo"), arg_str(block, "prefix")
        tok_name = re.search(r"tokSize = (TOK_\w+)\.first", block).group(1)
        tok_size, tok_sha = TOKENS[tok_name]
        files = [
            hf_file(repo, f"{prefix}-encoder.int8.onnx",
                    arg_int(block, "encSize"), arg_str(block, "encSha")),
            hf_file(repo, f"{prefix}-decoder.int8.onnx",
                    arg_int(block, "decSize"), arg_str(block, "decSha")),
            hf_file(repo, f"{prefix}-tokens.txt", tok_size, tok_sha),
        ]
        packs.append({**common, "engineId": "sherpa-onnx", "family": "whisper",
                      "section": SECTIONS["SECTION_WHISPER"],
                      "minRamMb": arg_int(block, "minRamMb"),
                      "license": "Whisper (MIT model)", "files": files})
    else:  # sherpaPack
        repo = arg_str(block, "repo")
        sec_const = re.search(r"section = (SECTION_\w+)", block).group(1)
        files = [
            hf_file(repo, name, int(size.replace("_", "")), sha)
            for name, size, sha in re.findall(
                r'Triple\("([^"]+)",\s*([\d_]+)L,\s*"([0-9a-f]{64})"', block)
        ]
        packs.append({**common, "engineId": "sherpa-onnx",
                      "family": arg_str(block, "family"),
                      "section": SECTIONS[sec_const],
                      "minRamMb": arg_int(block, "minRamMb"),
                      "license": arg_str(block, "license"), "files": files,
                      **({"streaming": True} if "streaming = true" in block else {})})

for p in packs:
    assert p["id"] and p["displayName"] and p["languages"] and p["files"], p["id"]
    for f in p["files"]:
        assert f["sizeBytes"] > 0 and re.fullmatch(r"[0-9a-f]{64}", f["sha256"]), f
        assert f["url"].startswith("https://"), f

doc = {
    "indexVersion": 1,
    "generatedFrom": "core/src/main/kotlin/com/murrscribe/core/DefaultCatalog.kt",
    "generator": "scripts/gen_catalog_index.py",
    "packs": packs,
}
OUT.write_text(json.dumps(doc, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
print(f"wrote {OUT} — {len(packs)} packs, "
      f"{sum(len(p['files']) for p in packs)} files")
sections = {}
for p in packs:
    sections[p["section"]] = sections.get(p["section"], 0) + 1
for s, n in sections.items():
    print(f"  {s}: {n}")
