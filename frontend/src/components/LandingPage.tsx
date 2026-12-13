"use client";

import { useEffect, useState } from "react";
import { toast } from "sonner";
import {
  Bell, Camera, Check, ChefHat, Dumbbell, House, LayoutGrid, MapPin, Menu, MessageCircle, Search, Shuffle,
  Smartphone, Sparkles, UserRound, X,
} from "lucide-react";
import { ANDROID_APP_URL, GoogleG, Wordmark } from "@/components/Brand";
import ThemeSwitch from "@/components/ThemeSwitch";
import { signInWithGoogle } from "@/lib/auth";

// Example saves for people who aren't signed in. Drawn, so no one's reel is ever shown in public.
const EXAMPLES = [
  { title: "10-minute garlic noodles", Icon: ChefHat, a: "#C8452B", b: "#FFD9A0" },
  { title: "Two days in Hampi", Icon: MapPin, a: "#2C6E63", b: "#F4E3B5" },
  { title: "Fix a stiff neck at your desk", Icon: Dumbbell, a: "#3B4FA3", b: "#FFC7B0" },
  { title: "Make any photo look like film", Icon: Camera, a: "#8A5A1C", b: "#FBE7C6" },
];

function Shot({ i }: { i: number }) {
  const { Icon, a, b } = EXAMPLES[i];
  return (
    <div className="shot" style={{ "--a": a, "--b": b } as React.CSSProperties}>
      <Icon aria-hidden="true" />
    </div>
  );
}

/** The app icon's film strip, long enough to hang from the top of the page. */
function LongStrip() {
  return (
    <div className="long" aria-hidden="true">
      <div className="run">{[3, 2, 1, 0].map((i) => <div key={i} className="win"><Shot i={i} /></div>)}</div>
      <svg viewBox="0 0 200 64" preserveAspectRatio="none">
        <path d="M0 -1H200V52C200 63 190 67 181 60L108 8C103 4 97 4 92 8L19 60C10 67 0 63 0 52Z" fill="var(--signal)" />
      </svg>
    </div>
  );
}

/** A drawn phone showing the app's Home with the example saves. */
function Phone() {
  return (
    <div className="mini" role="img" aria-label="The ReelSharing app on a phone: a pile of saves with buttons for not now, remind me, done and shuffle">
      <div className="mt">
        <Wordmark size={21} />
        <Search className="size-5" aria-hidden="true" />
        <Menu className="size-5" aria-hidden="true" />
      </div>
      <p>12 things to try</p>
      <div className="pile">
        {[2, 1, 0].map((i) => <div key={i}><Shot i={i} /><b>{EXAMPLES[i].title}</b></div>)}
      </div>
      <div className="dots">
        {[X, Bell, Check, Shuffle].map((Icon, i) => <i key={i} className={i === 2 ? "on" : ""}><Icon className="size-5" aria-hidden="true" /></i>)}
      </div>
      <div className="mn">
        {[House, LayoutGrid, MessageCircle, UserRound].map((Icon, i) => <i key={i} className={i === 0 ? "on" : ""}><Icon className="size-5" aria-hidden="true" /></i>)}
      </div>
    </div>
  );
}

const HOW = [
  { Icon: Smartphone, title: "Share it", text: "Send any reel, short or post to ReelSharing, or paste its link here." },
  { Icon: Sparkles, title: "It gets read", text: "You get a summary, the words spoken, key moments and a few things to try." },
  { Icon: MessageCircle, title: "Ask for it", text: "Ask in your own words and keep asking. Earlier chats are there on every device." },
];

export default function LandingPage({ failed = false }: { failed?: boolean }) {
  const [loading, setLoading] = useState(false);

  useEffect(() => {
    if (!failed) return;
    // After the toaster (later in the page) has started listening.
    const t = window.setTimeout(() => toast.error("Signing in didn’t finish. Try again."), 0);
    return () => window.clearTimeout(t);
  }, [failed]);

  async function signIn() {
    setLoading(true);
    const error = await signInWithGoogle();
    if (error) {
      toast.error(`Couldn’t sign in: ${error}`);
      setLoading(false);
    }
  }

  return (
    <div className="front">
      <header>
        <Wordmark />
        <ThemeSwitch />
        <button type="button" onClick={signIn} disabled={loading} className="font-semibold px-1.5 py-2.5">
          {loading ? "Opening Google…" : "Sign in"}
        </button>
      </header>

      <section className="hero">
        <div>
          <h1>Save the reel. Keep what’s in it.</h1>
          <p>Share a video and keep scrolling. ReelSharing watches it, writes down what matters, and tells you what to do with it.</p>
          <div className="both">
            <a className="cta" href={ANDROID_APP_URL} target="_blank" rel="noopener noreferrer">
              <Smartphone className="size-5" aria-hidden="true" />Get the Android app
            </a>
            <button type="button" className="google" onClick={signIn} disabled={loading}>
              <GoogleG />Continue with Google
            </button>
          </div>
        </div>
        <div className="stage">
          <LongStrip />
          <Phone />
        </div>
      </section>

      <section className="how" aria-label="How it works">
        {HOW.map(({ Icon, title, text }) => (
          <div key={title}>
            <Icon aria-hidden="true" />
            <h3>{title}</h3>
            <p>{text}</p>
          </div>
        ))}
      </section>
    </div>
  );
}
