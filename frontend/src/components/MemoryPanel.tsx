"use client";

import Link from "next/link";
import { formatDistanceToNow } from "date-fns";
import { toast } from "sonner";
import { Bell, Check, History, ListTodo, Sparkles } from "lucide-react";
import { updateAction } from "@/lib/api";
import { intentLabel } from "@/lib/memory";
import type { MemoryCard, Recap } from "@/types";

interface Props {
  token: string;
  recap: Recap;
  onChanged: () => void;
}

function MiniCard({ card, hint }: { card: MemoryCard; hint?: string }) {
  const intent = intentLabel(card.intent);
  return (
    <Link href={`/note/${card.id}`}
      className="flex gap-3 items-center p-2 border-2 border-[#1C1C1C] bg-[#F0EDE6] hover:bg-white transition-colors min-w-0">
      <div className="h-12 w-12 shrink-0 border-2 border-[#1C1C1C] bg-[#D8D3CA] overflow-hidden">
        {card.thumbnail_url && (
          // eslint-disable-next-line @next/next/no-img-element
          <img src={card.thumbnail_url} alt="" className="h-full w-full object-cover" referrerPolicy="no-referrer" />
        )}
      </div>
      <div className="min-w-0">
        <p className="text-xs font-black uppercase leading-tight line-clamp-2">{card.title}</p>
        <p className="text-[10px] font-bold uppercase tracking-wider text-[#8A8580] mt-0.5">
          {[intent, card.category, hint].filter(Boolean).join(" · ")}
        </p>
      </div>
    </Link>
  );
}

function Column({ icon, title, children, empty }: {
  icon: React.ReactNode; title: string; children: React.ReactNode[]; empty: string;
}) {
  return (
    <div className="space-y-2 min-w-0">
      <h3 className="flex items-center gap-1.5 text-[10px] font-black uppercase tracking-widest text-[#1C1C1C]">
        {icon}{title}
      </h3>
      {children.length ? children : <p className="text-xs text-[#8A8580]">{empty}</p>}
    </div>
  );
}

export default function MemoryPanel({ token, recap, onChanged }: Props) {
  async function complete(noteId: string, actionId: string) {
    try {
      await updateAction(token, noteId, actionId, { done: true });
      toast.success("Nice — marked as done");
      onChanged();
    } catch (err: unknown) {
      toast.error(err instanceof Error ? err.message : "Couldn't update that");
    }
  }

  const since = recap.since ? formatDistanceToNow(new Date(recap.since), { addSuffix: true }) : null;
  const { totals, interests } = recap;

  return (
    <section className="border-2 border-[#1C1C1C] bg-[#E8E4DC] shadow-[5px_5px_0px_#1C1C1C]" aria-label="Your memory">
      <div className="p-5 border-b-2 border-[#1C1C1C] space-y-3">
        <div className="flex items-center gap-2 text-[10px] font-black uppercase tracking-widest text-[#E85234]">
          <Sparkles className="h-3.5 w-3.5" />
          {recap.first_visit ? "Welcome" : `Welcome back${since ? ` · last visit ${since}` : ""}`}
        </div>
        <p className="text-lg sm:text-xl font-black leading-snug">{recap.headline}</p>
        <div className="flex flex-wrap gap-2 text-[10px] font-black uppercase tracking-wider">
          <span className="px-2 py-1 border-2 border-[#1C1C1C] bg-[#F0EDE6]">{totals.ready} saved</span>
          <span className="px-2 py-1 border-2 border-[#1C1C1C] bg-[#F0EDE6]">{totals.unopened} unopened</span>
          <span className="px-2 py-1 border-2 border-[#1C1C1C] bg-[#F0EDE6]">{totals.open_actions} to do</span>
          <span className="px-2 py-1 border-2 border-[#1C1C1C] bg-[#F0EDE6]">{totals.completed} done</span>
          {totals.processing > 0 && <span className="px-2 py-1 border-2 border-[#1C1C1C] bg-[#FFD60A]">{totals.processing} processing</span>}
          {recap.backfilling > 0 && (
            <span className="px-2 py-1 border-2 border-dashed border-[#1C1C1C]">
              Building memory for {recap.backfilling} older save{recap.backfilling === 1 ? "" : "s"}…
            </span>
          )}
        </div>
        {interests.recent_categories.length > 0 && (
          <p className="text-xs text-[#6B6560]">
            Lately you&apos;re into{" "}
            {interests.recent_categories.map((c, i) => (
              <span key={c.name}>
                {i > 0 && (i === interests.recent_categories.length - 1 ? " and " : ", ")}
                <strong className="text-[#1C1C1C]">{c.name}</strong> ({c.count})
              </span>
            ))}
            .
          </p>
        )}
      </div>

      <div className="grid gap-5 p-5 md:grid-cols-3">
        <Column icon={<History className="h-3.5 w-3.5" />}
          title={recap.first_visit ? "Latest saves" : "Since your last visit"}
          empty="Nothing new. Share a reel to ReelSharing from your phone.">
          {recap.new_saves.slice(0, 4).map((card) => (
            <MiniCard key={card.id} card={card}
              hint={card.status === "done" ? undefined : card.status === "failed" ? "failed" : "processing"} />
          ))}
        </Column>

        <Column icon={<ListTodo className="h-3.5 w-3.5" />} title="What to do with them"
          empty="No open to-dos. Add one on any note.">
          {[
            ...recap.due_reminders.slice(0, 2).map((card) => (
              <div key={`due-${card.id}`} className="flex items-start gap-2">
                <Bell className="h-4 w-4 mt-3 shrink-0 text-[#E85234]" />
                <div className="flex-1 min-w-0"><MiniCard card={card} hint="reminder due" /></div>
              </div>
            )),
            ...recap.open_actions.slice(0, 5).map(({ note, action }) => (
              <div key={`${note.id}-${action.id}`} className="flex items-start gap-2 p-2 border-2 border-[#1C1C1C] bg-[#F0EDE6]">
                <button type="button" onClick={() => complete(note.id, action.id)} title="Mark done"
                  className="mt-0.5 h-5 w-5 shrink-0 border-2 border-[#1C1C1C] bg-white hover:bg-[#C6FF3D] flex items-center justify-center">
                  <Check className="h-3 w-3 opacity-0 hover:opacity-100" />
                </button>
                <div className="min-w-0">
                  <p className="text-sm font-bold leading-snug">{action.text}</p>
                  <Link href={`/note/${note.id}`} className="text-[10px] font-black uppercase tracking-wider text-[#8A8580] hover:text-[#E85234] line-clamp-1">
                    {note.title}
                  </Link>
                </div>
              </div>
            )),
          ]}
        </Column>

        <Column icon={<Sparkles className="h-3.5 w-3.5" />} title="Rediscover"
          empty="You've opened everything you saved. Nice.">
          {recap.resurface.map((card) => (
            <MiniCard key={card.id} card={card}
              hint={`saved ${formatDistanceToNow(new Date(card.created_at), { addSuffix: true })}, never opened`} />
          ))}
        </Column>
      </div>
    </section>
  );
}
