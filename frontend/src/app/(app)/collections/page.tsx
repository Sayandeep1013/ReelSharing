import type { Metadata } from "next";
import Collections from "@/components/home/Collections";

export const metadata: Metadata = { title: "Collections · ReelSharing" };

export default function CollectionsPage() {
  return <Collections />;
}
