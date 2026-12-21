#!/usr/bin/env python3
"""Contract for the real Home -> Search Library resume without an account requery."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
src = (root / "app/src/main/java/com/asterion/nexus/NexusFederatedLibrarySearch.kt").read_text()
directory, results = src.split("internal fun NexusFederatedLibraryResults", 1)
assert "cloud=try{" in directory
assert "LibrarySources(NexusCloudAccess(context,false).checked().accounts.toList(),epoch)" in directory
assert 'LibrarySources(emptyList(),epoch,"Could not read connected TeraBox accounts")' in directory

lifetime = results.split("val retainedClouds=", 1)[1].split("val clouds=if", 1)[0]
assert "remember(retainedAccounts.map{it.scope},query,cloudRetry,order,metadata)" in lifetime
assert "epoch" not in lifetime
assert "val started=remember(retainedClouds){mutableSetOf<ScopedFolderSearch>()}" in lifetime
assert "if(cloudAccessCurrent)retainedClouds.forEach{if(started.add(it))it.search(query)}" in lifetime
assert "onDispose{retainedClouds.forEach{it.close()}}" in lifetime
assert "RecheckBrowseAccess(retainedClouds)" in lifetime

assert "val cloudAccessCurrent=cloudResult.epoch==epoch&&cloudResult.problem.isBlank()" in results
assert "val retainedAccounts=cloudResult.entries.filter{routes.permits(it.scope)}" in results
assert "val currentAccounts=if(cloudAccessCurrent)retainedAccounts else emptyList()" in results
assert "val clouds=if(cloudAccessCurrent)retainedClouds else emptyList()" in results
assert "val cloudPages=clouds.map" in results and "clouds.forEachIndexed" in results
assert "source.recheckAccess()&&source.rows.any" in results
assert "BrowseReconnectAction(currentAccounts)" in results
assert "LibrarySourceChoices(access.copy(cloud=if(cloudAccessCurrent)cloudResult" in results
assert '"Checking TeraBox access"' in results
print("Federated Search retains the same account pages while hiding unchecked data and actions.")
