use std::collections::HashMap;
use std::io::{Read, Seek, SeekFrom};
use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::{Arc, Mutex, OnceLock};

use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jint, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use librespot_audio::{AudioDecrypt, AudioFile};
use librespot_core::authentication::Credentials;
use librespot_core::cache::Cache;
use librespot_core::config::SessionConfig;
use librespot_core::{Session, SpotifyId, SpotifyUri};
use librespot_metadata::audio::{AudioFileFormat, AudioFiles, AudioItem};
use log::{debug, error, info, warn};
use serde::Serialize;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::net::{TcpListener, TcpStream};
use tokio::runtime::Runtime;
use tokio::sync::RwLock;

const SPOTIFY_OGG_HEADER_END: u64 = 0xa7;
const KEYMASTER_CLIENT_ID: &str = "65b708073fc0480ea92a077233ca87bd";
const MAX_ACTIVE_TRACKS: usize = 4;

struct EngineState {
    runtime: Runtime,
    cache_dir: PathBuf,
    files_dir: PathBuf,
    cache: Mutex<Option<Cache>>,
    session: RwLock<Option<Session>>,
    stream_port: u16,
    tracks: tokio::sync::Mutex<HashMap<String, Arc<ResolvedTrack>>>,
}

struct ResolvedTrack {
    format: AudioFileFormat,
    kbps: u32,
    mime: &'static str,
    header_offset: u64,
    content_length: u64,
    duration_ms: u32,
    reader: Arc<Mutex<AudioDecrypt<AudioFile>>>,
    last_used_seq: Mutex<u64>,
}

static ENGINE: OnceLock<EngineState> = OnceLock::new();
static TRACK_SEQ: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(1);

#[derive(Serialize)]
struct ConnectResult {
    ok: bool,
    username: Option<String>,
    premium: bool,
    product_type: Option<String>,
    error: Option<String>,
}

#[derive(Serialize)]
struct TrackResolveResult {
    ok: bool,
    url: Option<String>,
    format: Option<String>,
    kbps: Option<u32>,
    mime: Option<String>,
    size: Option<u64>,
    duration_ms: Option<u32>,
    error: Option<String>,
}

fn init_logger() {
    android_logger::init_once(
        android_logger::Config::default()
            .with_max_level(log::LevelFilter::Info)
            .with_tag("BitChordSpotifyRust"),
    );
}

fn build_cache(files_dir: &PathBuf, cache_dir: &PathBuf) -> Option<Cache> {
    let cred_dir = files_dir.join("spotify_creds");
    let audio_dir = cache_dir.join("librespot_audio");
    let _ = std::fs::create_dir_all(&cred_dir);
    let _ = std::fs::create_dir_all(&audio_dir);
    // Keep up to 256 MiB in librespot chunk cache alongside Vers's own AudioCache.
    match Cache::new(Some(&cred_dir), None::<&PathBuf>, Some(&audio_dir), Some(256 * 1024 * 1024)) {
        Ok(c) => Some(c),
        Err(e) => {
            warn!("Failed to initialize librespot cache: {e}");
            None
        }
    }
}

fn make_session_config(files_dir: &PathBuf) -> SessionConfig {
    let tmp = files_dir.join("librespot_tmp");
    let _ = std::fs::create_dir_all(&tmp);
    let mut cfg = SessionConfig::default();
    // Match OAuth PKCE client id so access_token + reusable credentials stay aligned.
    cfg.client_id = KEYMASTER_CLIENT_ID.to_string();
    cfg.tmp_dir = tmp;
    cfg
}

