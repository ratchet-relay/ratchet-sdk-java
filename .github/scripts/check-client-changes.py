"""Fails when ratchet-server's CLIENT-CHANGES.md has entries newer than the one this SDK reviewed.

Usage: check-client-changes.py CLIENT-CHANGES.md .github/client-changes.reviewed

An entry heading is "### <date> · <commit> · <kind>: <title>", newest first. Entries are compared
without the commit field, because a new entry says "(this commit)" until it is filled in.
"""

import sys

SEP = " · "


def key(heading):
    fields = heading[len("### ") :].strip().split(SEP)
    return SEP.join([fields[0]] + fields[2:]) if len(fields) >= 3 else SEP.join(fields)


def main(changes_path, reviewed_path):
    with open(changes_path, encoding="utf-8") as f:
        lines = f.read().splitlines()

    start = lines.index("## Changes") if "## Changes" in lines else 0
    entries = [line for line in lines[start:] if line.startswith("### ")]

    with open(reviewed_path, encoding="utf-8") as f:
        reviewed = [
            line.strip() for line in f if line.strip() and not line.startswith("#")
        ]

    if len(reviewed) != 1:
        print(f"::error::{reviewed_path} must hold exactly one entry, found {len(reviewed)}")
        return 1

    keys = [key(e) for e in entries]

    if reviewed[0] not in keys:
        print(
            f"::error::the reviewed entry is not in the server's CLIENT-CHANGES.md (was it "
            f"reworded?): {reviewed[0]}"
        )
        return 1

    newer = entries[: keys.index(reviewed[0])]

    if newer:
        print(
            f"::error::ratchet-server has {len(newer)} CLIENT-CHANGES.md "
            f"{'entry' if len(newer) == 1 else 'entries'} this SDK has not dealt with. Do the SDK "
            f"work, then put the newest one in {reviewed_path}."
        )

        for e in newer:
            print(f"  {e[len('### '):]}")

        return 1

    print(f"Up to date with CLIENT-CHANGES.md: {reviewed[0]}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1], sys.argv[2]))
