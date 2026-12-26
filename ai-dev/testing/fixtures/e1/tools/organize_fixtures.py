#!/usr/bin/env python3
"""Organize raw captured exchanges into the fixture convention (plan 2670 Phase B).

Per e1/<agent>/<case>/:
  - request.json  : wire request body of the main chat-completions exchange
                    (first POST /v1/chat/completions; non-stream when the agent
                    produced one, otherwise the streamed request — README says which)
  - stream.sse    : raw SSE response body of that exchange (when streamed)
  - response.json : non-stream response body of that exchange (when non-stream)
  - raw exchanges (NNN-*.json / NNN-*.bin) stay in place as the full session record
Fails loud when a case has no chat-completions exchange.
"""
import json
import pathlib
import shutil
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]


def organize_case(case: pathlib.Path) -> str:
    metas = sorted(case.glob("[0-9]*-meta.json"))
    chosen = None
    for m in metas:
        meta = json.loads(m.read_text())
        if "chat/completions" in meta.get("path", ""):
            if meta.get("stream_requested"):
                chosen = meta  # prefer the streamed main exchange
                break
            if chosen is None:
                chosen = meta
    if chosen is None:
        raise SystemExit(f"FAIL: no chat/completions exchange in {case}")
    seq = chosen["seq"]
    (case / "request.json").write_bytes((case / f"{seq}-request.json").read_bytes())
    note = f"request.json <- {seq} (stream={chosen.get('stream_requested')})"
    if chosen.get("stream_requested"):
        shutil.copyfile(case / f"{seq}-response.bin", case / "stream.sse")
        note += "; stream.sse <- raw SSE response"
    else:
        shutil.copyfile(case / f"{seq}-response.bin", case / "response.json")
        note += "; response.json <- non-stream response"
    return note


def main():
    notes = []
    for agent_dir in sorted(p for p in ROOT.iterdir() if p.is_dir() and p.name not in ("tools", "_captures")):
        for case in sorted(agent_dir.iterdir()):
            if not case.is_dir():
                continue
            notes.append(f"{agent_dir.name}/{case.name}: {organize_case(case)}")
    print("\n".join(notes))


if __name__ == "__main__":
    sys.exit(main())
