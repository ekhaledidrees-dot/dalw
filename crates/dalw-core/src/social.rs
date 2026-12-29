//! Posts, albums and public accounts that yt-dlp doesn't give without an account, read from
//! their public pages: Instagram, Threads, Snapchat Spotlight, X, Telegram, Facebook photos,
//! Pinterest pictures, and MEGA links. No sign-in anywhere; private things stay private.
//!
//! These pages change now and then, so every site is on its own here and easy to repair. When
//! one gives nothing, the link takes its usual way (yt-dlp).
//!
//! © 2026 Khaled Idrees · https://khaledidrees.com

use std::collections::{HashSet, VecDeque};
use std::sync::LazyLock;
use std::time::Duration;

use anyhow::{Result, anyhow, bail};
use futures_util::{StreamExt, stream};
use regex::Regex;
use serde_json::Value;

use crate::events::{BatchEntry, BatchInfo};
use crate::manager::{Core, sanitize_name};
use crate::mega;

const BROWSER: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36";
const HONEST: &str = concat!("Dalw/", env!("CARGO_PKG_VERSION"), " (+https://dalw.khaledidrees.com)");
/// Posts read from an account at once.
const ACCOUNT_POSTS: usize = 60;
/// Instagram's posts have to be opened one by one.
const INSTAGRAM_POSTS: usize = 24;

#[derive(Debug, Clone, PartialEq)]
pub struct Media {
    pub url: String,
    pub video: bool,
    pub preview: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Default)]
pub struct Post {
    pub url: String,
    pub title: String,
    pub media: Vec<Media>,
}

#[derive(Debug, Clone, PartialEq)]
pub enum Kind {
    InstagramPost(String),
    InstagramAccount(String),
    Thread,
    Spotlight,
    XPost(String),
    XAccount(String),
    /// A channel, or one of its messages.
    Telegram(String, Option<u64>),
    FacebookPhotos,
    Pin,
    Mega,
}

impl Kind {
    /// One post, not a whole account (the video button in the browser means the post).
    pub fn single(&self) -> bool {
        !matches!(
            self,
            Kind::InstagramAccount(_) | Kind::XAccount(_) | Kind::Telegram(_, None)
        )
    }

    /// Sites whose posts yt-dlp doesn't read without an account.
    pub fn ours(&self) -> bool {
        matches!(
            self,
            Kind::InstagramPost(_) | Kind::Thread | Kind::Spotlight | Kind::Pin
        )
    }
}

