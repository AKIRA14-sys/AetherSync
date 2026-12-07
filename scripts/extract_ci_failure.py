#!/usr/bin/env python3
"""Extract actionable failure lines from a Gradle log and emit GitHub
annotations (::error::) plus a step-summary section.

Usage: extract_ci_failure.py <log-file>

Never exits non-zero: it is only run on failure paths and must not mask
the original Gradle exit code.
"""
import sys
from pathlib import Path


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

    emit(f"Gradle failed — full tail of {path.name} follows the errors below")

    # 1. Kotlin compile errors (e: lines)
    errors = [ln for ln in out.splitlines() if ln.startswith("e: ")]
    for ln in errors[:40]:
        emit(ln)
    if len(errors) > 40:
        emit(f"... and {len(errors) - 40} more compile errors")

    # 2. Failed unit tests (Gradle prints "Class > test FAILED")
    failed_tests = [
        ln.strip()
        for ln in out.splitlines()
        if " FAILED" in ln and (">" in ln or "failed" in ln.lower())
    ]
    for ln in failed_tests[:30]:
        emit(ln)

    # 3. "What went wrong" section
    lines = out.splitlines()
    for i, ln in enumerate(lines):
        if "What went wrong:" in ln:
            for extra in lines[i + 1 : i + 12]:
                if extra.strip():
                    emit(extra.strip())
            break

    # 4. Last resort: last non-empty lines of the log
    if not errors and not failed_tests:
        tail = [ln for ln in lines if ln.strip()][-15:]
        for ln in tail:
            emit(ln)


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:  # noqa: BLE001 - never fail the failure path
        print(f"::error::Gradle failed (extractor crashed: {exc})")
    sys.exit(0)
