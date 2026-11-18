#!/usr/bin/env python3
"""azure_reverse_engineer.py: recover pricing dimensions, SKU keys and rate rules
from the public Azure Retail Prices API (Virtual Machines). Standard library only;
no Azure account or key is needed.

Usage
  python3 azure_reverse_engineer.py --region eastus --save azure_eastus.json
  python3 azure_reverse_engineer.py --json azure_eastus.json        # re-run offline
Source: https://prices.azure.com/api/retail/prices
Prices change; cite the run date the script prints.
"""
import argparse, datetime, os, statistics, sys, urllib.parse, urllib.request
# ---------------------------------------------------------------------------
# Provider-independent reverse-engineering core (identical in all three scripts)
# ---------------------------------------------------------------------------
import collections, itertools, json, math, re

def encode(values):
    """Map each distinct value to a small integer so comparisons are cheap."""
    ids = {}
    return [ids.setdefault(v, len(ids)) for v in values], len(ids)

MISSING = {"", "NA", "N/A", None}

def fd_error(x, a, skip=()):
    """g3 error of the functional dependency X -> A: the share of rows that would
    have to be removed for every X value to map to exactly one A value. Rows whose
    A value is missing (codes in skip) are ignored: a blank is not a contradiction."""
    if skip:
        pairs = [(xi, ai) for xi, ai in zip(x, a) if ai not in skip]
        if not pairs:
            return 0.0
        x, a = zip(*pairs)
    if len(set(zip(x, a))) == len(set(x)):
        return 0.0                          # exact dependency, the common case
    best = collections.defaultdict(collections.Counter)
    for xi, ai in zip(x, a):
        best[xi][ai] += 1
    keep = sum(c.most_common(1)[0][1] for c in best.values())
    return 1 - keep / len(x)

def tuple_codes(cols):
    """Encode the row-wise tuple of several encoded columns as one column."""
    if not cols:
        return []
    return encode(list(zip(*cols)))[0]

def split_roles(records, sku_field, fields):
    """Step 1. A field is a PRODUCT attribute when it is constant within every SKU,
    a TERM attribute when it varies within some SKU, and CONSTANT when it has a
    single value in the whole list (it carries no information)."""
    per_sku = collections.defaultdict(dict)
    varies, distinct = set(), collections.defaultdict(set)
    for r in records:
        s = per_sku[r[sku_field]]
        for f in fields:
            v = r.get(f, "")
            distinct[f].add(v)
            if f in varies:
                continue
            if f in s and s[f] != v:
                varies.add(f)
            s.setdefault(f, v)
    constant = [f for f in fields if len(distinct[f]) <= 1]
    product = [f for f in fields if f not in varies and f not in constant]
    term = [f for f in fields if f in varies and f not in constant]
    return product, term, constant, per_sku

