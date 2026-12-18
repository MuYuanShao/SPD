"""Verify the 2026-12-15 V125→V126 batch only. Never connects to MySQL or prints rows."""
import argparse
import csv
import hashlib
import hmac
import json
import os
import re
import sys
import zlib
from collections import Counter
from datetime import datetime, timezone
from decimal import Decimal
from pathlib import Path
from cryptography.fernet import Fernet

ROOT = Path(__file__).resolve().parents[1]
SQL = ROOT / "backend/src/main/resources/db/migration/V126__positive_purchase_quantities.sql"
FIELDS = ("min_purchase_qty", "conversion_rate", "purchase_package_qty")
KINDS = {"product": {"catalog", "deleted"},
         "pending_product_application": {"pending", "approved", "rejected", "other"}}
EXPECTED = Counter({"catalog": 55, "pending": 150, "approved": 48, "rejected": 49})
EXPECTED_CELLS = sum(EXPECTED.values())


class Stop(Exception):
    pass


def check(ok, message):
    if not ok:
        raise Stop(message)


def packed(obj):
    return json.dumps(obj, separators=(",", ":"), sort_keys=True, allow_nan=False).encode()


def digest(obj):
    return hashlib.sha256(packed(obj)).hexdigest()


def now():
    return datetime.now(timezone.utc).isoformat()


def read_snapshot(stream):
    lines = [json.loads(line) for line in stream if line.strip()]
    head, *body, end = lines
    check(len(head) == 10 and head[0] == "v126-snapshot/1" and
          end[0] == "end-v126-snapshot/1" and len(end) == 2, "invalid or truncated input")
    _, batch, stamp, source, version, failures, prerequisites, crc, products, apps = head
    check(re.fullmatch("[0-9a-f-]{36}", batch) and re.fullmatch("[0-9a-f]{64}", source),
          "missing source identity")
    check(failures == 0 and prerequisites == 3, "check Flyway prerequisites and failures")
    check(Counter(x[0] for x in body) == Counter(dict(zip(KINDS, (products, apps)))),
          "table count mismatch")
    rows = {}
    for kind, pk, stable, updated, state, *values in body:
        check(pk.isdigit() and int(pk) > 0 and re.fullmatch("[0-9a-f]{64}", stable)
              and state in KINDS[kind] and len(values) == 3, "invalid row identity or shape")
        key = kind + "/" + pk
        check(key not in rows, "duplicate primary key")
        for v in values:
            check(v is None or re.fullmatch(r"-?\d{1,18}(?:\.\d{1,6})?", v),
                  "invalid numeric value")
        rows[key] = [stable, updated, state, values]
    raw = SQL.read_bytes()
    crc32 = zlib.crc32("".join(raw.decode("utf-8-sig").splitlines()).encode())
    if version >= 126:
        check(crc is not None and int(crc) % (1 << 32) == crc32, "V126 checksum mismatch")
    else:
        check(crc is None, "unexpected V126 history")
    meta = dict(batch=batch, source=source, version=version, utc=stamp, end=end[1],
                script=hashlib.sha256(raw).hexdigest(), rows=len(rows), snapshot=digest(lines))
    return meta, rows


def plan(meta, rows):
    check(meta["version"] == 125, "capture requires V125 including V123")
    changes = []
    expected_rows = {}
    for key, (identity, updated, state, values) in rows.items():
        after = []
        for name, value in zip(FIELDS, values):
            if value is None or Decimal(value) <= 0:
                ref = digest([meta["batch"], meta["source"], key, identity, name])[:32]
                changes.append(dict(ref=ref, key=key, identity=identity, field=name,
                                    original=value, before_time=updated, state=state))
                after.append("1")
            else:
                after.append(str(Decimal(value).normalize()))
        expected_rows[key] = [identity, state, after]
    affected = {x["key"] for x in changes}
    return dict(before=meta, changes=changes, expected=digest(expected_rows),
                stable_times=digest({k: v[1] for k, v in rows.items() if k not in affected}))