fn format_candidates(quality: &str) -> &'static [AudioFileFormat] {
    match quality {
        "lossless" => &[
            AudioFileFormat::FLAC_FLAC_24BIT,
            AudioFileFormat::FLAC_FLAC,
            AudioFileFormat::OGG_VORBIS_320,
            AudioFileFormat::AAC_320,
            AudioFileFormat::MP3_320,
            AudioFileFormat::OGG_VORBIS_160,
            AudioFileFormat::AAC_160,
            AudioFileFormat::MP4_128,
            AudioFileFormat::MP3_256,
            AudioFileFormat::MP3_160,
            AudioFileFormat::OGG_VORBIS_96,
            AudioFileFormat::MP3_96,
            AudioFileFormat::AAC_48,
            AudioFileFormat::AAC_24,
        ],
        "high" => &[
            AudioFileFormat::OGG_VORBIS_160,
            AudioFileFormat::AAC_160,
            AudioFileFormat::MP4_128,
            AudioFileFormat::MP3_160,
            AudioFileFormat::OGG_VORBIS_320,
            AudioFileFormat::AAC_320,
            AudioFileFormat::MP3_256,
            AudioFileFormat::OGG_VORBIS_96,
            AudioFileFormat::MP3_96,
            AudioFileFormat::AAC_48,
            AudioFileFormat::AAC_24,
        ],
        "low" => &[
            AudioFileFormat::OGG_VORBIS_96,
            AudioFileFormat::MP3_96,
            AudioFileFormat::AAC_48,
            AudioFileFormat::AAC_24,
            AudioFileFormat::OGG_VORBIS_160,
            AudioFileFormat::MP4_128,
            AudioFileFormat::MP3_160,
        ],
        _ => &[
            AudioFileFormat::OGG_VORBIS_320,
            AudioFileFormat::AAC_320,
            AudioFileFormat::MP3_320,
            AudioFileFormat::MP3_256,
            AudioFileFormat::OGG_VORBIS_160,
            AudioFileFormat::AAC_160,
            AudioFileFormat::MP4_128,
            AudioFileFormat::MP3_160,
            AudioFileFormat::OGG_VORBIS_96,
            AudioFileFormat::MP3_96,
            AudioFileFormat::AAC_48,
            AudioFileFormat::AAC_24,
        ],
    }
}

fn format_kbps(format: AudioFileFormat) -> u32 {
    match format {
        AudioFileFormat::AAC_24 | AudioFileFormat::XHE_AAC_24 => 24,
        AudioFileFormat::XHE_AAC_16 => 16,
        AudioFileFormat::XHE_AAC_12 => 12,
        AudioFileFormat::AAC_48 => 48,
        AudioFileFormat::OGG_VORBIS_96 | AudioFileFormat::MP3_96 => 96,
        AudioFileFormat::MP4_128 => 128,
        AudioFileFormat::OGG_VORBIS_160
        | AudioFileFormat::MP3_160
        | AudioFileFormat::MP3_160_ENC
        | AudioFileFormat::AAC_160 => 160,
        AudioFileFormat::MP3_256 => 256,
        AudioFileFormat::OGG_VORBIS_320
        | AudioFileFormat::MP3_320
        | AudioFileFormat::AAC_320 => 320,
        AudioFileFormat::FLAC_FLAC => 900,
        AudioFileFormat::FLAC_FLAC_24BIT => 1411,
        _ => 128,
    }
}

fn format_bytes_per_sec(format: AudioFileFormat) -> usize {
    let kbps = format_kbps(format) as f32;
    ((kbps / 8.0) * 1024.0).ceil() as usize
}

fn supported_mime(format: AudioFileFormat) -> Option<&'static str> {
    AudioFiles::mime_type(format).or_else(|| match format {
        AudioFileFormat::FLAC_FLAC_24BIT => Some("audio/flac"),
        AudioFileFormat::AAC_24
        | AudioFileFormat::AAC_48
        | AudioFileFormat::AAC_160
        | AudioFileFormat::AAC_320
        | AudioFileFormat::MP4_128
        | AudioFileFormat::XHE_AAC_24
        | AudioFileFormat::XHE_AAC_16
        | AudioFileFormat::XHE_AAC_12 => Some("audio/mp4"),
        _ => None,
    })
}

fn format_mime(format: AudioFileFormat) -> &'static str {
    supported_mime(format).unwrap_or("audio/ogg")
}

