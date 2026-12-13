"use client";

import { Toaster } from "sonner";
import { useTheme } from "./ThemeSwitch";

/** Sonner, in the site's look and the theme on screen (globals.css styles it). */
export default function ThemedToaster() {
  const { shown } = useTheme();
  return <Toaster theme={shown ?? "light"} position="bottom-center" offset={26} mobileOffset={{ bottom: 84 }} />;
}
