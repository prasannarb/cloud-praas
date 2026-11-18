#!/usr/bin/env python3
"""aws_reverse_engineer.py: recover pricing dimensions, SKU keys and rate rules
from the public AWS EC2 price list (Price List API bulk CSV). Standard library only.

Usage
  python3 aws_reverse_engineer.py --region us-east-1            # downloads ~300 MB
  python3 aws_reverse_engineer.py --csv index.csv [--family "Compute Instance"]
Source: https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonEC2/current/<region>/index.csv
Prices change; cite the Publication Date the script prints.
"""
import argparse, csv, os, statistics, sys, urllib.request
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
# AWS-specific parsing and validation
# ---------------------------------------------------------------------------
IDS = {"SKU", "RateCode", "OfferTermCode"}
PRICE = {"PricePerUnit", "PriceDescription"}

def load(path, family):
    with open(path, newline="", encoding="utf-8") as f:
        meta = dict(next(csv.reader([f.readline()])) for _ in range(5))
        rows = [r for r in csv.DictReader(f) if r["Product Family"] == family]
    return meta, rows

def rate_code_structure(rows):
    """RateCode should be <SKU>.<OfferTermCode>.<RateCodeSuffix>."""
    ok = sum(1 for r in rows if r["RateCode"].startswith(r["SKU"] + "." + r["OfferTermCode"] + "."))
    suffix = collections.Counter(r["RateCode"].rsplit(".", 1)[1] for r in rows)
    return {"rows": len(rows), "rows_matching_SKU.OfferTermCode.suffix": ok,
            "distinct_suffixes": len(suffix), "suffix_examples": suffix.most_common(3)}

def offer_term_bijection(rows, term_dims):
    fwd = collections.defaultdict(set); back = collections.defaultdict(set)
    for r in rows:
        t = tuple(r[d] for d in term_dims)
        fwd[r["OfferTermCode"]].add(t); back[t].add(r["OfferTermCode"])
    return {"offer_term_codes": len(fwd), "term_tuples": len(back),
            "bijective": all(len(v) == 1 for v in fwd.values()) and all(len(v) == 1 for v in back.values()),
            "table": {k: " / ".join(x or "-" for x in sorted(v)[0]) for k, v in sorted(fwd.items())}}

def decode_encoded_key(table, root, children, top=12):
    """Show how an encoded key packs its dimensions. Small keys are shown value by
    value; large ones by their first ':'-separated token, the part that is not the
    instance type."""
    small = len({t[root] for t in table}) <= 64
    out = collections.defaultdict(collections.Counter)
    for t in table:
        token = t[root] if small else t[root].split(":")[0]
        out[token][" / ".join(t[c] or "-" for c in children if c != "Instance Type")] += 1
    return {"decoded_by": "full value" if small else "first token",
            "dimensions": [c for c in children if c != "Instance Type"],
            "mapping": {p: c.most_common(1)[0][0] for p, c in
                        sorted(out.items(), key=lambda kv: -sum(kv[1].values()))[:top]},
            "tokens_mapping_to_one_value_pct": round(100 * sum(c.most_common(1)[0][1] for c in out.values())
                                                     / len(table), 2)}

def m3(x):
    """AWS quotes on-demand prices to the tenth of a cent; compare at that precision."""
    return round(x + 1e-9, 3)

def same(model, published):
    """Equal at full precision, or equal once the model is rounded to $0.001."""
    return abs(model - published) < 1e-4 or abs(m3(model) - published) < 5e-4

