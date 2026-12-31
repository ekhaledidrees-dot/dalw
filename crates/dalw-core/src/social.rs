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
/// Instagram's embed page gives its data to a plain visitor, and an empty app to a browser.
const PLAIN: &str = "Mozilla/5.0";
const HONEST: &str = concat!("Dalw/", env!("CARGO_PKG_VERSION"), " (+https://dalw.khaledidrees.com)");
/// Posts read from an account at once.
const ACCOUNT_POSTS: usize = 60;
/// Instagram's posts have to be opened one by one.
const INSTAGRAM_POSTS: usize = 24;
/// The most read of a page while looking for its marker.
const PAGE_MAX: usize = 16 << 20;
/// Finding a Facebook post takes no longer than this: the link then takes its usual way.
const FACEBOOK_WAIT: Duration = Duration::from_secs(75);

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

    /// Posts read here before yt-dlp is asked: it doesn't read them without an account, or
    /// (Facebook's photos) fails after a long wait.
    pub fn ours(&self) -> bool {
        matches!(
            self,
            Kind::InstagramPost(_) | Kind::Thread | Kind::Spotlight | Kind::Pin | Kind::FacebookPhotos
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
        "facebook.com" => (["posts", "photos", "permalink"].iter().any(|p| path.contains(p))
            || ["permalink.php", "story.php", "photo", "photo.php"].contains(&first)
            // The app's share button gives share/p/… or share/… alone; v, r and g are videos and groups.
            || first == "share" && path.len() >= 2 && !["v", "r", "g"].contains(&path[1])
            || path.starts_with(&["media", "set"])
            || link.contains("set=pcb."))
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

/// The public embed page: the whole post inside a quoted JSON text. A post with a slide whose
/// file isn't there is left to the post's own page, so nothing goes missing unnoticed.
pub fn instagram_embed(html: &str, code: &str) -> Option<Post> {
    let key = "\"contextJSON\":";
    let quoted = &html[html.find(key)? + key.len()..];
    let inner = serde_json::Deserializer::from_str(quoted).into_iter::<String>().next()?.ok()?;
    let root: Value = serde_json::from_str(&inner).ok()?;
    let post = root.get("gql_data").filter(|g| g.is_object()).unwrap_or(&root).get("shortcode_media")?;
    let slides = items(&post["edge_sidecar_to_children"]["edges"]);
    let nodes: Vec<&Value> = if slides.is_empty() { vec![post] } else { slides.iter().map(|e| &e["node"]).collect() };
    let media = nodes
        .into_iter()
        .map(|n| {
            let video = n["is_video"] == true;
            let photo = text(&n["display_url"]);
            Some(Media {
                url: if video { text(&n["video_url"]) } else { photo }?.into(),
                video,
                preview: photo.map(String::from),
            })
        })
        .collect::<Option<Vec<_>>>()?;
    let caption = items(&post["edge_media_to_caption"]["edges"]).first().and_then(|e| text(&e["node"]["text"]));
    Some(Post {
        url: format!("https://www.instagram.com/p/{code}/"),
        title: headline(caption, &format!("instagram {code}")),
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
    // The album first: a photo's link may name both.
    [
        regex!(r"set=pcb\.(\d+)"),
        regex!(r"/posts/(\d+)"),
        regex!(r"story_fbid=(\d+)"),
        regex!(r"/permalink/(\d+)"),
    ]
    .iter()
    .find_map(|r| r.captures(&url).map(|c| c[1].to_string()))
}

/// The number of the photo, when the link means one photo.
fn facebook_photo_id(url: &str) -> Option<String> {
    if let Some(c) = regex!(r"[?&]fbid=(\d+)").captures(url) {
        return Some(c[1].to_string());
    }
    let u = url::Url::parse(url.trim()).ok()?;
    let path: Vec<&str> = u.path_segments()?.collect();
    path.contains(&"photos")
        .then(|| path.iter().rfind(|s| s.len() > 5 && s.bytes().all(|b| b.is_ascii_digit())))?
        .map(|s| s.to_string())
}

/// A name for a post without words, different for every post.
fn facebook_name(url: &str) -> String {
    let id = facebook_set_id(url).or_else(|| facebook_photo_id(url)).or_else(|| {
        let long = regex!(r"pfbid\w+").find(url).map(|m| m.as_str());
        let last = || url.split(['?', '#']).next()?.trim_end_matches('/').rsplit('/').next();
        let id = long.or_else(last)?;
        Some(id.chars().skip(id.chars().count().saturating_sub(12)).collect())
    });
    format!("facebook {}", id.unwrap_or_default())
}

/// A post as its own page shows it.
#[derive(Debug, Clone, PartialEq)]
pub struct FacebookPost {
    pub title: String,
    /// The attachments on the page.
    pub media: Vec<Media>,
    /// How many the album has (the page may show fewer).
    pub total: u64,
    /// The album's number.
    pub set: Option<String>,
    /// The only photo, when the page shows it in a smaller size.
    pub photo: Option<String>,
}

/// The page carries other posts too: only the attachments of its own post are read.
pub fn facebook_post(html: &str) -> Option<FacebookPost> {
    let blocks = json_blocks(html, "\"node_v2\"");
    let node = blocks.iter().flat_map(objects).find_map(|o| o.get("node_v2").filter(|n| n.is_object()))?;
    let mut total = 0;
    let mut shown: Vec<&Value> = Vec::new();
    for a in items(&node["attachments"]) {
        let holder = &a["styles"]["attachment"];
        let album = &holder["all_subattachments"];
        let nodes = items(&album["nodes"]);
        if !nodes.is_empty() {
            total += album["count"].as_u64().unwrap_or(0);
        }
        let before = shown.len();
        shown.extend(nodes.iter().map(|n| &n["media"]).filter(|m| m.is_object()));
        if shown.len() == before && holder["media"].is_object() {
            shown.push(&holder["media"]);
        }
    }
    let mut seen = HashSet::new();
    let media: Vec<Media> = shown
        .iter()
        .filter_map(|m| {
            let uri = |k: &str| text(&m[k]["uri"]);
            let small = uri("image").or_else(|| uri("photo_image"));
            let (url, video) = match m["__typename"].as_str()? {
                "Video" => {
                    let keys = ["browser_native_hd_url", "playable_url_quality_hd", "browser_native_sd_url", "playable_url"];
                    let inside = objects(m);
                    (inside.iter().find_map(|o| keys.iter().find_map(|k| text(&o[*k])))?, true)
                }
                "Photo" => (uri("viewer_image").or_else(|| uri("photo_image")).or(small)?, false),
                _ => return None,
            };
            let preview = small.or((!video).then_some(url));
            Some(Media { url: url.into(), video, preview: preview.map(String::from) })
        })
        .filter(|m| seen.insert(m.url.clone()))
        .collect();
    if media.is_empty() {
        return None;
    }
    let words = objects(node).into_iter().find_map(|o| text(&o.get("message")?["text"]));
    let photo = match shown[..] {
        [m] if m["__typename"] == "Photo" && text(&m["viewer_image"]["uri"]).is_none() => text(&m["id"]).map(String::from),
        _ => None,
    };
    Some(FacebookPost {
        title: headline(words, ""),
        media,
        total,
        set: regex!("\"mediaset_token\":\"pcb\\.(\\d+)").captures(html).map(|c| c[1].to_string()),
        photo,
    })
}

/// The post's own address, from its embed page.
pub fn facebook_embed(html: &str) -> Option<String> {
    regex!("https://www\\.facebook\\.com/([\\w.-]+)/posts/(pfbid\\w+|\\d+)[\"?&/]")
        .captures(&html.replace("\\/", "/"))
        .map(|c| format!("https://www.facebook.com/{}/posts/{}", &c[1], &c[2]))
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

/// Collects a page until the end of the script block that holds `marker`.
struct Head<'a> {
    marker: &'a [u8],
    data: Vec<u8>,
    found: bool,
    /// Everything before this was searched.
    from: usize,
}

impl<'a> Head<'a> {
    fn new(marker: &'a str) -> Self {
        Head { marker: marker.as_bytes(), data: Vec::new(), found: false, from: 0 }
    }

    /// True when nothing more is needed.
    fn push(&mut self, piece: &[u8]) -> bool {
        const END: &[u8] = b"</script>";
        self.data.extend_from_slice(piece);
        loop {
            let want = if self.found { END } else { self.marker };
            match self.data[self.from..].windows(want.len()).position(|w| w == want) {
                Some(i) if self.found => {
                    self.data.truncate(self.from + i + END.len());
                    return true;
                }
                Some(i) => {
                    self.found = true;
                    self.from += i + want.len();
                }
                None => {
                    // The next piece may complete a word cut in two.
                    self.from = self.from.max(self.data.len().saturating_sub(want.len() - 1));
                    return self.data.len() >= PAGE_MAX;
                }
            }
        }
    }
}

/// `first`, and `second` beside it when `first` is late or gives nothing.
async fn race<T>(first: impl Future<Output = Option<T>>, late: Duration, second: impl Future<Output = Option<T>>) -> Option<T> {
    let (mut first, mut second) = (std::pin::pin!(first), std::pin::pin!(second));
    match tokio::time::timeout(late, &mut first).await {
        Ok(Some(t)) => return Some(t),
        Ok(None) => return second.await,
        Err(_) => {}
    }
    tokio::select! {
        a = &mut first => match a {
            Some(t) => Some(t),
            None => second.await,
        },
        b = &mut second => match b {
            Some(t) => Some(t),
            None => first.await,
        },
    }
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

    /// With `until`, the page only as far as the script block that holds it: a Facebook page is
    /// up to 11 MB, and its post is in the first half megabyte or so.
    async fn open(&self, url: &str, agent: &str, until: Option<&str>) -> Result<Option<Page>> {
        let mut ask = self.client(url, agent)?.get(url);
        if agent != PLAIN {
            ask = ask
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Sec-Fetch-Mode", "navigate")
                .header("Sec-Fetch-Dest", "document")
                .header("Sec-Fetch-Site", "none")
                .header("Sec-Fetch-User", "?1");
        }
        let mut r = ask.send().await?;
        if r.status() == 404 {
            bail!("gone");
        }
        let at = r.url().to_string();
        if !r.status().is_success() || at.contains("/login") {
            return Ok(None);
        }
        let html = match until {
            None => r.text().await?,
            Some(marker) => {
                let mut head = Head::new(marker);
                while let Some(piece) = r.chunk().await? {
                    if head.push(&piece) {
                        break;
                    }
                }
                tracing::debug!("{url}: {} bytes read", head.data.len());
                String::from_utf8_lossy(&head.data).into_owned()
            }
        };
        Ok(Some(Page { url: at, html }))
    }

    async fn visit<T>(&self, url: &str, agent: &str, tries: u32, read: impl Fn(&Page) -> Option<T>) -> Option<T> {
        self.visit_until(url, agent, tries, None, read).await
    }

    async fn visit_until<T>(&self, url: &str, agent: &str, tries: u32, until: Option<&str>, read: impl Fn(&Page) -> Option<T>) -> Option<T> {
        for n in 0..tries {
            if n > 0 {
                tokio::time::sleep(Duration::from_millis(800)).await;
            }
            match self.open(url, agent, until).await {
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

    /// The embed page first; the post's own page beside it when that is late or refused.
    async fn instagram_raced(&self, code: &str) -> Option<Post> {
        let url = format!("https://www.instagram.com/p/{code}/embed/captioned/");
        let embed = self.visit(&url, PLAIN, 3, |p| instagram_embed(&p.html, code));
        race(embed, Duration::from_secs(2), self.instagram(code, 5)).await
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

    /// A public post's photos in their full size, mostly with one request. None when it can't be
    /// read or is only a video: the link then takes its usual way.
    async fn facebook(&self, url: &str) -> Option<Post> {
        let done = |title: String, media: Vec<Media>| {
            let title = if title.is_empty() { facebook_name(url) } else { title };
            Some(Post { url: url.into(), title, media })
        };
        // A photo of an album, or the album itself.
        if url.contains("set=pcb.")
            && let Some(id) = facebook_set_id(url)
            && let Some(set) = self.facebook_album(&id).await
        {
            return done(String::new(), set);
        }
        if let Some(id) = facebook_photo_id(url) {
            let photo = self.facebook_full(&id, 4, FACEBOOK_WAIT).await?;
            return done(String::new(), vec![Media { preview: Some(photo.clone()), url: photo, video: false }]);
        }
        let post = tokio::time::timeout(FACEBOOK_WAIT, async {
            if let Some(p) = self.facebook_read(url).await {
                return Some(p);
            }
            // Many links ask to sign in, but the public embed page tells the post's own address.
            let real = self.facebook_address(url).await.filter(|r| r != url)?;
            self.facebook_read(&real).await
        })
        .await
        .ok()??;
        if post.total > post.media.len() as u64
            && let Some(id) = &post.set
            && let Some(set) = self.facebook_album(id).await
            && set.len() > post.media.len()
        {
            return done(post.title, set);
        }
        // The photo's page has it larger. When it is late, what we have is enough.
        if let Some(id) = &post.photo
            && let Some(full) = self.facebook_full(id, 2, Duration::from_secs(10)).await
        {
            let preview = post.media[0].preview.clone();
            return done(post.title, vec![Media { url: full, video: false, preview }]);
        }
        if post.media.iter().all(|m| m.video) {
            return None;
        }
        done(post.title, post.media)
    }

    async fn facebook_read(&self, url: &str) -> Option<FacebookPost> {
        self.visit_until(url, BROWSER, 4, Some("\"node_v2\""), |p| facebook_post(&p.html)).await
    }

    async fn facebook_address(&self, url: &str) -> Option<String> {
        let href = percent_encoding::utf8_percent_encode(url, percent_encoding::NON_ALPHANUMERIC);
        let embed = format!("https://www.facebook.com/plugins/post.php?show_text=true&width=500&href={href}");
        self.visit(&embed, BROWSER, 2, |p| facebook_embed(&p.html)).await
    }

    async fn facebook_full(&self, photo: &str, tries: u32, wait: Duration) -> Option<String> {
        let page = format!("https://www.facebook.com/facebook/photos/{photo}");
        let read = self.visit(&page, BROWSER, tries, |p| facebook_photo(&p.html, photo));
        tokio::time::timeout(wait, read).await.ok()?
    }

    /// An album larger than the post's page shows: its list, then every photo from its page.
    async fn facebook_album(&self, id: &str) -> Option<Vec<Media>> {
        let url = format!("https://www.facebook.com/media/set/?set=pcb.{id}");
        let read = self.visit(&url, BROWSER, 4, |p| Some(facebook_set(&p.html)).filter(|s| !s.is_empty()));
        let set = tokio::time::timeout(FACEBOOK_WAIT, read).await.ok()??;
        let media = stream::iter(set)
            .map(|(photo, small)| async move {
                // A photo whose full size doesn't come keeps its display size.
                let full = self.facebook_full(&photo, 4, Duration::from_secs(20)).await;
                Media { url: full.unwrap_or_else(|| small.clone()), video: false, preview: Some(small) }
            })
            .buffered(4)
            .collect()
            .await;
        Some(media)
    }
}

fn extension(m: &Media) -> &'static str {
    // Facebook and Instagram send a JPEG for such an address, whatever its name says.
    if !m.video && m.url.contains("stp=dst-jpg") {
        return "jpg";
    }
    let path = m.url.split(['?', '#']).next().unwrap_or("").to_ascii_lowercase();
    let known = ["jpg", "jpeg", "png", "webp", "gif", "heic", "mp4", "webm", "mov"];
    let found = known.iter().find(|e| path.ends_with(&format!(".{e}"))).copied();
    let asked = ["jpg", "png", "webp"].iter().find(|e| m.url.contains(&format!("format={e}"))).copied();
    found.or(asked).unwrap_or(if m.video { "mp4" } else { "jpg" })
}

/// A caption is not a path: "10/10" must not become "10".
fn flat(title: &str) -> String {
    title.replace(['/', '\\'], "-")
}

fn entries(posts: &[Post]) -> Vec<BatchEntry> {
    let mut used = HashSet::new();
    let mut out = Vec::new();
    for p in posts {
        for (i, m) in p.media.iter().enumerate() {
            let number = if p.media.len() > 1 { format!(" - {:02}", i + 1) } else { String::new() };
            let mut name = sanitize_name(&format!("{}{number}.{}", flat(p.title.trim_end_matches('.')), extension(m)));
            if !used.insert(name.to_lowercase()) {
                let id = p.url.trim_end_matches('/').rsplit('/').next().unwrap_or("2");
                name = sanitize_name(&format!("{}{number} ({id}).{}", flat(&p.title), extension(m)));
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
    pub(crate) async fn mega_address(&self, url: &str) -> Result<String> {
        mega::renewed(&Reader(self).client("https://mega.nz", HONEST)?, url).await
    }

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
            Kind::InstagramPost(code) => r.instagram_raced(code).await.into_iter().collect(),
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

    #[test]
    fn facebook_links() {
        let post = |u: &str| recognize(u) == Some(Kind::FacebookPhotos);
        for u in [
            "https://www.facebook.com/aljazeera/posts/1779813884183729",
            "https://www.facebook.com/natgeo/photos/1770093737821382",
            "https://m.facebook.com/permalink.php?story_fbid=1&id=2",
            "https://www.facebook.com/groups/1/permalink/2/",
            "https://www.facebook.com/share/p/abc/",
            "https://www.facebook.com/share/1AbCdEf/",
            "https://www.facebook.com/photo/?fbid=1&set=pcb.9",
            "https://www.facebook.com/media/set/?set=pcb.9",
        ] {
            assert!(post(u), "{u}");
        }
        for u in [
            "https://www.facebook.com/watch/?v=1",
            "https://www.facebook.com/reel/1212947946147191",
            "https://www.facebook.com/share/r/1AbCdEf/",
            "https://www.facebook.com/share/v/1AbCdEf/",
            "https://www.facebook.com/natgeo",
        ] {
            assert!(!post(u), "{u}");
        }
        assert!(Kind::FacebookPhotos.ours());
        assert_eq!(facebook_set_id("https://www.facebook.com/a/posts/123?x=1").as_deref(), Some("123"));
        assert_eq!(facebook_set_id("https://facebook.com/photo/?fbid=1&set=pcb.9").as_deref(), Some("9"));
        assert_eq!(facebook_set_id("https://facebook.com/a/posts/5?set=pcb.9").as_deref(), Some("9"));
        assert_eq!(
            facebook_photo_id("https://www.facebook.com/natgeo/photos/a.1/1770093737821382/").as_deref(),
            Some("1770093737821382")
        );
        assert_eq!(facebook_photo_id("https://facebook.com/photo/?fbid=17&set=a.9").as_deref(), Some("17"));
        assert_eq!(facebook_photo_id("https://www.facebook.com/a/posts/1770093737821382"), None);
        assert_eq!(facebook_name("https://www.facebook.com/share/p/abc/?x=1"), "facebook abc");
    }

    #[test]
    fn a_facebook_page_gives_only_its_own_post() {
        let page = r#"<script type="application/json">{"node_v2":{"attachments":[{"styles":{"attachment":{"all_subattachments":{"count":3,"nodes":[{"media":{"__typename":"Photo","id":"1","image":{"uri":"https://f/s.jpg"},"viewer_image":{"uri":"https://f/b.jpg"}}}]}}}}]},"mediaset_token":"pcb.77"}</script>
            <script type="application/json">{"node_v2":{"attachments":[{"styles":{"attachment":{"media":{"__typename":"Photo","id":"9","photo_image":{"uri":"https://f/other.jpg"}}}}}]}}</script>"#;
        let p = facebook_post(page).unwrap();
        assert_eq!(p.media, vec![Media { url: "https://f/b.jpg".into(), video: false, preview: Some("https://f/s.jpg".into()) }]);
        assert_eq!((p.total, p.set.as_deref(), p.photo), (3, Some("77"), None));

        let block = |media: &str| {
            format!(r#"<script type="application/json">{{"node_v2":{{"story":{{"message":{{"text":"Words\nmore"}}}},"attachments":[{{"styles":{{"attachment":{{"media":{media}}}}}}}]}}}}</script>"#)
        };
        let one = facebook_post(&block(r#"{"__typename":"Photo","id":"9","photo_image":{"uri":"https://f/p.jpg"}}"#)).unwrap();
        assert_eq!((one.title.as_str(), one.photo.as_deref()), ("Words", Some("9")));
        let video = facebook_post(&block(r#"{"__typename":"Video","id":"9","x":{"playable_url":"https://f/sd.mp4","browser_native_hd_url":"https://f/hd.mp4"}}"#)).unwrap();
        assert_eq!((video.media[0].url.as_str(), video.media[0].video), ("https://f/hd.mp4", true));
        assert!(facebook_post("<html></html>").is_none());

        assert_eq!(
            facebook_embed(r#"<a href="https:\/\/www.facebook.com\/aljazeera\/posts\/177?ref=embed">"#).as_deref(),
            Some("https://www.facebook.com/aljazeera/posts/177")
        );
    }

    #[test]
    fn a_picture_is_named_as_what_it_is() {
        let m = |url: &str, video| Media { url: url.into(), video, preview: None };
        assert_eq!(extension(&m("https://f/1_n.png?stp=dst-jpg_tt6&x=1", false)), "jpg");
        assert_eq!(extension(&m("https://f/1_n.png?x=1", false)), "png");
        assert_eq!(extension(&m("https://f/v?x=1", true)), "mp4");
    }

    #[test]
    fn facebook_albums_and_photos() {
        let set = r#"<script type="application/json">{"x":{"album":{"media":{"edges":[{"node":{"id":"11","image":{"uri":"https://f/11.jpg"}}}]}}}}</script>"#;
        assert_eq!(facebook_set(set), vec![("11".to_string(), "https://f/11.jpg".to_string())]);
        let photo = r#"<script type="application/json">{"a":{"id":"11","image":{"uri":"https://f/small.jpg","width":100}},"b":{"id":"11","viewer_image":{"uri":"https://f/big.jpg","width":1080}}}</script>"#;
        assert_eq!(facebook_photo(photo, "11").as_deref(), Some("https://f/big.jpg"));
    }

    #[test]
    fn a_page_is_read_only_to_the_end_of_its_block() {
        let page = b"<script>a</script><script>{\"node_v2\":1}</script><script>the rest</script>";
        let want = b"<script>a</script><script>{\"node_v2\":1}</script>";
        // Whatever the pieces are, also when a word is cut in two.
        for size in 1..=page.len() {
            let mut head = Head::new("\"node_v2\"");
            assert!(page.chunks(size).any(|p| head.push(p)), "{size}");
            assert_eq!(head.data, want, "{size}");
        }
        let mut head = Head::new("\"missing\"");
        assert!(!page.chunks(7).any(|p| head.push(p)));
        assert_eq!(head.data, page);
    }

    #[test]
    fn an_instagram_embed_is_whole_or_nothing() {
        let page = |slides: &str| {
            let post = format!(r#"{{"gql_data":{{"shortcode_media":{{"edge_media_to_caption":{{"edges":[{{"node":{{"text":"first\nsecond"}}}}]}},"edge_sidecar_to_children":{{"edges":[{slides}]}}}}}}}}"#);
            format!("<script>x({{\"contextJSON\":{}}})</script>", serde_json::to_string(&post).unwrap())
        };
        let two = r#"{"node":{"is_video":false,"display_url":"https://c/1.jpg"}},{"node":{"is_video":true,"display_url":"https://c/2.jpg","video_url":"https://c/2.mp4"}}"#;
        let p = instagram_embed(&page(two), "Ab").unwrap();
        assert_eq!(p.title, "first");
        assert_eq!(p.media.iter().map(|m| m.url.as_str()).collect::<Vec<_>>(), ["https://c/1.jpg", "https://c/2.mp4"]);
        let missing = format!(r#"{two},{{"node":{{"is_video":true,"display_url":"https://c/3.jpg"}}}}"#);
        assert_eq!(instagram_embed(&page(&missing), "Ab"), None);
        assert_eq!(instagram_embed("<html></html>", "Ab"), None);
    }

    #[tokio::test(start_paused = true)]
    async fn the_second_way_starts_when_the_first_is_late() {
        let after = |s: u64, v: Option<u32>| async move {
            tokio::time::sleep(Duration::from_secs(s)).await;
            v
        };
        let late = Duration::from_secs(2);
        assert_eq!(race(after(1, Some(1)), late, after(0, Some(2))).await, Some(1));
        assert_eq!(race(after(1, None), late, after(9, Some(2))).await, Some(2));
        assert_eq!(race(after(9, Some(1)), late, after(1, Some(2))).await, Some(2));
        assert_eq!(race(after(5, Some(1)), late, after(1, None)).await, Some(1));
        assert_eq!(race(after(5, None), late, after(1, None)).await, None);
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
            let started = std::time::Instant::now();
            let found = core.social_entries(l).await;
            println!("   {:.1}s", started.elapsed().as_secs_f32());
            match found {
                Ok(Some((t, e))) => {
                    println!("OK {l}\n   {t} · {} files", e.len());
                    for x in e.iter().take(3) {
                        println!("   {} {}", x.file_name, x.url.chars().take(90).collect::<String>());
                    }
                }
                Ok(None) => {
                    let ctx = dalw_video::RequestContext::default();
                    // Straight to yt-dlp: the window would also want Deno, which only YouTube needs.
                    let probe = core.0.video.probe(l, &ctx).await.map_err(|e| e.to_string());
                    let brief = probe.map(|p| serde_json::to_value(p).unwrap()).map(|p| format!("{} · {} choices", p["title"], items(&p["choices"]).len()));
                    println!("-- {l}: the usual way: {brief:?} {:.1}s", started.elapsed().as_secs_f32());
                }
                Err(e) => println!("-- {l}: {e:#}"),
            }
        }
    }
}
