"""Writes vectors.json: the cases every Rollout SDK must reproduce exactly.

MurmurHash3 is implemented here a second time, independently of the Java one, so the vectors are a real
cross-check. The published reference values at the top anchor both implementations.
Run: python3 spec/generate.py
"""
import json
from pathlib import Path

# Published MurmurHash3_x86_32 reference values: (text, seed, unsigned hash).
REFERENCE = [
    ("", 0, 0x00000000),
    ("", 1, 0x514E28B7),
    ("hello", 0, 0x248BFA47),
    ("The quick brown fox jumps over the lazy dog", 0, 0x2E4FF723),
]


def murmur3(text: str, seed: int = 0) -> int:
    data = text.encode("utf-8")
    m = 0xFFFFFFFF
    h = seed & m
    c1, c2 = 0xCC9E2D51, 0x1B873593

    def rotl(x, r):
        return ((x << r) | (x >> (32 - r))) & m

    n = len(data) // 4
    for i in range(n):
        k = int.from_bytes(data[4 * i : 4 * i + 4], "little")
        k = rotl((k * c1) & m, 15) * c2 & m
        h = (rotl(h ^ k, 13) * 5 + 0xE6546B64) & m
    tail = data[4 * n :]
    k = 0
    for i, b in enumerate(tail):
        k |= b << (8 * i)
    if tail:
        k = rotl((k * c1) & m, 15) * c2 & m
        h ^= k
    h ^= len(data)
    h ^= h >> 16
    h = (h * 0x85EBCA6B) & m
    h ^= h >> 13
    h = (h * 0xC2B2AE35) & m
    h ^= h >> 16
    return h


def bucket(flag: str, salt: str, value: str) -> int:
    return murmur3(f"{flag}.{salt}.{value}") % 10_000


for text, seed, expected in REFERENCE:
    assert murmur3(text, seed) == expected, (text, seed, hex(murmur3(text, seed)))

hashes = [{"text": t, "seed": s, "hash": h} for t, s, h in REFERENCE] + [
    {"text": t, "seed": 0, "hash": murmur3(t)} for t in ["a", "ab", "abc", "abcd", "abcde", "café", "日本語", "user-42"]
]
buckets = [
    {"flag": f, "salt": s, "value": v, "bucket": bucket(f, s, v)}
    for f, s in [("new-checkout", "new-checkout"), ("new-checkout", "s2"), ("dark-mode", "x9")]
    for v in ["user-1", "user-2", "user-3", "alice@example.com", "42", ""]
]

# Evaluation cases: a 30/70 rollout; the expected variation comes from this file's own bucketing.
rollout_flag = {
    "key": "pricing-test",
    "salt": "p1",
    "on": True,
    "variations": ["control", "treatment"],
    "offVariation": 0,
    "fallthrough": {"rollout": [{"variation": 0, "weight": 3000}, {"variation": 1, "weight": 7000}]},
    "version": 1,
}
evaluations = []
for user in [f"user-{i}" for i in range(1, 21)]:
    b = bucket("pricing-test", "p1", user)
    evaluations.append(
        {"flag": "pricing-test", "context": {"key": user}, "variation": 0 if b < 3000 else 1, "reason": "FALLTHROUGH", "bucket": b}
    )

# Bucketing by an attribute. Only strings and integers (up to 2**53 - 1, what JavaScript holds exactly) may be
# bucketed by: SDKs in different languages print other values differently (Java prints 42.0 as "42.0", JavaScript
# as "42"), which would put the same user in different buckets.
account_flag = {
    "key": "by-account",
    "salt": "acc",
    "on": True,
    "variations": ["a", "b", "c"],
    "offVariation": 0,
    "fallthrough": {
        "rollout": [{"variation": 0, "weight": 2000}, {"variation": 1, "weight": 3000}, {"variation": 2, "weight": 5000}],
        "bucketBy": "accountId",
    },
    "version": 1,
}
MAX_SAFE = 2**53 - 1
for i, account in enumerate([42, "acme-7", -5, 1_000_000, 0, MAX_SAFE, 4.5, True, MAX_SAFE + 2, None]):
    context = {"key": f"member-{i}", "attributes": {} if account is None else {"accountId": account}}
    if isinstance(account, bool) or not isinstance(account, (int, str)) or (isinstance(account, int) and abs(account) > MAX_SAFE):
        evaluations.append({"flag": "by-account", "context": context, "variation": None, "reason": "ERROR", "bucket": None})
        continue
    b = bucket("by-account", "acc", str(account))
    variation = 0 if b < 2000 else 1 if b < 5000 else 2
    evaluations.append({"flag": "by-account", "context": context, "variation": variation, "reason": "FALLTHROUGH", "bucket": b})

out = {"hashes": hashes, "buckets": buckets, "flags": [rollout_flag, account_flag], "evaluations": evaluations}
Path(__file__).with_name("vectors.json").write_text(json.dumps(out, indent=2, ensure_ascii=False) + "\n")
print(f"{len(hashes)} hashes, {len(buckets)} buckets, {len(evaluations)} evaluations")
