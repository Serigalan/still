//! The account's own profile: name and "About", read and written as Signal's apps do, and its
//! username, reserved, confirmed and removed.

use std::time::Duration;

use base64::Engine as _;
use base64::engine::general_purpose::{STANDARD as BASE64, URL_SAFE_NO_PAD};
use bytes::Bytes;
use http::{HeaderMap, HeaderValue, Method, StatusCode};
use libsignal_core::Aci;
use libsignal_net::chat::ChatConnection;
use serde::{Deserialize, Serialize};
use zkgroup::profiles::ProfileKey;

use crate::directory::aes_256_gcm_decrypt_signal;
use crate::registration::encrypt_profile_field;
use crate::transport::SignalTransport;
use crate::{Result, SignalError};

/// The longest given or family name Signal's apps take, in characters.
pub const NAME_LIMIT: usize = 26;
/// The longest "About" Signal's apps take, in characters.
pub const ABOUT_LIMIT: usize = 140;

/// The account's profile as Signal has it, with what Still passes on unchanged when it writes.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct OwnProfile {
    pub given_name: String,
    pub family_name: String,
    pub about: String,
    pub about_emoji: String,
    /// The account has a profile photo.
    pub has_avatar: bool,
    /// Encrypted as Signal stored them; written back as they are.
    payment_address: Option<String>,
    phone_number_sharing: Option<String>,
    /// Badges the account shows.
    visible_badges: Vec<String>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct ProfileReply {
    name: Option<String>,
    about: Option<String>,
    about_emoji: Option<String>,
    avatar: Option<String>,
    payment_address: Option<String>,
    phone_number_sharing: Option<String>,
    #[serde(default)]
    badges: Vec<BadgeReply>,
}

#[derive(Debug, Deserialize)]
struct BadgeReply {
    id: String,
    #[serde(default)]
    visible: bool,
}

/// Decrypts a profile text field: zero bytes pad it at the end.
fn decrypt_text(profile_key: &[u8; 32], encrypted_b64: Option<&str>) -> String {
    let Some(b64) = encrypted_b64.filter(|s| !s.is_empty()) else {
        return String::new();
    };
    let Ok(bytes) = BASE64.decode(b64) else {
        return String::new();
    };
    let Ok(plain) = aes_256_gcm_decrypt_signal(profile_key, &bytes) else {
        return String::new();
    };
    let end = plain.iter().position(|&b| b == 0).unwrap_or(plain.len());
    String::from_utf8_lossy(&plain[..end]).into_owned()
}

/// Splits a profile name: given and family name are joined by a zero byte.
fn decrypt_name(profile_key: &[u8; 32], encrypted_b64: Option<&str>) -> (String, String) {
    let Some(b64) = encrypted_b64.filter(|s| !s.is_empty()) else {
        return (String::new(), String::new());
    };
    let Ok(bytes) = BASE64.decode(b64) else {
        return (String::new(), String::new());
    };
    let Ok(plain) = aes_256_gcm_decrypt_signal(profile_key, &bytes) else {
        return (String::new(), String::new());
    };
    let text = String::from_utf8_lossy(&plain).into_owned();
    let mut parts = text.split('\0');
    let given = parts.next().unwrap_or("").trim().to_owned();
    let family = parts.next().unwrap_or("").trim().to_owned();
    (given, family)
}

fn profile_path(aci: Aci, profile_key: &[u8; 32]) -> String {
    let version = ProfileKey::create(*profile_key).get_profile_key_version(aci);
    format!(
        "/v1/profile/{}/{}",
        aci.service_id_string(),
        hex::encode(version.as_ref())
    )
}

/// Reads the account's own profile.
pub async fn fetch_own_profile(
    auth_ws: &ChatConnection,
    aci: Aci,
    profile_key: [u8; 32],
) -> Result<OwnProfile> {
    let reply = SignalTransport::ws_request(
        auth_ws,
        Method::GET,
        &profile_path(aci, &profile_key),
        HeaderMap::new(),
        None,
        Duration::from_secs(20),
    )
    .await?
    .ensure_success("/v1/profile")?;
    let r: ProfileReply = serde_json::from_slice(&reply.body)
        .map_err(|e| SignalError::Transport(format!("parse profile json: {e}")))?;
    Ok(own_profile_from(&profile_key, r))
}