def counts(ledger):
    return dict(fields=dict(Counter(x["field"] for x in ledger["changes"])),
                states=dict(Counter(x["state"] for x in ledger["changes"])),
                non_null=sum(x["original"] is not None for x in ledger["changes"]))


def approved_scope(ledger):
    stats = counts(ledger)
    return (stats["states"] == EXPECTED and stats["fields"] == {FIELDS[-1]: EXPECTED_CELLS}
            and stats["non_null"] == 0)


def same_source(ledger, meta):
    check(all(ledger["before"][k] == meta[k] for k in ("source", "script")),
          "source or migration has changed")


def verify(ledger, meta, rows):
    same_source(ledger, meta)
    check(approved_scope(ledger), "scope requires separate business approval")
    check(meta["version"] == 126, "verify immediately after V126")
    check(meta["utc"] >= ledger["before"]["end"], "snapshot order mismatch")
    values = {k: [v[0], v[2], [str(Decimal(n).normalize()) if n is not None else None
                              for n in v[3]]] for k, v in rows.items()}
    check(digest(values) == ledger["expected"], "unexpected identity, status or quantity change")
    affected = {x["key"] for x in ledger["changes"]}
    check(digest({k: v[1] for k, v in rows.items() if k not in affected}) == ledger["stable_times"],
          "non-target row timestamp drift")
    return dict(ledger=digest(ledger), after=meta,
                versions={k: digest(rows[k]) for k in affected})


def vault_path(path):
    vault = Path(path).resolve(strict=True)
    check(vault.is_dir() and not vault.is_relative_to(ROOT)
          and not any((p / ".git").exists() for p in (vault, *vault.parents)),
          "vault must be a private existing directory outside all repositories")
    parts = [p.casefold() for p in vault.parts]
    check(vault.parent != vault and
          not any(p.startswith(("onedrive", "dropbox", "google drive", "icloud",
                                "syncthing", "百度网盘", "坚果云")) or
                  p in ("public", "shared", "共享", "google 云端硬盘", "google 云端硬盘同步")
                  for p in parts),
          "shared or sync directory not allowed")
    if os.name == "nt":
        import ctypes
        check(not str(path).startswith("\\\\") and len(vault.drive) == 2
              and ctypes.windll.kernel32.GetDriveTypeW(vault.anchor) == 3,
              "local fixed disk required")
        for env in ("OneDrive", "OneDriveConsumer", "OneDriveCommercial", "PUBLIC"):
            root = os.environ.get(env)
            check(not root or not vault.is_relative_to(Path(root).resolve()),
                  "shared directory not allowed")
    else:
        check(vault.stat().st_uid == os.getuid() and not (vault.stat().st_mode & 0o077),
              "private vault required (0700)")
    return vault


def save(path, box, value):
    token = box.encrypt(packed(value))
    with path.open("xb") as f:
        f.write(token)
        f.flush()
        os.fsync(f.fileno())
    check(load(path, box) == value, "sealed file readback mismatch")
    return hashlib.sha256(token).hexdigest()


