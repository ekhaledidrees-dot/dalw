// Web links: opened in the user's browser (a new tab in the browser preview).

import { inTauri } from "./api";

/** Dalw on GitHub. */
export const REPO_URL = "https://github.com/ekhaledidrees-dot/dalw";


export async function openUrl(url: string) {
  if (inTauri) {
    const opener = await import("@tauri-apps/plugin-opener");
    await opener.openUrl(url);
  } else {
    window.open(url, "_blank", "noopener");
  }
}

/** Dalw's site, its author's, and the pages the app points to. */
export const SITE_URL = "https://dalw.khaledidrees.com/";
export const AUTHOR_URL = "https://khaledidrees.com/";
export const CONTACT_URL = "https://dalw.khaledidrees.com/contact/";
export const SUPPORT_URL = "https://dalw.khaledidrees.com/support/";
