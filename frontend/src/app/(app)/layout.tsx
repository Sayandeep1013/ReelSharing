import { redirect } from "next/navigation";
import { createClient } from "@/lib/supabase/server";
import { VaultProvider } from "@/lib/vault";
import AppShell from "@/components/shell/AppShell";

// Every signed-in page shares this layout, so the saves are loaded once and stay loaded while
// moving between Home, Saves, Ask and the rest.
export default async function AppLayout({ children }: { children: React.ReactNode }) {
  const supabase = await createClient();
  const { data: { user } } = await supabase.auth.getUser();
  if (!user) redirect("/");

  return (
    <VaultProvider user={user}>
      <AppShell>{children}</AppShell>
    </VaultProvider>
  );
}
