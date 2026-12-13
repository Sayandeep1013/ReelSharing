import type { Metadata } from "next";
import AiKeysSettings from "@/components/AiKeysSettings";

export const metadata: Metadata = { title: "AI keys · ReelSharing" };

export default function AiKeysPage() {
  return <AiKeysSettings />;
}
