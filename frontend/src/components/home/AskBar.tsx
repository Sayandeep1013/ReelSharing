"use client";

import { useState } from "react";
import { useRouter } from "next/navigation";
import { ArrowUp, MessageCircle } from "lucide-react";

/** "Ask your saves": typing here starts a new chat on the Ask page. */
export default function AskBar({ className = "" }: { className?: string }) {
  const router = useRouter();
  const [text, setText] = useState("");
  return (
    <form className={`say ${className}`} onSubmit={(e) => {
      e.preventDefault();
      const q = text.trim();
      router.push(q ? `/ask?q=${encodeURIComponent(q)}` : "/ask");
    }}>
      <MessageCircle className="size-5 flex-none" aria-hidden="true" />
      <input value={text} onChange={(e) => setText(e.target.value)} placeholder="Ask your saves" aria-label="Ask your saves" maxLength={2000} />
      <button type="submit" className="send" aria-label="Ask"><ArrowUp className="size-5" aria-hidden="true" /></button>
    </form>
  );
}
