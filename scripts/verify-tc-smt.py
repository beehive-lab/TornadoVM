#!/usr/bin/env python3
# Copyright (c) 2026, APT Group, Department of Computer Science,
# The University of Manchester. All rights reserved.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
# http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
"""Run the SMT proof obligations for TC optimisation rewrites.

Every query in a proof file is the negation of a rewrite's equivalence.  The
only passing result is therefore ``unsat``: a satisfiable query includes a
counterexample and makes this command fail.  Keep the formulas small and tied
to a named transformation in the compiler; this is translation-validation
infrastructure, not a claim that all of Java or every GPU is formalised here.

Usage:
    scripts/verify-tc-smt.py
    scripts/verify-tc-smt.py --z3 /path/to/z3
"""

import argparse
import shutil
import subprocess
import sys
from pathlib import Path


ROOT = Path(__file__).resolve().parent.parent
PROOFS = ROOT / "tornado-compiler" / "verification" / "smt"


def verify(proof: Path, z3: str) -> bool:
    completed = subprocess.run([z3, "-smt2", str(proof)], text=True, capture_output=True, check=False)
    result = completed.stdout.split()
    if completed.returncode == 0 and result and all(line == "unsat" for line in result):
        print(f"PASS  {proof.relative_to(ROOT)} ({len(result)} obligations)")
        return True

    print(f"FAIL  {proof.relative_to(ROOT)}", file=sys.stderr)
    if completed.stdout:
        print(completed.stdout, end="" if completed.stdout.endswith("\n") else "\n", file=sys.stderr)
    if completed.stderr:
        print(completed.stderr, end="" if completed.stderr.endswith("\n") else "\n", file=sys.stderr)
    if not result:
        print("Z3 produced no proof result", file=sys.stderr)
    return False


def main() -> int:
    parser = argparse.ArgumentParser(description="prove TC optimisation identities with Z3")
    parser.add_argument("--z3", default=shutil.which("z3"), help="Z3 executable (default: z3 on PATH)")
    args = parser.parse_args()
    if not args.z3:
        parser.error("Z3 is required; install it or pass --z3 /path/to/z3")

    proofs = sorted(PROOFS.glob("*.smt2"))
    if not proofs:
        print(f"no proof files found below {PROOFS}", file=sys.stderr)
        return 1
    passed = [verify(proof, args.z3) for proof in proofs]
    if all(passed):
        print(f"Verified {len(proofs)} SMT proof file(s).")
        return 0
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