fn re(cell: &'static LazyLock<Regex>) -> &'static Regex {
    cell
}

macro_rules! regex {
    ($r:expr) => {{
        static R: LazyLock<Regex> = LazyLock::new(|| Regex::new($r).unwrap());
        re(&R)
    }};
}

/// What a link is, when it's one of ours.
pub fn recognize(link: &str) -> Option<Kind> {
    if mega::parse(link).is_some() {
        return Some(Kind::Mega);
    }
    let u = url::Url::parse(link.trim()).ok()?;
    let host = u.host_str()?.to_ascii_lowercase();
    let host = ["www.", "m.", "mobile."]
        .iter()
        .find_map(|p| host.strip_prefix(p))
        .unwrap_or(&host);
    let path: Vec<&str> = u.path_segments()?.filter(|s| !s.is_empty()).collect();
    let first = path.first().copied()?;
    let low = first.to_ascii_lowercase();
    match host {
        "instagram.com" => {
            if let Some(c) = regex!(r"^/(?:[^/]+/)?(?:p|reel|reels|tv)/([A-Za-z0-9_-]{5,})").captures(u.path()) {
                return Some(Kind::InstagramPost(c[1].into()));
            }
            let taken = ["p", "reel", "reels", "stories", "explore", "accounts", "tv", "direct", "share", "about", "legal"];
            (!taken.contains(&low.as_str())
                && regex!(r"^[A-Za-z0-9._]{1,30}$").is_match(first)
                && (path.len() == 1 || path.len() == 2 && path[1] == "reels"))
                .then(|| Kind::InstagramAccount(first.into()))
        }
        "threads.com" | "threads.net" => {
            (thread_code(link).is_some() || first == "share").then_some(Kind::Thread)
        }
        "snapchat.com" => (spotlight_id(link).is_some() || first == "t").then_some(Kind::Spotlight),
        "x.com" | "twitter.com" => {
            if let Some(c) = regex!(r"^/[^/]+/status(?:es)?/(\d+)").captures(u.path()) {
                return Some(Kind::XPost(c[1].into()));
            }
            let taken = ["home", "search", "explore", "i", "hashtag", "settings", "messages", "notifications", "intent", "share", "login", "signup", "compose", "tos", "privacy"];
            (!taken.contains(&low.as_str())
                && regex!(r"^[A-Za-z0-9_]{1,15}$").is_match(first)
                && (path.len() == 1 || path.len() == 2 && path[1] == "media"))
                .then(|| Kind::XAccount(first.into()))
        }
        "t.me" | "telegram.me" => {
            let rest = if first == "s" { &path[1..] } else { &path[..] };
            let name = rest.first()?;
            if *name == "joinchat" || !regex!(r"^[A-Za-z][A-Za-z0-9_]{3,31}$").is_match(name) {
                return None;
            }
            match rest.len() {
                1 => Some(Kind::Telegram(name.to_string(), None)),
                2 => rest[1].parse().ok().map(|n| Kind::Telegram(name.to_string(), Some(n))),
                _ => None,
            }
        }
        "facebook.com" => (path.contains(&"posts")
            || ["permalink.php", "story.php", "photo", "photo.php"].contains(&first)
            || path.starts_with(&["share", "p"])
            || path.starts_with(&["media", "set"]))
        .then_some(Kind::FacebookPhotos),
        "pin.it" => Some(Kind::Pin),
        h if h.contains("pinterest.") => {
            (first == "pin" && path.len() >= 2).then_some(Kind::Pin)
        }
        _ => None,
    }
}

// ----- reading the pages --------------------------------------------------------------------

fn text(v: &Value) -> Option<&str> {
    v.as_str().filter(|s| !s.is_empty())
}

fn items(v: &Value) -> &[Value] {
    v.as_array().map_or(&[], Vec::as_slice)
}

/// Every object inside, outer ones first.
fn objects(root: &Value) -> Vec<&Value> {
    let mut out = Vec::new();
    let mut todo = VecDeque::from([root]);
    while let Some(v) = todo.pop_front() {
        match v {
            Value::Object(m) => {
                out.push(v);
                for x in m.values().rev() {
                    if x.is_object() || x.is_array() {
                        todo.push_front(x);
                    }
                }
            }
            Value::Array(a) => {
                for x in a.iter().rev() {
                    todo.push_front(x);
                }
            }
            _ => {}
        }
    }
    out
}

/// The `<script type="application/json">` blocks that mention `marker`.
fn json_blocks(html: &str, marker: &str) -> Vec<Value> {
    let mut out = Vec::new();
    let mut rest = html;
    while let Some(i) = rest.find("<script type=\"application/json\"") {
        rest = &rest[i..];
        let (Some(a), Some(b)) = (rest.find('>'), rest.find("</script>")) else {
            break;
        };
        if a < b {
            let body = &rest[a + 1..b];
            if body.contains(marker)
                && let Ok(v) = serde_json::from_str(body)
            {
                out.push(v);
            }
        }
        rest = &rest[b + 9..];
    }
    out
}

fn headline(s: Option<&str>, fallback: &str) -> String {
    s.and_then(|s| s.lines().map(str::trim).find(|l| !l.is_empty()))
        .map(|l| l.chars().take(80).collect())
        .unwrap_or_else(|| fallback.to_string())
}

fn unescape(s: &str) -> String {
    s.replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#33;", "!")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
}

fn width(v: &Value) -> u64 {
    v.get("width").and_then(Value::as_u64).unwrap_or(0)
}

/// Instagram's and Threads' way to describe a picture or a video.
fn meta_media(o: &Value) -> Option<Media> {
    let image = items(&o["image_versions2"]["candidates"])
        .iter()
        .max_by_key(|c| width(c))
        .and_then(|c| text(&c["url"]))
        .or_else(|| text(&o["display_uri"]));
    let video = items(&o["video_versions"])
        .iter()
        .max_by_key(|c| width(c))
        .and_then(|c| text(&c["url"]));
    match (video, image) {
        (Some(v), i) => Some(Media { url: v.into(), video: true, preview: i.map(String::from) }),
        (None, Some(i)) => Some(Media { url: i.into(), video: false, preview: Some(i.into()) }),
        _ => None,
    }
}

fn meta_files(post: &Value) -> Vec<Media> {
    let slides = items(&post["carousel_media"]);
    if slides.is_empty() {
        meta_media(post).into_iter().collect()
    } else {
        slides.iter().filter_map(meta_media).collect()
    }
}

pub fn instagram_post(html: &str, code: &str) -> Option<Post> {
    let blocks = json_blocks(html, "xig_polaris_media");
    let post = blocks.iter().flat_map(objects).find_map(|o| {
        let p = o.get("xig_polaris_media")?.get("if_not_gated_logged_out")?;
        p.is_object().then_some(p)
    })?;
    let media = meta_files(post);
    (!media.is_empty()).then(|| Post {
        url: format!("https://www.instagram.com/p/{code}/"),
        title: headline(text(&post["caption"]["text"]), &format!("instagram {code}")),
        media,
    })
}

pub fn instagram_codes(html: &str) -> Vec<String> {
    let blocks = json_blocks(html, "polaris_ordered_timeline_connection");
    let mut seen = HashSet::new();
    blocks
        .iter()
        .flat_map(objects)
        .filter_map(|o| o.get("polaris_ordered_timeline_connection"))
        .flat_map(|c| items(&c["edges"]))
        .filter_map(|e| text(&e["node"]["code"]).map(String::from))
        .filter(|c| seen.insert(c.clone()))
        .collect()
}

fn thread_code(url: &str) -> Option<String> {
    regex!(r"/(?:post|t)/([A-Za-z0-9_-]{8,})").captures(url).map(|c| c[1].to_string())
}

/// `page` is the address after redirects: other posts on the page are not the one asked for.
pub fn thread(html: &str, page: &str) -> Option<Post> {
    let code = thread_code(page)?;
    let blocks = json_blocks(html, &code);
    let asked = blocks.iter().flat_map(objects).find(|o| {
        o.get("code").and_then(Value::as_str) == Some(&code)
            && ["image_versions2", "carousel_media", "video_versions"].iter().any(|k| o.get(k).is_some())
    })?;
    let mut media = meta_files(asked);
    if media.is_empty() {
        media = meta_files(&asked["text_post_app_info"]["share_info"]["quoted_post"]);
    }
    (!media.is_empty()).then(|| Post {
        url: page.into(),
        title: headline(text(&asked["caption"]["text"]), &format!("threads {code}")),
        media,
    })
}

fn spotlight_id(url: &str) -> Option<String> {
    regex!(r"/spotlight/([\w-]{10,})").captures(url).map(|c| c[1].to_string())
}

pub fn spotlight(html: &str, page: &str) -> Option<Post> {
    let id = spotlight_id(page)?;
    regex!(r"(?s)<script[^>]*application/ld\+json[^>]*>(.*?)</script>")
        .captures_iter(html)
        .filter_map(|c| serde_json::from_str::<Value>(&c[1]).ok())
        .find(|v| v["@type"] == "VideoObject" && text(&v["url"]).is_some_and(|u| u.contains(&id)))
        .and_then(|v| {
            let file = text(&v["contentUrl"]).filter(|u| u.starts_with("https://"))?;
            Some(Post {
                url: page.into(),
                title: headline(text(&v["name"]), &format!("snapchat {}", &id[id.len() - 8..])),
                media: vec![Media {
                    url: file.into(),
                    video: true,
                    preview: text(&v["thumbnailUrl"]).map(String::from),
                }],
            })
        })
}

fn x_post(t: &Value) -> Option<Post> {
    let photos = items(&t["media"]["photos"]).iter().filter_map(|p| {
        let u = text(&p["url"])?;
        let bare = u.split('?').next()?;
        Some(Media { url: u.into(), video: false, preview: Some(format!("{bare}?name=small")) })
    });
    let videos = items(&t["media"]["videos"]).iter().filter_map(|v| {
        Some(Media {
            url: text(&v["url"])?.into(),
            video: true,
            preview: text(&v["thumbnail_url"]).map(String::from),
        })
    });
    let media: Vec<Media> = photos.chain(videos).collect();
    let url = text(&t["url"])?;
    let id = url.rsplit('/').next().unwrap_or("post");
    (!media.is_empty()).then(|| Post {
        url: url.into(),
        title: headline(text(&t["text"]), &format!("x {id}")),
        media,
    })
}

/// A channel's public preview, newest first, and where the older page starts.
pub fn telegram(html: &str) -> (Vec<Post>, Option<u64>) {
    let background = regex!(r"background-image:url\('([^']+)'\)");
    let mut posts: Vec<Post> = html
        .split("tgme_widget_message_wrap")
        .skip(1)
        .filter_map(|block| {
            let id = regex!("data-post=\"([^\"]+)\"").captures(block)?[1].to_string();
            let styled = |class: &str| -> Vec<String> {
                block
                    .split('<')
                    .filter(|t| t.contains(class))
                    .filter_map(|t| background.captures(t).map(|c| c[1].to_string()))
                    .collect()
            };
            let mut media: Vec<Media> = styled("tgme_widget_message_photo_wrap")
                .into_iter()
                .map(|u| Media { preview: Some(u.clone()), url: u, video: false })
                .collect();
            let covers = styled("tgme_widget_message_video_thumb");
            let mut seen = HashSet::new();
            for c in regex!("<video[^>]*\\ssrc=\"([^\"]+)\"").captures_iter(block) {
                let url = unescape(&c[1]);
                if seen.insert(url.clone()) {
                    media.push(Media { url, video: true, preview: covers.get(seen.len() - 1).cloned() });
                }
            }
            let words = regex!(r"(?s)tgme_widget_message_text[^>]*>(.*?)</div>")
                .captures(block)
                .map(|c| unescape(&regex!("<[^>]+>").replace_all(&c[1].replace("<br/>", "\n"), "")));
            (!media.is_empty()).then(|| Post {
                url: format!("https://t.me/{id}"),
                title: headline(words.as_deref(), &id.replace('/', " ")),
                media,
            })
        })
        .collect();
    posts.reverse();
    let older = regex!("data-before=\"(\\d+)\"").captures(html).and_then(|c| c[1].parse().ok());
    (posts, older)
}

fn facebook_set_id(url: &str) -> Option<String> {
    let url = percent_encoding::percent_decode_str(url).decode_utf8_lossy();
    regex!(r"(?:set=pcb\.|/posts/|story_fbid=|/permalink/)(\d+)").captures(&url).map(|c| c[1].to_string())
}

/// An album's photos: their numbers and display-size addresses.
pub fn facebook_set(html: &str) -> Vec<(String, String)> {
    let mut seen = HashSet::new();
    json_blocks(html, "\"album\"")
        .iter()
        .flat_map(objects)
        .flat_map(|o| items(&o["album"]["media"]["edges"]))
        .filter_map(|e| Some((text(&e["node"]["id"])?.to_string(), text(&e["node"]["image"]["uri"])?.to_string())))
        .filter(|(id, _)| seen.insert(id.clone()))
        .collect()
}

pub fn facebook_photo(html: &str, id: &str) -> Option<String> {
    json_blocks(html, id)
        .iter()
        .flat_map(objects)
        .filter(|o| o.get("id").and_then(Value::as_str) == Some(id))
        .filter_map(|o| ["image", "viewer_image", "photo_image"].iter().map(|k| &o[*k]).find(|i| text(&i["uri"]).is_some()))
        .max_by_key(|i| width(i))
        .and_then(|i| text(&i["uri"]).map(String::from))
}

/// The pin's own picture in its full size. Videos are left to yt-dlp.
pub fn pin(html: &str, page: &str) -> Option<Post> {
    if html.contains("\"VideoObject\"") {
        return None;
    }
    // The page holds other pictures too: the pin's own is the one it shares.
    let meta = |name: &str| {
        let tag = regex!("<meta[^>]*>").find_iter(html).map(|m| m.as_str()).find(|t| t.contains(&format!("\"{name}\"")))?;
        regex!("content=\"([^\"]*)\"").captures(tag).map(|c| unescape(&c[1]))
    };
    let shared = meta("og:image")?;
    let id = regex!(r"/([0-9a-f]{2}/[0-9a-f]{2}/[0-9a-f]{2}/[0-9a-f]{32})\.").captures(&shared)?[1].to_string();
    let full = regex!(r"https://i\.pinimg\.com/originals/[0-9a-f/]+\.(?:jpg|jpeg|png|gif|webp)")
        .find_iter(html)
        .map(|m| m.as_str())
        .find(|u| u.contains(&id));
    let url = full.unwrap_or(&shared);
    let title = meta("og:title");
    Some(Post {
        url: page.into(),
        title: headline(title.as_deref(), "pinterest"),
        media: vec![Media { url: url.into(), video: false, preview: Some(shared.clone()) }],
    })
}

// ----- the network --------------------------------------------------------------------------

struct Page {
    url: String,
    html: String,
}

struct Reader<'a>(&'a Core);

