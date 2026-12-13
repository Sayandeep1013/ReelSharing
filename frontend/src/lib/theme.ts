// Light, Dark or Match device, remembered per browser. The script below runs in <head> before the
// page is painted, so a dark page never flashes light (or the other way round).

export type ThemeChoice = "light" | "dark" | "device";
export type Theme = "light" | "dark";

export const THEME_KEY = "rs-theme";
const EVENT = "rs-theme";

/** Inline in <head>. Also follows the device while the choice is "Match device". */
export const THEME_SCRIPT = `(function(){var k='${THEME_KEY}',m=window.matchMedia('(prefers-color-scheme: dark)');function a(){var c=null;try{c=localStorage.getItem(k)}catch(e){}var t=c==='light'||c==='dark'?c:(m.matches?'dark':'light');document.documentElement.setAttribute('data-theme',t)}a();try{m.addEventListener('change',a)}catch(e){}window.addEventListener('storage',function(e){if(e.key===k)a()})})();`;

export function readChoice(): ThemeChoice {
  try {
    const c = localStorage.getItem(THEME_KEY);
    return c === "light" || c === "dark" ? c : "device";
  } catch {
    return "device";
  }
}

export function currentTheme(): Theme {
  if (typeof document === "undefined") return "light";
  return document.documentElement.getAttribute("data-theme") === "dark" ? "dark" : "light";
}

export function setChoice(choice: ThemeChoice) {
  try {
    if (choice === "device") localStorage.removeItem(THEME_KEY);
    else localStorage.setItem(THEME_KEY, choice);
  } catch {
    // Private mode: the choice lasts until the tab closes.
  }
  const theme = choice === "device"
    ? (window.matchMedia("(prefers-color-scheme: dark)").matches ? "dark" : "light")
    : choice;
  document.documentElement.setAttribute("data-theme", theme);
  window.dispatchEvent(new Event(EVENT));
}

/** For useSyncExternalStore: called when the choice or the shown theme changes. */
export function subscribeTheme(onChange: () => void) {
  const media = window.matchMedia("(prefers-color-scheme: dark)");
  const observer = new MutationObserver(onChange);
  observer.observe(document.documentElement, { attributes: true, attributeFilter: ["data-theme"] });
  window.addEventListener(EVENT, onChange);
  window.addEventListener("storage", onChange);
  media.addEventListener("change", onChange);
  return () => {
    observer.disconnect();
    window.removeEventListener(EVENT, onChange);
    window.removeEventListener("storage", onChange);
    media.removeEventListener("change", onChange);
  };
}
