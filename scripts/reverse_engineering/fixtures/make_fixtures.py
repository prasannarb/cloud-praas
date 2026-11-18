"""Synthetic test fixtures in the documented Azure Retail Prices and GCP Cloud
Billing Catalog response schemas. Used only to unit-test the parsers offline;
no figure in the paper comes from these files."""
import json, random
random.seed(7)
# ---- Azure ----
items = []
series = {"Esv5": ("E", "s v5", 0.063, [2, 4, 8, 16, 32, 48, 64, 96], {8: [2, 4], 16: [4, 8], 32: [8, 16]}),
          "Dsv5": ("D", "s v5", 0.048, [2, 4, 8, 16, 32, 48, 64, 96], {})}
pid = 0
for s, (L, suf, per, sizes, constrained) in series.items():
    for os_ in ("Linux", "Windows"):
        pid += 1; product = f"DZH318Z0{pid:04d}"
        pname = f"Virtual Machines {s} Series" + (" Windows" if os_ == "Windows" else "")
        k = 0
        for v in sizes:
            for active in [None] + constrained.get(v, []):
                arm = f"Standard_{L}{v}{'' if active is None else '-' + str(active)}{suf.replace(' ', '_')}"
                size = f"{L}{v}{'' if active is None else '-' + str(active)}{suf}"
                meter = f"meter-{s}-{v}" if os_ == "Linux" else f"meter-{s}-{v}-{active}-win"  # Linux constrained sizes share the parent meter
                lic = 0.046 * (active or v) if os_ == "Windows" else 0
                payg = round(per * v + lic, 4)
                for offer, mult in (("", 1.0), (" Spot", 0.1), (" Low Priority", 0.2)):
                    k += 1
                    base = {"currencyCode": "USD", "tierMinimumUnits": 0.0, "armRegionName": "eastus",
                            "location": "US East", "effectiveStartDate": "2024-01-01T00:00:00Z",
                            "meterId": meter + offer.strip(), "meterName": size + offer, "productId": product,
                            "skuId": f"{product}/{k:04X}", "productName": pname, "skuName": size + offer,
                            "serviceName": "Virtual Machines", "serviceId": "DZH313Z7MMC8", "serviceFamily": "Compute",
                            "unitOfMeasure": "1 Hour", "isPrimaryMeterRegion": True, "armSkuName": arm}
                    p = round(payg * mult, 4)
                    items.append(dict(base, type="Consumption", retailPrice=p, unitPrice=p,
                                      savingsPlan=[{"unitPrice": round(p * .65, 4), "retailPrice": round(p * .65, 4), "term": "1 Year"},
                                                   {"unitPrice": round(p * .45, 4), "retailPrice": round(p * .45, 4), "term": "3 Years"}] if not offer and os_ == "Linux" else None))
                    if not offer and os_ == "Linux":
                        for yrs, f in ((1, .6), (3, .4)):
                            items.append(dict(base, type="Reservation", reservationTerm=f"{yrs} Year" + ("s" if yrs > 1 else ""),
                                              retailPrice=round(p * f * 8760 * yrs, 2), unitPrice=round(p * f * 8760 * yrs, 2),
                                              unitOfMeasure="1 Hour"))
json.dump(items, open("azure_fixture.json", "w"))
# ---- GCP ----
skus = []
def money(x):
    units = int(x); nanos = int(round((x - units) * 1e9)); return {"currencyCode": "USD", "units": str(units), "nanos": nanos}
fam = {"N2": (0.031611, 0.004237), "N2D": (0.027502, 0.003686), "E2": (0.021811, 0.002923), "C3": (0.03398, 0.00455)}
n = 0
for s, (core, ram) in fam.items():
    for usage, mult, prefix in (("OnDemand", 1, ""), ("Preemptible", .3, "Spot Preemptible "), ("Commit1Yr", .63, "Commitment v1: "), ("Commit3Yr", .45, "Commitment v1: ")):
        for kind, rate, unit in (("Core", core, "h"), ("Ram", ram, "GiBy.h")):
            for custom in ("", "Custom "):
                if usage.startswith("Commit") and custom:
                    continue
                n += 1
                name = f"{prefix}{s} {custom}Instance {kind} running in Americas" if not usage.startswith("Commit") \
                    else f"{prefix}{s} {'Cpu' if kind == 'Core' else 'Ram'} in Americas for {'1' if usage == 'Commit1Yr' else '3'} Year"
                skus.append({"name": f"services/6F81-5844-456A/skus/{n:04X}-{n:04X}-{n:04X}", "skuId": f"{n:04X}-{n:04X}-{n:04X}",
                             "description": name,
                             "category": {"serviceDisplayName": "Compute Engine", "resourceFamily": "Compute",
                                          "resourceGroup": ("CPU" if kind == "Core" else "RAM") if s != "E2" or custom else s + "Standard" if False else ("CPU" if kind == "Core" else "RAM"),
                                          "usageType": usage},
                             "serviceRegions": ["us-east1", "us-east4", "us-central1"],
                             "pricingInfo": [{"pricingExpression": {"usageUnit": unit, "tieredRates": [{"startUsageAmount": 0, "unitPrice": money(rate * mult * (1.05 if custom else 1))}]}}],
                             "geoTaxonomy": {"type": "MULTI_REGIONAL", "regions": ["us-east1", "us-east4", "us-central1"]}})
# one orphan component (core without ram) to show the completeness check firing
skus.append({"name": "services/x/skus/FFFF", "skuId": "FFFF-FFFF-FFFF", "description": "C3D Instance Core running in Americas",
             "category": {"serviceDisplayName": "Compute Engine", "resourceFamily": "Compute", "resourceGroup": "CPU", "usageType": "OnDemand"},
             "serviceRegions": ["us-east1"], "pricingInfo": [{"pricingExpression": {"usageUnit": "h", "tieredRates": [{"startUsageAmount": 0, "unitPrice": money(0.0299)}]}}],
             "geoTaxonomy": {"type": "REGIONAL", "regions": ["us-east1"]}})
json.dump(skus, open("gcp_fixture.json", "w"))
print(len(items), len(skus))
