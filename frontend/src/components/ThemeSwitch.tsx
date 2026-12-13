"use client";

import { useSyncExternalStore } from "react";
import { Monitor, Moon, Sun } from "lucide-react";
import { currentTheme, readChoice, setChoice, subscribeTheme, type ThemeChoice } from "@/lib/theme";

/** The choice ("device" until the page knows better) and the theme on screen. */
export function useTheme() {
  const choice = useSyncExternalStore(subscribeTheme, readChoice, () => "device" as ThemeChoice);
  const shown = useSyncExternalStore(subscribeTheme, currentTheme, () => null);
  return { choice, shown };
}

/**
 * Light / Dark, plus Match device when `all` (the Settings page). Without it the button for the
 * theme on screen is pressed, and pressing the other one pins that theme.
 */
export default function ThemeSwitch({ all = false, className = "" }: { all?: boolean; className?: string }) {
  const { choice, shown } = useTheme();
  const options: [ThemeChoice, string, React.ReactNode][] = [
    ["light", "Light", <Sun key="s" className="size-[18px]" aria-hidden="true" />],
    ["dark", "Dark", <Moon key="m" className="size-[18px]" aria-hidden="true" />],
    ...(all ? [["device", "Match device", <Monitor key="d" className="size-[18px]" aria-hidden="true" />] as [ThemeChoice, string, React.ReactNode]] : []),
  ];
  return (
    <div className={`theme ${className}`} role="group" aria-label="Theme">
      {options.map(([value, label, icon]) => (
        <button key={value} type="button" onClick={() => setChoice(value)}
          aria-pressed={all ? choice === value : shown === value}>
          {icon}{label}
        </button>
      ))}
    </div>
  );
}