async fn find_available_alternative(session: &Session, audio_item: AudioItem) -> Option<AudioItem> {
    if audio_item.availability.is_ok() && !audio_item.files.is_empty() {
        return Some(audio_item);
    }
    if let Some(alts) = audio_item.alternatives.as_ref() {
        for alt_uri in &alts.0 {
            if let Ok(alt_item) = AudioItem::get_file(session, alt_uri.clone()).await {
                if alt_item.availability.is_ok() && !alt_item.files.is_empty() {
                    return Some(alt_item);
                }
            }
        }
    }
    if !audio_item.files.is_empty() {
        Some(audio_item)
    } else {
        None
    }
}

async fn ensure_session(state: &EngineState) -> Result<Session, String> {
    {
        let guard = state.session.read().await;
        if let Some(s) = guard.as_ref() {
            if !s.is_invalid() {
                return Ok(s.clone());
            }
        }
    }
    let cached_creds = {
        let guard = state.cache.lock().unwrap();
        guard.as_ref().and_then(Cache::credentials)
    };
    let creds = cached_creds.ok_or_else(|| "Spotify session not connected".to_string())?;
    connect_with_credentials(state, creds).await.map(|_| {
        // Re-read connected session synchronously via try_read or caller retry;
        // actually return session directly from helper below.
    })?;
    let guard = state.session.read().await;
    guard
        .as_ref()
        .filter(|s| !s.is_invalid())
        .cloned()
        .ok_or_else(|| "Spotify session failed to reconnect".to_string())
}

async fn connect_with_credentials(
    state: &EngineState,
    creds: Credentials,
) -> Result<ConnectResult, String> {
    let cache = {
        let guard = state.cache.lock().unwrap();
        guard.clone()
    };
    let config = make_session_config(&state.files_dir);
    let session = Session::new(config, cache);
    session
        .connect(creds, true)
        .await
        .map_err(|e| format!("librespot connect failed: {e}"))?;

    let username = session.username();
    let product_type = session.get_user_attribute("type");
    let premium = product_type
        .as_deref()
        .map(|t| t.eq_ignore_ascii_case("premium"))
        .unwrap_or(false);

    info!(
        "Spotify Rust session connected: user={}, product={:?}, premium={}",
        username, product_type, premium
    );

    {
        let mut guard = state.session.write().await;
        if let Some(old) = guard.take() {
            old.shutdown();
        }
        *guard = Some(session);
    }

    Ok(ConnectResult {
        ok: true,
        username: Some(username),
        premium,
        product_type,
        error: None,
    })
}