def discover_dimensions(table, attrs, eps=0.002, max_card_share=0.5, sku_ids=()):
    """Steps 2-5. table: one dict per SKU. Returns the dependency structure.
    eps: tolerated g3 error, so a handful of dirty rows does not hide a dependency.
    Attributes whose cardinality exceeds max_card_share of the SKU count are treated
    as identifiers or free text and excluded from the search."""
    n = len(table)
    enc, card, miss = {}, {}, {}
    for a in attrs:
        vals = [t.get(a, "") for t in table]
        enc[a], card[a] = encode(vals)
        miss[a] = {c for v, c in zip(vals, enc[a]) if v in MISSING}
    sku_ids = set(sku_ids)
    def is_reference(a):                    # values are other SKUs' ids (a foreign key)
        vals = {t.get(a, "") for t in table} - {""}
        return bool(sku_ids) and len(vals & sku_ids) >= 0.9 * len(vals)
    references = [a for a in attrs if card[a] > 1 and is_reference(a)]
    cand = [a for a in attrs if 1 < card[a] <= max_card_share * n and a not in references]
    # Step 2: pairwise functional dependencies between single attributes.
    det = {a: set() for a in cand}          # det[a] = attributes that determine a
    for x, a in itertools.permutations(cand, 2):
        if card[x] >= card[a] * (1 - eps) and fd_error(enc[x], enc[a], miss[a]) <= eps:
            det[a].add(x)
    # Step 3: merge mutually determining attributes into equivalence classes.
    rep, classes = {}, []
    for a in sorted(cand, key=lambda a: (card[a], attrs.index(a))):
        if a in rep:
            continue
        cls = [a] + [b for b in cand if b != a and b not in rep and b in det[a] and a in det[b]]
        for b in cls:
            rep[b] = a
        classes.append(cls)
    reps = [c[0] for c in classes]
    parents = {r: {rep[x] for x in det[r]} - {r} for r in reps}
    # Step 4: roots = classes no other single class determines. Then drop roots that
    # the combination of lower-cardinality roots already determines (greedy key).
    roots = sorted([r for r in reps if not parents[r]], key=lambda r: card[r])
    kept = []
    for r in roots:
        if kept and fd_error(tuple_codes([enc[k] for k in kept]), enc[r], miss[r]) <= eps:
            parents[r] = set(kept)        # derived from a combination
            continue
        kept.append(r)
    # Backward pass: drop a root that the remaining roots determine, trying first
    # the roots that pack no other attribute (they add least to readability).
    def packs(r):
        return sum(1 for c in reps if r in parents[c])
    for r in sorted(kept, key=lambda r: (packs(r), -card[r])):
        others = [k for k in kept if k != r]
        if others and fd_error(tuple_codes([enc[k] for k in others]), enc[r], miss[r]) <= eps:
            kept.remove(r); parents[r] = set(others)
    roots = kept
    # Step 5: a semantic dimension is a class whose only determinants are roots.
    # A root that its own dimensions fully determine is an ENCODED key (a string that
    # packs several dimensions together, e.g. AWS usageType); otherwise the root is
    # itself a dimension.
    dims = [r for r in reps if r not in roots and parents[r] and parents[r] <= set(roots)]
    encoded = {}
    for r in roots:
        children = [d for d in dims if r in parents[d]]
        if children and fd_error(tuple_codes([enc[d] for d in children]), enc[r]) <= eps:
            encoded[r] = children
        else:
            dims.append(r)
    dims.sort(key=lambda d: card[d])
    # For each derived attribute keep only its lowest-cardinality determinant.
    derived = {r: min(parents[r], key=lambda p: (card[p], p)) for r in reps
               if r not in dims and r not in roots and parents[r]}
    return {
        "sku_count": n,
        "cardinality": {a: card[a] for a in attrs},
        "excluded_as_identifier_or_text": [a for a in attrs if card[a] > max_card_share * n],
        "excluded_as_reference_to_other_skus": references,
        "equivalence_classes": [c for c in classes if len(c) > 1],
        "roots": roots,
        "encoded_keys": encoded,
        "dimensions": dims,
        "derived_attributes": derived,
        "_enc": enc,
    }

def key_report(table, dims, sku_field, show=5):
    """Validation V1 and V2: does the dimension tuple identify a SKU, and what share
    of the Cartesian product of dimension values is actually offered?"""
    groups = collections.defaultdict(list)
    for t in table:
        groups[tuple(t.get(d, "") for d in dims)].append(t)
    collisions = {k: v for k, v in groups.items() if len(v) > 1}
    domain = {d: {t.get(d, "") for t in table} for d in dims}
    cart = math.prod(len(v) for v in domain.values())
    # For colliding tuples, which other attributes tell the SKUs apart?
    differs = collections.Counter()
    for v in collisions.values():
        for f in v[0]:
            if f != sku_field and len({t.get(f, "") for t in v}) > 1:
                differs[f] += 1
    return {
        "dimensions": dims,
        "distinct_values": {d: len(v) for d, v in domain.items()},
        "skus": len(table),
        "distinct_keys": len(groups),
        "colliding_keys": len(collisions),
        "skus_in_collisions": sum(len(v) for v in collisions.values()),
        "attributes_separating_collisions": differs.most_common(show),
        "cartesian_product": cart,
        "offered_share_of_cartesian_pct": round(100 * len(groups) / cart, 3) if cart else None,
    }