impl Reader<'_> {
    /// A new visitor every time: some visitors are sent to the sign-in page and others not.
    fn client(&self, url: &str, agent: &str) -> Result<reqwest::Client> {
        let mut b = reqwest::Client::builder()
            .user_agent(agent)
            .cookie_store(true)
            .connect_timeout(Duration::from_secs(12))
            .timeout(Duration::from_secs(40));
        if let Some(p) = self.0.proxy_url_for(url) {
            b = b.proxy(reqwest::Proxy::all(&p)?);
        }
        Ok(b.build()?)
    }

    async fn open(&self, url: &str, agent: &str) -> Result<Option<Page>> {
        let r = self
            .client(url, agent)?
            .get(url)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Sec-Fetch-Mode", "navigate")
            .header("Sec-Fetch-Dest", "document")
            .header("Sec-Fetch-Site", "none")
            .header("Sec-Fetch-User", "?1")
            .send()
            .await?;
        if r.status() == 404 {
            bail!("gone");
        }
        let at = r.url().to_string();
        if !r.status().is_success() || at.contains("/login") {
            return Ok(None);
        }
        Ok(Some(Page { url: at, html: r.text().await? }))
    }

    async fn visit<T>(&self, url: &str, agent: &str, tries: u32, read: impl Fn(&Page) -> Option<T>) -> Option<T> {
        for n in 0..tries {
            if n > 0 {
                tokio::time::sleep(Duration::from_millis(800)).await;
            }
            match self.open(url, agent).await {
                Ok(Some(p)) => {
                    if let Some(t) = read(&p) {
                        return Some(t);
                    }
                }
                Ok(None) => {}
                Err(e) if e.to_string() == "gone" => return None,
                Err(e) => tracing::info!("{url}: {e}"),
            }
        }
        None
    }

    async fn json(&self, url: &str) -> Option<Value> {
        for n in 0..3u64 {
            tokio::time::sleep(Duration::from_secs(n)).await;
            let Ok(client) = self.client(url, HONEST) else { return None };
            if let Ok(r) = client.get(url).send().await
                && r.status().is_success()
                && let Ok(t) = r.text().await
            {
                return serde_json::from_str(&t).ok();
            }
        }
        None
    }

    async fn instagram(&self, code: &str, tries: u32) -> Option<Post> {
        let url = format!("https://www.instagram.com/p/{code}/");
        self.visit(&url, BROWSER, tries, |p| instagram_post(&p.html, code)).await
    }

    async fn instagram_account(&self, user: &str) -> Vec<Post> {
        let url = format!("https://www.instagram.com/{user}/");
        let codes = self
            .visit(&url, BROWSER, 8, |p| Some(instagram_codes(&p.html)).filter(|c| !c.is_empty()))
            .await
            .unwrap_or_default();
        stream::iter(codes.into_iter().take(INSTAGRAM_POSTS))
            .map(|c| async move { self.instagram(&c, 3).await })
            .buffered(4)
            .filter_map(|p| async { p })
            .collect()
            .await
    }

    /// FxTwitter sees the name of the account or post that is asked for, nothing else.
    async fn x_account(&self, user: &str) -> Vec<Post> {
        let mut posts: Vec<Post> = Vec::new();
        let mut cursor = String::new();
        for _ in 0..4 {
            let url = format!("https://api.fxtwitter.com/2/profile/{user}/media?count=100{cursor}");
            let Some(v) = self.json(&url).await else { break };
            let before = posts.len();
            for p in items(&v["results"]).iter().filter_map(x_post) {
                if !posts.iter().any(|q| q.url == p.url) {
                    posts.push(p);
                }
            }
            let Some(next) = text(&v["cursor"]["bottom"]) else { break };
            if posts.len() == before || posts.len() >= ACCOUNT_POSTS {
                break;
            }
            let next = percent_encoding::utf8_percent_encode(next, percent_encoding::NON_ALPHANUMERIC);
            cursor = format!("&cursor={next}");
        }
        posts.truncate(ACCOUNT_POSTS);
        posts
    }

    async fn telegram(&self, channel: &str, message: Option<u64>) -> Vec<Post> {
        let mut posts: Vec<Post> = Vec::new();
        let mut before = message.map(|m| m + 1);
        for _ in 0..8 {
            let q = before.map(|b| format!("?before={b}")).unwrap_or_default();
            let url = format!("https://t.me/s/{channel}{q}");
            let Some((more, older)) = self.visit(&url, BROWSER, 2, |p| Some(telegram(&p.html))).await else { break };
            for p in more {
                if !posts.iter().any(|x| x.url == p.url) {
                    posts.push(p);
                }
            }
            if let Some(m) = message {
                posts.retain(|p| p.url.ends_with(&format!("/{m}")));
                return posts;
            }
            match older {
                Some(o) if before.is_none_or(|b| o < b) && posts.len() < ACCOUNT_POSTS => before = Some(o),
                _ => break,
            }
        }
        posts.truncate(ACCOUNT_POSTS);
        posts
    }

    async fn facebook(&self, url: &str) -> Option<Post> {
        let id = match facebook_set_id(url) {
            Some(id) => id,
            None => {
                self.visit(url, BROWSER, 3, |p| {
                    regex!(r"pcb\.(\d+)").captures(&p.html).map(|c| c[1].to_string())
                })
                .await?
            }
        };
        let set_url = format!("https://www.facebook.com/media/set/?set=pcb.{id}");
        let set = self
            .visit(&set_url, BROWSER, 4, |p| Some(facebook_set(&p.html)).filter(|s| !s.is_empty()))
            .await?;
        // A link to one photo: a set without it is not its album.
        if let Some(c) = regex!(r"fbid=(\d+)").captures(url)
            && !url.contains("set=pcb.")
            && !set.iter().any(|(p, _)| *p == c[1])
        {
            return None;
        }
        let media = stream::iter(set)
            .map(|(photo, small)| async move {
                let page = format!("https://www.facebook.com/facebook/photos/{photo}");
                let full = self.visit(&page, BROWSER, 2, |p| facebook_photo(&p.html, &photo)).await;
                Media { url: full.unwrap_or_else(|| small.clone()), video: false, preview: Some(small) }
            })
            .buffered(4)
            .collect()
            .await;
        Some(Post { url: url.into(), title: format!("facebook {id}"), media })
    }
}

