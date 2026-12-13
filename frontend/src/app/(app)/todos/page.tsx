import type { Metadata } from "next";
import Todos from "@/components/home/Todos";

export const metadata: Metadata = { title: "To-dos · ReelSharing" };

export default function TodosPage() {
  return <Todos />;
}