async fn resolve_and_open_track(
    state: &EngineState,
    track_id_str: &str,
    quality: &str,
) -> Result<Arc<ResolvedTrack>, String> {
    let cache_key = format!("{track_id_str}:{quality}");
    {
        let tracks = state.tracks.lock().await;
        if let Some(existing) = tracks.get(&cache_key) {
            let seq = TRACK_SEQ.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
            *existing.last_used_seq.lock().unwrap() = seq;
            return Ok(existing.clone());
        }
    }

    let session = ensure_session(state).await?;
    let uri_str = if track_id_str.starts_with("spotify:") {
        track_id_str.to_string()
    } else {
        format!("spotify:track:{track_id_str}")
    };
    let track_uri =
        SpotifyUri::from_uri(&uri_str).map_err(|e| format!("Invalid Spotify URI {uri_str}: {e}"))?;

    let raw_item = AudioItem::get_file(&session, track_uri)
        .await
        .map_err(|e| format!("AudioItem::get_file failed for {track_id_str}: {e}"))?;

    let audio_item = find_available_alternative(&session, raw_item)
        .await
        .ok_or_else(|| format!("Track {track_id_str} is unavailable on this account"))?;

    let effective_id: SpotifyId = (&audio_item.track_id)
        .try_into()
        .map_err(|_| format!("Cannot convert {} to SpotifyId", audio_item.uri))?;

    let candidates = format_candidates(quality);
    let (format, file_id) = candidates
        .iter()
        .find_map(|fmt| audio_item.files.get(fmt).map(|&fid| (*fmt, fid)))
        .or_else(|| {
            audio_item
                .files
                .iter()
                .find(|(fmt, _)| supported_mime(**fmt).is_some())
                .map(|(fmt, fid)| (*fmt, *fid))
        })
        .ok_or_else(|| {
            let keys: Vec<String> = audio_item.files.keys().map(|k| format!("{k:?}")).collect();
            format!("No supported audio file format for {} (available: {:?})", audio_item.name, keys)
        })?;

    let bps = format_bytes_per_sec(format);
    let encrypted = AudioFile::open(&session, file_id, bps)
        .await
        .map_err(|e| format!("AudioFile::open failed: {e}"))?;
    let controller = encrypted
        .get_stream_loader_controller()
        .map_err(|e| format!("StreamLoaderController error: {e}"))?;
    let raw_len = controller.len() as u64;

    let audio_key = match session.audio_key().request(effective_id, file_id).await {
        Ok(k) => Some(k),
        Err(e) => {
            warn!("Unable to fetch AES key for {track_id_str}: {e}");
            None
        }
    };

    let decrypted = AudioDecrypt::new(audio_key, encrypted);
    let header_offset = if AudioFiles::is_ogg_vorbis(format) {
        SPOTIFY_OGG_HEADER_END
    } else {
        0
    };
    let content_length = raw_len.saturating_sub(header_offset);
    let kbps = format_kbps(format);
    let mime = format_mime(format);
    let seq = TRACK_SEQ.fetch_add(1, std::sync::atomic::Ordering::Relaxed);

    info!(
        "Resolved Spotify track {}: format={:?} ({} kbps), len={} bytes",
        track_id_str, format, kbps, content_length
    );

    let resolved = Arc::new(ResolvedTrack {
        format,
        kbps,
        mime,
        header_offset,
        content_length,
        duration_ms: audio_item.duration_ms,
        reader: Arc::new(Mutex::new(decrypted)),
        last_used_seq: Mutex::new(seq),
    });

    let mut tracks = state.tracks.lock().await;
    if tracks.len() >= MAX_ACTIVE_TRACKS {
        if let Some(oldest_key) = tracks
            .iter()
            .min_by_key(|(_, v)| *v.last_used_seq.lock().unwrap())
            .map(|(k, _)| k.clone())
        {
            tracks.remove(&oldest_key);
        }
    }
    tracks.insert(cache_key, resolved.clone());

    Ok(resolved)
}