fn extension(m: &Media) -> &'static str {
    let path = m.url.split(['?', '#']).next().unwrap_or("").to_ascii_lowercase();
    let known = ["jpg", "jpeg", "png", "webp", "gif", "heic", "mp4", "webm", "mov"];
    let found = known.iter().find(|e| path.ends_with(&format!(".{e}"))).copied();
    let asked = ["jpg", "png", "webp"].iter().find(|e| m.url.contains(&format!("format={e}"))).copied();
    found.or(asked).unwrap_or(if m.video { "mp4" } else { "jpg" })
}

fn entries(posts: &[Post]) -> Vec<BatchEntry> {
    let mut used = HashSet::new();
    let mut out = Vec::new();
    for p in posts {
        for (i, m) in p.media.iter().enumerate() {
            let number = if p.media.len() > 1 { format!(" - {:02}", i + 1) } else { String::new() };
            let mut name = sanitize_name(&format!("{}{number}.{}", p.title.trim_end_matches('.'), extension(m)));
            if !used.insert(name.to_lowercase()) {
                let id = p.url.trim_end_matches('/').rsplit('/').next().unwrap_or("2");
                name = sanitize_name(&format!("{}{number} ({id}).{}", p.title, extension(m)));
                used.insert(name.to_lowercase());
            }
            out.push(BatchEntry {
                url: m.url.clone(),
                file_name: name,
                category: if m.video { "video".into() } else { String::new() },
                referer: Some(p.url.clone()),
                thumbnail: m.preview.clone(),
                ..Default::default()
            });
        }
    }
    out
}