def repair_key(table, dims, sku_field, avoid=(), max_steps=3):
    """Validation V1, second half. If the dimension tuple leaves SKUs colliding,
    add the attribute that separates the most collisions and test again. A rare
    dimension (here fewer SKUs than the tolerance eps) can hide inside an
    approximate dependency; this step brings it back."""
    dims, added = list(dims), []
    for _ in range(max_steps):
        r = key_report(table, dims, sku_field)
        cands = [a for a, _ in r["attributes_separating_collisions"] if a not in avoid and a not in dims]
        if not r["colliding_keys"] or not cands:
            break
        dims.append(cands[0]); added.append(cands[0])
    return dims, added, key_report(table, dims, sku_field)

def canonical_key(t, dims, sep="|"):
    """A canonical composite key: dimension values in a fixed order. Empty values
    become '-' so the key never has two adjacent separators."""
    return sep.join((t.get(d, "") or "-").replace(sep, "/") for d in dims)

def term_key(records, sku_field, term_attrs, exclude=(), eps=0.0):
    """Step 6. Smallest set of term attributes that, with the SKU, identifies a
    price row. Greedy: add the attribute that removes the most duplicates."""
    pool = [a for a in term_attrs if a not in exclude]
    chosen = []
    def dup(cols):
        keys = [tuple([r[sku_field]] + [r.get(c, "") for c in cols]) for r in records]
        return len(keys) - len(set(keys))
    current = dup(chosen)
    while current > 0 and pool:
        scored = sorted(pool, key=lambda a: (dup(chosen + [a]), len({r.get(a, "") for r in records})))
        best = scored[0]
        after = dup(chosen + [best])
        if after >= current:
            break
        chosen.append(best); pool.remove(best); current = after
    return chosen, current

def token_features(table, text_field, known_dims, min_share=0.005, max_share=0.995, eps=0.002):
    """Step 7 (folded dimensions). Split a free-text field into words and report
    words that partition the SKUs but are NOT determined by the dimensions already
    found. Such a word is a dimension the provider folded into a name."""
    n = len(table)
    words = [set(re.findall(r"[A-Za-z][A-Za-z0-9]*", t.get(text_field, ""))) for t in table]
    df = collections.Counter(w for ws in words for w in ws)
    base = tuple_codes([encode([t.get(d, "") for t in table])[0] for d in known_dims]) if known_dims else [0] * n
    found, seen = [], {}
    for w, c in df.most_common():
        if not (min_share * n <= c <= max_share * n):
            continue
        feat = [w in ws for ws in words]
        sig = tuple(feat)
        if sig in seen:                     # same partition as an earlier word
            seen[sig].append(w); continue
        err = fd_error(base, encode(feat)[0])
        if err > eps:
            seen[sig] = [w]
            found.append({"words": seen[sig], "skus_with_word": c, "fd_error_vs_known_dims": round(err, 4)})
    return found

def print_json(obj):
    print(json.dumps({k: v for k, v in obj.items() if not k.startswith("_")}, indent=2, default=str))

# ---------------------------------------------------------------------------
# Azure-specific parsing and validation
# ---------------------------------------------------------------------------
API = "https://prices.azure.com/api/retail/prices"
FIELDS = ["productName", "skuName", "armSkuName", "meterName", "productId", "unitOfMeasure",
          "serviceFamily", "location", "armRegionName", "isPrimaryMeterRegion", "type",
          "reservationTerm", "term", "tierMinimumUnits", "effectiveStartDate", "meterId"]

