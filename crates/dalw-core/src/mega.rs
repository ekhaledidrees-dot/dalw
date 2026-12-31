//! Public MEGA links, without an account. The key is in the link itself, so the names and the
//! files are decrypted here. The free transfer quota is MEGA's: when it runs out Dalw says so.
//!
//! © 2026 Khaled Idrees · https://khaledidrees.com

use std::io::{Read, Write};
use std::path::Path;
use std::sync::LazyLock;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::Duration;

use aes::Aes128;
use aes::cipher::{Array, BlockCipherDecrypt, BlockCipherEncrypt, KeyInit};
use anyhow::{Result, anyhow, bail};
use base64::Engine as _;
use regex::Regex;
use serde_json::{Value, json};

/// Marks a download whose file must be decrypted once it is whole: `…#dalw-mega=<key>`.
/// A fragment never leaves the computer.
const MARK: &str = "#dalw-mega=";
/// The link the address came from, so an expired one can be asked for again.
const FROM: &str = "&from=";
const API: &str = "https://g.api.mega.co.nz/cs";

#[derive(Debug, Clone, PartialEq)]
pub struct Link {
    folder: bool,
    id: String,
    key: String,
    only: Option<String>,
}

pub fn parse(url: &str) -> Option<Link> {
    static NEW: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"mega(?:\.co)?\.nz/(file|folder)/([\w-]+)#([\w-]+)(?:/(?:file|folder)/([\w-]+))?")
            .unwrap()
    });
    static OLD: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"mega(?:\.co)?\.nz/#(F?)!([\w-]+)!([\w-]+)(?:!([\w-]+))?").unwrap()
    });
    let (c, folder) = match NEW.captures(url) {
        Some(c) => {
            let folder = &c[1] == "folder";
            (c, folder)
        }
        None => {
            let c = OLD.captures(url)?;
            let folder = &c[1] == "F";
            (c, folder)
        }
    };
    Some(Link {
        folder,
        id: c[2].into(),
        key: c[3].into(),
        only: c.get(4).map(|m| m.as_str().into()),
    })
}

fn decode(text: &str) -> Result<Vec<u8>> {
    Ok(base64::engine::general_purpose::URL_SAFE_NO_PAD
        .decode(text.replace(',', "").trim_end_matches('='))?)
}

fn cipher(key: &[u8; 16]) -> Aes128 {
    Aes128::new(&Array::from(*key))
}

fn xor(a: &mut [u8; 16], b: &[u8]) {
    for (x, y) in a.iter_mut().zip(b) {
        *x ^= y;
    }
}

/// A file's 32-byte key folds into 16; a folder's 16 bytes stay as they are.
fn aes_key(key: &[u8]) -> [u8; 16] {
    let mut out = [0u8; 16];
    out.copy_from_slice(&key[..16]);
    if key.len() == 32 {
        xor(&mut out, &key[16..]);
    }
    out
}

/// Keys inside a folder are encrypted with the folder's key.
fn unwrap_key(wrapped: &[u8], folder: &[u8]) -> Option<Vec<u8>> {
    if wrapped.is_empty() || !wrapped.len().is_multiple_of(16) || folder.len() != 16 {
        return None;
    }
    let aes = cipher(&aes_key(folder));
    let mut out = wrapped.to_vec();
    for block in out.chunks_exact_mut(16) {
        let mut b: [u8; 16] = block.try_into().ok()?;
        let mut a = Array::from(b);
        aes.decrypt_block(&mut a);
        b.copy_from_slice(&a);
        block.copy_from_slice(&b);
    }
    Some(out)
}

/// The file's name. `None`: the key is wrong.
fn name(attributes: &str, key: &[u8]) -> Option<String> {
    let data = decode(attributes).ok()?;
    if data.is_empty() || !data.len().is_multiple_of(16) {
        return None;
    }
    let aes = cipher(&aes_key(key));
    let mut before = [0u8; 16];
    let mut plain = Vec::with_capacity(data.len());
    for block in data.chunks_exact(16) {
        let mut a = Array::from(<[u8; 16]>::try_from(block).ok()?);
        aes.decrypt_block(&mut a);
        let mut b = [0u8; 16];
        b.copy_from_slice(&a);
        xor(&mut b, &before);
        before.copy_from_slice(block);
        plain.extend_from_slice(&b);
    }
    let text = String::from_utf8_lossy(&plain);
    let json = text.strip_prefix("MEGA")?;
    let v: Value = serde_json::from_str(&json[..=json.rfind('}')?]).ok()?;
    Some(v.get("n")?.as_str()?.to_string())
}