impl Core {
    /// The files behind a link that is a post, an album, a public account or a MEGA link.
    /// `Ok(None)`: nothing found here, the link takes its usual way.
    pub async fn social_entries(&self, link: &str) -> Result<Option<(String, Vec<BatchEntry>)>> {
        let Some(kind) = recognize(link) else {
            return Ok(None);
        };
        let r = Reader(self);
        let posts = match &kind {
            Kind::Mega => {
                let l = mega::parse(link).ok_or_else(|| anyhow!("not a MEGA link"))?;
                let files = mega::files(&r.client("https://mega.nz", HONEST)?, &l).await?;
                if files.is_empty() {
                    bail!("This MEGA folder has no files.");
                }
                let title = if files.len() == 1 { files[0].name.clone() } else { "MEGA".into() };
                let list = files.into_iter().map(|f| BatchEntry {
                    file_name: sanitize_name(&f.name),
                    size: Some(f.size),
                    url: f.url,
                    ..Default::default()
                });
                return Ok(Some((title, list.collect())));
            }
            Kind::InstagramPost(code) => r.instagram(code, 5).await.into_iter().collect(),
            Kind::InstagramAccount(user) => r.instagram_account(user).await,
            Kind::Thread => r.visit(link, HONEST, 3, |p| thread(&p.html, &p.url)).await.into_iter().collect(),
            Kind::Spotlight => r.visit(link, HONEST, 2, |p| spotlight(&p.html, &p.url)).await.into_iter().collect(),
            Kind::XPost(id) => r
                .json(&format!("https://api.fxtwitter.com/2/status/{id}"))
                .await
                .and_then(|v| x_post(&v["status"]))
                .into_iter()
                .collect(),
            Kind::XAccount(user) => r.x_account(user).await,
            Kind::Telegram(channel, message) => r.telegram(channel, *message).await,
            Kind::FacebookPhotos => r.facebook(link).await.into_iter().collect(),
            Kind::Pin => r.visit(link, BROWSER, 2, |p| pin(&p.html, &p.url)).await.into_iter().collect::<Vec<_>>(),
        };
        let list = entries(&posts);
        if list.is_empty() {
            return Ok(None);
        }
        // One video of X: yt-dlp offers its qualities and MP3.
        if matches!(kind, Kind::XPost(_)) && list.len() == 1 && posts[0].media[0].video {
            return Ok(None);
        }
        let title = match &kind {
            Kind::InstagramAccount(n) | Kind::XAccount(n) | Kind::Telegram(n, None) => format!("@{n}"),
            _ => posts[0].title.clone(),
        };
        Ok(Some((title, list)))
    }