def fetch(region):
    flt = f"serviceName eq 'Virtual Machines' and armRegionName eq '{region}'"
    url = API + "?" + urllib.parse.urlencode({"$filter": flt})
    items = []
    while url:
        with urllib.request.urlopen(url, timeout=120) as r:
            page = json.load(r)
        items += page.get("Items", []); url = page.get("NextPageLink")
    return items

def explode(items):
    """One record per price row. Savings-plan prices are nested inside the
    pay-as-you-go item; they become rows of their own with type 'SavingsPlan'."""
    rows = []
    for it in items:
        base = {k: ("" if it.get(k) is None else str(it.get(k))) for k in FIELDS + ["skuId"]}
        base["price"] = float(it.get("retailPrice") or 0); base["term"] = base.get("reservationTerm", "")
        rows.append(base)
        for sp in it.get("savingsPlan") or []:
            rows.append(dict(base, type="SavingsPlan", term=sp.get("term", ""), price=float(sp.get("retailPrice") or 0)))
    return rows

def vcpu_counts(arm):
    """(nominal, active): Standard_E8-2s_v5 -> (8, 2), Standard_E8s_v5 -> (8, 8), Standard_DC4s_v3 -> (4, 4).
    A constrained-vCPU size keeps its parent's nominal count and runs fewer active vCPUs."""
    m = re.match(r"Standard_[A-Za-z]+?(\d+)(?:-(\d+))?", arm or "")
    return (int(m.group(1)), int(m.group(2) or m.group(1))) if m else (None, None)

def vcpus(arm, count="nominal"):
    """vCPU count of a size. Nominal by default, which is what Azure.kt uses and what
    fits the published Windows prices better (results/constrained.md in cloud-praas)."""
    nominal, active = vcpu_counts(arm)
    return active if count == "active" else nominal

def folded(t):
    """Dimensions Azure folds into names, recovered by the token search (step 7)."""
    pn, sn = t.get("productName", ""), t.get("skuName", "")
    return {"os": "Windows" if re.search(r"\bWindows\b", pn) else "Linux",
            "offer": "Spot" if re.search(r"\bSpot\b", sn) else "Low Priority" if "Low Priority" in sn else "Standard",
            "series": (re.search(r"Virtual Machines (.+?) Series", pn) or re.match(r"(.*)", pn)).group(1)}

def sku_id_structure(table):
    ok = sum(1 for t in table if t["skuId"].startswith(t["productId"] + "/"))
    return {"skus": len(table), "skuId_is_productId/suffix": ok,
            "products": len({t["productId"] for t in table})}

def shared_meters(rows):
    """Several VM sizes can be billed through one meter (constrained-vCPU sizes
    share their parent's meter). A price change on that meter moves all of them."""
    m = collections.defaultdict(set)
    for r in rows:
        if r["type"] == "Consumption" and r["armSkuName"]:
            m[r["meterId"]].add(r["armSkuName"])
    shared = {k: sorted(v) for k, v in m.items() if len(v) > 1}
    return {"meters": len(m), "meters_shared_by_several_sizes": len(shared),
            "examples": sorted(shared.values(), key=len, reverse=True)[:3]}