fn own_profile_from(profile_key: &[u8; 32], r: ProfileReply) -> OwnProfile {
    let (given_name, family_name) = decrypt_name(profile_key, r.name.as_deref());
    OwnProfile {
        given_name,
        family_name,
        about: decrypt_text(profile_key, r.about.as_deref()),
        about_emoji: decrypt_text(profile_key, r.about_emoji.as_deref()),
        has_avatar: r.avatar.is_some_and(|a| !a.is_empty()),
        payment_address: r.payment_address.filter(|s| !s.is_empty()),
        phone_number_sharing: r.phone_number_sharing.filter(|s| !s.is_empty()),
        visible_badges: r
            .badges
            .into_iter()
            .filter(|b| b.visible)
            .map(|b| b.id)
            .collect(),
    }
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ProfileWrite {
    version: String,
    name: String,
    about: String,
    about_emoji: String,
    avatar: bool,
    same_avatar: bool,
    commitment: String,
    badge_ids: Vec<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    payment_address: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    phone_number_sharing: Option<String>,
}

/// The padded length Signal's apps give a name, so its length does not show.
fn name_padding(len: usize) -> usize {
    if len <= 53 { 53 } else { 257 }
}

/// The padded length Signal's apps give an "About".
fn about_padding(len: usize) -> usize {
    match len {
        0..=128 => 128,
        129..=254 => 254,
        _ => 512,
    }
}

/// The body that sets `next`'s name and "About" and keeps the photo, the "About" emoji, badges,
/// payment address and phone number sharing as `next` has them.
fn profile_write(aci: Aci, profile_key: [u8; 32], next: &OwnProfile) -> Result<ProfileWrite> {
    let pk = ProfileKey::create(profile_key);
    let name = format!("{}\0{}", next.given_name.trim(), next.family_name.trim());
    let name = name.trim_end_matches('\0');
    let about = next.about.trim();
    Ok(ProfileWrite {
        version: hex::encode(pk.get_profile_key_version(aci).as_ref()),
        name: encrypt_profile_field(&profile_key, name, name_padding(name.len()))?,
        about: encrypt_profile_field(&profile_key, about, about_padding(about.len()))?,
        about_emoji: encrypt_profile_field(&profile_key, &next.about_emoji, 32)?,
        avatar: false,
        same_avatar: next.has_avatar,
        commitment: BASE64.encode(zkgroup::serialize(&pk.get_commitment(aci))),
        badge_ids: next.visible_badges.clone(),
        payment_address: next.payment_address.clone(),
        phone_number_sharing: next.phone_number_sharing.clone(),
    })
}

/// Writes the account's name and "About"; everything else stays as `next` read it.
pub async fn write_own_profile(
    auth_ws: &ChatConnection,
    aci: Aci,
    profile_key: [u8; 32],
    next: &OwnProfile,
) -> Result<()> {
    let body = profile_write(aci, profile_key, next)?;
    let json = serde_json::to_vec(&body)
        .map_err(|e| SignalError::Transport(format!("serialize profile write: {e}")))?;
    let mut headers = HeaderMap::new();
    headers.insert(
        http::header::CONTENT_TYPE,
        HeaderValue::from_static("application/json"),
    );
    SignalTransport::ws_request(
        auth_ws,
        Method::PUT,
        "/v1/profile",
        headers,
        Some(Bytes::from(json)),
        Duration::from_secs(20),
    )
    .await?
    .ensure_success("/v1/profile")?;
    Ok(())
}

/// Why a username could not be set.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum UsernameProblem {
    /// Too short, too long, or with characters Signal does not allow.
    Invalid,
    /// Someone has it already.
    Taken,
    /// Too many tries; later.
    TooMany,
}

