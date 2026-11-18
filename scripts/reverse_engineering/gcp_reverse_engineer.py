#!/usr/bin/env python3
"""gcp_reverse_engineer.py: recover pricing dimensions, SKU keys and rate rules
from the public Google Cloud Billing Catalog API (Compute Engine). Standard
library only. The API needs a free API key (no billing account):
  https://cloud.google.com/billing/docs/how-to/get-pricing-information-api

Usage
  GCP_API_KEY=... python3 gcp_reverse_engineer.py --region us-east1 --save gcp_skus.json
  GCP_ACCESS_TOKEN=$(gcloud auth print-access-token) python3 gcp_reverse_engineer.py ...   # OAuth instead of a key
  python3 gcp_reverse_engineer.py --json gcp_skus.json --region us-east1   # offline
Prices change; cite the run date the script prints.
"""
import argparse, datetime, os, sys, urllib.request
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
# GCP-specific parsing and validation
# ---------------------------------------------------------------------------
SERVICE = "services/6F81-5844-456A"          # Compute Engine
API = "https://cloudbilling.googleapis.com/v1/"

def fetch(key=None, token=None, project=None):
    url = f"{API}{SERVICE}/skus?pageSize=5000" + (f"&key={key}" if key else "")
    headers = {}
    if token:
        headers["Authorization"] = f"Bearer {token}"
        if project:
            headers["x-goog-user-project"] = project
    skus, tok = [], None
    while True:
        req = urllib.request.Request(url + (f"&pageToken={tok}" if tok else ""), headers=headers)
        with urllib.request.urlopen(req, timeout=120) as r:
            page = json.load(r)
        skus += page.get("skus", []); tok = page.get("nextPageToken")
        if not tok:
            return skus

def unit_price(s):
    """First tier of the latest pricing expression, in dollars."""
    try:
        r = s["pricingInfo"][-1]["pricingExpression"]["tieredRates"][-1]["unitPrice"]
        return int(r.get("units") or 0) + r.get("nanos", 0) / 1e9
    except (KeyError, IndexError):
        return None

DESC = re.compile(r"^(?P<offer>Spot Preemptible |Preemptible |Commitment v\d: )?"
                  r"(?P<series>.+?) (?P<custom>Custom )?(?P<sole>Sole Tenancy )?(?:Instance )?"
                  r"(?P<resource>Core|Cpu|Ram)\b(?: running)? in (?P<geo>.+?)(?: for (?P<years>\d) Years?)?$")

def parse(s):
    """Folded dimensions recovered from the free-text description (step 7)."""
    d = s.get("description", "")
    m = DESC.match(d)
    cat = s.get("category", {})
    rec = {"skuId": s["skuId"], "description": d,
           "resourceGroup": cat.get("resourceGroup", ""), "usageType": cat.get("usageType", ""),
           "geoType": (s.get("geoTaxonomy") or {}).get("type", ""),
           "usageUnit": (s.get("pricingInfo") or [{}])[-1].get("pricingExpression", {}).get("usageUnit", ""),
           "price": unit_price(s), "parsed": bool(m)}
    if m:
        # Drop the CPU vendor ("N2D AMD" -> "N2D") so the series matches the shape name, as Gcp.kt does.
        series = re.sub(r" (AMD|Arm|Intel)\b", "", m["series"])
        rec.update({"series": series, "custom": "Custom" if m["custom"] else "Predefined",
                    "sole_tenancy": "Sole tenancy" if m["sole"] else "Shared",
                    "resource": "vCPU" if m["resource"] in ("Core", "Cpu") else "Memory",
                    "geo": m["geo"]})
    return rec

def completeness(recs):
    """V3a: a machine price is vCPU rate x vCPUs + memory rate x GiB, so every
    priced vCPU component needs a memory component with the same other dimensions.
    An orphan is a SKU that can never appear on a machine's bill."""
    g = collections.defaultdict(set)
    for r in recs:
        if r["parsed"]:
            g[(r["series"], r["custom"], r["sole_tenancy"], r["usageType"], r["geo"])].add(r["resource"])
    orphans = [" / ".join(k) + " has only " + next(iter(v)) for k, v in g.items() if len(v) == 1]
    return {"component_groups": len(g), "complete": len(g) - len(orphans), "orphans": orphans[:10]}

