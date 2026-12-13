"use client";

import Link from "next/link";
import { Thumb } from "@/components/NoteCover";
import { collectionLabel } from "@/lib/collections";
import type { Collection, Note } from "@/types";

/** Collections as fanned-out covers; the fan opens a little more under the pointer. */
export default function Fans({ collections, notes, limit }: { collections: Collection[]; notes: Note[]; limit?: number }) {
  const shown = [...collections].sort((a, b) => b.count - a.count).slice(0, limit ?? collections.length);
  return (
    <div className="fans">
      {shown.map((c) => {
        const inside = notes.filter((n) => (n.note_collections ?? []).some((r) => r.collection_id === c.id));
        const [first, second, third] = inside;
        return (
          <Link key={c.id} href={`/saves?collection=${encodeURIComponent(c.id)}`} className="fan" title={c.description ?? undefined}>
            <span className="f" aria-hidden="true">
              <Thumb note={second ?? first} className="a" />
              <Thumb note={third ?? first} className="c" />
              <Thumb note={first} className="" />
            </span>
            <b>{collectionLabel(c)}</b>
            <em>{c.count === 1 ? "1 save" : `${c.count} saves`}</em>
          </Link>
        );
      })}
    </div>
  );
}