    /// Opens the window with those files, ready to pick from.
    pub async fn open_social(&self, link: &str) -> Result<Option<BatchInfo>> {
        Ok(self
            .social_entries(link)
            .await?
            .map(|(title, list)| self.open_batch(title, Some(link.to_string()), list)))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn links_are_recognized() {
        let k = |u: &str| recognize(u);
        assert_eq!(k("https://www.instagram.com/reel/DAbc12345/?igsh=1"), Some(Kind::InstagramPost("DAbc12345".into())));
        assert_eq!(k("https://instagram.com/nasa/"), Some(Kind::InstagramAccount("nasa".into())));
        assert_eq!(k("https://www.instagram.com/stories/nasa/1/"), None);
        assert_eq!(k("https://www.threads.com/@zuck/post/DAbcdefgh12"), Some(Kind::Thread));
        assert_eq!(k("https://www.threads.com/@zuck"), None);
        assert_eq!(k("https://x.com/NASA/status/123"), Some(Kind::XPost("123".into())));
        assert_eq!(k("https://twitter.com/NASA"), Some(Kind::XAccount("NASA".into())));
        assert_eq!(k("https://x.com/home"), None);
        assert_eq!(k("https://t.me/s/telegram/5"), Some(Kind::Telegram("telegram".into(), Some(5))));
        assert_eq!(k("https://t.me/+secret"), None);
        assert_eq!(k("https://www.pinterest.com/pin/123/"), Some(Kind::Pin));
        assert_eq!(k("https://mega.nz/file/a#b"), Some(Kind::Mega));
        assert_eq!(k("https://www.snapchat.com/spotlight/W7_EDlXWTBiXAEEniNoMPwAA"), Some(Kind::Spotlight));
        assert_eq!(k("https://www.youtube.com/watch?v=1"), None);
        assert!(!k("https://t.me/telegram").unwrap().single());
    }

    #[test]
    fn a_thread_gives_only_the_post_asked_for() {
        let html = r#"<script type="application/json" data-x>{"a":[{"code":"OTHER123456","image_versions2":{"candidates":[{"url":"https://c/no.jpg"}]}},{"code":"DAbcdefgh12","caption":{"text":"Hello\nworld"},"carousel_media":[{"image_versions2":{"candidates":[{"url":"https://c/s.jpg","width":100},{"url":"https://c/b.jpg","width":900}]}},{"video_versions":[{"url":"https://c/v.mp4"}]}]}]}</script>"#;
        let p = thread(html, "https://www.threads.com/@a/post/DAbcdefgh12").unwrap();
        assert_eq!(p.title, "Hello");
        assert_eq!(p.media.len(), 2);
        assert_eq!(p.media[0].url, "https://c/b.jpg");
        assert!(p.media[1].video);
        let e = entries(&[p.clone(), p]);
        assert_eq!(e[0].file_name, "Hello - 01.jpg");
        assert_eq!(e[2].file_name, "Hello - 01 (DAbcdefgh12).jpg");
    }

    /// Live, against the real sites: `cargo test -p dalw-core live_ -- --ignored --nocapture`.
    #[tokio::test]
    #[ignore]
    async fn live_links() {
        let dir = tempfile::tempdir().unwrap();
        let core = Core::start(crate::manager::CoreOptions {
            data_dir: dir.path().to_path_buf(),
            ..Default::default()
        })
        .await
        .unwrap();
        for l in std::env::var("LINKS").unwrap_or_default().split_whitespace() {
            match core.social_entries(l).await {
                Ok(Some((t, e))) => {
                    println!("OK {l}\n   {t} · {} files", e.len());
                    for x in e.iter().take(3) {
                        println!("   {} {}", x.file_name, x.url.chars().take(90).collect::<String>());
                    }
                }
                other => println!("-- {l}: {other:?}"),
            }
        }
    }
}
