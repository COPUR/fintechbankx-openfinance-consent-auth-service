#!/usr/bin/env python3
"""Seeds the data services' consent collections with the shapes of the
monolith's AisConsentDocument, CorporateConsentDocument and
MetadataConsentDocument, for scripts/migration/verify-backfill.sh.

Usage: MONGO_URI=... mongo_fixture.py initial|disagree
"""
import os
import sys
from datetime import datetime, timezone

from pymongo import MongoClient

EXPIRY = datetime(2027, 9, 2, 9, 0, tzinfo=timezone.utc)


def main(phase):
    client = MongoClient(os.environ["MONGO_URI"], serverSelectionTimeoutMS=10000)
    pfd = client["open_finance_personal_financial_data"]["ais_consents"]
    bfd = client["open_finance_business_financial_data"]["corporate_consents"]
    bm = client["open_finance_banking_metadata"]["metadata_consents"]
    if phase == "initial":
        for collection in (pfd, bfd, bm):
            collection.delete_many({})
        # Same consent in two services with the same accounts: agreed binding.
        pfd.insert_one({"_id": "CONS-AUTHORIZED", "tppId": "TPP-001", "psuId": "CUST-100",
                        "scopes": ["ReadAccounts", "ReadTransactions"],
                        "accountIds": ["ACC-100-2", "ACC-100-1"], "expiresAt": EXPIRY})
        bm.insert_one({"_id": "CONS-AUTHORIZED", "tppId": "TPP-001",
                       "scopes": ["ReadTransactions"], "accountIds": ["ACC-100-1", "ACC-100-2"], "expiresAt": EXPIRY})
        pfd.insert_one({"_id": "CONS-PENDING", "tppId": "TPP-001", "psuId": "CUST-100",
                        "scopes": ["ReadAccounts"], "accountIds": ["ACC-100-1"], "expiresAt": EXPIRY})
        bfd.insert_one({"_id": "CONS-REVOKED", "tppId": "TPP-002", "corporateId": "CORP-1", "entitlement": "VIEW",
                        "scopes": ["ReadAccounts"], "accountIds": ["ACC-200-1"], "expiresAt": EXPIRY})
        # Corporate entitlements of every kind: none of them is carried into full_balances_granted
        # (decision 4), so every migrated consent, CONS-CORP-FULL included, stays false.
        bfd.insert_one({"_id": "CONS-PENDING", "tppId": "TPP-001", "corporateId": "CORP-1", "entitlement": " full ",
                        "scopes": ["ReadAccounts", "ReadBalances"], "accountIds": ["ACC-100-1"], "expiresAt": EXPIRY})
        bfd.insert_one({"_id": "CONS-CORP-FULL", "tppId": "TPP-004", "corporateId": "CORP-4", "entitlement": "FULL",
                        "scopes": ["ReadAccounts", "ReadBalances"], "accountIds": ["ACC-400-2"], "expiresAt": EXPIRY})
        bfd.insert_one({"_id": "CONS-CORP-RESTRICTED", "tppId": "TPP-004", "corporateId": "CORP-4",
                        "entitlement": " restricted\t", "scopes": ["ReadAccounts", "ReadBalances"],
                        "accountIds": ["ACC-400-3"], "expiresAt": EXPIRY})
        bfd.insert_one({"_id": "CONS-CORP-BLANK", "tppId": "TPP-004", "corporateId": "CORP-4", "entitlement": "  ",
                        "scopes": ["ReadAccounts", "ReadBalances"], "accountIds": ["ACC-400-1"], "expiresAt": EXPIRY})
        # A binding for a consent the monolith's consent schema does not know.
        pfd.insert_one({"_id": "CONS-ORPHAN", "tppId": "TPP-009", "psuId": "CUST-900",
                        "scopes": ["ReadAccounts"], "accountIds": ["ACC-900-1"], "expiresAt": EXPIRY})
    elif phase == "disagree":
        pfd.insert_one({"_id": "CONS-DISAGREE", "tppId": "TPP-003", "psuId": "CUST-300",
                        "scopes": ["ReadAccounts"], "accountIds": ["ACC-300-1"], "expiresAt": EXPIRY})
        bm.insert_one({"_id": "CONS-DISAGREE", "tppId": "TPP-003",
                       "scopes": ["ReadAccounts"], "accountIds": ["ACC-300-1", "ACC-999-9"], "expiresAt": EXPIRY})
    else:
        raise SystemExit("unknown phase " + phase)


if __name__ == "__main__":
    main(sys.argv[1])