def load(path, box):
    check(path.is_file() and not path.is_symlink() and path.resolve().parent == path.parent,
          "missing or redirected evidence file")
    return json.loads(box.decrypt(path.read_bytes()))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("capture", "verify", "recheck", "report", "attest"))
    parser.add_argument("--vault", required=True, help="Pre-authorized private local directory only: check ACLs and cloud sync manually")
    parser.add_argument("--ref")
    parser.add_argument("--evidence-sha256")
    args = parser.parse_args()
    vault = vault_path(args.vault)
    box = Fernet(os.environ["SPD_V126_AUDIT_KEY"])
    before, after = vault / "before.v126", vault / "verified.v126"
    meta, rows = read_snapshot(sys.stdin.buffer)
    if args.mode == "capture":
        check(not after.exists(), "use a new vault per batch")
        ledger = plan(meta, rows)
        result = dict(batch=meta["batch"], scope_matches_302=approved_scope(ledger),
                      sealed_sha256=save(before, box, ledger), **counts(ledger))
        print(json.dumps(result))
        check(result["scope_matches_302"], "unexpected scope; freeze and review")
        return
    ledger = load(before, box)
    same_source(ledger, meta)
    if args.mode == "recheck":
        current = plan(meta, rows)
        check(approved_scope(ledger) and meta["version"] == 125
              and all(current[k] == ledger[k] for k in ("expected", "stable_times"))
              and [dict(x, ref=None) for x in current["changes"]] ==
                  [dict(x, ref=None) for x in ledger["changes"]], "preflight drift")
        print('{"preflight_unchanged":true}')
    elif args.mode == "verify":
        receipt = verify(ledger, meta, rows)
        print(json.dumps(dict(verified_cells=len(ledger["changes"]), batch=ledger["before"]["batch"],
                              scope="quantity fields, row identities, status groups and non-target timestamps only",
                              receipt_sha256=save(after, box, receipt))))
    else:
        receipt = load(after, box)
        check(receipt["ledger"] == digest(ledger) and meta["version"] >= 126 and
              meta["utc"] >= receipt["after"]["end"], "stale or unrelated verification")
        review(args, vault, ledger, receipt, meta, rows)


def review(args, vault, ledger, receipt, meta, rows):
    # Only migrated cells are in scope. An external digest is never user verification.
    attest = args.mode == "attest"
    batch = ledger["before"]["batch"]
    out = []
    for cell in ledger["changes"]:
        ref, key, name = cell["ref"], cell["key"], cell["field"]
        if attest and args.ref != ref:
            continue
        row = rows.get(key)
        same = bool(row and row[0] == cell["identity"])
        revision = digest(row) if same else None
        value = row[3][FIELDS.index(name)] if same else None
        state = "identity_unconfirmed"
        if same:
            state = ("migration_default_unconfirmed" if receipt["versions"][key] == revision
                     else "changed_since_migration_review_required")
            proof = vault / (ref + "-" + revision + ".proof")
            if attest or proof.exists():
                audit = Fernet(os.environ["SPD_V126_REVIEW_KEY"])
                check(not hmac.compare_digest(os.environ["SPD_V126_AUDIT_KEY"],
                                               os.environ["SPD_V126_REVIEW_KEY"]),
                      "separate reviewer key required")
                binding = dict(batch=batch, ref=ref, revision=revision, value=value)
                if attest:
                    check(re.fullmatch("[0-9a-f]{64}", args.evidence_sha256 or ""),
                          "external reference digest required (not signoff verification)")
                    record = dict(binding=binding, proof=args.evidence_sha256, time=now())
                    print(json.dumps(dict(proof_sha256=save(proof, audit, record),
                                          status="signoff_digest_recorded_unverified")))
                    return
                record = load(proof, audit)
                check(record["binding"] == binding, "review binding mismatch")
                state = "signoff_digest_recorded_unverified"
        out.append([batch, ref, cell["state"], name, state])
    check(not attest, "unknown reference or changed identity")
    # No PK, business key, account, price or original quantity in a review export.
    dest = vault / ("review-" + meta["batch"] + ".csv")
    with dest.open("x", newline="", encoding="utf-8") as f:
        writer = csv.writer(f)
        writer.writerow(["batch", "cell_ref", "original_group", "field", "provenance"])
        writer.writerows(out)
    print(json.dumps(dict(batch=batch, states=dict(Counter(v[-1] for v in out)))))


if __name__ == "__main__":
    try:
        main()
    except Stop as exc:
        print("STOP: " + str(exc), file=sys.stderr)
        sys.exit(2)
    except Exception:
        print("STOP: invalid stream, key, evidence, local migration or vault; no release.",
              file=sys.stderr)
        sys.exit(2)