/// A username set: the name, and its link as Signal's apps keep it in the account record.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SetUsername {
    pub username: String,
    pub link_entropy: [u8; 32],
    pub link_server_id: [u8; 16],
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ReserveBody {
    username_hashes: Vec<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct ReserveReply {
    username_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ConfirmBody {
    username_hash: String,
    zk_proof: String,
    encrypted_username: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct ConfirmReply {
    username_link_handle: Option<String>,
}

/// The usernames to try for `nickname`: with the number after the dot if one is given, else a
/// spread of numbers as Signal's apps pick them.
pub fn username_candidates(nickname: &str, number: Option<&str>) -> Option<Vec<String>> {
    let nickname = nickname.trim();
    match number.map(str::trim).filter(|n| !n.is_empty()) {
        Some(n) => {
            usernames::Username::from_parts(nickname, n, usernames::NicknameLimits::default())
                .ok()
                .map(|u| vec![u.to_string()])
        }
        None => usernames::Username::candidates_from(
            &mut rand::rng(),
            nickname,
            usernames::NicknameLimits::default(),
        )
        .ok(),
    }
}

async fn put_json(
    auth_ws: &ChatConnection,
    path: &str,
    body: Vec<u8>,
) -> Result<(StatusCode, Bytes)> {
    let mut headers = HeaderMap::new();
    headers.insert(
        http::header::CONTENT_TYPE,
        HeaderValue::from_static("application/json"),
    );
    let reply = SignalTransport::ws_request(
        auth_ws,
        Method::PUT,
        path,
        headers,
        Some(Bytes::from(body)),
        Duration::from_secs(20),
    )
    .await?;
    Ok((reply.status, reply.body))
}

/// Reserves one of `candidates` and confirms it, as Signal's apps do in one step.
pub async fn set_username(
    auth_ws: &ChatConnection,
    candidates: &[String],
) -> Result<std::result::Result<SetUsername, UsernameProblem>> {
    let parsed: Vec<usernames::Username> = candidates
        .iter()
        .filter_map(|c| usernames::Username::new(c).ok())
        .collect();
    if parsed.is_empty() {
        return Ok(Err(UsernameProblem::Invalid));
    }
    let body = serde_json::to_vec(&ReserveBody {
        username_hashes: parsed
            .iter()
            .map(|u| URL_SAFE_NO_PAD.encode(u.hash()))
            .collect(),
    })
    .map_err(|e| SignalError::Transport(format!("serialize username: {e}")))?;
    let (status, reply) = put_json(auth_ws, "/v1/accounts/username_hash/reserve", body).await?;
    match status.as_u16() {
        200 => {}
        409 => return Ok(Err(UsernameProblem::Taken)),
        422 => return Ok(Err(UsernameProblem::Invalid)),
        413 | 429 => return Ok(Err(UsernameProblem::TooMany)),
        code => {
            return Err(SignalError::HttpStatus {
                endpoint: "/v1/accounts/username_hash/reserve",
                status: code,
            });
        }
    }
    let reserved: ReserveReply = serde_json::from_slice(&reply)
        .map_err(|e| SignalError::Transport(format!("parse username reservation: {e}")))?;
    let Some(chosen) = parsed
        .iter()
        .find(|u| URL_SAFE_NO_PAD.encode(u.hash()) == reserved.username_hash)
    else {
        return Err(SignalError::Verification("reserved username not asked for"));
    };

    let mut randomness = [0u8; 32];
    rand::RngCore::fill_bytes(&mut rand::rng(), &mut randomness);
    let proof = chosen
        .proof(&randomness)
        .map_err(|_| SignalError::Crypto("username proof"))?;
    let (entropy, encrypted) =
        usernames::create_for_username(&mut rand::rng(), chosen.to_string(), None)
            .map_err(|_| SignalError::Crypto("username link"))?;
    let body = serde_json::to_vec(&ConfirmBody {
        username_hash: reserved.username_hash,
        zk_proof: URL_SAFE_NO_PAD.encode(proof),
        encrypted_username: URL_SAFE_NO_PAD.encode(&encrypted),
    })
    .map_err(|e| SignalError::Transport(format!("serialize username: {e}")))?;
    let (status, reply) = put_json(auth_ws, "/v1/accounts/username_hash/confirm", body).await?;
    match status.as_u16() {
        200 => {}
        // Taken in between, or the reservation ran out.
        409 | 410 => return Ok(Err(UsernameProblem::Taken)),
        413 | 429 => return Ok(Err(UsernameProblem::TooMany)),
        code => {
            return Err(SignalError::HttpStatus {
                endpoint: "/v1/accounts/username_hash/confirm",
                status: code,
            });
        }
    }
    let confirmed: ConfirmReply = serde_json::from_slice(&reply)
        .map_err(|e| SignalError::Transport(format!("parse username confirmation: {e}")))?;
    let server_id = confirmed
        .username_link_handle
        .as_deref()
        .and_then(|h| uuid::Uuid::parse_str(h).ok())
        .map(|u| *u.as_bytes())
        .ok_or(SignalError::InvalidEnvelope(
            "username confirmed without link",
        ))?;
    Ok(Ok(SetUsername {
        username: chosen.to_string(),
        link_entropy: entropy,
        link_server_id: server_id,
    }))
}

/// Removes the account's username.
pub async fn delete_username(auth_ws: &ChatConnection) -> Result<()> {
    SignalTransport::ws_request(
        auth_ws,
        Method::DELETE,
        "/v1/accounts/username_hash",
        HeaderMap::new(),
        None,
        Duration::from_secs(20),
    )
    .await?
    .ensure_success("/v1/accounts/username_hash")?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::directory::aes_256_gcm_encrypt_signal;

    fn enc(key: &[u8; 32], text: &[u8]) -> String {
        BASE64.encode(aes_256_gcm_encrypt_signal(key, text).unwrap())
    }

    #[test]
    fn the_own_profile_reads_name_about_and_what_is_kept() {
        let key = [9u8; 32];
        let reply = ProfileReply {
            name: Some(enc(&key, b"Ada\0Lovelace\0\0\0\0")),
            about: Some(enc(&key, b"Rechnet gern\0\0\0")),
            about_emoji: Some(enc(&key, "🧮\0\0".as_bytes())),
            avatar: Some("profiles/abc".into()),
            payment_address: Some("cGF5".into()),
            phone_number_sharing: None,
            badges: vec![
                BadgeReply {
                    id: "R1".into(),
                    visible: true,
                },
                BadgeReply {
                    id: "R2".into(),
                    visible: false,
                },
            ],
        };
        let p = own_profile_from(&key, reply);
        assert_eq!(
            (p.given_name.as_str(), p.family_name.as_str()),
            ("Ada", "Lovelace")
        );
        assert_eq!(p.about, "Rechnet gern");
        assert_eq!(p.about_emoji, "🧮");
        assert!(p.has_avatar);
        assert_eq!(p.visible_badges, vec!["R1".to_owned()]);

        // Writing keeps the photo, the badge and the payment address, and pads the name.
        let aci = Aci::from_uuid_bytes([4; 16]);
        let next = OwnProfile {
            about: "Neu".into(),
            ..p
        };
        let body = profile_write(aci, key, &next).unwrap();
        assert!(body.same_avatar && !body.avatar);
        assert_eq!(body.badge_ids, vec!["R1".to_owned()]);
        assert_eq!(body.payment_address.as_deref(), Some("cGF5"));
        let name = BASE64.decode(&body.name).unwrap();
        // 12-byte nonce, 53 padded bytes, 16-byte tag.
        assert_eq!(name.len(), 12 + 53 + 16);
        assert_eq!(
            decrypt_name(&key, Some(&body.name)),
            ("Ada".into(), "Lovelace".into())
        );
        assert_eq!(decrypt_text(&key, Some(&body.about)), "Neu");
    }

    #[test]
    fn a_name_without_family_name_has_no_trailing_separator() {
        let key = [9u8; 32];
        let aci = Aci::from_uuid_bytes([4; 16]);
        let next = OwnProfile {
            given_name: "Ada".into(),
            ..Default::default()
        };
        let body = profile_write(aci, key, &next).unwrap();
        let plain = aes_256_gcm_decrypt_signal(&key, &BASE64.decode(&body.name).unwrap()).unwrap();
        assert_eq!(&plain[..4], b"Ada\0");
        assert!(plain[3..].iter().all(|&b| b == 0));
        assert_eq!(body.payment_address, None);
    }

    #[test]
    fn username_candidates_follow_signals_rules() {
        let picked = username_candidates("ada", Some("42")).unwrap();
        assert_eq!(picked, vec!["ada.42".to_owned()]);
        let spread = username_candidates("ada_l", None).unwrap();
        assert!(spread.len() > 5);
        assert!(spread.iter().all(|u| u.starts_with("ada_l.")));
        assert_eq!(username_candidates("ad", None), None, "too short");
        assert_eq!(
            username_candidates("1ada", None),
            None,
            "starts with a digit"
        );
        assert_eq!(
            username_candidates("ada", Some("0")),
            None,
            "number too small"
        );
    }
}
