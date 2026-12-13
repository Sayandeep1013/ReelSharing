import type { Metadata } from "next";
import Saves from "@/components/saves/Saves";

export const metadata: Metadata = { title: "Saves · ReelSharing" };

export default async function SavesPage({ searchParams }: { searchParams: Promise<{ collection?: string }> }) {
  const { collection } = await searchParams;
  return <Saves collection={typeof collection === "string" ? collection : ""} />;
}
