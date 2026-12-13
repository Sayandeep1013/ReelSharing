import type { Metadata } from "next";
import AskPage from "@/components/ask/AskPage";

export const metadata: Metadata = { title: "Ask · ReelSharing" };

export default async function Ask({ searchParams }: { searchParams: Promise<Record<string, string | string[] | undefined>> }) {
  const p = await searchParams;
  const one = (v: string | string[] | undefined) => (typeof v === "string" ? v : "");
  return <AskPage chat={one(p.chat)} question={one(p.q)} noteId={one(p.note)} />;
}