async fn handle_http_client(mut stream: TcpStream, state: &'static EngineState) {
    let mut reader = BufReader::new(&mut stream);
    let mut request_line = String::new();
    if reader.read_line(&mut request_line).await.unwrap_or(0) == 0 {
        return;
    }

    let mut parts = request_line.split_whitespace();
    let method = parts.next().unwrap_or("");
    let target = parts.next().unwrap_or("/");

    let mut range_header: Option<String> = None;
    loop {
        let mut line = String::new();
        match reader.read_line(&mut line).await {
            Ok(0) | Err(_) => break,
            Ok(_) => {
                let trimmed = line.trim();
                if trimmed.is_empty() {
                    break;
                }
                if let Some((name, val)) = trimmed.split_once(':') {
                    if name.trim().eq_ignore_ascii_case("range") {
                        range_header = Some(val.trim().to_string());
                    }
                }
            }
        }
    }

    if method != "GET" && method != "HEAD" {
        let _ = stream
            .write_all(b"HTTP/1.1 405 Method Not Allowed\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
            .await;
        return;
    }

    let (path, query) = match target.split_once('?') {
        Some((p, q)) => (p, q),
        None => (target, ""),
    };

    if path == "/health" {
        let _ = stream
            .write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok")
            .await;
        return;
    }

    let Some(track_id) = path.strip_prefix("/track/") else {
        let _ = stream
            .write_all(b"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
            .await;
        return;
    };
    let track_id = track_id.trim_end_matches('/');
    if track_id.is_empty() {
        let _ = stream
            .write_all(b"HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
            .await;
        return;
    }

    let quality = query
        .split('&')
        .filter_map(|kv| kv.split_once('='))
        .find(|(k, _)| *k == "quality")
        .map(|(_, v)| v)
        .unwrap_or("very_high");

    let resolved = match resolve_and_open_track(state, track_id, quality).await {
        Ok(r) => r,
        Err(e) => {
            error!("HTTP stream error for {track_id}: {e}");
            let body = e.as_bytes();
            let hdr = format!(
                "HTTP/1.1 502 Bad Gateway\r\nContent-Type: text/plain\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                body.len()
            );
            let _ = stream.write_all(hdr.as_bytes()).await;
            let _ = stream.write_all(body).await;
            return;
        }
    };

    let total = resolved.content_length;
    if total == 0 {
        let _ = stream
            .write_all(b"HTTP/1.1 500 Internal Server Error\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
            .await;
        return;
    }

    let (is_partial, start, end) = match parse_range(range_header.as_deref(), total) {
        Ok(Some((s, e))) => (true, s, e),
        Ok(None) => (false, 0, total - 1),
        Err(()) => {
            let hdr = format!(
                "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */{total}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            );
            let _ = stream.write_all(hdr.as_bytes()).await;
            return;
        }
    };

    let len = end - start + 1;
    let header = if is_partial {
        format!(
            "HTTP/1.1 206 Partial Content\r\n\
             Content-Type: {}\r\n\
             Accept-Ranges: bytes\r\n\
             Content-Range: bytes {}-{}/{}\r\n\
             Content-Length: {}\r\n\
             X-Spotify-Format: {:?}\r\n\
             X-Spotify-Bitrate-Kbps: {}\r\n\
             Connection: close\r\n\r\n",
            resolved.mime, start, end, total, len, resolved.format, resolved.kbps
        )
    } else {
        format!(
            "HTTP/1.1 200 OK\r\n\
             Content-Type: {}\r\n\
             Accept-Ranges: bytes\r\n\
             Content-Length: {}\r\n\
             X-Spotify-Format: {:?}\r\n\
             X-Spotify-Bitrate-Kbps: {}\r\n\
             Connection: close\r\n\r\n",
            resolved.mime, len, resolved.format, resolved.kbps
        )
    };

    if stream.write_all(header.as_bytes()).await.is_err() {
        return;
    }
    if method == "HEAD" {
        return;
    }

    let mut pos = start;
    let remaining_end = end;
    while pos <= remaining_end {
        let to_read = ((remaining_end - pos + 1).min(64 * 1024)) as usize;
        let reader_arc = resolved.reader.clone();
        let abs_pos = pos + resolved.header_offset;

        let read_res = tokio::task::spawn_blocking(move || {
            let mut guard = reader_arc.lock().unwrap();
            guard.seek(SeekFrom::Start(abs_pos))?;
            let mut buf = vec![0u8; to_read];
            let mut filled = 0usize;
            while filled < to_read {
                let n = guard.read(&mut buf[filled..])?;
                if n == 0 {
                    break;
                }
                filled += n;
            }
            buf.truncate(filled);
            Ok::<Vec<u8>, std::io::Error>(buf)
        })
        .await;

        match read_res {
            Ok(Ok(buf)) => {
                if buf.is_empty() {
                    break;
                }
                let n = buf.len() as u64;
                if stream.write_all(&buf).await.is_err() {
                    debug!("Client disconnected while streaming {track_id}");
                    break;
                }
                pos += n;
            }
            Ok(Err(e)) => {
                error!("Read error streaming {track_id} at {pos}: {e}");
                let evict_key = format!("{track_id}:{quality}");
                state.tracks.lock().await.remove(&evict_key);
                break;
            }
            Err(e) => {
                error!("Blocking task join error streaming {track_id}: {e}");
                break;
            }
        }
    }
}

fn parse_range(header: Option<&str>, total: u64) -> Result<Option<(u64, u64)>, ()> {
    let Some(h) = header else {
        return Ok(None);
    };
    let Some(spec) = h.strip_prefix("bytes=") else {
        return Ok(None);
    };
    let first = spec.split(',').next().unwrap_or("").trim();
    let Some((start_s, end_s)) = first.split_once('-') else {
        return Err(());
    };
    if start_s.is_empty() {
        let suffix: u64 = end_s.parse().map_err(|_| ())?;
        if suffix == 0 {
            return Err(());
        }
        let start = total.saturating_sub(suffix);
        return Ok(Some((start, total - 1)));
    }
    let start: u64 = start_s.parse().map_err(|_| ())?;
    if start >= total {
        return Err(());
    }
    let end = if end_s.is_empty() {
        total - 1
    } else {
        end_s.parse::<u64>().map_err(|_| ())?.min(total - 1)
    };
    if end < start {
        return Err(());
    }
    Ok(Some((start, end)))
}

fn jstr(env: &mut JNIEnv, s: JString) -> String {
    env.get_string(&s)
        .map(|js| js.into())
        .unwrap_or_default()
}

fn to_jstring(env: &mut JNIEnv, s: &str) -> jstring {
    env.new_string(s)
        .map(|js| js.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_music_bitchord_data_spotify_SpotifyRustBridge_nativeInit(
    mut env: JNIEnv,
    _class: JClass,
    cache_dir: JString,
    files_dir: JString,
) -> jint {
    init_logger();
    if let Some(state) = ENGINE.get() {
        return state.stream_port as jint;
    }

    let cache_path = PathBuf::from(jstr(&mut env, cache_dir));
    let files_path = PathBuf::from(jstr(&mut env, files_dir));

    let runtime = match tokio::runtime::Builder::new_multi_thread()
        .worker_threads(4)
        .enable_all()
        .build()
    {
        Ok(rt) => rt,
        Err(e) => {
            error!("Failed to build Tokio runtime: {e}");
            return -1;
        }
    };

    let (listener, port) = match runtime.block_on(async {
        let addr: SocketAddr = "127.0.0.1:0".parse().unwrap();
        let listener = TcpListener::bind(addr).await?;
        let port = listener.local_addr()?.port();
        Ok::<(TcpListener, u16), std::io::Error>((listener, port))
    }) {
        Ok(v) => v,
        Err(e) => {
            error!("Failed to bind local Spotify stream server: {e}");
            return -1;
        }
    };

    let cache = build_cache(&files_path, &cache_path);
    let state = EngineState {
        runtime,
        cache_dir: cache_path,
        files_dir: files_path,
        cache: Mutex::new(cache),
        session: RwLock::new(None),
        stream_port: port,
        tracks: tokio::sync::Mutex::new(HashMap::new()),
    };

    if ENGINE.set(state).is_err() {
        return ENGINE.get().map(|s| s.stream_port as jint).unwrap_or(-1);
    }

    let engine = ENGINE.get().unwrap();
    engine.runtime.spawn(async move {
        info!("Spotify Rust local stream server listening on 127.0.0.1:{port}");
        loop {
            match listener.accept().await {
                Ok((stream, _)) => {
                    tokio::spawn(handle_http_client(stream, engine));
                }
                Err(e) => {
                    warn!("Accept error on local stream server: {e}");
                    tokio::time::sleep(std::time::Duration::from_millis(50)).await;
                }
            }
        }
    });

    port as jint
}

#[no_mangle]
pub extern "system" fn Java_com_music_bitchord_data_spotify_SpotifyRustBridge_nativeConnectWithToken(
    mut env: JNIEnv,
    _class: JClass,
    access_token: JString,
) -> jstring {
    let token = jstr(&mut env, access_token);
    let Some(state) = ENGINE.get() else {
        let json = serde_json::to_string(&ConnectResult {
            ok: false,
            username: None,
            premium: false,
            product_type: None,
            error: Some("Engine not initialized".into()),
        })
        .unwrap();
        return to_jstring(&mut env, &json);
    };

    let res = state.runtime.block_on(async {
        connect_with_credentials(state, Credentials::with_access_token(token)).await
    });

    let payload = match res {
        Ok(r) => r,
        Err(e) => ConnectResult {
            ok: false,
            username: None,
            premium: false,
            product_type: None,
            error: Some(e),
        },
    };
    let json = serde_json::to_string(&payload).unwrap();
    to_jstring(&mut env, &json)
}

#[no_mangle]
pub extern "system" fn Java_com_music_bitchord_data_spotify_SpotifyRustBridge_nativeReconnectCached(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let Some(state) = ENGINE.get() else {
        let json = serde_json::to_string(&ConnectResult {
            ok: false,
            username: None,
            premium: false,
            product_type: None,
            error: Some("Engine not initialized".into()),
        })
        .unwrap();
        return to_jstring(&mut env, &json);
    };

    let cached = {
        let guard = state.cache.lock().unwrap();
        guard.as_ref().and_then(Cache::credentials)
    };

    let payload = match cached {
        Some(creds) => match state.runtime.block_on(connect_with_credentials(state, creds)) {
            Ok(r) => r,
            Err(e) => ConnectResult {
                ok: false,
                username: None,
                premium: false,
                product_type: None,
                error: Some(e),
            },
        },
        None => ConnectResult {
            ok: false,
            username: None,
            premium: false,
            product_type: None,
            error: Some("No cached Spotify credentials".into()),
        },
    };

    let json = serde_json::to_string(&payload).unwrap();
    to_jstring(&mut env, &json)
}

#[no_mangle]
pub extern "system" fn Java_com_music_bitchord_data_spotify_SpotifyRustBridge_nativeHasCachedCredentials(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    let Some(state) = ENGINE.get() else {
        return JNI_FALSE;
    };
    let has = state
        .cache
        .lock()
        .unwrap()
        .as_ref()
        .and_then(Cache::credentials)
        .is_some();
    if has { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_music_bitchord_data_spotify_SpotifyRustBridge_nativeIsConnected(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    let Some(state) = ENGINE.get() else {
        return JNI_FALSE;
    };
    let ok = state.runtime.block_on(async {
        let guard = state.session.read().await;
        guard.as_ref().map(|s| !s.is_invalid()).unwrap_or(false)
    });
    if ok { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_music_bitchord_data_spotify_SpotifyRustBridge_nativeLogout(
    _env: JNIEnv,
    _class: JClass,
) {
    let Some(state) = ENGINE.get() else {
        return;
    };
    state.runtime.block_on(async {
        {
            let mut guard = state.session.write().await;
            if let Some(s) = guard.take() {
                s.shutdown();
            }
        }
        state.tracks.lock().await.clear();
    });
    let cred_dir = state.files_dir.join("spotify_creds");
    let _ = std::fs::remove_dir_all(&cred_dir);
    let _ = std::fs::create_dir_all(&cred_dir);
    let new_cache = build_cache(&state.files_dir, &state.cache_dir);
    *state.cache.lock().unwrap() = new_cache;
}

#[no_mangle]
pub extern "system" fn Java_com_music_bitchord_data_spotify_SpotifyRustBridge_nativeGetStreamPort(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    ENGINE.get().map(|s| s.stream_port as jint).unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_com_music_bitchord_data_spotify_SpotifyRustBridge_nativeResolveTrackInfo(
    mut env: JNIEnv,
    _class: JClass,
    track_id: JString,
    quality: JString,
) -> jstring {
    let tid = jstr(&mut env, track_id);
    let qual = jstr(&mut env, quality);
    let Some(state) = ENGINE.get() else {
        let json = serde_json::to_string(&TrackResolveResult {
            ok: false,
            url: None,
            format: None,
            kbps: None,
            mime: None,
            size: None,
            duration_ms: None,
            error: Some("Engine not initialized".into()),
        })
        .unwrap();
        return to_jstring(&mut env, &json);
    };

    let res = state
        .runtime
        .block_on(resolve_and_open_track(state, &tid, &qual));

    let payload = match res {
        Ok(r) => TrackResolveResult {
            ok: true,
            url: Some(format!(
                "http://127.0.0.1:{}/track/{}?quality={}",
                state.stream_port, tid, qual
            )),
            format: Some(format!("{:?}", r.format)),
            kbps: Some(r.kbps),
            mime: Some(r.mime.to_string()),
            size: Some(r.content_length),
            duration_ms: Some(r.duration_ms),
            error: None,
        },
        Err(e) => TrackResolveResult {
            ok: false,
            url: None,
            format: None,
            kbps: None,
            mime: None,
            size: None,
            duration_ms: None,
            error: Some(e),
        },
    };
    let json = serde_json::to_string(&payload).unwrap();
    to_jstring(&mut env, &json)
}