/// A file ready to download: `url` carries the key for [`finish`].
pub struct File {
    pub name: String,
    pub size: u64,
    pub url: String,
}

struct Node {
    handle: String,
    name: String,
    size: u64,
    key: Vec<u8>,
}

async fn call(http: &reqwest::Client, request: Value, folder: Option<&str>) -> Result<Value> {
    static SEQ: AtomicU64 = AtomicU64::new(1);
    for attempt in 0..4u32 {
        let mut url = url::Url::parse(API)?;
        url.query_pairs_mut()
            .append_pair("id", &SEQ.fetch_add(1, Ordering::Relaxed).to_string());
        if let Some(f) = folder {
            url.query_pairs_mut().append_pair("n", f);
        }
        let resp = http.post(url).body(json!([request]).to_string()).send().await?;
        if resp.status().as_u16() == 509 {
            bail!("MEGA's free transfer quota is used up. Try again later.");
        }
        let root: Value = serde_json::from_str(&resp.error_for_status()?.text().await?)?;
        let first = match root {
            Value::Array(mut a) if !a.is_empty() => a.swap_remove(0),
            other => other,
        };
        let code = first.as_i64().or_else(|| first.get("e").and_then(Value::as_i64));
        match code {
            None => return Ok(first),
            Some(-3 | -18) => tokio::time::sleep(Duration::from_millis(1500 << attempt)).await,
            Some(-17 | -4) => bail!("MEGA's free transfer quota is used up. Try again later."),
            Some(-9 | -11 | -16 | -8 | -2) => bail!("This MEGA link is gone or not public."),
            Some(c) => bail!("MEGA refused the link ({c})."),
        }
    }
    bail!("MEGA is busy. Try again in a minute.")
}

async fn nodes(http: &reqwest::Client, link: &Link) -> Result<Vec<Node>> {
    let folder = decode(&link.key)?;
    if folder.len() != 16 {
        bail!("The MEGA link has no valid key.");
    }
    let reply = call(http, json!({"a":"f","c":1,"r":1,"ca":1}), Some(&link.id)).await?;
    let list = reply.get("f").and_then(Value::as_array).cloned().unwrap_or_default();
    Ok(list
        .iter()
        .filter(|n| n.get("t").and_then(Value::as_i64) == Some(0))
        .filter_map(|n| {
            // A node can carry several keys: the right one is the one that reads its name.
            let (key, name) = n.get("k")?.as_str()?.split('/').find_map(|pair| {
                let wrapped = decode(pair.rsplit(':').next()?).ok()?;
                let key = unwrap_key(&wrapped, &folder).filter(|k| k.len() == 32)?;
                let name = name(n.get("a")?.as_str()?, &key)?;
                Some((key, name))
            })?;
            Some(Node {
                handle: n.get("h")?.as_str()?.into(),
                name,
                size: n.get("s").and_then(Value::as_u64).unwrap_or(0),
                key,
            })
        })
        .collect())
}

fn marked(url: &str, key: &[u8], link: &Link, node: Option<&str>) -> String {
    let from = if link.folder {
        format!("https://mega.nz/folder/{}#{}/file/{}", link.id, link.key, node.unwrap_or_default())
    } else {
        format!("https://mega.nz/file/{}#{}", link.id, link.key)
    };
    format!("{url}{MARK}{}{FROM}{}", hex::encode(key), hex::encode(from))
}

/// The public link a download came from.
pub fn origin(url: &str) -> Option<Link> {
    let (_, from) = url.split_once(MARK)?.1.split_once(FROM)?;
    parse(&String::from_utf8(hex::decode(from).ok()?).ok()?)
}

/// A new address for a download whose old one ran out.
pub async fn renewed(http: &reqwest::Client, url: &str) -> Result<String> {
    let link = origin(url).ok_or_else(|| anyhow!("no MEGA link"))?;
    let mut files = files(http, &link).await?;
    if files.len() != 1 {
        bail!("This MEGA link is gone or not public.");
    }
    Ok(files.remove(0).url)
}

