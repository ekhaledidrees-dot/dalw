// Failure and progress texts come from the core in English: this gives them in the interface's language.
// A text nobody foresaw is shown as it came, so nothing is hidden.
import { t, tk } from "./i18n";

const PATTERNS: [RegExp, string, string[]][] = [
  [/^The server reported an internal error \(HTTP (\d+)\)/, tk("The site has a problem right now (HTTP {status}). Try again later."), ["status"]],
  [/^The server responded with HTTP (\d+)/, tk("The site answered with an error (HTTP {status})."), ["status"]],
  [/^Network problem:/, tk("Connection problem. Check your network and try again."), []],
  [/^Could not write the file:/, tk("The file couldn't be saved in this folder."), []],
  [/^Not enough disk space \((\d+) MiB needed, (\d+) MiB free\)/, tk("Not enough disk space: {needed} MB needed, {free} MB free."), ["needed", "free"]],
  [/^The address is not valid:/, tk("The address is not valid."), []],
  [/^The file .* already exists/, tk("A file with this name already exists."), []],
  [/^Could not (?:download the (?:HLS|DASH) stream|merge the video):/, tk("The video couldn't be put together. Try again or pick another quality."), []],
  [/^MEGA refused the link/, tk("MEGA refused this link."), []],
  [/retrying in (\d+) s$/, tk("Connection dropped, trying again in {seconds} s"), ["seconds"]],
  [/^Server allows (\d+) connections/, tk("The site allows {count} connections"), ["count"]],
  [/^Remuxing/, tk("Preparing the video…"), []],
  [/^Merging/, tk("Merging video and audio…"), []],
];

/** Sentences the core sends as they are; their translations are looked up by the sentence itself. */
export const CORE_TEXTS = [
  tk("The server requires a user name and password (or the given ones were rejected)."),
  tk("Access to the file was denied by the server (HTTP 403)."),
  tk("The file was not found on the server (HTTP 404)."),
  tk("The file is no longer available on the server (HTTP 410)."),
  tk("The connection timed out. Check your network and try again."),
  tk("The file on the server has changed since the download started. Restart the download."),
  tk("The server does not support resuming this download."),
  tk("The download link has expired. Refresh the download address from the web page."),
  tk("This site lets only a web browser download the file (it checks for robots). Download it in your browser."),
  tk("The server sent a web page instead of the file. The link may have expired or may only work in the browser."),
  tk("The downloaded file does not match the expected checksum; it may be corrupted."),
  tk("The download was cancelled."),
  tk("The download is paused."),
  tk("Link expired — use Refresh address"),
  tk("MEGA gave no address for this file."),
  tk("MEGA is busy. Try again in a minute."),
  tk("MEGA's free transfer quota is used up. Try again later."),
  tk("The MEGA file arrived damaged. Download it again."),
  tk("The MEGA link has no valid key."),
  tk("The key in the MEGA link is wrong."),
  tk("This MEGA folder has no files."),
  tk("This MEGA link is gone or not public."),
];

export function reason(text: string): string {
  const same = t(text);
  if (same !== text) return same;
  for (const [pattern, key, names] of PATTERNS) {
    const m = pattern.exec(text);
    if (m) return t(key, Object.fromEntries(names.map((n, i) => [n, m[i + 1] ?? ""])));
  }
  return text;
}