def rate_rules(rows):
    """V3: Windows surcharge per vCPU-hour over the Linux price of the same size,
    pay-as-you-go standard offer; and the reservation discount by term."""
    payg = {}
    for r in rows:
        f = folded(r)
        if r["type"] == "Consumption" and f["offer"] == "Standard" and r["armSkuName"] \
           and r["unitOfMeasure"] == "1 Hour":
            payg[(r["armSkuName"], f["os"])] = r["price"]
    def fit(count):
        xs = [(a, payg[(a, "Windows")] - payg[(a, "Linux")], vcpus(a, count)) for (a, o) in payg
              if o == "Windows" and (a, "Linux") in payg and vcpus(a, count)]
        c = statistics.median(d / v for _, d, v in xs) if xs else None
        hit = sum(1 for _, d, v in xs if c is not None and abs(round(d - c * v, 4)) < 6e-4)
        return xs, c, hit
    xs, c, hit = fit("nominal")
    xs_a, c_a, hit_a = fit("active")
    constrained = sum(1 for a, _, _ in xs if vcpu_counts(a)[0] != vcpu_counts(a)[1])
    disc = collections.defaultdict(list)
    for r in rows:
        f = folded(r)
        if r["type"] in ("Reservation", "SavingsPlan") and f["os"] == "Linux" and (r["armSkuName"], "Linux") in payg:
            p0 = payg[(r["armSkuName"], "Linux")]
            years = int(re.match(r"(\d+)", r["term"]).group(1)) if re.match(r"(\d+)", r["term"] or "") else None
            if not years or p0 <= 0:
                continue
            hourly = r["price"] / (8760 * years) if r["type"] == "Reservation" else r["price"]
            disc[f"{r['type']} {r['term']}"].append(1 - hourly / p0)
    return {"windows_surcharge": {"sizes_compared": len(xs),
                                  "fitted_rate_per_vcpu_hour": round(c, 6) if c is not None else None,
                                  "reproduced_pct": round(100 * hit / len(xs), 1) if xs else None,
                                  "vcpu_count": "nominal",
                                  "constrained_sizes": constrained,
                                  "with_active_counts": {
                                      "fitted_rate_per_vcpu_hour": round(c_a, 6) if c_a is not None else None,
                                      "reproduced_pct": round(100 * hit_a / len(xs_a), 1) if xs_a else None}},
            "median_discount_vs_payg_pct": {k: round(100 * statistics.median(v), 1) for k, v in sorted(disc.items())}}

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--region", default="eastus"); ap.add_argument("--json"); ap.add_argument("--save")
    ap.add_argument("--out")
    a = ap.parse_args()
    items = json.load(open(a.json)) if a.json else fetch(a.region)
    if a.save:
        json.dump(items, open(a.save, "w"))
    rows = explode(items)
    fields = FIELDS
    product, term, constant, per_sku = split_roles(rows, "skuId", fields)
    table = [dict(v, skuId=k) for k, v in per_sku.items()]
    d = discover_dimensions(table, [p for p in product if p != "meterId"], sku_ids=per_sku.keys())
    found = d["dimensions"]
    TEXT = ("productName", "skuName", "meterName", "productId")
    structured = [x for x in found if x not in TEXT]
    hidden = {f: token_features(table, f, structured) for f in ("productName", "skuName") if f in product}
    for t in table:
        t.update({"folded_" + k: v for k, v in folded(t).items()})
    dims = structured + ["folded_os", "folded_offer"]
    tk, left = term_key(rows, "skuId", term + ["type", "term"], exclude={"effectiveStartDate"})
    rep = {
        "source": {"api": API, "region": a.region, "run_date_utc": datetime.datetime.now(datetime.timezone.utc).isoformat(timespec="seconds"),
                   "input": os.path.basename(a.json) if a.json else "live API",
                   "items": len(items), "price_rows_incl_savings_plan": len(rows)},
        "step1_roles": {"product_attributes": product, "term_attributes": term, "constant_fields": constant},
        "step2_5_dimensions": {k: v for k, v in d.items() if not k.startswith("_") and k != "cardinality"},
        "step7_folded_dimensions": hidden,
        "V1_V2_key": key_report(table, dims, "skuId"),
        "V1_key_repair": dict(zip(("dimensions", "added_dimensions", "after"), repair_key(table, dims, "skuId", avoid=TEXT))),
        "sample_canonical_keys": [canonical_key(t, dims) for t in table[:3]],
        "step6_term_key": {"key": ["skuId"] + tk, "duplicate_rows_left": left},
        "sku_id_structure": sku_id_structure(table),
        "shared_meters": shared_meters(rows),
        "V3_rate_rules": rate_rules(rows),
    }
    s = json.dumps(rep, indent=2, default=str)
    if a.out:
        open(a.out, "w").write(s)
    print(s)

if __name__ == "__main__":
    main()