/// The link's files with addresses that work for a few hours.
pub async fn files(http: &reqwest::Client, link: &Link) -> Result<Vec<File>> {
    if !link.folder {
        let key = decode(&link.key)?;
        if key.len() != 32 {
            bail!("The MEGA link has no valid key.");
        }
        let r = call(http, json!({"a":"g","g":1,"ssl":2,"p":link.id}), None).await?;
        let get = |k: &str| r.get(k).and_then(Value::as_str);
        let url = get("g").ok_or_else(|| anyhow!("MEGA gave no address for this file."))?;
        let name = get("at")
            .and_then(|a| name(a, &key))
            .ok_or_else(|| anyhow!("The key in the MEGA link is wrong."))?;
        return Ok(vec![File {
            name,
            size: r.get("s").and_then(Value::as_u64).unwrap_or(0),
            url: marked(url, &key, link, None),
        }]);
    }
    let mut out = Vec::new();
    let mut nodes = nodes(http, link).await?;
    nodes.retain(|n| link.only.as_ref().is_none_or(|o| *o == n.handle));
    nodes.sort_by(|a, b| a.name.cmp(&b.name));
    // Every file needs its own address; a folder with thousands is asked for its first ones.
    for n in nodes.into_iter().take(200) {
        let r = call(http, json!({"a":"g","g":1,"ssl":2,"n":n.handle}), Some(&link.id)).await?;
        if let Some(url) = r.get("g").and_then(Value::as_str) {
            out.push(File { name: n.name, size: n.size, url: marked(url, &n.key, link, Some(&n.handle)) });
        }
    }
    Ok(out)
}

/// The key of a download that has to be decrypted.
pub fn key_of(url: &str) -> Option<Vec<u8>> {
    let rest = url.split_once(MARK)?.1;
    let key = hex::decode(rest.split_once(FROM).map_or(rest, |(k, _)| k)).ok()?;
    (key.len() == 32).then_some(key)
}

/// Decrypts a finished download in its place and checks MEGA's own fingerprint of the file.
/// The encrypted file stays untouched when anything goes wrong.
pub fn finish(path: &Path, key: &[u8]) -> Result<()> {
    let dir = path.parent().ok_or_else(|| anyhow!("no folder"))?;
    let mut out = tempfile::NamedTempFile::new_in(dir)?;
    {
        let input = std::io::BufReader::with_capacity(1 << 20, std::fs::File::open(path)?);
        let mut w = std::io::BufWriter::with_capacity(1 << 20, out.as_file_mut());
        if !decrypt(input, &mut w, key)? {
            bail!("The MEGA file arrived damaged. Download it again.");
        }
        w.flush()?;
    }
    out.as_file().sync_all()?;
    out.persist(path).map_err(|e| e.error)?;
    Ok(())
}

fn fill(input: &mut impl Read, buf: &mut [u8]) -> std::io::Result<usize> {
    let mut n = 0;
    while n < buf.len() {
        match input.read(&mut buf[n..])? {
            0 => break,
            k => n += k,
        }
    }
    Ok(n)
}

