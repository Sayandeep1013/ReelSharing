"use client";

import { useRouter } from "next/navigation";
import CollectionsBar from "@/components/CollectionsBar";
import { isReady, useVault } from "@/lib/vault";
import Fans from "./Fans";

/** Every collection as a fan of covers, and the tools to tidy them (edit, plain-words commands). */
export default function Collections() {
  const v = useVault();
  const router = useRouter();
  const hasSaves = (v.recap?.totals.ready ?? 0) > 0 || v.notes.some(isReady);

  return (
    <div>
      <h1 className="text-[46px] mb-6">Collections</h1>
      {v.collections.length > 0 && <div className="mb-10"><Fans collections={v.collections} notes={v.notes} /></div>}
      {v.token && !(v.collectionsFailed && !v.collectionsLoaded) && (
        <CollectionsBar
          token={v.token}
          collections={v.collections}
          loaded={v.collectionsLoaded}
          selectedId=""
          onSelect={(id) => router.push(id ? `/saves?collection=${encodeURIComponent(id)}` : "/saves")}
          onCollectionsChange={v.changeCollections}
          reloadCollections={v.refreshCollections}
          reloadNotes={() => v.refreshNotes(true)}
          hasSaves={hasSaves}
          aiMode={v.ai?.mode ?? null}
          showChips={false}
        />
      )}
      {v.collectionsFailed && !v.collectionsLoaded && (
        <p className="text-dim">Couldn’t load your collections. <button type="button" className="text-link font-semibold" onClick={v.refreshCollections}>Try again</button></p>
      )}
    </div>
  );
}
