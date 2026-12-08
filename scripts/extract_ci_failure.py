#!/usr/bin/env python3
"""Extract actionable failure lines from a Gradle log and emit GitHub
annotations (::error::) plus a step-summary section.

Usage: extract_ci_failure.py <log-file>

Never exits non-zero: it is only run on failure paths and must not mask
the original Gradle exit code.
"""
import sys
from pathlib import Path


def emitLintReports(emit) -> None:
    """Parse app/build/**/lint-results*.xml and emit Error-severity issues."""
    import glob
    import xml.etree.ElementTree as ET

    for path in glob.glob("app/build/**/lint-results*.xml", recursive=True):
        try:
            tree = ET.parse(path)
        except Exception:
            continue
        for issue in tree.getroot().iter("issue"):
            if issue.get("severity") not in ("Error", "Fatal"):
                continue
            msg = (issue.get("message") or "").replace("\n", " ")
            iid = issue.get("id") or "Lint"
            loc = issue.find("location")
            loc_txt = ""
            if loc is not None:
                f = loc.get("file") or ""
                line = loc.get("line") or ""
                loc_txt = f"{f}:{line}: " if f else ""
            emit(f"{loc_txt}{iid}: {msg}")


def main() -> None:
    if len(sys.argv) < 2:
        print("::error::Gradle failed (no log file given)")
        return
    path = Path(sys.argv[1])
    if not path.exists():
        print(f"::error::Gradle failed (log {path.name} missing)")
        return

    try:
        out = path.read_text(encoding="utf-8", errors="replace")
    except Exception as exc:  # noqa: BLE001 - reporting path
        print(f"::error::Gradle failed (could not read log: {exc})")
        return

    def emit(text: str) -> None:
        # Annotations must not contain newlines; escape them and '%' for
        # the annotation command protocol.
        print("::error::" + text.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A"))

    lines = out.splitlines()
    # Whole log as ONE annotation first — survives even if later, more
    # granular annotations are capped or deduplicated away.
    dump = out if len(out) <= 24000 else out[:12000] + "\n...[cut]...\n" + out[-12000:]
    emit(f"=== FULL LOG ({path.name}, {len(lines)} lines, {path.stat().st_size} bytes) ===\n" + dump)
    emit(f"{path.name}: {len(lines)} lines, {path.stat().st_size} bytes")

    # Android lint details live in the XML report, not the console (the
    # console only prints the FIRST error). Emit them immediately after the
    # full log — GitHub stores only the first ~10 annotations, so entries
    # appended at the end would be dropped.
    emitLintReports(emit)

    # Head of the log (progress banner + any early configuration errors).
    for ln in [x for x in lines if x.strip()][:30]:
        emit("HEAD| " + ln.strip()[:500])

    # Anything diagnostic anywhere in the log.
    import re as _re_anywhere
    diag = [
        x for x in lines
        if _re_anywhere.search(
            r"^e: |^w: .*error|Exception|What went wrong|Caused by|FAILURE|Kotlin compile|OutOfMemory|error:",
            x,
        )
    ]
    for ln in diag[:50]:
        emit("DIAG| " + ln.strip()[:500])

    # 1. Kotlin compile errors (e: lines)
    errors = [ln for ln in out.splitlines() if ln.startswith("e: ")]
    for ln in errors[:40]:
        emit(ln)
    if len(errors) > 40:
        emit(f"... and {len(errors) - 40} more compile errors")

    # 2. Failed unit tests (Gradle prints "Class > test FAILED" followed by
    # indented exception/stack lines) - capture name plus detail.
    raw_lines = out.splitlines()
    failed_blocks = []
    i = 0
    while i < len(raw_lines):
        ln = raw_lines[i]
        if ln.rstrip().endswith(" FAILED") and ">" in ln:
            block = [ln.strip()]
            j = i + 1
            while j < len(raw_lines) and (
                raw_lines[j].startswith((" ", "\t")) or not raw_lines[j].strip()
            ):
                if raw_lines[j].strip():
                    block.append(raw_lines[j].strip())
                if len(block) > 14:
                    break
                j += 1
            failed_blocks.append("\n".join(block))
            i = j
        else:
            i += 1
    for block in failed_blocks[:20]:
        emit(block)
    failed_tests = [b.splitlines()[0] for b in failed_blocks]

    # 3. "What went wrong" section
    lines = out.splitlines()
    for i, ln in enumerate(lines):
        if "What went wrong:" in ln:
            for extra in lines[i + 1 : i + 12]:
                if extra.strip():
                    emit(extra.strip())
            break

    # 4. Tail of the log (always — catches "What went wrong" variants and
    #    lint summaries that do not match the patterns above).
    # Raw tail: always show it so unusual failures (compiler crashes,
    # OOM, configuration errors) are diagnosable even without e: lines.
    tail = [ln for ln in lines if ln.strip()][-40:]
    for ln in tail:
        emit(ln.strip()[:500])

if __name__ == "__main__":
    try:
        main()
    except Exception as exc:  # noqa: BLE001 - never fail the failure path
        print(f"::error::Gradle failed (extractor crashed: {exc})")
    sys.exit(0)
