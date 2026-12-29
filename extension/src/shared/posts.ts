/** Addresses of single posts whose photos and videos the app reads itself (`social.rs`). */
export function isPost(url: string | undefined): boolean {
  let u: URL;
  try {
    u = new URL(url ?? '');
  } catch {
    return false;
  }
  const h = u.hostname.replace(/^(www|m|mobile)\./, '');
  const p = u.pathname;
  if (h === 'instagram.com') return /^\/(?:[^/]+\/)?(?:p|reel|reels|tv)\/[\w-]{5,}/.test(p);
  if (h === 'threads.com' || h === 'threads.net') return /\/(?:post|t)\/[\w-]{8,}/.test(p);
  if (h === 'snapchat.com') return /\/spotlight\/[\w-]{10,}/.test(p);
  if (h === 'x.com' || h === 'twitter.com') return /^\/[^/]+\/status\/\d+/.test(p);
  if (h === 'facebook.com') return /\/posts\/|^\/(?:permalink|story|photo)(?:\.php)?\b|^\/share\/p\//.test(p);
  if (/(^|\.)pinterest\./.test(h)) return /^\/pin\/[^/]+/.test(p);
  return false;
}
