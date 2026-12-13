import type { Metadata, Viewport } from "next";
import { inter, mono, sofia } from "./fonts";
import { THEME_SCRIPT } from "@/lib/theme";
import ThemedToaster from "@/components/ThemedToaster";
import "./globals.css";

export const metadata: Metadata = {
  title: "ReelSharing: save the reel, keep what’s in it",
  description:
    "Share a reel and keep scrolling. ReelSharing watches it, writes down what matters, and tells you what to do with it.",
};

export const viewport: Viewport = {
  themeColor: [
    { media: "(prefers-color-scheme: light)", color: "#F6F7F5" },
    { media: "(prefers-color-scheme: dark)", color: "#0E0E0C" },
  ],
};

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    // The theme script sets data-theme before React loads, so the server's HTML differs there.
    <html lang="en" suppressHydrationWarning className={`${inter.variable} ${sofia.variable} ${mono.variable}`}>
      <head>
        <script dangerouslySetInnerHTML={{ __html: THEME_SCRIPT }} />
      </head>
      <body>
        {children}
        <ThemedToaster />
      </body>
    </html>
  );
}
