#!/usr/bin/env python3
"""Fetch vernette/warpscout and adapt its `package main` into `go-core/warpscoutcore` for gomobile bind."""
import argparse
import re
import shutil
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC_DIR = ROOT / "warpscout-src"
OUT_DIR = ROOT / "go-core" / "warpscoutcore"
GO_MOD = ROOT / "go-core" / "go.mod"

HELPERS_GO = """package warpscoutcore

import (
\t"context"
\t"os"
\t"sync"
)

type ExitError struct {
\tCode int
}

func (e ExitError) Error() string {
\treturn "warpscout exited"
}

func mobileExit(code int) {
\tpanic(ExitError{Code: code})
}

var (
\tcancelMu     sync.Mutex
\tactiveCancel context.CancelFunc
)

func mobileNotifyContext(parent context.Context, _ ...os.Signal) (context.Context, context.CancelFunc) {
\tctx, cancel := context.WithCancel(parent)
\tcancelMu.Lock()
\tactiveCancel = cancel
\tcancelMu.Unlock()
\treturn ctx, func() {
\t\tcancelMu.Lock()
\t\tactiveCancel = nil
\t\tcancelMu.Unlock()
\t\tcancel()
\t}
}

func CancelActive() {
\tcancelMu.Lock()
\tfn := activeCancel
\tcancelMu.Unlock()
\tif fn != nil {
\t\tfn()
\t}
}
"""


def transform_go_source(src: str, is_main_go: bool = False) -> str:
    """Rewrite package main -> warpscoutcore and intercept os.Exit / signal.NotifyContext."""
    out = re.sub(r"(?m)^package\s+main\b", "package warpscoutcore", src, count=1)
    out = re.sub(r"\bos\.Exit\s*\(", "mobileExit(", out)
    out = re.sub(r"\bsignal\.NotifyContext\s*\(", "mobileNotifyContext(", out)
    if is_main_go:
        out = re.sub(r"(?m)^func\s+main\s*\(\s*\)", "func RunCLI()", out)
    # Remove unused os/signal import if signal.NotifyContext was the only usage
    if "signal." not in out:
        out = re.sub(r'(?m)^\s*"os/signal"\r?\n', "", out)
    return out


def prepare(tag: str) -> None:
    if SRC_DIR.exists():
        shutil.rmtree(SRC_DIR)
    subprocess.run(
        ["git", "clone", "--depth", "1", "--branch", tag, "https://github.com/vernette/warpscout.git", str(SRC_DIR)],
        check=True,
    )

    if OUT_DIR.exists():
        shutil.rmtree(OUT_DIR)
    OUT_DIR.mkdir(parents=True, exist_ok=True)

    for go_file in SRC_DIR.glob("*.go"):
        if go_file.name.endswith("_test.go"):
            continue
        text = go_file.read_text(encoding="utf-8")
        transformed = transform_go_source(text, is_main_go=bool(re.search(r"(?m)^func\s+main\s*\(\s*\)", text)))
        (OUT_DIR / go_file.name).write_text(transformed, encoding="utf-8")

    (OUT_DIR / "mobile_helpers.go").write_text(HELPERS_GO, encoding="utf-8")

    # Copy upstream go.mod and adjust module path for go-core
    up_mod = (SRC_DIR / "go.mod").read_text(encoding="utf-8")
    mod_lines = []
    for line in up_mod.splitlines():
        if line.startswith("module "):
            mod_lines.append("module io.github.warppool/core")
        else:
            mod_lines.append(line)
    GO_MOD.write_text("\n".join(mod_lines) + "\n", encoding="utf-8")
    print(f"[+] Prepared warpscoutcore ({tag}) -> {OUT_DIR}")


def self_test() -> None:
    sample = 'package main\nimport (\n\t"os"\n\t"os/signal"\n)\nfunc main() {\n\tctx, stop := signal.NotifyContext(bg, os.Interrupt)\n\tos.Exit(1)\n}\n'
    res = transform_go_source(sample, is_main_go=True)
    assert "package warpscoutcore" in res
    assert "func RunCLI()" in res
    assert "mobileNotifyContext(" in res
    assert "mobileExit(1)" in res
    assert '"os/signal"' not in res
    print("self_test passed: warpscout package/exit/signal transform verified.")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--tag", default="v0.19.0", help="vernette/warpscout git tag")
    ap.add_argument("--self-test", action="store_true")
    args = ap.parse_args()
    if args.self_test:
        self_test()
        return
    prepare(args.tag)


if __name__ == "__main__":
    main()
