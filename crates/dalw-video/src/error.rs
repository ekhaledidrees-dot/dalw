use std::path::PathBuf;

use crate::tools::Tool;

/// Errors produced by the video backend.
#[derive(Debug, thiserror::Error)]
pub enum VideoError {
    #[error("I/O error: {0}")]
    Io(#[from] std::io::Error),

    #[error("HTTP error: {0}")]
    Http(#[from] reqwest::Error),

    #[error("HTTP status {status} for {url}")]
    HttpStatus { status: u16, url: String },

    #[error("JSON error: {0}")]
    Json(#[from] serde_json::Error),

    #[error("{0} is not available (install it or set a custom path)")]
    ToolMissing(Tool),

    #[error("{tool} failed{}: {message}{}", exit_suffix(*code), hint(message))]
    ToolFailed {
        tool: Tool,
        code: Option<i32>,
        message: String,
    },

    #[error("checksum mismatch for {file}: expected {expected}, got {actual}")]
    ChecksumMismatch {
        file: String,
        expected: String,
        actual: String,
    },

    #[error("checksum for {0} not found in the published checksum file")]
    ChecksumMissing(String),

    #[error("archive error: {0}")]
    Archive(String),

    #[error("unsupported: {0}")]
    Unsupported(String),

    #[error("the video is DRM protected")]
    Drm,

    #[error("operation cancelled")]
    Cancelled,

    #[error("missing input file for post-processing: {0}")]
    MissingInput(PathBuf),

    /// A Tools job that can't be done, for a sentence in the UI.
    #[error("{0:?}")]
    Media(crate::media::MediaProblem),

    #[error("{0}")]
    Other(String),
}

pub type Result<T, E = VideoError> = std::result::Result<T, E>;

impl VideoError {
    /// True when the failure is the user's cancellation rather than an error.
    pub fn is_cancelled(&self) -> bool {
        matches!(self, VideoError::Cancelled)
    }

    /// yt-dlp stopped because it couldn't read the cookies of the browser set under
    /// "Cookies from browser" (it then fails every video, also those that need no login).
    pub fn is_cookie_read_failure(&self) -> bool {
        matches!(self, VideoError::ToolFailed { tool: Tool::YtDlp, message, .. } if cookie_read_failure(message))
    }

    /// YouTube rejected the browser session the extension passed along (out-of-sync or
    /// rotated account cookies); the same video works without them.
    pub fn is_rejected_youtube_session(&self) -> bool {
        matches!(self, VideoError::ToolFailed { tool: Tool::YtDlp, message, .. } if {
            let m = message.to_ascii_lowercase();
            m.contains("the page needs to be reloaded")
                || m.contains("requested format is not available")
                || m.contains("cookies are no longer valid")
        })
    }

    /// yt-dlp met a sign-in page or something it couldn't name. Not when the network, the
    /// site's limits or the video itself (removed, protected, unsupported) are the reason:
    /// asking again changes nothing there.
    pub(crate) fn may_pass_next_time(&self) -> bool {
        let VideoError::ToolFailed { tool: Tool::YtDlp, message, .. } = self else {
            return false;
        };
        let m = message.to_ascii_lowercase();
        let has = |words: &[&str]| words.iter().any(|w| m.contains(w));
        if has(&[
            "no space left", "drm protected", "drm-protected", "has drm",
            "failed to resolve", "name resolution", "getaddrinfo", "network is unreachable", "connection refused",
            "timed out", "timeout", "connection reset", "failed to connect", "remote end closed",
            "too many requests", "http error 429", "rate-limit", "rate limit", "blocked", "http error 403",
        ]) || self.is_cookie_read_failure()
        {
            return false;
        }
        has(&["log in", "login", "logged-in", "logged in", "private video", "error 401"])
            || !has(&[
                "unsupported url", "no suitable extractor", "no video formats", "no media",
                "http error 404", "http error 410", "not found", "has been removed", "unavailable", "does not exist", "deleted", "not available",
            ])
    }

    /// This error came from the retry without browser cookies after `first` (a cookie read
    /// failure): keep both, so the message explains why the cookies were missing.
    pub fn after_cookie_read_failure(self, first: &VideoError) -> VideoError {
        match (self, first) {
            (
                VideoError::ToolFailed {
                    tool,
                    code,
                    message,
                },
                VideoError::ToolFailed { message: why, .. },
            ) => VideoError::ToolFailed {
                tool,
                code,
                message: format!("{message} (tried without browser cookies: {why})"),
            },
            (e, _) => e,
        }
    }
}

/// yt-dlp's messages when it can't load cookies from a browser: Chromium browsers on Windows
/// keep the database locked while running and encrypt it (app-bound encryption), or the
/// browser / profile isn't there.
fn cookie_read_failure(message: &str) -> bool {
    let m = message.to_ascii_lowercase();
    m.contains("cookie database")
        || m.contains("cookies database")
        || m.contains("failed to decrypt with dpapi")
        || m.contains("failed to load cookies")
}

fn hint(message: &str) -> &'static str {
    if cookie_read_failure(message) {
        "

Tip: Dalw couldn't read the cookies of the browser chosen under Settings → Video & streams → Cookies from browser. Chrome, Edge and other Chromium browsers on Windows lock and encrypt them: close that browser and try again, choose Firefox, or set it to None. Videos sent from the Dalw browser extension bring the page's cookies with them."
    } else {
        login_hint(message)
    }
}

fn exit_suffix(code: Option<i32>) -> String {
    code.map(|c| format!(" (exit code {c})"))
        .unwrap_or_default()
}

/// Sites that need an account: point the user at the cookies setting.
fn login_hint(message: &str) -> &'static str {
    let m = message.to_ascii_lowercase();
    if m.contains("logged-in")
        || m.contains("log in")
        || m.contains("login")
        || m.contains("cookies")
        || m.contains("sign in")
    {
        "

Tip: sign in to the site in your browser, then choose that browser under Settings → Video & streams → Use cookies from browser."
    } else {
        ""
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_a_passing_refusal_is_asked_again() {
        let e = |m: &str| VideoError::ToolFailed { tool: Tool::YtDlp, code: Some(1), message: m.into() };
        assert!(e("ERROR: [facebook] 1: You need to log in to access this content").may_pass_next_time());
        assert!(e("ERROR: [facebook] 14290404410: Cannot parse data").may_pass_next_time());
        for m in [
            "ERROR: Unable to download webpage: timed out",
            "ERROR: HTTP Error 429: Too Many Requests",
            "ERROR: HTTP Error 404: Not Found",
            "ERROR: Unsupported URL: https://www.facebook.com/x",
        ] {
            assert!(!e(m).may_pass_next_time(), "{m}");
        }
        assert!(!VideoError::Cancelled.may_pass_next_time());
        assert!(crate::probe::is_facebook("https://m.facebook.com/reel/1"));
        assert!(crate::probe::is_facebook("https://fb.watch/x/"));
        assert!(!crate::probe::is_facebook("https://notfacebook.com/reel/1"));
    }
}