def compile_shapes(recs, shapes):
    """V3b: compile machine prices from component SKUs: price = v * core + m * ram."""
    rate = {}
    for r in recs:
        if r["parsed"] and r["custom"] == "Predefined" and r["sole_tenancy"] == "Shared" and r["price"] is not None:
            rate[(r["series"], r["usageType"], r["resource"])] = r["price"]
    out = {}
    for name, (v, m) in shapes.items():
        series = name.split("-")[0].upper()
        for usage in ("OnDemand", "Preemptible", "Commit1Yr", "Commit3Yr"):
            c, ram = rate.get((series, usage, "vCPU")), rate.get((series, usage, "Memory"))
            if c is not None and ram is not None:
                out[f"{name} {usage}"] = round(v * c + m * ram, 6)
    return out

SHAPES = {"n2-standard-4": (4, 16), "n2d-standard-8": (8, 32), "e2-standard-4": (4, 16), "c3-standard-8": (8, 32)}

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--region", default="us-east1"); ap.add_argument("--json"); ap.add_argument("--save")
    ap.add_argument("--out")
    a = ap.parse_args()
    skus = json.load(open(a.json)) if a.json else fetch(os.environ.get("GCP_API_KEY"), os.environ.get("GCP_ACCESS_TOKEN"), os.environ.get("GCP_QUOTA_PROJECT"))
    if a.save:
        json.dump(skus, open(a.save, "w"))
    mine = [s for s in skus if a.region in s.get("serviceRegions", [])
            and s.get("category", {}).get("resourceFamily") == "Compute"]
    recs = [parse(s) for s in mine]
    # GCP has one price row per SKU, so every field is a product attribute.
    fields = ["resourceGroup", "usageType", "geoType", "usageUnit"]
    product, term, constant, per_sku = split_roles(recs, "skuId", fields + ["description"])
    table = [dict(v, skuId=k) for k, v in per_sku.items()]
    d = discover_dimensions(table, [f for f in product if f != "description"])
    hidden = token_features(table, "description", d["dimensions"])
    parsed = [r for r in recs if r["parsed"]]
    dims = ["series", "resource", "usageType", "custom", "sole_tenancy", "geo"]
    rep = {
        "source": {"api": API + SERVICE + "/skus", "region": a.region,
                   "run_date_utc": datetime.datetime.now(datetime.timezone.utc).isoformat(timespec="seconds"),
                   "input": os.path.basename(a.json) if a.json else "live API",
                   "skus_all_regions": len(skus), "compute_skus_in_region": len(mine)},
        "step1_roles": {"product_attributes": product, "term_attributes": term, "constant_fields": constant},
        "step2_5_dimensions": {k: v for k, v in d.items() if not k.startswith("_") and k != "cardinality"},
        "step7_folded_dimensions_in_description": hidden[:15],
        "description_parse_rate_pct": round(100 * len(parsed) / len(recs), 1) if recs else None,
        "unparsed_examples": [r["description"] for r in recs if not r["parsed"]][:8],
        "V1_V2_key": key_report(parsed, dims, "skuId"),
        "V1_key_repair": dict(zip(("dimensions", "added_dimensions", "after"), repair_key(parsed, dims, "skuId", avoid=("description", "price", "parsed")))),
        "sample_canonical_keys": [canonical_key(r, dims) for r in parsed[:3]],
        "V3a_component_completeness": completeness(recs),
        "V3b_compiled_machine_prices": compile_shapes(recs, SHAPES),
    }
    s = json.dumps(rep, indent=2, default=str)
    if a.out:
        open(a.out, "w").write(s)
    print(s)

if __name__ == "__main__":
    main()
