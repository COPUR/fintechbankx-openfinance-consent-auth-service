#!/usr/bin/env python3
"""Exports the consent -> account bindings the monolith's data services hold in
MongoDB, as CSV (source,consent_id,account_id), for db/backfill staging.

In enterprise-loan-management-system the bindings live only in the data
services' consent documents (the consent_authorization PostgreSQL schema has
no account table):

  open_finance_personal_financial_data.ais_consents        (AisConsentDocument)
  open_finance_business_financial_data.corporate_consents  (CorporateConsentDocument)
  open_finance_banking_metadata.metadata_consents          (MetadataConsentDocument)

Each document's _id is the consent id and accountIds the bound account ids.

Environment:
  MONGO_URI              connection string with a read-only user (required)
  MONGO_BINDING_SOURCES  comma-separated <database>.<collection> list
                         (default: the three collections above)

Usage: export_mongo_bindings.py <output.csv>
Needs pymongo. Reads with secondaryPreferred and never writes.
"""
import csv
import os
import sys

DEFAULT_SOURCES = (
    "open_finance_personal_financial_data.ais_consents,"
    "open_finance_business_financial_data.corporate_consents,"
    "open_finance_banking_metadata.metadata_consents"
)
MAX_ACCOUNT_ID_LENGTH = 64


def sources(spec):
    result = []
    for item in spec.split(","):
        item = item.strip()
        if not item:
            continue
        database, _, collection = item.partition(".")
        if not database or not collection:
            raise SystemExit("MONGO_BINDING_SOURCES entries must be <database>.<collection>: " + item)
        result.append((database, collection))
    return result


def main(argv):
    if len(argv) != 2:
        print("usage: export_mongo_bindings.py <output.csv>", file=sys.stderr)
        return 2
    uri = os.environ.get("MONGO_URI", "")
    if not uri:
        print("MONGO_URI is required (read-only user on the data services' MongoDB)", file=sys.stderr)
        return 2
    from pymongo import MongoClient, ReadPreference

    client = MongoClient(uri, read_preference=ReadPreference.SECONDARY_PREFERRED, serverSelectionTimeoutMS=10000)
    rows = 0
    rejected = 0
    with open(argv[1], "w", newline="") as out:
        writer = csv.writer(out)
        writer.writerow(["source", "consent_id", "account_id"])
        for database, collection in sources(os.environ.get("MONGO_BINDING_SOURCES", DEFAULT_SOURCES)):
            source = database + "." + collection
            cursor = client[database][collection].find({}, {"_id": 1, "accountIds": 1}).sort("_id", 1)
            for document in cursor:
                consent_id = str(document["_id"]).strip()
                for account_id in sorted(set(document.get("accountIds") or [])):
                    account_id = str(account_id).strip()
                    if not account_id or len(account_id) > MAX_ACCOUNT_ID_LENGTH:
                        rejected += 1  # reported, never truncated into a different id
                        print("rejected binding %s/%s: account id empty or longer than %d"
                              % (source, consent_id, MAX_ACCOUNT_ID_LENGTH), file=sys.stderr)
                        continue
                    writer.writerow([source, consent_id, account_id])
                    rows += 1
    print("exported %d binding(s); rejected %d" % (rows, rejected), file=sys.stderr)
    return 1 if rejected else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
