"""Cross-region and reserved-term checks on the public AWS EC2 lists (same version, three regions)."""
import argparse, csv, collections, statistics, sys, json, os
from decimal import Decimal

# Paths default to folders in the repository. Download the three regional lists of version
# 20261107002852 from https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonEC2/20261107002852/<region>/index.csv
REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ap = argparse.ArgumentParser(description=__doc__)
ap.add_argument('--us-east-1', dest='us_east_1', default=os.path.join(REPO, 'data', 'aws', 'us-east-1.csv'))
ap.add_argument('--us-west-2', dest='us_west_2', default=os.path.join(REPO, 'data', 'aws', 'us-west-2.csv'))
ap.add_argument('--eu-west-1', dest='eu_west_1', default=os.path.join(REPO, 'data', 'aws', 'eu-west-1.csv'))
ap.add_argument('--out', default=os.path.join(REPO, 'results', 'cross_region.json'))
args = ap.parse_args()
FILES = {'us-east-1': args.us_east_1, 'us-west-2': args.us_west_2, 'eu-west-1': args.eu_west_1}

def load(path):
    od, ri = {}, collections.defaultdict(dict)
    vcpu = {}
    with open(path, newline='') as f:
        for _ in range(5): next(f)
        r = csv.reader(f); h = next(r); ix = {k: i for i, k in enumerate(h)}
        g = lambda row, k: row[ix[k]]
        for row in r:
            if g(row, 'Product Family') != 'Compute Instance': continue
            it = g(row, 'Instance Type')
            key = (it, g(row, 'Tenancy'), g(row, 'CapacityStatus'), g(row, 'Operating System'), g(row, 'Pre Installed S/W'), g(row, 'License Model'))
            try: vcpu[it] = int(g(row, 'vCPU'))
            except ValueError: pass
            p = Decimal(g(row, 'PricePerUnit') or '0')
            if g(row, 'TermType') == 'OnDemand' and g(row, 'Unit') == 'Hrs':
                od[key] = p
            elif g(row, 'TermType') == 'Reserved':
                term = (g(row, 'LeaseContractLength'), g(row, 'PurchaseOption'), g(row, 'OfferingClass'))
                ri[key].setdefault(term, {})[g(row, 'Unit')] = p
    return od, ri, vcpu

data = {r: load(p) for r, p in FILES.items()}
out = {}
east_od, east_ri, vcpu = data['us-east-1']
BASE = ('Linux', 'NA', 'No License required')

# Cross-region: base price ratio per family, and how add-ons move.
for reg in ('us-west-2', 'eu-west-1'):
    od = data[reg][0]
    common = [k for k in od if k in east_od and east_od[k] > 0]
    fam_ratio = collections.defaultdict(set)
    for k in common:
        if k[3:] == BASE and k[1] == 'Shared' and k[2] == 'Used':
            fam_ratio[k[0].split('.')[0]].add(round(od[k] / east_od[k], 4))
    one_ratio = sum(1 for v in fam_ratio.values() if len(v) == 1)
    # add-on behaviour for option rows: delta same as east (additive, region-independent), or delta scaled by base ratio
    same_delta = scaled = other = 0
    for k in common:
        if k[3:] == BASE: continue
        b = k[:3] + BASE
        if b not in od or b not in east_od or east_od[b] == 0: continue
        de, dr = east_od[k] - east_od[b], od[k] - od[b]
        ratio = od[b] / east_od[b]
        if dr == de: same_delta += 1
        elif abs(dr - de * ratio) <= Decimal('0.0001'): scaled += 1
        else: other += 1
    keys_e = {k for k in east_od}; keys_r = set(od)
    out[reg] = {
        'on_demand_keys': len(od), 'common_with_us_east_1': len(common),
        'only_us_east_1': len(keys_e - keys_r), 'only_here': len(keys_r - keys_e),
        'families_compared': len(fam_ratio), 'families_with_one_base_ratio': one_ratio,
        'median_family_ratio': float(statistics.median([min(v) for v in fam_ratio.values()])) if fam_ratio else None,
        'option_rows_compared': same_delta + scaled + other,
        'option_addon_same_dollars_as_us_east_1': same_delta,
        'option_addon_scaled_by_base_ratio': scaled, 'option_addon_other': other,
    }

# Reserved terms in us-east-1: term completeness (S2 on real data) and discount regularity.
viol = collections.Counter(); configs = 0; terms = 0
disc = collections.defaultdict(list)
for key, tmap in east_ri.items():
    configs += 1
    for term, units in tmap.items():
        terms += 1
        hrs, up = units.get('Hrs'), units.get('Quantity')
        length, option, cls = term
        if option == 'No Upfront' and (hrs is None or hrs == 0 or (up or 0) != 0): viol['No Upfront'] += 1
        if option == 'All Upfront' and (up is None or up == 0 or (hrs or 0) != 0): viol['All Upfront'] += 1
        if option == 'Partial Upfront' and (up is None or hrs is None or up == 0 or hrs == 0): viol['Partial Upfront'] += 1
        if key in east_od and east_od[key] > 0 and key[1] == 'Shared' and key[3:] == BASE:
            years = 1 if length.startswith('1') else 3
            eff = (hrs or 0) + (up or 0) / (Decimal(8760) * years)
            disc[term].append(float(1 - eff / east_od[key]))
od_with_ri = sum(1 for k in east_od if k in east_ri)
out['reserved_us_east_1'] = {
    'configurations_with_reserved_terms': configs, 'term_offers': terms,
    'term_completeness_violations': dict(viol),
    'on_demand_keys_that_also_have_reserved_terms': od_with_ri,
    'linux_shared_discount_by_term': {' / '.join(t): {'n': len(v), 'median': round(statistics.median(v), 3),
        'p10': round(sorted(v)[len(v) // 10], 3), 'p90': round(sorted(v)[9 * len(v) // 10], 3)} for t, v in sorted(disc.items())},
}
print(json.dumps(out, indent=1))
with open(args.out, 'w') as f:
    json.dump(out, f, indent=1)
