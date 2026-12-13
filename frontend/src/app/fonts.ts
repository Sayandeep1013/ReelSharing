import localFont from "next/font/local";

// Self-hosted, so no font request leaves the site. Headlines, text, and numbers where it helps.
export const sofia = localFont({
  src: [
    { path: "./fonts/sofia-sans-extra-condensed-600.woff2", weight: "600", style: "normal" },
    { path: "./fonts/sofia-sans-extra-condensed-700.woff2", weight: "700", style: "normal" },
  ],
  variable: "--font-sofia",
  display: "swap",
  fallback: ["Arial Narrow", "sans-serif"],
});

export const inter = localFont({
  src: [
    { path: "./fonts/inter-400.woff2", weight: "400", style: "normal" },
    { path: "./fonts/inter-600.woff2", weight: "600", style: "normal" },
  ],
  variable: "--font-inter",
  display: "swap",
  fallback: ["system-ui", "sans-serif"],
});

export const mono = localFont({
  src: "./fonts/jetbrains-mono-500.woff2",
  weight: "500",
  variable: "--font-jbmono",
  display: "swap",
  preload: false,
  fallback: ["ui-monospace", "monospace"],
});