/// AES-CTR, with the chunked CBC-MAC MEGA keeps in the key. `false`: the check failed.
fn decrypt(mut input: impl Read, out: &mut impl Write, key: &[u8]) -> Result<bool> {
    let aes = cipher(&aes_key(key));
    let mut counter = [0u8; 16];
    counter[..8].copy_from_slice(&key[16..24]);
    let mut start = [0u8; 16];
    start[..8].copy_from_slice(&key[16..24]);
    start[8..].copy_from_slice(&key[16..24]);
    let encrypt = |b: [u8; 16]| -> [u8; 16] {
        let mut a = Array::from(b);
        aes.encrypt_block(&mut a);
        let mut o = [0u8; 16];
        o.copy_from_slice(&a);
        o
    };
    let mut total = [0u8; 16];
    let mut block_no = 0u64;
    // Chunks grow by 128 KiB up to 1 MiB and stay there.
    let mut buf = vec![0u8; 8 * 131_072];
    for n in 1.. {
        let want = n.min(8) * 131_072;
        let got = fill(&mut input, &mut buf[..want])?;
        if got == 0 {
            break;
        }
        let mut mac = start;
        for block in buf[..got].chunks_mut(16) {
            counter[8..].copy_from_slice(&block_no.to_be_bytes());
            block_no += 1;
            for (b, k) in block.iter_mut().zip(encrypt(counter)) {
                *b ^= k;
            }
            xor(&mut mac, block);
            mac = encrypt(mac);
        }
        xor(&mut total, &mac);
        total = encrypt(total);
        out.write_all(&buf[..got])?;
        if got < want {
            break;
        }
    }
    Ok((0..4).all(|i| total[i] ^ total[i + 4] == key[24 + i] && total[8 + i] ^ total[12 + i] == key[28 + i]))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn links() {
        let l = parse("https://mega.nz/file/abc123#KEY-_x").unwrap();
        assert!(!l.folder && l.id == "abc123" && l.key == "KEY-_x");
        let l = parse("https://mega.nz/folder/f1#k1/file/n1").unwrap();
        assert!(l.folder && l.only.as_deref() == Some("n1"));
        assert!(parse("https://mega.nz/#F!f1!k1").unwrap().folder);
        assert!(parse("https://mega.nz/pro").is_none());
    }

    /// Encrypt with the same scheme, then decrypt: the bytes and the fingerprint agree, and a
    /// changed byte is noticed.
    #[test]
    fn decrypts_and_checks() {
        let plain: Vec<u8> = (0..1_700_003u32).map(|i| (i * 31 % 251) as u8).collect();
        let mut key: Vec<u8> = (0..32u8).map(|i| i.wrapping_mul(7).wrapping_add(3)).collect();
        // The stored key is folded with its second half, so the real AES key follows any
        // change of the MAC: find the MAC with the key that will be used.
        let real = aes_key(&key);
        let aes = cipher(&real);
        let enc = |b: [u8; 16]| {
            let mut a = Array::from(b);
            aes.encrypt_block(&mut a);
            let mut o = [0u8; 16];
            o.copy_from_slice(&a);
            o
        };
        let nonce: [u8; 8] = key[16..24].try_into().unwrap();
        let mut start = [0u8; 16];
        start[..8].copy_from_slice(&nonce);
        start[8..].copy_from_slice(&nonce);
        let (mut total, mut at, mut n) = ([0u8; 16], 0, 1usize);
        while at < plain.len() {
            let end = (at + n.min(8) * 131_072).min(plain.len());
            let mut mac = start;
            for b in plain[at..end].chunks(16) {
                xor(&mut mac, b);
                mac = enc(mac);
            }
            xor(&mut total, &mac);
            total = enc(total);
            at = end;
            n += 1;
        }
        for i in 0..4 {
            key[24 + i] = total[i] ^ total[i + 4];
            key[28 + i] = total[8 + i] ^ total[12 + i];
        }
        for i in 0..16 {
            key[i] = real[i] ^ key[16 + i];
        }
        let mut secret = plain.clone();
        for (no, b) in secret.chunks_mut(16).enumerate() {
            let mut c = [0u8; 16];
            c[..8].copy_from_slice(&nonce);
            c[8..].copy_from_slice(&(no as u64).to_be_bytes());
            for (x, k) in b.iter_mut().zip(enc(c)) {
                *x ^= k;
            }
        }
        let dir = tempfile::tempdir().unwrap();
        let p = dir.path().join("a.bin");
        std::fs::write(&p, &secret).unwrap();
        let link = parse("https://mega.nz/folder/f1#k1").unwrap();
        let url = marked("https://x/dl", &key, &link, Some("n1"));
        assert!(origin(&url).unwrap().only.as_deref() == Some("n1"));
        assert!(key_of(&format!("https://x/dl{MARK}{}", hex::encode(&key))).as_ref() == Some(&key));
        finish(&p, &key_of(&url).unwrap()).unwrap();
        assert!(std::fs::read(&p).unwrap() == plain);
        secret[5] ^= 1;
        std::fs::write(&p, &secret).unwrap();
        assert!(finish(&p, &key).is_err());
        assert!(std::fs::read(&p).unwrap() == secret);
    }
}