def rate_rules(rows, base_os=("Linux", "No License required", "NA")):
    """Validation V3: reverse-engineer rate rules. For each OS / licence / software
    option, take delta = price(option) - price(base option) on the same instance
    type (on-demand, shared tenancy). Two rule shapes are tested:
      linear : delta = c * max(vCPU, floor), c and floor fitted, rounded to $0.001
      tiered : delta depends only on the vCPU count (a lookup table)
    and the option's rows are recompiled from the base price with each rule."""
    od = {}
    for r in rows:
        if r["TermType"] != "OnDemand" or r["Tenancy"] != "Shared" or r["CapacityStatus"] != "Used" \
           or r["Unit"] != "Hrs" or r["MarketOption"] not in ("OnDemand", ""):
            continue
        try:
            od[(r["Instance Type"], r["Operating System"], r["License Model"], r["Pre Installed S/W"])] = \
                (float(r["PricePerUnit"]), int(r["vCPU"]))
        except ValueError:
            pass
    base = {k[0]: v for k, v in od.items() if k[1:] == base_os}
    options = collections.defaultdict(list)
    for (it, *opt), (p, v) in od.items():
        if tuple(opt) != base_os and it in base and v > 0 and p > 0:
            options[tuple(opt)].append((it, p, base[it][0], v))
    report, delta = [], {}
    for opt, xs in sorted(options.items(), key=lambda kv: -len(kv[1])):
        for it, p, b, v in xs:
            delta[(it, opt)] = p - b
        c = statistics.median((p - b) / max(v, 4) if v < 4 else (p - b) / v for _, p, b, v in xs)
        best = (-1, None)
        for fl in (1, 2, 4):
            hit = sum(1 for _, p, b, v in xs if same(b + c * max(v, fl), p))
            best = max(best, (hit, fl))
        by_v = collections.defaultdict(collections.Counter)
        for _, p, b, v in xs:
            by_v[v][m3(p - b)] += 1
        tiered = sum(cn.most_common(1)[0][1] for cn in by_v.values())
        report.append({"option": " / ".join(opt), "instance_types": len(xs),
                       "linear_rate_per_vcpu_hour": round(c, 6), "linear_vcpu_floor": best[1],
                       "linear_reproduced_pct": round(100 * best[0] / len(xs), 1),
                       "tiered_reproduced_pct": round(100 * tiered / len(xs), 1),
                       "tiers": {v: cn.most_common(1)[0][0] for v, cn in sorted(by_v.items())}
                                if tiered > best[0] and len(by_v) <= 12 else None})
    # Composition: is the surcharge for "OS + software" the sum of the two parts?
    comp_ok = comp_n = 0
    for (it, opt), dlt in delta.items():
        os_, lic, sw = opt
        if os_ != "Linux" and sw != "NA" and lic == "No License required":
            a = delta.get((it, (os_, lic, "NA"))); b = delta.get((it, ("Linux", lic, sw)))
            if a is not None and b is not None:
                comp_n += 1; comp_ok += abs(m3(a + b) - m3(dlt)) < 1.5e-3
    return {"base_option": " / ".join(base_os), "base_instance_types": len(base), "options": report,
            "composition_check": {"rows_tested": comp_n, "surcharge_is_sum_of_parts": comp_ok,
                                  "share_pct": round(100 * comp_ok / comp_n, 1) if comp_n else None}}

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--csv"); ap.add_argument("--region", default="us-east-1")
    ap.add_argument("--family", default="Compute Instance")
    ap.add_argument("--out", help="write the full JSON report here")
    ap.add_argument("--eps", type=float, default=0.002, help="tolerated g3 error when testing a dependency (default 0.002)")
    a = ap.parse_args()
    path = a.csv
    if not path:
        path = f"aws_{a.region}.csv"
        if not os.path.exists(path):
            url = f"https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonEC2/current/{a.region}/index.csv"
            print("downloading", url, file=sys.stderr); urllib.request.urlretrieve(url, path)
    meta, rows = load(path, a.family)
    fields = [f for f in rows[0].keys() if f not in IDS | PRICE]
    product, term, constant, per_sku = split_roles(rows, "SKU", fields)
    table = [dict(v, SKU=k) for k, v in per_sku.items()]
    print(f"publication {meta.get('Publication Date')}  rows {len(rows)}  skus {len(table)}", file=sys.stderr)
    d = discover_dimensions(table, product, eps=a.eps, sku_ids=per_sku.keys())
    dims = d["dimensions"]
    rep = {
        "source": {"publication_date": meta.get("Publication Date"), "version": meta.get("Version"),
                   "region": a.region, "product_family": a.family, "eps": a.eps},
        "step1_roles": {"product_attributes": len(product), "term_attributes": term, "constant_fields": len(constant)},
        "step2_5_dimensions": {k: v for k, v in d.items() if not k.startswith("_") and k != "cardinality"},
        "dimension_cardinality": {x: d["cardinality"][x] for x in dims},
        "V1_V2_key": key_report(table, dims, "SKU"),
    }
    full, added, after = repair_key(table, dims, "SKU", avoid=set(d["roots"]) | set(d["encoded_keys"]))
    no_na = {x: {t[x] for t in table} - MISSING for x in dims}
    rep.update({
        "V1_key_repair": {"added_dimensions": added, "after": after},
        "V2_without_NA_or_blank": {"distinct_values": {x: len(v) for x, v in no_na.items()},
                                   "cartesian_product": math.prod(len(v) for v in no_na.values()),
                                   "skus_with_every_dimension_filled":
                                       sum(1 for t in table if all(t[x] not in MISSING for x in dims))},
        "sample_canonical_keys": [canonical_key(t, full) for t in table[:3]],
        "encoded_key_decoding": {r: decode_encoded_key(table, r, ch) for r, ch in d["encoded_keys"].items()},
    })
    tk, left = term_key(rows, "SKU", term, exclude={"EffectiveDate", "RelatedTo", "StartingRange", "EndingRange"})
    term_dims = [x for x in ("TermType", "LeaseContractLength", "PurchaseOption", "OfferingClass") if x in term]
    rep["step6_term_key"] = {"key": ["SKU"] + tk, "duplicate_rows_left": left,
                             "rate_code": rate_code_structure(rows),
                             "offer_term_code": offer_term_bijection(rows, term_dims)}
    rep["V3_rate_rules"] = rate_rules(rows)
    s = json.dumps(rep, indent=2, default=str)
    if a.out:
        open(a.out, "w").write(s)
    print(s)

if __name__ == "__main__":
    main()
