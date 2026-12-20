#!/usr/bin/env python3
"""Extract actionable failure lines from a Gradle log and emit GitHub
annotations (::error::) plus a step-summary section.

Usage: extract_ci_failure.py <log-file>

Never exits non-zero: it is only run on failure paths and must not mask
the original Gradle exit code.

Annotation budget: GitHub stores only the first ~12 annotations per step,
so the most actionable payloads (failed tests, compile errors, lint
errors) are emitted FIRST, each compactly joined into a single
annotation; the full log dump comes last and may be dropped.
"""
import sys
from pathlib import Path

MAX_ANN = 3500  # leave headroom under GitHub's ~4KB annotation cap


def join_limited(items, sep="\n", limit=MAX_ANN):
    """Join lines into one annotation body, truncating middle if needed."""
    out = []
    total = 0
    for it in items:
        if total + len(it) + len(sep) > limit:
            out.append(f"...[{len(items) - len(out)} more omitted]...")
            break
        out.append(it)
        total += len(it) + len(sep)
    return sep.join(out)


def emitLintReports(emit) -> int:
    """Parse app/build/**/lint-results*.xml and emit Error-severity issues.

    Returns the number of issues emitted.
    """
    import glob
    import xml.etree.ElementTree as ET

    count = 0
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
            count += 1
    return count


def failed_test_blocks(lines):
    """Gradle prints 'Class > test FAILED' followed by indented detail."""
    blocks = []
    i = 0
    while i < len(lines):
        ln = lines[i]
        if ln.rstrip().endswith(" FAILED") and ">" in ln:
            block = [ln.strip()]
            j = i + 1
            while j < len(lines) and (
                lines[j].startswith((" ", "\t")) or not lines[j].strip()
            ):
                if lines[j].strip():
                    block.append(lines[j].strip())
                if len(block) > 14:
                    break
                j += 1
            blocks.append("\n".join(block))
            i = j
        else:
            i += 1
    return blocks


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

    # ------------------------------------------------------------------ #
    # Order matters: only the first ~12 annotations are stored. Emit the
    # most actionable, compact payloads first.
    # ------------------------------------------------------------------ #

    # 1. Failed unit tests (name + exception detail) — highest value.
    failed_blocks = failed_test_blocks(lines)
    if failed_blocks:
        emit("FAILED TESTS:\n" + join_limited(failed_blocks, sep="\n\n"))

    # 2. Kotlin compile errors (e: lines), merged into one annotation.
    errors = [ln for ln in lines if ln.startswith("e: ")]
    if errors:
        emit("KOTLIN COMPILE ERRORS:\n" + join_limited(errors))

    # 3. Android lint errors live in the XML report, not the console.
    emitLintReports(emit)

    # 4. "What went wrong" section (Gradle's own summary).
    for i, ln in enumerate(lines):
        if "What went wrong:" in ln:
            extras = [x.strip() for x in lines[i + 1 : i + 12] if x.strip()]
            if extras:
                emit("WHAT WENT WRONG:\n" + join_limited(extras))
            break

    # 5. Diagnostic lines anywhere in the log (exceptions, causes, OOM…).
    import re as _re_anywhere
    diag = [
        x.strip()[:400]
        for x in lines
        if _re_anywhere.search(
            r"^e: |Exception|What went wrong|Caused by|FAILURE|OutOfMemory|error:",
            x,
        )
    ]
    if diag:
        emit("DIAGNOSTICS:\n" + join_limited(diag[:40]))

    # 6. Whole log as one annotation LAST — most likely to be dropped by
    #    the annotation cap, but present when budget allows.
    dump = out if len(out) <= 24000 else out[:12000] + "\n...[cut]...\n" + out[-12000:]
    emit(f"=== FULL LOG ({path.name}, {len(lines)} lines, {path.stat().st_size} bytes) ===\n" + dump)

    # 7. Head of the log (progress banner + any early configuration errors)
    #    and raw tail (compiler crashes, OOM, odd failures) as fallbacks.
    head = [x for x in lines if x.strip()][:12]
    if head:
        emit("HEAD| " + " | ".join(x.strip()[:200] for x in head))
    tail = [x for x in lines if x.strip()][-30:]
    if tail:
        emit("TAIL| " + " | ".join(x.strip()[:200] for x in tail))


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:  # noqa: BLE001 - never fail the failure path
        print(f"::error::Gradle failed (extractor crashed: {exc})")
    sys.exit(0)
